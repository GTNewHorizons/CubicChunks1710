package com.cardinalstar.cubicchunks.server.chunkio;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/** Packs Anvil3D region files at server startup; also provides an optional offline maintenance command. */
public final class RegionCompactor {

    private static final int SECTOR_BYTES = 512;

    private RegionCompactor() {}

    public static void main(String[] args) throws IOException {
        run(args, System.out);
    }

    static void run(String[] args, PrintStream out) throws IOException {
        if (args.length == 0 || (args.length == 1 && args[0].equals("--help"))) {
            out.println(
                "Usage: java -cp cubicchunks.jar " + RegionCompactor.class.getName()
                    + " <world-or-dimension-directory> [--apply --world-stopped]");
            out.println("Default: dry run. Includes root storage and direct DIM<number> directories only.");
            out.println("Stop Minecraft first, including for dry runs. Older jars do not honor the maintenance lock.");
            out.println("Run as the same OS user on the same machine as Minecraft (same Java user.home).");
            return;
        }
        boolean apply = false, stopped = false;
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--apply")) apply = true;
            else if (args[i].equals("--world-stopped")) stopped = true;
            else throw new IllegalArgumentException("Unknown option: " + args[i]);
        }
        if (apply && !stopped) {
            throw new IllegalArgumentException("Stop the world and pass --apply --world-stopped. Back it up first.");
        }
        Path root = Paths.get(args[0])
            .toAbsolutePath()
            .normalize();
        requireDirectory(root);
        List<Path> dimensions = new ArrayList<>();
        dimensions.add(root);
        try (DirectoryStream<Path> children = Files.newDirectoryStream(root)) {
            for (Path child : children) {
                if (child.getFileName()
                    .toString()
                    .matches("DIM-?\\d+")) {
                    requireDirectory(child);
                    dimensions.add(child);
                }
            }
        }
        Collections.sort(dimensions);
        List<StorageMaintenanceLock> locks = new ArrayList<>();
        try {
            for (Path dimension : dimensions) locks.add(StorageMaintenanceLock.openMaintenance(dimension));
            List<Path> files = new ArrayList<>();
            for (Path dimension : dimensions) {
                findRegions(dimension.resolve("region2d"), "-?\\d+\\.-?\\d+\\.2dr", files);
                findRegions(dimension.resolve("region3d"), "-?\\d+\\.-?\\d+\\.-?\\d+\\.3dr", files);
            }
            if (files.isEmpty()) throw new IOException("No .2dr/.3dr region files found under " + root);
            Collections.sort(files);
            // Preflight every selected region before replacing any; later I/O failures can still stop a partial run.
            for (Path file : files) {
                try (FileChannel input = openRead(file)) {
                    inspect(file, input);
                }
            }
            long before = 0, after = 0;
            int changed = 0;
            for (Path file : files) {
                Result result = compactLocked(file, apply);
                before += result.before;
                after += result.after;
                if (result.before > result.after) changed++;
                out.printf(
                    "%s: %d -> %d bytes (%d records)%n",
                    root.relativize(file),
                    result.before,
                    result.after,
                    result.records);
            }
            out.printf(
                "%s: %d regions, %d %s; %d -> %d bytes; %d bytes %s.%n",
                apply ? "Applied" : "Dry run",
                files.size(),
                changed,
                apply ? "replaced" : "would shrink",
                before,
                after,
                before - after,
                apply ? "reclaimed" : "reclaimable");
            out.println("Oversized .ext records were not modified.");
        } finally {
            IOException failure = null;
            for (int i = locks.size() - 1; i >= 0; i--) {
                try {
                    locks.get(i)
                        .close();
                } catch (IOException e) {
                    if (failure == null) failure = e;
                    else failure.addSuppressed(e);
                }
            }
            if (failure != null) throw failure;
        }
    }

    // Only this dimension: other dimensions may already be open, or use a different storage backend.
    // Caller holds its maintenance lease until this pass has finished or failed.
    static Summary compactDimensionLocked(Path dimension) throws IOException {
        return compactDimensionLocked(dimension, (phase, completed, total) -> {});
    }

    enum Phase {
        DISCOVERING,
        CHECKING,
        COMPACTING
    }

    @FunctionalInterface
    interface ProgressListener {

        void update(Phase phase, int completed, int total);
    }

    static Summary compactDimensionLocked(Path dimension, ProgressListener progress) throws IOException {
        progress.update(Phase.DISCOVERING, 0, 0);
        List<Path> files = new ArrayList<>();
        for (String directory : new String[] { "region2d", "region3d" }) {
            Path path = dimension.resolve(directory);
            if (Files.isSymbolicLink(path)) return new Summary(0, 0, 0, 0, path);
        }
        findRegions(dimension.resolve("region2d"), "-?\\d+\\.-?\\d+\\.2dr", files);
        findRegions(dimension.resolve("region3d"), "-?\\d+\\.-?\\d+\\.-?\\d+\\.3dr", files);
        Collections.sort(files);
        for (Path file : files) {
            if (Files.isSymbolicLink(file)) return new Summary(0, 0, 0, 0, file);
        }
        progress.update(Phase.CHECKING, 0, files.size());
        // The header alone gives each file's free space: the writer stores each record's exact sector count.
        List<Long> free = forEachParallel(
            files,
            RegionCompactor::freeBytesFromHeader,
            done -> progress.update(Phase.CHECKING, done, files.size()));
        List<Path> selected = new ArrayList<>();
        int uninitialized = 0, small = 0;
        for (int i = 0; i < files.size(); i++) {
            long bytes = free.get(i);
            if (bytes < 0) uninitialized++;
            else if (bytes >= MIN_RECLAIM_BYTES) selected.add(files.get(i));
            else if (bytes > 0) small++;
        }
        // Validate every selected record before replacing any file of this dimension.
        forEachParallel(selected, file -> {
            try (FileChannel input = openRead(file)) {
                return inspect(file, input);
            }
        }, done -> {});
        progress.update(Phase.COMPACTING, 0, selected.size());
        List<Result> results = forEachParallel(
            selected,
            file -> compactLocked(file, true),
            done -> progress.update(Phase.COMPACTING, done, selected.size()));
        int changed = 0;
        long reclaimed = 0;
        for (Result result : results) {
            if (result.before > result.after) changed++;
            reclaimed += result.before - result.after;
        }
        return new Summary(files.size(), changed, reclaimed, uninitialized, small, null);
    }

    static final class Summary {

        final int regions, changed, uninitialized, belowThreshold;
        final long reclaimed;
        final Path skippedLink;

        Summary(int regions, int changed, long reclaimed, int uninitialized, Path skippedLink) {
            this(regions, changed, reclaimed, uninitialized, 0, skippedLink);
        }

        Summary(int regions, int changed, long reclaimed, int uninitialized, int belowThreshold, Path skippedLink) {
            this.regions = regions;
            this.changed = changed;
            this.reclaimed = reclaimed;
            this.uninitialized = uninitialized;
            this.belowThreshold = belowThreshold;
            this.skippedLink = skippedLink;
        }
    }

    /** Startup leaves files with less free space than this alone; the space is reclaimed once it grows. */
    static final long MIN_RECLAIM_BYTES = 64 * 1024;
    private static final int PARALLELISM = Math.max(
        1,
        Math.min(
            8,
            Runtime.getRuntime()
                .availableProcessors()));

    @FunctionalInterface
    interface RegionTask<T> {

        T run(Path file) throws IOException;
    }

    /**
     * Runs one task per file on a few threads; results are in file order. Progress is reported on the calling
     * thread. A failure is noticed when its file's turn in that order comes; tasks that have not started by then
     * are cancelled and running ones finish before it is thrown, so no file is left mid-replacement.
     */
    static <T> List<T> forEachParallel(List<Path> files, RegionTask<T> task, IntConsumer done) throws IOException {
        List<T> results = new ArrayList<>(files.size());
        int threads = Math.min(PARALLELISM, files.size());
        if (threads <= 1) {
            for (Path file : files) {
                results.add(task.run(file));
                done.accept(results.size());
            }
            return results;
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "CubicChunks region compaction");
            thread.setDaemon(true);
            return thread;
        });
        List<Future<T>> futures = new ArrayList<>(files.size());
        try {
            for (Path file : files) futures.add(pool.submit(() -> task.run(file)));
            for (Future<T> future : futures) {
                results.add(getUninterruptibly(future));
                done.accept(results.size());
            }
            return results;
        } catch (ExecutionException e) {
            for (Future<T> future : futures) future.cancel(false);
            Throwable cause = e.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IOException(cause);
        } finally {
            pool.shutdown();
            boolean interrupted = false;
            while (true) {
                try {
                    if (pool.awaitTermination(1, TimeUnit.MINUTES)) break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) Thread.currentThread()
                .interrupt();
        }
    }

    private static <T> T getUninterruptibly(Future<T> future) throws ExecutionException {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return future.get();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread()
                .interrupt();
        }
    }

    /** Free bytes of a region according to its header, or -1 for a file shorter than a header. */
    static long freeBytesFromHeader(Path file) throws IOException {
        int count = slotCount(file);
        try (FileChannel input = openRead(file)) {
            long size = input.size();
            // RegionLib initializes files shorter than a header as empty when it first opens them.
            if (size < count * 4L) return -1;
            ByteBuffer header = read(input, 0, count * 4);
            BitSet occupied = new BitSet();
            occupied.set(0, count * 4 / SECTOR_BYTES);
            // first slot and sector count per shared record start; the record's magic is checked by inspect
            Map<Integer, Integer> firstSlot = new HashMap<>();
            long allocated = count * 4L;
            for (int slot = 0; slot < count; slot++) {
                int packed = header.getInt(slot * 4);
                if (packed == 0) continue;
                int sector = packed >>> 8, sectors = packed & 255;
                Integer first = firstSlot.get(sector);
                if (first != null) {
                    int firstSectors = header.getInt(first * 4) & 255;
                    if (firstSectors != sectors || !sameSharedGroup(count, first, slot)) {
                        throw new IOException("Invalid/overlapping sector allocation at slot " + slot + ": " + file);
                    }
                    continue; // counted once
                }
                checkAllocation(file, slot, sector, sectors, size, count, occupied);
                firstSlot.put(sector, slot);
                occupied.set(sector, sector + sectors);
                allocated += (long) sectors * SECTOR_BYTES;
            }
            return Math.max(0, size - allocated);
        }
    }

    private static int slotCount(Path file) throws IOException {
        String name = file.getFileName()
            .toString();
        if (name.endsWith(".3dr")) return 4096;
        if (name.endsWith(".2dr")) return 1024;
        throw new IOException("Not a standard CC region: " + file);
    }

    private static void checkAllocation(Path file, int slot, int sector, int sectors, long size, int count,
        BitSet occupied) throws IOException {
        long offset = (long) sector * SECTOR_BYTES;
        int overlap = occupied.nextSetBit(sector);
        if (sectors == 0 || sector < count * 4 / SECTOR_BYTES
            || offset + (long) sectors * SECTOR_BYTES > ((size + SECTOR_BYTES - 1) / SECTOR_BYTES) * SECTOR_BYTES
            || (overlap >= 0 && overlap < sector + sectors)) {
            throw new IOException("Invalid/overlapping sector allocation at slot " + slot + ": " + file);
        }
    }

    private static void requireDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a real directory, not a symlink: " + path);
        }
    }

    private static void findRegions(Path directory, String pattern, List<Path> files) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        requireDirectory(directory);
        try (DirectoryStream<Path> children = Files.newDirectoryStream(directory)) {
            for (Path child : children) {
                if (child.getFileName()
                    .toString()
                    .matches(pattern)) files.add(child);
            }
        }
    }

    private static FileChannel openRead(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular region file, not a symlink: " + file);
        }
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    // Caller holds the maintenance lease for this dimension for the whole operation.
    static Result compactLocked(Path file, boolean apply) throws IOException {
        Path temporary = null;
        try {
            BasicFileAttributes original = attributes(file);
            Layout layout;
            try (FileChannel input = openRead(file)) {
                layout = inspect(file, input);
                if (!apply || layout.size <= layout.packedSize) return layout.result();
                temporary = Files.createTempFile(file.getParent(), ".cc-compact-", ".tmp");
                try (FileChannel output = FileChannel
                    .open(temporary, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                    ByteBuffer header = ByteBuffer.allocate(layout.header.length);
                    int nextSector = layout.header.length / SECTOR_BYTES;
                    java.util.Map<Entry, Integer> moved = new java.util.IdentityHashMap<>();
                    for (Entry entry : layout.entries) {
                        if (entry.shared != null) {
                            // a record shared by several slots (cube bundles, column groups) is copied once
                            header.putInt(entry.slot * 4, moved.get(entry.shared));
                            continue;
                        }
                        int packed = (nextSector << 8) | entry.packedSectors();
                        moved.put(entry, packed);
                        header.putInt(entry.slot * 4, packed);
                        ByteBuffer bytes = read(input, entry.offset, entry.length + 4);
                        write(output, bytes, (long) nextSector * SECTOR_BYTES);
                        nextSector += entry.packedSectors();
                    }
                    write(output, header, 0);
                    // FileChannel.truncate cannot extend a file; explicitly materialize its last padding byte.
                    if (output.size() < layout.packedSize) {
                        write(output, ByteBuffer.allocate(1), layout.packedSize - 1);
                    }
                    Layout packed = inspect(file, output);
                    verifyCopy(input, layout, output, packed);
                    output.force(true);
                }
                assertUnchanged(file, original);
            }
            copyPermissions(file, temporary);
            assertUnchanged(file, original);
            // Both handles are closed for Windows. No unsafe delete/rename fallback if atomic replacement is
            // unavailable.
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return layout.result();
        } finally {
            if (temporary != null) Files.deleteIfExists(temporary);
        }
    }

    private static void copyPermissions(Path from, Path to) throws IOException {
        PosixFileAttributeView source = Files
            .getFileAttributeView(from, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (source != null) {
            var attrs = source.readAttributes();
            PosixFileAttributeView target = Files.getFileAttributeView(to, PosixFileAttributeView.class);
            target.setOwner(attrs.owner());
            target.setGroup(attrs.group());
            target.setPermissions(attrs.permissions());
        } else {
            AclFileAttributeView acl = Files
                .getFileAttributeView(from, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (acl != null) {
                AclFileAttributeView target = Files.getFileAttributeView(to, AclFileAttributeView.class);
                target.setOwner(acl.getOwner());
                target.setAcl(acl.getAcl());
            }
        }
    }

    private static BasicFileAttributes attributes(Path file) throws IOException {
        return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static void assertUnchanged(Path file, BasicFileAttributes original) throws IOException {
        BasicFileAttributes now = attributes(file);
        if (now.size() != original.size() || !now.lastModifiedTime()
            .equals(original.lastModifiedTime()) || !Objects.equals(now.fileKey(), original.fileKey())) {
            throw new IOException("Region changed during compaction; refusing replacement: " + file);
        }
    }

    private static Layout inspect(Path file, FileChannel input) throws IOException {
        int count = slotCount(file);
        long size = input.size();
        if (size < count * 4) throw new IOException("Truncated region header: " + file);
        ByteBuffer header = read(input, 0, count * 4);
        BitSet occupied = new BitSet();
        occupied.set(0, count * 4 / SECTOR_BYTES);
        List<Entry> entries = new ArrayList<>();
        java.util.Map<Integer, Entry> bySector = new java.util.HashMap<>();
        long packedSize = count * 4;
        for (int slot = 0; slot < count; slot++) {
            int packed = header.getInt(slot * 4);
            if (packed == 0) continue;
            int sector = packed >>> 8, sectors = packed & 255;
            long offset = (long) sector * SECTOR_BYTES;
            Entry first = bySector.get(sector);
            if (first != null) {
                // the cubes of one 2x2x2 bundle and the columns of one 2x2 group share their record; anything else
                // pointing at the same range is damage
                if (first.sectors != sectors || !sameSharedGroup(count, first.slot, slot)
                    || !isSharedRecord(input, offset, count == 4096 ? 'B' : 'G')) {
                    throw new IOException("Invalid/overlapping sector allocation at slot " + slot + ": " + file);
                }
                entries.add(new Entry(slot, offset, first.length, sectors, first));
                continue;
            }
            checkAllocation(file, slot, sector, sectors, size, count, occupied);
            int length = read(input, offset, 4).getInt();
            if (length < 1 || length > sectors * SECTOR_BYTES - 4 || offset + 4 + length > size) {
                throw new IOException("Invalid record length at slot " + slot + ": " + file);
            }
            occupied.set(sector, sector + sectors);
            Entry entry = new Entry(slot, offset, length, sectors, null);
            entries.add(entry);
            bySector.put(sector, entry);
            packedSize += (long) entry.packedSectors() * SECTOR_BYTES;
        }
        return new Layout(header.array(), entries, size, packedSize);
    }

    /** Whether two slots of a region may share one record: the same bundle or column group. */
    private static boolean sameSharedGroup(int count, int firstSlot, int slot) {
        int groupBits = count == 4096 ? BUNDLE_SLOT_BITS : COLUMN_GROUP_SLOT_BITS;
        return (firstSlot & ~groupBits) == (slot & ~groupBits);
    }

    /** Slot bits (x << 8 | y << 4 | z) that differ between the cubes of one 2x2x2 bundle. */
    private static final int BUNDLE_SLOT_BITS = 1 << 8 | 1 << 4 | 1;
    /** Slot bits (x << 5 | z) that differ between the columns of one 2x2 column group. */
    private static final int COLUMN_GROUP_SLOT_BITS = 1 << 5 | 1;

    /** Whether the record at {@code offset} starts with the bundle ('B') or column group ('G') magic. */
    private static boolean isSharedRecord(FileChannel input, long offset, char kind) throws IOException {
        ByteBuffer start = read(input, offset + 4, 3);
        return start.get(0) == 'C' && start.get(1) == 'C' && start.get(2) == kind;
    }

    private static void verifyCopy(FileChannel source, Layout before, FileChannel destination, Layout after)
        throws IOException {
        if (after.size != before.packedSize || before.entries.size() != after.entries.size()
            || !Arrays.equals(before.header, read(source, 0, before.header.length).array())) {
            throw new IOException("Region/header changed or compacted layout mismatch");
        }
        for (int i = 0; i < before.entries.size(); i++) {
            Entry a = before.entries.get(i), b = after.entries.get(i);
            if (a.slot != b.slot || a.length != b.length
                || (a.shared == null) != (b.shared == null)
                || a.shared != null && a.shared.slot != b.shared.slot
                || !read(source, a.offset, a.length + 4).equals(read(destination, b.offset, b.length + 4))) {
                throw new IOException("Compacted record verification failed at slot " + a.slot);
            }
        }
    }

    private static ByteBuffer read(FileChannel channel, long offset, int length) throws IOException {
        ByteBuffer result = ByteBuffer.allocate(length);
        while (result.hasRemaining()) {
            int n = channel.read(result, offset + result.position());
            if (n <= 0) throw new IOException("Short region read at " + offset);
        }
        result.flip();
        return result;
    }

    private static void write(FileChannel channel, ByteBuffer bytes, long offset) throws IOException {
        while (bytes.hasRemaining()) {
            int n = channel.write(bytes, offset + bytes.position());
            if (n <= 0) throw new IOException("Short region write at " + offset);
        }
    }

    static final class Result {

        final long before, after;
        final int records;

        Result(long before, long after, int records) {
            this.before = before;
            this.after = after;
            this.records = records;
        }
    }

    private static final class Layout {

        final byte[] header;
        final List<Entry> entries;
        final long size, packedSize;

        Layout(byte[] header, List<Entry> entries, long size, long packedSize) {
            this.header = header;
            this.entries = entries;
            this.size = size;
            this.packedSize = packedSize;
        }

        Result result() {
            return new Result(size, Math.min(size, packedSize), entries.size());
        }
    }

    private static final class Entry {

        final int slot, length, sectors;
        final long offset;
        /** The first slot pointing at the same record, or {@code null}. */
        final Entry shared;

        Entry(int slot, long offset, int length, int sectors, Entry shared) {
            this.slot = slot;
            this.offset = offset;
            this.length = length;
            this.sectors = sectors;
            this.shared = shared;
        }

        int packedSectors() {
            return (length + 4 + SECTOR_BYTES - 1) / SECTOR_BYTES;
        }
    }
}
