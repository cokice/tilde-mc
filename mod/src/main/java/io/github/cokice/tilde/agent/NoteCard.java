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
	/** Front matter must close within this many characters, or the card counts as having none. */
	static final int MAX_FRONT_MATTER = 4096;

	static NoteCard parse(final String text) {
		String source = text.startsWith("﻿") ? text.substring(1) : text;
		String normalized = source.replace("\r\n", "\n");
		if (!normalized.startsWith("---\n")) {
			return new NoteCard(Map.of(), source);
		}
		int close = -1;
		int lineStart = 4;
		while (lineStart <= normalized.length() && lineStart <= MAX_FRONT_MATTER) {
			int lineEnd = normalized.indexOf('\n', lineStart);
			String line = normalized.substring(lineStart, lineEnd < 0 ? normalized.length() : lineEnd);
			if (line.strip().equals("---")) {
				close = lineStart;
				break;
			}
			if (lineEnd < 0) {
				break;
			}
			lineStart = lineEnd + 1;
		}
		if (close < 0) {
			return new NoteCard(Map.of(), source);
		}
		Map<String, String> fields = new LinkedHashMap<>();
		for (String line : normalized.substring(4, close).split("\n")) {
			int colon = line.indexOf(':');
			if (colon <= 0 || Character.isWhitespace(line.charAt(0))) {
				continue;
			}
			String key = line.substring(0, colon).strip();
			if (key.matches("[A-Za-z][A-Za-z0-9_-]*")) {
				fields.putIfAbsent(key, unquote(line.substring(colon + 1).strip()));
			}
		}
		int bodyStart = normalized.indexOf('\n', close);
		String body = bodyStart < 0 ? "" : normalized.substring(bodyStart + 1);
		return new NoteCard(Map.copyOf(fields), body.startsWith("\n") ? body.substring(1) : body);
	}

	/** The card's description as one short line for the system prompt; empty when it has none. */
	String description() {
		String text = this.fields.getOrDefault("description", "").replaceAll("\\s+", " ").strip();
		if (text.equals(">") || text.equals("|") || text.equals(">-") || text.equals("|-")) {
			return "";
		}
		return text.length() > MAX_DESCRIPTION ? text.substring(0, MAX_DESCRIPTION) + "…" : text;
	}

	private static String unquote(final String value) {
		if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'"))) {
			return value.substring(1, value.length() - 1);
		}
		return value;
	}
}
