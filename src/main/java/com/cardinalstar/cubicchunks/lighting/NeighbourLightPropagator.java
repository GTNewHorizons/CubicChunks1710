package com.cardinalstar.cubicchunks.lighting;

import com.cardinalstar.cubicchunks.lighting.LightWorld.LightWorldCursor;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import lombok.Getter;

public final class NeighbourLightPropagator {

    private final IntArrayList[] lightingQueues = new IntArrayList[15];

    @Getter
    private int updates = 0;

    @Getter
    private int updateMask = 0;

    /// -Y
    private static final int DOWN = 0b1;
    /// +Y
    private static final int UP = 0b1 << 1;
    /// -Z
    private static final int NORTH = 0b1 << 2;
    /// +Z
    private static final int SOUTH = 0b1 << 3;
    /// -X
    private static final int WEST = 0b1 << 4;
    /// +X
    private static final int EAST = 0b1 << 5;

    public NeighbourLightPropagator() {
        for (int i = 0; i < 15; i++) {
            lightingQueues[i] = new IntArrayList();
        }
    }

    public void spreadFromNeighbours(LightWorldCursor cursor, int cX, int cY, int cZ) {
        for (var queue : lightingQueues) {
            queue.clear();
        }

        this.updates = 0;
        this.updateMask = 0;

        var selfInputBuffer = cursor.getLatestLight(cX, cY, cZ);

        if (selfInputBuffer == LightBuffer.ALL_15) {
            cursor.setNextLight(cX, cY, cZ, LightBuffer.ALL_15);
            return;
        }

        var opacities = cursor.getOpacities(cX, cY, cZ);

        LightBuffer selfOutput = new LightBuffer();

        selfOutput.fillFrom(selfInputBuffer);

        cursor.setNextLight(cX, cY, cZ, selfOutput);

        LightBuffer neighbour = cursor.getLatestLight(cX - 1, cY, cZ);

        if (neighbour != null) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    push(0, y, z, ~WEST, neighbour.getLight(15, y, z), opacities, selfOutput);
                }
            }
        }

        neighbour = cursor.getLatestLight(cX + 1, cY, cZ);

        if (neighbour != null) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    push(15, y, z, ~EAST, neighbour.getLight(0, y, z), opacities, selfOutput);
                }
            }
        }

        neighbour = cursor.getLatestLight(cX, cY - 1, cZ);

        if (neighbour != null) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    push(x, 0, z, ~DOWN, neighbour.getLight(x, 15, z), opacities, selfOutput);
                }
            }
        }

        neighbour = cursor.getLatestLight(cX, cY + 1, cZ);

        if (neighbour != null) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    push(x, 15, z, ~UP, neighbour.getLight(x, 0, z), opacities, selfOutput);
                }
            }
        }

        neighbour = cursor.getLatestLight(cX, cY, cZ - 1);

        if (neighbour != null) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    push(x, y, 0, ~NORTH, neighbour.getLight(x, y, 15), opacities, selfOutput);
                }
            }
        }

        neighbour = cursor.getLatestLight(cX, cY, cZ + 1);

        if (neighbour != null) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    push(x, y, 15, ~SOUTH, neighbour.getLight(x, y, 0), opacities, selfOutput);
                }
            }
        }

        for (int bucket = 0; bucket < 14; bucket++) {
            var queue = lightingQueues[bucket];

            byte lightLevel = (byte) (15 - bucket);

            // unoccluded pushes add to the bucket currently being drained, so the head must be re-read every iteration
            for (int i = 0; i < queue.size(); i++) {
                int pos = queue.getInt(i);

                spread(x(pos), y(pos), z(pos), mask(pos), lightLevel, opacities, selfOutput);
            }
        }
    }

    private void spread(int x, int y, int z, int spreadMask, byte light, BlockOpacities opacities, LightBuffer buffer) {
        if ((spreadMask & WEST) != 0) push(x - 1, y, z, ~EAST, light, opacities, buffer);
        if ((spreadMask & EAST) != 0) push(x + 1, y, z, ~WEST, light, opacities, buffer);
        if ((spreadMask & DOWN) != 0) push(x, y - 1, z, ~UP, light, opacities, buffer);
        if ((spreadMask & UP) != 0) push(x, y + 1, z, ~DOWN, light, opacities, buffer);
        if ((spreadMask & NORTH) != 0) push(x, y, z - 1, ~SOUTH, light, opacities, buffer);
        if ((spreadMask & SOUTH) != 0) push(x, y, z + 1, ~NORTH, light, opacities, buffer);
    }

    private void push(int x, int y, int z, int mask, byte light, BlockOpacities opacities, LightBuffer sectionLighting) {
        if ((x >> 4) != 0 || (y >> 4) != 0 || (z >> 4) != 0) {
            return;
        }

        int opacity = opacities.getOpacity(x, y, z);

        light = (byte) (Math.max(0, light - Math.max(1, opacity)));

        if (light <= 0) return;

        int existing = sectionLighting.getLight(x, y, z);

        if (existing < light) {
            sectionLighting.setLight(x, y, z, light);
            updates++;

            if (light > 1) {
                lightingQueues[15 - light].add(pack(x, y, z, mask));
            }

            if (x == 0) {
                updateMask |= WEST;
            } else if (x == 15) {
                updateMask |= EAST;
            }

            if (y == 0) {
                updateMask |= DOWN;
            } else if (y == 15) {
                updateMask |= UP;
            }

            if (z == 0) {
                updateMask |= NORTH;
            } else if (z == 15) {
                updateMask |= SOUTH;
            }
        }
    }

    public static int index(int cX, int cY, int cZ) {
        return ((cY + 1) << 4) | ((cZ + 1) << 2) | (cX + 1);
    }

    private static int pack(int x, int y, int z, int mask) {
        byte bx = (byte) x;
        byte by = (byte) y;
        byte bz = (byte) z;

        return ((mask & 0xFF) << 24) | ((bx & 0xFF) << 16) | ((by & 0xFF) << 8) | (bz & 0xFF);
    }

    private static int x(int k) {
        return (byte) ((k >>> 16) & 0xFF);
    }

    private static int y(int k) {
        return (byte) ((k >>> 8) & 0xFF);
    }

    private static int z(int k) {
        return (byte) ((k) & 0xFF);
    }

    private static int mask(int k) {
        return (k >>> 24) & 0xFF;
    }
}
