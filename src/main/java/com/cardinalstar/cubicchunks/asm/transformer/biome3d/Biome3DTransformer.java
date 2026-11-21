package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.launchwrapper.IClassTransformer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import com.cardinalstar.cubicchunks.asm.transformer.biome3d.BiomeGetterCalls.Kind;

/// Rewrites calls to the 2D biome getter (`IBlockAccess.getBiomeGenForCoords(x, z)`) into calls to the 3D getter
/// ([com.cardinalstar.cubicchunks.api.IBiomeAccess3D#getBiomeGenForCoords3D(int, int, int)]) when the matching Y
/// coordinate can be determined with certainty. See [YCoordinateResolver] for the recognised patterns. Calls that
/// can't be resolved are left alone, and keep returning the column's biome.
public class Biome3DTransformer implements IClassTransformer {

    /// Our own classes call the 2D getter deliberately (e.g. as the fallback for the 3D getter), and mixin's classes
    /// never call it.
    private static final String[] EXCLUDED_PACKAGES = { "com.cardinalstar.cubicchunks.", "org.spongepowered.",
        "com.llamalad7.mixinextras." };

    private static final byte[][] MARKERS = toUtf8(BiomeGetterCalls.CONSTANT_POOL_MARKERS);

    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null || isExcluded(transformedName) || !mayCallBiomeGetter(basicClass)) return basicClass;

        try {
            return rewriteClass(transformedName, basicClass);
        } catch (Throwable t) {
            BiomeCallReport.transformFailed(transformedName, t);

            return basicClass;
        }
    }

    private static byte[] rewriteClass(String className, byte[] basicClass) {
        ClassNode node = new ClassNode();
        new ClassReader(basicClass).accept(node, 0);

        boolean changed = false;

        for (MethodNode method : node.methods) {
            changed |= rewriteMethod(className, node.name, method);
        }

        if (!changed) return basicClass;

        // Rewriting only inserts straight-line code, so the existing frames are kept and only the max stack changes
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);

        return writer.toByteArray();
    }

    /// Returns true if the method was changed.
    private static boolean rewriteMethod(String className, String owner, MethodNode method) {
        List<MethodInsnNode> calls = findCalls(className, method);

        if (calls.isEmpty()) return false;

        Frame<SourceValue>[] frames;

        try {
            frames = new Analyzer<>(new SourceInterpreter()).analyze(owner, method);
        } catch (AnalyzerException e) {
            BiomeCallReport.analysisFailed(className, method, e);

            return false;
        }

        YCoordinateResolver resolver = new YCoordinateResolver(method, frames);

        // Resolve every call before changing anything, since the frames are indexed by instruction
        List<MethodInsnNode> resolvedCalls = new ArrayList<>();
        List<InsnList> yLoads = new ArrayList<>();

        for (MethodInsnNode call : calls) {
            InsnList y = resolver.resolve(call);

            if (y == null) {
                BiomeCallReport.skipped(className, method, resolver.describeArguments(call));
                continue;
            }

            resolvedCalls.add(call);
            yLoads.add(y);
        }

        for (int i = 0; i < resolvedCalls.size(); i++) {
            BiomeGetterCalls.rewrite(method.instructions, resolvedCalls.get(i), yLoads.get(i));
        }

        if (!resolvedCalls.isEmpty()) {
            BiomeCallReport.rewritten(className, method, resolvedCalls.size());
        }

        return !resolvedCalls.isEmpty();
    }

    private static List<MethodInsnNode> findCalls(String className, MethodNode method) {
        List<MethodInsnNode> calls = new ArrayList<>();

        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            Kind kind = BiomeGetterCalls.classify(insn);

            if (kind == Kind.BLOCK_ACCESS) {
                calls.add((MethodInsnNode) insn);
            } else if (kind == Kind.UNKNOWN_OWNER) {
                BiomeCallReport.unknownOwner(className, method, (MethodInsnNode) insn);
            }
        }

        return calls;
    }

    private static boolean isExcluded(String className) {
        for (String prefix : EXCLUDED_PACKAGES) {
            if (className.startsWith(prefix)) return true;
        }

        return false;
    }

    /// A cheap check that skips parsing classes that can't contain a call: every call's method name is in the class's
    /// constant pool as UTF-8.
    private static boolean mayCallBiomeGetter(byte[] bytes) {
        for (byte[] marker : MARKERS) {
            if (indexOf(bytes, marker) != -1) return true;
        }

        return false;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer: for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }

            return i;
        }

        return -1;
    }

    private static byte[][] toUtf8(String[] strings) {
        byte[][] bytes = new byte[strings.length][];

        for (int i = 0; i < strings.length; i++) {
            bytes[i] = strings[i].getBytes(StandardCharsets.UTF_8);
        }

        return bytes;
    }
}
