package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.luluksa.xadiasend.config.BuildDefaults;
import de.luluksa.xadiasend.config.ConfigLoader;
import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.config.TokenMask;
import de.luluksa.xadiasend.config.ValidatedConfig;
import de.luluksa.xadiasend.config.XadiaSendConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigTest {

	private static XadiaSendConfig valid() {
		XadiaSendConfig config = new XadiaSendConfig();
		config.backendUrl = "https://stats.example.org";
		config.apiToken = "xs_abcdefghijklmnopqrstuvwxyz0123456789";
		config.serverAddress = "Play.Example.org";
		return config;
	}

	@Test
	void createsDefaultConfigOnFirstStartAndDisablesTracking(@TempDir Path dir) throws IOException {
		ConfigLoader.Result result = ConfigLoader.load(dir, BuildDefaults.NONE);
		assertTrue(result.created());
		assertFalse(result.enabled());
		Path file = dir.resolve("xadiasend.json");
		assertTrue(Files.exists(file));
		String json = Files.readString(file);
		for (String key : new String[] {"enabled", "backendUrl", "apiToken", "serverAddress", "syncIntervalSeconds",
				"heartbeatIntervalSeconds", "requestTimeoutSeconds", "trackPlayerKills", "debugLogging"}) {
			assertTrue(json.contains("\"" + key + "\""), key);
		}
		assertTrue(json.contains("\"" + XadiaSendConfig.DEFAULT_BACKEND_URL + "\""), json);
		assertFalse(result.problems().stream().anyMatch(p -> p.contains("backendUrl")), result.problems().toString());
		assertEquals(1, result.problems().size(), result.problems().toString());
		assertTrue(result.problems().getFirst().contains("apiToken"));
		// Second start: file exists and is not overwritten.
		assertFalse(ConfigLoader.load(dir).created());
	}

	@Test
	void malformedJsonDisablesTrackingWithoutThrowing(@TempDir Path dir) throws IOException {
		Files.writeString(dir.resolve("xadiasend.json"), "{ not json", StandardCharsets.UTF_8);
		ConfigLoader.Result result = ConfigLoader.load(dir);
		assertFalse(result.enabled());
		assertTrue(result.problems().getFirst().contains("not valid JSON"));
		assertEquals("{ not json", Files.readString(dir.resolve("xadiasend.json")), "user file must not be overwritten");
	}

	@Test
	void loadsValidFile(@TempDir Path dir) throws IOException {
		Files.writeString(dir.resolve("xadiasend.json"), """
				{"enabled": true, "backendUrl": "https://stats.example.org/", "apiToken": "xs_secret_token_value",
				 "serverAddress": "mc.example.org:25570", "syncIntervalSeconds": 120}
				""");
		ConfigLoader.Result result = ConfigLoader.load(dir);
		assertTrue(result.enabled(), result.problems().toString());
		ValidatedConfig config = result.config().orElseThrow();
		assertEquals(Duration.ofSeconds(120), config.syncInterval());
		assertEquals(Duration.ofSeconds(15), config.heartbeatInterval(), "default for missing key");
		assertEquals(Optional.of(new ServerAddress("mc.example.org", 25570)), config.serverAddress());
		assertEquals("https://stats.example.org/api/v1/session/start", config.endpoint("/api/v1/session/start").toString());
	}

	@Test
	void validationRejectsInvalidValues() {
		XadiaSendConfig config = valid();
		config.backendUrl = "ftp://example.org";
		config.heartbeatIntervalSeconds = 60;
		config.requestTimeoutSeconds = 0;
		config.serverAddress = "host:99999";
		ConfigLoader.Result result = ConfigLoader.validate(config);
		assertFalse(result.enabled());
		assertEquals(4, result.problems().size(), result.problems().toString());
	}

	@Test
	void emptyValuesFallBackToDefaults() {
		XadiaSendConfig config = new XadiaSendConfig();
		config.backendUrl = " ";
		ConfigLoader.Result result = ConfigLoader.validate(config, new BuildDefaults("xs_built_in_shared_token_value"));
		assertTrue(result.enabled(), result.problems().toString());
		assertTrue(result.problems().isEmpty(), result.problems().toString());
		ValidatedConfig validated = result.config().orElseThrow();
		assertEquals(XadiaSendConfig.DEFAULT_BACKEND_URL, validated.backendUrl().toString());
		assertEquals("xs_built_in_shared_token_value", validated.apiToken());
		assertTrue(validated.serverAddress().isEmpty(), "server address comes from the backend");
	}

	@Test
	void localTokenOverridesBuiltInToken() {
		XadiaSendConfig config = valid();
		ValidatedConfig validated = ConfigLoader.validate(config, new BuildDefaults("xs_built_in")).config().orElseThrow();
		assertEquals(config.apiToken, validated.apiToken());
	}

	@Test
	void emptyTokenWithoutBuiltInTokenDisablesTracking() {
		XadiaSendConfig config = valid();
		config.apiToken = "";
		ConfigLoader.Result result = ConfigLoader.validate(config, BuildDefaults.NONE);
		assertFalse(result.enabled());
		assertTrue(result.problems().getFirst().contains("apiToken"));
	}

	@Test
	void disabledFlagIsRespected() {
		XadiaSendConfig config = valid();
		config.enabled = false;
		assertFalse(ConfigLoader.validate(config).enabled());
	}

	@Test
	void plainHttpIsAllowedWithWarning() {
		XadiaSendConfig config = valid();
		config.backendUrl = "http://stats.example.org";
		ConfigLoader.Result result = ConfigLoader.validate(config);
		assertTrue(result.enabled());
		assertTrue(result.problems().getFirst().startsWith("Warning"));
		config.backendUrl = "http://localhost:8000";
		assertTrue(ConfigLoader.validate(config).problems().isEmpty());
	}

	@Test
	void tokenIsNeverPrintedInFull() {
		XadiaSendConfig config = valid();
		ValidatedConfig validated = ConfigLoader.validate(config).config().orElseThrow();
		assertFalse(validated.toString().contains(config.apiToken));
		assertFalse(TokenMask.mask(config.apiToken).contains(config.apiToken.substring(6)));
		assertEquals("<empty>", TokenMask.mask(""));
		assertEquals("*****", TokenMask.mask("short"));
	}

	@Test
	void serverAddressNormalisation() {
		assertEquals(Optional.of(new ServerAddress("play.example.org", 25565)), ServerAddress.parse(" Play.Example.ORG. "));
		assertEquals(Optional.of(new ServerAddress("play.example.org", 25566)), ServerAddress.parse("play.example.org:25566"));
		assertEquals(Optional.of(new ServerAddress("::1", 25565)), ServerAddress.parse("[::1]"));
		assertEquals(Optional.of(new ServerAddress("::1", 25570)), ServerAddress.parse("[::1]:25570"));
		assertEquals(Optional.of(new ServerAddress("2001:db8::1", 25565)), ServerAddress.parse("2001:db8::1"));
		assertEquals(Optional.of(new ServerAddress("10.0.0.5", 25565)), ServerAddress.parse("10.0.0.5:25565"));
		assertTrue(ServerAddress.parse("").isEmpty());
		assertTrue(ServerAddress.parse(null).isEmpty());
		assertTrue(ServerAddress.parse("host:abc").isEmpty());
		assertTrue(ServerAddress.parse("host:0").isEmpty());
		assertTrue(ServerAddress.parse("[::1").isEmpty());
		assertTrue(ServerAddress.parse("my host").isEmpty());
		assertTrue(ServerAddress.parse(":25565").isEmpty());
	}

	@Test
	void serverMatchingIgnoresCaseDefaultPortAndTrailingDot() {
		ServerAddress configured = ServerAddress.parse("play.example.org").orElseThrow();
		assertTrue(configured.matches("PLAY.example.org:25565"));
		assertTrue(configured.matches("play.example.org."));
		assertFalse(configured.matches("play.example.org:25566"));
		assertFalse(configured.matches("other.example.org"));
		assertFalse(configured.matches("example.org"));
		assertFalse(configured.matches(""));
	}
}
