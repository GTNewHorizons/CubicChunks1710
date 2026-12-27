package com.cardinalstar.cubicchunks.server.chunkio;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.ChunkCoordIntPair;
import net.minecraft.world.ChunkPosition;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;

import com.armisael.palettized.api.PalettizedChunks;
import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.CubicChunksConfig;
import com.cardinalstar.cubicchunks.api.event.ColumnEvent;
import com.cardinalstar.cubicchunks.api.event.CubeEvent;
import com.cardinalstar.cubicchunks.async.TaskPool;
import com.cardinalstar.cubicchunks.async.TaskPool.ITaskExecutor;
import com.cardinalstar.cubicchunks.async.TaskPool.ITaskFuture;
import com.cardinalstar.cubicchunks.util.CubePos;
import com.cardinalstar.cubicchunks.util.DataUtils;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.github.bsideup.jabel.Desugar;

import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;

public class CubeIO implements ICubeIO {

    // read-ahead data is normally taken within ticks; drop it if the load was cancelled (it is still on disk)
    private static final long PRELOAD_EXPIRY_MILLIS = 30_000;
    // how long a save is remembered to refuse reads that started before it (the old cache kept saves this long)
    private static final long SAVE_FENCE_MILLIS = 120_000;
    // a save that could not be written is logged at most this often, the ones in between are counted
    private static final long SAVE_FAILURE_LOG_MILLIS = 60_000;
    // how many columns or cubes of a failed write are kept in memory for the next write
    private static final int MAX_FAILED_SAVES = 16_384;

    private final File dimensionFolder;
    private final IPreloadFailureDelegate preloadFailures;
    private final ITaskExecutor<ChunkCoordIntPair, Optional<NBTTagCompound>> columnLoadExecutor;
    private final ITaskExecutor<CubePos, Optional<NBTTagCompound>> cubeLoadExecutor;
    private final ITaskExecutor<Savable, Void> saveExecutor;

    private final IOCache<ChunkCoordIntPair> columnCache;
    private final IOCache<CubePos> cubeCache;

    // the saves of a failed write, which the next write includes. Only the save executor uses them
    private final Map<ChunkCoordIntPair, NBTTagCompound> failedColumns = new Object2ObjectOpenHashMap<>();
    private final Map<CubePos, NBTTagCompound> failedCubes = new Object2ObjectOpenHashMap<>();

    /**
     * {@link System#nanoTime()} in milliseconds before which failed saves are only counted, and their count. Server
     * thread.
     */
    private long nextSaveFailureLog = Long.MIN_VALUE;
    private int unloggedSaveFailures;

    interface Savable {
    }

    @Desugar
    private record SaveColumn(ChunkCoordIntPair pos, NBTTagCompound tag) implements Savable {}

    @Desugar
    private record SaveCube(CubePos pos, NBTTagCompound tag) implements Savable {}

    private enum Sync implements Savable {
        INSTANCE
    }

    private interface SaveWriter<K> {

        void write(Map<K, NBTTagCompound> saves) throws IOException;
    }

