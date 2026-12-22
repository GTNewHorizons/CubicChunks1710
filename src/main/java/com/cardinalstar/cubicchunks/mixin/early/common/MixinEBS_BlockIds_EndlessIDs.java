package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;

import com.cardinalstar.cubicchunks.mixin.api.EBSExt;
import com.falsepattern.endlessids.mixin.helpers.SubChunkBlockHook;

@Mixin(ExtendedBlockStorage.class)
public class MixinEBS_BlockIds_EndlessIDs implements EBSExt {

    @Override
    public int cc$getBlockId(int x, int y, int z) {
        // EndlessIDs splits the ID across extra nibble/byte arrays and packs them back together in eid$getID
        return ((SubChunkBlockHook) this).eid$getID(x, y, z);
    }
}
