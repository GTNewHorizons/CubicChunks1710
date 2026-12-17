package com.cardinalstar.cubicchunks.mixin.early.common;

import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;

import com.cardinalstar.cubicchunks.api.CCAPI;
import com.cardinalstar.cubicchunks.api.IBiomeAccess3D;

@Mixin(World.class)
public abstract class MixinWorld_Biome3D implements IBiomeAccess3D {

    @Override
    public @NotNull BiomeGenBase getBiomeGenForCoords3D(int x, int y, int z) {
        return CCAPI.getBiome3D((World) (Object) this, x, y, z);
    }
}
