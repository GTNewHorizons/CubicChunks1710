package com.cardinalstar.cubicchunks.lighting;

import net.minecraftforge.common.util.ForgeDirection;

/// Lighting for the interface between two cubes. This is used to transfer lighting from one cube to another.
public class CubeInterfaceLighting {

    private final byte[] lighting;

    /// The side of the source cube that this interface represents.
    private final ForgeDirection sourceSide;

    public CubeInterfaceLighting(byte[] lighting, ForgeDirection sourceSide) {
        this.lighting = lighting;
        this.sourceSide = sourceSide;
    }

    public byte getLight(int x, int y, int z) {
        switch (sourceSide) {
            case DOWN -> {
                y = 15;
            }
            case UP -> {
                y = 0;
            }
            case NORTH -> {
                z = 15;
            }
            case SOUTH -> {
                z = 0;
            }
            case WEST -> {
                x = 15;
            }
            case EAST -> {
                x = 0;
            }
            case UNKNOWN -> {}
        }

        return lighting[x << 8 | z << 4 | y];
    }
}
