/*
 * This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 * Copyright (c) 2015-2021 OpenCubicChunks
 * Copyright (c) 2015-2021 contributors
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package com.cardinalstar.cubicchunks.lighting;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraftforge.common.util.ForgeDirection;

import com.cardinalstar.cubicchunks.lighting.LightWorld.LightWorldCursor;
import com.cardinalstar.cubicchunks.mixin.api.ICubicWorldInternal;
import com.cardinalstar.cubicchunks.server.CubicPlayerManager;
import com.cardinalstar.cubicchunks.server.chunkio.ICubeLoader;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.util.HashMap2D;
import com.cardinalstar.cubicchunks.util.HashMap3D;
import com.cardinalstar.cubicchunks.util.HashSet3D;
import com.cardinalstar.cubicchunks.world.core.IColumnInternal;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import it.unimi.dsi.fastutil.Pair;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import lombok.SneakyThrows;
import lombok.extern.log4j.Log4j2;

@Log4j2
@ParametersAreNonnullByDefault
public class SkyLightEngine {

    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    private final World world;
    private final ICubicWorldInternal.Server cubicWorld;
    private final ICubeLoader loader;
    private final CubeLightStatusTracker statusTracker;

    private static final ThreadLocal<SelfSkyLightPropagator> SELF_LIGHT_PROPAGATOR = ThreadLocal.withInitial(SelfSkyLightPropagator::new);
    private static final ThreadLocal<NeighbourLightPropagator> NEIGHBOUR_LIGHT_PROPAGATOR = ThreadLocal.withInitial(NeighbourLightPropagator::new);

    private final HashMap2D<int[]> heightmaps = new HashMap2D<>();

    private final LightWorld lightWorld = new LightWorld();
    private final LightWorldCursor cursor = lightWorld.createCursor();

    private final LongLinkedOpenHashSet cubeRelightQueue = new LongLinkedOpenHashSet();

    public SkyLightEngine(World world, CubeLightStatusTracker statusTracker) {
        this.world = world;
        this.cubicWorld = (ICubicWorldInternal.Server) world;
        this.statusTracker = statusTracker;
        this.loader = cubicWorld.getCubeCache().getCubeLoader();
    }

    public void onBlockChanged(int bX, int bY, int bZ) {
        cursor.onBlockChanged(bX, bY, bZ);
        enqueueSkylightUpdate(bX >> 4, bY >> 4, bZ >> 4);
    }

    public void enqueueSkylightUpdate(int cX, int cY, int cZ) {
        if (!cubeRelightQueue.contains(Coords.key(cX, cY, cZ))) {
            cubeRelightQueue.addAndMoveToLast(Coords.key(cX, cY, cZ));
        }
    }

    public void onColumnUnload(int cX, int cZ) {
        heightmaps.remove(cX, cZ);
    }

    public void onCubeLoaded(Cube cube) {
        lightWorld.addCube(cube);
        enqueueSkylightUpdate(cube.getX(), cube.getY(), cube.getZ());
    }

    public void onCubeUnloaded(int cX, int cY, int cZ) {
        lightWorld.removeCube(cX, cY, cZ);
    }

    public void invalidateHeightMap(int bX, int bZ) {
        heightmaps.remove(bX >> 4, bZ >> 4);
    }

    /**
     * Drops all cached lighting state for the cubes within {@code radius} of the given cube and fully recomputes their
     * skylight.
     */
    public void relightAll(int cX, int cY, int cZ, int radius) {
        for (int dX = -radius; dX <= radius; dX++) {
            for (int dZ = -radius; dZ <= radius; dZ++) {
                heightmaps.remove(cX + dX, cZ + dZ);

                for (int dY = -radius; dY <= radius; dY++) {
                    enqueueSkylightUpdate(cX + dX, cY + dY, cZ + dZ);
                }
            }
        }

        processUpdates();
    }

    private static final int[] NO_HEIGHT_DATA = new int[0];

    private int[] getHeightMap(Chunk column) {
        var heightmap = heightmaps.get(column.xPosition, column.zPosition);

        if (heightmap == null) {
            heightmap = new int[256];

            for (int lX = 0; lX < Cube.SIZE; ++lX) {
                for (int lZ = 0; lZ < Cube.SIZE; ++lZ) {
                    heightmap[lX << 4 | lZ] = ((IColumnInternal) column).getTopYWithStaging(lX, lZ);
                }
            }

            heightmaps.put(column.xPosition, column.zPosition, heightmap);
        }

        return heightmap == NO_HEIGHT_DATA ? null : heightmap;
    }

    @SneakyThrows
    public void flushUpdates(int cX, int cY, int cZ) {
        if (cubeRelightQueue.contains(Coords.key(cX, cY, cZ))) {
            processUpdates();
        }
    }

    @SneakyThrows
    public void processUpdates() {
        HashMap3D<Future<Pair<Cube, LightBuffer>>> selfLightTasks = new HashMap3D<>();

        HashSet3D needsSelfRelight = new HashSet3D();
        HashSet3D needsReflood = new HashSet3D();

        // Light from a requested cube can only reach the cubes adjacent to it (including diagonals), so the flood fill
        // below can never leave this window
        HashSet3D floodWindow = new HashSet3D();
        LongArrayList floodFrontier = new LongArrayList();

        // Relight the self-lighting for the requested cubes
        this.cubeRelightQueue.forEach((long l) -> {
            int cX = Coords.x(l);
            int cY = Coords.y(l);
            int cZ = Coords.z(l);

            needsSelfRelight.add(cX, cY, cZ);
            needsReflood.add(cX, cY, cZ);
            floodFrontier.add(l);

            for (int dX = -1; dX <= 1; dX++) {
                for (int dY = -1; dY <= 1; dY++) {
                    for (int dZ = -1; dZ <= 1; dZ++) {
                        floodWindow.add(cX + dX, cY + dY, cZ + dZ);
                    }
                }
            }
        });

        // Reset every cube that light from a requested cube could have reached, including around edges and corners.
        // Otherwise stale light in those cubes gets pulled back into the requested cubes and slowly ramps down.
        while (!floodFrontier.isEmpty()) {
            long l = floodFrontier.popLong();

            int cX = Coords.x(l);
            int cY = Coords.y(l);
            int cZ = Coords.z(l);

            var opacities = cursor.getOpacities(cX, cY, cZ);

            for (var dir : ForgeDirection.VALID_DIRECTIONS) {
                int nX = cX + dir.offsetX;
                int nY = cY + dir.offsetY;
                int nZ = cZ + dir.offsetZ;

                if (!floodWindow.contains(nX, nY, nZ) || needsReflood.contains(nX, nY, nZ)) continue;

                var adj = cursor.getOpacities(nX, nY, nZ);

                if (adj == BlockOpacities.OPAQUE) continue;

                if (opacities.neighbourNeedsFloodFill(adj, dir.ordinal())) {
                    needsReflood.add(nX, nY, nZ);
                    floodFrontier.add(Coords.key(nX, nY, nZ));
                }
            }
        }

        // The flood fill has accounted for these block changes, so the transfer masks can be trusted again
        this.cubeRelightQueue.forEach((long l) -> {
            cursor.getOpacities(Coords.x(l), Coords.y(l), Coords.z(l)).clearDirtySides();
        });

        needsSelfRelight.forEach((cX, cY, cZ) -> {
            Cube cube = cursor.getCube(cX, cY, cZ);

            if (cube == null) return;

            cursor.invalidateSelfLight(cX, cY, cZ);
            cursor.flip(cX, cY, cZ);

            var opacities = cursor.getOpacities(cX, cY, cZ);
            var heightmap = getHeightMap(cube.getColumn());

            selfLightTasks.put(cX, cY, cZ, executor.submit(() -> {
                var prop = SELF_LIGHT_PROPAGATOR.get();

                LightBuffer buffer = prop.propagateSelfLight(opacities, heightmap, cube.getY() << 4);

                return Pair.of(cube, buffer);
            }));
        });

        needsReflood.forEach((cX, cY, cZ) -> {
            cursor.invalidateFloodLight(cX, cY, cZ);
            cursor.flip(cX, cY, cZ);
        });

        for (var future : selfLightTasks.values()) {
            var result = future.get();

            var cube = result.left();

            cursor.setSelfLight(cube.getX(), cube.getY(), cube.getZ(), result.right());
            cursor.flip(cube.getX(), cube.getY(), cube.getZ());
        }

        List<Future<?>> neighbourLightTasks = new ArrayList<>();

        HashSet3D currentUpdates = new HashSet3D();
        HashSet3D nextUpdates = new HashSet3D();
        HashSet3D updatedCubes = new HashSet3D();

        boolean first = true;

        int iterations = 0, totalUpdates = 0;

        do {
            iterations++;

            if (!first) {
                neighbourLightTasks.clear();
                currentUpdates.clear();
                currentUpdates.addAll(nextUpdates);
                nextUpdates.clear();
            } else {
                first = false;
                currentUpdates.addAll(needsReflood);
            }

            totalUpdates += currentUpdates.size();

            currentUpdates.forEach((cX, cY, cZ) -> {
                Cube cube = cursor.getCube(cX, cY, cZ);

                if (cube == null) return;

                updatedCubes.add(cX, cY, cZ);

                if (!statusTracker.canFullyLight(cX, cY, cZ)) {
                    return;
                }

                var cursor2 = lightWorld.createCursor();

                neighbourLightTasks.add(executor.submit(() -> {
                    NeighbourLightPropagator propagator = NEIGHBOUR_LIGHT_PROPAGATOR.get();

                    propagator.spreadFromNeighbours(cursor2, cX, cY, cZ);

                    if (propagator.getUpdates() > 0) {
                        for (var dir : ForgeDirection.VALID_DIRECTIONS) {
                            if ((propagator.getUpdateMask() & dir.flag) == 0) continue;

                            synchronized (nextUpdates) {
                                nextUpdates.add(cX + dir.offsetX, cY + dir.offsetY, cZ + dir.offsetZ);
                            }
                        }
                    }
                }));
            });

            for (var future : neighbourLightTasks) {
                future.get();
            }

            currentUpdates.forEach(cursor::flip);
        } while(!nextUpdates.isEmpty());

        if (iterations > 4) {
            log.warn("Took {} iterations to propagate skylight to cubes, updating {} cubes {} times: more than 4 iterations indicates a bug somewhere", iterations, updatedCubes.size(), totalUpdates);
        }

        var playerManager = (CubicPlayerManager) ((WorldServer) world).getPlayerManager();

        updatedCubes.forEach((x, y, z) -> {
            Cube cube = cursor.getCube(x, y, z);

            cursor.flip(x, y, z);

            var ebs = cube.getOrCreateStorage();

            var light = cube.getOrCreateStorage().getSkylightArray();
            if (light == null) {
                ebs.setBlocklightArray(light = new NibbleArray(4096, 4));
            }

            cursor.getLatestLight(x, y, z).insertInto(light);

            playerManager.markSkyLightDirty(cube);
        });

        cubeRelightQueue.clear();
    }
}
