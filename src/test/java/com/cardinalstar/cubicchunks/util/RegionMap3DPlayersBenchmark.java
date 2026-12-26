package com.cardinalstar.cubicchunks.util;

import java.util.Arrays;
import java.util.Locale;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.cardinalstar.cubicchunks.api.XYZAddressable;
import com.cardinalstar.cubicchunks.api.XYZMap;
import com.cardinalstar.cubicchunks.api.XZMap;

/// Cube and column lookups with many players' areas loaded at once. Each round visits every player in a shuffled order
/// and does one burst of local lookups (a cube's 3x3x3 neighbourhood plus the columns under it), like entity and block
/// ticks interleaving between players. In polluted mode a slice of a large array is read before each burst, to evict
/// cache lines the way block data does on a real server. Only the bursts are timed.
///
/// Only runs when the `cc.bench` system property is set. Pass `cc.bench.impl` to pick the implementation, one per JVM.
public class RegionMap3DPlayersBenchmark {

    private static final int VIEW_XZ = 8;
    private static final int VIEW_Y = 8;
    private static final int SPACING = 100;

    private static final int[] PLAYER_COUNTS = { 1, 10, 50, 200 };
    private static final int LOOKUPS_PER_BURST = 27 + 9;
    private static final int TARGET_LOOKUPS = 4_000_000;

    // 64 MB of fake block data, of which 32 KB is read before each burst
    private static final long[] POLLUTION = new long[8 * 1024 * 1024];
    private static final int POLLUTION_SLICE = 32 * 1024 / 8;

    private static final String[] NAMES = { "XYZMap/XZMap", "+ last cube hit", "RegionMap3D" };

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

        void put(Entry cube);

        void putColumn(Entry column);

        Entry get(int x, int y, int z);

