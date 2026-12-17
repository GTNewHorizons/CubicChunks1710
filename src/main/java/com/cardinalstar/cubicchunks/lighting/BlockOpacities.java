package com.cardinalstar.cubicchunks.lighting;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import com.cardinalstar.cubicchunks.mixin.api.EBSExt;
import com.github.bsideup.jabel.Desugar;
import lombok.SneakyThrows;

public class BlockOpacities {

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

    public static final BlockOpacities TRANSPARENT = new BlockOpacities() {

        @Override
        public byte getOpacity(int x, int y, int z) {
            return 0;
        }
    };

    public static final BlockOpacities OPAQUE = new BlockOpacities() {

        @Override
        public byte getOpacity(int x, int y, int z) {
            return 15;
        }
    };

    private byte[] localOpacities;
    private final byte[] ebsOpacityCache;
    private final IBlockAccess world;
    private final ExtendedBlockStorage ebs;
    private final int baseX;
    private final int baseY;
    private final int baseZ;

    private BlockOpacities() {
        this.world = null;
        this.ebs = null;
        this.ebsOpacityCache = null;
        this.baseX = 0;
        this.baseY = 0;
        this.baseZ = 0;
    }

    public BlockOpacities(IBlockAccess world, ExtendedBlockStorage ebs, int baseX, int baseY, int baseZ) {
        this.world = world;
        this.ebs = ebs;
        this.ebsOpacityCache = new byte[4096];
        this.baseX = baseX;
        this.baseY = baseY;
        this.baseZ = baseZ;

        this.localOpacities = globalOpacities;
    }

    @SneakyThrows
    public byte getOpacity(int x, int y, int z) {
        if (x < 0 || x > 15) return 0;
        if (y < 0 || y > 15) return 0;
        if (z < 0 || z > 15) return 0;

        assert ebsOpacityCache != null;
        byte cached = ebsOpacityCache[(y << 8) | (z << 4) | x];

        if (cached != 0) return (byte) (cached - 1);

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

                boolean overridden = block.getClass().getMethod("getLightOpacity", IBlockAccess.class, int.class, int.class, int.class).getDeclaringClass() != Block.class ||
                    block.getClass().getMethod("getLightOpacity").getDeclaringClass() != Block.class;

                if (overridden) {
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
                    blockOpacity = (byte) Math.clamp(block.getLightOpacity(world, baseX + x, baseY + y ,baseZ + z), 0, 15);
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

        ebsOpacityCache[(y << 8) | (z << 4) | x] = (byte) (blockOpacity + 1);

        return blockOpacity;
    }
}
