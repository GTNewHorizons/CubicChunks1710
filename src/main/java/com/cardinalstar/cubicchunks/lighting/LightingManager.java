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

import static com.cardinalstar.cubicchunks.util.Coords.blockToLocal;
import static com.cardinalstar.cubicchunks.util.Coords.localToBlock;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.util.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.CubicChunksConfig;
import com.cardinalstar.cubicchunks.api.ICube;
import com.cardinalstar.cubicchunks.lighting.phosphor.LightingHooks;
import com.cardinalstar.cubicchunks.lighting.phosphor.PhosphorLightEngine;
import com.cardinalstar.cubicchunks.mixin.api.ICubicWorldInternal;
import com.cardinalstar.cubicchunks.network.CCPacketBuffer;
import com.cardinalstar.cubicchunks.server.CubicPlayerManager;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.world.core.IColumnInternal;
import com.cardinalstar.cubicchunks.world.cube.Cube;

// TODO: extract interfaces when it's done
@ParametersAreNonnullByDefault
public class LightingManager implements ILightingManager {

    private final World world;
    private final PhosphorLightEngine lightEngine;
    @Nullable
    private final FirstLightProcessor firstLightProcessor;

    public LightingManager(World world) {
        this.world = world;
        this.lightEngine = new PhosphorLightEngine(world);
        if (!world.isRemote) {
            this.firstLightProcessor = new FirstLightProcessor();
        } else {
            this.firstLightProcessor = null;
        }
    }

    @Override
    public void updateLightBetween(Chunk column, int localX, int y1, int y2, int localZ) {
        if (CubicChunksConfig.disableLighting) {
            return;
        }
        LightingHooks.relightSkylightColumn(this.world, column, localX, localZ, y1, y2);
    }

    @Override
    public void onCubeLoad(ICube cube) {
        if (CubicChunksConfig.disableLighting) {
            return;
        }
        LightingHooks.scheduleRelightChecksForCubeBoundaries(world, cube);
        tryScheduleOnLoadHeightChangeRelight(cube);
    }

    @Override
    public void onCreateCubeStorage(ICube cube, ExtendedBlockStorage storage) {
        LightingHooks.initSkylightForSection(world, cube.getColumn(), storage);
    }

    @Override
    public boolean checkLightFor(EnumSkyBlock lightType, int x, int y, int z) {
        if (CubicChunksConfig.disableLighting) {
            return true;
        }
        lightEngine.scheduleLightUpdate(lightType, x, y, z);
        return true;
    }

    @Override
    public void processUpdates() {
        if (CubicChunksConfig.disableLighting) {
            return;
        }
        lightEngine.processLightUpdates();
    }

    @Override
    public void processUpdatesOnAccess() {
        // don't do onAccess light updates on the client, only update on tick
        if (!world.isRemote) {
            processUpdates();
        }
    }

    @Override
    public void writeLightData(ICube cube, CCPacketBuffer out) {
        CubeLightData lightData = (CubeLightData) ((Cube) cube).getCubeLightData();
        writeLightData(cube.getY(), ((IColumnInternal) cube.getColumn()).getHeights(), lightData, out);
    }

    /** @param heights the top block Y + 1 of each block column {@code z << 4 | x} */
    public static void writeLightData(int cubeY, int[] heights, CubeLightData lightData, CCPacketBuffer out) {
        int minY = Coords.cubeToMinBlock(cubeY);
        byte[] localHeights = new byte[heights.length];
        for (int i = 0; i < heights.length; i++) {
            localHeights[i] = (byte) (MathHelper.clamp_int(heights[i], minY, minY + Cube.SIZE + 1) - minY);
        }
        out.writeBytes(localHeights);
        out.writeLong(lightData.neighborLightChecksSky);
        out.writeLong(lightData.neighborLightChecksBlock);
    }

    @Override
    public void readLightData(ICube cube, CCPacketBuffer in) {
        int minY = Coords.cubeToMinBlock(cube.getY());
        CubeLightData lightData = (CubeLightData) ((Cube) cube).getCubeLightData();
        lightData.lastHeightMap = new int[Cube.SIZE * Cube.SIZE];
        for (int i = 0; i < lightData.lastHeightMap.length; i++) {
            lightData.lastHeightMap[i] = minY + in.readByte();
        }
        lightData.savedHeights = lightData.lastHeightMap;
        lightData.neighborLightChecksSky = in.readLong();
        lightData.neighborLightChecksBlock = in.readLong();
    }

