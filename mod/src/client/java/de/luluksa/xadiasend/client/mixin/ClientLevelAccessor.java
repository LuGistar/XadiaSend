package de.luluksa.xadiasend.client.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Access to the package-private prediction handler (sequence number of the current prediction). */
@Mixin(ClientLevel.class)
public interface ClientLevelAccessor {
	@Invoker("getBlockStatePredictionHandler")
	BlockStatePredictionHandler xadiasend$getBlockStatePredictionHandler();
}
