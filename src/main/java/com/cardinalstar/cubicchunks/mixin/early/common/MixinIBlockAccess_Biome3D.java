package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;

import com.cardinalstar.cubicchunks.api.IBiomeAccess3D;

@Mixin(IBlockAccess.class)
public interface MixinIBlockAccess_Biome3D extends IBiomeAccess3D {
}
