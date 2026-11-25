package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.net.BackendTransport;
import de.luluksa.xadiasend.net.ClientConfigFetcher;
import de.luluksa.xadiasend.net.ClientConfigFetcher.Result;
import java.io.IOException;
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

	@Test
	void announcedAddressIsParsed() throws InterruptedException {
		Result result = ClientConfigFetcher.fetchOnce(answering(200, "{\"server_address\": \"Play.Example.org:25566\"}"));
		assertEquals(new Result.Found(new ServerAddress("play.example.org", 25566)), result);
	}

	@Test
	void missingOrInvalidAddressMeansNotConfigured() throws InterruptedException {
		assertInstanceOf(Result.NotConfigured.class,
				ClientConfigFetcher.fetchOnce(answering(200, "{\"server_address\": null}")));
		assertInstanceOf(Result.NotConfigured.class,
				ClientConfigFetcher.fetchOnce(answering(200, "{\"server_address\": \"host:99999\"}")));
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
	void announcedAddressIsCachedForTheNextStart(@TempDir Path dir) throws Exception {
		Path cache = dir.resolve("xadiasend").resolve("server-address.txt");
		assertEquals(Optional.empty(), ClientConfigFetcher.readCache(cache));

		ServerAddress[] received = new ServerAddress[1];
		Thread thread = ClientConfigFetcher.start(answering(200, "{\"server_address\": \"[::1]:25570\"}"), cache,
				a -> received[0] = a);
		thread.join(5000);
		assertFalse(thread.isAlive());
		assertEquals(new ServerAddress("::1", 25570), received[0]);
		assertTrue(Files.exists(cache));
		assertEquals(Optional.of(new ServerAddress("::1", 25570)), ClientConfigFetcher.readCache(cache));
	}
}