        Entry getColumn(int x, int z);
    }

    private static class HashLookup implements Lookup {

        final XYZMap<Entry> map = new XYZMap<>();
        final XZMap<Entry> columns = new XZMap<>();

        @Override
        public void put(Entry cube) {
            map.put(cube);
        }

        @Override
        public void putColumn(Entry column) {
            columns.put(column);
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

    private static final class LastHitLookup extends HashLookup {

        Entry last;

        @Override
        public Entry get(int x, int y, int z) {
            Entry last = this.last;

            if (last != null && last.x == x && last.y == y && last.z == z) return last;

            return this.last = map.get(x, y, z);
        }
    }

    private static final class RegionLookup implements Lookup {

        final RegionMap3D<Entry, Entry> map = new RegionMap3D<>();

        @Override
        public void put(Entry cube) {
            map.put(cube.x, cube.y, cube.z, cube);
        }

        @Override
        public void putColumn(Entry column) {
            map.putColumn(column.x, column.z, column);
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

    private static Lookup create(int impl) {
        return switch (impl) {
            case 0 -> new HashLookup();
            case 1 -> new LastHitLookup();
            default -> new RegionLookup();
        };
    }

    @Test
    public void benchmark() {
        Assumptions.assumeTrue(Boolean.getBoolean("cc.bench"), "Set -Dcc.bench=true to run");
        Assumptions.assumeTrue(System.getProperty("cc.bench.impl") != null, "Set cc.bench.impl to pick one");

        int impl = Integer.parseInt(System.getProperty("cc.bench.impl"));

        XSTR rng = new XSTR(99);

        for (int i = 0; i < POLLUTION.length; i++) POLLUTION[i] = rng.nextLong();

        long timerOverhead = timerOverhead();

        StringBuilder report = new StringBuilder();
        report.append(
            String.format(
                Locale.ROOT,
                "%n%s (ns/lookup, timer overhead %d ns/burst removed)%n",
                NAMES[impl],
                timerOverhead));
        report.append(String.format(Locale.ROOT, "%-10s%12s%12s%n", "players", "clean", "polluted"));

        long sink = 0;

        for (int players : PLAYER_COUNTS) {
            Lookup lookup = create(impl);
            int[] centres = placePlayers(lookup, players, new XSTR(players));

            double[] result = new double[2];

            for (int polluted = 0; polluted < 2; polluted++) {
                // Warm up on the same workload, then take the median of several measurements
                sink += run(lookup, centres, polluted == 1, new XSTR(1), timerOverhead, new double[1]);

                double[] times = new double[5];

                for (int i = 0; i < times.length; i++) {
                    double[] nsPerLookup = new double[1];
                    sink += run(lookup, centres, polluted == 1, new XSTR(2 + i), timerOverhead, nsPerLookup);
                    times[i] = nsPerLookup[0];
                }

                Arrays.sort(times);
                result[polluted] = times[times.length / 2];
            }

            report.append(String.format(Locale.ROOT, "%-10d%12.2f%12.2f%n", players, result[0], result[1]));
        }

        System.out.println(report);
        System.out.println("(sink " + sink + ")");
    }

    /// Loads each player's area and returns the player centres as x, y, z triples
    private static int[] placePlayers(Lookup lookup, int players, XSTR rng) {
        int[] centres = new int[players * 3];
        int perRow = (int) Math.ceil(Math.sqrt(players));

        for (int p = 0; p < players; p++) {
            // Random offsets so the areas sit at different region alignments
            int cx = (p % perRow) * SPACING + rng.nextInt(16);
            int cy = rng.nextInt(64) - 32;
            int cz = (p / perRow) * SPACING + rng.nextInt(16);

            centres[p * 3] = cx;
            centres[p * 3 + 1] = cy;
            centres[p * 3 + 2] = cz;

            for (int x = cx - VIEW_XZ; x <= cx + VIEW_XZ; x++) {
                for (int z = cz - VIEW_XZ; z <= cz + VIEW_XZ; z++) {
                    lookup.putColumn(new Entry(x, 0, z));

                    for (int y = cy - VIEW_Y; y <= cy + VIEW_Y; y++) {
                        lookup.put(new Entry(x, y, z));
                    }
                }
            }
        }

        return centres;
    }

    private static long run(Lookup lookup, int[] centres, boolean polluted, XSTR rng, long timerOverhead,
        double[] nsPerLookup) {
        int players = centres.length / 3;
        int[] order = new int[players];
        for (int i = 0; i < players; i++) order[i] = i;

        int bursts = TARGET_LOOKUPS / LOOKUPS_PER_BURST;
        long hits = 0;
        long time = 0;
        int done = 0;

        while (done < bursts) {
            shuffle(order, rng);

            for (int p = 0; p < players && done < bursts; p++, done++) {
                int player = order[p];

                if (polluted) {
                    int start = rng.nextInt(POLLUTION.length - POLLUTION_SLICE);
                    long sum = 0;
                    for (int i = start; i < start + POLLUTION_SLICE; i++) sum += POLLUTION[i];
                    hits += sum & 1;
                }

                // A random cube that keeps its whole neighbourhood loaded
                int x = centres[player * 3] + rng.nextInt(VIEW_XZ * 2 - 1) - VIEW_XZ + 1;
                int y = centres[player * 3 + 1] + rng.nextInt(VIEW_Y * 2 - 1) - VIEW_Y + 1;
                int z = centres[player * 3 + 2] + rng.nextInt(VIEW_XZ * 2 - 1) - VIEW_XZ + 1;

                long start = System.nanoTime();

                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            Entry e = lookup.get(x + dx, y + dy, z + dz);
                            if (e != null) hits += e.payload;
                        }

                        Entry e = lookup.getColumn(x + dx, z + dz);
                        if (e != null) hits += e.payload;
                    }
                }

                time += System.nanoTime() - start - timerOverhead;
            }
        }

        nsPerLookup[0] = time / (double) ((long) bursts * LOOKUPS_PER_BURST);

        return hits;
    }

    private static long timerOverhead() {
        long[] samples = new long[200_000];

        for (int i = 0; i < samples.length; i++) {
            long start = System.nanoTime();
            samples[i] = System.nanoTime() - start;
        }

        Arrays.sort(samples);
        return samples[samples.length / 2];
    }

    private static void shuffle(int[] array, XSTR rng) {
        for (int i = array.length - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = array[i];
            array[i] = array[j];
            array[j] = tmp;
        }
    }
}
