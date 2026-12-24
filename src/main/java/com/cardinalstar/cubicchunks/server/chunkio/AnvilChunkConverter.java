package com.cardinalstar.cubicchunks.server.chunkio;

import java.io.IOException;

import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants.NBT;

import com.armisael.palettized.api.ChunkConverter;
import com.armisael.palettized.api.PalettizedSections;
import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.cardinalstar.cubicchunks.world.heightmap.HeightMap3D;
import com.cardinalstar.cubicchunks.world.heightmap.PrecipitationHeightMap;

/**
 * Adds the column data and the cube states to a chunk that was saved without CubicChunks. Palettized saves the
 * states in the chunk's local column.
 */
@ParametersAreNonnullByDefault
public final class AnvilChunkConverter implements ChunkConverter {

    @Override
    public String getName() {
        return CubicChunks.MODID;
    }

    @Override
    public void convertChunk(int chunkX, int chunkZ, NBTTagCompound chunkTag) throws IOException {
        NBTTagCompound level = chunkTag.getCompoundTag("Level");
        // CubicChunks already saved or converted this chunk
        if (level.hasKey("v")) {
            return;
        }
        NBTTagCompound[] cubes = collectCubes(level);
        HeightMap3D opacity = new HeightMap3D(
            new int[Cube.SIZE * Cube.SIZE],
            Coords.cubeToMinBlock(Cube.VANILLA_EBS_COUNT));
        HeightMap3D precipitation = new PrecipitationHeightMap();
        for (int y = 0; y < cubes.length; y++) {
            addHeights(cubes[y], y, opacity, precipitation);
        }

        IONbtWriter.writeColumnPosition(chunkX, chunkZ, level);
        level.setByteArray("HeightMap3D", opacity.getData());
        level.setByteArray("PrecipitationHeightMap3D", precipitation.getData());

        boolean populated = level.getBoolean("TerrainPopulated");
        boolean lit = populated && level.getBoolean("LightPopulated");
        int[] heights = new int[Cube.SIZE * Cube.SIZE];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = opacity.getTopBlockY(i & 0xF, i >> 4) + 1;
        }
        for (int y = 0; y < cubes.length; y++) {
            cubes[y].setByteArray("CubicChunks", IONbtWriter.writeAnvilState(y, populated, lit, heights));
        }
    }

    /** Returns the section tag of each cube by its y. A tag is added to the chunk for each missing section. */
    private static NBTTagCompound[] collectCubes(NBTTagCompound level) {
        NBTTagCompound[] cubes = new NBTTagCompound[Cube.VANILLA_EBS_COUNT];
        NBTTagList sections = level.getTagList("Sections", NBT.TAG_COMPOUND);
        for (int i = 0; i < sections.tagCount(); i++) {
            NBTTagCompound section = sections.getCompoundTagAt(i);
            cubes[section.getByte("Y")] = section;
        }
        for (int y = 0; y < cubes.length; y++) {
            if (cubes[y] == null) {
                cubes[y] = new NBTTagCompound();
                cubes[y].setByte("Y", (byte) y);
                sections.appendTag(cubes[y]);
            }
        }
        return cubes;
    }

    private static void addHeights(NBTTagCompound section, int cubeY, HeightMap3D opacity, HeightMap3D precipitation)
        throws IOException {
        int[] blockIds = PalettizedSections.readBlockIds(section);
        if (blockIds == null) {
            return;
        }

        // bit y of each block column z << 4 | x
        int[] opaque = new int[Cube.SIZE * Cube.SIZE];
        int[] stopsPrecipitation = new int[Cube.SIZE * Cube.SIZE];
        for (int i = 0; i < blockIds.length; i++) {
            Block block = Block.getBlockById(blockIds[i]);
            int bit = 1 << (i >> 8);
            if (block.getLightOpacity() > 0) {
                opaque[i & 0xFF] |= bit;
            }
            if (PrecipitationHeightMap.blocksPrecipitation(block)) {
                stopsPrecipitation[i & 0xFF] |= bit;
            }
        }

        int minY = Coords.cubeToMinBlock(cubeY);
        for (int i = 0; i < opaque.length; i++) {
            opacity.setBits(i & 0xF, i >> 4, minY, Cube.SIZE, opaque[i]);
            precipitation.setBits(i & 0xF, i >> 4, minY, Cube.SIZE, stopsPrecipitation[i]);
        }
    }
}
