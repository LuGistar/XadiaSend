package de.luluksa.xadiasend.kill;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Decides whether a received death message describes a kill by the local player.
 *
 * <p>Locale independent: only the translation key prefix ({@code death.}) and the
 * {@code show_entity} hover events of the arguments are inspected – never the rendered text.
 * A kill is attributed only if argument 0 is a player other than the local player and one of the
 * following arguments references the local player's UUID (melee, projectiles, ".item" and
 * "whilst fighting" variants such as {@code death.attack.arrow}, {@code death.fell.assist},
 * {@code death.attack.explosion.player}).</p>
 */
public final class KillAttribution {
	/** Two identical messages about the same victim within this window are treated as one event. */
	static final Duration DUPLICATE_WINDOW = Duration.ofSeconds(2);

	private final Deque<Recent> recent = new ArrayDeque<>();

	private record Recent(UUID victim, String key, Instant at) {
	}

	/**
	 * @param victimNameLookup resolves the victim's profile name (e.g. from the tab list); may return empty
	 */
	public Optional<KillEvent> attribute(
			DeathMessage message,
			UUID localPlayer,
			UUID sessionId,
			Instant now,
			Function<UUID, Optional<String>> victimNameLookup) {
		if (message.translationKey() == null || !message.translationKey().startsWith("death.")) {
			return Optional.empty();
		}
		if (message.arguments().size() < 2) {
			return Optional.empty();
		}
		DeathMessage.Argument victimArg = message.arguments().getFirst();
		Optional<DeathMessage.EntityRef> victim = victimArg.entity();
		if (victim.isEmpty() || !victim.get().isPlayer() || victim.get().uuid().equals(localPlayer)) {
			return Optional.empty();
		}
		boolean killedByLocal = message.arguments().stream()
				.skip(1)
				.anyMatch(arg -> arg.entity().map(e -> e.uuid().equals(localPlayer)).orElse(false));
		if (!killedByLocal) {
			return Optional.empty();
		}
		UUID victimUuid = victim.get().uuid();
		if (isDuplicate(victimUuid, message.translationKey(), now)) {
			return Optional.empty();
		}
		String name = victimNameLookup.apply(victimUuid)
				.or(() -> victim.get().name())
				.filter(n -> !n.isBlank())
				.orElse(victimArg.text());
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		return Optional.of(new KillEvent(UUID.randomUUID(), sessionId, victimUuid, name, now, message.translationKey()));
	}

	private boolean isDuplicate(UUID victim, String key, Instant now) {
		while (!recent.isEmpty() && Duration.between(recent.peekFirst().at(), now).compareTo(DUPLICATE_WINDOW) > 0) {
			recent.pollFirst();
		}
		for (Recent r : recent) {
			if (r.victim().equals(victim) && r.key().equals(key)) {
				return true;
			}
		}
		recent.addLast(new Recent(victim, key, now));
		return false;
	}
}
