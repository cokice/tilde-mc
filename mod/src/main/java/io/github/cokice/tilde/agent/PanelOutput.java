package io.github.cokice.tilde.agent;

import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;

/** Sends one request's progress to the player's AI panel as events. The client decides how to show them. */
public final class PanelOutput implements AgentSession.Output {
	private final Tilde bridge;
	private final String player;
	private final String request;
	private final UndoSummary undo = new UndoSummary();

	public PanelOutput(final Tilde bridge, final String player, final String request) {
		this.bridge = bridge;
		this.player = player;
		this.request = request;
	}

	private void send(final JsonObject event) {
		PanelChannel.send(this.bridge, this.player, event);
	}

	private static JsonObject event(final String type) {
		JsonObject event = new JsonObject();
		event.addProperty("type", type);
		return event;
	}

	@Override
	public void thinking() {
		JsonObject event = event("status");
		event.addProperty("thinking", true);
		this.send(event);
	}

	@Override
	public java.util.function.Consumer<String> stream() {
		return text -> {
			JsonObject event = event("delta");
			event.addProperty("text", text);
			this.send(event);
		};
	}

	@Override
	public void working(final String activity) {
		JsonObject event = event("status");
		event.addProperty("text", activity);
		this.send(event);
	}

	@Override
	public void step(final String line, final JsonObject result) {
		JsonObject event = event("step");
		event.addProperty("line", line);
		event.addProperty("ok", Json.getBool(result, "ok", true));
		String detail = ChatOutput.detail(result);
		if (!detail.isEmpty()) {
			event.addProperty("detail", detail);
		}
		synchronized (this.undo) {
			this.undo.step(result);
		}
		this.send(event);
	}

	@Override
	public void said(final String text) {
		JsonObject event = event("said");
		event.addProperty("text", ChatOutput.plain(text));
		this.send(event);
	}

	@Override
	public void thought(final String text) {
		JsonObject event = event("thought");
		event.addProperty("text", text.length() > 1500 ? text.substring(0, 1500) + "…" : text);
		this.send(event);
	}

	@Override
	public void memory(final String text, final String undoToken) {
		JsonObject event = event("memory");
		event.addProperty("text", text);
		event.addProperty("undo", undoToken);
		this.send(event);
	}

	@Override
	public void notice(final String text) {
		JsonObject event = event("notice");
		event.addProperty("text", text);
		this.send(event);
	}

	@Override
	public void usage(final Usage usage) {
		JsonObject event = event("usage");
		event.add("usage", usage.toJson());
		this.send(event);
	}

	@Override
	public void reply(final String text) {
		JsonObject event = event("reply");
		event.addProperty("text", ChatOutput.plain(text));
		this.addUndo(event);
		this.send(event);
	}

	@Override
	public void error(final String text) {
		JsonObject event = event("error");
		event.addProperty("text", text);
		event.addProperty("retry", this.request);
		this.addUndo(event);
		this.send(event);
	}

	private void addUndo(final JsonObject event) {
		synchronized (this.undo) {
			var ids = this.undo.ids();
			if (!ids.isEmpty()) {
				event.add("undo_ids", Json.strings(ids));
				var total = this.undo.total();
				event.addProperty("changed_blocks", total.blocks());
				event.addProperty("undo_summary", total.describe(false));
			}
		}
	}
}
