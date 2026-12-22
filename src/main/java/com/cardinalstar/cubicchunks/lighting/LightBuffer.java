package com.cardinalstar.cubicchunks.lighting;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

import net.minecraft.world.chunk.NibbleArray;

/// A 16x16x16 buffer of light values. This maps 1:1 to an [EBS's](ExtendedBlockStorage) lighting nibble array
/// (`y << 8 | z << 4 | x`). Since light propagation can only spread within its own cube, there is no margin for other
/// cubes.
public final class LightBuffer implements LightGetter, LightSetter {

    private static final VarHandle LONG_VIEW = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder()).withInvokeExactBehavior();
    private static final VarHandle INT_VIEW = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder()).withInvokeExactBehavior();

    private static final long PACK_MASK = 0x0F0F0F0F_0F0F0F0FL;

    public static final LightBuffer ALL_0 = new LightBuffer();
    public static final LightBuffer ALL_15 = new LightBuffer();

    static {
        ALL_15.fill(15);
    }

    private final byte[] lighting = new byte[4096];

    public void clear() {
        fill(0);
    }

    public void fillFrom(LightBuffer src) {
        if (src == ALL_0) {
            fill(0);
        } else if (src == ALL_15) {
            fill(15);
        } else {
            System.arraycopy(src.lighting, 0, this.lighting, 0, 4096);
        }
    }

    public void fill(int value) {
        long lvalue = 0L;

        for (int i = 0; i < 8; i++) {
            lvalue <<= 8;
            lvalue |= value & 0xFF;
        }

        for (int i = 0; i < 256; i++) {
            LONG_VIEW.set(lighting, i << 3, lvalue);
        }
    }

    public void fillFrom(NibbleArray nibbleArray) {
        byte[] in = nibbleArray.data;

        for (int i = 0; i < 256; i++) {
            long unpacked = Long.expand((int) INT_VIEW.get(in, i << 2), PACK_MASK);

            LONG_VIEW.set(lighting, i << 3, unpacked);
        }
    }

    public void insertInto(NibbleArray nibbleArray) {
        if (this == ALL_0) {
            for (int i = 0; i < 256; i++) {
                LONG_VIEW.set(nibbleArray.data, i << 3, 0L);
            }
            return;
        }

        if (this == ALL_15) {
            for (int i = 0; i < 256; i++) {
                LONG_VIEW.set(nibbleArray.data, i << 3, -1L);
            }
            return;
        }

        for (int i = 0; i < 512; i++) {
            long unpacked = (long) LONG_VIEW.get(this.lighting, i << 3);

            unpacked = (unpacked | (unpacked >>> 4)) & 0x00FF00FF00FF00FFL;
            unpacked = (unpacked | (unpacked >>> 8)) & 0x0000FFFF0000FFFFL;
            unpacked = (unpacked | (unpacked >>> 16)) & 0x00000000FFFFFFFFL;

            INT_VIEW.set(nibbleArray.data, i << 2, (int) unpacked);
        }
    }

    public boolean isMutable() {
        return this != ALL_0 && this != ALL_15;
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
