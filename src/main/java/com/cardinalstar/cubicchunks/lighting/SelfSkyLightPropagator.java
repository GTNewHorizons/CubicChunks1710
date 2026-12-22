package com.cardinalstar.cubicchunks.lighting;

import it.unimi.dsi.fastutil.ints.IntArrayList;

public final class SelfSkyLightPropagator {

    private final IntArrayList[] lightingQueues = new IntArrayList[15];

    private LightBuffer buffer;

    private BlockOpacities opacities;
    private int[] heightmap;
    private int sectionY;

    public SelfSkyLightPropagator() {
        for (int i = 0; i < 15; i++) {
            lightingQueues[i] = new IntArrayList();
        }
    }

    public LightBuffer propagateSelfLight(BlockOpacities opacities, int[] heightmap, int sectionY) {
        this.opacities = opacities;
        this.heightmap = heightmap;
        this.sectionY = sectionY;

        for (var queue : lightingQueues) {
            queue.clear();
        }

        boolean allAbove = true, allBelow = true;

        outer:
        for (int lX = 0; lX < 16; lX++) {
            for (int lZ = 0; lZ < 16; lZ++) {
                int top = heightmap[(lX << 4) | lZ];

                if (top >= sectionY) allBelow = false;
                if (top < sectionY + 16) allAbove = false;

                if (!allBelow && !allAbove) break outer;
            }
        }

        if (allAbove || allBelow) {
            if (allAbove) {
                return LightBuffer.ALL_0;
            } else {
                return LightBuffer.ALL_15;
            }
        }

        this.buffer = new LightBuffer();

        for (int lX = 0; lX < 16; lX++) {
            for (int lZ = 0; lZ < 16; lZ++) {
                int top = heightmap[(lX << 4) | lZ];

                for (int lY = 15; lY >= 0; lY--) {
                    if (lY + sectionY <= top) break;

                    push(lX, lY, lZ, (byte) 15, false);
                }
            }
        }

        for (int bucket = 0; bucket < 15; bucket++) {
            var queue = lightingQueues[bucket];

            byte lightLevel = (byte) (15 - bucket);

            // unoccluded pushes add to the bucket currently being drained, so the head must be re-read every iteration
            for (int i = 0; i < queue.size(); i++) {
                int pos = queue.getInt(i);

                spread(x(pos), y(pos), z(pos), lightLevel);
            }
        }

        return this.buffer;
    }

    private void spread(int x, int y, int z, byte light) {
        push(x - 1, y, z, light, true);
        push(x + 1, y, z, light, true);
        push(x, y, z - 1, light, true);
        push(x, y, z + 1, light, true);

        int top = heightmap[x << 4 | z] - sectionY;

        // direct skylight only travels down unattenuated while the target is still above the top opaque block
        push(x, y - 1, z, light, y - 1 <= top);

        if (y <= top) {
            push(x, y + 1, z, light, true);
        }
    }

    private void push(int x, int y, int z, byte light, boolean occluded) {
        if ((x >> 4) != 0) return;
        if ((y >> 4) != 0) return;
        if ((z >> 4) != 0) return;

        if (occluded) {
            int opacity = this.opacities.getOpacity(x, y, z);

            light = (byte) (Math.max(0, light - Math.max(1, opacity)));

            if (light <= 0) return;
        }

        int existing = this.buffer.getLight(x, y, z);

        if (existing < light) {
            this.buffer.setLight(x, y, z, light);

            if (light > 1) {
                lightingQueues[15 - light].add(pack(x, y, z));
            }
        }
    }

    private static int pack(int x, int y, int z) {
        byte bx = (byte) x;
        byte by = (byte) y;
        byte bz = (byte) z;

        return ((bx & 0xFF) << 16) | ((by & 0xFF) << 8) | (bz & 0xFF);
    }

    private static int x(int k) {
        return (byte) ((k >> 16) & 0xFF);
    }

    private static int y(int k) {
        return (byte) ((k >> 8) & 0xFF);
    }

    private static int z(int k) {
        return (byte) ((k) & 0xFF);
    }
}
