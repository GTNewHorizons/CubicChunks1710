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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import org.jetbrains.annotations.Nullable;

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
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import lombok.SneakyThrows;

@ParametersAreNonnullByDefault
public class SkyLightEngine {

    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    private final World world;
    private final ICubicWorldInternal.Server cubicWorld;
    private final ICubeLoader loader;
    private final CubeLightStatusTracker statusTracker;

    private static final ThreadLocal<SelfSkyLightPropagator> SELF_LIGHT_PROPAGATOR = ThreadLocal.withInitial(SelfSkyLightPropagator::new);
    private static final ThreadLocal<NeighbourLightPropagator> NEIGHBOUR_LIGHT_PROPAGATOR = ThreadLocal.withInitial(NeighbourLightPropagator::new);

    private final HashMap3D<BlockOpacities> cubeOpacities = new HashMap3D<>();
    private final HashMap3D<LightBuffer> cubeSelfLighting = new HashMap3D<>();
    private final HashMap2D<int[]> heightmaps = new HashMap2D<>();

    private final LongLinkedOpenHashSet cubeRelightQueue = new LongLinkedOpenHashSet();

    public SkyLightEngine(World world, CubeLightStatusTracker statusTracker) {
        this.world = world;
        this.cubicWorld = (ICubicWorldInternal.Server) world;
        this.statusTracker = statusTracker;
        this.loader = cubicWorld.getCubeCache().getCubeLoader();
    }

    public void enqueueSkylightUpdate(int cX, int cY, int cZ) {
        if (!cubeRelightQueue.contains(Coords.key(cX, cY, cZ))) {
            cubeRelightQueue.addAndMoveToLast(Coords.key(cX, cY, cZ));
        }

        cubeOpacities.remove(cX, cY, cZ);
        cubeSelfLighting.remove(cX, cY, cZ);
    }

    public void onColumnUnload(int cX, int cZ) {
        heightmaps.remove(cX, cZ);
    }

