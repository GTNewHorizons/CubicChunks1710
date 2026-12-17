package com.cardinalstar.cubicchunks.api;

import static com.cardinalstar.cubicchunks.util.Coords.blockToCube;
import static com.cardinalstar.cubicchunks.util.Coords.blockToLocal;

import java.util.Collection;
import java.util.Iterator;

import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import com.cardinalstar.cubicchunks.world.ICubicWorld;
import com.cardinalstar.cubicchunks.world.api.ICubeProviderServer;
import com.cardinalstar.cubicchunks.world.api.ICubeProviderServer.Requirement;
import com.cardinalstar.cubicchunks.world.column.EmptyEBS;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.cardinalstar.cubicchunks.world.cube.ICubeProvider;
import com.google.common.collect.AbstractIterator;

@SuppressWarnings("unused")
public final class CCAPI {

    private CCAPI() {}

    public static ExtendedBlockStorage getBlockStorage(Chunk chunk, int yLevel) {
        ICube cube = ((IColumn) chunk).getCube(yLevel);

        if (cube == null) return new EmptyEBS(yLevel);

        return cube.getStorage();
    }

    /// Gets a loaded cube. Does not load or generate the cube. Will return null if the cube is not loaded.
    @Nullable
    public static ICube getLoadedCube(World world, int cubeX, int cubeY, int cubeZ) {
        return ((ICubicWorld) world).getCubeCache()
            .getLoadedCube(cubeX, cubeY, cubeZ);
    }

    /// Gets a cube. Does terrain generation if the cube is not in memory and could not be loaded from disk.
    public static ICube getCube(World world, int cubeX, int cubeY, int cubeZ) {
        return ((ICubicWorld) world).getCubeFromCubeCoords(cubeX, cubeY, cubeZ);
    }

    /// Gets a cube. The returned cube's status will match the given [Requirement].
    public static ICube getCube(World world, int cubeX, int cubeY, int cubeZ, Requirement effort) {
        return ((ICubeProviderServer) ((ICubicWorld) world).getCubeCache()).getCube(cubeX, cubeY, cubeZ, effort);
    }

    /// Gets all loaded cubes in a column.
    public static Collection<Cube> getLoadedCubes(Chunk chunk) {
        // noinspection unchecked
        return (Collection<Cube>) ((IColumn) chunk).getLoadedCubes();
    }

    /// Gets all loaded block storages in a column.
    public static Iterable<ExtendedBlockStorage> getLoadedBlockStorages(Chunk chunk) {
        return () -> new AbstractIterator<>() {

            private final Iterator<? extends Cube> iter = ((IColumn) chunk).getLoadedCubes()
                .iterator();

            @Override
            protected ExtendedBlockStorage computeNext() {
                while (iter.hasNext()) {
                    Cube cube = iter.next();

                    if (cube == null) continue;

                    ExtendedBlockStorage ebs = cube.getStorage();

                    if (ebs == null) continue;

                    return ebs;
                }

                endOfData();
                return null;
            }
        };
    }

    /// Gets the biome at a block, including 3D biomes. Like [World#getBiomeGenForCoords(int, int)], this never loads or
    /// generates anything:
    ///
    /// 1. If the cube is in memory, its biome is authoritative. Positions without a 3D biome use the column's biome.
    /// 2. Otherwise, on the server, the world generator's
    /// [com.cardinalstar.cubicchunks.api.worldgen.IWorldGenerator#predictBiome3D(int, int, int)] is used.
    /// 3. Otherwise the 2D biome is used, from the column if it is loaded or from the biome generator if not.
    ///
    /// Worlds without a cubic chunk provider, such as mods' fake worlds, only have 2D biomes and use
    /// [World#getBiomeGenForCoords(int, int)].
    ///
    /// Assumption: called on the world's own thread, since the cube cache is not thread-safe.
    @NotNull
    public static BiomeGenBase getBiome3D(World world, int x, int y, int z) {
        if (!(world.getChunkProvider() instanceof ICubeProvider cubeCache)) return world.getBiomeGenForCoords(x, z);

        ICube cube = cubeCache.getLoadedCube(blockToCube(x), blockToCube(y), blockToCube(z));

        if (cube != null) return cube.getBiome(blockToLocal(x), blockToLocal(y), blockToLocal(z));

        if (cubeCache instanceof ICubeProviderServer server) {
            BiomeGenBase predicted = server.getWorldGenerator()
                .predictBiome3D(x, y, z);

            if (predicted != null) return predicted;
        }

        // The body skips WorldProvider.getBiomeGenForCoords, matching the column lookup in Cube.getBiome
        return world.getBiomeGenForCoordsBody(x, z);
    }
}
