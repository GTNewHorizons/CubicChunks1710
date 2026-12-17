package com.cardinalstar.testfixtures.biome3d;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.biome.BiomeGenBase;

/// A tile entity biome getter call for Biome3DTransformerTest. See [BiomeCallFixtures] for the naming convention.
@SuppressWarnings("unused")
public class BiomeCallTileFixture extends TileEntity {

    public BiomeGenBase rewrittenOwnCoordinates() {
        return worldObj.getBiomeGenForCoords(xCoord, zCoord);
    }

    public BiomeGenBase rewrittenOtherTileCoordinates(TileEntity other) {
        return worldObj.getBiomeGenForCoords(other.xCoord + 1, other.zCoord);
    }

    public BiomeGenBase keptMixedTiles(TileEntity other) {
        return worldObj.getBiomeGenForCoords(xCoord, other.zCoord);
    }
}