    public CubeIO(WorldServer world, IPreloadFailureDelegate preloadFailures) {
        this.dimensionFolder = world.getChunkSaveLocation();
        this.preloadFailures = preloadFailures;
        long cubeBudget = (long) Math.max(0, CubicChunksConfig.optimizations.saveCacheMegabytes) << 20;
        this.cubeCache = new IOCache<>(cubeBudget, PRELOAD_EXPIRY_MILLIS, SAVE_FENCE_MILLIS);
        this.columnCache = new IOCache<>(cubeBudget / 8, PRELOAD_EXPIRY_MILLIS, SAVE_FENCE_MILLIS);

        columnLoadExecutor = tasks -> {
            try {
                var result = PalettizedChunks
                    .readColumns(dimensionFolder, DataUtils.mapToList(tasks, ITaskFuture::getTask));

                for (var task : tasks) {
                    NBTTagCompound tag = result.get(task.getTask());

                    task.finish(Optional.ofNullable(tag));
                }
            } catch (IOException e) {
                for (var task : tasks) {
                    task.fail(e);
                }
            }
        };

        cubeLoadExecutor = tasks -> {
            try {
                var result = PalettizedChunks
                    .readSections(dimensionFolder, DataUtils.mapToList(tasks, task -> toSection(task.getTask())));

                for (var task : tasks) {
                    NBTTagCompound tag = result.get(toSection(task.getTask()));

                    task.finish(Optional.ofNullable(tag));
                }
            } catch (IOException e) {
                for (var task : tasks) {
                    task.fail(e);
                }
            }
        };

        saveExecutor = new ITaskExecutor<>() {

            @Override
            public void execute(List<ITaskFuture<Savable, Void>> tasks) {
                Map<ChunkCoordIntPair, NBTTagCompound> columns = new Object2ObjectOpenHashMap<>(failedColumns);
                Map<CubePos, NBTTagCompound> cubes = new Object2ObjectOpenHashMap<>(failedCubes);
                failedColumns.clear();
                failedCubes.clear();
                boolean sync = false;

                for (ITaskFuture<Savable, Void> task : tasks) {
                    Savable savable = task.getTask();

                    if (savable instanceof SaveColumn column) {
                        columns.put(column.pos, column.tag);
                    }

                    if (savable instanceof SaveCube cube) {
                        cubes.put(cube.pos, cube.tag);
                    }

                    if (savable == Sync.INSTANCE) {
                        sync = true;
                    }
                }

                Exception ex = write(
                    columns,
                    failedColumns,
                    columnCache,
                    saves -> PalettizedChunks.writeColumns(dimensionFolder, saves));
                Exception cubeFailure = write(cubes, failedCubes, cubeCache, saves -> {
                    Map<ChunkPosition, NBTTagCompound> sections = new Object2ObjectOpenHashMap<>();
                    saves.forEach((pos, tag) -> sections.put(toSection(pos), tag));
                    PalettizedChunks.writeSections(dimensionFolder, sections);
                });
                if (ex == null) ex = cubeFailure;

                // a stopping server closes the Palettized files, and Palettized forces closed files to disk
                boolean isServerRunning = MinecraftServer.getServer()
                    .isServerRunning();
                if (sync && isServerRunning) {
                    try {
                        PalettizedChunks.flush(dimensionFolder);
                    } catch (IOException e) {
                        CubicChunks.LOGGER.error("Could not force columns and cubes to disk", e);
                        if (ex == null) ex = e;
                    }
                }

                for (ITaskFuture<Savable, Void> task : tasks) {
                    if (ex != null) {
                        task.fail(ex);
                    } else {
                        task.finish(null);
                    }
                }
            }

            @Override
            public boolean requiresSerialExecution() {
                // a later save of a position must reach storage after an earlier one
                return true;
            }

            @Override
            public boolean canMerge(List<ITaskFuture<Savable, Void>> tasks, Savable savable) {
                return true;
            }
        };
    }

    /// Writes the saves, ends them in the cache, and returns the failure if there was one
    private static <K> Exception write(Map<K, NBTTagCompound> saves, Map<K, NBTTagCompound> failed, IOCache<K> cache,
        SaveWriter<K> writer) {
        if (saves.isEmpty()) return null;

        boolean isRetried = false;
        try {
            writer.write(saves);
            return null;
        } catch (IOException | RuntimeException e) {
            isRetried = e instanceof IOException && saves.size() <= MAX_FAILED_SAVES;
            CubicChunks.LOGGER.error(
                "Could not write all of {} saves ({})",
                saves.size(),
                isRetried ? "will be tried again" : "will not be tried again",
                e);
            if (isRetried) failed.putAll(saves);
            return e;
        } finally {
            if (!isRetried) {
                long now = System.currentTimeMillis();
                saves.forEach((pos, tag) -> settle(cache, pos, tag, now));
            }
        }
    }

    /// Ends a pending save. Must not throw: a save left pending never leaves the cache.
    private static <K> void settle(IOCache<K> cache, K pos, NBTTagCompound tag, long now) {
        try {
            cache.written(pos, tag, now);
        } catch (Throwable t) {
            CubicChunks.LOGGER.error("Could not cache saved data for {}", pos, t);
            cache.discardPending(pos, tag);
        }
    }

