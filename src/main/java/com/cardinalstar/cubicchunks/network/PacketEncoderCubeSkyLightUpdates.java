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

import java.util.Arrays;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.client.CubeProviderClient;
import com.cardinalstar.cubicchunks.util.CubePos;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.github.bsideup.jabel.Desugar;

// this class exists only for network compatibility with older servers
@ParametersAreNonnullByDefault
public class PacketEncoderCubeSkyLightUpdates
    extends CCPacketEncoder<PacketEncoderCubeSkyLightUpdates.PacketCubeSkyLightUpdates> {

    @Desugar
    public record PacketCubeSkyLightUpdates(CubePos pos, @Nullable byte[] data)
        implements CCPacket {

        @Override
        public byte getPacketID() {
            return CCPacketEntry.CubeSkyLightUpdates.id;
        }
    }

    public PacketEncoderCubeSkyLightUpdates() {}

    public static PacketCubeSkyLightUpdates createPacket(Cube cube) {
        if (cube.getStorage() == null) {
            // no light
            return new PacketCubeSkyLightUpdates(cube.getCoords(), null);
        }

        return new PacketCubeSkyLightUpdates(cube.getCoords(), cube.getStorage().getSkylightArray().data.clone());
    }

    @Override
    public byte getPacketID() {
        return CCPacketEntry.CubeSkyLightUpdates.id;
    }

    @Override
    public void writePacket(CCPacketBuffer buffer, PacketCubeSkyLightUpdates packet) {
        buffer.writeCubePos(packet.pos);

        if (packet.data == null) {
            buffer.writeBoolean(false);
        } else {
            buffer.writeBoolean(true);
            buffer.writeByteArray(packet.data);
        }
    }

    @Override
    public PacketCubeSkyLightUpdates readPacket(CCPacketBuffer buffer) {
        CubePos pos = buffer.readCubePos();

        boolean hasData = buffer.readBoolean();

        byte[] data = hasData ? buffer.readByteArray() : null;

        return new PacketCubeSkyLightUpdates(pos, data);
    }

    @Override
    public void process(World world, PacketCubeSkyLightUpdates packet) {
        WorldClient worldClient = (WorldClient) world;
        CubeProviderClient cubeCache = (CubeProviderClient) worldClient.getChunkProvider();

        // get the cube
        Cube cube = cubeCache.getCube(packet.pos);

        if (packet.data == null) {
            var storage = cube.getStorage();

            if (storage != null) {
                Arrays.fill(storage.getSkylightArray().data, (byte) 0);
            }

            return;
        }

        ExtendedBlockStorage storage = cube.getOrCreateStorage();

        System.arraycopy(packet.data, 0, storage.getSkylightArray().data, 0, 2048);

        cube.markForRenderUpdate();
    }
}
