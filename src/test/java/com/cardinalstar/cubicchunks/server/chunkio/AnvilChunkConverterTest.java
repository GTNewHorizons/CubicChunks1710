package com.cardinalstar.cubicchunks.server.chunkio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants.NBT;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AnvilChunkConverterTest {

    @ParameterizedTest
    @CsvSource({ "false, false, Generated", "false, true, Generated", "true, false, Populated", "true, true, Lit" })
    void everyCubeHasAState(boolean populated, boolean lit, CubeInitLevel expected) throws IOException {
        NBTTagCompound level = new NBTTagCompound();
        level.setBoolean("TerrainPopulated", populated);
        level.setBoolean("LightPopulated", lit);
        level.setTag("Sections", new NBTTagList());
        NBTTagCompound chunkTag = new NBTTagCompound();
        chunkTag.setTag("Level", level);

        AnvilChunkConverter converter = new AnvilChunkConverter();
        converter.convertChunk(-3, 5, chunkTag);
        level.removeTag("TerrainPopulated");
        converter.convertChunk(-3, 5, chunkTag);

        NBTTagList sections = level.getTagList("Sections", NBT.TAG_COMPOUND);
        assertEquals(16, sections.tagCount());
        for (int i = 0; i < sections.tagCount(); i++) {
            assertEquals(expected, IONbtReader.getCubeInitLevel(sections.getCompoundTagAt(i)));
        }
    }
}
