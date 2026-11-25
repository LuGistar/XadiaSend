package de.luluksa.xadiasend.session;

import com.google.gson.JsonObject;
import de.luluksa.xadiasend.kill.KillEvent;
import de.luluksa.xadiasend.net.ApiPayloads;
import de.luluksa.xadiasend.net.QueueItem;
import de.luluksa.xadiasend.placement.PlacementBatch;
import de.luluksa.xadiasend.stats.StatsSnapshot;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Session state machine and scheduling, independent of Minecraft classes.
 *
 * <pre>
 *   IDLE --join(tracked server)--> ACTIVE --disconnect--> IDLE
 * </pre>
 *
 * While ACTIVE: heartbeat every {@code heartbeatInterval}, statistics request every {@code syncInterval}
 * (the first immediately), confirmed placements flushed with every statistics sync. Everything that is
 * queued carries the session id and player of the session it was recorded in, so data recorded in one
 * session is never attributed to another. Only used on the Minecraft client thread.
 */
public final class SessionManager {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");

	/** Snapshot of the identity of the current session. */
	public record ActiveSession(UUID sessionId, UUID playerUuid, String playerName, Instant joinedAt) {
	}

	/** Actions the Minecraft glue has to perform after {@link #tick(Instant)}. */
	public record TickActions(boolean requestStatistics, boolean flushPlacements) {
		static final TickActions NONE = new TickActions(false, false);
	}

	private final Outbox outbox;
	private final Duration heartbeatInterval;
	private final Duration syncInterval;
	private ActiveSession session;
	private Instant nextHeartbeat;
	private Instant nextStatsRequest;
	private Instant lastSnapshotCapturedAt;

	public SessionManager(Outbox outbox, Duration heartbeatInterval, Duration syncInterval) {
		this.outbox = outbox;
		this.heartbeatInterval = heartbeatInterval;
		this.syncInterval = syncInterval;
	}

	public Optional<ActiveSession> current() {
		return Optional.ofNullable(session);
	}

	public boolean isActive() {
		return session != null;
	}

	/** Starts a session; an already active session is ended first (e.g. missed disconnect). */
	public ActiveSession start(UUID playerUuid, String playerName, Instant now) {
		if (session != null) {
			end(now, Optional.empty(), Optional.empty());
		}
		session = new ActiveSession(UUID.randomUUID(), playerUuid, playerName, now);
		nextHeartbeat = now.plus(heartbeatInterval);
		nextStatsRequest = now; // request the full statistics dump right away
		lastSnapshotCapturedAt = null;
		JsonObject body = ApiPayloads.sessionStart(session.sessionId(), playerUuid, playerName, now);
		outbox.enqueue(item(QueueItem.Kind.SESSION_START, ApiPayloads.SESSION_START, body, now));
		LOG.info("[XadiaSend] Session {} started for {} ({})", session.sessionId(), playerName, playerUuid);
		return session;
	}

	public TickActions tick(Instant now) {
		if (session == null) {
			return TickActions.NONE;
		}
		if (!now.isBefore(nextHeartbeat)) {
			outbox.heartbeat(ApiPayloads.heartbeat(session.sessionId(), session.playerUuid(), session.playerName(), now)
					.toString());
			nextHeartbeat = now.plus(heartbeatInterval);
		}
		boolean requestStats = false;
		if (!now.isBefore(nextStatsRequest)) {
			requestStats = true;
			nextStatsRequest = now.plus(syncInterval);
		}
		return new TickActions(requestStats, requestStats);
	}

	/** Queues a complete snapshot. Snapshots of other sessions or older than the last one are ignored. */
	public boolean submitSnapshot(StatsSnapshot snapshot) {
		if (session == null || !snapshot.sessionId().equals(session.sessionId())
				|| !snapshot.playerUuid().equals(session.playerUuid())) {
			return false;
		}
		if (lastSnapshotCapturedAt != null && !snapshot.capturedAt().isAfter(lastSnapshotCapturedAt)) {
			return false;
		}
		lastSnapshotCapturedAt = snapshot.capturedAt();
		outbox.enqueue(item(QueueItem.Kind.STATISTICS, ApiPayloads.STATISTICS_SYNC, ApiPayloads.statistics(snapshot),
				snapshot.capturedAt()));
		return true;
	}

	public boolean submitKill(KillEvent event) {
		if (session == null || !event.sessionId().equals(session.sessionId())) {
			return false;
		}
		outbox.enqueue(new QueueItem(event.eventId().toString(), QueueItem.Kind.KILL, ApiPayloads.KILL_EVENTS,
				session.playerUuid().toString(), ApiPayloads.timestamp(event.killedAt()),
				ApiPayloads.kill(session.playerUuid(), session.playerName(), event).toString()));
		LOG.info("[XadiaSend] Recorded PvP kill of {}", event.victimName());
		return true;
	}

	public boolean submitPlacements(PlacementBatch batch) {
		if (session == null || !batch.sessionId().equals(session.sessionId())) {
			return false;
		}
		outbox.enqueue(new QueueItem(batch.batchId().toString(), QueueItem.Kind.PLACEMENTS, ApiPayloads.PLACEMENTS,
				batch.playerUuid().toString(), ApiPayloads.timestamp(batch.capturedAt()),
				ApiPayloads.placements(batch).toString()));
		return true;
	}

	/**
	 * Ends the session: queues the last complete snapshot and pending placements, then the session end.
	 */
	public void end(Instant now, Optional<StatsSnapshot> finalSnapshot, Optional<PlacementBatch> finalPlacements) {
		if (session == null) {
			return;
		}
		finalSnapshot.ifPresent(this::submitSnapshot);
		finalPlacements.ifPresent(this::submitPlacements);
		outbox.clearHeartbeat();
		JsonObject body = ApiPayloads.sessionEnd(session.sessionId(), session.playerUuid(), session.playerName(), now);
		outbox.enqueue(item(QueueItem.Kind.SESSION_END, ApiPayloads.SESSION_END, body, now));
		LOG.info("[XadiaSend] Session {} ended", session.sessionId());
		session = null;
	}

	private QueueItem item(QueueItem.Kind kind, String path, JsonObject body, Instant createdAt) {
		return new QueueItem(UUID.randomUUID().toString(), kind, path, session.playerUuid().toString(),
				ApiPayloads.timestamp(createdAt), body.toString());
	}
}
