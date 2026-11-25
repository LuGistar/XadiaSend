package de.luluksa.xadiasend.stats;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable, complete set of absolute native statistics of the local player at {@code capturedAt}.
 * Created on the client thread and safe to hand to background threads.
 */
public record StatsSnapshot(
		UUID playerUuid,
		String playerName,
		UUID sessionId,
		Instant capturedAt,
		long playtimeTicks,
		long deaths,
		long playerKills,
		long distanceWalkedCm,
		long distanceTotalCm,
		long damageDealt,
		long damageTaken,
		Map<String, Long> blocksMined,
		Map<String, Long> blocksPlacedEstimated,
		Map<String, Long> mobsKilled) {

	public StatsSnapshot {
		blocksMined = Map.copyOf(blocksMined);
		blocksPlacedEstimated = Map.copyOf(blocksPlacedEstimated);
		mobsKilled = Map.copyOf(mobsKilled);
	}
}
