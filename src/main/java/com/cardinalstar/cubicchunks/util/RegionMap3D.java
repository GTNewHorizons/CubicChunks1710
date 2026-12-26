package com.cardinalstar.cubicchunks.util;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.function.Function;

import javax.annotation.Nonnull;

import lombok.Getter;

/// A sparse map of cubes (3D) and columns (2D) that groups values into dense 16x16x16 regions and 16x16 column slabs.
/// Each region is linked to the column slab for its X/Z area, and the last accessed region is remembered, so lookups
/// near the previous one skip the hash lookup entirely. Neighbouring cubes also share cache lines, unlike in a hash
/// map. This is much faster than a plain hash map for the spatially coherent access patterns of world gen, lighting
/// and ticking, and degrades more slowly when many players' areas are loaded.
///
/// Cubes and columns are stored independently: a column may exist without any cubes and vice versa.
///
/// Not thread safe.
public class RegionMap3D<T, C> implements Iterable<T> {

    private final HashMap3D<Region<T, C>> regions = new HashMap3D<>();
    private final HashMap2D<ColumnSlab<C>> slabs = new HashMap2D<>();

    private Region<T, C> lastRegion;
    private ColumnSlab<C> lastSlab;
    @Getter
    private int cubeCount;
    @Getter
    private int columnCount;

    public T get(int x, int y, int z) {
        Region<T, C> region = getRegion(x >> 4, y >> 4, z >> 4);

        return region == null ? null : region.values[Region.index(x, y, z)];
    }

    public T put(int x, int y, int z, T value) {
        if (value == null) return remove(x, y, z);

        int rX = x >> 4;
        int rY = y >> 4;
        int rZ = z >> 4;

        Region<T, C> region = getRegion(rX, rY, rZ);

        if (region == null) {
            ColumnSlab<C> slab = getOrCreateSlab(rX, rZ);
            slab.regionCount++;

            region = new Region<>(rX, rY, rZ, slab);
            regions.put(rX, rY, rZ, region);

            lastRegion = region;
        }

        int index = Region.index(x, y, z);

        T existing = region.values[index];

        region.values[index] = value;

        if (existing == null) {
            region.count++;
            cubeCount++;
        }

        return existing;
    }

    public T remove(int x, int y, int z) {
        int rX = x >> 4;
        int rY = y >> 4;
        int rZ = z >> 4;

        Region<T, C> region = getRegion(rX, rY, rZ);

        if (region == null) return null;

        int index = Region.index(x, y, z);

        T existing = region.values[index];

        if (existing == null) return null;

        region.values[index] = null;
        region.count--;
        cubeCount--;

        if (region.count <= 0) {
            regions.remove(rX, rY, rZ);

            if (lastRegion == region) {
                lastRegion = null;
            }

            region.columns.regionCount--;
            removeSlabIfUnused(region.columns);
        }

        return existing;
    }

    public boolean isEmpty() {
        return cubeCount == 0 && columnCount == 0;
    }

    public C getColumn(int x, int z) {
        ColumnSlab<C> slab = getSlab(x >> 4, z >> 4);

        return slab == null ? null : slab.values[ColumnSlab.index(x, z)];
    }

    public C putColumn(int x, int z, C value) {
        if (value == null) return removeColumn(x, z);

        ColumnSlab<C> slab = getOrCreateSlab(x >> 4, z >> 4);

        int index = ColumnSlab.index(x, z);

        C existing = slab.values[index];

        slab.values[index] = value;

        if (existing == null) {
            slab.count++;
            columnCount++;
        }

        return existing;
    }

    public C removeColumn(int x, int z) {
        ColumnSlab<C> slab = getSlab(x >> 4, z >> 4);

        if (slab == null) return null;

        int index = ColumnSlab.index(x, z);

        C existing = slab.values[index];

        if (existing == null) return null;

        slab.values[index] = null;
        slab.count--;
        columnCount--;

        removeSlabIfUnused(slab);

        return existing;
    }

    private Region<T, C> getRegion(int rX, int rY, int rZ) {
        Region<T, C> region = lastRegion;

        if (region != null && region.count > 0 && region.rX == rX && region.rY == rY && region.rZ == rZ) {
            return region;
        }

        region = regions.get(rX, rY, rZ);

        // Keep the last hit so that misses in an empty area don't evict it
        if (region != null) {
            lastRegion = region;
        }

        return region;
    }

