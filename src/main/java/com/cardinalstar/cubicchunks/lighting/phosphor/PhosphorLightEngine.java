/*
 * This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 * Copyright (c) 2018 @PhiPro95 and @Mathe172
 * Copyright (c) 2021 @jellysquid_
 * Copyright (c) 2021 OpenCubicChunks
 * Copyright (c) 2021 contributors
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
package com.cardinalstar.cubicchunks.lighting.phosphor;

import static com.cardinalstar.cubicchunks.util.Coords.blockToCube;
import static com.cardinalstar.cubicchunks.util.Coords.blockToLocal;

import java.util.concurrent.locks.ReentrantLock;

import javax.annotation.Nullable;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.profiler.Profiler;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.joml.Vector3i;

import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.lighting.BlockOpacities;
import com.cardinalstar.cubicchunks.util.DirectionUtils;
import com.cardinalstar.cubicchunks.world.core.IColumnInternal;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.cardinalstar.cubicchunks.world.cube.ICubeProvider;

public class PhosphorLightEngine {

    public static final boolean ENABLE_ILLEGAL_THREAD_ACCESS_WARNINGS = true;

    private static final int MAX_SCHEDULED_COUNT = 1 << 22;

    private static final int MAX_LIGHT = 15;

    private static final EnumFacing[] FACINGS = EnumFacing.values();

    /// Per-facing neighbor offsets, packed as one signed byte per facing (facing ordinal * 8 bits).
    private static final long NEIGHBOR_SHIFTS_X, NEIGHBOR_SHIFTS_Y, NEIGHBOR_SHIFTS_Z;

    static {
        long sx = 0, sy = 0, sz = 0;

        for (int i = 0; i < FACINGS.length; ++i) {
            final Vector3i offset = DirectionUtils.getDirectionVec(FACINGS[i]);

            sx |= (offset.x() & 0xFFL) << (i * 8);
            sy |= (offset.y() & 0xFFL) << (i * 8);
            sz |= (offset.z() & 0xFFL) << (i * 8);
        }

        NEIGHBOR_SHIFTS_X = sx;
        NEIGHBOR_SHIFTS_Y = sy;
        NEIGHBOR_SHIFTS_Z = sz;
    }

    private final Thread ownedThread = Thread.currentThread();
    private final World world;
    private final Profiler profiler;

    private final ReentrantLock lock = new ReentrantLock();

    // value=padding
    private final PooledLightUpdateQueue[] queuedLightUpdates = new PooledLightUpdateQueue[EnumSkyBlock
        .values().length];

    // value=padding
    private final PooledLightUpdateQueue[] queuedDarkenings = new PooledLightUpdateQueue[MAX_LIGHT + 1];
    private final PooledLightUpdateQueue[] queuedBrightenings = new PooledLightUpdateQueue[MAX_LIGHT + 1];

    // value=newLight
    private final PooledLightUpdateQueue initialBrightenings;
    // value=padding
    private final PooledLightUpdateQueue initialDarkenings;

    private boolean updating = false;

    // Cursor state: the queue item currently being processed
    private PooledLightUpdateQueue.LightUpdateQueueIterator queueIt;
    private int curPosX, curPosY, curPosZ, curVal;

    @Nullable
    private Cube curCube;
    private BlockOpacities curOpacities;
    private int curCubeX, curCubeY, curCubeZ;

    // Cached data about the neighbors of the cursor, valid until the cursor moves
    private boolean isNeighborDataValid = false;
    private final NeighborInfo[] neighborInfos = new NeighborInfo[FACINGS.length];

    public PhosphorLightEngine(final World world) {
        this.world = world;
        this.profiler = world.theProfiler;

        PooledLightUpdateQueue.Pool pool = new PooledLightUpdateQueue.Pool();

        this.initialBrightenings = new PooledLightUpdateQueue(pool);
        this.initialDarkenings = new PooledLightUpdateQueue(pool);

        fillQueues(this.queuedLightUpdates, pool);
        fillQueues(this.queuedDarkenings, pool);
        fillQueues(this.queuedBrightenings, pool);

        for (int i = 0; i < this.neighborInfos.length; ++i) {
            this.neighborInfos[i] = new NeighborInfo();
        }
    }

    private static void fillQueues(PooledLightUpdateQueue[] queues, PooledLightUpdateQueue.Pool pool) {
        for (int i = 0; i < queues.length; ++i) {
            queues[i] = new PooledLightUpdateQueue(pool);
        }
    }

    /**
     * Schedules a light update for the specified light type and position to be processed later by
     * {@link #processLightUpdatesForType(EnumSkyBlock)}
     */
    public void scheduleLightUpdate(final EnumSkyBlock lightType, final int x, final int y, final int z) {
        this.acquireLock();

        try {
            this.world.func_147479_m(x, y, z);
            this.scheduleLightUpdateInternal(lightType, x, y, z);
        } finally {
            this.lock.unlock();
        }
    }

    private void scheduleLightUpdateInternal(final EnumSkyBlock lightType, final int x, final int y, final int z) {
        final PooledLightUpdateQueue queue = this.queuedLightUpdates[lightType.ordinal()];

        queue.add(x, y, z, 0);

        // make sure there are not too many queued light updates
        if (queue.size() >= MAX_SCHEDULED_COUNT) {
            this.processLightUpdatesForType(lightType);
        }
    }

    /// Whether any light type has scheduled updates that have not been processed yet.
    public boolean hasLightUpdates() {
        for (PooledLightUpdateQueue queue : this.queuedLightUpdates) {
            if (!queue.isEmpty()) {
                return true;
            }
        }

        return false;
    }

    /**
     * Calls {@link #processLightUpdatesForType(EnumSkyBlock)} for both light types
     */
    public void processLightUpdates() {
        this.processLightUpdatesForType(EnumSkyBlock.Sky);
        this.processLightUpdatesForType(EnumSkyBlock.Block);
    }

    /**
     * Processes all scheduled light updates of the given light type. On the client, this is a no-op unless called
     * from the main thread.
     */
    public void processLightUpdatesForType(final EnumSkyBlock lightType) {
        // We only want to perform updates if we're being called from a tick event on the client
        // There are many locations in the client code which will end up making calls to this method, usually from
        // other threads.
        if (this.world.isRemote && !ClientUtils.isCallingFromMainThread()) {
            return;
        }

        final PooledLightUpdateQueue queue = this.queuedLightUpdates[lightType.ordinal()];

        // Quickly check if the queue is empty before we acquire a more expensive lock.
        if (queue.isEmpty()) {
            return;
        }

        this.acquireLock();

        try {
            this.processLightUpdatesForTypeInner(lightType, queue);
        } finally {
            this.lock.unlock();
        }
    }

    private void acquireLock() {
        if (this.lock.tryLock()) {
            return;
        }

        // If we cannot lock, something has gone wrong... Only one thread should ever acquire the lock.
        // Validate that we're on the right thread immediately so we can gather information.
        // It is NEVER valid to call World methods from a thread other than the owning thread of the world instance.
        // Users can safely disable this warning, however it will not resolve the issue.
        if (ENABLE_ILLEGAL_THREAD_ACCESS_WARNINGS && Thread.currentThread() != this.ownedThread) {
            this.warnIllegalThreadAccess(Thread.currentThread());
        }

        // Wait for the lock to be released. This will likely introduce unwanted stalls, but will mitigate the
        // issue.
        this.lock.lock();
    }

    private void warnIllegalThreadAccess(Thread current) {
        IllegalAccessException e = new IllegalAccessException(
            String.format(
                "World is owned by '%s' (ID: %s), but was accessed from thread '%s' (ID: %s)",
                this.ownedThread.getName(),
                this.ownedThread.getId(),
                current.getName(),
                current.getId()));

        CubicChunks.LOGGER.warn(
            "Something (likely another mod) has attempted to modify the world's state from the wrong thread!\n"
                + "This is *bad practice* and can cause severe issues in your game. Phosphor has done as best as it can "
                + "to mitigate this violation, but it may negatively impact performance or introduce stalls.\n"
                + "In a future release, this violation may result in a hard crash instead of the current soft warning. "
                + "You should report this issue to our issue tracker with the following stacktrace information.\n"
                + "(If you are aware you have misbehaving mods and cannot resolve this issue, you can safely disable "
                + "this warning by setting `enable_illegal_thread_access_warnings` to `false` in Phosphor's "
                + "configuration file for the time being.)",
            e);
    }

    /// Requires: the lock is held.
    private void processLightUpdatesForTypeInner(final EnumSkyBlock lightType, final PooledLightUpdateQueue queue) {
        // avoid nested calls
        if (this.updating) {
            throw new IllegalStateException("Already processing updates!");
        }

        this.updating = true;

        try {
            this.invalidateCubeCache();

            this.profiler.startSection("lighting");

            this.profiler.startSection("checking");
            this.sortScheduledUpdates(lightType, queue);
            this.enqueueInitialBrightenings(lightType);
            this.enqueueInitialDarkenings(lightType);
            this.profiler.endSection();

            // Iterate through enqueued updates (brightening and darkening in parallel) from brightest to darkest so
            // that we only need to iterate once
            for (int curLight = MAX_LIGHT; curLight >= 0; --curLight) {
                this.profiler.startSection("darkening");
                this.processDarkenings(curLight, lightType);

                this.profiler.endStartSection("brightening");
                this.processBrightenings(curLight, lightType);

                this.profiler.endSection();
            }

            this.profiler.endSection();
        } finally {
            this.updating = false;
        }
    }

    /// Moves each scheduled update into {@link #initialBrightenings} or {@link #initialDarkenings} depending on
    /// whether its light value needs to go up or down. Updates in unloaded cubes are dropped.
    private void sortScheduledUpdates(final EnumSkyBlock lightType, final PooledLightUpdateQueue queue) {
        this.queueIt = queue.iterator();

        while (this.nextItem()) {
            if (this.curCube == null) {
                continue;
            }

            final int oldLight = this.getCursorCachedLight(lightType);
            final int newLight = this.calculateNewLightFromCursor(lightType);

            // don't enqueue directly for brightening/darkening in order to avoid duplicate scheduling
            if (oldLight < newLight) {
                this.initialBrightenings.add(this.curPosX, this.curPosY, this.curPosZ, newLight);
            } else if (oldLight > newLight) {
                this.initialDarkenings.add(this.curPosX, this.curPosY, this.curPosZ, 0);
            }
        }
    }

    private void enqueueInitialBrightenings(final EnumSkyBlock lightType) {
        this.queueIt = this.initialBrightenings.iterator();

        while (this.nextItem()) {
            final int newLight = this.curVal;

            // Sets the light to newLight to only schedule once
            if (newLight > this.getCursorCachedLight(lightType)) {
                this.enqueueBrighteningFromCursor(newLight, lightType);
            }
        }
    }

    private void enqueueInitialDarkenings(final EnumSkyBlock lightType) {
        this.queueIt = this.initialDarkenings.iterator();

        while (this.nextItem()) {
            final int oldLight = this.getCursorCachedLight(lightType);

            // Sets the light to 0 to only schedule once
            if (oldLight != 0) {
                this.enqueueDarkening(this.curPosX, this.curPosY, this.curPosZ, oldLight, this.curCube, lightType);
            }
        }
    }

    private void processDarkenings(final int curLight, final EnumSkyBlock lightType) {
        this.queueIt = this.queuedDarkenings[curLight].iterator();

        while (this.nextItem()) {
            // don't darken if we got brighter due to some other change
            if (this.getCursorCachedLight(lightType) >= curLight) {
                continue;
            }

            this.darkenCursor(curLight, lightType);
        }
    }

    /// Re-evaluates the cursor's light after it was set to 0 by {@link #enqueueDarkening}, scheduling neighbors it
    /// may have lit for darkening and itself for brightening to its new light value.
    private void darkenCursor(final int curLight, final EnumSkyBlock lightType) {
        final Block block = LightingEngineHelpers.posToBlock(this.curPosX, this.curPosY, this.curPosZ, this.curCube);
        final int luminosity = this.getCursorLuminosity(block, lightType);
        final int opacity = this.getCursorOpacity();

        // we didn't become darker, so we need to re-set our initial light value (was set to 0) and notify neighbors
        // do not spread to neighbors immediately to avoid scheduling multiple times
        if (this.calculateNewLightFromCursor(luminosity, opacity, lightType) >= curLight) {
            this.enqueueBrighteningFromCursor(curLight, lightType);
            return;
        }

        // need to calculate new light value from neighbors IGNORING neighbors which are scheduled for darkening
        int newLight = luminosity;

        this.fetchNeighborDataFromCursor(lightType);

        for (int i = 0; i < this.neighborInfos.length; i++) {
            final NeighborInfo info = this.neighborInfos[i];

            if (info.cube == null) {
                this.flagCursorBoundary(lightType, i, LightingHooks.EnumBoundaryFacing.OUT);
                continue;
            }

            final int nLight = info.light;

            if (nLight == 0) {
                continue;
            }

            // schedule neighbor for darkening if we possibly light it
            if (curLight - this.getNeighborOpacity(info) >= nLight) {
                this.enqueueDarkening(info.posX, info.posY, info.posZ, nLight, info.cube, lightType);
            } else {
                // if we can't darken the neighbor, no one else can (because of processing order) -> safe to let us
                // be illuminated by it
                newLight = Math.max(newLight, nLight - opacity);
            }
        }

        // schedule brightening since light level was set to 0
        this.enqueueBrighteningFromCursor(newLight, lightType);
    }

    private void processBrightenings(final int curLight, final EnumSkyBlock lightType) {
        this.queueIt = this.queuedBrightenings[curLight].iterator();

        while (this.nextItem()) {
            // only process this if nothing else has happened at this position since scheduling
            if (this.getCursorCachedLight(lightType) != curLight) {
                continue;
            }

            this.world.func_147479_m(this.curPosX, this.curPosY, this.curPosZ); // TODO WATCH THIS

            if (curLight > 1) {
                this.spreadLightFromCursor(curLight, lightType);
            }
        }
    }

    /**
     * Gets data for neighbors of the cursor and saves the results into {@link #neighborInfos}. If a neighbor can't be
     * accessed/doesn't exist, the corresponding entry's <code>cube</code> is <code>null</code> - its other fields are
     * not reset.
     */
    private void fetchNeighborDataFromCursor(final EnumSkyBlock lightType) {
        if (this.isNeighborDataValid) {
            return;
        }

        this.isNeighborDataValid = true;

        for (int i = 0; i < this.neighborInfos.length; ++i) {
            final NeighborInfo info = this.neighborInfos[i];

            final int bitIdx = i << 3;
            final int adjPosX = info.posX = this.curPosX + (byte) (NEIGHBOR_SHIFTS_X >> bitIdx);
            final int adjPosY = info.posY = this.curPosY + (byte) (NEIGHBOR_SHIFTS_Y >> bitIdx);
            final int adjPosZ = info.posZ = this.curPosZ + (byte) (NEIGHBOR_SHIFTS_Z >> bitIdx);

            final Cube adjCube;

            if (blockToCube(adjPosX) == this.curCubeX && blockToCube(adjPosY) == this.curCubeY
                && blockToCube(adjPosZ) == this.curCubeZ) {
                adjCube = info.cube = this.curCube;
            } else {
                adjCube = info.cube = this.getCube(adjPosX, adjPosY, adjPosZ);
            }

            if (adjCube != null) {
                final ExtendedBlockStorage nSection = adjCube.getStorage();

                info.light = getCachedLightFor(adjCube, nSection, adjPosX, adjPosY, adjPosZ, lightType);
                info.section = nSection;
            }
        }
    }

    private static boolean canSeeSky(Cube cube, int x, int y, int z) {
        int topY = ((IColumnInternal) cube.getColumn()).getTopYWithStaging(blockToLocal(x), blockToLocal(z));
        return y > topY;
    }

    private static int getCachedLightFor(Cube cube, @Nullable ExtendedBlockStorage storage, int x, int y, int z,
        EnumSkyBlock type) {
        if (storage == null) {
            return type == EnumSkyBlock.Sky && canSeeSky(cube, x, y, z) ? type.defaultLightValue : 0;
        }

        int localX = blockToLocal(x);
        int localY = blockToLocal(y);
        int localZ = blockToLocal(z);

        if (type == EnumSkyBlock.Sky) {
            return cube.getWorld().provider.hasNoSky ? 0 : storage.getExtSkylightValue(localX, localY, localZ);
        }

        return storage.getExtBlocklightValue(localX, localY, localZ);
    }

    private int calculateNewLightFromCursor(final EnumSkyBlock lightType) {
        final Block block = LightingEngineHelpers.posToBlock(this.curPosX, this.curPosY, this.curPosZ, this.curCube);
        final int luminosity = this.getCursorLuminosity(block, lightType);

        return this.calculateNewLightFromCursor(luminosity, this.getCursorOpacity(), lightType);
    }

    private int calculateNewLightFromCursor(final int luminosity, final int opacity, final EnumSkyBlock lightType) {
        if (luminosity >= MAX_LIGHT - opacity) {
            return luminosity;
        }

        int newLight = luminosity;

        this.fetchNeighborDataFromCursor(lightType);

        for (int i = 0; i < this.neighborInfos.length; i++) {
            final NeighborInfo info = this.neighborInfos[i];

            if (info.cube == null) {
                this.flagCursorBoundary(lightType, i, LightingHooks.EnumBoundaryFacing.IN);
                continue;
            }

            newLight = Math.max(info.light - opacity, newLight);
        }

        return newLight;
    }

    private void spreadLightFromCursor(final int curLight, final EnumSkyBlock lightType) {
        this.fetchNeighborDataFromCursor(lightType);

        for (int i = 0; i < this.neighborInfos.length; i++) {
            final NeighborInfo info = this.neighborInfos[i];

            if (info.cube == null) {
                this.flagCursorBoundary(lightType, i, LightingHooks.EnumBoundaryFacing.OUT);
                continue;
            }

            final int newLight = curLight - this.getNeighborOpacity(info);

            if (newLight > info.light) {
                this.enqueueBrightening(info.posX, info.posY, info.posZ, newLight, info.cube, lightType);
            }
        }
    }

    private void flagCursorBoundary(final EnumSkyBlock lightType, final int facing,
        final LightingHooks.EnumBoundaryFacing boundaryFacing) {
        LightingHooks.flagSecBoundaryForUpdate(
            this.curCube,
            this.curPosX,
            this.curPosY,
            this.curPosZ,
            lightType,
            FACINGS[facing],
            boundaryFacing);
    }

    private void enqueueBrighteningFromCursor(final int newLight, final EnumSkyBlock lightType) {
        this.enqueueBrightening(this.curPosX, this.curPosY, this.curPosZ, newLight, this.curCube, lightType);
    }

    /**
     * Enqueues the pos for brightening and sets its light value to <code>newLight</code>
     */
    private void enqueueBrightening(final int x, final int y, final int z, final int newLight, final Cube cube,
        final EnumSkyBlock lightType) {
        this.queuedBrightenings[newLight].add(x, y, z, newLight);

        cube.setLightFor(lightType, x, y, z, newLight);
    }

    /**
     * Enqueues the pos for darkening and sets its light value to 0
     */
    private void enqueueDarkening(final int x, final int y, final int z, final int oldLight, final Cube cube,
        final EnumSkyBlock lightType) {
        this.queuedDarkenings[oldLight].add(x, y, z, 0);

        cube.setLightFor(lightType, x, y, z, 0);
    }

    /**
     * Polls a new item from {@link #queueIt} and moves the cursor to it. Once the queue is exhausted, it is finished
     * and {@link #queueIt} is cleared.
     *
     * @return If there was an item to poll
     */
    private boolean nextItem() {
        if (!this.queueIt.hasNext()) {
            this.queueIt.finish();
            this.queueIt = null;

            return false;
        }

        this.curPosX = this.queueIt.x();
        this.curPosY = this.queueIt.y();
        this.curPosZ = this.queueIt.z();
        this.curVal = this.queueIt.val();
        this.queueIt.next();

        this.isNeighborDataValid = false;

        final int cubeX = blockToCube(this.curPosX);
        final int cubeY = blockToCube(this.curPosY);
        final int cubeZ = blockToCube(this.curPosZ);

        if (this.curCubeX != cubeX || this.curCubeY != cubeY || this.curCubeZ != cubeZ) {
            this.curCube = this.getCube(this.curPosX, this.curPosY, this.curPosZ);
            this.curCubeX = cubeX;
            this.curCubeY = cubeY;
            this.curCubeZ = cubeZ;
            this.curOpacities = this.curCube == null || this.curCube.isEmpty() ? BlockOpacities.TRANSPARENT : new BlockOpacities(world, curCube.getStorage());
        }

        return true;
    }

    /// Forces the next {@link #nextItem()} call to re-fetch {@link #curCube}, since cubes may have been loaded or
    /// unloaded since the last batch of updates.
    private void invalidateCubeCache() {
        this.curCubeX = Integer.MIN_VALUE;
        this.curCubeY = Integer.MIN_VALUE;
        this.curCubeZ = Integer.MIN_VALUE;
    }

    private int getCursorCachedLight(final EnumSkyBlock lightType) {
        return this.curCube.getCachedLightFor(lightType, this.curPosX, this.curPosY, this.curPosZ);
    }

    /**
     * Calculates the luminosity for the cursor, taking into account <code>lightType</code>
     */
    private int getCursorLuminosity(final Block block, final EnumSkyBlock lightType) {
        if (lightType == EnumSkyBlock.Sky) {
            return canSeeSky(this.curCube, this.curPosX, this.curPosY, this.curPosZ)
                ? EnumSkyBlock.Sky.defaultLightValue
                : 0;
        }

        return MathHelper
            .clamp_int(block.getLightValue(this.world, this.curPosX, this.curPosY, this.curPosZ), 0, MAX_LIGHT);
    }

    private int getCursorOpacity() {
        return curOpacities.getOpacity(this.curPosX & 0xF, this.curPosY & 0xF, this.curPosZ & 0xF);
    }

    private int getNeighborOpacity(final NeighborInfo info) {
        final Block block = LightingEngineHelpers.posToBlock(info.posX, info.posY, info.posZ, info.section);

        return this.getPosOpacity(info.posX, info.posY, info.posZ, block);
    }

    private int getPosOpacity(final int x, final int y, final int z, final Block block) {
        return MathHelper.clamp_int(block.getLightOpacity(this.world, x, y, z), 1, MAX_LIGHT);
    }

    @Nullable
    private Cube getCube(final int x, final int y, final int z) {
        return (Cube) ((ICubeProvider) this.world.getChunkProvider())
            .getLoadedCube(blockToCube(x), blockToCube(y), blockToCube(z));
    }

    private static class NeighborInfo {

        @Nullable
        Cube cube;
        @Nullable
        ExtendedBlockStorage section;

        int light;

        int posX, posY, posZ;
    }

    /// Isolates the {@link Minecraft} reference so the client class is only loaded when this is called.
    static class ClientUtils {

        static boolean isCallingFromMainThread() {
            return Minecraft.getMinecraft()
                .func_152345_ab();
        }
    }
}
