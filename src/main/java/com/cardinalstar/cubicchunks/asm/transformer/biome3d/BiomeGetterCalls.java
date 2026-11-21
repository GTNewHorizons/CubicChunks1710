package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

/// Recognises calls to the 2D biome getter, and turns them into calls to the 3D one.
final class BiomeGetterCalls {

    enum Kind {
        /// Not a call to the 2D biome getter.
        NONE,
        /// A call to the 2D biome getter on a known [net.minecraft.world.IBlockAccess] type.
        BLOCK_ACCESS,
        /// A method with the biome getter's name and descriptor on a type that may or may not be an
        /// [net.minecraft.world.IBlockAccess]. These are never rewritten.
        UNKNOWN_OWNER,
    }

    /// The MCP name (dev) and SRG name (production, after FML's deobfuscation transformer).
    private static final Set<String> NAMES = new HashSet<>(Arrays.asList("getBiomeGenForCoords", "func_72807_a"));

    private static final String DESC = "(II)Lnet/minecraft/world/biome/BiomeGenBase;";

    /// Types that are known to implement [net.minecraft.world.IBlockAccess]. Callers may use a subclass as the owner,
    /// but checking the hierarchy would require loading classes during transformation.
    private static final Set<String> BLOCK_ACCESS_OWNERS = new HashSet<>(
        Arrays.asList(
            "net/minecraft/world/IBlockAccess",
            "net/minecraft/world/World",
            "net/minecraft/world/WorldServer",
            "net/minecraft/world/WorldServerMulti",
            "net/minecraft/client/multiplayer/WorldClient",
            "net/minecraft/world/ChunkCache"));

    /// Forge's `WorldProvider.getBiomeGenForCoords(II)` shares the MCP name and descriptor, but isn't a block access.
    private static final String WORLD_PROVIDER = "net/minecraft/world/WorldProvider";

    private static final String BIOME_ACCESS_3D = "com/cardinalstar/cubicchunks/api/IBiomeAccess3D";
    private static final String GETTER_3D = "getBiomeGenForCoords3D";
    private static final String GETTER_3D_DESC = "(III)Lnet/minecraft/world/biome/BiomeGenBase;";

    /// Names that a class must contain for it to possibly call the biome getter.
    static final String[] CONSTANT_POOL_MARKERS = NAMES.toArray(new String[0]);

    private BiomeGetterCalls() {}

    static Kind classify(AbstractInsnNode insn) {
        if (!(insn instanceof MethodInsnNode call)) return Kind.NONE;
        if (call.getOpcode() != Opcodes.INVOKEVIRTUAL && call.getOpcode() != Opcodes.INVOKEINTERFACE) return Kind.NONE;
        if (!NAMES.contains(call.name) || !DESC.equals(call.desc)) return Kind.NONE;

        if (BLOCK_ACCESS_OWNERS.contains(call.owner)) return Kind.BLOCK_ACCESS;
        if (WORLD_PROVIDER.equals(call.owner)) return Kind.NONE;

        return Kind.UNKNOWN_OWNER;
    }

    /// Replaces a 2D getter call with a call to [com.cardinalstar.cubicchunks.api.IBiomeAccess3D]'s 3D getter.
    ///
    /// Assumption: `call` was classified as [Kind#BLOCK_ACCESS], and `loadY` pushes a single int without touching the
    /// rest of the stack. The 2D call's arguments are already on the stack as `access, x, z`, so Y is pushed after them
    /// and swapped into place. The inserted code has no branches, so the method's stack map frames stay valid.
    static void rewrite(InsnList instructions, MethodInsnNode call, InsnList loadY) {
        instructions.insertBefore(call, loadY);
        instructions.insertBefore(call, new InsnNode(Opcodes.SWAP));
        instructions
            .set(call, new MethodInsnNode(Opcodes.INVOKEINTERFACE, BIOME_ACCESS_3D, GETTER_3D, GETTER_3D_DESC, true));
    }
}