    @Override
    public boolean columnExists(ChunkCoordIntPair pos) {
        Boolean cached = columnCache.exists(pos);
        if (cached != null) return cached;

        try {
            if (PalettizedChunks.isChunkSaved(dimensionFolder, pos.chunkXPos, pos.chunkZPos)) return true;
        } catch (IOException e) {
            CubicChunks.LOGGER.error("Could not check if column {} exists", pos, e);
        }

        return false;
    }

    @Override
    public boolean cubeExists(CubePos pos) {
        Boolean cached = cubeCache.exists(pos);
        if (cached != null) return cached;

        try {
            if (PalettizedChunks.isSectionSaved(dimensionFolder, pos.getX(), pos.getY(), pos.getZ())) return true;
        } catch (IOException e) {
            CubicChunks.LOGGER.error("Could not check if cube {} exists", pos, e);
        }

        return false;
    }

    @Override
    public NBTTagCompound loadColumn(ChunkCoordIntPair pos) throws LoadFailureException {
        Optional<NBTTagCompound> cached = columnCache.take(pos);
        if (cached != null) return cached.orElse(null);

        try {
            long fence = columnCache.fence();
            NBTTagCompound tag = PalettizedChunks.readColumn(dimensionFolder, pos.chunkXPos, pos.chunkZPos);

            // a save that was queued while reading is newer than what was read
            cached = columnCache.take(pos);
            if (cached != null) return cached.orElse(null);
            // ... and if its write already finished and its entry is gone, storage has it now
            if (columnCache.savedSince(pos, fence)) {
                tag = PalettizedChunks.readColumn(dimensionFolder, pos.chunkXPos, pos.chunkZPos);
            }

            if (tag == null) columnCache.putAbsent(pos, System.currentTimeMillis());

            return tag;
        } catch (IOException e) {
            CubicChunks.LOGGER.error("Could not read column {}", pos, e);
            throw new LoadFailureException("Could not read column", e);
        }
    }

    @Override
    public NBTTagCompound loadCube(CubePos pos) throws LoadFailureException {
        Optional<NBTTagCompound> cached = cubeCache.take(pos);
        if (cached != null) return cached.orElse(null);

        try {
            long fence = cubeCache.fence();
            NBTTagCompound tag = PalettizedChunks.readSection(dimensionFolder, pos.getX(), pos.getY(), pos.getZ());

            // a save that was queued while reading is newer than what was read
            cached = cubeCache.take(pos);
            if (cached != null) return cached.orElse(null);
            // ... and if its write already finished and its entry is gone, storage has it now
            if (cubeCache.savedSince(pos, fence)) {
                tag = PalettizedChunks.readSection(dimensionFolder, pos.getX(), pos.getY(), pos.getZ());
            }

            if (tag == null) cubeCache.putAbsent(pos, System.currentTimeMillis());

            return tag;
        } catch (IOException e) {
            CubicChunks.LOGGER.error("Could not read cube {}", pos, e);
            throw new LoadFailureException("Could not read cube", e);
        }
    }

    @Override
    public void tick() {
        long now = System.currentTimeMillis();

        columnCache.trimToBudget(now);
        cubeCache.trimToBudget(now);
    }

    /// Drops expired read-ahead data too. This checks every entry of both caches, so don't call it on each tick.
    @Override
    public void trimCaches() {
        long now = System.currentTimeMillis();

        columnCache.trim(now);
        cubeCache.trim(now);
    }

    @Override
    public void saveColumn(ChunkCoordIntPair pos, Chunk column, boolean unloading) {
        // NOTE: this function blocks the world thread
        // make it as fast as possible by offloading processing to the IO thread
        // except we have to write the NBT in this thread to avoid problems
        // with concurrent access to world data structures

        // add the column to the save queue
        NBTTagCompound tag;
        try {
            tag = IONbtWriter.write(column);

            MinecraftForge.EVENT_BUS.post(new ColumnEvent.SaveNBT(column.worldObj, column, tag));
        } catch (Exception e) {
            // like vanilla's AnvilChunkLoader.saveChunk: the column stays modified, and an unload goes on without it
            saveFailed("column", pos, unloading, e);
            return;
        }

        column.isModified = false;

        long now = System.currentTimeMillis();

        // cached before queueing, so the write cannot finish before its entry exists
        columnCache.putPending(pos, tag, unloading, now);

        TaskPool.submit(saveExecutor, new SaveColumn(pos, tag));
    }

