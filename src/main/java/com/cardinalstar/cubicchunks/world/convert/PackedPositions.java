package com.cardinalstar.cubicchunks.world.convert;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraftforge.common.util.Constants.NBT;

import com.cardinalstar.cubicchunks.CubicChunks;
import com.cardinalstar.cubicchunks.util.Coords;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Block positions that mods saved as one packed long. With CubicChunks installed, GTNHLib's {@code CoordinatePacker}
 * packs positions the way {@link Coords#key} does, to have room for the height; without it, it has 26 bits for X and
 * for Z and 12 for Y. A packed position that is in a save was written with one of the two layouts and is read with
 * the other after the world changed sides, as some other position. The converter rewrites the ones it knows:
 * <ul>
 * <li>GregTech's drone remote: item tag {@code droneCentre} with {@code pos} (and {@code dim}), wherever the item
 * is: in chunks, player data and other NBT files of the world;</li>
 * <li>TecTech's ender fluid links: {@code coords} of each link in {@code data/tectech_EnderWorldSavedData.dat};</li>
 * <li>GregTech's power failure markers: the {@code blob} of the team data {@code gt.powerfails} in
 * {@code gtnhteams/*.json}.</li>
 * </ul>
 * A file in a form this class does not know is left as it is and reported in the log.
 */
final class PackedPositions {

    // GTNHLib's CoordinatePacker: X in the top 26 bits, then Z in 26, Y in the lowest 12.
    private static final int VANILLA_Y_BITS = 12, VANILLA_XZ_BITS = 26;
    private static final long VANILLA_Y_MASK = (1L << VANILLA_Y_BITS) - 1,
        VANILLA_XZ_MASK = (1L << VANILLA_XZ_BITS) - 1;

    /** As GTNHLib writes team files. */
    private static final Gson TEAM_JSON = new GsonBuilder().setPrettyPrinting()
        .create();

    /** Files larger than this are not looked into for items. */
    private static final long MAX_FILE = 64L << 20;

    private final boolean toCubic;
    private final ConversionReport report;

    /** @param toCubic the packed positions are in GTNHLib's layout and become CubicChunks', else the reverse */
    PackedPositions(boolean toCubic, ConversionReport report) {
        this.toCubic = toCubic;
        this.report = report;
    }

    static long toCubic(long packed) {
        int x = (int) (packed >> VANILLA_Y_BITS + VANILLA_XZ_BITS);
        int z = (int) (packed << 64 - VANILLA_Y_BITS - VANILLA_XZ_BITS >> 64 - VANILLA_XZ_BITS);
        int y = (int) (packed << 64 - VANILLA_Y_BITS >> 64 - VANILLA_Y_BITS);
        return Coords.key(x, y, z);
    }

    /** A height that does not fit GTNHLib's 12 bits is cut off. */
    static long toVanilla(long packed) {
        return (Coords.x(packed) & VANILLA_XZ_MASK) << VANILLA_Y_BITS + VANILLA_XZ_BITS
            | (Coords.z(packed) & VANILLA_XZ_MASK) << VANILLA_Y_BITS
            | Coords.y(packed) & VANILLA_Y_MASK;
    }

    /**
     * The position in the other layout. One that the other layout cannot hold (GTNHLib's has more bits for X and Z,
     * CubicChunks' more for Y) stays as it is and is counted: it is lost either way, and must not stop the conversion
     * or silently become some other place. Whether a layout holds a position is decided by reading it back, not by
     * {@link Coords#key} complaining: that accepts values twice as far out as it can return.
     */
    private long convert(long packed) {
        long converted;
        boolean held;
        try {
            if (toCubic) {
                converted = toCubic(packed);
                held = toVanilla(converted) == packed;
            } else {
                converted = toVanilla(packed);
                held = toCubic(converted) == packed;
            }
        } catch (IllegalArgumentException outOfRange) {
            converted = packed;
            held = false;
        }
        if (!held) {
            report.positionsOutOfRange.incrementAndGet();
            return packed;
        }
        report.packedPositions.incrementAndGet();
        return converted;
    }

    /**
     * Rewrites the packed positions of items anywhere inside {@code tag}.
     *
     * @return true when something was rewritten
     */
    boolean rewriteItems(NBTBase tag) {
        boolean changed = false;
        if (tag instanceof NBTTagCompound) {
            NBTTagCompound compound = (NBTTagCompound) tag;
            for (String key : VanillaToCCConverter.keys(compound)) {
                NBTBase child = compound.getTag(key);
                if (key.equals("droneCentre") && child instanceof NBTTagCompound
                    && ((NBTTagCompound) child).hasKey("pos", NBT.TAG_LONG)
                    && ((NBTTagCompound) child).hasKey("dim", NBT.TAG_ANY_NUMERIC)) {
                    NBTTagCompound centre = (NBTTagCompound) child;
                    long pos = centre.getLong("pos");
                    centre.setLong("pos", convert(pos));
                    changed |= centre.getLong("pos") != pos;
                } else if (child instanceof NBTTagCompound || child instanceof NBTTagList) {
                    changed |= rewriteItems(child);
                }
            }
        } else if (tag instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) tag;
            if (list.func_150303_d() == NBT.TAG_COMPOUND) {
                for (int i = 0; i < list.tagCount(); i++) changed |= rewriteItems(list.getCompoundTagAt(i));
            }
        }
        return changed;
    }

    /**
     * Rewrites the world's files outside the chunk storage. Changed files are written into the staging folder and
     * planned into the install; the files they replace are kept in the backup folder.
     */
    void rewriteWorldFiles(Path root, ConversionInstall install, Path backup) throws IOException {
        List<Path> candidates = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {

            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                String name = directory.getFileName()
                    .toString();
                boolean skip = !directory.equals(root) && (name.startsWith(".") || name.equals(WorldConverter.ANVIL)
                    || name.equals(WorldConverter.CUBIC[0])
                    || name.equals(WorldConverter.CUBIC[1]));
                return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String name = file.getFileName()
                    .toString();
                boolean teamFile = name.endsWith(".json") && file.getParent()
                    .getFileName()
                    .toString()
                    .equals("gtnhteams");
                if ((name.endsWith(".dat") || teamFile) && attributes.isRegularFile()
                    && attributes.size() <= MAX_FILE) {
                    candidates.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) {
                return FileVisitResult.CONTINUE;
            }
        });
        candidates.sort(null);

        Path staging = install.staging()
            .getParent();
        for (Path file : candidates) {
            Path relative = root.relativize(file);
            Path rewritten = staging.resolve("rewritten")
                .resolve(relative);
            boolean changed;
            try {
                changed = file.getFileName()
                    .toString()
                    .endsWith(".json") ? rewriteTeamFile(file, rewritten) : rewriteNbtFile(file, rewritten);
            } catch (IOException | RuntimeException e) {
                CubicChunks.LOGGER.warn("Left {} as it is: its saved positions could not be rewritten", file, e);
                report.filesNotRewritten.incrementAndGet();
                Files.deleteIfExists(rewritten);
                continue;
            }
            if (!changed) continue;
            // The original goes to the backup by way of a copy, so that no path is both moved away and replaced.
            Path kept = staging.resolve("replaced")
                .resolve(relative);
            Files.createDirectories(kept.getParent());
            Files.copy(file, kept);
            install.move(
                kept,
                backup.resolve("files")
                    .resolve(relative));
            install.replace(rewritten, file);
        }
    }

    /** A gzipped NBT file: items anywhere in it, and TecTech's ender links. A file that is not NBT is none of ours. */
    private boolean rewriteNbtFile(Path file, Path rewritten) throws IOException {
        NBTTagCompound nbt;
        try (InputStream in = Files.newInputStream(file)) {
            nbt = CompressedStreamTools.readCompressed(in);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        boolean changed = rewriteItems(nbt);
        if (file.getFileName()
            .toString()
            .endsWith("_EnderWorldSavedData.dat")) {
            NBTTagCompound data = nbt.getCompoundTag("data");
            for (String key : VanillaToCCConverter.keys(data)) {
                if (!key.endsWith("_EnderLiquidTankLink") || !data.hasKey(key, NBT.TAG_LIST)) continue;
                NBTTagList links = data.getTagList(key, NBT.TAG_COMPOUND);
                for (int i = 0; i < links.tagCount(); i++) {
                    NBTTagCompound tank = links.getCompoundTagAt(i)
                        .getCompoundTag("k");
                    if (!tank.hasKey("coords", NBT.TAG_LONG)) continue;
                    long coords = tank.getLong("coords");
                    tank.setLong("coords", convert(coords));
                    changed |= tank.getLong("coords") != coords;
                }
            }
        }
        if (changed) {
            Files.createDirectories(rewritten.getParent());
            try (OutputStream out = Files.newOutputStream(rewritten)) {
                CompressedStreamTools.writeCompressed(nbt, out);
            }
        }
        return changed;
    }

    /** A GTNHLib team file: NBT as JSON, with the power failure markers in {@code TeamData."gt.powerfails".blob}. */
    private boolean rewriteTeamFile(Path file, Path rewritten) throws IOException {
        JsonObject team = TEAM_JSON
            .fromJson(new String(Files.readAllBytes(file), StandardCharsets.UTF_8), JsonObject.class);
        if (team == null || !team.has("TeamData")
            || !team.get("TeamData")
                .isJsonObject())
            return false;
        JsonElement powerfails = team.getAsJsonObject("TeamData")
            .get("gt.powerfails");
        if (powerfails == null || !powerfails.isJsonObject()
            || !powerfails.getAsJsonObject()
                .has("blob"))
            return false;
        String blob = powerfails.getAsJsonObject()
            .get("blob")
            .getAsString();
        // a team without markers has an empty blob
        if (blob.isEmpty()) return false;
        int before = report.packedPositions.get();
        String converted = rewritePowerfails(blob);
        if (report.packedPositions.get() == before) return false;
        powerfails.getAsJsonObject()
            .addProperty("blob", converted);
        Files.createDirectories(rewritten.getParent());
        Files.write(
            rewritten,
            TEAM_JSON.toJson(team)
                .getBytes(StandardCharsets.UTF_8));
        return true;
    }

    /**
     * GTPowerfailTracker.PowerfailData: base64 of gzip of: dimension count; per dimension its id and entry count; per
     * entry the packed position, time of last occurrence, owner (two longs), count and machine id.
     */
    private String rewritePowerfails(String blob) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataInputStream in = new DataInputStream(
            new GZIPInputStream(
                new ByteArrayInputStream(
                    Base64.getDecoder()
                        .decode(blob))));
            DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            int dimensions = in.readInt();
            if (dimensions < 0) throw new IOException("Unknown power failure data");
            out.writeInt(dimensions);
            for (int d = 0; d < dimensions; d++) {
                out.writeInt(in.readInt());
                int entries = in.readInt();
                if (entries < 0) throw new IOException("Unknown power failure data");
                out.writeInt(entries);
                for (int e = 0; e < entries; e++) {
                    out.writeLong(convert(in.readLong()));
                    out.writeLong(in.readLong());
                    out.writeLong(in.readLong());
                    out.writeLong(in.readLong());
                    out.writeInt(in.readInt());
                    out.writeInt(in.readInt());
                }
            }
            // anything after the known layout means it is not the known layout
            if (in.read() != -1) throw new IOException("Unknown power failure data");
        }
        return Base64.getEncoder()
            .encodeToString(bytes.toByteArray());
    }

    /** For tests: the entries of a power failure blob as {dimension, packed position} pairs. */
    static List<long[]> readPowerfails(String blob) throws IOException {
        List<long[]> result = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(
            new GZIPInputStream(
                new ByteArrayInputStream(
                    Base64.getDecoder()
                        .decode(blob))))) {
            int dimensions = in.readInt();
            for (int d = 0; d < dimensions; d++) {
                int dimension = in.readInt();
                int entries = in.readInt();
                for (int e = 0; e < entries; e++) {
                    result.add(new long[] { dimension, in.readLong() });
                    in.skipBytes(8 * 3 + 4 * 2);
                }
            }
        }
        return result;
    }
}
