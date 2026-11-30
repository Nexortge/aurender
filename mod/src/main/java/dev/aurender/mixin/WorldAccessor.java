package dev.aurender.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** For EntityPurge: the replay's fast-forward clears dead and unloaded entities as a live tick would. */
@Mixin(World.class)
public interface WorldAccessor {
    @Accessor("unloadedEntityList") List<Entity> aurender$getUnloadedEntityList();

    @Invoker("onEntityRemoved") void aurender$onEntityRemoved(Entity entity);
}
