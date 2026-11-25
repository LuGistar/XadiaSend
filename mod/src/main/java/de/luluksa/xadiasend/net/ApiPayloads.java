package de.luluksa.xadiasend.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.luluksa.xadiasend.kill.KillEvent;
import de.luluksa.xadiasend.placement.PlacementBatch;
import de.luluksa.xadiasend.stats.StatsSnapshot;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

/** Builds the JSON request bodies defined in {@code docs/api.md}. */
public final class ApiPayloads {
	public static final String SESSION_START = "/api/v1/session/start";
	public static final String SESSION_HEARTBEAT = "/api/v1/session/heartbeat";
	public static final String SESSION_END = "/api/v1/session/end";
	public static final String STATISTICS_SYNC = "/api/v1/statistics/sync";
	public static final String KILL_EVENTS = "/api/v1/events/kills";
	public static final String PLACEMENTS = "/api/v1/events/placements";

	static final int MAX_NAME_LENGTH = 64;

	private ApiPayloads() {
	}

	public static String timestamp(Instant instant) {
		return instant.truncatedTo(ChronoUnit.MILLIS).toString();
	}

	private static JsonObject player(UUID playerUuid, String playerName) {
		JsonObject json = new JsonObject();
		json.addProperty("player_uuid", playerUuid.toString());
		json.addProperty("player_name", truncate(playerName));
		return json;
	}

	public static JsonObject sessionStart(UUID sessionId, UUID playerUuid, String playerName, Instant joinedAt) {
		JsonObject json = player(playerUuid, playerName);
		json.addProperty("session_id", sessionId.toString());
		json.addProperty("joined_at", timestamp(joinedAt));
		return json;
	}

	public static JsonObject heartbeat(UUID sessionId, UUID playerUuid, String playerName, Instant sentAt) {
		JsonObject json = player(playerUuid, playerName);
		json.addProperty("session_id", sessionId.toString());
		json.addProperty("sent_at", timestamp(sentAt));
		return json;
	}

	public static JsonObject sessionEnd(UUID sessionId, UUID playerUuid, String playerName, Instant leftAt) {
		JsonObject json = player(playerUuid, playerName);
		json.addProperty("session_id", sessionId.toString());
		json.addProperty("left_at", timestamp(leftAt));
		return json;
	}

	public static JsonObject statistics(StatsSnapshot snapshot) {
		JsonObject json = player(snapshot.playerUuid(), snapshot.playerName());
		json.addProperty("session_id", snapshot.sessionId().toString());
		json.addProperty("captured_at", timestamp(snapshot.capturedAt()));
		json.addProperty("playtime_ticks", snapshot.playtimeTicks());
		json.addProperty("deaths", snapshot.deaths());
		json.addProperty("player_kills", snapshot.playerKills());
		json.add("blocks_mined", counters(snapshot.blocksMined()));
		json.add("blocks_placed_estimated", counters(snapshot.blocksPlacedEstimated()));
		json.add("mobs_killed", counters(snapshot.mobsKilled()));
		return json;
	}

	public static JsonObject kill(UUID playerUuid, String playerName, KillEvent event) {
		JsonObject json = player(playerUuid, playerName);
		JsonObject item = new JsonObject();
		item.addProperty("event_id", event.eventId().toString());
		item.addProperty("session_id", event.sessionId().toString());
		item.addProperty("victim_uuid", event.victimUuid() == null ? null : event.victimUuid().toString());
		item.addProperty("victim_name", truncate(event.victimName()));
		item.addProperty("killed_at", timestamp(event.killedAt()));
		item.addProperty("death_message_key", event.deathMessageKey());
		JsonArray events = new JsonArray();
		events.add(item);
		json.add("events", events);
		return json;
	}

	public static JsonObject placements(PlacementBatch batch) {
		JsonObject json = player(batch.playerUuid(), batch.playerName());
		json.addProperty("batch_id", batch.batchId().toString());
		json.addProperty("session_id", batch.sessionId().toString());
		json.addProperty("captured_at", timestamp(batch.capturedAt()));
		json.add("placements", counters(batch.placements()));
		return json;
	}

	private static JsonObject counters(Map<String, Long> values) {
		JsonObject json = new JsonObject();
		values.entrySet().stream()
				.sorted(Map.Entry.comparingByKey())
				.forEach(e -> json.addProperty(e.getKey(), e.getValue()));
		return json;
	}

	private static String truncate(String name) {
		String trimmed = name == null ? "" : name.strip();
		return trimmed.length() <= MAX_NAME_LENGTH ? trimmed : trimmed.substring(0, MAX_NAME_LENGTH);
	}
}
