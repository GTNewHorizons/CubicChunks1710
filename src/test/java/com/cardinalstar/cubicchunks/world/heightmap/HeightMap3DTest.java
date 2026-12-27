package com.cardinalstar.cubicchunks.world.heightmap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.network.CCPacketBuffer;

import io.netty.buffer.Unpooled;

class HeightMap3DTest {

    private static final int[] BOUNDARY_Y = { CubicChunks.MIN_SUPPORTED_BLOCK_Y, -1, 0, 255, 256,
        CubicChunks.MAX_SUPPORTED_BLOCK_Y };

    @Test
    void heightsAreReplacedOnlyWhenATopBlockChanges() {
        Random random = new Random(1);
        HeightMap3D heightMap = new HeightMap3D(new int[256], 256);
        for (int step = 0; step < 5_000; step++) {
            int[] before = heightMap.getHeights();
            int[] expectedBefore = before.clone();
            change(heightMap, random);

            int[] expected = new int[256];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = heightMap.getTopBlockY(i & 15, i >> 4) + 1;
            }
            assertArrayEquals(expected, heightMap.getHeights());
            assertArrayEquals(expectedBefore, before);
            assertEquals(Arrays.equals(expectedBefore, expected), before == heightMap.getHeights());
        }
    }

    private static void change(HeightMap3D heightMap, Random random) {
        int x = random.nextInt(16);
        int z = random.nextInt(16);
        int y = random.nextInt(4) == 0 ? BOUNDARY_Y[random.nextInt(BOUNDARY_Y.length)] : random.nextInt(64) - 32;
        CCPacketBuffer buffer = new CCPacketBuffer(Unpooled.buffer());
        switch (random.nextInt(4)) {
            case 0:
                heightMap.setOccluded(x, y, z, random.nextBoolean());
                break;
            case 1:
                heightMap.setBits(x, z, y, 16, random.nextInt(1 << 16));
                break;
            case 2:
                heightMap.writeData(x, z, buffer);
                heightMap.readData(z, x, buffer);
                break;
            default:
                heightMap.writeCompact(x, z, buffer);
                heightMap.readCompact(z, x, buffer);
        }
    }
}
