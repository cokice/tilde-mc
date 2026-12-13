package io.github.cokice.tilde.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.cokice.tilde.Json;
import io.github.cokice.tilde.Tilde;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.PackRepository;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Property;

/**
 * Runs the equivalent of /reload and reports what went wrong. Function load errors are only logged by the game,
 * so a temporary log appender collects WARN/ERROR lines while the reload runs.
 */
public final class ReloadService {
	private static final Pattern FUNCTION_ID = Pattern.compile("Failed to load function ([a-z0-9_.-]+):([a-z0-9_./-]+)");
	private static final Pattern LINE = Pattern.compile("on line (\\d+)");

	private final Tilde bridge;

	public ReloadService(final Tilde bridge) {
		this.bridge = bridge;
	}

	public CompletableFuture<JsonObject> reload() {
		CollectingAppender appender = CollectingAppender.install();
		CompletableFuture<Collection<String>> started = this.bridge.onServer(server -> {
			Tilde.LOGGER.info("[AI] reloading data packs");
			Collection<String> selected = discoverPacks(server);
			// reloadResources finishes asynchronously; wait for it off the server thread.
			return server.reloadResources(selected).thenApply(v -> selected);
		}).thenCompose(f -> f);

		return started
			.orTimeout(this.bridge.config().reloadTimeoutMs, TimeUnit.MILLISECONDS)
			.handle((selected, throwable) -> {
				List<LogEvent> events = appender.uninstall();
				JsonObject result = new JsonObject();
				JsonArray functionErrors = new JsonArray();
				JsonArray otherErrors = new JsonArray();
				for (LogEvent event : events) {
					String message = event.getMessage().getFormattedMessage();
					Throwable thrown = event.getThrown();
					String detail = describe(thrown);
					Matcher function = FUNCTION_ID.matcher(message);
					if (function.find()) {
						JsonObject error = new JsonObject();
						error.addProperty("function", function.group(1) + ":" + function.group(2));
						error.addProperty("file", "data/" + function.group(1) + "/function/" + function.group(2) + ".mcfunction");
						Matcher line = LINE.matcher(detail);
						if (line.find()) {
							error.addProperty("line", Integer.parseInt(line.group(1)));
						}
						error.addProperty("message", detail);
						functionErrors.add(error);
					} else {
						JsonObject error = new JsonObject();
						error.addProperty("level", event.getLevel().name());
						error.addProperty("logger", event.getLoggerName());
						error.addProperty("message", detail.isEmpty() ? message : message + ": " + detail);
						otherErrors.add(error);
					}
				}
				result.addProperty("ok", throwable == null && functionErrors.isEmpty());
				result.addProperty("reloaded", throwable == null);
				if (throwable != null) {
					result.addProperty("reload_error", describe(throwable));
				}
				if (selected != null) {
					result.add("enabled_packs", Json.strings(selected));
				}
				result.add("function_errors", functionErrors);
				result.add("other_errors", otherErrors);
				return result;
			});
	}

	/** Same pack selection as /reload: keep the enabled packs and add newly found ones that are not disabled. */
	private static Collection<String> discoverPacks(final MinecraftServer server) {
		PackRepository repository = server.getPackRepository();
		Collection<String> current = new ArrayList<>(repository.getSelectedIds());
		repository.reload();
		Collection<String> disabled = server.getWorldData().getDataConfiguration().dataPacks().getDisabled();
		for (String pack : repository.getAvailableIds()) {
			if (!disabled.contains(pack) && !current.contains(pack)) {
				current.add(pack);
			}
		}
		return current;
	}

	private static String describe(Throwable throwable) {
		if (throwable == null) {
			return "";
		}
		// Unwrap CompletionException and friends down to the message that names the problem.
		while (throwable.getCause() != null && (throwable.getMessage() == null || throwable.getMessage().startsWith("java."))) {
			throwable = throwable.getCause();
		}
		return throwable.getMessage() == null ? throwable.getClass().getSimpleName() : throwable.getMessage();
	}

	private static final class CollectingAppender extends AbstractAppender {
		private final List<LogEvent> events = Collections.synchronizedList(new ArrayList<>());

		private CollectingAppender() {
			super("TildeReloadCollector-" + System.nanoTime(), null, null, true, Property.EMPTY_ARRAY);
		}

		static CollectingAppender install() {
			CollectingAppender appender = new CollectingAppender();
			appender.start();
			LoggerContext context = (LoggerContext) LogManager.getContext(false);
			Configuration configuration = context.getConfiguration();
			configuration.getRootLogger().addAppender(appender, Level.WARN, null);
			context.updateLoggers();
			return appender;
		}

		List<LogEvent> uninstall() {
			LoggerContext context = (LoggerContext) LogManager.getContext(false);
			context.getConfiguration().getRootLogger().removeAppender(this.getName());
			context.updateLoggers();
			this.stop();
			synchronized (this.events) {
				return new ArrayList<>(this.events);
			}
		}

		@Override
		public void append(final LogEvent event) {
			if (event.getLevel().isMoreSpecificThan(Level.WARN)) {
				this.events.add(event.toImmutable());
			}
		}
	}
}
