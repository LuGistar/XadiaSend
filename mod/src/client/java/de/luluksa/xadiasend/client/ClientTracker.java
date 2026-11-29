package de.luluksa.xadiasend.client;

import de.luluksa.xadiasend.config.ServerAddress;
import de.luluksa.xadiasend.config.ValidatedConfig;
import de.luluksa.xadiasend.kill.DeathMessage;
import de.luluksa.xadiasend.kill.KillAttribution;
import de.luluksa.xadiasend.kill.KillEvent;
import de.luluksa.xadiasend.session.SessionManager;
import de.luluksa.xadiasend.stats.NativeStatsStore;
import de.luluksa.xadiasend.stats.StatsSnapshot;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bridges Minecraft client events to the Minecraft-independent core. Every method runs on the
 * client (render) thread; Minecraft objects are converted into immutable values before anything is
 * handed to the background sync worker.
 */
public final class ClientTracker {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");

	private final ValidatedConfig config;
	private final SessionManager sessions;
	private final Clock clock;
	private final NativeStatsStore stats = new NativeStatsStore();
	private final KillAttribution kills = new KillAttribution();
	/**
	 * Server to track: from the local config, the cache or announced by the backend (handed to the client
	 * thread as an immutable value; volatile only as a safety net). Only consulted when a connection is
	 * established, so a late announcement applies from the next connection on - never mid-connection, because
	 * the first full statistics dump of that connection may already be gone.
	 */
	private volatile ServerAddress serverAddress;

	/** True while connected (since the login packet) to the configured server. */
	private boolean trackedConnection;
	private ServerAddress pendingServerAddress;

	ClientTracker(ValidatedConfig config, SessionManager sessions, Clock clock, ServerAddress initialServerAddress) {
		this.config = config;
		this.sessions = sessions;
		this.clock = clock;
		this.serverAddress = initialServerAddress;
	}

	/** Server address announced by the backend. May be called from any thread. */
	public void announceServerAddress(ServerAddress address) {
		serverAddress = address;
	}

	private void debug(String message, Object... args) {
		if (config.debugLogging()) {
			LOG.info("[XadiaSend] " + message, args);
		}
	}

	/** Returns the configured address if it matches the current connection. */
	private ServerAddress trackedServer(Minecraft mc) {
		if (mc.getSingleplayerServer() != null || mc.isLocalServer()) {
			return null;
		}
		ServerData server = mc.getCurrentServer();
		if (server == null || server.isLan() || server.isRealm()) {
			return null;
		}
		ServerAddress tracked = serverAddress;
		return tracked != null && tracked.matches(server.ip) ? tracked : null;
	}

	// ------------------------------------------------------------------ read-only state (diagnostics, game tests)

	/** Id of the running session, if the client is connected to the configured server. */
	public Optional<UUID> activeSessionId() {
		return sessions.current().map(SessionManager.ActiveSession::sessionId);
	}

	/** True once the full statistics dump of the current connection has been received. */
	public boolean hasCompleteStatistics() {
		return stats.isComplete();
	}

	// ------------------------------------------------------------------ connection lifecycle

	/** {@code ClientboundLoginPacket} handled: the server is about to send a fresh full statistics dump. */
	public void onLoginPacket(Minecraft mc) {
		stats.reset();
		boolean tracked = trackedServer(mc) != null;
		if (tracked != trackedConnection) {
			debug("Connection is {}the configured server", tracked ? "" : "not ");
		}
		trackedConnection = tracked;
	}

	/** Play phase entered (Fabric JOIN event). */
	public void onJoin(Minecraft mc) {
		pendingServerAddress = trackedServer(mc);
		trackedConnection = pendingServerAddress != null;
		if (!trackedConnection) {
			ServerData server = mc.getCurrentServer();
			LOG.info("[XadiaSend] Not tracking this connection ({}); configured server is {}",
					server == null ? "singleplayer" : "server " + server.ip,
					serverAddress == null ? "not known yet (backend not reached)" : serverAddress);
			if (sessions.isActive()) {
				endSession();
			}
			return;
		}
		tryStartSession(mc);
	}

	private void tryStartSession(Minecraft mc) {
		LocalPlayer player = mc.player;
		if (pendingServerAddress == null || player == null) {
			return;
		}
		sessions.start(player.getUUID(), player.getGameProfile().name(), clock.instant(), pendingServerAddress);
		pendingServerAddress = null;
	}

