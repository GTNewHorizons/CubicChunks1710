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
package com.cardinalstar.cubicchunks.server.chunkio;

import static net.minecraftforge.common.MinecraftForge.EVENT_BUS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.event.world.ChunkDataEvent;

import org.apache.logging.log4j.Level;

import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.api.IColumn;
import com.cardinalstar.cubicchunks.api.IHeightMap;
import com.cardinalstar.cubicchunks.api.event.CubeEvent.DataSave;
import com.cardinalstar.cubicchunks.lighting.LightingManager;
import com.cardinalstar.cubicchunks.mixin.api.ICubicWorldInternal;
import com.cardinalstar.cubicchunks.network.CCPacketBuffer;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.world.core.IColumnInternal;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.cardinalstar.cubicchunks.world.heightmap.HeightMap3D;
import com.falsepattern.chunk.internal.DataRegistryImpl;

import cpw.mods.fml.common.FMLLog;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

@ParametersAreNonnullByDefault
class IONbtWriter {

    static NBTTagCompound write(Chunk column) {
        NBTTagCompound columnNbt = new NBTTagCompound();

        NBTTagCompound level = new NBTTagCompound();
        columnNbt.setTag("Level", level);

        writeBaseColumn(column, level);
        writeOpacityIndex(column, level);
        writePrecipitationIndex(column, level);

        DataRegistryImpl.writeChunkToNBT(column, level);

        EVENT_BUS.post(new ChunkDataEvent.Save(column, columnNbt));

        return columnNbt;
    }

    /** Builds the cube's tag in the section layout that {@code PalettizedChunks.writeSections} stores. */
    static NBTTagCompound write(final Cube cube) {
        NBTTagCompound cubeNbt = new NBTTagCompound();
        if (cube.getStorage() != null) {
            DataRegistryImpl.writeSubChunkToNBT(cube.getColumn(), cube.getStorage(), cubeNbt);
        }
        writeEntities(cube, cubeNbt);
        writeTileEntities(cube, cubeNbt);
        writeScheduledTicks(cube, cubeNbt);

        cubeNbt.setByteArray("CubicChunks", writeState(cube));

        EVENT_BUS.post(new DataSave(cube.getWorld(), cube, cubeNbt));

        return cubeNbt;
    }

    private static void writeBaseColumn(Chunk column, NBTTagCompound nbt) {
        writeColumnPosition(column.xPosition, column.zPosition, nbt);

        // column properties
        nbt.setLong("InhabitedTime", column.inhabitedTime);
    }

    static void writeColumnPosition(int columnX, int columnZ, NBTTagCompound nbt) {
        nbt.setInteger("x", columnX);
        nbt.setInteger("z", columnZ);
        nbt.setByte("v", (byte) 1);
    }

    private static void writeOpacityIndex(Chunk column, NBTTagCompound nbt) {// light index
        IHeightMap hmap = ((IColumn) column).getOpacityIndex();
        nbt.setByteArray("HeightMap3D", ((HeightMap3D) hmap).getData());
    }

    private static void writePrecipitationIndex(Chunk column, NBTTagCompound nbt) {
        nbt.setByteArray(
            "PrecipitationHeightMap3D",
            ((IColumnInternal) column).getPrecipitationIndex()
                .getData());
    }

    private static byte[] writeState(Cube cube) {
        ByteBuf buffer = PooledByteBufAllocator.DEFAULT.buffer();
        try {
            CCPacketBuffer out = new CCPacketBuffer(buffer);
            out.writeShort(cube.getPopulationStatus());
            out.writeBoolean(cube.isInitialLightingDone());
            out.writeBoolean(cube.isInHeightMap());
            ((ICubicWorldInternal) cube.getWorld()).getLightingManager()
                .writeLightData(cube, out);
            cube.writeBiomeArray(out);

            byte[] state = new byte[buffer.writerIndex()];
            buffer.readBytes(state);
            return state;
        } finally {
            buffer.release();
        }
    }

    /**
     * Returns the bytes of {@link #writeState} for a cube of an Anvil chunk.
     *
     * @param heights the top block Y + 1 of each block column {@code z << 4 | x}
     */
    static byte[] writeAnvilState(int cubeY, boolean populated, boolean lit, int[] heights) {
        ByteBuf buffer = Unpooled.buffer();
        CCPacketBuffer out = new CCPacketBuffer(buffer);
        out.writeShort(populated ? Cube.POP_ALL : 0);
        out.writeBoolean(lit);
        out.writeBoolean(true); // in the height map
        LightingManager.writeLightData(cubeY, heights, new LightingManager.CubeLightData(), out);
        out.writeBoolean(false); // no 3D biomes
        return Arrays.copyOf(buffer.array(), buffer.writerIndex());
    }

