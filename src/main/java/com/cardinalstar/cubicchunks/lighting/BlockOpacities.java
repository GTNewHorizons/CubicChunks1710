package com.cardinalstar.cubicchunks.lighting;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.util.ForgeDirection;

import org.jetbrains.annotations.NotNull;

import com.cardinalstar.cubicchunks.mixin.api.EBSExt;
import com.github.bsideup.jabel.Desugar;

public final class BlockOpacities {

    private static volatile byte[] globalOpacities = null;

    private static final ConcurrentLinkedQueue<OpacityUpdate> globalUpdates = new ConcurrentLinkedQueue<>();

    @Desugar
    private record OpacityUpdate(int blockId, byte opacity) { }

    public static void resetGlobals() {
        globalOpacities = new byte[0];
    }

    public static void flattenGlobals() {
        OpacityUpdate update;

        while ((update = globalUpdates.poll()) != null) {
            if (update.blockId >= globalOpacities.length) {
                //noinspection NonAtomicOperationOnVolatileField
                globalOpacities = resize(globalOpacities, update.blockId + 1);
            }

            globalOpacities[update.blockId] = update.opacity;
        }
    }

    private static byte[] resize(byte[] opacities, int newLength) {
        int oldLength = opacities.length;

        opacities = Arrays.copyOf(opacities, newLength);
        Arrays.fill(opacities, oldLength, newLength, (byte) -1);

        return opacities;
    }

    public static final BlockOpacities TRANSPARENT = new BlockOpacities((byte) 0);
    public static final BlockOpacities OPAQUE = new BlockOpacities((byte) 15);

    private byte[] localOpacities;
    private final byte @NotNull [] ebsOpacityCache;

    /// A bitmask that represents which blocks on the cube's hull could theoretically allow light through (opacity < 15).
    /// Each bit maps to one block. Every 4 longs maps to one side (indexed by [ForgeDirection] ordinal). Opposite sides
    /// share the same face-local layout so that they can be ANDed together directly:
    /// - DOWN/UP: `z << 4 | x`
    /// - NORTH/SOUTH: `y << 4 | x`
    /// - WEST/EAST: `y << 4 | z`
    ///
    /// Unreified blocks are treated as transparent, so a missed reification only costs pruning, never correctness.
    /// ```java
    /// boolean allowsLightThrough = (transferMasks[side * 4 + (faceIndex >>> 6)] & (1L << faceIndex)) != 0;
    /// ```
    private final long[] transferMasks = new long[4 * 6];
    /// Which sides of [#transferMasks] have been fully reified. Once a side is reified, [#updateBlock] keeps it
    /// up to date, so it never needs to be reified again.
    private final boolean[] sideReified = new boolean[6];
    private final boolean[] dirtySides = new boolean[6];
    private final IBlockAccess world;
    private final ExtendedBlockStorage ebs;
    private final int baseX;
    private final int baseY;
    private final int baseZ;
    private final byte opacityOverride;

    private BlockOpacities(byte override) {
        this.world = null;
        this.ebs = null;
        //noinspection DataFlowIssue
        this.ebsOpacityCache = null;
        this.baseX = 0;
        this.baseY = 0;
        this.baseZ = 0;
        this.opacityOverride = override;

        if (override < 15) Arrays.fill(transferMasks, -1L);
    }

    public BlockOpacities(IBlockAccess world, ExtendedBlockStorage ebs, int baseX, int baseY, int baseZ) {
        this.world = world;
        this.ebs = ebs;
        this.ebsOpacityCache = new byte[4096];
        this.baseX = baseX;
        this.baseY = baseY;
        this.baseZ = baseZ;
        this.opacityOverride = -1;

        this.localOpacities = globalOpacities;

        Arrays.fill(transferMasks, -1L);
    }

