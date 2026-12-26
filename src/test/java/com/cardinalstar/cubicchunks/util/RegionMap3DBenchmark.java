package com.cardinalstar.cubicchunks.util;

import java.util.Arrays;
import java.util.Locale;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.cardinalstar.cubicchunks.api.XYZAddressable;
import com.cardinalstar.cubicchunks.api.XYZMap;
import com.cardinalstar.cubicchunks.api.XZMap;

/// Compares cube and column lookups in [XYZMap] and [XZMap] (what CubeLoaderServer used before) against [RegionMap3D].
/// Only runs when the
/// `cc.bench` system property is set, since it takes a while and the numbers are only meaningful on a quiet machine.
///
/// Run with the JUnit init script plus `systemProperty 'cc.bench', 'true'`, once per `cc.bench.impl` index.
public class RegionMap3DBenchmark {

    private static final int RADIUS_XZ = 16;
    private static final int RADIUS_Y = 8;

    private static final int WARMUP_ROUNDS = 5;
    private static final int ROUNDS = 10;

    private static final class Entry implements XYZAddressable, XZAddressable {

        final int x, y, z;
        // Read on every hit, like CubeLoaderServer reading CubeInfo.cube
        int payload = 1;

        Entry(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int getX() {
            return x;
        }

        @Override
        public int getY() {
            return y;
        }

        @Override
        public int getZ() {
            return z;
        }
    }

    private interface Lookup {

        Entry get(int x, int y, int z);

        Entry getColumn(int x, int z);
    }

    private static class HashLookup implements Lookup {

        final XYZMap<Entry> map;
        final XZMap<Entry> columns;

        HashLookup(XYZMap<Entry> map, XZMap<Entry> columns) {
            this.map = map;
            this.columns = columns;
        }

        @Override
        public Entry get(int x, int y, int z) {
            return map.get(x, y, z);
        }

        @Override
        public Entry getColumn(int x, int z) {
            return columns.get(x, z);
        }
    }

    /// The old getLoadedCube: a one-entry cache in front of the hash map
    private static final class LastHitLookup extends HashLookup {

        Entry last;

        LastHitLookup(XYZMap<Entry> map, XZMap<Entry> columns) {
            super(map, columns);
        }

        @Override
        public Entry get(int x, int y, int z) {
            Entry last = this.last;

            if (last != null && last.x == x && last.y == y && last.z == z) return last;

            return this.last = map.get(x, y, z);
        }
    }

    private static final class RegionLookup implements Lookup {

        final RegionMap3D<Entry, Entry> map;

        RegionLookup(RegionMap3D<Entry, Entry> map) {
            this.map = map;
        }

        @Override
        public Entry get(int x, int y, int z) {
            return map.get(x, y, z);
        }

        @Override
        public Entry getColumn(int x, int z) {
            return map.getColumn(x, z);
        }
    }

    private interface Pattern {

        long run(Lookup lookup);
    }

    @Test
    public void benchmark() {
        Assumptions.assumeTrue(Boolean.getBoolean("cc.bench"), "Set -Dcc.bench=true to run");

        XYZMap<Entry> xyzMap = new XYZMap<>();
        XZMap<Entry> xzMap = new XZMap<>();
        RegionMap3D<Entry, Entry> regionMap = new RegionMap3D<>();

        // One player's worth of loaded cubes, offset so it straddles region boundaries
        for (int x = -RADIUS_XZ; x <= RADIUS_XZ; x++) {
            for (int y = -RADIUS_Y; y <= RADIUS_Y; y++) {
                for (int z = -RADIUS_XZ; z <= RADIUS_XZ; z++) {
                    Entry e = new Entry(x + 5, y + 3, z - 7);
                    xyzMap.put(e);
                    regionMap.put(e.x, e.y, e.z, e);
                }
            }
        }

        for (int x = -RADIUS_XZ; x <= RADIUS_XZ; x++) {
            for (int z = -RADIUS_XZ; z <= RADIUS_XZ; z++) {
                Entry column = new Entry(x + 5, 0, z - 7);
                xzMap.put(column);
                regionMap.putColumn(column.x, column.z, column);
            }
        }

        int[] randomCoords = randomCoords(1 << 20, 1);
        int[] sparseCoords = randomCoords(1 << 20, 2);

        String[] patternNames = { "block sweep", "3x3x3 neighbourhood", "random loaded", "random w/ misses",
            "column sweep", "cube then column", "random column" };
        Pattern[] patterns = { RegionMap3DBenchmark::blockSweep, RegionMap3DBenchmark::neighbourhood,
            l -> random(l, randomCoords), l -> random(l, sparseCoords), RegionMap3DBenchmark::columnSweep,
            RegionMap3DBenchmark::cubeThenColumn, l -> randomColumn(l, randomCoords) };

        String[] lookupNames = { "XYZMap/XZMap", "+ last cube hit", "RegionMap3D" };
        Lookup[] lookups = { new HashLookup(xyzMap, xzMap), new LastHitLookup(xyzMap, xzMap),
            new RegionLookup(regionMap) };

        // Running several implementations in one JVM makes the pattern call sites megamorphic, which penalizes
        // whichever runs later. Pass -Dcc.bench.impl=<index> to measure one implementation per JVM.
        String only = System.getProperty("cc.bench.impl");

        if (only != null) {
            int i = Integer.parseInt(only);
            lookupNames = new String[] { lookupNames[i] };
            lookups = new Lookup[] { lookups[i] };
        }

        StringBuilder report = new StringBuilder();
        report.append(String.format(Locale.ROOT, "%n%-22s", "ns/lookup"));
        for (String name : lookupNames) report.append(String.format(Locale.ROOT, "%20s", name));
        report.append('\n');

        long sink = 0;

        for (int p = 0; p < patterns.length; p++) {
            report.append(String.format(Locale.ROOT, "%-22s", patternNames[p]));

            for (Lookup lookup : lookups) {
                long ops = 0;

                for (int i = 0; i < WARMUP_ROUNDS; i++) {
                    sink += patterns[p].run(lookup);
                }

                double[] times = new double[ROUNDS];

                for (int i = 0; i < ROUNDS; i++) {
                    long start = System.nanoTime();
                    ops = patterns[p].run(lookup);
                    times[i] = (System.nanoTime() - start) / (double) (ops >>> 32);
                    sink += ops;
                }

                Arrays.sort(times);

                report.append(String.format(Locale.ROOT, "%20.2f", times[ROUNDS / 2]));
            }

            report.append('\n');
        }

        System.out.println(report);
        System.out.println("(sink " + sink + ")");
    }

