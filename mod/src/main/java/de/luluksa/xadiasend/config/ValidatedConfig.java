package de.luluksa.xadiasend.config;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

/**
 * Configuration that passed validation; tracking may only run with an instance of this type.
 *
 * @param serverAddress locally configured server; empty means the backend announces it
 */
public record ValidatedConfig(
		URI backendUrl,
		String apiToken,
		Optional<ServerAddress> serverAddress,
		Duration syncInterval,
		Duration heartbeatInterval,
		Duration requestTimeout,
		boolean trackPlayerKills,
		boolean debugLogging) {

	/** Resolves an API path such as {@code /api/v1/session/start} against the configured base URL. */
	public URI endpoint(String path) {
		String base = backendUrl.toString();
		if (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return URI.create(base + path);
	}

	@Override
	public String toString() {
		return "ValidatedConfig[backendUrl=" + backendUrl + ", apiToken=" + TokenMask.mask(apiToken)
				+ ", serverAddress=" + serverAddress.map(ServerAddress::toString).orElse("<from backend>") + ", syncInterval=" + syncInterval
				+ ", heartbeatInterval=" + heartbeatInterval + ", requestTimeout=" + requestTimeout
				+ ", trackPlayerKills=" + trackPlayerKills + ", debugLogging=" + debugLogging + "]";
	}
}
