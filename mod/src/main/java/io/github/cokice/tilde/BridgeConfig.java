package io.github.cokice.tilde;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Settings stored in {@code <gameDir>/tilde/config.json}. Missing keys fall back to defaults and the file is
 * rewritten so users can see every option.
 */
public final class BridgeConfig {
	/**
	 * The local HTTP interface for automated tests (tools/smoke_test.py). Off for players: no port is opened and no
	 * token file is written. When on, it listens on 127.0.0.1:{@code port} and needs the token in {@code tilde/token}.
	 */
	public boolean testApi = false;
	public int port = 25599;
	public int maxRegionBlocks = 32768;
	public int undoHistory = 20;
	public int mainThreadTimeoutMs = 10000;
	public int reloadTimeoutMs = 60000;
	/** DeepSeek settings for the in-game /ai assistant. The key may also come from the DEEPSEEK_API_KEY environment variable. */
	public String deepseekApiKey = "";
	public String deepseekBaseUrl = "https://api.deepseek.com";
	public String deepseekModel = "deepseek-flash";
	/**
	 * How hard the model thinks before answering: "none" (thinking mode off; the API's default is on), "low", "high"
	 * or "max" (thinking mode on with that reasoning_effort).
	 */
	public String reasoningEffort = "none";
	public int agentMaxSteps = 40;
	public int confirmTimeoutSeconds = 120;
	/** Backups of the world made before the first world-changing command per session, kept per world. */
	public int backupsKeep = 5;
	/**
	 * When the assistant asks before running something: "manual" = every world-changing command, "auto" = only
	 * dangerous ones, "bypass" = never (backups and undo still apply).
	 */
	public String permissionMode = "auto";

	public static final java.util.List<String> PERMISSION_MODES = java.util.List.of("manual", "auto", "bypass");
	/** DeepSeek's levels; the API maps others onto these (minimal → low, medium/xhigh → high, ultra → max). */
	public static final java.util.List<String> REASONING_EFFORTS = java.util.List.of("none", "low", "high", "max");

	private @org.jspecify.annotations.Nullable String token;

	public static BridgeConfig load() {
		BridgeConfig config = new BridgeConfig();
		Path file = BridgePaths.configFile();
		try {
			if (Files.exists(file)) {
				JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
				config.testApi = Json.getBool(json, "test_api", config.testApi);
				config.port = Json.getInt(json, "port", config.port);
				config.maxRegionBlocks = Json.getInt(json, "max_region_blocks", config.maxRegionBlocks);
				config.undoHistory = Json.getInt(json, "undo_history", config.undoHistory);
				config.mainThreadTimeoutMs = Json.getInt(json, "main_thread_timeout_ms", config.mainThreadTimeoutMs);
				config.reloadTimeoutMs = Json.getInt(json, "reload_timeout_ms", config.reloadTimeoutMs);
				config.deepseekApiKey = Json.getString(json, "deepseek_api_key", config.deepseekApiKey);
				config.deepseekBaseUrl = Json.getString(json, "deepseek_base_url", config.deepseekBaseUrl);
				config.deepseekModel = Json.getString(json, "deepseek_model", config.deepseekModel);
				String effort = Json.getString(json, "deepseek_reasoning_effort", config.reasoningEffort);
				config.reasoningEffort = REASONING_EFFORTS.contains(effort) ? effort : "none";
				config.agentMaxSteps = Json.getInt(json, "agent_max_steps", config.agentMaxSteps);
				config.confirmTimeoutSeconds = Json.getInt(json, "confirm_timeout_seconds", config.confirmTimeoutSeconds);
				config.backupsKeep = Json.getInt(json, "backups_keep", config.backupsKeep);
				String mode = Json.getString(json, "permission_mode", config.permissionMode);
				config.permissionMode = PERMISSION_MODES.contains(mode) ? mode : "auto";
			}
			config.save();
		} catch (Exception e) {
			Tilde.LOGGER.error("Failed to read {}, using defaults", file, e);
		}
		return config;
	}

	/** Rewrites the file, keeping keys this version does not know about. */
	public void save() throws IOException {
		Path file = BridgePaths.configFile();
		JsonObject json = new JsonObject();
		if (Files.exists(file)) {
			try {
				json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
			} catch (RuntimeException e) {
				Tilde.LOGGER.warn("Overwriting unreadable {}", file);
			}
		}
		json.addProperty("test_api", this.testApi);
		json.addProperty("port", this.port);
		json.addProperty("max_region_blocks", this.maxRegionBlocks);
		json.addProperty("undo_history", this.undoHistory);
		json.addProperty("main_thread_timeout_ms", this.mainThreadTimeoutMs);
		json.addProperty("reload_timeout_ms", this.reloadTimeoutMs);
		json.addProperty("deepseek_api_key", this.deepseekApiKey);
		json.addProperty("deepseek_base_url", this.deepseekBaseUrl);
		json.addProperty("deepseek_model", this.deepseekModel);
		json.addProperty("deepseek_reasoning_effort", this.reasoningEffort);
		json.addProperty("agent_max_steps", this.agentMaxSteps);
		json.addProperty("confirm_timeout_seconds", this.confirmTimeoutSeconds);
		json.addProperty("backups_keep", this.backupsKeep);
		json.addProperty("permission_mode", this.permissionMode);
		Json.writeAtomically(file, json);
	}

	/** The test interface's bearer token, created on first use. */
	public synchronized String token() {
		if (this.token == null) {
			this.token = loadOrCreateToken();
		}
		return this.token;
	}

	public String apiKey() {
		if (!this.deepseekApiKey.isBlank()) {
			return this.deepseekApiKey.strip();
		}
		String env = System.getenv("DEEPSEEK_API_KEY");
		return env == null ? "" : env.strip();
	}

	public boolean thinking() {
		return !"none".equals(this.reasoningEffort);
	}

	private static String loadOrCreateToken() {
		Path file = BridgePaths.tokenFile();
		try {
			if (Files.exists(file)) {
				String existing = Files.readString(file, StandardCharsets.UTF_8).trim();
				if (existing.length() >= 32) {
					return existing;
				}
			}
			byte[] bytes = new byte[32];
			new SecureRandom().nextBytes(bytes);
			String token = HexFormat.of().formatHex(bytes);
			Files.createDirectories(file.getParent());
			Files.writeString(file, token, StandardCharsets.UTF_8);
			return token;
		} catch (IOException e) {
			throw new IllegalStateException("Cannot read or create " + file, e);
		}
	}
}
