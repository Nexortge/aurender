package dev.subframe.mixin;

import dev.subframe.SubFrameMod;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.util.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(World.class)
abstract class WorldMixin {
    @Inject(method = "spawnEntityInWorld", at = @At("HEAD"))
    private void subframe$entityJoined(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        SubFrameMod.onEntityJoined(entity, (World) (Object) this);
    }

    @Inject(method = "setBlockState(Lnet/minecraft/util/BlockPos;Lnet/minecraft/block/state/IBlockState;I)Z", at = @At("RETURN"))
    private void subframe$blockSet(BlockPos pos, IBlockState state, int flags, CallbackInfoReturnable<Boolean> cir) {
        World world = (World) (Object) this;
        if (world.isRemote && cir.getReturnValueZ()) {
            SubFrameMod.onClientBlockSet(world, pos);
        }
    }

    @Inject(method = "sendBlockBreakProgress", at = @At("HEAD"))
    private void subframe$breakProgress(int breakerId, BlockPos pos, int progress, CallbackInfo ci) {
        if (((World) (Object) this).isRemote) {
            SubFrameMod.onBreakProgress(breakerId, pos, progress);
        }
    }
}
