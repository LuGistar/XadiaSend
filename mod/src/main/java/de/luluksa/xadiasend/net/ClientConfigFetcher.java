package de.luluksa.xadiasend.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.luluksa.xadiasend.config.ServerAddress;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fetches server-side settings ({@code GET /api/v1/client/config}) on its own background thread, so players
 * do not have to configure the tracked server address. The last received address is cached on disk and used
 * at the next start until the backend answers again.
 */
public final class ClientConfigFetcher {
	public static final String PATH = "/api/v1/client/config";
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");
	private static final Duration CONFIG_PROBLEM_DELAY = Duration.ofSeconds(60);

	/** Outcome of one request. */
	public sealed interface Result {
		record Found(ServerAddress address) implements Result {
		}

		/** The backend answered but has no (valid) server address configured. */
		record NotConfigured(String reason) implements Result {
		}

		/** Try again later; {@code configProblem} means the token or URL is wrong (401/403/3xx). */
		record Retry(String reason, boolean configProblem) implements Result {
		}
	}

	private ClientConfigFetcher() {
	}

	public static Result fetchOnce(BackendTransport transport) throws InterruptedException {
		BackendTransport.Response response;
		try {
			response = transport.get(PATH);
		} catch (IOException e) {
			return new Result.Retry("backend unreachable: " + e.getMessage(), false);
		}
		int status = response.status();
		if (status != 200) {
			boolean configProblem = RetryPolicy.classify(status, response.body()) == RetryPolicy.Outcome.CONFIG_PROBLEM;
			return new Result.Retry("HTTP " + status, configProblem);
		}
		String raw;
		try {
			JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
			JsonElement value = json.get("server_address");
			if (value == null || value.isJsonNull()) {
				return new Result.NotConfigured("backend has no MINECRAFT_SERVER_ADDRESS configured");
			}
			raw = value.getAsString();
		} catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
			// Not the backend's JSON (e.g. a proxy page): treat like an unreachable backend.
			return new Result.Retry("unexpected response body", false);
		}
		return ServerAddress.parse(raw)
				.<Result>map(Result.Found::new)
				.orElseGet(() -> new Result.NotConfigured("backend announced an invalid server address: " + raw));
	}

	/** Starts the daemon thread; {@code onAddress} is called on that thread once an address is known. */
	public static Thread start(BackendTransport transport, Path cacheFile, Consumer<ServerAddress> onAddress) {
		Thread thread = new Thread(() -> run(transport, cacheFile, onAddress), "XadiaSend-Config");
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	private static void run(BackendTransport transport, Path cacheFile, Consumer<ServerAddress> onAddress) {
		int failures = 0;
		try {
			while (true) {
				Result result = fetchOnce(transport);
				switch (result) {
					case Result.Found found -> {
						LOG.info("[XadiaSend] Tracked server announced by backend: {}", found.address());
						writeCache(cacheFile, found.address());
						onAddress.accept(found.address());
						return;
					}
					case Result.NotConfigured notConfigured -> {
						LOG.warn("[XadiaSend] {}; set \"serverAddress\" in config/xadiasend.json or ask the admin",
								notConfigured.reason());
						return;
					}
					case Result.Retry retry -> {
						failures++;
						if (failures == 1 || retry.configProblem()) {
							LOG.warn("[XadiaSend] Could not load server address from backend ({}){}; retrying",
									retry.reason(), retry.configProblem() ? " - check \"apiToken\" and \"backendUrl\"" : "");
						}
						Thread.sleep((retry.configProblem() ? CONFIG_PROBLEM_DELAY : RetryPolicy.delayAfter(failures))
								.toMillis());
					}
				}
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException e) {
			LOG.error("[XadiaSend] Loading the server address from the backend failed", e);
		}
	}

	/** Address received at an earlier start, if any. */
	public static Optional<ServerAddress> readCache(Path cacheFile) {
		try {
			return Files.exists(cacheFile)
					? ServerAddress.parse(Files.readString(cacheFile, StandardCharsets.UTF_8))
					: Optional.empty();
		} catch (IOException | RuntimeException e) {
			return Optional.empty();
		}
	}

	static void writeCache(Path cacheFile, ServerAddress address) {
		try {
			Files.createDirectories(cacheFile.getParent());
			Files.writeString(cacheFile, address.toString(), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			LOG.warn("[XadiaSend] Could not cache server address in {}: {}", cacheFile, e.getMessage());
		}
	}
}
