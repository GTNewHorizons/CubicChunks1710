package com.cardinalstar.cubicchunks.server.chunkio;

import java.io.IOException;
import java.nio.ByteBuffer;

import javax.annotation.Nullable;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.network.CCPacketBuffer;
import com.cardinalstar.cubicchunks.util.Coords;
import com.cardinalstar.cubicchunks.world.cube.Cube;
import com.falsepattern.chunk.internal.DataRegistryImpl;

import io.netty.buffer.Unpooled;

/**
 * Encodes and decodes the part of a cube that the server sends to clients. The data is the cube's biomes, followed by
 * ChunkAPI's packet data of the cube's blocks and light. An empty cube doesn't have the ChunkAPI part. The packet is
 * compressed with zstd.
 */
public final class CubeClientData {

    private static final byte[] EMPTY = new byte[0];
    private static final byte[] NO_BIOMES = new byte[1];

    private static final ThreadLocal<byte[]> SECTION_BUFFER = new ThreadLocal<>();

    private CubeClientData() {}

    /** Encodes a cube's client data; no bytes for an empty cube without biomes. */
    public static byte[] encode(Cube cube) throws IOException {
        CCPacketBuffer raw = new CCPacketBuffer(Unpooled.buffer());
        cube.writeBiomeArray(raw);

        if (cube.isEmpty()) {
            if (raw.readableBytes() == NO_BIOMES.length) return EMPTY;
        } else {
            byte[] section = sectionBuffer();
            int written = DataRegistryImpl.writeToBufferCubic(cube.getColumn(), cube.getStorage(), section);
            raw.writeBytes(section, 0, written);
        }

        ByteBuffer compressed = ZstdCodec.compress(raw.nioBuffer());
        byte[] bytes = new byte[compressed.remaining()];
        compressed.get(bytes);
        return bytes;
    }

    private static byte[] sectionBuffer() {
        byte[] buffer = SECTION_BUFFER.get();
        if (buffer == null || buffer.length < DataRegistryImpl.maxPacketSizeCubic()) {
            buffer = new byte[DataRegistryImpl.maxPacketSizeCubic()];
            SECTION_BUFFER.set(buffer);
        }
        return buffer;
    }

    /** Decompresses what {@link #encode} wrote; {@code null} for an empty cube without biomes. */
    @Nullable
    public static byte[] decode(byte[] bytes) throws IOException {
        if (bytes.length == 0) return null;
        return ZstdCodec.decompress(ByteBuffer.wrap(bytes), ZstdCodec.MAX_RECORD_BYTES);
    }

    /** Applies decoded client data to a client cube; {@code null} makes it an empty cube. */
    public static void apply(Cube cube, @Nullable byte[] clientData) {
        CCPacketBuffer raw = new CCPacketBuffer(Unpooled.wrappedBuffer(clientData == null ? NO_BIOMES : clientData));
        cube.readBiomeArray(raw);

        if (!raw.isReadable()) {
            cube.setStorageFromSave(null);
            return;
        }
        byte[] section = new byte[raw.readableBytes()];
        raw.readBytes(section);

        ExtendedBlockStorage ebs = new ExtendedBlockStorage(
            Coords.cubeToMinBlock(cube.getY()),
            !cube.getWorld().provider.hasNoSky);
        DataRegistryImpl.readFromBufferCubic(cube.getColumn(), ebs, section);
        cube.setStorageFromSave(ebs);
    }
}
