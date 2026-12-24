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
package com.cardinalstar.cubicchunks.network;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.server.chunkio.CubeClientData;
import com.cardinalstar.cubicchunks.util.Mods;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.falsepattern.chunk.internal.DataRegistryImpl;

/**
 * What other mods' ChunkAPI {@code CubicPacketDataManager}s send with a cube. {@link CubeClientData} already carries
 * the data of the managers in {@link #isInClientData}, so theirs is left out.
 */
@ParametersAreNonnullByDefault
final class CubicManagerData {

    private static final byte[] EMPTY = new byte[0];

    /** Whether a manager is registered whose data has to be sent; null until the first cube was written. */
    @Nullable
    private static Boolean hasOtherManagers;

    private CubicManagerData() {}

    /** The managers' data for a server cube; no bytes if no manager has any. */
    static byte[] write(Cube cube) {
        ExtendedBlockStorage storage = cube.getStorage();
        if (!Mods.ChunkAPI.isModLoaded() || storage == null || cube.isEmpty()) return EMPTY;
        if (Boolean.FALSE.equals(hasOtherManagers)) return EMPTY;

        byte[] all = WorldEncoder.getBuffer(DataRegistryImpl.maxPacketSizeCubic());
        int length = DataRegistryImpl.writeToBufferCubic(cube.getColumn(), storage, all);
        // managers can't be registered or disabled anymore once there is a world
        if (hasOtherManagers == null) hasOtherManagers = hasOtherManagers(all, length);
        return withoutClientData(all, length);
    }

    /** Hands a client cube's managers the data {@link #write} returned on the server. */
    static void read(Cube cube, byte[] data) {
        ExtendedBlockStorage storage = cube.getStorage();
        if (data.length == 0 || storage == null || !Mods.ChunkAPI.isModLoaded()) return;

        try {
            DataRegistryImpl.readFromBufferCubic(cube.getColumn(), storage, data);
        } catch (RuntimeException e) {
            CubicChunks.LOGGER.error("Could not read the ChunkAPI data of the cube at {}", cube.getCoords(), e);
        }
        // a manager may have changed blocks
        storage.removeInvalidBlocks();
    }

    /** The buffer names every manager for cubes, also those without data. */
    static boolean hasOtherManagers(byte[] all, int length) {
        ByteBuffer in = ByteBuffer.wrap(all, 0, length)
            .order(ByteOrder.LITTLE_ENDIAN);
        for (int remaining = in.getInt(); remaining > 0; remaining--) {
            if (!isInClientData(readId(in))) return true;
            int dataLength = in.getInt();
            in.position(in.position() + dataLength);
        }
        return false;
    }

    private static String readId(ByteBuffer in) {
        byte[] id = new byte[in.getInt()];
        in.get(id);
        return new String(id, StandardCharsets.UTF_8);
    }

    private static boolean isInClientData(String managerId) {
        return managerId.startsWith("minecraft:") || managerId.startsWith("endlessids:");
    }

    /**
     * The buffer {@link DataRegistryImpl#writeToBufferCubic} filled, without the managers {@link CubeClientData}
     * covers. It holds the number of managers, then each one's id, data length and data.
     */
    static byte[] withoutClientData(byte[] all, int length) {
        ByteBuffer in = ByteBuffer.wrap(all, 0, length)
            .order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(length)
            .order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0);

        int kept = 0;
        for (int remaining = in.getInt(); remaining > 0; remaining--) {
            int start = in.position();
            String id = readId(in);
            int dataLength = in.getInt();
            int end = in.position() + dataLength;
            in.position(end);

            if (dataLength > 0 && !isInClientData(id)) {
                out.put(all, start, end - start);
                kept++;
            }
        }
        if (kept == 0) return EMPTY;

        out.putInt(0, kept);
        byte[] bytes = new byte[out.position()];
        System.arraycopy(out.array(), 0, bytes, 0, bytes.length);
        return bytes;
    }
}
