package de.luluksa.xadiasend.kill;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Structured content of a vanilla death message, extracted from the translatable chat component.
 *
 * @param translationKey key of the translatable component, e.g. {@code death.attack.player}
 * @param arguments      the component arguments in order; argument 0 is the victim
 */
public record DeathMessage(String translationKey, List<Argument> arguments) {

	public DeathMessage {
		arguments = List.copyOf(arguments);
	}

	/**
	 * One argument of the message. {@code entity} is present if the argument carries a
	 * {@code show_entity} hover event (vanilla adds it to every entity display name).
	 */
	public record Argument(String text, Optional<EntityRef> entity) {
	}

	/** Entity referenced by a {@code show_entity} hover event. */
	public record EntityRef(UUID uuid, String entityTypeId, Optional<String> name) {
		public boolean isPlayer() {
			return "minecraft:player".equals(entityTypeId);
		}
	}
}
