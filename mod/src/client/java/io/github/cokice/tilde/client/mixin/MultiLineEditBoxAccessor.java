package io.github.cokice.tilde.client.mixin;

import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.MultilineTextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Keep the native editor's cursor, IME and selection handling when inserting dictation. */
@Mixin(MultiLineEditBox.class)
public interface MultiLineEditBoxAccessor {
	@Accessor("textField")
	MultilineTextField tilde$textField();
}