    @Override
    public void saveCube(CubePos pos, Cube cube, boolean unloading) {
        // before writing, so that a change made while the cube is written leaves it modified for the next save
        cube.markSaved();

        NBTTagCompound tag;
        try {
            tag = IONbtWriter.write(cube);

            MinecraftForge.EVENT_BUS.post(new CubeEvent.SaveNBT(cube.getWorld(), cube, tag));
        } catch (Exception e) {
            // like vanilla's AnvilChunkLoader.saveChunk: the cube stays modified, and an unload goes on without it
            cube.markDirty();
            saveFailed("cube", pos, unloading, e);
            return;
        }

        long now = System.currentTimeMillis();

        // cached before queueing, so the write cannot finish before its entry exists
        cubeCache.putPending(pos, tag, unloading, now);

        TaskPool.submit(saveExecutor, new SaveCube(pos, tag));
    }

    /// Logs a column or cube whose data could not be written, at most once per {@link #SAVE_FAILURE_LOG_MILLIS}: what
    /// breaks one save usually breaks every save of it.
    private void saveFailed(String what, Object pos, boolean unloading, Exception e) {
        long now = System.nanoTime() / 1_000_000;
        if (now < nextSaveFailureLog) {
            unloggedSaveFailures++;
            return;
        }
        nextSaveFailureLog = now + SAVE_FAILURE_LOG_MILLIS;
        String state = unloading ? "unloaded without it, losing its changes since its last save"
            : "still modified and will be saved again";
        if (unloggedSaveFailures > 0) {
            CubicChunks.LOGGER.error(
                "Could not save {} {}; it is {} ({} more saves failed since the last message)",
                what,
                pos,
                state,
                unloggedSaveFailures,
                e);
        } else {
            CubicChunks.LOGGER.error("Could not save {} {}; it is {}", what, pos, state, e);
        }
        unloggedSaveFailures = 0;
    }

    @Override
    public void sync() {
        TaskPool.submit(saveExecutor, Sync.INSTANCE);
    }

    // only used by "/save-all flush" command
    @Override
    public void flush() throws IOException {
        TaskPool.flush();
    }

    @Override
    public void close() throws IOException {
        TaskPool.flush();
        // a sync also writes the saves of a failed write
        sync();
        TaskPool.flush();
        int lost = failedColumns.size() + failedCubes.size();
        if (lost > 0) {
            CubicChunks.LOGGER.error("Closed {} with up to {} saves that could not be written", dimensionFolder, lost);
        }
    }

    @Override
    public void preloadColumn(ChunkCoordIntPair pos) {
        if (columnCache.contains(pos)) return;
        long fence = columnCache.fence();

        TaskPool.submit(columnLoadExecutor, pos, tag -> {
            // something newer (e.g. a save) was cached or saved meanwhile
            if (!columnCache.putPreloaded(pos, tag.orElse(null), fence, System.currentTimeMillis())) return;

            if (!tag.isPresent()) {
                if (preloadFailures != null) preloadFailures.onColumnPreloadFailed(pos);
            }
        });
    }

    @Override
    public void preloadCube(CubePos pos, CubeInitLevel wanted) {
        if (cubeCache.contains(pos)) return;
        long fence = cubeCache.fence();

        TaskPool.submit(cubeLoadExecutor, pos, tag -> {
            // read before handing the tag over: once cached, the server thread may take and change it
            CubeInitLevel actual = !tag.isPresent() ? CubeInitLevel.None : IONbtReader.getCubeInitLevel(tag.get());

            // something newer (e.g. a save) was cached or saved meanwhile
            if (!cubeCache.putPreloaded(pos, tag.orElse(null), fence, System.currentTimeMillis())) return;

            if (actual.ordinal() < wanted.ordinal()) {
                if (preloadFailures != null) {
                    preloadFailures.onCubePreloadFailed(pos, CubeInitLevel.None, wanted);
                }
            }
        });
    }

    private static ChunkPosition toSection(CubePos pos) {
        return new ChunkPosition(pos.getX(), pos.getY(), pos.getZ());
    }
}
