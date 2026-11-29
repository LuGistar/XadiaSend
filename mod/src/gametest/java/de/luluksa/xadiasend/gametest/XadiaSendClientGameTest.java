package de.luluksa.xadiasend.gametest;

import de.luluksa.xadiasend.client.ClientTracker;
import de.luluksa.xadiasend.client.XadiaSendClient;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.PlainTextButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * End-to-end test with a real client and an unmodified dedicated server (the mod is client-only).
 *
 * <p>Scenario: join → full statistics dump → place a dirt block → mine it → receive a vanilla-style PvP
 * death message naming the local player as killer → die and respawn → periodic sync → disconnect.
 * The resulting backend state is verified separately (see docs/installation.md).</p>
 */
public final class XadiaSendClientGameTest implements FabricClientGameTest {
	private static final Logger LOG = LoggerFactory.getLogger("XadiaSend-GameTest");
	public static final UUID VICTIM_UUID = UUID.fromString("0f1e2d3c-4b5a-4968-8776-655443322110");
	public static final String VICTIM_NAME = "GametestVictim";
	private static final String PLAYER = "XadiaTester";

	@Override
	public void runTest(ClientGameTestContext context) {
		Properties properties = new Properties();
		properties.setProperty("server-port", "25599");
		try (TestDedicatedServerContext server = context.worldBuilder().createServer(properties);
				TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();

			context.waitFor(mc -> XadiaSendClient.tracker().flatMap(ClientTracker::activeSessionId).isPresent(), 200);
			context.waitFor(mc -> XadiaSendClient.tracker().map(ClientTracker::hasCompleteStatistics).orElse(false), 400);
			LOG.info("Session active and full statistics received");

			checkPauseMenuLink(context);

			// --- place and mine a block --------------------------------------------------------------
			server.runCommand("gamemode survival " + PLAYER);
			BlockPos feet = server.computeOnServer(s -> s.getPlayerList().getPlayerByName(PLAYER).blockPosition());
			BlockPos placed = feet.east(1);
			BlockPos support = feet.east(2);
			server.runCommand("fill %d %d %d %d %d %d minecraft:air".formatted(placed.getX(), placed.getY(),
					placed.getZ(), placed.getX(), placed.getY() + 1, placed.getZ()));
			server.runCommand("setblock %d %d %d minecraft:dirt".formatted(support.getX(), support.getY(), support.getZ()));
			server.runCommand("item replace entity " + PLAYER + " weapon.mainhand with minecraft:dirt 16");
			connection.waitForClientboundPackets();
			context.waitTicks(10);

			context.getInput().lookAt(support);
			context.getInput().pressKey(options -> options.keyUse);
			connection.waitForServerboundPackets();
			connection.waitForClientboundPackets();
			context.waitTicks(10);
			boolean isPlaced = context.computeOnClient(mc -> mc.level.getBlockState(placed).is(Blocks.DIRT));
			if (!isPlaced) {
				throw new AssertionError("Dirt was not placed at " + placed);
			}
			LOG.info("Placed dirt at {}", placed);

			context.getInput().lookAt(placed);
			context.getInput().holdKeyFor(options -> options.keyAttack, 60);
			connection.waitForServerboundPackets();
			connection.waitForClientboundPackets();
			context.waitTicks(10);
			boolean isMined = context.computeOnClient(mc -> mc.level.getBlockState(placed).isAir());
			if (!isMined) {
				throw new AssertionError("Dirt at " + placed + " was not mined");
			}
			LOG.info("Mined dirt at {}", placed);

			// --- PvP death messages (vanilla structure: translatable + show_entity hover) --------------
			server.runCommand("tellraw @a {\"translate\":\"death.attack.player\",\"with\":[{\"text\":\"" + VICTIM_NAME
					+ "\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:player\",\"uuid\":\""
					+ VICTIM_UUID + "\",\"name\":\"" + VICTIM_NAME + "\"}},{\"selector\":\"@p\"}]}");
			// Killed by someone else: must not be attributed.
			server.runCommand("tellraw @a {\"translate\":\"death.attack.player\",\"with\":[{\"text\":\"OtherVictim\","
					+ "\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:player\",\"uuid\":\""
					+ UUID.randomUUID() + "\",\"name\":\"OtherVictim\"}},{\"text\":\"SomeoneElse\",\"hover_event\":"
					+ "{\"action\":\"show_entity\",\"id\":\"minecraft:player\",\"uuid\":\"" + UUID.randomUUID()
					+ "\",\"name\":\"SomeoneElse\"}}]}");
			connection.waitForClientboundPackets();

			// --- die and respawn: statistics must stay complete across player re-creation --------------
			server.runCommand("kill " + PLAYER);
			context.waitForScreen(DeathScreen.class);
			context.waitTicks(30); // the respawn button is enabled after a short delay
			context.clickScreenButton("deathScreen.respawn");
			context.waitForScreen(null);

			// --- wait for at least one periodic sync (syncIntervalSeconds = 10) -----------------------
			context.waitTicks(20 * 15);
			if (!XadiaSendClient.tracker().map(ClientTracker::hasCompleteStatistics).orElse(false)) {
				throw new AssertionError("Statistics should still be complete after respawn");
			}
		}
		// Disconnected: final snapshot and session end are queued. Give the worker time.
		context.waitTicks(20 * 5);
		if (XadiaSendClient.tracker().flatMap(ClientTracker::activeSessionId).isPresent()) {
			throw new AssertionError("Session must end on disconnect");
		}
		LOG.info("XadiaSend client game test finished");
	}

	/**
	 * Opens the pause menu and takes a screenshot. With XADIASEND_GAMETEST_LINK_LABEL set (the backend's
	 * PAUSE_MENU_LINK_LABEL) the link must be shown at the bottom edge.
	 */
	private static void checkPauseMenuLink(ClientGameTestContext context) {
		checkPauseMenuLink(context, () -> new PauseScreen(true), "xadiasend-pause-menu");
		// Clients like Dawn replace the pause menu with their own screen titled "menu.game".
		checkPauseMenuLink(context, () -> new Screen(Component.translatable("menu.game")) {
		}, "xadiasend-replaced-pause-menu");
	}

	private static void checkPauseMenuLink(ClientGameTestContext context, Supplier<Screen> screen, String shot) {
		String expected = System.getenv("XADIASEND_GAMETEST_LINK_LABEL");
		context.setScreen(screen);
		context.waitTicks(5);
		context.takeScreenshot(shot);
		if (expected != null && !expected.isBlank()) {
			boolean shown = context.computeOnClient(mc -> Screens.getWidgets(mc.gui.screen()).stream()
					.anyMatch(w -> w instanceof PlainTextButton && w.getMessage().getString().equals(expected)
							&& w.getY() + w.getHeight() <= mc.gui.screen().height && w.getY() > mc.gui.screen().height - 20));
			if (!shown) {
				throw new AssertionError("Pause menu link '" + expected + "' is not shown at the bottom edge (" + shot + ")");
			}
			LOG.info("Pause menu link '{}' is shown ({})", expected, shot);
		}
		context.setScreen(() -> null);
		context.waitTicks(2);
	}
}
