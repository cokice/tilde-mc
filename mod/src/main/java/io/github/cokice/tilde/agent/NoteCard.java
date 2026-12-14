package io.github.cokice.tilde.agent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A reference card ({@code notes/**.md}) split into its front matter and body. The front matter uses the same shape as
 * Agent Skills ({@code ---}, then {@code name:} and {@code description:} lines, then {@code ---}), so card authors can
 * use a format they already know. Only one-line {@code key: value} pairs are read; anything else in the block is
 * ignored. A card without front matter is all body. The content stays reference material, never instructions.
 */
record NoteCard(Map<String, String> fields, String body) {
	/** Longest description shown in the system prompt; cards come from other mods, so keep their text short. */
	static final int MAX_DESCRIPTION = 100;
	/** Raw UTF-16 units through the closing marker, before normalizing CRLF and excluding the optional BOM. */
	static final int MAX_FRONT_MATTER = 4096;

	static NoteCard parse(final String text) {
		String source = text.startsWith("\uFEFF") ? text.substring(1) : text;
		if (!source.startsWith("---\n") && !source.startsWith("---\r\n")) {
			return new NoteCard(Map.of(), source);
		}
		Map<String, String> fields = new LinkedHashMap<>();
		int start = source.indexOf('\n') + 1;
		while (start < source.length() && start < MAX_FRONT_MATTER) {
			int newline = source.indexOf('\n', start);
			int end = newline < 0 ? source.length() : newline;
			if (end > start && source.charAt(end - 1) == '\r') {
				end--;
			}
			if (end > MAX_FRONT_MATTER) {
				break;
			}
			String line = source.substring(start, end);
			if (line.strip().equals("---")) {
				if (fields.isEmpty()) {
					break; // Markdown horizontal rules, not a metadata block.
				}
				String body = newline < 0 ? "" : source.substring(newline + 1).replace("\r\n", "\n");
				return new NoteCard(Map.copyOf(fields), body.startsWith("\n") ? body.substring(1) : body);
			}
			if (newline < 0) {
				break;
			}
			start = newline + 1;
			int colon = line.indexOf(':');
			if (colon <= 0 || Character.isWhitespace(line.charAt(0))) {
				continue;
			}
			String key = line.substring(0, colon).strip();
			if (key.matches("[A-Za-z][A-Za-z0-9_-]*")) {
				fields.putIfAbsent(key, unquote(line.substring(colon + 1).strip()));
			}
		}
		return new NoteCard(Map.of(), source);
	}

	/** The card's description as one short line for the system prompt; empty when it has none. */
	String description() {
		String text = this.fields.getOrDefault("description", "");
		return text.matches("[>|][+-]?") ? "" : oneLine(text, MAX_DESCRIPTION);
	}

	static String oneLine(final String text, final int limit) {
		return clip(text.replaceAll("(?U)[\\s\\p{Cc}]+", " ").strip(), limit);
	}

	static String clip(final String text, final int limit) {
		if (text.codePointCount(0, text.length()) <= limit) {
			return text;
		}
		return text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
	}

	private static String unquote(final String value) {
		if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"))) {
			return value.substring(1, value.length() - 1);
		}
		return value;
	}
}
