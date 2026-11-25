package de.luluksa.xadiasend.kill;

import java.time.Instant;
import java.util.UUID;

/** A PvP kill by the local player with a recognised victim. {@code eventId} makes it idempotent. */
public record KillEvent(
		UUID eventId,
		UUID sessionId,
		UUID victimUuid,
		String victimName,
		Instant killedAt,
		String deathMessageKey) {
}
