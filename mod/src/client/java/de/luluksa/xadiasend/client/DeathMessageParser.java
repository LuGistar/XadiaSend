package de.luluksa.xadiasend.client;

import de.luluksa.xadiasend.kill.DeathMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * Converts a received chat component into a {@link DeathMessage} without looking at rendered text:
 * only the translation key and the {@code show_entity} hover events of the arguments are used.
 */
final class DeathMessageParser {
	private static final int MAX_DEPTH = 4;

	private DeathMessageParser() {
	}

	static Optional<DeathMessage> parse(Component message) {
		Optional<TranslatableContents> translatable = findDeathTranslation(message, 0);
		if (translatable.isEmpty()) {
			return Optional.empty();
		}
		TranslatableContents contents = translatable.get();
		List<DeathMessage.Argument> arguments = new ArrayList<>();
		for (Object arg : contents.getArgs()) {
			if (arg instanceof Component component) {
				arguments.add(new DeathMessage.Argument(component.getString(), findEntity(component, 0)));
			} else {
				arguments.add(new DeathMessage.Argument(String.valueOf(arg), Optional.empty()));
			}
		}
		return Optional.of(new DeathMessage(contents.getKey(), arguments));
	}

	/** The death message is normally the root component; tolerate a wrapping parent (e.g. a prefix). */
	private static Optional<TranslatableContents> findDeathTranslation(Component component, int depth) {
		if (component.getContents() instanceof TranslatableContents tc && tc.getKey().startsWith("death.")) {
			return Optional.of(tc);
		}
		if (depth >= 1) {
			return Optional.empty();
		}
		for (Component sibling : component.getSiblings()) {
			Optional<TranslatableContents> found = findDeathTranslation(sibling, depth + 1);
			if (found.isPresent()) {
				return found;
			}
		}
		return Optional.empty();
	}

	private static Optional<DeathMessage.EntityRef> findEntity(Component component, int depth) {
		if (component.getStyle().getHoverEvent() instanceof HoverEvent.ShowEntity showEntity) {
			HoverEvent.EntityTooltipInfo info = showEntity.entity();
			String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(info.type).toString();
			return Optional.of(new DeathMessage.EntityRef(info.uuid, typeId, info.name.map(Component::getString)));
		}
		if (depth >= MAX_DEPTH) {
			return Optional.empty();
		}
		for (Component sibling : component.getSiblings()) {
			Optional<DeathMessage.EntityRef> found = findEntity(sibling, depth + 1);
			if (found.isPresent()) {
				return found;
			}
		}
		return Optional.empty();
	}
}
