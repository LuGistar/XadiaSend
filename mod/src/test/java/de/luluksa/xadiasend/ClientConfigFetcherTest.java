package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.luluksa.xadiasend.config.MenuLink;
import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.net.BackendTransport;
import de.luluksa.xadiasend.net.ClientConfigFetcher;
import de.luluksa.xadiasend.net.ClientConfigFetcher.Result;
import de.luluksa.xadiasend.net.ClientSettings;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientConfigFetcherTest {

	private static BackendTransport answering(int status, String body) {
		return new BackendTransport() {
			@Override
			public Response post(String path, String jsonBody) {
				throw new AssertionError("no POST expected");
			}

			@Override
			public Response get(String path) {
				assertEquals(ClientConfigFetcher.PATH, path);
				return new Response(status, body);
			}
		};
	}

	private static ClientSettings loaded(String body) throws InterruptedException {
		return assertInstanceOf(Result.Loaded.class, ClientConfigFetcher.fetchOnce(answering(200, body))).settings();
	}

	@Test
	void announcedSettingsAreParsed() throws InterruptedException {
		ClientSettings settings = loaded("{\"server_address\": \"Play.Example.org:25566\", "
				+ "\"pause_menu_link\": {\"url\": \"https://stats.example.org/\", \"label\": \"Statistiken\"}}");
		assertEquals(Optional.of(new ServerAddress("play.example.org", 25566)), settings.serverAddress());
		assertEquals(Optional.of(new MenuLink("Statistiken", URI.create("https://stats.example.org/"))),
				settings.pauseMenuLink());
	}

	@Test
	void missingOrInvalidValuesAreEmpty() throws InterruptedException {
		// Older backends send no pause_menu_link at all.
		assertEquals(ClientSettings.NONE, loaded("{\"server_address\": null}"));
		assertEquals(ClientSettings.NONE, loaded("{\"server_address\": null, \"pause_menu_link\": null}"));
		assertEquals(ClientSettings.NONE, loaded("{\"server_address\": \"host:99999\", "
				+ "\"pause_menu_link\": {\"url\": \"javascript:alert(1)\", \"label\": \"x\"}}"));
		// A link without an address still counts.
		ClientSettings linkOnly = loaded("{\"server_address\": null, \"pause_menu_link\": {\"url\": \"http://a.de\"}}");
		assertEquals(Optional.empty(), linkOnly.serverAddress());
		assertEquals("http://a.de", linkOnly.pauseMenuLink().orElseThrow().label());
	}

	@Test
	void failuresAreRetried() throws InterruptedException {
		Result unauthorized = ClientConfigFetcher.fetchOnce(answering(401,
				"{\"error\":{\"code\":\"invalid_token\",\"message\":\"x\",\"details\":null}}"));
		assertTrue(((Result.Retry) unauthorized).configProblem());

		Result unavailable = ClientConfigFetcher.fetchOnce(answering(503, ""));
		assertFalse(((Result.Retry) unavailable).configProblem());

		// A proxy answering 200 with an HTML page is not the backend.
		assertInstanceOf(Result.Retry.class, ClientConfigFetcher.fetchOnce(answering(200, "<html>hi</html>")));

		BackendTransport offline = new BackendTransport() {
			@Override
			public Response post(String path, String jsonBody) {
				throw new AssertionError();
			}

			@Override
			public Response get(String path) throws IOException {
				throw new IOException("connection refused");
			}
		};
		assertInstanceOf(Result.Retry.class, ClientConfigFetcher.fetchOnce(offline));
	}

	@Test
	void announcedSettingsAreCachedForTheNextStart(@TempDir Path dir) throws Exception {
		Path dataDir = dir.resolve("xadiasend");
		assertEquals(ClientSettings.NONE, ClientConfigFetcher.readCache(dataDir));

		ClientSettings[] received = new ClientSettings[1];
		Thread thread = ClientConfigFetcher.start(answering(200, "{\"server_address\": \"[::1]:25570\", "
				+ "\"pause_menu_link\": {\"url\": \"https://a.de/x?y=1\", \"label\": \"Seite\"}}"), dataDir,
				s -> received[0] = s);
		thread.join(5000);
		assertFalse(thread.isAlive());
		ClientSettings expected = new ClientSettings(Optional.of(new ServerAddress("::1", 25570)),
				Optional.of(new MenuLink("Seite", URI.create("https://a.de/x?y=1"))));
		assertEquals(expected, received[0]);
		assertTrue(Files.exists(dataDir.resolve(ClientConfigFetcher.CACHE_FILE)));
		assertEquals(expected, ClientConfigFetcher.readCache(dataDir));
	}

	@Test
	void legacyServerAddressCacheIsStillRead(@TempDir Path dir) throws Exception {
		Files.writeString(dir.resolve("server-address.txt"), "play.example.org:25570", StandardCharsets.UTF_8);
		assertEquals(new ClientSettings(Optional.of(new ServerAddress("play.example.org", 25570)), Optional.empty()),
				ClientConfigFetcher.readCache(dir));
	}
}
