package com.cardinalstar.cubicchunks.lighting;

import java.util.Arrays;

import net.minecraftforge.common.util.ForgeDirection;

/// A buffer of input light values that only have values for the 'interface' or 'surface' blocks. Everything within the
/// cube itself does not have a value -- this only contains light values from other, adjacent cubes.
public final class InterfaceLightBuffer implements LightGetter, LightSetter {

    /// The lighting values relative to the current cube (the one that's being lit).
    public final byte[] lighting = new byte[6 * 256];

    private static final int DOWN = 0;
    private static final int UP = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int WEST = 4;
    private static final int EAST = 5;

    public void clear() {
        Arrays.fill(lighting, (byte) 0);
    }

    @Override
    public void setLight(int x, int y, int z, byte light) {
        if (y > 15) {
            lighting[(UP << 8) | ((z & 0xF) << 4) | (x & 0xF)] = light;
            return;
        }

        if (y < 0) {
            lighting[(DOWN << 8) | ((z & 0xF) << 4) | (x & 0xF)] = light;
            return;
        }

        if (x > 15) {
            lighting[(EAST << 8) | ((y & 0xF) << 4) | (z & 0xF)] = light;
            return;
        }

        if (x < 0) {
            lighting[(WEST << 8) | ((y & 0xF) << 4) | (z & 0xF)] = light;
            return;
        }

        if (z > 15) {
            lighting[(SOUTH << 8) | ((y & 0xF) << 4) | (x & 0xF)] = light;
            return;
        }

        if (z < 0) {
            lighting[(NORTH << 8) | ((y & 0xF) << 4) | (x & 0xF)] = light;
            return;
        }

        return;
    }

    @Override
    public byte getLight(int x, int y, int z) {
        if (y > 15) {
            return lighting[(UP << 8) | ((z & 0xF) << 4) | (x & 0xF)];
        }

        if (y < 0) {
            return lighting[(DOWN << 8) | ((z & 0xF) << 4) | (x & 0xF)];
        }

        if (x > 15) {
            return lighting[(EAST << 8) | ((y & 0xF) << 4) | (z & 0xF)];
        }

        if (x < 0) {
            return lighting[(WEST << 8) | ((y & 0xF) << 4) | (z & 0xF)];
        }

        if (z > 15) {
            return lighting[(SOUTH << 8) | ((y & 0xF) << 4) | (x & 0xF)];
        }

        if (z < 0) {
            return lighting[(NORTH << 8) | ((y & 0xF) << 4) | (x & 0xF)];
        }

        return 0;
    }

    /// Copies lighting from a finished cube to this input buffer. Calls to this method should read something like
    /// 'copy the X face of the output buffer to the opposite face of the input buffer'.
    public void copyFace(ForgeDirection face, LightGetter source) {
        switch (face) {
            case DOWN -> {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        lighting[(UP << 8) | (x << 4) | z] = source.getLight(x, 0, z);
                    }
                }
            }
            case UP -> {
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        lighting[(DOWN << 8) | (x << 4) | z] = source.getLight(x, 15, z);
                    }
                }
            }
            case NORTH -> {
                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        lighting[(SOUTH << 8) | (x << 4) | y] = source.getLight(x, y, 0);
                    }
                }
            }
            case SOUTH -> {
                for (int x = 0; x < 16; x++) {
                    for (int y = 0; y < 16; y++) {
                        lighting[(NORTH << 8) | (x << 4) | y] = source.getLight(x, y, 15);
                    }
                }
            }
            case WEST -> {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        lighting[(EAST << 8) | (z << 4) | y] = source.getLight(0, y, z);
                    }
                }
            }
            case EAST -> {
                for (int z = 0; z < 16; z++) {
                    for (int y = 0; y < 16; y++) {
                        lighting[(WEST << 8) | (z << 4) | y] = source.getLight(15, y, z);
                    }
                }
            }
            case UNKNOWN -> {}
        }
    }
}
