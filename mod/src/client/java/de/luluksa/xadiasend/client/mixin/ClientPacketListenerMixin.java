package de.luluksa.xadiasend.client.mixin;

import de.luluksa.xadiasend.client.XadiaSendClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Observes statistics and login packets. Both handlers first call {@code ensureRunningOnSameThread},
 * which aborts the network-thread invocation, so TAIL injections only run on the client thread.
 */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
	@Inject(method = "handleLogin", at = @At("TAIL"))
	private void xadiasend$afterLogin(ClientboundLoginPacket packet, CallbackInfo ci) {
		XadiaSendClient.tracker().ifPresent(t -> t.onLoginPacket(Minecraft.getInstance()));
	}

	@Inject(method = "handleAwardStats", at = @At("TAIL"))
	private void xadiasend$afterAwardStats(ClientboundAwardStatsPacket packet, CallbackInfo ci) {
		XadiaSendClient.tracker().ifPresent(t -> t.onStatistics(packet.stats()));
	}
}
