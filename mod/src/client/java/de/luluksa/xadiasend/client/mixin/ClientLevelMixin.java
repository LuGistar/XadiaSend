package de.luluksa.xadiasend.client.mixin;

import de.luluksa.xadiasend.client.XadiaSendClient;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** After a block-changed ack the predicted positions show the server-verified state. */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@Inject(method = "handleBlockChangedAck", at = @At("TAIL"))
	private void xadiasend$afterBlockChangedAck(int sequence, CallbackInfo ci) {
		XadiaSendClient.tracker().ifPresent(t -> t.onBlockChangedAck((ClientLevel) (Object) this, sequence));
	}
}
