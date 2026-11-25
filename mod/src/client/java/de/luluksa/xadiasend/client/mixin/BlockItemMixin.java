package de.luluksa.xadiasend.client.mixin;

import de.luluksa.xadiasend.client.XadiaSendClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Records successful client-side placement predictions of the local player. On the client this
 * method only runs inside {@code MultiPlayerGameMode.startPrediction}, so the prediction handler's
 * current sequence number is the one sent to the server with this placement.
 */
@Mixin(BlockItem.class)
abstract class BlockItemMixin {
	@Inject(method = "place", at = @At("RETURN"))
	private void xadiasend$afterPlace(BlockPlaceContext context, CallbackInfoReturnable<InteractionResult> cir) {
		if (!cir.getReturnValue().consumesAction()) {
			return;
		}
		if (!(context.getLevel() instanceof ClientLevel level)) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (context.getPlayer() == null || context.getPlayer() != mc.player) {
			return;
		}
		XadiaSendClient.tracker().ifPresent(t -> {
			int sequence = ((ClientLevelAccessor) level).xadiasend$getBlockStatePredictionHandler().currentSequence();
			t.onPlacementPredicted(level, sequence, context.getClickedPos(), ((BlockItem) (Object) this).getBlock());
		});
	}
}
