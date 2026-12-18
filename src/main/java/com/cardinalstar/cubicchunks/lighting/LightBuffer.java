package com.cardinalstar.cubicchunks.lighting;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

import net.minecraft.world.chunk.NibbleArray;

/// A 16x16x16 buffer of light values. This maps 1:1 to an [EBS's](ExtendedBlockStorage) lighting nibble array
/// (`y << 8 | z << 4 | x`). Since light propagation can only spread within its own cube, there is no margin for other
/// cubes.
public final class LightBuffer implements LightGetter, LightSetter {

    private static final VarHandle longView = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder()).withInvokeExactBehavior();
    private static final VarHandle intView = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder()).withInvokeExactBehavior();

    private static final long PACK_MASK = 0x0F0F0F0F_0F0F0F0FL;

    public static final LightBuffer ALL_0 = new LightBuffer();
    public static final LightBuffer ALL_15 = new LightBuffer();

    static {
        ALL_15.fill(15);
    }

    private final byte[] lighting = new byte[4096];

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

        for (int i = 0; i < 512; i++) {
            long unpacked = Long.expand((int) intView.get(in, i << 2), PACK_MASK);

            longView.set(lighting, i << 3, unpacked);
        }
    }

    public void insertInto(NibbleArray nibbleArray) {
        if (this == ALL_0) {
            for (int i = 0; i < 512; i++) {
                intView.set(nibbleArray.data, i << 2, (int) 0);
            }
            return;
        }

        if (this == ALL_15) {
            for (int i = 0; i < 512; i++) {
                intView.set(nibbleArray.data, i << 2, (int) 0xFFFFFFFF);
            }
            return;
        }

        for (int i = 0; i < 512; i++) {
            long unpacked = (long) longView.get(this.lighting, i << 3);

            unpacked = (unpacked | (unpacked >>> 4)) & 0x00FF00FF00FF00FFL;
            unpacked = (unpacked | (unpacked >>> 8)) & 0x0000FFFF0000FFFFL;
            unpacked = (unpacked | (unpacked >>> 16)) & 0x00000000FFFFFFFFL;

            intView.set(nibbleArray.data, i << 2, (int) unpacked);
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
