package io.github.cokice.tilde.client.panel;

import io.github.cokice.tilde.agent.Usage;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** What the AI panel shows. Lives for one connection; only touched on the client thread. */
final class PanelModel {
	enum Kind { USER, AI, NOTICE }

	/** {@code said}: an interim remark of the model; {@code thought}: its reasoning (deep thinking mode). */
	record Step(String line, boolean ok, @Nullable String detail, boolean said, boolean thought) {
		Step(final String line, final boolean ok, final @Nullable String detail, final boolean said) {
			this(line, ok, detail, said, false);
		}

	}

	static final class Entry {
		final Kind kind;
		String text;
		boolean error;
		/** AI entries: still working on it. */
		boolean done;
		/** Empty status while waiting for a model response. Other states have explicit feedback. */
		String status = "";
		long thinkingSince = System.nanoTime();
		final List<Step> steps = new ArrayList<>();
		boolean expanded;
		List<String> undoIds = List.of();
		String undoSummary = "";
		@Nullable String retry;
		/** Tokens this request used (arrives just before the reply). */
		@Nullable Usage usage;
		/** Memory changes the assistant made during this request, each with its own [撤销]. */
		final List<MemoryNote> memories = new ArrayList<>();

		Entry(final Kind kind, final String text) {
			this.kind = kind;
			this.text = text;
			this.done = kind != Kind.AI;
		}

		boolean thinking() {
			return !this.done && this.status.isEmpty() && this.text.isEmpty();
		}
	}

	record Confirm(String id, String command, String risk, String reason, long expiresAt) {
	}

	static final class MemoryNote {
		final String text;
		final String token;
		boolean undone;

		MemoryNote(final String text, final String token) {
			this.text = text;
			this.token = token;
		}
	}

	final List<Entry> entries = new ArrayList<>();
	@Nullable Entry current;
	@Nullable Confirm confirm;
	/** Progress of a separate /ai chat request, which has no transcript entry. */
	long chatThinkingSince;
	final List<String> history = new ArrayList<>();

	String mode = "auto";
	/** Deep thinking level: none, low, high or max. */
	String effort = "none";
	boolean keySet = true;
	boolean allowed = true;
	/** Today's tokens and request count, and the DeepSeek balance ("¥23.50", null until known). */
	Usage today = new Usage();
	int todayRequests;
	@Nullable String balance;

	boolean busy() {
		return this.current != null && !this.current.done;
	}

	/** The AI entry receiving events; created if a request started elsewhere. */
	Entry current() {
		if (this.current == null || this.current.done) {
			this.current = new Entry(Kind.AI, "");
			this.entries.add(this.current);
		}
		return this.current;
	}

	void clear() {
		this.entries.clear();
		this.history.clear();
		this.current = null;
		this.confirm = null;
		this.chatThinkingSince = 0;
	}
}
