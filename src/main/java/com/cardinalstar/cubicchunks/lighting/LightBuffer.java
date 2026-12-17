package com.cardinalstar.cubicchunks.lighting;

import java.util.Arrays;

import net.minecraft.world.chunk.NibbleArray;

/// A 16x16x16 buffer of light values. This maps 1:1 to an [EBS's](ExtendedBlockStorage) lighting nibble array
/// (`y << 8 | z << 4 | x`). Since light propagation can only spread within its own cube, there is no margin for other
/// cubes.
public final class LightBuffer implements LightGetter, LightSetter {

    public static final LightBuffer ALL_0 = new LightBuffer();
    public static final LightBuffer ALL_15 = new LightBuffer();

    public final byte[] lighting = new byte[4096];

    public void clear() {
        Arrays.fill(lighting, (byte) 0);
    }

    public void fillFrom(LightBuffer src) {
        System.arraycopy(src.lighting, 0, this.lighting, 0, 4096);
    }

    public void fill(int value) {
        Arrays.fill(lighting, (byte) value);
    }

    public void fillFrom(NibbleArray nibbleArray) {
        byte[] in = nibbleArray.data;

        for (int i = 0; i < 2048; i++) {
            byte data = in[i];

            lighting[i << 1] = (byte) (data & 0xF);
            lighting[(i << 1) + 1] = (byte) ((data >> 4) & 0xF);
        }
    }

    public void insertInto(NibbleArray nibbleArray) {
        if (this == ALL_0) {
            Arrays.fill(nibbleArray.data, (byte) 0);
            return;
        }

        if (this == ALL_15) {
            Arrays.fill(nibbleArray.data, (byte) 0xFF);
            return;
        }

        byte[] out = nibbleArray.data;

        for (int i = 0; i < 4096; i += 2) {
            out[i >> 1] = (byte) (lighting[i] & 0xF | (lighting[i + 1] << 4) & 0xF0);
        }
    }

    @Override
    public void setLight(int x, int y, int z, byte light) {
        lighting[(y << 8) | (z << 4) | x] = light;
    }

    @Override
    public byte getLight(int x, int y, int z) {
        return lighting[(y << 8) | (z << 4) | x];
    }

    @Override
    public LightBuffer clone() {
        LightBuffer copy = new LightBuffer();
        copy.fillFrom(this);
        return copy;
    }
}
