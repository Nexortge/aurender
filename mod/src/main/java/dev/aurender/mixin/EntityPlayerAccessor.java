package dev.aurender.mixin;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EntityPlayer.class)
public interface EntityPlayerAccessor {
    @Accessor("itemInUse") void aurender$setItemInUse(ItemStack stack);
    @Accessor("itemInUseCount") void aurender$setItemInUseCount(int count);
}