    private static boolean hasCustomOpacity(Block block) {
        try {
            if (block.getClass().getMethod("func_149717_k", IBlockAccess.class, int.class, int.class, int.class).getDeclaringClass() != Block.class) return true;
            if (block.getClass().getMethod("func_149717_k").getDeclaringClass() != Block.class) return true;
        } catch (Exception e) {
            // do nothing
        }

        try {
            if (block.getClass().getMethod("getLightOpacity", IBlockAccess.class, int.class, int.class, int.class).getDeclaringClass() != Block.class) return true;
            if (block.getClass().getMethod("getLightOpacity").getDeclaringClass() != Block.class) return true;
        } catch (Exception e) {
            // do nothing
        }

        return false;
    }

    /// This method is pulled out of [#fetchOpacity(int, int, int)] so that it can be trivially inlined.
    /// [#fetchOpacity(int, int, int)] is rarely called, so [#getOpacity(int, int, int)] should be fast.
    public byte getOpacity(int x, int y, int z) {
        if (this.opacityOverride != -1) return opacityOverride;

        if (x < 0 || x > 15) return 0;
        if (y < 0 || y > 15) return 0;
        if (z < 0 || z > 15) return 0;

        byte cached = ebsOpacityCache[(y << 8) | (z << 4) | x];

        if (cached != 0) return (byte) (cached - 1);

        byte blockOpacity = fetchOpacity(x, y, z);

        ebsOpacityCache[(y << 8) | (z << 4) | x] = (byte) (blockOpacity + 1);

        updateTransfer(x, y, z, blockOpacity);

        return blockOpacity;
    }

    private byte fetchOpacity(int x, int y, int z) {
        byte blockOpacity;

        if (ebs instanceof EBSExt ext) {
            int blockId = ext.cc$getBlockId(x, y, z);

            if (blockId >= localOpacities.length) {
                // only resize the local array, we don't want to mutate the global array reference here because we'd need a lock to prevent race conditions and that would slow everything down
                localOpacities = resize(localOpacities, blockId + 1);
            }

            blockOpacity = localOpacities[blockId];

            if (blockOpacity == -1) {
                // opacity has not been calculated yet

                Block block = ebs.getBlockByExtId(x, y, z);

                if (hasCustomOpacity(block)) {
                    // method is overridden, can't assume it's constant across all voxels. Cache it for the current EBS, but tell the global array that it's overridden
                    blockOpacity = -2;

                    globalUpdates.add(new OpacityUpdate(blockId, (byte) -2));

                    // this is safe to call, even if we're still using the global array because it just means that other opacity readers will get the value earlier (assuming it gets flushed)
                    localOpacities[blockId] = -2;
                } else {
                    // method is not overridden, we can safely assume it's constant. Cache it in both arrays.
                    blockOpacity = (byte) Math.clamp(block.getLightOpacity(), 0, 15);

                    globalUpdates.add(new OpacityUpdate(blockId, blockOpacity));

                    // this is safe to call, even if we're still using the global array because it just means that other opacity readers will get the value earlier (assuming it gets flushed)
                    localOpacities[blockId] = blockOpacity;
                }
            }

            if (blockOpacity == -2) {
                // method is overridden, can't assume it's constant
                Block block = ebs.getBlockByExtId(x, y, z);

                assert world != null;
                synchronized (world) {
                    blockOpacity = (byte) Math.clamp(block.getLightOpacity(world, baseX + x, baseY + y,baseZ + z), 0, 15);
                }
            }
        } else {
            assert ebs != null;
            Block block = ebs.getBlockByExtId(x, y, z);

            assert world != null;
            synchronized (world) {
                blockOpacity = (byte) Math.clamp(block.getLightOpacity(world, baseX + x, baseY + y, baseZ + z), 0, 15);
            }
        }

        return blockOpacity;
    }

    public void updateBlock(int x, int y, int z) {
        ebsOpacityCache[(y << 8) | (z << 4) | x] = 0;
        getOpacity(x, y, z);

        if (y == 0) dirtySides[DOWN] = true;
        if (y == 15) dirtySides[UP] = true;
        if (z == 0) dirtySides[NORTH] = true;
        if (z == 15) dirtySides[SOUTH] = true;
        if (x == 0) dirtySides[WEST] = true;
        if (x == 15) dirtySides[EAST] = true;
    }

