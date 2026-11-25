package de.luluksa.xadiasend.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Loads {@code config/xadiasend.json}, creating it with defaults on first start, and validates it.
 * Never throws: every problem results in a disabled configuration plus human readable messages.
 */
public final class ConfigLoader {
	public static final String FILE_NAME = "xadiasend.json";
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private ConfigLoader() {
	}

	/** Result of loading: {@code config} is present only if tracking may run. */
	public record Result(Optional<ValidatedConfig> config, List<String> problems, boolean created) {
		public boolean enabled() {
			return config.isPresent();
		}
	}

	public static Result load(Path configDir) {
		return load(configDir, BuildDefaults.get());
	}

	public static Result load(Path configDir, BuildDefaults defaults) {
		Path file = configDir.resolve(FILE_NAME);
		boolean created = false;
		XadiaSendConfig raw;
		try {
			if (Files.notExists(file)) {
				Files.createDirectories(configDir);
				Files.writeString(file, GSON.toJson(new XadiaSendConfig()) + System.lineSeparator(), StandardCharsets.UTF_8);
				created = true;
				raw = new XadiaSendConfig();
			} else {
				raw = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), XadiaSendConfig.class);
				if (raw == null) {
					return disabled("Configuration file " + file + " is empty", created);
				}
			}
		} catch (IOException e) {
			return disabled("Could not read or create " + file + ": " + e.getMessage(), created);
		} catch (JsonParseException e) {
			return disabled("Configuration file " + file + " is not valid JSON: " + e.getMessage(), created);
		}
		Result result = validate(raw, defaults);
		return new Result(result.config(), result.problems(), created);
	}

	public static Result validate(XadiaSendConfig raw) {
		return validate(raw, BuildDefaults.get());
	}

	public static Result validate(XadiaSendConfig raw, BuildDefaults defaults) {
		List<String> problems = new ArrayList<>();
		if (!raw.enabled) {
			problems.add("Tracking is disabled in the configuration (\"enabled\": false)");
			return new Result(Optional.empty(), problems, false);
		}

		URI backend = null;
		String url = raw.backendUrl == null || raw.backendUrl.isBlank() ? XadiaSendConfig.DEFAULT_BACKEND_URL
				: raw.backendUrl.trim();
		try {
			backend = new URI(url);
			String scheme = backend.getScheme() == null ? "" : backend.getScheme().toLowerCase(Locale.ROOT);
			if (!scheme.equals("http") && !scheme.equals("https") || backend.getHost() == null) {
				problems.add("\"backendUrl\" must be an absolute http(s) URL, e.g. https://stats.example.com");
				backend = null;
			} else if (backend.getQuery() != null || backend.getFragment() != null) {
				problems.add("\"backendUrl\" must not contain a query or fragment");
				backend = null;
			}
		} catch (URISyntaxException e) {
			problems.add("\"backendUrl\" is not a valid URL: " + e.getMessage());
		}

		String token = raw.apiToken == null ? "" : raw.apiToken.trim();
		if (token.isEmpty()) {
			token = defaults.apiToken();
		}
		if (token.isEmpty()) {
			problems.add("\"apiToken\" is empty and this build has no built-in token - ask the backend administrator");
		} else if (token.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) {
			problems.add("\"apiToken\" contains invalid characters");
		}

		// Empty: the backend announces the server address at startup (GET /api/v1/client/config).
		Optional<ServerAddress> server = ServerAddress.parse(raw.serverAddress);
		if (raw.serverAddress != null && !raw.serverAddress.isBlank() && server.isEmpty()) {
			problems.add("\"serverAddress\" is not a valid host[:port]: " + raw.serverAddress);
		}

		checkRange(problems, "syncIntervalSeconds", raw.syncIntervalSeconds, 10, 3600);
		// The backend marks players offline after 45 s, so heartbeats must be clearly more frequent.
		checkRange(problems, "heartbeatIntervalSeconds", raw.heartbeatIntervalSeconds, 5, 30);
		checkRange(problems, "requestTimeoutSeconds", raw.requestTimeoutSeconds, 1, 30);

		if (!problems.isEmpty()) {
			return new Result(Optional.empty(), problems, false);
		}
		if ("http".equalsIgnoreCase(backend.getScheme()) && !isLocalHost(backend.getHost())) {
			problems.add("Warning: \"backendUrl\" uses plain HTTP; the API token is sent unencrypted. Use HTTPS.");
		}
		ValidatedConfig config = new ValidatedConfig(
				backend,
				token,
				server,
				Duration.ofSeconds(raw.syncIntervalSeconds),
				Duration.ofSeconds(raw.heartbeatIntervalSeconds),
				Duration.ofSeconds(raw.requestTimeoutSeconds),
				raw.trackPlayerKills,
				raw.debugLogging);
		return new Result(Optional.of(config), problems, false);
	}

	private static boolean isLocalHost(String host) {
		String h = host.toLowerCase(Locale.ROOT);
		return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
	}

	private static void checkRange(List<String> problems, String key, int value, int min, int max) {
		if (value < min || value > max) {
			problems.add("\"" + key + "\" must be between " + min + " and " + max + " (is " + value + ")");
		}
	}

	private static Result disabled(String problem, boolean created) {
		return new Result(Optional.empty(), List.of(problem), created);
	}
}
