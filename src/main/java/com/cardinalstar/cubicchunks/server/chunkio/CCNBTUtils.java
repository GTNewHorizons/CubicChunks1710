package com.cardinalstar.cubicchunks.server.chunkio;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagString;
import net.minecraftforge.common.util.Constants.NBT;

import com.cardinalstar.cubicchunks.mixin.early.common.AccessorNBTTagCompound;
import com.cardinalstar.cubicchunks.mixin.early.common.AccessorNBTTagList;

public class CCNBTUtils {

    static int getTagSizeEstimate(NBTBase tag) {
        // Standalone storage tools run without Minecraft's mixin accessors.
        if (tag instanceof NBTTagCompound && !(tag instanceof AccessorNBTTagCompound)) return 512;
        switch (tag.getId()) {
            case NBT.TAG_BYTE -> {
                return 2;
            }
            case NBT.TAG_SHORT -> {
                return 3;
            }
            case NBT.TAG_INT, NBT.TAG_FLOAT -> {
                return 5;
            }
            case NBT.TAG_LONG, NBT.TAG_DOUBLE -> {
                return 9;
            }
            case NBT.TAG_BYTE_ARRAY -> {
                return 5 + ((NBTTagByteArray) tag).func_150292_c().length;
            }
            case NBT.TAG_INT_ARRAY -> {
                return 5 + ((NBTTagIntArray) tag).func_150302_c().length * 4;
            }
            case NBT.TAG_STRING -> {
                return 1 + ((NBTTagString) tag).func_150285_a_()
                    .length() * 2;
            }
            case NBT.TAG_LIST -> {
                var list = ((AccessorNBTTagList) tag).getTagList();

                int len = list.size();

                int size = 5;

                // noinspection ForLoopReplaceableByForEach
                for (int i = 0; i < len; i++) {
                    size += getTagSizeEstimate(list.get(i));
                }

                return size;
            }
            case NBT.TAG_COMPOUND -> {
                var map = ((AccessorNBTTagCompound) tag).getTagMap();

                int size = 5;

                for (var e : map.entrySet()) {
                    size += e.getKey()
                        .length() * 2;
                    size += getTagSizeEstimate(e.getValue());
                }

                return size;
            }
            default -> {
                return 1;
            }
        }
    }
}
