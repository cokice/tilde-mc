package io.github.cokice.tilde.mixin;

import io.github.cokice.tilde.capture.FeedbackCapture;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
	@Inject(method = "sendSystemMessage(Lnet/minecraft/network/chat/Component;Z)V", at = @At("HEAD"), cancellable = true)
	private void tilde$captureSystemMessage(final Component message, final boolean overlay, final CallbackInfo ci) {
		if (FeedbackCapture.onPlayerSystemMessage((ServerPlayer) (Object) this, message, overlay)) {
			ci.cancel();
		}
	}
}
