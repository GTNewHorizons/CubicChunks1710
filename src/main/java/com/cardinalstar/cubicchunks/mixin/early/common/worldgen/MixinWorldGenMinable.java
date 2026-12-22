package com.cardinalstar.cubicchunks.mixin.early.common.worldgen;

import net.minecraft.block.Block;
import net.minecraft.block.BlockFalling;
import net.minecraft.world.World;
import net.minecraft.world.gen.feature.WorldGenMinable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(WorldGenMinable.class)
public class MixinWorldGenMinable {

    @Redirect(
        method = "generate",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;setBlock(IIILnet/minecraft/block/Block;II)Z"))
    private boolean cc$disableBlockUpdates(World instance, int x, int y, int z, Block blockIn, int metadataIn,
        int flags) {
        return instance.setBlock(x, y, z, blockIn, metadataIn, blockIn instanceof BlockFalling ? flags : 0);
    }
}
