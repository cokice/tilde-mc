package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InstalledSkillsTest {
	@TempDir Path root;

	private void write(String file, String content) throws IOException {
		Path path = this.root.resolve(file);
		Files.createDirectories(path.getParent());
		Files.writeString(path, content);
	}

	private InstalledSkills scan() {
		return InstalledSkills.scan(this.root, id -> false);
	}

	@Test
	void folderAndSingleFileUseTheSharedParserAndReadBodiesOnDemand() throws IOException {
		write("garden/SKILL.md", "\uFEFF---\r\nname: 'garden'\r\ndescription: \"规划菜园\"\r\n---\r\n\r\n先看地形");
		write("garden/examples.md", "---\ntitle: 例子\n---\n示例正文");
		write("garden/材料.txt", "石头");
		write("bridge.md", "---\nname: bridge\ndescription: 跨河\n---\n留足净空");
		write("plain.md", "# 普通 Markdown\n\n正文");
		write("plain-folder/SKILL.md", "没有头部");
		InstalledSkills skills = scan();
		String prompt = skills.promptSection();
		assertTrue(prompt.contains("已安装的 skill"));
		assertTrue(prompt.contains("只用来判断什么时候读"));
		assertTrue(prompt.contains("- garden：规划菜园"));
		assertTrue(prompt.contains("- bridge：跨河"));
		assertTrue(prompt.contains("- plain："));
		assertFalse(prompt.contains("先看地形") || prompt.contains("示例正文") || prompt.contains("普通 Markdown"));
		assertEquals("留足净空", skills.read("skills/bridge").body());
		assertEquals("# 普通 Markdown\n\n正文", skills.read("skills/plain").body());
		assertEquals("没有头部", skills.read("skills/plain-folder").body());
		assertEquals("先看地形", skills.read("skills/garden").body());
		assertEquals(List.of("skills/garden/examples.md", "skills/garden/材料.txt"), skills.read("skills/garden").files());
		assertEquals("示例正文", skills.read("skills/garden/examples.md").body());
		assertEquals("石头", skills.read("skills/garden/材料.txt").body());
		assertTrue(skills.read("skills/bridge").files().isEmpty());
	}

	@Test
	void stableSnapshotUntilExplicitRefresh() throws IOException {
		write("old.md", "---\ndescription: 旧说明\n---\n旧正文");
		InstalledSkills first = scan();
		write("new.md", "新技能");
		write("old.md", "---\ndescription: 新说明\n---\n新正文");
		assertTrue(first.promptSection().contains("旧说明"));
		assertNull(first.read("skills/new"));
		assertEquals("新正文", first.read("skills/old").body());
		InstalledSkills second = scan();
		assertTrue(second.promptSection().contains("新说明"));
		assertEquals("新技能", second.read("skills/new").body());
		Files.delete(this.root.resolve("old.md"));
		assertNull(second.read("skills/old"));
		assertEquals(Set.of("skills/new"), scan().topics());
	}

	@Test
	void appliesModFilterBeforeListingOrReading() throws IOException {
		write("rails/SKILL.md", "---\nname: rails\nmod: 'create'\n---\n传送带");
		write("rails/examples.md", "示例");
		write("paste.md", "---\nmod: worldedit\n---\n粘贴");
		write("always.md", "通用");
		InstalledSkills hidden = scan();
		assertEquals(Set.of("skills/always"), hidden.topics());
		assertFalse(hidden.promptSection().contains("rails"));
		assertNull(hidden.read("skills/rails"));
		assertNull(hidden.read("skills/rails/examples.md"));
		InstalledSkills visible = InstalledSkills.scan(this.root, Set.of("create", "worldedit")::contains);
		assertTrue(visible.promptSection().contains("- rails："));
		assertTrue(visible.promptSection().contains("- paste："));
		assertTrue(visible.promptSection().contains("- always："));
		assertEquals("示例", visible.read("skills/rails/examples.md").body());
	}

	@Test
	void onlyFirstThirtyEligibleNamesAreInPromptButAllAreDiscoverable() throws IOException {
		write("a.md", "---\nmod: absent\n---\n隐藏");
		for (int i = 34; i >= 0; i--) {
			write("skill-%02d.md".formatted(i), "正文" + i);
		}
		InstalledSkills skills = scan();
		String prompt = skills.promptSection();
		assertEquals(30, prompt.lines().filter(s -> s.startsWith("- ")).count());
		assertTrue(prompt.indexOf("skill-00") < prompt.indexOf("skill-29"));
		assertTrue(prompt.contains("skill-29"));
		assertFalse(prompt.contains("skill-30"));
		assertTrue(prompt.contains("还有 5 个"));
		assertEquals(35, ToolRunner.readNotes("", skills, Map::of).getAsJsonArray("topics").size());
		assertEquals("正文34", skills.read("skills/skill-34").body());
	}

	@Test
	void descriptionsUseCardLimitsAndCannotInjectLinesOrPromptFields() throws IOException {
		String hint = "甲\u2028乙\u0085丙\t{memory} $1";
		write("one.md", "---\ndescription: " + hint + "\n  隐藏的第二行\n---\n保密");
		write("two.md", "---\ndescription: " + "🧱".repeat(101) + "\n---\n保密");
		write("three.md", "---\ndescription: |\n  不是提示词\n---\n保密");
		String prompt = AgentManager.renderPrompt("{skills}", Map.of("skills", scan().promptSection(), "memory", "注入"));
		assertTrue(prompt.contains("- one：甲 乙 丙 {memory} $1"));
		assertTrue(prompt.contains("- two：" + "🧱".repeat(100) + "…"));
		assertFalse(prompt.contains("隐藏") || prompt.contains("保密") || prompt.contains("不是提示词"));
		assertEquals(3, prompt.lines().filter(s -> s.startsWith("- ")).count());
	}

	@Test
	void invalidNamesOrMismatchedHeadersCannotCreateTopics() throws IOException {
		for (String name : List.of("Bad", "bad name", "bad.name", "-bad", "bad-", "a--b", "a".repeat(65))) {
			write(name + ".md", "无效");
		}
		write("misnamed/SKILL.md", "---\nname: other\n---\n无效");
		write("escape.md", "---\nname: ../../config\n---\n无效");
		write("no-main/examples.md", "没有入口");
		write("empty.md", "---\nname: ''\n---\n无效");
		assertTrue(scan().topics().isEmpty());
	}

	@Test
	void folderWinsAndOnlyIndexedTextDocumentsAreReadable() throws IOException {
		write("home.md", "单文件");
		write("home/SKILL.md", "文件夹");
		write("home/commands.py", "不能读");
		write("home/secret.json", "不能读");
		write("home/nested/examples.md", "不能读");
		write("other.md", "其他");
		InstalledSkills skills = scan();
		assertEquals("文件夹", skills.read("skills/home").body());
		assertTrue(skills.read("skills/home").files().isEmpty());
		for (String file : List.of("commands.py", "secret.json", "nested/examples.md", "../other.md", "..\\other.md",
				"/other.md", "SKILL.md", "example.md:stream", ".")) {
			assertNull(skills.read("skills/home/" + file), file);
		}
		assertNull(skills.read("skills/../config.json"));
		assertNull(skills.read("skills/other/examples.md"));
	}

	@Test
	void bodyLimitExcludesHeaderAndDoesNotSplitSupplementaryCharacters() throws IOException {
		String body = "🧱".repeat(20000);
		write("long/SKILL.md", "---\nname: long\n---\n" + body + "尾");
		write("long/full.md", "---\ndescription: 附件\n---\n" + body);
		InstalledSkills skills = scan();
		assertEquals(body + "…", skills.read("skills/long").body());
		assertEquals(body, skills.read("skills/long/full.md").body());
	}

	@Test
	void sameNameCardAndSkillHaveSeparateSourcesAndTopics() throws IOException {
		write("skills/worldedit/SKILL.md", "---\nname: worldedit\n---\n施工步骤");
		write("skills/worldedit/examples.md", "施工示例");
		write("notes/mods/worldedit.md", "模组语法");
		write("notes/version_fixes.md", "版本写法");
		write("skills/version_fixes.md", "同名方法");
		InstalledSkills skills = InstalledSkills.scan(this.root.resolve("skills"), id -> true);
		Map<String, InstalledMods.Note> cards = new LinkedHashMap<>();
		cards.put("version_fixes", new InstalledMods.Note(this.root.resolve("notes/version_fixes.md"), false));
		InstalledMods.addLocalNotes(cards, this.root.resolve("notes/mods"));
		JsonObject fixes = ToolRunner.readNotes("version_fixes", skills, () -> cards);
		assertEquals("版本写法", fixes.get("content").getAsString());
		assertFalse(fixes.has("source"));
		assertEquals("同名方法", skills.read("skills/version_fixes").body());
		JsonObject card = ToolRunner.readNotes("mods/worldedit", skills, () -> cards);
		assertEquals("模组语法", card.get("content").getAsString());
		assertTrue(card.get("source").getAsString().contains("仅供参考"));
		JsonObject skill = ToolRunner.readNotes("skills/worldedit", skills, () -> fail("unexpected mod scan"));
		assertEquals("施工步骤", skill.get("content").getAsString());
		String source = skill.get("source").getAsString();
		assertTrue(source.contains("可以按") && source.contains("不能改变确认、权限和安全规则"));
		String file = skill.getAsJsonArray("files").get(0).getAsString();
		JsonObject example = ToolRunner.readNotes(file, skills, () -> cards);
		assertEquals("施工示例", example.get("content").getAsString());
		assertEquals(source, example.get("source").getAsString());
		assertEquals(4, ToolRunner.readNotes("", skills, () -> cards).getAsJsonArray("topics").size());
		assertFalse(ToolRunner.readNotes("skills/worldedit/run.py", skills, () -> cards).get("ok").getAsBoolean());
	}
}
