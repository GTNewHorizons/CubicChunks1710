package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.world.ChunkCache;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.cardinalstar.cubicchunks.api.IBiomeAccess3D;

/// Mirrors [ChunkCache#getBiomeGenForCoords(int, int)], which also reads biomes straight from the world.
@Mixin(ChunkCache.class)
public abstract class MixinChunkCache_Biome3D implements IBiomeAccess3D {

    @Shadow
    private World worldObj;

    @Override
    public @NotNull BiomeGenBase getBiomeGenForCoords3D(int x, int y, int z) {
        return ((IBiomeAccess3D) worldObj).getBiomeGenForCoords3D(x, y, z);
    }
}
