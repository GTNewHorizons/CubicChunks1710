package com.cardinalstar.cubicchunks.util.biome3d;

import java.util.Arrays;

import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// A [BiomeArray] that stores 4-bit indices into a palette. Palette index 0 is always null, which leaves room for 15
/// distinct biomes. Storing a 16th throws a [PaletteFullError], which indicates that the data must be migrated to a
/// [ReferenceBiomeArray].
public class PalettizedBiomeArray implements BiomeArray {

    private static final int PALETTE_SIZE = 16;

    private final boolean[] usedPaletteIndices = new boolean[PALETTE_SIZE];
    private final BiomeGenBase[] palette = new BiomeGenBase[PALETTE_SIZE];

    private final byte[] nibbleArray = new byte[SIZE / 2];

    public PalettizedBiomeArray() {
        usedPaletteIndices[0] = true;
    }

    @Override
    public boolean isEmpty() {
        for (byte b : nibbleArray) {
            if (b != 0) return false;
        }

        return true;
    }

    @Override
    public void clear() {
        Arrays.fill(nibbleArray, (byte) 0);
    }

    @Override
    public void put(int key, @Nullable BiomeGenBase value) {
        int paletteIndex = indexOf(value);

        if (paletteIndex == -1) {
            paletteIndex = allocate(value);
        }

        byte b = nibbleArray[key >> 1];

        if ((key & 0b1) == 0) {
            b = (byte) ((b & 0xF0) | paletteIndex);
        } else {
            b = (byte) ((paletteIndex << 4) | (b & 0xF));
        }

        nibbleArray[key >> 1] = b;
    }

    @Override
    public @Nullable BiomeGenBase get(int key) {
        int index = key >> 1;

        int id = (key & 1) == 0 ? (this.nibbleArray[index] & 0xF) : (this.nibbleArray[index] >> 4 & 0xF);

        return palette[id];
    }

    /// A linear scan is faster than hashing for a palette this small.
    private int indexOf(@Nullable BiomeGenBase value) {
        if (value == null) return 0;

        for (int i = 0; i < PALETTE_SIZE; i++) {
            if (usedPaletteIndices[i] && palette[i] == value) return i;
        }

        return -1;
    }

    /// Adds `value` to the palette, reclaiming slots that are no longer referenced if needed.
    /// Throws [PaletteFullError] when every slot is still referenced.
    private int allocate(@NotNull BiomeGenBase value) {
        int free = findFreeIndex();

        if (free == -1) {
            cleanPalette();
            free = findFreeIndex();
        }

        if (free == -1) throw new PaletteFullError();

        palette[free] = value;
        usedPaletteIndices[free] = true;

        return free;
    }

    private int findFreeIndex() {
        for (int i = 0; i < PALETTE_SIZE; i++) {
            if (!usedPaletteIndices[i]) return i;
        }

        return -1;
    }

    /// Releases every palette slot that no position references. Slot 0 (null) is never released.
    public void cleanPalette() {
        Arrays.fill(usedPaletteIndices, false);
        usedPaletteIndices[0] = true;

        for (byte b : nibbleArray) {
            usedPaletteIndices[b & 0xF] = true;
            usedPaletteIndices[(b >> 4) & 0xF] = true;
        }

        for (int i = 1; i < PALETTE_SIZE; i++) {
            if (!usedPaletteIndices[i]) palette[i] = null;
        }
    }
}