    public void onCubeUnloaded(int cX, int cY, int cZ) {
        cubeOpacities.remove(cX, cY, cZ);
        cubeSelfLighting.remove(cX, cY, cZ);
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

    private BlockOpacities getOpacities(@Nullable Cube cube) {
        if (cube == null || !cube.isFullyPopulated()) return BlockOpacities.OPAQUE;
        if (cube.isEmpty()) return BlockOpacities.TRANSPARENT;

        var op = cubeOpacities.get(cube.getX(), cube.getY(), cube.getZ());

        if (op == null) {
            op = new BlockOpacities(world, cube.getStorage(), cube.getX() << 4, cube.getY() << 4, cube.getZ() << 4);

            cubeOpacities.put(cube.getX(), cube.getY(), cube.getZ(), op);
        }

        return op;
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
        if (!cubeRelightQueue.remove(Coords.key(cX, cY, cZ))) {
            return;
        }

        Cube centre = loader.getLoadedCube(cX, cY, cZ);

        if (centre == null) return;

        if (!statusTracker.canFullyLight(cX, cY, cZ)) {
            var opacities = getOpacities(centre);
            var heightmap = getHeightMap(centre.getColumn());

            LightBuffer buffer = SELF_LIGHT_PROPAGATOR.get().propagateSelfLight(opacities, heightmap, centre.getY() << 4);

            cubeSelfLighting.put(cX, cY, cZ, buffer);

            buffer.insertInto(centre.getOrCreateStorage().getSkylightArray());

            var playerManager = (CubicPlayerManager) ((WorldServer) world).getPlayerManager();

            playerManager.markSkyLightDirty(centre);
        } else {
            HashMap3D<Future<Pair<Cube, LightBuffer>>> selfLightTasks = new HashMap3D<>();

            for (int dX = -1; dX <= 1; dX++) {
                for (int dY = -1; dY <= 1; dY++) {
                    for (int dZ = -1; dZ <= 1; dZ++) {
                        if (cubeSelfLighting.containsKey(cX + dX, cY + dY, cZ + dZ)) {
                            continue;
                        }

                        Cube cube = loader.getLoadedCube(cX + dX, cY + dY, cZ + dZ);

                        if (cube == null) continue;

                        var opacities = getOpacities(cube);
                        var heightmap = getHeightMap(cube.getColumn());

                        selfLightTasks.put(cX + dX, cY + dY, cZ + dZ, executor.submit(() -> {
                            LightBuffer buffer = SELF_LIGHT_PROPAGATOR.get().propagateSelfLight(opacities, heightmap, cube.getY() << 4);

                            return Pair.of(cube, buffer);
                        }));
                    }
                }
            }

            for (var future : selfLightTasks.values()) {
                var result = future.get();

                cubeSelfLighting.put(result.left(), result.right());
            }

            BlockOpacities opacities = getOpacities(centre);

            LightBuffer[] selfLightBuffers = new LightBuffer[64];

            for (int dY = -1; dY <= 1; dY++) {
                for (int dZ = -1; dZ <= 1; dZ++) {
                    for (int dX = -1; dX <= 1; dX++) {
                        LightBuffer light = cubeSelfLighting.get(cX + dX, cY + dY, cZ + dZ);

                        selfLightBuffers[NeighbourLightPropagator.index(dX, dY, dZ)] = light;
                    }
                }
            }

            LightBuffer output = NEIGHBOUR_LIGHT_PROPAGATOR.get().spreadFromNeighbours(opacities, selfLightBuffers, null).left();

            output.insertInto(centre.getOrCreateStorage().getSkylightArray());

            var playerManager = (CubicPlayerManager) ((WorldServer) world).getPlayerManager();

            playerManager.markSkyLightDirty(centre);
        }
    }

    @SneakyThrows
    public void processUpdates() {
        HashMap3D<Future<Pair<Cube, LightBuffer>>> selfLightTasks = new HashMap3D<>();
        HashMap3D<LightBuffer> iterationBuffers = new HashMap3D<>();

        HashSet3D refloodList = new HashSet3D();

        this.cubeRelightQueue.forEach((long l) -> {
            int x = Coords.x(l);
            int y = Coords.y(l);
            int z = Coords.z(l);

            Cube cube = loader.getLoadedCube(x, y, z);

            if (cube == null) return;

            if (statusTracker.canFullyLight(x, y, z)) {
                for (int dX = -1; dX <= 1; dX++) {
                    for (int dY = -1; dY <= 1; dY++) {
                        for (int dZ = -1; dZ <= 1; dZ++) {
                            refloodList.add(x + dX, y + dY, z + dZ);
                        }
                    }
                }
            }

            var opacities = getOpacities(cube);
            var heightmap = getHeightMap(cube.getColumn());

            selfLightTasks.put(x, y, z, executor.submit(() -> {
                var prop = SELF_LIGHT_PROPAGATOR.get();

                LightBuffer buffer = prop.propagateSelfLight(opacities, heightmap, cube.getY() << 4);

                return Pair.of(cube, buffer);
            }));
        });

        refloodList.forEach((x, y, z) -> {
            if (!selfLightTasks.containsKey(x, y, z) && !cubeSelfLighting.containsKey(x, y, z)) {
                Cube cube = loader.getLoadedCube(x, y, z);

                if (cube == null) return;

                var opacities = getOpacities(cube);
                var heightmap = getHeightMap(cube.getColumn());

                selfLightTasks.put(x, y, z, executor.submit(() -> {
                    var prop = SELF_LIGHT_PROPAGATOR.get();

                    LightBuffer buffer = prop.propagateSelfLight(opacities, heightmap, cube.getY() << 4);

                    return Pair.of(cube, buffer);
                }));
            }
        });

        for (var future : selfLightTasks.values()) {
            var result = future.get();

            cubeSelfLighting.put(result.left(), result.right());
        }

        List<Future<Pair<Cube, LightBuffer>>> neighbourLightTasks = new ArrayList<>();

        refloodList.forEach((x, y, z) -> {
            Cube cube = loader.getLoadedCube(x, y, z);

            if (cube == null) return;

            if (!statusTracker.canFullyLight(x, y, z)) {
                neighbourLightTasks.add(CompletableFuture.completedFuture(Pair.of(cube, cubeSelfLighting.get(x, y, z))));
                return;
            }

            BlockOpacities opacities = getOpacities(cube);

            LightBuffer[] selfLightBuffers = new LightBuffer[64];

            int cX = cube.getX();
            int cY = cube.getY();
            int cZ = cube.getZ();

            for (int dY = -1; dY <= 1; dY++) {
                for (int dZ = -1; dZ <= 1; dZ++) {
                    for (int dX = -1; dX <= 1; dX++) {
                        LightBuffer light = cubeSelfLighting.get(cX + dX, cY + dY, cZ + dZ);

                        selfLightBuffers[NeighbourLightPropagator.index(dX, dY, dZ)] = light;
                    }
                }
            }

            neighbourLightTasks.add(executor.submit(() -> {
                LightBuffer output = NEIGHBOUR_LIGHT_PROPAGATOR.get().spreadFromNeighbours(opacities, selfLightBuffers, null).left();

                return Pair.of(cube, output);
            }));
        });

        var playerManager = (CubicPlayerManager) ((WorldServer) world).getPlayerManager();

        for (var future : neighbourLightTasks) {
            var result = future.get();

            result.right().insertInto(result.left().getOrCreateStorage().getSkylightArray());
            result.left().markDirty();

            playerManager.markSkyLightDirty(result.left());
        }

        cubeRelightQueue.clear();
    }
}
