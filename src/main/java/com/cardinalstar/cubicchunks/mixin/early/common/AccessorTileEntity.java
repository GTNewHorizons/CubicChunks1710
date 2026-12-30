package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.tileentity.TileEntity;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TileEntity.class)
public interface AccessorTileEntity {

    /** Unlike {@link TileEntity#invalidate()}, this doesn't tell the tile entity that its block was removed. */
    @Accessor("tileEntityInvalid")
    void setInvalid(boolean invalid);
}
