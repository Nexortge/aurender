package dev.aurender.mixin;

import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {
    /** Every key binding made, the game's and every mod's (the recorder reads which are held). */
    @Accessor("keybindArray")
    static List<KeyBinding> aurender$all() {
        throw new AssertionError();
    }
}
