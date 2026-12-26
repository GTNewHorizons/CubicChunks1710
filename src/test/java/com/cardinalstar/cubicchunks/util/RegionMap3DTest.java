package com.cardinalstar.cubicchunks.util;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import net.minecraft.world.ChunkCoordIntPair;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class RegionMap3DTest {

    @Test
    public void matchesHashMap() {
        XSTR rng = new XSTR(5);

        RegionMap3D<CubePos, ChunkCoordIntPair> map = new RegionMap3D<>();
        Map<CubePos, CubePos> reference = new HashMap<>();
        Map<ChunkCoordIntPair, ChunkCoordIntPair> columnReference = new HashMap<>();

        for (int i = 0; i < 400_000; i++) {
            // Small range so regions and slabs are created, emptied and recreated often, including across negative
            // coords. Cube and column operations are interleaved so slabs are shared with live regions.
            int x = rng.nextInt(80) - 40;
            int y = rng.nextInt(80) - 40;
            int z = rng.nextInt(80) - 40;
            CubePos pos = new CubePos(x, y, z);
            ChunkCoordIntPair column = new ChunkCoordIntPair(x, z);

            switch (rng.nextInt(6)) {
                case 0 -> Assertions.assertEquals(reference.put(pos, pos), map.put(x, y, z, pos));
                case 1 -> Assertions.assertEquals(reference.remove(pos), map.remove(x, y, z));
                case 2 -> Assertions.assertEquals(reference.get(pos), map.get(x, y, z));
                case 3 -> Assertions.assertEquals(columnReference.put(column, column), map.putColumn(x, z, column));
                case 4 -> Assertions.assertEquals(columnReference.remove(column), map.removeColumn(x, z));
                default -> Assertions.assertEquals(columnReference.get(column), map.getColumn(x, z));
            }

            Assertions.assertEquals(reference.size(), map.getCubeCount());
            Assertions.assertEquals(columnReference.size(), map.getColumnCount());
        }

        for (int x = -40; x < 40; x++) {
            for (int z = -40; z < 40; z++) {
                Assertions.assertEquals(columnReference.get(new ChunkCoordIntPair(x, z)), map.getColumn(x, z));

                for (int y = -40; y < 40; y++) {
                    Assertions.assertEquals(reference.get(new CubePos(x, y, z)), map.get(x, y, z));
                }
            }
        }

        Set<CubePos> iterated = new HashSet<>();

        for (CubePos pos : map) {
            Assertions.assertTrue(iterated.add(pos));
        }

        Assertions.assertEquals(reference.keySet(), iterated);

        Set<ChunkCoordIntPair> iteratedColumns = new HashSet<>();

        for (ChunkCoordIntPair column : map.columns()) {
            Assertions.assertTrue(iteratedColumns.add(column));
        }

        Assertions.assertEquals(columnReference.keySet(), iteratedColumns);
    }

    @Test
    public void regionsCanBeRemovedAndRecreated() {
        RegionMap3D<String, String> map = new RegionMap3D<>();

        map.put(15, 0, 0, "a");
        map.put(16, 0, 0, "b");
        map.put(32, 0, 0, "c");

        // Remove the middle region, then walk across it from both sides and recreate it
        map.remove(16, 0, 0);

        Assertions.assertEquals("a", map.get(15, 0, 0));
        Assertions.assertNull(map.get(16, 0, 0));
        Assertions.assertEquals("c", map.get(32, 0, 0));
        Assertions.assertNull(map.get(17, 0, 0));
        Assertions.assertNull(map.get(0, 0, 0));

        map.put(20, 0, 0, "d");

        Assertions.assertEquals("a", map.get(15, 0, 0));
        Assertions.assertEquals("d", map.get(20, 0, 0));
        Assertions.assertEquals("c", map.get(32, 0, 0));
        Assertions.assertEquals("d", map.get(20, 0, 0));
        Assertions.assertEquals("a", map.get(15, 0, 0));
    }

    @Test
    public void columnsOutliveAndPrecedeCubes() {
        RegionMap3D<String, String> map = new RegionMap3D<>();

        // A column with no cubes
        map.putColumn(3, 3, "col");
        Assertions.assertEquals("col", map.getColumn(3, 3));

        // Cubes in two stacked regions share the slab, so the column is visible through either
        map.put(3, 0, 3, "low");
        map.put(3, 40, 3, "high");
        Assertions.assertEquals("low", map.get(3, 0, 3));
        Assertions.assertEquals("col", map.getColumn(3, 3));
        Assertions.assertEquals("high", map.get(3, 40, 3));
        Assertions.assertEquals("col", map.getColumn(3, 3));

        // Removing the column while regions still reference the slab, then re-adding it, must not leave a stale slab
        map.removeColumn(3, 3);
        Assertions.assertNull(map.getColumn(3, 3));
        map.putColumn(3, 3, "col2");
        map.get(3, 0, 3);
        Assertions.assertEquals("col2", map.getColumn(3, 3));

        // Removing every cube keeps the column
        map.remove(3, 0, 3);
        map.remove(3, 40, 3);
        Assertions.assertEquals(0, map.getCubeCount());
        Assertions.assertEquals("col2", map.getColumn(3, 3));

        // Removing the column empties the slab; a new region afterwards gets a fresh one
        map.removeColumn(3, 3);
        Assertions.assertEquals(0, map.getColumnCount());
        map.put(3, 0, 3, "again");
        Assertions.assertNull(map.getColumn(3, 3));
        map.putColumn(3, 3, "col3");
        Assertions.assertEquals("again", map.get(3, 0, 3));
        Assertions.assertEquals("col3", map.getColumn(3, 3));
    }
}
