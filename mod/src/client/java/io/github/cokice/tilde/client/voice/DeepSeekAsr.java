package io.github.cokice.tilde.client.voice;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import io.github.cokice.tilde.BridgeConfig;
import io.github.cokice.tilde.BridgePaths;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/** Direct client-side ASR. Never forward a recording or the local key through the game server. */
final class DeepSeekAsr {
	private final URI endpoint;
	private final String key;

	DeepSeekAsr(final BridgeConfig config) throws VoiceInput.Failure {
		this.endpoint = endpoint(config.deepseekBaseUrl);
		this.key = config.apiKey();
		if (this.key.isBlank()) {
			throw new VoiceInput.Failure("请在本机 " + BridgePaths.displayRoot() + "/config.json 里填写 deepseek_api_key 并重启游戏");
		}
	}

	static URI endpoint(final String baseUrl) throws VoiceInput.Failure {
		String base = baseUrl.strip().replaceAll("/+$", "");
		try {
			URI uri = URI.create(base + (base.endsWith("/v1") ? "" : "/v1") + "/tools/asr");
			String host = uri.getHost();
			boolean local = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
			if (host != null && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
				&& ("https".equalsIgnoreCase(uri.getScheme()) || local && "http".equalsIgnoreCase(uri.getScheme()))) {
				return uri;
			}
		} catch (IllegalArgumentException ignored) {
			// A malformed URL may contain credentials. Never include it in an error.
		}
		throw new VoiceInput.Failure("请检查 deepseek_base_url，语音识别需要 HTTPS 或本机地址");
	}

	// Lazily created on the worker. Do not follow redirects to a different service.
	private static final class Transport {
		static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	}

	String transcribe(final byte[] wav) throws VoiceInput.Failure, InterruptedException {
		String boundary = "tilde-" + UUID.randomUUID();
		String header = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\""
			+ "\r\nContent-Type: audio/wav\r\n\r\n";
		HttpResponse<String> response;
		try {
			HttpRequest request = HttpRequest.newBuilder(this.endpoint)
				.timeout(Duration.ofSeconds(60))
				.header("Authorization", "Bearer " + this.key)
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.POST(BodyPublishers.concat(BodyPublishers.ofString(header), BodyPublishers.ofByteArray(wav),
					BodyPublishers.ofString("\r\n--" + boundary + "--\r\n")))
				.build();
			response = Transport.HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (HttpTimeoutException e) {
			throw new VoiceInput.Failure("语音识别超时，请稍后重试");
		} catch (IOException e) {
			throw new VoiceInput.Failure("连不上语音识别服务，请检查网络和 deepseek_base_url");
		} catch (IllegalArgumentException e) {
			throw new VoiceInput.Failure("请检查本机 DeepSeek 地址和密钥格式");
		}
		if (response.statusCode() != 200) {
			// Never display a proxy's response body. It may echo request data.
			String reason = switch (response.statusCode()) {
				case 400, 413 -> "录音格式或大小不受支持";
				case 401, 403 -> "请检查本机 DeepSeek 密钥和权限";
				case 402 -> "DeepSeek 账户余额不足";
				case 404, 405 -> "请确认所配置的接口支持 /v1/tools/asr";
				case 408, 504 -> "请求超时，请稍后重试";
				case 429, 503 -> "服务繁忙，请稍后重试";
				default -> "请检查服务状态";
			};
			throw new VoiceInput.Failure("语音识别失败（HTTP " + response.statusCode() + "）" + reason);
		}
		try {
			JsonElement text = JsonParser.parseString(response.body()).getAsJsonObject().get("text");
			if (text != null && text.isJsonPrimitive() && text.getAsJsonPrimitive().isString()) {
				String draft = text.getAsString().replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").replace("§", "").strip();
				if (draft.isEmpty()) {
					throw new VoiceInput.Failure("没听清，请靠近麦克风再试一次");
				}
				return draft;
			}
		} catch (RuntimeException ignored) {
			// The configured base URL may be a chat-only proxy.
		}
		throw new VoiceInput.Failure("语音识别返回格式异常，请检查 deepseek_base_url");
	}
}