    private static void writeEntities(Cube cube, NBTTagCompound cubeNbt) {// entities
        cube.hasEntities = false;
        NBTTagList entityTagList = new NBTTagList();
        NBTTagCompound entityCompound;
        for (Entity entity : cube.getEntityContainer()) {
            entityCompound = new NBTTagCompound();

            try {
                if (entity.writeToNBTOptional(entityCompound)) {
                    cube.hasEntities = true;
                    entityTagList.appendTag(entityCompound);

                    int cubeX = Coords.getCubeXForEntity(entity);
                    int cubeY = Coords.getCubeYForEntity(entity);
                    int cubeZ = Coords.getCubeZForEntity(entity);
                    if (cubeX != cube.getX() || cubeY != cube.getY() || cubeZ != cube.getZ()) {
                        CubicChunks.LOGGER.warn(
                            String.format(
                                "Saved entity %s in cube (%d,%d,%d) to cube (%d,%d,%d)! Entity thinks its in (%d,%d,%d)",
                                entity.getClass()
                                    .getName(),
                                cubeX,
                                cubeY,
                                cubeZ,
                                cube.getX(),
                                cube.getY(),
                                cube.getZ(),
                                entity.chunkCoordX,
                                entity.chunkCoordY,
                                entity.chunkCoordZ));
                    }
                }
            } catch (Exception e) {
                FMLLog.log(
                    Level.ERROR,
                    e,
                    "An Entity type %s has thrown an exception trying to write state. It will not persist. Report this to the mod author",
                    entity.getClass()
                        .getName());
            }
        }
        cubeNbt.setTag("Entities", entityTagList);
    }

    private static void writeTileEntities(Cube cube, NBTTagCompound cubeNbt) {// tile entities
        NBTTagList nbtTileEntities = new NBTTagList();
        cubeNbt.setTag("TileEntities", nbtTileEntities);
        for (TileEntity blockEntity : cube.getTileEntityMap()
            .values()) {
            NBTTagCompound nbtTileEntity = new NBTTagCompound();
            // Like Forge's AnvilChunkLoader: skip a broken tile instead of failing the whole cube save
            try {
                blockEntity.writeToNBT(nbtTileEntity);
                nbtTileEntities.appendTag(nbtTileEntity);
            } catch (Exception e) {
                FMLLog.log(
                    Level.ERROR,
                    e,
                    "A TileEntity type %s has thrown an exception trying to write state. It will not persist. Report this to the mod author",
                    blockEntity.getClass()
                        .getName());
            }
        }
    }

    private static void writeScheduledTicks(Cube cube, NBTTagCompound cubeNbt) {// scheduled block ticks
        Iterable<NextTickListEntry> scheduledTicks = getScheduledTicks(cube);
        long time = cube.getWorld()
            .getTotalWorldTime();

        NBTTagList nbtTicks = new NBTTagList();
        cubeNbt.setTag("TileTicks", nbtTicks);
        for (NextTickListEntry scheduledTick : scheduledTicks) {
            NBTTagCompound nbtScheduledTick = new NBTTagCompound();
            nbtScheduledTick.setInteger("i", Block.getIdFromBlock(scheduledTick.func_151351_a()));
            nbtScheduledTick.setInteger("x", scheduledTick.xCoord);
            nbtScheduledTick.setInteger("y", scheduledTick.yCoord);
            nbtScheduledTick.setInteger("z", scheduledTick.zCoord);
            nbtScheduledTick.setInteger("t", (int) (scheduledTick.scheduledTime - time));
            nbtScheduledTick.setInteger("p", scheduledTick.priority);
            nbtTicks.appendTag(nbtScheduledTick);
        }
    }

    private static List<NextTickListEntry> getScheduledTicks(Cube cube) {
        ArrayList<NextTickListEntry> out = new ArrayList<>();

        // make sure this is a server, otherwise don't save these, writing to client cache
        if (!(cube.getWorld() instanceof WorldServer)) {
            return out;
        }
        WorldServer worldServer = cube.getWorld();

        ObjectOpenHashSet<NextTickListEntry> ticks = ((ICubicWorldInternal.Server) worldServer).getScheduledTicks()
            .getForCube(cube.getCoords());
        if (ticks != null) {
            out.addAll(ticks);
        }

        return out;
    }
}
