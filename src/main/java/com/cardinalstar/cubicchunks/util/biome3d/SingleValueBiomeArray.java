package com.cardinalstar.cubicchunks.util.biome3d;

import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.Nullable;

/// A [BiomeArray] where every position holds the same biome. This is the cheapest representation, and covers both
/// cubes without any overrides and cubes that are entirely one 3D biome. Storing a second distinct biome throws a
/// [PaletteFullError], which indicates that the data must be migrated to a [PalettizedBiomeArray].
public class SingleValueBiomeArray implements BiomeArray {

    @Nullable
    private BiomeGenBase value = null;

    @Override
    public boolean isEmpty() {
        return value == null;
    }

    @Override
    public void fill(@Nullable BiomeGenBase value) {
        this.value = value;
    }

    /// Throws [PaletteFullError] unless `value` is the biome already stored at every position.
    @Override
    public void put(int index, @Nullable BiomeGenBase value) {
        if (value != this.value) throw new PaletteFullError();
    }

    @Override
    public @Nullable BiomeGenBase get(int index) {
        return value;
    }
}
