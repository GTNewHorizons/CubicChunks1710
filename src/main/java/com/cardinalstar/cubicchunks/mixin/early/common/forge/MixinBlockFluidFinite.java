package com.cardinalstar.cubicchunks.mixin.early.common.forge;

import net.minecraft.world.World;
import net.minecraftforge.fluids.BlockFluidFinite;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import com.cardinalstar.cubicchunks.world.ICubicWorld;
import com.llamalad7.mixinextras.sugar.Local;

@Mixin(value = BlockFluidFinite.class, remap = false)
public abstract class MixinBlockFluidFinite {

    /** Fluids only drain out of the world at its bottom. */
    @ModifyConstant(
        method = "tryToFlowVerticallyInto",
        constant = @Constant(expandZeroConditions = Constant.Condition.LESS_THAN_ZERO, intValue = 0, ordinal = 0),
        require = 1)
    private int lowestFlowHeight(int zero, @Local(argsOnly = true) World world) {
        return ((ICubicWorld) world).getMinHeight();
    }
}
