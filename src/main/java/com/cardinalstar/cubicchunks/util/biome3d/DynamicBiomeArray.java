package com.cardinalstar.cubicchunks.util.biome3d;

import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.Nullable;

import com.cardinalstar.cubicchunks.network.CCPacketBuffer;
import com.cardinalstar.cubicchunks.util.biome3d.NaiveCompression.NaiveCompressionDataInput;
import com.cardinalstar.cubicchunks.util.biome3d.NaiveCompression.NaiveCompressionDataOutput;

/// This is a [BiomeArray] implementation that dynamically switches its backing storage to the most optimal format as
/// needed. It starts as a [SingleValueBiomeArray], and each time the backing storage cannot hold another distinct
/// biome it migrates to the next format: [PalettizedBiomeArray], then [ReferenceBiomeArray]. [#fill], [#clear] and
/// [#compact] return it to a [SingleValueBiomeArray] when the contents allow it.
public class DynamicBiomeArray implements BiomeArray {

    /// The serialized id of a position without a 3D biome, which defers to the column biome.
    private static final int NO_BIOME_ID = -1;

    private BiomeArray backing = new SingleValueBiomeArray();

    @Override
    public boolean isEmpty() {
        return backing.isEmpty();
    }

    @Override
    public void fill(@Nullable BiomeGenBase value) {
        backing = new SingleValueBiomeArray();
        backing.fill(value);
    }

    @Override
    public void put(int key, @Nullable BiomeGenBase value) {
        try {
            backing.put(key, value);
        } catch (PaletteFullError e) {
            migrate(upgrade(backing));

            put(key, value);
        }
    }

    @Override
    public @Nullable BiomeGenBase get(int key) {
        return backing.get(key);
    }

    /// Returns to a [SingleValueBiomeArray] if every position holds the same biome. Callers that write a cube position
    /// by position (such as deserialization) should call this afterwards, since per-position writes only ever upgrade
    /// the storage.
    public void compact() {
        if (backing instanceof SingleValueBiomeArray) return;

        BiomeGenBase first = backing.get(0);

        for (int i = 1; i < SIZE; i++) {
            if (backing.get(i) != first) return;
        }

        fill(first);
    }

    private static BiomeArray upgrade(BiomeArray current) {
        if (current instanceof SingleValueBiomeArray) return new PalettizedBiomeArray();
        if (current instanceof PalettizedBiomeArray) return new ReferenceBiomeArray();

        throw new IllegalStateException(
            "Cannot upgrade " + current.getClass()
                .getName());
    }

    private void migrate(BiomeArray next) {
        for (int i = 0; i < SIZE; i++) {
            next.put(i, backing.get(i));
        }

        backing = next;
    }

    public void write(CCPacketBuffer buffer) {
        NaiveCompression.compress(new NaiveCompressionDataInput() {

            @Override
            public int size() {
                return SIZE;
            }

            @Override
            public int get(int index) {
                BiomeGenBase biome = DynamicBiomeArray.this.get(index);

                return biome == null ? NO_BIOME_ID : biome.biomeID;
            }
        }, buffer);
    }

    public void read(CCPacketBuffer buffer) {
        clear();

        NaiveCompression.decompress(buffer, new NaiveCompressionDataOutput() {

            @Override
            public int size() {
                return SIZE;
            }

            @Override
            public void set(int index, int value) {
                DynamicBiomeArray.this.put(index, value == NO_BIOME_ID ? null : BiomeGenBase.getBiome(value));
            }
        });

        compact();
    }
}
