package de.luluksa.xadiasend.net;

import java.io.IOException;

/** Sends one JSON POST request. Abstracted so the worker can be tested without a network. */
@FunctionalInterface
public interface BackendTransport {
	/** HTTP status and (possibly truncated) response body. */
	record Response(int status, String body) {
	}

	/**
	 * @throws IOException on network errors and timeouts
	 */
	Response post(String path, String jsonBody) throws IOException, InterruptedException;
}
