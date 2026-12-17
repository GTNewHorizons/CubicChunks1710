package com.cardinalstar.cubicchunks.util;

import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.IWorldAccess;

public interface IStubWorldAccess extends IWorldAccess {

    @Override
    default void markBlockForUpdate(int x, int y, int z) { }

    @Override
    default void markBlockForRenderUpdate(int x, int y, int z) { }

    @Override
    default void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) { }

    @Override
    default void playSound(String soundName, double x, double y, double z, float volume, float pitch) { }

    @Override
    default void playSoundToNearExcept(EntityPlayer p_85102_1_, String p_85102_2_, double p_85102_3_, double p_85102_5_, double p_85102_7_, float p_85102_9_, float p_85102_10_) { }

    @Override
    default void spawnParticle(String p_72708_1_, double p_72708_2_, double p_72708_4_, double p_72708_6_, double p_72708_8_, double p_72708_10_, double p_72708_12_) { }

    @Override
    default void onEntityCreate(Entity p_72703_1_) { }

    @Override
    default void onEntityDestroy(Entity p_72709_1_) { }

    @Override
    default void playRecord(String p_72702_1_, int p_72702_2_, int p_72702_3_, int p_72702_4_) { }

    @Override
    default void broadcastSound(int p_82746_1_, int p_82746_2_, int p_82746_3_, int p_82746_4_, int p_82746_5_) { }

    @Override
    default void playAuxSFX(EntityPlayer p_72706_1_, int p_72706_2_, int p_72706_3_, int p_72706_4_, int p_72706_5_, int p_72706_6_) { }

    @Override
    default void destroyBlockPartially(int p_147587_1_, int p_147587_2_, int p_147587_3_, int p_147587_4_, int p_147587_5_) { }

    @Override
    default void onStaticEntitiesChanged() { }
}
