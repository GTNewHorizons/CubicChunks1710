package com.cardinalstar.cubicchunks.mixin.early.common;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.cardinalstar.cubicchunks.mixin.api.ICubicWorldInternal;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;

@Mixin(World.class)
public abstract class MixinWorld_UnloadedTileEntities implements ICubicWorldInternal {

    @Shadow
    public List<TileEntity> loadedTileEntityList;

    /**
     * Not vanilla's own list ({@code func_147457_a}): mods also put tile entities there that only stop ticking and stay
     * in the world.
     */
    @Unique
    private List<TileEntity> cubicchunks$unloadedTileEntities = new ArrayList<>();

    @Override
    public void unloadTileEntities(Collection<TileEntity> tileEntities) {
        cubicchunks$unloadedTileEntities.addAll(tileEntities);
    }

    /**
     * Mods keep neighbouring tile entities while {@link TileEntity#isInvalid()} is false and go on moving items into
     * them after their cube was saved and unloaded. That needs a chunk border in vanilla, but happens every 16 blocks
     * of height here. Vanilla also drops the unloaded ones only after everything was updated once more.
     */
    @Inject(method = "updateEntities", at = @At("HEAD"))
    private void dropUnloadedTileEntities(CallbackInfo ci) {
        if (cubicchunks$unloadedTileEntities.isEmpty()) return;

        List<TileEntity> unloaded = cubicchunks$unloadedTileEntities;
        cubicchunks$unloadedTileEntities = new ArrayList<>();

        for (TileEntity tile : unloaded) {
            tile.onChunkUnload();
            ((AccessorTileEntity) tile).setInvalid(true);
        }
        loadedTileEntityList.removeAll(new ReferenceOpenHashSet<>(unloaded));
    }
}
