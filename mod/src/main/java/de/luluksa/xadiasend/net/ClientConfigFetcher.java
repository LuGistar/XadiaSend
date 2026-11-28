package de.luluksa.xadiasend.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.luluksa.xadiasend.config.MenuLink;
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
 * Fetches server-side settings ({@code GET /api/v1/client/config}) on its own background thread: the tracked
 * server address (so players do not have to configure it) and the pause menu link. The last received settings
 * are cached on disk and used at the next start until the backend answers again.
 */
public final class ClientConfigFetcher {
	public static final String PATH = "/api/v1/client/config";
	/** Cache file inside the mod's data directory. */
	public static final String CACHE_FILE = "client-config.json";
	/** Cache file of older mod versions (server address only), still read as a fallback. */
	static final String LEGACY_CACHE_FILE = "server-address.txt";
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");
	private static final Duration CONFIG_PROBLEM_DELAY = Duration.ofSeconds(60);

	/** Outcome of one request. */
	public sealed interface Result {
		/** The backend answered; fields it has not configured (or sent invalid values for) are empty. */
		record Loaded(ClientSettings settings) implements Result {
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
		try {
			return new Result.Loaded(parse(response.body(), true));
		} catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
			// Not the backend's JSON (e.g. a proxy page): treat like an unreachable backend.
			return new Result.Retry("unexpected response body", false);
		}
	}

	/** Parses the endpoint's JSON; throws on anything that is not a JSON object. */
	static ClientSettings parse(String body, boolean logInvalid) {
		JsonObject json = JsonParser.parseString(body).getAsJsonObject();
		Optional<ServerAddress> address = Optional.empty();
		String rawAddress = string(json, "server_address");
		if (rawAddress != null) {
			address = ServerAddress.parse(rawAddress);
			if (address.isEmpty() && logInvalid) {
				LOG.warn("[XadiaSend] Backend announced an invalid server address: {}", rawAddress);
			}
		}
		Optional<MenuLink> link = Optional.empty();
		JsonElement rawLink = json.get("pause_menu_link");
		if (rawLink != null && rawLink.isJsonObject()) {
			JsonObject obj = rawLink.getAsJsonObject();
			String url = string(obj, "url");
			link = MenuLink.parse(url, string(obj, "label"));
			if (link.isEmpty() && logInvalid) {
				LOG.warn("[XadiaSend] Backend announced an invalid pause menu link: {}", url);
			}
		}
		return new ClientSettings(address, link);
	}

	private static String string(JsonObject json, String key) {
		JsonElement value = json.get(key);
		return value == null || !value.isJsonPrimitive() ? null : value.getAsString();
	}

	/** Starts the daemon thread; {@code onSettings} is called on that thread once the backend has answered. */
	public static Thread start(BackendTransport transport, Path dataDir, Consumer<ClientSettings> onSettings) {
		Thread thread = new Thread(() -> run(transport, dataDir, onSettings), "XadiaSend-Config");
		thread.setDaemon(true);
		thread.start();
		return thread;
	}

	private static void run(BackendTransport transport, Path dataDir, Consumer<ClientSettings> onSettings) {
		int failures = 0;
		try {
			while (true) {
				Result result = fetchOnce(transport);
				switch (result) {
					case Result.Loaded loaded -> {
						ClientSettings settings = loaded.settings();
						LOG.info("[XadiaSend] Settings from backend: server={}, pauseMenuLink={}",
								settings.serverAddress().map(ServerAddress::toString).orElse("<none>"),
								settings.pauseMenuLink().map(l -> l.url().toString()).orElse("<none>"));
						writeCache(dataDir, settings);
						onSettings.accept(settings);
						return;
					}
					case Result.Retry retry -> {
						failures++;
						if (failures == 1 || retry.configProblem()) {
							LOG.warn("[XadiaSend] Could not load settings from backend ({}){}; retrying",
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
			LOG.error("[XadiaSend] Loading the settings from the backend failed", e);
		}
	}

	/** Settings received at an earlier start; {@link ClientSettings#NONE} if there are none. */
	public static ClientSettings readCache(Path dataDir) {
		try {
			Path file = dataDir.resolve(CACHE_FILE);
			if (Files.exists(file)) {
				return parse(Files.readString(file, StandardCharsets.UTF_8), false);
			}
			Path legacy = dataDir.resolve(LEGACY_CACHE_FILE);
			if (Files.exists(legacy)) {
				return new ClientSettings(ServerAddress.parse(Files.readString(legacy, StandardCharsets.UTF_8)),
						Optional.empty());
			}
		} catch (IOException | RuntimeException e) {
			// A broken cache is not worth more than a fresh start.
		}
		return ClientSettings.NONE;
	}

	static void writeCache(Path dataDir, ClientSettings settings) {
		JsonObject json = new JsonObject();
		json.addProperty("server_address", settings.serverAddress().map(ServerAddress::toString).orElse(null));
		settings.pauseMenuLink().ifPresent(link -> {
			JsonObject obj = new JsonObject();
			obj.addProperty("url", link.url().toString());
			obj.addProperty("label", link.label());
			json.add("pause_menu_link", obj);
		});
		Path file = dataDir.resolve(CACHE_FILE);
		try {
			Files.createDirectories(dataDir);
			Files.writeString(file, json.toString(), StandardCharsets.UTF_8);
			Files.deleteIfExists(dataDir.resolve(LEGACY_CACHE_FILE));
		} catch (IOException | RuntimeException e) {
			LOG.warn("[XadiaSend] Could not cache backend settings in {}: {}", file, e.getMessage());
		}
	}
}
