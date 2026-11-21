package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/// Logs what [Biome3DTransformer] did with each 2D biome getter call, so that calls it couldn't rewrite can be found
/// and handled with mixins or new patterns. Enabled with `-Dcubicchunks.biome3d.report=true`; errors are always
/// logged.
final class BiomeCallReport {

    private static final Logger LOGGER = LogManager.getLogger("CubicChunks/Biome3D");

    private static final boolean ENABLED = Boolean.getBoolean("cubicchunks.biome3d.report");

    private BiomeCallReport() {}

    static void rewritten(String className, MethodNode method, int count) {
        if (!ENABLED) return;

        LOGGER.info("Rewrote {} biome call(s) in {}.{}{}", count, className, method.name, method.desc);
    }

    static void skipped(String className, MethodNode method, String reason) {
        if (!ENABLED) return;

        LOGGER.info("Left 2D biome call in {}.{}{}: {}", className, method.name, method.desc, reason);
    }

    static void unknownOwner(String className, MethodNode method, MethodInsnNode call) {
        if (!ENABLED) return;

        LOGGER.info(
            "Left possible 2D biome call on {} in {}.{}{}: owner is not a known IBlockAccess",
            call.owner,
            className,
            method.name,
            method.desc);
    }

    static void analysisFailed(String className, MethodNode method, Throwable cause) {
        if (!ENABLED) return;

        LOGGER.info("Could not analyse {}.{}{}: {}", className, method.name, method.desc, cause.toString());
    }

    static void transformFailed(String className, Throwable cause) {
        LOGGER.error("Could not rewrite biome calls in {}, leaving it unchanged", className, cause);
    }
}