	/** Connection closed (Fabric DISCONNECT event or client shutdown). */
	public void onDisconnect() {
		if (sessions.isActive()) {
			endSession();
		}
		trackedConnection = false;
		pendingServerAddress = null;
		stats.reset();
	}

	private void endSession() {
		Optional<SessionManager.ActiveSession> active = sessions.current();
		if (active.isEmpty()) {
			return;
		}
		SessionManager.ActiveSession s = active.get();
		Instant now = clock.instant();
		Optional<StatsSnapshot> snapshot = stats.snapshot(s.playerUuid(), s.playerName(), s.sessionId());
		if (snapshot.isEmpty()) {
			LOG.info("[XadiaSend] No complete statistics received in this session; nothing to sync on disconnect");
		}
		sessions.end(now, snapshot);
	}

	// ------------------------------------------------------------------ ticking

	public void onEndTick(Minecraft mc) {
		if (!trackedConnection) {
			return;
		}
		tryStartSession(mc);
		if (!sessions.isActive()) {
			return;
		}
		SessionManager.TickActions actions = sessions.tick(clock.instant());
		if (actions.requestStatistics()) {
			ClientPacketListener connection = mc.getConnection();
			if (connection != null) {
				// Same request the vanilla statistics screen sends; the answer is handled in onStatistics.
				connection.send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.REQUEST_STATS));
				debug("Requested statistics from server");
			}
		}
	}

	// ------------------------------------------------------------------ statistics

	/** Called after the client processed a {@code ClientboundAwardStatsPacket}. */
	public void onStatistics(Object2IntMap<Stat<?>> received) {
		if (!trackedConnection) {
			return;
		}
		for (Object2IntMap.Entry<Stat<?>> entry : received.object2IntEntrySet()) {
			record(entry.getKey(), entry.getIntValue());
		}
		boolean wasComplete = stats.isComplete();
		stats.packetApplied(clock.instant());
		if (!wasComplete) {
			debug("Received full statistics dump ({} entries)", received.size());
		}
		sessions.current().flatMap(s -> stats.snapshot(s.playerUuid(), s.playerName(), s.sessionId()))
				.ifPresent(sessions::submitSnapshot);
	}

	private void record(Stat<?> stat, int value) {
		StatType<?> type = stat.getType();
		Object subject = stat.getValue();
		if (type == Stats.BLOCK_MINED && subject instanceof Block block) {
			stats.putMined(BuiltInRegistries.BLOCK.getKey(block).toString(), value);
		} else if (type == Stats.ENTITY_KILLED && subject instanceof EntityType<?> entityType) {
			stats.putKilled(BuiltInRegistries.ENTITY_TYPE.getKey(entityType).toString(), value);
		} else if (type == Stats.ITEM_USED && subject instanceof BlockItem blockItem) {
			stats.putBlockItemUsed(BuiltInRegistries.ITEM.getKey(blockItem).toString(),
					BuiltInRegistries.BLOCK.getKey(blockItem.getBlock()).toString(), value);
		} else if (type == Stats.CUSTOM && subject instanceof Identifier id) {
			stats.putCustom(id.toString(), value);
		}
	}

	// ------------------------------------------------------------------ PvP

	public void onGameMessage(Minecraft mc, Component message, boolean overlay) {
		if (overlay || !config.trackPlayerKills() || !sessions.isActive()) {
			return;
		}
		Optional<DeathMessage> parsed = DeathMessageParser.parse(message);
		if (parsed.isEmpty()) {
			return;
		}
		SessionManager.ActiveSession s = sessions.current().orElseThrow();
		ClientPacketListener connection = mc.getConnection();
		Optional<KillEvent> kill = kills.attribute(parsed.get(), s.playerUuid(), s.sessionId(), clock.instant(),
				uuid -> profileName(connection, uuid));
		debug("Death message {} -> {}", parsed.get().translationKey(), kill.isPresent() ? "kill by local player" : "ignored");
		kill.ifPresent(sessions::submitKill);
	}

	private static Optional<String> profileName(ClientPacketListener connection, UUID uuid) {
		if (connection == null) {
			return Optional.empty();
		}
		PlayerInfo info = connection.getPlayerInfo(uuid);
		return info == null ? Optional.empty() : Optional.ofNullable(info.getProfile().name());
	}
}