    public void clearDirtySides() {
        Arrays.fill(dirtySides, false);
    }

    public boolean isImmutable() {
        return this == OPAQUE || this == TRANSPARENT;
    }

    public void reifyHull() {
        for (int side = 0; side < 6; side++) {
            reifySide(side);
        }
    }

    /// Computes the opacity of every block on the given side, so that its transfer mask is exact.
    ///
    /// @param side A [ForgeDirection] ordinal
    public void reifySide(int side) {
        if (isImmutable() || sideReified[side]) return;

        for (int a = 0; a < 16; a++) {
            for (int b = 0; b < 16; b++) {
                switch (side) {
                    case DOWN -> getOpacity(b, 0, a);
                    case UP -> getOpacity(b, 15, a);
                    case NORTH -> getOpacity(b, a, 0);
                    case SOUTH -> getOpacity(b, a, 15);
                    case WEST -> getOpacity(0, a, b);
                    case EAST -> getOpacity(15, a, b);
                    default -> throw new IllegalArgumentException("Invalid side: " + side);
                }
            }
        }

        sideReified[side] = true;
    }

    @Override
    public BlockOpacities clone() {
        if (isImmutable()) throw new UnsupportedOperationException("Cannot clone OPAQUE or TRANSPARENT");

        BlockOpacities copy = new BlockOpacities(this.world, this.ebs, this.baseX, this.baseY, this.baseZ);

        System.arraycopy(this.ebsOpacityCache, 0, copy.ebsOpacityCache, 0, this.ebsOpacityCache.length);
        System.arraycopy(this.transferMasks, 0, copy.transferMasks, 0, this.transferMasks.length);
        System.arraycopy(this.sideReified, 0, copy.sideReified, 0, this.sideReified.length);

        return copy;
    }

    private static final int DOWN = 0;
    private static final int UP = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int WEST = 4;
    private static final int EAST = 5;

    /// Updates the transfer bits for every side the block lies on (up to 3 for a corner).
    private void updateTransfer(int x, int y, int z, byte opacity) {
        boolean transparent = opacity < 15;

        if (y == 0) setTransfer(DOWN, (z << 4) | x, transparent);
        if (y == 15) setTransfer(UP, (z << 4) | x, transparent);
        if (z == 0) setTransfer(NORTH, (y << 4) | x, transparent);
        if (z == 15) setTransfer(SOUTH, (y << 4) | x, transparent);
        if (x == 0) setTransfer(WEST, (y << 4) | z, transparent);
        if (x == 15) setTransfer(EAST, (y << 4) | z, transparent);
    }

    private void setTransfer(int side, int faceIndex, boolean transparent) {
        int word = side * 4 + (faceIndex >>> 6);
        // java only uses the low 6 bits of a long shift
        long bit = 1L << faceIndex;

        if (transparent) {
            transferMasks[word] |= bit;
        } else {
            transferMasks[word] &= ~bit;
        }
    }

    /// Checks if light could theoretically pass from this cube's `side` into the neighbouring cube on that side.
    /// Reifies both touching sides if they haven't been already.
    ///
    ///
    /// @param side A [ForgeDirection] ordinal
    public boolean neighbourNeedsFloodFill(BlockOpacities neighbour, int side) {
        // opposite sides only differ in their lowest bit
        int opposite = side ^ 1;

        if (this.dirtySides[side] || neighbour.dirtySides[opposite]) return true;

        this.reifySide(side);
        neighbour.reifySide(opposite);

        for (int i = 0; i < 4; i++) {
            if ((transferMasks[side * 4 + i] & neighbour.transferMasks[opposite * 4 + i]) != 0) return true;
        }

        return false;
    }
}
