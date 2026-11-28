package de.luluksa.xadiasend.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;

/**
 * Link shown at the bottom of the pause menu, announced by the backend ({@code pause_menu_link}).
 *
 * @param label text shown in the menu, never blank
 * @param url absolute {@code http}/{@code https} URL
 */
public record MenuLink(String label, URI url) {
	public static final int MAX_LABEL_LENGTH = 100;
	private static final int MAX_URL_LENGTH = 2000;

	public MenuLink {
		if (label == null || label.isBlank()) {
			throw new IllegalArgumentException("label must not be blank");
		}
		if (!isWebUrl(url)) {
			throw new IllegalArgumentException("url must be an absolute http(s) URL");
		}
	}

	/** Validates raw backend values; a blank label falls back to the URL. Empty if the URL is not usable. */
	public static Optional<MenuLink> parse(String rawUrl, String rawLabel) {
		if (rawUrl == null) {
			return Optional.empty();
		}
		String trimmed = rawUrl.strip();
		if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) {
			return Optional.empty();
		}
		URI uri;
		try {
			uri = new URI(trimmed);
		} catch (URISyntaxException e) {
			return Optional.empty();
		}
		if (!isWebUrl(uri)) {
			return Optional.empty();
		}
		String label = rawLabel == null ? "" : rawLabel.strip().replaceAll("\\p{Cntrl}", "");
		if (label.isEmpty()) {
			label = trimmed;
		}
		if (label.length() > MAX_LABEL_LENGTH) {
			label = label.substring(0, MAX_LABEL_LENGTH - 1) + "…";
		}
		return Optional.of(new MenuLink(label, uri));
	}

	private static boolean isWebUrl(URI uri) {
		if (uri == null || !uri.isAbsolute() || uri.getHost() == null) {
			return false;
		}
		String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
		return scheme.equals("http") || scheme.equals("https");
	}
}
