package io.github.cokice.tilde.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.Json;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

/** DeepSeek SSE. Only visible text is forwarded before the complete response has been validated. */
final class ChatStream implements Flow.Subscriber<String> {
	private final Consumer<String> display;
	private final StringBuilder content = new StringBuilder();
	private final StringBuilder reasoning = new StringBuilder();
	private final Map<Integer, Call> calls = new TreeMap<>();
	private JsonObject usage = new JsonObject();
	private String finish = "";
	private boolean done;
	private boolean invalid;
	private long lastUpdate;
	private int sent;

	private static final class Call {
		String id = "";
		String name = "";
		final StringBuilder arguments = new StringBuilder();
	}

	ChatStream(final Consumer<String> display) {
		this.display = display;
	}

	@Override
	public void onSubscribe(final Flow.Subscription subscription) {
		subscription.request(Long.MAX_VALUE);
	}

	@Override
	public void onNext(final String line) {
		if (!line.startsWith("data:") || this.invalid) {
			return; // includes SSE comments and blank keep-alives
		}
		String data = line.substring(5).strip();
		if (data.equals("[DONE]")) {
			this.done = true;
			return;
		}
		try {
			JsonObject chunk = JsonParser.parseString(data).getAsJsonObject();
			if (this.done || chunk.has("error")) {
				this.invalid = true;
				return;
			}
			if (chunk.has("usage") && chunk.get("usage").isJsonObject()) {
				this.usage = chunk.getAsJsonObject("usage");
			}
			JsonArray choices = chunk.getAsJsonArray("choices");
			if (choices.isEmpty()) {
				return;
			}
			JsonObject choice = choices.get(0).getAsJsonObject();
			this.finish = Json.getString(choice, "finish_reason", this.finish);
			if (!choice.has("delta") || !choice.get("delta").isJsonObject()) {
				return;
			}
			JsonObject delta = choice.getAsJsonObject("delta");
			this.reasoning.append(Json.getString(delta, "reasoning_content", ""));
			this.content.append(Json.getString(delta, "content", ""));
			if (delta.has("tool_calls") && delta.get("tool_calls").isJsonArray()) {
				for (var value : delta.getAsJsonArray("tool_calls")) {
					JsonObject part = value.getAsJsonObject();
					int index = part.get("index").getAsInt();
					Call call = this.calls.computeIfAbsent(index, k -> new Call());
					call.id += Json.getString(part, "id", "");
					if (part.has("function") && part.get("function").isJsonObject()) {
						JsonObject function = part.getAsJsonObject("function");
						call.name += Json.getString(function, "name", "");
						call.arguments.append(Json.getString(function, "arguments", ""));
					}
				}
			}
			// Send the first chunk immediately and batch the rest to at most one per game tick.
			long now = System.nanoTime();
			if (this.sent == 0 || now - this.lastUpdate >= 50_000_000L) {
				this.flush(now);
			}
		} catch (RuntimeException e) {
			this.invalid = true;
		}
	}

	private void flush(final long now) {
		if (this.calls.isEmpty() && this.content.length() > this.sent
			&& !Character.isHighSurrogate(this.content.charAt(this.content.length() - 1))) {
			this.display.accept(this.content.substring(this.sent));
			this.sent = this.content.length();
			this.lastUpdate = now;
		}
	}

	@Override
	public void onError(final Throwable error) {
		this.invalid = true;
	}

	@Override
	public void onComplete() {
	}

	DeepSeekClient.Reply reply() throws DeepSeekClient.ApiException {
		if (this.invalid || !this.done || !(this.calls.isEmpty() ? "stop" : "tool_calls").equals(this.finish)) {
			throw new DeepSeekClient.ApiException("回复中断或不完整，未执行本轮未完成的工具调用。请重试");
		}
		JsonObject message = new JsonObject();
		message.addProperty("role", "assistant");
		message.addProperty("content", this.content.toString());
		message.addProperty("reasoning_content", this.reasoning.toString());
		JsonArray tools = new JsonArray();
		for (var item : this.calls.entrySet()) {
			Call call = item.getValue();
			if (item.getKey() != tools.size() || call.id.isBlank() || call.name.isBlank() || !validArguments(call.arguments.toString())) {
				throw new DeepSeekClient.ApiException("工具调用参数不完整，已取消本轮操作");
			}
			JsonObject tool = new JsonObject();
			tool.addProperty("id", call.id);
			tool.addProperty("type", "function");
			JsonObject function = new JsonObject();
			function.addProperty("name", call.name);
			function.addProperty("arguments", call.arguments.toString());
			tool.add("function", function);
			tools.add(tool);
		}
		if (!tools.isEmpty()) {
			message.add("tool_calls", tools);
		}
		this.flush(System.nanoTime());
		return new DeepSeekClient.Reply(message, this.usage);
	}

	private static boolean validArguments(final String arguments) {
		try {
			return JsonParser.parseString(arguments).isJsonObject();
		} catch (RuntimeException e) {
			return false;
		}
	}
}
