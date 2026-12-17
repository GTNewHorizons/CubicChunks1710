package com.cardinalstar.cubicchunks.api;

import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.NotNull;

/// Gives block accessors a biome getter that takes a Y coordinate. Every [IBlockAccess] implements this.
public interface IBiomeAccess3D {

    /// Gets the biome at a block, including 3D biomes. Like [IBlockAccess#getBiomeGenForCoords(int, int)], this never
    /// loads or generates anything.
    ///
    /// The default implementation is for [IBlockAccess] implementations that don't know about 3D biomes, and returns
    /// the 2D biome.
    @NotNull
    default BiomeGenBase getBiomeGenForCoords3D(int x, int y, int z) {
        return ((IBlockAccess) this).getBiomeGenForCoords(x, z);
    }
}
