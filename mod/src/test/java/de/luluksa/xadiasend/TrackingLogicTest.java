package de.luluksa.xadiasend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.luluksa.xadiasend.kill.DeathMessage;
import de.luluksa.xadiasend.kill.KillAttribution;
import de.luluksa.xadiasend.kill.KillEvent;
import de.luluksa.xadiasend.net.ApiPayloads;
import de.luluksa.xadiasend.placement.PlacementBatch;
import de.luluksa.xadiasend.placement.PlacementTracker;
import de.luluksa.xadiasend.stats.NativeStatsStore;
import de.luluksa.xadiasend.stats.StatsSnapshot;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrackingLogicTest {
	private static final UUID LOCAL = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
	private static final UUID VICTIM = UUID.fromString("f81d4fae-7dec-11d0-a765-00a0c91e6bf6");
	private static final UUID SESSION = UUID.fromString("7c4c1f0e-5f4c-4d6c-9a87-0f0d0a3b8c11");
	private static final Instant T0 = Instant.parse("2026-11-25T17:00:00Z");

	// ------------------------------------------------------------------ statistics snapshots

	@Test
	void snapshotIsUnavailableUntilFirstPacket() {
		NativeStatsStore store = new NativeStatsStore();
		store.putMined("minecraft:stone", 5);
		assertTrue(store.snapshot(LOCAL, "LuLuksa", SESSION).isEmpty(), "incomplete data must not be sent");
		store.packetApplied(T0);
		assertTrue(store.snapshot(LOCAL, "LuLuksa", SESSION).isPresent());
		store.reset();
		assertTrue(store.snapshot(LOCAL, "LuLuksa", SESSION).isEmpty(), "login resets completeness");
	}

	@Test
	void snapshotContainsAbsoluteMergedValues() {
		NativeStatsStore store = new NativeStatsStore();
		store.putMined("minecraft:stone", 500);
		store.putMined("minecraft:dirt", 0);
		store.putCustom(NativeStatsStore.PLAY_TIME, 72_000);
		store.putCustom(NativeStatsStore.DEATHS, 3);
		store.putCustom(NativeStatsStore.PLAYER_KILLS, 2);
		store.putKilled("minecraft:zombie", 10);
		store.putKilled("minecraft:player", 2);
		store.putBlockItemUsed("minecraft:redstone", "minecraft:redstone_wire", 7);
		store.putBlockItemUsed("minecraft:torch", "minecraft:torch", 4);
		store.packetApplied(T0);
		// A later packet only contains changed statistics, again as absolute values.
		store.putMined("minecraft:stone", 510);
		store.packetApplied(T0.plusSeconds(60));

		StatsSnapshot snapshot = store.snapshot(LOCAL, "LuLuksa", SESSION).orElseThrow();
		assertEquals(T0.plusSeconds(60), snapshot.capturedAt());
		assertEquals(72_000, snapshot.playtimeTicks());
		assertEquals(3, snapshot.deaths());
		assertEquals(2, snapshot.playerKills());
		assertEquals(Map.of("minecraft:stone", 510L), snapshot.blocksMined());
		assertEquals(Map.of("minecraft:redstone_wire", 7L, "minecraft:torch", 4L), snapshot.blocksPlacedEstimated());
		assertEquals(Map.of("minecraft:zombie", 10L, "minecraft:player", 2L), snapshot.mobsKilled());
	}

	@Test
	void statisticsPayloadMatchesApiContract() {
		StatsSnapshot snapshot = new StatsSnapshot(LOCAL, "LuLuksa", SESSION, Instant.parse("2026-11-25T17:41:00.123456Z"),
				3_030_000, 12, 8, Map.of("minecraft:stone", 12_450L), Map.of("minecraft:oak_planks", 4200L),
				Map.of("minecraft:zombie", 320L));
		JsonObject json = ApiPayloads.statistics(snapshot);
		assertEquals(LOCAL.toString(), json.get("player_uuid").getAsString());
		assertEquals("LuLuksa", json.get("player_name").getAsString());
		assertEquals(SESSION.toString(), json.get("session_id").getAsString());
		assertEquals("2026-11-25T17:41:00.123Z", json.get("captured_at").getAsString());
		assertEquals(3_030_000, json.get("playtime_ticks").getAsLong());
		assertEquals(12_450, json.getAsJsonObject("blocks_mined").get("minecraft:stone").getAsLong());
		assertEquals(4200, json.getAsJsonObject("blocks_placed_estimated").get("minecraft:oak_planks").getAsLong());
		assertEquals(320, json.getAsJsonObject("mobs_killed").get("minecraft:zombie").getAsLong());
		assertEquals(json, JsonParser.parseString(json.toString()), "round trip");
	}

	@Test
	void killPayloadMatchesApiContract() {
		KillEvent event = new KillEvent(UUID.randomUUID(), SESSION, VICTIM, "Player2", T0, "death.attack.player");
		JsonObject json = ApiPayloads.kill(LOCAL, "LuLuksa", event);
		JsonObject item = json.getAsJsonArray("events").get(0).getAsJsonObject();
		assertEquals(event.eventId().toString(), item.get("event_id").getAsString());
		assertEquals(VICTIM.toString(), item.get("victim_uuid").getAsString());
		assertEquals("Player2", item.get("victim_name").getAsString());
		assertEquals("2026-11-25T17:00:00Z", item.get("killed_at").getAsString());
	}

	// ------------------------------------------------------------------ PvP attribution

	private static DeathMessage.Argument player(UUID uuid, String name) {
		return new DeathMessage.Argument(name, Optional.of(new DeathMessage.EntityRef(uuid, "minecraft:player",
				Optional.of(name))));
	}

	private static DeathMessage.Argument mob(String type, String name) {
		return new DeathMessage.Argument(name, Optional.of(new DeathMessage.EntityRef(UUID.randomUUID(), type,
				Optional.empty())));
	}

	private static Optional<KillEvent> attribute(KillAttribution attribution, DeathMessage message, Instant at) {
		return attribution.attribute(message, LOCAL, SESSION, at, uuid -> Optional.empty());
	}

	@Test
	void meleeProjectileAndIndirectKillsAreAttributed() {
		KillAttribution attribution = new KillAttribution();
		List<String> keys = List.of("death.attack.player", "death.attack.arrow", "death.attack.player.item",
				"death.fell.assist", "death.attack.explosion.player", "death.attack.trident");
		Instant at = T0;
		for (String key : keys) {
			DeathMessage message = new DeathMessage(key, List.of(player(VICTIM, "Player2"), player(LOCAL, "LuLuksa"),
					new DeathMessage.Argument("[Sword]", Optional.empty())));
			Optional<KillEvent> kill = attribute(attribution, message, at);
			assertTrue(kill.isPresent(), key);
			assertEquals("Player2", kill.get().victimName());
			assertEquals(VICTIM, kill.get().victimUuid());
			assertEquals(key, kill.get().deathMessageKey());
			at = at.plusSeconds(10);
		}
	}

	@Test
	void killsByOthersMobsAndOwnDeathsAreIgnored() {
		KillAttribution attribution = new KillAttribution();
		UUID other = UUID.randomUUID();
		// killed by another player
		assertTrue(attribute(attribution, new DeathMessage("death.attack.player",
				List.of(player(VICTIM, "Player2"), player(other, "Player3"))), T0).isEmpty());
		// local player died
		assertTrue(attribute(attribution, new DeathMessage("death.attack.player",
				List.of(player(LOCAL, "LuLuksa"), player(VICTIM, "Player2"))), T0).isEmpty());
		// named mob killed by local player (victim is no player)
		assertTrue(attribute(attribution, new DeathMessage("death.attack.player",
				List.of(mob("minecraft:wolf", "Rex"), player(LOCAL, "LuLuksa"))), T0).isEmpty());
		// player killed by a mob
		assertTrue(attribute(attribution, new DeathMessage("death.attack.mob",
				List.of(player(VICTIM, "Player2"), mob("minecraft:zombie", "Zombie"))), T0).isEmpty());
		// non-death translation and messages without hover data (e.g. plugin-formatted text)
		assertTrue(attribute(attribution, new DeathMessage("chat.type.text",
				List.of(player(VICTIM, "Player2"), player(LOCAL, "LuLuksa"))), T0).isEmpty());
		assertTrue(attribute(attribution, new DeathMessage("death.attack.player", List.of(
				new DeathMessage.Argument("Player2", Optional.empty()),
				new DeathMessage.Argument("LuLuksa", Optional.empty()))), T0).isEmpty());
		assertTrue(attribute(attribution, new DeathMessage("death.attack.generic",
				List.of(player(VICTIM, "Player2"))), T0).isEmpty());
	}

	@Test
	void duplicateMessagesAreDeduplicatedAndEventIdsAreUnique() {
		KillAttribution attribution = new KillAttribution();
		DeathMessage message = new DeathMessage("death.attack.player", List.of(player(VICTIM, "Player2"),
				player(LOCAL, "LuLuksa")));
		Optional<KillEvent> first = attribute(attribution, message, T0);
		assertTrue(first.isPresent());
		assertTrue(attribute(attribution, message, T0.plusMillis(500)).isEmpty(), "same message twice");
		Optional<KillEvent> later = attribute(attribution, message, T0.plusSeconds(30));
		assertTrue(later.isPresent(), "a second kill later is a new event");
		assertFalse(first.get().eventId().equals(later.get().eventId()));
	}

	@Test
	void victimNamePrefersProfileName() {
		KillAttribution attribution = new KillAttribution();
		DeathMessage message = new DeathMessage("death.attack.player", List.of(
				new DeathMessage.Argument("[Team] Player2", Optional.of(new DeathMessage.EntityRef(VICTIM,
						"minecraft:player", Optional.of("Player2")))),
				player(LOCAL, "LuLuksa")));
		KillEvent kill = attribution.attribute(message, LOCAL, SESSION, T0, uuid -> Optional.of("Player2Profile"))
				.orElseThrow();
		assertEquals("Player2Profile", kill.victimName());
	}

	// ------------------------------------------------------------------ placements

	@Test
	void onlyServerConfirmedPlacementsAreCountedOnce() {
		PlacementTracker tracker = new PlacementTracker();
		Map<Long, String> world = new HashMap<>();
		tracker.predicted(1, 100L, "minecraft:stone", "minecraft:stone", T0);
		tracker.predicted(2, 200L, "minecraft:wall_torch", "minecraft:torch", T0);
		tracker.predicted(3, 300L, "minecraft:dirt", "minecraft:dirt", T0);
		world.put(100L, "minecraft:stone");
		world.put(200L, "minecraft:wall_torch");
		world.put(300L, "minecraft:air"); // rejected by the server and reverted before the ack

		assertEquals(2, tracker.acknowledged(3, world::get, T0));
		assertEquals(0, tracker.acknowledged(3, world::get, T0), "an ack is processed only once");

		PlacementBatch batch = tracker.drain(LOCAL, "LuLuksa", SESSION, T0).orElseThrow();
		assertEquals(Map.of("minecraft:stone", 1L, "minecraft:torch", 1L), batch.placements());
		assertTrue(tracker.drain(LOCAL, "LuLuksa", SESSION, T0).isEmpty(), "drained counts are not repeated");
	}

	@Test
	void unacknowledgedPredictionsWaitAndExpire() {
		PlacementTracker tracker = new PlacementTracker();
		tracker.predicted(5, 1L, "minecraft:stone", "minecraft:stone", T0);
		assertEquals(0, tracker.acknowledged(4, pos -> "minecraft:stone", T0), "ack for older sequence");
		assertEquals(1, tracker.acknowledged(5, pos -> "minecraft:stone", T0));
		// A prediction whose ack never arrives is discarded after the timeout and never counted.
		tracker.predicted(6, 1L, "minecraft:stone", "minecraft:stone", T0);
		tracker.predicted(7, 2L, "minecraft:dirt", "minecraft:dirt", T0.plusSeconds(120));
		assertEquals(1, tracker.acknowledged(7, pos -> pos == 1L ? "minecraft:stone" : "minecraft:dirt",
				T0.plusSeconds(121)), "only the fresh prediction is confirmed");
	}
}
