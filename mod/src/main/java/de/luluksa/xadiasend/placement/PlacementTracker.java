package de.luluksa.xadiasend.placement;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongFunction;

/**
 * Counts block placements of the local player that the server has confirmed.
 *
 * <p>The client predicts a placement and tags the use-item packet with a sequence number. The server
 * answers with {@code ClientboundBlockChangedAckPacket(sequence)}; block updates sent for predicted
 * positions before that ack are applied by the client when the ack arrives. A placement is counted
 * only if, after the ack has been processed, the block at the predicted position is still the
 * predicted block. Rejected placements (no permission, spawn protection, anti-cheat, …) are reverted
 * by the server before the ack and are therefore not counted. Each prediction is counted at most once.</p>
 *
 * <p>Not thread-safe: only used on the Minecraft client thread.</p>
 */
public final class PlacementTracker {
	/** Predictions without an ack within this time are discarded (e.g. lost on disconnect). */
	static final Duration PENDING_TIMEOUT = Duration.ofSeconds(30);
	static final int MAX_PENDING = 512;

	/**
	 * @param expectedBlockId block the client predicted at the position (e.g. {@code minecraft:wall_torch})
	 * @param countedBlockId  block the placement is counted for; the block of the used item
	 *                        (e.g. {@code minecraft:torch}), consistent with the native estimate
	 */
	private record Pending(int sequence, long position, String expectedBlockId, String countedBlockId, Instant at) {
	}

	private final List<Pending> pending = new ArrayList<>();
	private final Map<String, Long> confirmed = new TreeMap<>();

	/** Records a successful client-side placement prediction. */
	public void predicted(int sequence, long position, String expectedBlockId, String countedBlockId, Instant now) {
		expire(now);
		if (pending.size() >= MAX_PENDING) {
			pending.removeFirst();
		}
		pending.add(new Pending(sequence, position, expectedBlockId, countedBlockId, now));
	}

	/**
	 * Called after the client processed the ack for {@code ackedSequence}.
	 *
	 * @param currentBlockAt returns the registry id of the block currently at a packed position
	 * @return number of newly confirmed placements
	 */
	public int acknowledged(int ackedSequence, LongFunction<String> currentBlockAt, Instant now) {
		int count = 0;
		Iterator<Pending> it = pending.iterator();
		while (it.hasNext()) {
			Pending p = it.next();
			if (p.sequence() <= ackedSequence) {
				it.remove();
				if (p.expectedBlockId().equals(currentBlockAt.apply(p.position()))) {
					confirmed.merge(p.countedBlockId(), 1L, Long::sum);
					count++;
				}
			}
		}
		expire(now);
		return count;
	}

	/** Drops all unconfirmed predictions (on disconnect or world change). */
	public void clearPending() {
		pending.clear();
	}

	/** Returns and clears the confirmed counts as a batch with a fresh id, or empty if nothing was placed. */
	public Optional<PlacementBatch> drain(UUID playerUuid, String playerName, UUID sessionId, Instant now) {
		if (confirmed.isEmpty()) {
			return Optional.empty();
		}
		PlacementBatch batch = new PlacementBatch(UUID.randomUUID(), playerUuid, playerName, sessionId, now, confirmed);
		confirmed.clear();
		return Optional.of(batch);
	}

	int pendingCount() {
		return pending.size();
	}

	private void expire(Instant now) {
		pending.removeIf(p -> Duration.between(p.at(), now).compareTo(PENDING_TIMEOUT) > 0);
	}
}
