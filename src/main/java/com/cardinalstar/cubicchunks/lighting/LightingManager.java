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

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.CubicChunksConfig;
import com.cardinalstar.cubicchunks.api.ICube;
import com.cardinalstar.cubicchunks.lighting.phosphor.LightingHooks;
import com.cardinalstar.cubicchunks.lighting.phosphor.PhosphorLightEngine;
import com.cardinalstar.cubicchunks.server.CubicPlayerManager;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.world.cube.Cube;

// TODO: extract interfaces when it's done
@ParametersAreNonnullByDefault
public class LightingManager implements ILightingManager {

    private final CubeLightStatusTracker statusTracker;

    private final World world;
    private final PhosphorLightEngine lightEngine;
    @Nullable
    private final SkyLightEngine skyLightEngine;

    public LightingManager(World world) {
        this.world = world;
        this.lightEngine = new PhosphorLightEngine(world);
        this.statusTracker = new CubeLightStatusTracker();

        if (!world.isRemote) {
            this.skyLightEngine = new SkyLightEngine(world, this.statusTracker);
        } else {
            this.skyLightEngine = null;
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
    public void onColumnUnloaded(Chunk column) {
        if (skyLightEngine != null) {
            skyLightEngine.onColumnUnload(column.xPosition, column.zPosition);
        }
    }

    @Override
    public void onCubeLoaded(Cube cube) {
        if (CubicChunksConfig.disableLighting) {
            return;
        }
        statusTracker.onCubeLoaded(cube.getX(), cube.getY(), cube.getZ());

        LightingHooks.scheduleRelightChecksForCubeBoundaries(world, cube);

        if (skyLightEngine != null) {
            skyLightEngine.onCubeLoaded(cube);
        }
    }

    @Override
    public void onCubeUnloaded(Cube cube) {
        statusTracker.onCubeUnloaded(cube.getX(), cube.getY(), cube.getZ());

        if (skyLightEngine != null) {
            skyLightEngine.onCubeUnloaded(cube.getX(), cube.getY(), cube.getZ());
        }

        // don't do onAccess light updates on the client, only update on tick
        if (!world.isRemote) {
            if (CubicChunksConfig.disableLighting) {
                return;
            }

            lightEngine.processLightUpdates();
        }
    }

    @Override
    public boolean checkLightFor(EnumSkyBlock lightType, int x, int y, int z) {
        if (CubicChunksConfig.disableLighting) {
            return true;
        }

        if (lightType == EnumSkyBlock.Block) {
            lightEngine.scheduleLightUpdate(lightType, x, y, z);
        } else {
            if (skyLightEngine != null) {
                skyLightEngine.onBlockChanged(x, y, z);
            }
        }

        return true;
    }

    @Override
    public void processUpdates() {
        if (CubicChunksConfig.disableLighting) {
            return;
        }

        statusTracker.forEachEvent((cX, cY, cZ) -> {
            if (skyLightEngine != null) {
                skyLightEngine.enqueueSkylightUpdate(cX, cY, cZ);
            }
        });

        if (skyLightEngine != null) {
            skyLightEngine.processUpdates();
        }

        lightEngine.processLightUpdates();

        BlockOpacities.flattenGlobals();
    }

    @Override
    public void flushUpdates(int cX, int cY, int cZ) {
        // don't do onAccess light updates on the client, only update on tick
        if (!world.isRemote) {
            if (CubicChunksConfig.disableLighting) {
                return;
            }

            statusTracker.forEachEvent((x, y, z) -> {
                if (skyLightEngine != null) {
                    skyLightEngine.enqueueSkylightUpdate(x, y, z);
                }
            });

            if (skyLightEngine != null) {
                skyLightEngine.flushUpdates(cX, cY, cZ);
            }

            lightEngine.processLightUpdates();
        }
    }

    public void relightSky(int cX, int cY, int cZ, int radius) {
        if (CubicChunksConfig.disableLighting || skyLightEngine == null || world.provider.hasNoSky) {
            return;
        }

        // Make sure the status tracker's pending events are applied before relighting
        statusTracker.forEachEvent(skyLightEngine::enqueueSkylightUpdate);

        skyLightEngine.relightAll(cX, cY, cZ, radius);
    }

    /** Saved as each cube's LightingInfoType. */
    public static final String ID = "phosphor_cc";

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void writeToNbt(Cube cube, NBTTagCompound lightingInfo) {
        LightingHooks.writeNeighborLightChecksToNBT(cube, lightingInfo);
    }

    @Override
    public void readFromNbt(Cube cube, NBTTagCompound lightingInfo) {
        LightingHooks.readNeighborLightChecksFromNBT(cube, lightingInfo);
    }

    @Override
    public Cube.ICubeLightTrackingInfo createLightData(ICube cube) {
        return new CubeLightData();
    }

    @Override
    public void onHeightUpdate(int globalX, int globalZ, int globalOldY, int globalNewY) {
        if (world.isRemote) {
            return;
        }

        CubicPlayerManager playerManager = getPlayerManager();

        if (playerManager != null) {
            playerManager.heightUpdated(globalX, globalZ);
        }

        assert skyLightEngine != null;

        skyLightEngine.invalidateHeightMap(globalX, globalZ);

        if (globalOldY != Coords.NO_HEIGHT && globalNewY != Coords.NO_HEIGHT) {
            int minY = Math.min(globalOldY, globalNewY) >> 4;
            int maxY = Math.max(globalOldY + 15, globalNewY + 15) >> 4;

            for (int cY = minY; cY <= maxY; cY++) {
                skyLightEngine.enqueueSkylightUpdate(globalX >> 4, cY, globalZ >> 4);
            }
        }
    }

    private CubicPlayerManager getPlayerManager() {
        return (CubicPlayerManager) ((WorldServer) world).getPlayerManager();
    }

    @Override
    public void doFirstLight(Cube cube) {
        if (CubicChunksConfig.disableLighting) {
            return;
        }

        assert skyLightEngine != null;

        if (!cube.isEmpty()) {
            ExtendedBlockStorage storage = cube.getStorage();

            int cX = cube.getX();
            int cY = cube.getY();
            int cZ = cube.getZ();

            int bX = cX << 4;
            int bY = cY << 4;
            int bZ = cZ << 4;

            assert storage != null;

            for (int lY = 0; lY < 16; lY++) {
                for (int lZ = 0; lZ < 16; lZ++) {
                    for (int lX = 0; lX < 16; lX++) {
                        Block block = storage.getBlockByExtId(lX, lY, lZ);

                        if (block != Blocks.air && block.getLightValue(world, bX + lX, bY + lY, bZ + lZ) > 0) {
                            checkLightFor(EnumSkyBlock.Block, bX + lX, bY + lY, bZ + lZ);
                        }
                    }
                }
            }
        }

        if (!cube.getWorld().provider.hasNoSky) {
            skyLightEngine.enqueueSkylightUpdate(cube.getX(), cube.getY(), cube.getZ());
        }
    }

    public static class CubeLightData implements Cube.ICubeLightTrackingInfo {

        public long neighborLightChecksBlock, neighborLightChecksSky;

        @Override
        public boolean needsSaving(ICube cube) {
            return false;
        }

        @Override
        public void markSaved(ICube cube) {

        }
    }
}
