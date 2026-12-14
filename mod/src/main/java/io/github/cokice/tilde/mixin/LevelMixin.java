package io.github.cokice.tilde.mixin;

import io.github.cokice.tilde.undo.UndoRecorder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Level.class)
public abstract class LevelMixin {
	@Inject(method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z", at = @At("HEAD"))
	private void tilde$recordForUndo(final BlockPos pos, final BlockState state, final int flags, final int updateLimit, final CallbackInfoReturnable<Boolean> cir) {
		UndoRecorder.beforeSetBlock((Level) (Object) this, pos, state);
	}
}
