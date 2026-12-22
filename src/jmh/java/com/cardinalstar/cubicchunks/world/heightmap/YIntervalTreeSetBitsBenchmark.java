package com.cardinalstar.cubicchunks.world.heightmap;

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * {@link YIntervalTree#setBits} as {@code Cube.updateHeightMap} uses it: one 16-bit mask per cube for a block column,
 * compared against setting the same 16 Y values one {@link YIntervalTree#set} at a time.
 * <p>
 * Kept apart from {@link YIntervalTreeBenchmark}, whose per-invocation setup would put a timestamp around every call
 * and drown out these few-nanosecond operations. Column benchmarks report the time per cube.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@State(Scope.Thread)
public class YIntervalTreeSetBitsBenchmark {

    private static final int CUBE_SIZE = 16;
    private static final int CUBES = 16;

    /** Index of the cube holding the surface, and its masks with the surface at Y 68 and Y 69 (same run count). */
    private static final int SURFACE_CUBE = 4;
    private static final int SURFACE_LOW = column(SURFACE_CUBE, 68, -1, -1);
    private static final int SURFACE_HIGH = column(SURFACE_CUBE, 69, -1, -1);

    /** Index of the cube holding a cave, and its masks with the cave at Y 20 to 25 open and filled in. */
    private static final int CAVE_CUBE = 1;
    private static final int CAVE_OPEN = column(CAVE_CUBE, 68, 20, 25);
    private static final int CAVE_FILLED = column(CAVE_CUBE, 68, -1, -1);

    /** Per-cube masks of a terrain column: solid to Y 68 with caves at 20-25, 40-42 and 44, an overhang at 100-103. */
    private int[] terrain;

    /** A tree already holding {@link #terrain}. */
    private YIntervalTree populated;

    private boolean flip;

    @Setup
    public void setup() {
        terrain = new int[CUBES];
        for (int c = 0; c < CUBES; c++) {
            terrain[c] = column(c, 68, 20, 25);
        }
        populated = new YIntervalTree();
        for (int c = 0; c < CUBES; c++) {
            populated.setBits(c * CUBE_SIZE, CUBE_SIZE, terrain[c]);
        }
    }

    /** The bits of cube {@code cube} for a column solid up to {@code surface}, with a cave from caveLo to caveHi. */
    private static int column(int cube, int surface, int caveLo, int caveHi) {
        int bits = 0;
        for (int i = 0; i < CUBE_SIZE; i++) {
            int y = cube * CUBE_SIZE + i;
            boolean solid = y <= surface && !(y >= caveLo && y <= caveHi)
                && !(y >= 40 && y <= 42)
                && y != 44;
            solid |= y >= 100 && y <= 103;
            if (solid) bits |= 1 << i;
        }
        return bits;
    }

    private static boolean setEach(YIntervalTree tree, int minY, int bits) {
        boolean changed = false;
        for (int i = 0; i < CUBE_SIZE; i++) {
            changed |= tree.set(minY + i, (bits >>> i & 1) != 0);
        }
        return changed;
    }

    // ---- unchanged ----------------------------------------------------------

    /** Every cube of an already indexed column again, as on a reload: nothing changes, no writes. */
    @Benchmark
    @OperationsPerInvocation(CUBES)
    public int setBits_unchanged() {
        int changed = 0;
        for (int c = 0; c < CUBES; c++) {
            if (populated.setBits(c * CUBE_SIZE, CUBE_SIZE, terrain[c])) changed++;
        }
        return changed;
    }

    @Benchmark
    @OperationsPerInvocation(CUBES)
    public int set_unchanged() {
        int changed = 0;
        for (int c = 0; c < CUBES; c++) {
            if (setEach(populated, c * CUBE_SIZE, terrain[c])) changed++;
        }
        return changed;
    }

    // ---- build --------------------------------------------------------------

    /** A column indexed cube by cube from bottom to top into an empty tree, as on first load. */
    @Benchmark
    @OperationsPerInvocation(CUBES)
    public YIntervalTree setBits_buildColumn() {
        YIntervalTree tree = new YIntervalTree();
        for (int c = 0; c < CUBES; c++) {
            tree.setBits(c * CUBE_SIZE, CUBE_SIZE, terrain[c]);
        }
        return tree;
    }

    @Benchmark
    @OperationsPerInvocation(CUBES)
    public YIntervalTree set_buildColumn() {
        YIntervalTree tree = new YIntervalTree();
        for (int c = 0; c < CUBES; c++) {
            setEach(tree, c * CUBE_SIZE, terrain[c]);
        }
        return tree;
    }

    // ---- change -------------------------------------------------------------

    /** The surface moves up and down one block: the run count stays, so the array is edited in place. */
    @Benchmark
    public boolean setBits_moveSurface() {
        flip = !flip;
        return populated.setBits(SURFACE_CUBE * CUBE_SIZE, CUBE_SIZE, flip ? SURFACE_HIGH : SURFACE_LOW);
    }

    @Benchmark
    public boolean set_moveSurface() {
        flip = !flip;
        return setEach(populated, SURFACE_CUBE * CUBE_SIZE, flip ? SURFACE_HIGH : SURFACE_LOW);
    }

    /** A cave fills in and opens again: the run count changes, so the array is replaced. */
    @Benchmark
    public boolean setBits_toggleCave() {
        flip = !flip;
        return populated.setBits(CAVE_CUBE * CUBE_SIZE, CUBE_SIZE, flip ? CAVE_FILLED : CAVE_OPEN);
    }

    @Benchmark
    public boolean set_toggleCave() {
        flip = !flip;
        return setEach(populated, CAVE_CUBE * CUBE_SIZE, flip ? CAVE_FILLED : CAVE_OPEN);
    }
}
