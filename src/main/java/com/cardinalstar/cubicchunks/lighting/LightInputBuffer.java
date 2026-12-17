package com.cardinalstar.cubicchunks.lighting;

/// An 18x18x18 buffer of light values; a full EBS plus a 1 block margin. Non-adjacent cubes (the corners) are always
/// zero because light propagation should never read them.
public final class LightInputBuffer implements LightGetter, LightSetter {

    public final byte[] lighting = new byte[18 * 18 * 18];

    @Override
    public void setLight(int x, int y, int z, byte light) {
        lighting[((x + 1) * 18 * 18) + ((z + 1) * 18) + (y + 1)] = light;
    }

    @Override
    public byte getLight(int x, int y, int z) {
        return lighting[((x + 1) * 18 * 18) + ((z + 1) * 18) + (y + 1)];
    }
}
