package de.luluksa.xadiasend.placement;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Confirmed placements since the previous batch; applied exactly once by the backend per {@code batchId}. */
public record PlacementBatch(
		UUID batchId,
		UUID playerUuid,
		String playerName,
		UUID sessionId,
		Instant capturedAt,
		Map<String, Long> placements) {

	public PlacementBatch {
		placements = Map.copyOf(placements);
	}
}
