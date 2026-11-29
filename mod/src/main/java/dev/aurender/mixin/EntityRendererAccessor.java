package dev.aurender.mixin;

import net.minecraft.client.renderer.EntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityRenderer.class)
public interface EntityRendererAccessor {
    @Accessor("fogColor1") float aurender$getFogColor1();
    @Accessor("fogColor1") void aurender$setFogColor1(float value);
    @Accessor("fogColor2") float aurender$getFogColor2();
    @Accessor("fogColor2") void aurender$setFogColor2(float value);
    @Accessor("fovModifierHand") float aurender$getFovModifierHand();
    @Accessor("fovModifierHand") void aurender$setFovModifierHand(float value);
    @Accessor("fovModifierHandPrev") float aurender$getFovModifierHandPrev();
    @Accessor("fovModifierHandPrev") void aurender$setFovModifierHandPrev(float value);
    @Accessor("bossColorModifier") float aurender$getBossColorModifier();
    @Accessor("bossColorModifier") void aurender$setBossColorModifier(float value);
    @Accessor("bossColorModifierPrev") float aurender$getBossColorModifierPrev();
    @Accessor("bossColorModifierPrev") void aurender$setBossColorModifierPrev(float value);
    @Accessor("torchFlickerX") float aurender$getTorchFlickerX();
    @Accessor("torchFlickerX") void aurender$setTorchFlickerX(float value);
    @Accessor("torchFlickerDX") float aurender$getTorchFlickerDX();
    @Accessor("torchFlickerDX") void aurender$setTorchFlickerDX(float value);
}
