package io.github.cokice.tilde.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.cokice.tilde.BridgeException;
import io.github.cokice.tilde.BridgePaths;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** JSON over HTTP on 127.0.0.1 only, every request authenticated with the bearer token. */
public final class BridgeHttpServer {
	private static final int MAX_BODY_BYTES = 1 << 20;

	private final Tilde bridge;
	private final Map<String, Route> routes;
	private HttpServer server;
	private ExecutorService executor;

	public record Route(String method, Function<JsonObject, CompletableFuture<JsonObject>> handler, long timeoutMs) {
	}

	public BridgeHttpServer(final Tilde bridge, final Map<String, Route> routes) {
		this.bridge = bridge;
		this.routes = routes;
	}

	public void start(final int port) throws IOException {
		this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 16);
		AtomicInteger threads = new AtomicInteger();
		this.executor = Executors.newFixedThreadPool(4, r -> {
			Thread thread = new Thread(r, "tilde-http-" + threads.incrementAndGet());
			thread.setDaemon(true);
			return thread;
		});
		this.server.setExecutor(this.executor);
		this.server.createContext("/", this::handle);
		this.server.start();
	}

	public void stop() {
		if (this.server != null) {
			this.server.stop(0);
			this.server = null;
		}
		if (this.executor != null) {
			this.executor.shutdownNow();
			this.executor = null;
		}
	}

	private void handle(final HttpExchange exchange) throws IOException {
		try (exchange) {
			JsonObject response;
			int status = 200;
			try {
				checkHost(exchange);
				checkToken(exchange);
				String path = exchange.getRequestURI().getPath();
				Route route = this.routes.get(path);
				if (route == null) {
					throw new BridgeException("not_found", "Unknown endpoint " + path + "; available: " + this.routes.keySet(), 404);
				}
				if (!route.method().equals(exchange.getRequestMethod())) {
					throw new BridgeException("method_not_allowed", path + " expects " + route.method(), 405);
				}
				JsonObject request = "POST".equals(route.method()) ? readBody(exchange) : new JsonObject();
				response = await(route.handler().apply(request), route.timeoutMs());
			} catch (BridgeException e) {
				status = e.httpStatus();
				response = error(e.code(), e.getMessage());
			} catch (Exception e) {
				Tilde.LOGGER.error("[tilde] request failed", e);
				status = 500;
				response = error("internal_error", e.toString());
			}
			byte[] bytes = Json.COMPACT.toJson(response).getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
			exchange.sendResponseHeaders(status, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
	}

	private static JsonObject await(final CompletableFuture<JsonObject> future, final long timeoutMs) throws Exception {
		try {
			return future.get(timeoutMs, TimeUnit.MILLISECONDS);
		} catch (TimeoutException e) {
			throw new BridgeException("timeout", "The game did not finish within " + timeoutMs + " ms (lag or pause). If it had already started, the command may still take effect: inspect before retrying", 504);
		} catch (ExecutionException | CompletionException e) {
			Throwable cause = e.getCause();
			while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
				cause = cause.getCause();
			}
			if (cause instanceof BridgeException bridgeException) {
				throw bridgeException;
			}
			throw cause instanceof Exception exception ? exception : new RuntimeException(cause);
		}
	}

	/** Rejects DNS-rebinding attempts: browsers send the attacker's host name here. */
	private static void checkHost(final HttpExchange exchange) {
		String host = exchange.getRequestHeaders().getFirst("Host");
		if (host == null) {
			return;
		}
		String name = host.startsWith("[") ? host.substring(0, host.indexOf(']') + 1) : host.split(":")[0];
		if (!name.equals("127.0.0.1") && !name.equals("localhost") && !name.equals("[::1]")) {
			throw new BridgeException("bad_host", "Only local requests are accepted", 403);
		}
	}

	private void checkToken(final HttpExchange exchange) {
		String header = exchange.getRequestHeaders().getFirst("Authorization");
		String expected = "Bearer " + this.bridge.config().token();
		if (header == null || !MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
			throw new BridgeException("unauthorized", "Missing or wrong 'Authorization: Bearer <token>' (token is in .minecraft/" + BridgePaths.displayRoot() + "/token)", 401);
		}
	}

	private static JsonObject readBody(final HttpExchange exchange) throws IOException {
		try (InputStream in = exchange.getRequestBody()) {
			byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
			if (bytes.length > MAX_BODY_BYTES) {
				throw new BridgeException("too_large", "Request body over " + MAX_BODY_BYTES + " bytes", 413);
			}
			if (bytes.length == 0) {
				return new JsonObject();
			}
			try {
				return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
			} catch (JsonParseException | IllegalStateException e) {
				throw new BridgeException("bad_json", "Body must be a JSON object: " + e.getMessage());
			}
		}
	}

	private static JsonObject error(final String code, final String message) {
		JsonObject error = new JsonObject();
		error.addProperty("code", code);
		error.addProperty("message", message);
		JsonObject json = new JsonObject();
		json.addProperty("ok", false);
		json.add("error", error);
		return json;
	}
}
