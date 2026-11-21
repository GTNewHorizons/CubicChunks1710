package com.cardinalstar.cubicchunks.util.biome3d;

import java.util.Arrays;

import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.Nullable;

/// A [BiomeArray] that stores a reference per position. It can hold any number of distinct biomes, at the cost of
/// being the largest representation.
public class ReferenceBiomeArray implements BiomeArray {

    private final BiomeGenBase[] data = new BiomeGenBase[SIZE];

    @Override
    public boolean isEmpty() {
        for (BiomeGenBase b : data) {
            if (b != null) return false;
        }

        return true;
    }

    @Override
    public void fill(@Nullable BiomeGenBase value) {
        Arrays.fill(data, value);
    }

    @Override
    public void put(int index, @Nullable BiomeGenBase value) {
        data[index] = value;
    }

    @Override
    public @Nullable BiomeGenBase get(int index) {
        return data[index];
    }
}