    @Override
    public Cube.ICubeLightTrackingInfo createLightData(ICube cube) {
        return new CubeLightData();
    }

    @Override
    public boolean hasPendingLightUpdates(ICube cube) {
        if (CubicChunksConfig.disableLighting) {
            return false;
        }
        return lightEngine.hasLightUpdates();
    }

    @Override
    public void onHeightUpdate(int x, int y, int z) {
        if (!world.isRemote) {
            CubicPlayerManager playerManager = getPlayerManager();

            if (playerManager != null) playerManager.heightUpdated(x, z);
        }
    }

    private CubicPlayerManager getPlayerManager() {
        return (CubicPlayerManager) ((WorldServer) world).getPlayerManager();
    }

    @Override
    public void doFirstLight(ICube cube) {
        if (CubicChunksConfig.disableLighting) {
            return;
        }
        assert firstLightProcessor != null;
        firstLightProcessor.diffuseSkylight(cube);
        // Drain the Phosphor queue immediately so that all light corrections are
        // flushed into the EBS before the cube packet is sent to clients.
        // Without this, Phosphor's deferred updates run after the packet is sent
        // and are never communicated to the client (setLightValue does not call
        // markBlockForUpdate - it only sets cube.isModified for disk persistence).
        processUpdates();
    }

    /**
     * If lastHeightMap is not null, update current height map from saved data
     */
    private void tryScheduleOnLoadHeightChangeRelight(ICube cube) {
        CubeLightData data = (CubeLightData) ((Cube) cube).getCubeLightData();
        if (data.lastHeightMap == null) {
            return;
        }

        IColumnInternal column = cube.getColumn();

        // assume changes outside this cube have no effect on this cube.
        // In practice changes up to 15 blocks above can affect it,
        // but it will be fixed by lighting update in other cube anyway
        LightingManager lightManager = (LightingManager) ((ICubicWorldInternal) cube.getWorld()).getLightingManager();
        for (int i = 0; i < data.lastHeightMap.length; i++) {
            int localX = i & 0xF;
            int localZ = i >> 4;

            int currentY = column.getTopYWithStaging(localX, localZ) + 1;
            int lastY = data.lastHeightMap[i];

            if (currentY == lastY) {
                continue;
            }
            int minUpdateY = Math.min(currentY, lastY);
            int maxUpdateY = Math.max(currentY, lastY) - 1;
            int maxCubeY = Coords.blockToCube(maxUpdateY);
            int minCubeY = Coords.blockToCube(minUpdateY);
            int cubeY = cube.getY();
            if (minCubeY > cubeY || maxCubeY < cubeY) {
                continue;
            }
            int minLocal = 0;
            int maxLocal = 15;
            if (maxCubeY == cubeY) {
                maxLocal = blockToLocal(maxUpdateY);
            }
            if (minCubeY == cubeY) {
                minLocal = blockToLocal(minUpdateY);
            }
            lightManager.updateLightBetween(
                cube.getColumn(),
                localX,
                localToBlock(cubeY, minLocal),
                localToBlock(cubeY, maxLocal),
                localZ);
        }

        data.lastHeightMap = null;
    }

    public static class CubeLightData implements Cube.ICubeLightTrackingInfo {

        public long neighborLightChecksBlock, neighborLightChecksSky;
        /**
         * null value means no update from height change from last save
         */
        public int[] lastHeightMap = null;
        /** Heights with the same {@link #compareToCube} as at the last save, or null when the cube isn't saved yet. */
        @Nullable
        private int[] savedHeights;

        /**
         * Returns true when the cube isn't saved yet, or when a top block that was below, in, or above the cube at the
         * last save is now in another of these places.
         */
        @Override
        public boolean needsSaving(ICube cube) {
            int[] heights = ((IColumnInternal) cube.getColumn()).getHeights();
            if (heights == savedHeights) {
                return false;
            }
            if (savedHeights == null) {
                return true;
            }
            for (int i = 0; i < heights.length; i++) {
                if (compareToCube(heights[i], cube) != compareToCube(savedHeights[i], cube)) {
                    return true;
                }
            }
            savedHeights = heights;
            return false;
        }

        private static int compareToCube(int height, ICube cube) {
            int topY = height - 1;
            return Integer.compare(Coords.blockToCube(topY), cube.getY());
        }

        @Override
        public void markSaved(ICube cube) {
            savedHeights = ((IColumnInternal) cube.getColumn()).getHeights();
        }
    }
}
