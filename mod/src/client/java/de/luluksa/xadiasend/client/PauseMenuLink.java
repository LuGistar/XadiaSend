package de.luluksa.xadiasend.client;

import com.mojang.blaze3d.Blaze3D;
import de.luluksa.xadiasend.config.MenuLink;
import java.util.Optional;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.PlainTextButton;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shows the backend-provided link at the bottom edge of the pause menu; a click opens it in the browser.
 * Uses Fabric's screen events instead of a mixin so that replaced pause screens (Dawn Client) work too.
 */
final class PauseMenuLink {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend");
	private static final int BOTTOM_MARGIN = 4;
	private static final int SIDE_MARGIN = 8;
	private static final String PAUSE_TITLE_KEY = "menu.game";

	/** Set from the client thread (or before the game runs), read when the pause menu is built. */
	private static volatile Optional<MenuLink> link = Optional.empty();

	private PauseMenuLink() {
	}

	/** Takes effect the next time the pause menu opens. */
	static void set(Optional<MenuLink> value) {
		link = value;
	}

	static void register() {
		ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
			try {
				if (isPauseMenu(screen)) {
					link.ifPresent(l -> addButton(screen, l, width, height));
				}
			} catch (RuntimeException e) {
				LOG.warn("[XadiaSend] Could not add the pause menu link", e);
			}
		});
	}

	/**
	 * The vanilla pause menu, or a client's replacement for it (e.g. Dawn's native pause screen), recognised by
	 * the title "menu.game" that both use. F3+Esc ("menu.paused", no menu) is excluded.
	 */
	static boolean isPauseMenu(Screen screen) {
		if (screen instanceof PauseScreen pause) {
			return pause.showsPauseMenu();
		}
		Component title = screen.getTitle();
		return title != null && title.getContents() instanceof TranslatableContents t && PAUSE_TITLE_KEY.equals(t.getKey());
	}

	private static void addButton(Screen screen, MenuLink link, int width, int height) {
		Font font = Screens.getFont(screen);
		String label = link.label();
		int maxWidth = Math.max(20, width - 2 * SIDE_MARGIN);
		if (font.width(label) > maxWidth) {
			label = font.plainSubstrByWidth(label, maxWidth - font.width("…")) + "…";
		}
		Component text = Component.literal(label);
		int textWidth = font.width(text);
		int y = height - font.lineHeight - BOTTOM_MARGIN;
		Screens.getWidgets(screen).add(new PlainTextButton((width - textWidth) / 2, y, textWidth, font.lineHeight + 1,
				text, button -> open(link), font));
	}

	private static void open(MenuLink link) {
		try {
			Blaze3D.openUri(link.url());
		} catch (RuntimeException e) {
			LOG.warn("[XadiaSend] Could not open {} in the browser: {}", link.url(), e.getMessage());
		}
	}
}
