package com.cardinalstar.cubicchunks.lighting;

import net.minecraftforge.common.util.ForgeDirection;

import com.cardinalstar.cubicchunks.util.HashMap3D;
import com.cardinalstar.cubicchunks.world.cube.Cube;

public class LightWorld {

    private final HashMap3D<LightWorldRegion> regions = new HashMap3D<>();

    public void addCube(Cube cube) {
        int cX = cube.getX();
        int cY = cube.getY();
        int cZ = cube.getZ();

        int rX = cX >> 4;
        int rY = cY >> 4;
        int rZ = cZ >> 4;

        var region = regions.get(rX, rY, rZ);

        if (region == null) {
            region = new LightWorldRegion(rX, rY, rZ);
            regions.put(rX, rY, rZ, region);

            for (var dir : ForgeDirection.VALID_DIRECTIONS) {
                LightWorldRegion neighbour = regions.get(rX + dir.offsetX, rY + dir.offsetY, rZ + dir.offsetZ);

                if (neighbour != null) {
                    region.neighbours[dir.ordinal()] = neighbour;
                    region.neighbours[dir.ordinal()].neighbours[dir.getOpposite().ordinal()] = region;
                }
            }
        }

        int index = LightWorldRegion.index(cX, cY, cZ);

        var existing = region.cubes[index];

        region.cubes[index] = new CubeLighting(cube);

        if (existing == null) {
            region.cubeCount++;
        }
    }

    public void removeCube(int cX, int cY, int cZ) {
        int rX = cX >> 4;
        int rY = cY >> 4;
        int rZ = cZ >> 4;

        var region = regions.get(rX, rY, rZ);

        if (region == null) return;

        int index = LightWorldRegion.index(cX, cY, cZ);

        if (region.cubes[index] == null) return;

        region.cubes[index] = null;
        region.cubeCount--;

        if (region.cubeCount <= 0) {
            regions.remove(rX, rY, rZ);

            for (var dir : ForgeDirection.VALID_DIRECTIONS) {
                if (region.neighbours[dir.ordinal()] != null) {
                    region.neighbours[dir.ordinal()].neighbours[dir.getOpposite().ordinal()] = null;
                    region.neighbours[dir.ordinal()] = null;
                }
            }
        }
    }

    public LightWorldCursor createCursor() {
        return new LightWorldCursor();
    }

    /// A 16x16x16 section of cubes
    private static class LightWorldRegion {

        /// The location of this region in region coordinates (1 unit = 16 cubes)
        public final int rX, rY, rZ;
        public final CubeLighting[] cubes = new CubeLighting[16*16*16];
        public final LightWorldRegion[] neighbours = new LightWorldRegion[6];

        public int cubeCount;

        public LightWorldRegion(int rX, int rY, int rZ) {
            this.rX = rX;
            this.rY = rY;
            this.rZ = rZ;
        }

        public static int index(int cX, int cY, int cZ) {
            return ((cY & 0xF) << 8) | ((cZ & 0xF) << 4) | (cX & 0xF);
        }
    }

    private static class CubeLighting {
        public final Cube cube;
        public BlockOpacities opacities;
        public LightBuffer selfLight, nextSelfLight, floodLight, nextFloodLight;

        public CubeLighting(Cube cube) {
            this.cube = cube;
        }

        public BlockOpacities getOpacities() {
            if (opacities == null) {
                opacities = new BlockOpacities(cube.getWorld(), cube.getOrCreateStorage(), cube.getX() << 4, cube.getY() << 4, cube.getZ() << 4);
            }

            return opacities;
        }

        public synchronized void flip() { // synch so that the writes are flushed to other threads
            if (nextSelfLight != null) {
                selfLight = nextSelfLight;
                nextSelfLight = null;
            }

            if (nextFloodLight != null) {
                floodLight = nextFloodLight;
                nextFloodLight = null;
            }

            if (opacities != null) {
                opacities.reifyHull();
            }
        }
    }

    public class LightWorldCursor {

        private LightWorldRegion region;

        private CubeLighting getCubeWrapper(int cX, int cY, int cZ) {
            int rX = cX >> 4;
            int rY = cY >> 4;
            int rZ = cZ >> 4;

            if (region != null && region.cubeCount > 0) {
                if (region.rX == rX && region.rY == rY && region.rZ == rZ) {
                    return region.cubes[LightWorldRegion.index(cX, cY, cZ)];
                } else if (Math.abs(region.rX - rX) + Math.abs(region.rY - rY) + Math.abs(region.rZ - rZ) == 1) {
                    ForgeDirection dir;

                    if (region.rX != rX) {
                        dir = region.rX > rX ? ForgeDirection.WEST : ForgeDirection.EAST;
                    } else if (region.rY != rY) {
                        dir = region.rY > rY ? ForgeDirection.DOWN : ForgeDirection.UP;
                    } else {
                        dir = region.rZ > rZ ? ForgeDirection.NORTH : ForgeDirection.SOUTH;
                    }

                    region = region.neighbours[dir.ordinal()];
                } else {
                    region = regions.get(rX, rY, rZ);
                }
            } else {
                region = regions.get(rX, rY, rZ);
            }

            return this.region != null ? region.cubes[LightWorldRegion.index(cX, cY, cZ)] : null;
        }

        public Cube getCube(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            return cube == null ? null : cube.cube;
        }

        public BlockOpacities getOpacities(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube == null || !cube.cube.isFullyPopulated()) return BlockOpacities.OPAQUE;
            if (cube.cube.isEmpty()) return BlockOpacities.TRANSPARENT;

            return cube.getOpacities();
        }

        public void onBlockChanged(int bX, int bY, int bZ) {
            var cube = getCubeWrapper(bX >> 4, bY >> 4, bZ >> 4);

            if (cube == null) return;

            if (!cube.cube.isFullyPopulated() || cube.cube.isEmpty()) {
                // changes aren't tracked while the cube uses a shared opacity instance, so the cached one is stale
                cube.opacities = null;
                return;
            }

            cube.getOpacities().updateBlock(bX & 0xF, bY & 0xF, bZ & 0xF);
        }

        public void invalidateSelfLight(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube != null) {
                cube.selfLight = null;
                cube.nextSelfLight = null;
            }
        }

        public void invalidateFloodLight(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube != null) {
                cube.floodLight = null;
                cube.nextFloodLight = null;
            }
        }

        public LightBuffer getSelfLight(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            return cube == null ? LightBuffer.ALL_0 : cube.selfLight;
        }

        public LightBuffer getLatestLight(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            return cube == null ? LightBuffer.ALL_0 : cube.floodLight != null ? cube.floodLight : cube.selfLight;
        }

        public void setSelfLight(int cX, int cY, int cZ, LightBuffer buffer) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube == null) return;

            cube.nextSelfLight = buffer;
        }

        public void setNextLight(int cX, int cY, int cZ, LightBuffer buffer) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube == null) return;

            cube.nextFloodLight = buffer;
        }

        public LightBuffer flip(int cX, int cY, int cZ) {
            var cube = getCubeWrapper(cX, cY, cZ);

            if (cube != null) {
                cube.flip();
                return cube.floodLight != null ? cube.floodLight : cube.selfLight;
            } else {
                return null;
            }
        }
    }
}
