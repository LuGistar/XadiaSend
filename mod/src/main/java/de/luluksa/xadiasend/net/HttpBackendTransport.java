package de.luluksa.xadiasend.net;

import de.luluksa.xadiasend.config.ValidatedConfig;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

/** {@link BackendTransport} based on {@link java.net.http.HttpClient} (HTTP/1.1 and HTTPS). */
public final class HttpBackendTransport implements BackendTransport {
	private final ValidatedConfig config;
	private final HttpClient client;
	private final String userAgent;

	public HttpBackendTransport(ValidatedConfig config, String modVersion) {
		this.config = config;
		this.userAgent = "XadiaSend/" + modVersion;
		this.client = HttpClient.newBuilder()
				.connectTimeout(config.requestTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.version(HttpClient.Version.HTTP_1_1)
				.build();
	}

	@Override
	public Response post(String path, String jsonBody) throws IOException, InterruptedException {
		return send(request(path)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
				.build());
	}

	@Override
	public Response get(String path) throws IOException, InterruptedException {
		return send(request(path).GET().build());
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(config.endpoint(path))
				.timeout(config.requestTimeout())
				.header("Accept", "application/json")
				.header("User-Agent", userAgent)
				.header("Authorization", "Bearer " + config.apiToken());
	}

	private Response send(HttpRequest request) throws IOException, InterruptedException {
		HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		String body = response.body() == null ? "" : response.body();
		return new Response(response.statusCode(), body.length() > 500 ? body.substring(0, 500) : body);
	}

	public void close() {
		client.close();
	}
}
