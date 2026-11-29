package dev.aurender.mixin;

import net.minecraft.client.renderer.RenderGlobal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderGlobal.class)
public interface RenderGlobalAccessor {
    @Accessor("cloudTickCounter") int aurender$getCloudTickCounter();
    @Accessor("cloudTickCounter") void aurender$setCloudTickCounter(int value);
}
