package io.github.cokice.tilde.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import io.github.cokice.tilde.BridgeConfig;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class ChatStreamTest {
	@Test
	@Timeout(15)
	void firstTextIsVisibleBeforeServerFinishesAndOnlyTextIsForwarded() throws Exception {
		var first = new CountDownLatch(1);
		var streamed = new AtomicBoolean();
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/chat/completions", exchange -> {
			var request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
			exchange.sendResponseHeaders(200, 0);
			try (var out = exchange.getResponseBody()) {
				out.write("""
					: keep-alive

					data: {"choices":[{"delta":{"reasoning_content":"分析","content":null},"finish_reason":null}]}

					data: {"choices":[{"delta":{"content":"你好"},"finish_reason":null}]}

					""".getBytes(StandardCharsets.UTF_8));
				out.flush();
				streamed.set(request.getAsJsonObject().get("stream").getAsBoolean() && first.await(5, TimeUnit.SECONDS));
				out.write("""
					data: {"choices":[{"delta":{"content":"！"},"finish_reason":"stop"}]}

					data: {"choices":[],"usage":{"completion_tokens":3}}

					data: [DONE]

					""".getBytes(StandardCharsets.UTF_8));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		server.start();
		try {
			var config = new BridgeConfig();
			config.deepseekApiKey = "fixture";
			config.deepseekBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			StringBuilder visible = new StringBuilder();
			var response = new DeepSeekClient(config).chat(new JsonArray(), new JsonArray(), text -> {
				if (visible.append(text).toString().equals("你好")) {
					first.countDown();
				}
			});
			assertTrue(streamed.get());
			assertEquals("你好！", visible.toString());
			assertEquals(visible.toString(), response.message().get("content").getAsString());
			assertEquals("分析", response.message().get("reasoning_content").getAsString());
			assertEquals(3, response.usage().get("completion_tokens").getAsInt());
		} finally {
			server.stop(0);
		}
	}

	private static String toolChunk(final String calls) {
		return "data: {\"choices\":[{\"delta\":{\"tool_calls\":[" + calls + "]}}]}";
	}

	@Test
	void reconstructsInterleavedCallsWithoutLeakingPartialArguments() throws Exception {
		var stream = new ChatStream(text -> { throw new AssertionError(text); });
		stream.onNext(toolChunk("""
			{"index":0,"id":"a","function":{"name":"inspect","arguments":"{"}},
			{"index":1,"id":"b","function":{"name":"suggest","arguments":"{"}}
			"""));
		stream.onNext(toolChunk("""
			{"index":1,"function":{"arguments":"\\"command\\":\\"time\\"}"}},
			{"index":0,"function":{"arguments":"}"}}
			"""));
		stream.onNext("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}");
		stream.onNext("data: [DONE]");
		var calls = stream.reply().message().getAsJsonArray("tool_calls");
		assertEquals(2, calls.size());
		assertEquals("{}", calls.get(0).getAsJsonObject().getAsJsonObject("function").get("arguments").getAsString());
		assertEquals("{\"command\":\"time\"}", calls.get(1).getAsJsonObject().getAsJsonObject("function").get("arguments").getAsString());
		assertFalse(calls.get(1).getAsJsonObject().has("index"));
	}

	@Test
	void neverReturnsToolsFromTruncatedOrMalformedStreams() {
		for (String ending : new String[] {"", "data: [DONE]", "data: invalid\ndata: [DONE]"}) {
			var stream = new ChatStream(text -> { throw new AssertionError(text); });
			stream.onNext(toolChunk("""
				{"index":0,"id":"a","function":{"name":"run","arguments":"{"}}
				"""));
			stream.onNext("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}");
			ending.lines().forEach(stream::onNext);
			assertThrows(DeepSeekClient.ApiException.class, stream::reply);
		}
	}
}