    private ColumnSlab<C> getSlab(int rX, int rZ) {
        // Column lookups usually come from code that just looked up a cube in the same column
        Region<T, C> region = lastRegion;

        if (region != null && region.count > 0 && region.rX == rX && region.rZ == rZ) {
            return region.columns;
        }

        return getSlabSlow(rX, rZ);
    }

    private ColumnSlab<C> getSlabSlow(int rX, int rZ) {
        ColumnSlab<C> slab = lastSlab;

        if (slab != null && slab.rX == rX && slab.rZ == rZ) return slab;

        slab = slabs.get(rX, rZ);

        if (slab != null) {
            lastSlab = slab;
        }

        return slab;
    }

    private ColumnSlab<C> getOrCreateSlab(int rX, int rZ) {
        ColumnSlab<C> slab = getSlab(rX, rZ);

        if (slab == null) {
            slab = new ColumnSlab<>(rX, rZ);
            slabs.put(rX, rZ, slab);
            lastSlab = slab;
        }

        return slab;
    }

    private void removeSlabIfUnused(ColumnSlab<C> slab) {
        // Regions keep a reference to their slab, so it must outlive them even when it holds no columns
        if (slab.count > 0 || slab.regionCount > 0) return;

        slabs.remove(slab.rX, slab.rZ);

        if (lastSlab == slab) {
            lastSlab = null;
        }
    }

    /// Iterates over all cubes. The map must not be modified while iterating.
    @Override
    @Nonnull
    public Iterator<T> iterator() {
        return new SlotIterator<>(
            regions.values()
                .iterator(),
            region -> region.values);
    }

    /// Iterates over all columns. The map must not be modified while iterating.
    public Iterable<C> columns() {
        return () -> new SlotIterator<>(
            slabs.values()
                .iterator(),
            slab -> slab.values);
    }

    /// Iterates over the non-null slots of each array in turn
    private static class SlotIterator<S, V> implements Iterator<V> {

        private final Iterator<S> sections;
        private final Function<S, V[]> slots;

        private V[] current;
        private int index;
        private V next;

        public SlotIterator(Iterator<S> sections, Function<S, V[]> slots) {
            this.sections = sections;
            this.slots = slots;
        }

        private V findNext() {
            while (true) {
                if (current != null) {
                    while (index < current.length) {
                        V value = current[index++];

                        if (value != null) return value;
                    }
                }

                if (!sections.hasNext()) return null;

                current = slots.apply(sections.next());
                index = 0;
            }
        }

        @Override
        public boolean hasNext() {
            if (next == null) next = findNext();

            return next != null;
        }

        @Override
        public V next() {
            if (!hasNext()) throw new NoSuchElementException();

            V value = next;
            next = null;
            return value;
        }
    }

    /// A 16x16x16 section of cubes
    private static class Region<T, C> {

        public static final int VOLUME = 16 * 16 * 16;

        /// The location of this region in region coordinates (1 unit = 16 values)
        public final int rX, rY, rZ;
        public final T[] values;
        /// The columns for this region's X/Z area, shared by every region stacked in it
        public final ColumnSlab<C> columns;

        public int count;

        @SuppressWarnings("unchecked")
        public Region(int rX, int rY, int rZ, ColumnSlab<C> columns) {
            this.rX = rX;
            this.rY = rY;
            this.rZ = rZ;
            this.values = (T[]) new Object[VOLUME];
            this.columns = columns;
        }

        public static int index(int x, int y, int z) {
            return ((y & 0xF) << 8) | ((z & 0xF) << 4) | (x & 0xF);
        }
    }

    /// A 16x16 section of columns
    private static class ColumnSlab<C> {

        public static final int AREA = 16 * 16;

        /// The location of this slab in region coordinates (1 unit = 16 columns)
        public final int rX, rZ;
        public final C[] values;

        /// The number of columns in this slab
        public int count;
        /// The number of regions that reference this slab. Since slabs can be owned by more than one region, this needs
        /// to be refcounted rather than held directly or kept alive via a boolean flag.
        public int regionCount;

        @SuppressWarnings("unchecked")
        public ColumnSlab(int rX, int rZ) {
            this.rX = rX;
            this.rZ = rZ;
            this.values = (C[]) new Object[AREA];
        }

        public static int index(int x, int z) {
            return ((z & 0xF) << 4) | (x & 0xF);
        }
    }
}
