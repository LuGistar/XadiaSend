package de.luluksa.xadiasend.net;

import java.time.Duration;

/** Exponential backoff between 5 and 60 seconds and classification of HTTP results. */
public final class RetryPolicy {
	public static final Duration MIN_DELAY = Duration.ofSeconds(5);
	public static final Duration MAX_DELAY = Duration.ofSeconds(60);

	/** What to do with a request after an attempt. */
	public enum Outcome {
		/** Accepted (2xx) or deliberately rejected as outdated/duplicate (409): remove, no retry. */
		DONE,
		/**
		 * Rejected by the backend's validation (400/422) or written for a player the token does not belong
		 * to (403 {@code player_mismatch}): remove and log; retrying can never succeed.
		 */
		DROP,
		/** Token missing/invalid (401/403) or redirect (3xx, wrong backendUrl): keep, retry slowly; user must fix config. */
		CONFIG_PROBLEM,
		/** Network error, timeout, 404 (e.g. proxy without backend), 408, 429, 5xx, other: keep and retry with backoff. */
		RETRY
	}

	private RetryPolicy() {
	}

	public static Outcome classify(int statusCode) {
		return classify(statusCode, "");
	}

	/**
	 * Only responses that demonstrably come from the XadiaSend backend (structured error body) may cause
	 * data to be dropped; anything a reverse proxy could produce keeps the data.
	 */
	public static Outcome classify(int statusCode, String body) {
		if (statusCode >= 200 && statusCode < 300 || statusCode == 409) {
			return Outcome.DONE;
		}
		boolean backendError = body != null && body.contains("\"error\"") && body.contains("\"code\"");
		if (statusCode == 403 && backendError && body.contains("\"player_mismatch\"")) {
			return Outcome.DROP;
		}
		if (statusCode == 401 || statusCode == 403 || statusCode >= 300 && statusCode < 400) {
			return Outcome.CONFIG_PROBLEM;
		}
		if ((statusCode == 400 || statusCode == 422) && backendError) {
			return Outcome.DROP;
		}
		return Outcome.RETRY;
	}

	/** Delay after {@code consecutiveFailures} failed attempts (1 → 5 s, 2 → 10 s, … capped at 60 s). */
	public static Duration delayAfter(int consecutiveFailures) {
		if (consecutiveFailures <= 0) {
			return Duration.ZERO;
		}
		long seconds = MIN_DELAY.toSeconds() << Math.min(consecutiveFailures - 1, 10);
		return Duration.ofSeconds(Math.min(seconds, MAX_DELAY.toSeconds()));
	}
}
