package de.luluksa.xadiasend.net;

import de.luluksa.xadiasend.config.MenuLink;
import de.luluksa.xadiasend.config.ServerAddress;
import java.util.Optional;

/**
 * Server-side settings from {@code GET /api/v1/client/config}; immutable so it can cross threads.
 *
 * @param serverAddress tracked Minecraft server, empty if the backend has none (or an invalid one)
 * @param pauseMenuLink link for the pause menu, empty if the backend has none
 */
public record ClientSettings(Optional<ServerAddress> serverAddress, Optional<MenuLink> pauseMenuLink) {
	public static final ClientSettings NONE = new ClientSettings(Optional.empty(), Optional.empty());
}
