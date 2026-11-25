package de.luluksa.xadiasend.config;

import java.util.Locale;
import java.util.Optional;

/**
 * Normalised Minecraft server address (lower-case host without trailing dot, explicit port).
 *
 * <p>Normalisation is applied to the address exactly as entered by the user (server list entry
 * or direct connect), not to the SRV/DNS-resolved address, so that the configuration can use the
 * same notation the players use.</p>
 */
public record ServerAddress(String host, int port) {
	public static final int DEFAULT_PORT = 25565;

	/** Parses and normalises an address such as {@code Play.Example.com}, {@code host:25566} or {@code [::1]:25565}. */
	public static Optional<ServerAddress> parse(String raw) {
		if (raw == null) {
			return Optional.empty();
		}
		String value = raw.trim().toLowerCase(Locale.ROOT);
		if (value.isEmpty() || value.chars().anyMatch(Character::isWhitespace) || value.contains("/")) {
			return Optional.empty();
		}
		String host;
		String portPart = null;
		if (value.startsWith("[")) {
			int end = value.indexOf(']');
			if (end < 0) {
				return Optional.empty();
			}
			host = value.substring(1, end);
			String rest = value.substring(end + 1);
			if (!rest.isEmpty()) {
				if (!rest.startsWith(":")) {
					return Optional.empty();
				}
				portPart = rest.substring(1);
			}
		} else {
			int firstColon = value.indexOf(':');
			int lastColon = value.lastIndexOf(':');
			if (firstColon >= 0 && firstColon == lastColon) {
				host = value.substring(0, firstColon);
				portPart = value.substring(firstColon + 1);
			} else {
				// No colon, or an unbracketed IPv6 literal (several colons) without port.
				host = value;
			}
		}
		while (host.endsWith(".")) {
			host = host.substring(0, host.length() - 1);
		}
		if (host.isEmpty()) {
			return Optional.empty();
		}
		int port = DEFAULT_PORT;
		if (portPart != null) {
			try {
				port = Integer.parseInt(portPart);
			} catch (NumberFormatException e) {
				return Optional.empty();
			}
			if (port < 1 || port > 65535) {
				return Optional.empty();
			}
		}
		return Optional.of(new ServerAddress(host, port));
	}

	public boolean matches(String rawOther) {
		return parse(rawOther).map(this::equals).orElse(false);
	}

	@Override
	public String toString() {
		return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port;
	}
}