    // Each pattern returns (lookups << 32) | hits so the JIT can't drop the work. Hits read the entry's payload.

    /// Block-by-block access in a cube-sized column, like World.getBlock during populate or block ticks
    private static long blockSweep(Lookup lookup) {
        long hits = 0, count = 0;

        for (int bx = -64; bx < 64; bx++) {
            for (int bz = -64; bz < 64; bz++) {
                for (int by = -48; by < 48; by++) {
                    Entry e = lookup.get(bx >> 4, by >> 4, bz >> 4);
                    if (e != null) hits += e.payload;
                    count++;
                }
            }
        }

        return (count << 32) | hits;
    }

    /// Every cube fetches its 3x3x3 neighbourhood, like lighting and population
    private static long neighbourhood(Lookup lookup) {
        long hits = 0, count = 0;

        for (int x = -RADIUS_XZ + 6; x <= RADIUS_XZ + 4; x++) {
            for (int z = -RADIUS_XZ - 6; z <= RADIUS_XZ - 8; z++) {
                for (int y = -RADIUS_Y + 4; y <= RADIUS_Y + 2; y++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                Entry e = lookup.get(x + dx, y + dy, z + dz);
                                if (e != null) hits += e.payload;
                                count++;
                            }
                        }
                    }
                }
            }
        }

        return (count << 32) | hits;
    }

    /// Column access for each block position in an area, like heightmap and biome queries
    private static long columnSweep(Lookup lookup) {
        long hits = 0, count = 0;

        for (int bx = -192; bx < 192; bx++) {
            for (int bz = -192; bz < 192; bz++) {
                Entry e = lookup.getColumn(bx >> 4, bz >> 4);
                if (e != null) hits += e.payload;
                count++;
            }
        }

        return (count << 32) | hits;
    }

    /// Fetching a cube and then its column, like Chunk.getEBS during block access and population
    private static long cubeThenColumn(Lookup lookup) {
        long hits = 0, count = 0;

        for (int x = -RADIUS_XZ + 6; x <= RADIUS_XZ + 4; x++) {
            for (int z = -RADIUS_XZ - 6; z <= RADIUS_XZ - 8; z++) {
                for (int y = -RADIUS_Y + 4; y <= RADIUS_Y + 2; y++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            Entry e = lookup.get(x + dx, y, z + dz);
                            if (e != null) hits += e.payload;
                            e = lookup.getColumn(x + dx, z + dz);
                            if (e != null) hits += e.payload;
                            count += 2;
                        }
                    }
                }
            }
        }

        return (count << 32) | hits;
    }

    private static long randomColumn(Lookup lookup, int[] coords) {
        long hits = 0;

        for (int i = 0; i < coords.length; i += 3) {
            Entry e = lookup.getColumn(coords[i], coords[i + 2]);
            if (e != null) hits += e.payload;
        }

        return ((long) (coords.length / 3) << 32) | hits;
    }

    private static long random(Lookup lookup, int[] coords) {
        long hits = 0;

        for (int i = 0; i < coords.length; i += 3) {
            Entry e = lookup.get(coords[i], coords[i + 1], coords[i + 2]);
            if (e != null) hits += e.payload;
        }

        return ((long) (coords.length / 3) << 32) | hits;
    }

    private static int[] randomCoords(int count, int spread) {
        XSTR rng = new XSTR(1234 + spread);
        int[] coords = new int[count * 3];

        for (int i = 0; i < coords.length; i += 3) {
            coords[i] = rng.nextInt((RADIUS_XZ * 2 + 1) * spread) - RADIUS_XZ * spread + 5;
            coords[i + 1] = rng.nextInt((RADIUS_Y * 2 + 1) * spread) - RADIUS_Y * spread + 3;
            coords[i + 2] = rng.nextInt((RADIUS_XZ * 2 + 1) * spread) - RADIUS_XZ * spread - 7;
        }

        return coords;
    }
}
