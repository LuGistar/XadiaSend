package de.luluksa.xadiasend.client;

import de.luluksa.xadiasend.config.ConfigLoader;
import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.config.ValidatedConfig;
import de.luluksa.xadiasend.net.ClientConfigFetcher;
import de.luluksa.xadiasend.net.ClientSettings;
import de.luluksa.xadiasend.net.HttpBackendTransport;
import de.luluksa.xadiasend.net.OutboundQueue;
import de.luluksa.xadiasend.net.QueueItem;
import de.luluksa.xadiasend.net.SyncWorker;
import de.luluksa.xadiasend.session.Outbox;
import de.luluksa.xadiasend.session.SessionManager;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client entrypoint. Loads the configuration and, if it is valid, wires the tracker to Fabric events.
 * With an invalid configuration the mod stays completely passive and Minecraft runs normally.
 */
public final class XadiaSendClient implements ClientModInitializer {
	public static final String MOD_ID = "xadiasend";
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");

	private static volatile ClientTracker tracker;
	private SyncWorker worker;

	/** The active tracker, or empty if tracking is disabled. Used by the mixins. */
	public static Optional<ClientTracker> tracker() {
		return Optional.ofNullable(tracker);
	}

	@Override
	public void onInitializeClient() {
		try {
			initialize();
		} catch (RuntimeException e) {
			// Never let a bug in this mod prevent Minecraft from starting.
			tracker = null;
			LOG.error("[XadiaSend] Initialisation failed; tracking is disabled", e);
		}
	}

	private void initialize() {
		FabricLoader loader = FabricLoader.getInstance();
		ConfigLoader.Result result = ConfigLoader.load(loader.getConfigDir());
		if (result.created()) {
			LOG.info("[XadiaSend] Created default configuration at {}",
					loader.getConfigDir().resolve(ConfigLoader.FILE_NAME));
		}
		if (!result.enabled()) {
			result.problems().forEach(p -> LOG.warn("[XadiaSend] {}", p));
			LOG.warn("[XadiaSend] Tracking is DISABLED. Fix config/{} and restart Minecraft.", ConfigLoader.FILE_NAME);
			return;
		}
		result.problems().forEach(p -> LOG.warn("[XadiaSend] {}", p));
		ValidatedConfig config = result.config().orElseThrow();
		LOG.info("[XadiaSend] Tracking enabled: {}", config);

		String version = loader.getModContainer(MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
		Path dataDir = loader.getGameDir().resolve(MOD_ID);
		Path queueFile = dataDir.resolve("pending-queue.json");
		OutboundQueue queue = new OutboundQueue(queueFile, OutboundQueue.DEFAULT_CAPACITY);
		int restored = queue.load();
		if (restored > 0) {
			LOG.info("[XadiaSend] Restored {} pending item(s) from {}", restored, queueFile);
		}
		HttpBackendTransport transport = new HttpBackendTransport(config, version);
		worker = new SyncWorker(queue, transport, Clock.systemUTC());
		worker.setDebug(config.debugLogging());

		SyncWorker w = worker;
		Outbox outbox = new Outbox() {
			@Override
			public void enqueue(QueueItem item) {
				queue.add(item);
				w.wake();
			}

			@Override
			public void heartbeat(String body) {
				w.offerHeartbeat(body);
			}

			@Override
			public void clearHeartbeat() {
				w.clearHeartbeat();
			}
		};
		SessionManager sessions = new SessionManager(outbox, config.heartbeatInterval(), config.syncInterval());
		ClientSettings cached = ClientConfigFetcher.readCache(dataDir);
		Optional<ServerAddress> cachedServer = config.serverAddress().isPresent()
				? Optional.empty()
				: cached.serverAddress();
		cachedServer.ifPresent(a -> LOG.info("[XadiaSend] Using cached server address {} until the backend answers", a));
		ClientTracker created = new ClientTracker(config, sessions, Clock.systemUTC(),
				config.serverAddress().or(() -> cachedServer).orElse(null));
		tracker = created;
		PauseMenuLink.set(cached.pauseMenuLink());
		PauseMenuLink.register();
		worker.start();
		// Always ask the backend: besides the server address it provides the pause menu link.
		ClientConfigFetcher.start(transport, dataDir, settings -> {
			// Hand the immutable value over to the client thread (the instance exists once the game runs).
			Runnable apply = () -> applySettings(created, config, settings);
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) {
				mc.execute(apply);
			} else {
				apply.run();
			}
		});

		ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> onClientThread(mc, () -> created.onJoin(mc)));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> onClientThread(mc, created::onDisconnect));
		ClientTickEvents.END_CLIENT_TICK.register(created::onEndTick);
		ClientReceiveMessageEvents.GAME.register((message, overlay) ->
				created.onGameMessage(Minecraft.getInstance(), message, overlay));
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> shutdown(created, transport, config));
	}

	private static void applySettings(ClientTracker created, ValidatedConfig config, ClientSettings settings) {
		PauseMenuLink.set(settings.pauseMenuLink());
		if (config.serverAddress().isPresent()) {
			return;
		}
		settings.serverAddress().ifPresentOrElse(created::announceServerAddress, () -> LOG.warn(
				"[XadiaSend] Backend has no MINECRAFT_SERVER_ADDRESS configured; set \"serverAddress\" in config/{} or ask the admin",
				ConfigLoader.FILE_NAME));
	}

	private static void onClientThread(Minecraft mc, Runnable action) {
		if (mc.isSameThread()) {
			action.run();
		} else {
			mc.execute(action);
		}
	}

	private void shutdown(ClientTracker created, HttpBackendTransport transport, ValidatedConfig config) {
		LOG.info("[XadiaSend] Shutting down");
		created.onDisconnect();
		tracker = null;
		worker.shutdown(config.requestTimeout().plus(Duration.ofSeconds(1)));
		transport.close();
	}
}
