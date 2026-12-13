package io.github.cokice.tilde.client.voice;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.cokice.tilde.BridgeConfig;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeepSeekAsrTest {
	private HttpServer server;
	private final AtomicReference<Request> last = new AtomicReference<>();
	private final AtomicInteger requests = new AtomicInteger();

	private record Request(String method, String path, String auth, String contentType, byte[] data) {
	}

	private DeepSeekAsr mock(final int status, final String body) throws IOException, VoiceInput.Failure {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", exchange -> {
			try (exchange) {
				this.requests.incrementAndGet();
				var headers = exchange.getRequestHeaders();
				this.last.set(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
					headers.getFirst("Authorization"), headers.getFirst("Content-Type"), exchange.getRequestBody().readAllBytes()));
				byte[] response = body.getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(status, response.length);
				exchange.getResponseBody().write(response);
			}
		});
		this.server.start();
		BridgeConfig config = new BridgeConfig();
		config.deepseekBaseUrl = "http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1/";
		config.deepseekApiKey = "test-only";
		return new DeepSeekAsr(config);
	}

	@AfterEach
	void closeServer() {
		if (this.server != null) {
			this.server.stop(0);
		}
	}

	@Test
	void usesConfiguredHostAndOnlyOneVersionPrefix() throws Exception {
		assertEquals("https://api.deepseek.com/v1/tools/asr", DeepSeekAsr.endpoint(new BridgeConfig().deepseekBaseUrl).toString());
		assertEquals("https://proxy.example/api/v1/tools/asr", DeepSeekAsr.endpoint("https://proxy.example/api/v1///").toString());
	}

	@ParameterizedTest
	@ValueSource(strings = {"http://example.org", "ftp://localhost", "https://user:password@example.com", "not a url",
		"https://api.example.org/?secret=123", "https://example.org#secret"})
	void rejectsUnsafeDestinationBeforeOpeningMic(final String url) {
		BridgeConfig config = new BridgeConfig();
		config.deepseekApiKey = "test-only";
		config.deepseekBaseUrl = url;
		var error = assertThrows(VoiceInput.Failure.class, () -> new DeepSeekAsr(config));
		assertFalse(error.getMessage().contains(url));
	}

	@Test
	void sendsOneBinaryMultipartFileAndReturnsSingleLineDraft() throws Exception {
		var api = this.mock(200, "{\"text\":\"  帮我\\r\\n种树。\\t§  \",\"duration_ms\":453}");
		byte[] wav = {82, 73, 70, 70, 0, -1, 13, 10, -128, 50};
		assertEquals("帮我 种树。", api.transcribe(wav));
		assertEquals(1, this.requests.get());
		Request req = this.last.get();
		assertEquals("POST", req.method);
		assertEquals("/v1/tools/asr", req.path);
		assertEquals("Bearer test-only", req.auth);
		String prefix = "multipart/form-data; boundary=";
		assertTrue(req.contentType.startsWith(prefix));
		String boundary = req.contentType.substring(prefix.length());
		String payload = new String(req.data, StandardCharsets.ISO_8859_1);
		assertTrue(payload.startsWith("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\""
			+ "\r\nContent-Type: audio/wav\r\n\r\n"));
		String trailer = "\r\n--" + boundary + "--\r\n";
		assertTrue(payload.endsWith(trailer));
		assertArrayEquals(wav, Arrays.copyOfRange(req.data, payload.indexOf("\r\n\r\n") + 4, req.data.length - trailer.length()));
	}

	@ParameterizedTest
	@ValueSource(ints = {400, 401, 402, 403, 404, 408, 413, 429, 500, 503, 504})
	void errorsNeverEchoSecretsOrRetry(final int status) throws Exception {
		var api = this.mock(status, "Bearer test-only");
		var error = assertThrows(VoiceInput.Failure.class, () -> api.transcribe(new byte[]{1}));
		assertTrue(error.getMessage().contains("HTTP " + status));
		assertFalse(error.getMessage().contains("test-only"));
		assertEquals(1, this.requests.get());
	}

	@ParameterizedTest
	@ValueSource(strings = {"{}", "{\"text\":null}", "{\"text\":true}", "{\"text\":\"  \"}", "invalid", "[]"})
	void emptyOrMalformedRepliesCannotBeInserted(final String body) throws Exception {
		var api = this.mock(200, body);
		assertThrows(VoiceInput.Failure.class, () -> api.transcribe(new byte[]{1}));
	}
}
