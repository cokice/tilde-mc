package io.github.cokice.tilde.mixin;

import io.github.cokice.tilde.undo.UndoRecorder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
	// Excludes entities loaded from disk and existing entities arriving through a dimension change.
	@Inject(method = "addFreshEntity", at = @At("RETURN"))
	private void tilde$recordSpawn(final Entity entity, final CallbackInfoReturnable<Boolean> result) {
		if (result.getReturnValueZ()) {
			UndoRecorder.spawned(entity);
		}
	}
}
