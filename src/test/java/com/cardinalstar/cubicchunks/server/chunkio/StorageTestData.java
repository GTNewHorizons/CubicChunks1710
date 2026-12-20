package com.cardinalstar.cubicchunks.server.chunkio;

import java.util.Random;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import com.cardinalstar.cubicchunks.util.CubePos;

/** Cube NBT for the storage tests. */
final class StorageTestData {

    private StorageTestData() {}

    /** A cube with one section of {@code states} random block states, light, an entity list and a tile entity. */
    static NBTTagCompound cube(CubePos pos, long seed, int states) {
        Random random = new Random(seed);
        int[] palette = new int[states];
        for (int i = 0; i < states; i++) palette[i] = random.nextInt(4096) | random.nextInt(16) << 12;
        byte[] blocks = new byte[4096], add = new byte[2048], data = new byte[2048];
        for (int i = 0; i < 4096; i++) {
            int state = palette[random.nextInt(states)], shift = (i & 1) << 2;
            blocks[i] = (byte) state;
            add[i >> 1] |= (byte) ((state >> 8 & 15) << shift);
            data[i >> 1] |= (byte) ((state >> 12 & 15) << shift);
        }
        byte[] sky = new byte[2048];
        random.nextBytes(sky);
        NBTTagCompound section = new NBTTagCompound();
        section.setByte("Y", (byte) 0);
        section.setByteArray("Blocks", blocks);
        section.setByteArray("Add", add);
        section.setByteArray("Data", data);
        section.setByteArray("BlockLight", new byte[2048]);
        section.setByteArray("SkyLight", sky);
        NBTTagList sections = new NBTTagList();
        sections.appendTag(section);
        NBTTagCompound tile = new NBTTagCompound();
        tile.setString("id", "Chest");
        tile.setInteger("x", pos.getMinBlockX());
        NBTTagList tiles = new NBTTagList();
        tiles.appendTag(tile);
        NBTTagCompound level = position(pos);
        level.setTag("Sections", sections);
        level.setTag("Entities", new NBTTagList());
        level.setTag("TileEntities", tiles);
        level.setByteArray("Biomes", new byte[] { 1, (byte) seed });
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", level);
        root.setString("mod:custom", "kept " + seed);
        return root;
    }

    static NBTTagCompound cube(CubePos pos, long seed) {
        return cube(pos, seed, 6);
    }

    private static NBTTagCompound position(CubePos pos) {
        NBTTagCompound level = new NBTTagCompound();
        level.setInteger("x", pos.getX());
        level.setInteger("y", pos.getY());
        level.setInteger("z", pos.getZ());
        level.setByte("v", (byte) 1);
        return level;
    }
}
