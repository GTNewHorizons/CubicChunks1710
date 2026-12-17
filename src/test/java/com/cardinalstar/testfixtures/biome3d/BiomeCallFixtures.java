package com.cardinalstar.testfixtures.biome3d;

import net.minecraft.entity.Entity;
import net.minecraft.util.MathHelper;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

/// Biome getter calls for Biome3DTransformerTest. Methods prefixed with `rewritten` must be rewritten to the 3D
/// getter, and methods prefixed with `kept` must be left alone. This lives outside the mod's package because the
/// transformer skips the mod's own classes.
@SuppressWarnings({ "unused", "ParameterCanBeLocal" })
public class BiomeCallFixtures {

    public static BiomeGenBase rewrittenBlockParameters(World world, int x, int y, int z) {
        return world.getBiomeGenForCoords(x, z);
    }

    public BiomeGenBase rewrittenInstanceBlockParameters(IBlockAccess access, int x, int y, int z) {
        return access.getBiomeGenForCoords(x, z);
    }

    public static int rewrittenNeighbourOffsets(IBlockAccess access, int x, int y, int z) {
        int sum = 0;

        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                sum += access.getBiomeGenForCoords(x + dx, z - dz).biomeID;
            }
        }

        return sum;
    }

    public static BiomeGenBase rewrittenEntityFloor(World world, Entity entity) {
        return world.getBiomeGenForCoords(MathHelper.floor_double(entity.posX), MathHelper.floor_double(entity.posZ));
    }

    public static BiomeGenBase rewrittenEntityCast(World world, Entity entity) {
        return world.getBiomeGenForCoords((int) entity.posX, (int) entity.posZ);
    }

    public static BiomeGenBase keptReassignedY(World world, int x, int y, int z) {
        y = 64;
        return world.getBiomeGenForCoords(x, z);
    }

    public static BiomeGenBase keptSwappedAxes(World world, int x, int y, int z) {
        return world.getBiomeGenForCoords(z, x);
    }

    public static BiomeGenBase keptNoY(World world, int x, int z) {
        return world.getBiomeGenForCoords(x, z);
    }

    public static BiomeGenBase keptMirroredOffset(World world, int x, int y, int z) {
        return world.getBiomeGenForCoords(16 - x, z);
    }

    public static BiomeGenBase keptBranchingSource(World world, int x, int y, int z, boolean flag) {
        int bx = flag ? x : z;
        return world.getBiomeGenForCoords(bx, z);
    }

    public static BiomeGenBase keptDifferentEntities(World world, Entity a, Entity b) {
        return world.getBiomeGenForCoords(MathHelper.floor_double(a.posX), MathHelper.floor_double(b.posZ));
    }

    public static BiomeGenBase keptReassignedEntity(World world, Entity entity, Entity other) {
        int bx = MathHelper.floor_double(entity.posX);
        entity = other;
        return world.getBiomeGenForCoords(bx, MathHelper.floor_double(entity.posZ));
    }

    public static BiomeGenBase keptMixedConversions(World world, Entity entity) {
        return world.getBiomeGenForCoords((int) entity.posX, MathHelper.floor_double(entity.posZ));
    }
}
