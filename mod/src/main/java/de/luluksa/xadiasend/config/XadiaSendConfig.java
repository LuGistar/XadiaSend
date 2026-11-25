package de.luluksa.xadiasend.config;

/**
 * Raw configuration as stored in {@code config/xadiasend.json}. Field names are the JSON keys.
 * Use {@link ConfigLoader} to obtain a validated {@link ValidatedConfig}.
 *
 * <p>Empty values mean "use the default": {@code backendUrl} falls back to {@link #DEFAULT_BACKEND_URL},
 * {@code apiToken} to the token built into the JAR ({@link BuildDefaults}) and {@code serverAddress} to the
 * address the backend announces at startup.</p>
 */
public final class XadiaSendConfig {
	public static final String DEFAULT_BACKEND_URL = "https://backend.xadia.luluksa.de";

	public boolean enabled = true;
	public String backendUrl = DEFAULT_BACKEND_URL;
	public String apiToken = "";
	public String serverAddress = "";
	public int syncIntervalSeconds = 60;
	public int heartbeatIntervalSeconds = 15;
	public int requestTimeoutSeconds = 5;
	public boolean trackPlayerKills = true;
	public boolean debugLogging = false;
}
