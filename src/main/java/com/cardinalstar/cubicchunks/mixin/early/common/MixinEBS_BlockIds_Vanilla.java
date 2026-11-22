package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.cardinalstar.cubicchunks.mixin.api.EBSExt;

@Mixin(ExtendedBlockStorage.class)
public class MixinEBS_BlockIds_Vanilla implements EBSExt {

    @Shadow
    private byte[] blockLSBArray;

    @Shadow
    private NibbleArray blockMSBArray;

    @Override
    public int cc$getBlockId(int x, int y, int z) {
        int id = this.blockLSBArray[x << 8 | y << 4 | z] & 255;

        if (this.blockMSBArray != null) {
            id |= this.blockMSBArray.get(x, y, z) << 8;
        }

        return id;
    }
}
