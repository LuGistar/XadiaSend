package de.luluksa.xadiasend.config;

/**
 * Raw configuration as stored in {@code config/xadiasend.json}. Field names are the JSON keys.
 * Use {@link ConfigLoader} to obtain a validated {@link ValidatedConfig}.
 */
public final class XadiaSendConfig {
	public boolean enabled = true;
	public String backendUrl = "";
	public String apiToken = "";
	public String serverAddress = "";
	public int syncIntervalSeconds = 60;
	public int heartbeatIntervalSeconds = 15;
	public int requestTimeoutSeconds = 5;
	public boolean trackPlayerKills = true;
	public boolean debugLogging = false;
}
