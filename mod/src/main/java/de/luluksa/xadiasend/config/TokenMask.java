package de.luluksa.xadiasend.config;

/** Masks API tokens for log output; a token is never logged in full. */
public final class TokenMask {
	private TokenMask() {
	}

	public static String mask(String token) {
		if (token == null || token.isEmpty()) {
			return "<empty>";
		}
		if (token.length() <= 8) {
			return "*".repeat(token.length());
		}
		return token.substring(0, 6) + "..." + " (" + token.length() + " chars)";
	}
}
