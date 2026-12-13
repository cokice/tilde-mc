package io.github.cokice.tilde.agent;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Turns "this command failed, then this one passed" into a short, reusable correction such as sharpnes → sharpness. */
public final class Corrections {
	private static final String DELIMITERS = " ,[]{}=:\"'()";
	private static final int MAX_PART = 120;

	private Corrections() {
	}

	public record Fix(String wrong, String right) {
	}

	/**
	 * The differing part of two commands, widened to whole tokens. Null when they are not a small edit of the same
	 * command: different command, nothing removed (only something added, e.g. a missing argument), or something
	 * removed without a replacement (the model gave up on that part rather than fixing it).
	 */
	public static @Nullable Fix diff(final String failed, final String passed) {
		String wrong = Danger.normalize(failed);
		String right = Danger.normalize(passed);
		List<String> wrongTokens = Danger.tokenize(wrong);
		List<String> rightTokens = Danger.tokenize(right);
		if (wrongTokens.isEmpty() || rightTokens.isEmpty() || !wrongTokens.getFirst().equals(rightTokens.getFirst())) {
			return null;
		}
		int min = Math.min(wrong.length(), right.length());
		int prefix = 0;
		while (prefix < min && wrong.charAt(prefix) == right.charAt(prefix)) {
			prefix++;
		}
		int suffix = 0;
		while (suffix < min - prefix && wrong.charAt(wrong.length() - 1 - suffix) == right.charAt(right.length() - 1 - suffix)) {
			suffix++;
		}
		if (prefix + suffix < 0.6 * min) {
			return null; // mostly different: a new command, not a fix of the old one
		}
		int wrongStart = prefix;
		int rightStart = prefix;
		int wrongEnd = wrong.length() - suffix;
		int rightEnd = right.length() - suffix;
		String removed = wrong.substring(wrongStart, wrongEnd);
		String added = right.substring(rightStart, rightEnd);
		// A pure insertion or deletion inside one token is a typo fix (sharpnes → sharpness, smiteee → smite).
		// Across token boundaries it is not: removing whole arguments drops the broken part instead of fixing it,
		// adding whole arguments completes an unfinished command.
		if (added.isEmpty() && removed.chars().anyMatch(c -> DELIMITERS.indexOf(c) >= 0)) {
			return null;
		}
		if (removed.isEmpty() && added.chars().anyMatch(c -> DELIMITERS.indexOf(c) >= 0)) {
			return null;
		}
		// The shared prefix/suffix are identical in both strings, so both sides widen in step.
		while (wrongStart > 0 && DELIMITERS.indexOf(wrong.charAt(wrongStart - 1)) < 0) {
			wrongStart--;
			rightStart--;
		}
		while (wrongEnd < wrong.length() && DELIMITERS.indexOf(wrong.charAt(wrongEnd)) < 0) {
			wrongEnd++;
			rightEnd++;
		}
		String wrongPart = wrong.substring(wrongStart, wrongEnd).strip();
		String rightPart = right.substring(rightStart, rightEnd).strip();
		if (wrongPart.isEmpty() || rightPart.isEmpty() || wrongPart.equals(rightPart) || wrongPart.length() > MAX_PART || rightPart.length() > MAX_PART) {
			return null;
		}
		return new Fix(wrongPart, rightPart);
	}
}
