package de.luluksa.xadiasend.stats;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Mirror of the native statistics the server has sent since the last login packet.
 *
 * <p>The vanilla server marks <em>all</em> statistics dirty when the player joins
 * ({@code PlayerList.placeNewPlayer → ServerStatsCounter.markAllDirty}) and afterwards only sends
 * changed statistics (always as absolute values). Therefore the first {@code ClientboundAwardStatsPacket}
 * after a login packet contains every non-zero statistic, and merging later packets keeps the
 * mirror complete. Before that first packet the data is incomplete and must never be transmitted.</p>
 *
 * <p>Not thread-safe: only used on the Minecraft client thread.</p>
 */
public final class NativeStatsStore {
	public static final String PLAY_TIME = "minecraft:play_time";
	public static final String DEATHS = "minecraft:deaths";
	public static final String PLAYER_KILLS = "minecraft:player_kills";
	/** Centimetres walked (without sprinting, swimming, flying, ...). */
	public static final String WALK_ONE_CM = "minecraft:walk_one_cm";
	/** Suffix of every distance statistic (walking, sprinting, swimming, flying, riding, ...). */
	public static final String DISTANCE_SUFFIX = "_one_cm";
	/** Damage in tenths of health points. */
	public static final String DAMAGE_DEALT = "minecraft:damage_dealt";
	public static final String DAMAGE_TAKEN = "minecraft:damage_taken";

	private final Map<String, Long> mined = new HashMap<>();
	private final Map<String, Long> killed = new HashMap<>();
	private final Map<String, Long> custom = new HashMap<>();
	/** Item id → (block id placed by that item, minecraft:used value). */
	private final Map<String, BlockItemUse> blockItemsUsed = new HashMap<>();
	private boolean complete;
	private Instant lastUpdate;

	private record BlockItemUse(String blockId, long count) {
	}

	/** Called when a login packet arrives: the server will send a fresh full dump. */
	public void reset() {
		mined.clear();
		killed.clear();
		custom.clear();
		blockItemsUsed.clear();
		complete = false;
		lastUpdate = null;
	}

	public void putMined(String blockId, int value) {
		mined.put(blockId, (long) value);
	}

	public void putKilled(String entityId, int value) {
		killed.put(entityId, (long) value);
	}

	public void putCustom(String statId, int value) {
		custom.put(statId, (long) value);
	}

	/** Records the {@code minecraft:used} statistic of an item that places {@code blockId}. */
	public void putBlockItemUsed(String itemId, String blockId, int value) {
		blockItemsUsed.put(itemId, new BlockItemUse(blockId, value));
	}

	/** Marks the end of one received statistics packet. The first packet completes the mirror. */
	public void packetApplied(Instant now) {
		complete = true;
		lastUpdate = now;
	}

	public boolean isComplete() {
		return complete;
	}

	public Optional<Instant> lastUpdate() {
		return Optional.ofNullable(lastUpdate);
	}

	public long custom(String statId) {
		return custom.getOrDefault(statId, 0L);
	}

	/** Sum of all {@code minecraft:*_one_cm} statistics: every kind of movement, in centimetres. */
	public long totalDistanceCm() {
		long total = 0;
		for (Map.Entry<String, Long> entry : custom.entrySet()) {
			if (entry.getKey().startsWith("minecraft:") && entry.getKey().endsWith(DISTANCE_SUFFIX)) {
				total += entry.getValue();
			}
		}
		return total;
	}

	/** Builds an immutable snapshot, or empty if the first full statistics packet has not arrived yet. */
	public Optional<StatsSnapshot> snapshot(UUID playerUuid, String playerName, UUID sessionId) {
		if (!complete) {
			return Optional.empty();
		}
		Map<String, Long> placed = new TreeMap<>();
		for (BlockItemUse use : blockItemsUsed.values()) {
			placed.merge(use.blockId(), use.count(), Long::sum);
		}
		return Optional.of(new StatsSnapshot(
				playerUuid,
				playerName,
				sessionId,
				lastUpdate,
				custom(PLAY_TIME),
				custom(DEATHS),
				custom(PLAYER_KILLS),
				custom(WALK_ONE_CM),
				totalDistanceCm(),
				custom(DAMAGE_DEALT),
				custom(DAMAGE_TAKEN),
				withoutZeros(mined),
				withoutZeros(placed),
				withoutZeros(killed)));
	}

	private static Map<String, Long> withoutZeros(Map<String, Long> values) {
		Map<String, Long> result = new TreeMap<>();
		values.forEach((key, value) -> {
			if (value > 0) {
				result.put(key, value);
			}
		});
		return result;
	}
}
