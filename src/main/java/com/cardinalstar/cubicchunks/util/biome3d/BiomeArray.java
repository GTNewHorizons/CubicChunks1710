package com.cardinalstar.cubicchunks.util.biome3d;

import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.Nullable;

import com.cardinalstar.cubicchunks.util.AddressTools;

/// Per-block 3D biome storage for one cube, indexed by cube-local address. A null biome means the position has no 3D
/// biome and defers to the column's biome.
public interface BiomeArray {

    int SIZE = 16 * 16 * 16;

    /// Returns true if no position has a 3D biome.
    boolean isEmpty();

    /// Removes the 3D biome from every position.
    default void clear() {
        fill(null);
    }

    /// Sets every position to `value`.
    default void fill(@Nullable BiomeGenBase value) {
        for (int i = 0; i < SIZE; i++) {
            put(i, value);
        }
    }

    void put(int index, @Nullable BiomeGenBase value);

    @Nullable
    BiomeGenBase get(int index);

    default void put(int x, int y, int z, @Nullable BiomeGenBase value) {
        put(AddressTools.getLocalAddress(x, y, z), value);
    }

    @Nullable
    default BiomeGenBase get(int x, int y, int z) {
        return get(AddressTools.getLocalAddress(x, y, z));
    }
}
