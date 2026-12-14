package io.github.cokice.tilde.client.mixin;

import io.github.cokice.tilde.client.panel.PanelClient;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Handle quick voice before vanilla opens the pause menu or dispatches a bound key. */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {
	@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
	private void tilde$quickVoice(final long window, final int action, final KeyEvent event, final CallbackInfo ci) {
		if (PanelClient.quickVoiceKey(window, action, event.key())) {
			ci.cancel();
		}
	}
}
