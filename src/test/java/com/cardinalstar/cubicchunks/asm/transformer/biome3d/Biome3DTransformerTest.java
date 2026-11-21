package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import com.cardinalstar.testfixtures.biome3d.BiomeCallFixtures;
import com.cardinalstar.testfixtures.biome3d.BiomeCallTileFixture;

public class Biome3DTransformerTest {

    private static final String GETTER_3D = "getBiomeGenForCoords3D";

    @Test
    public void rewritesOnlyRecognisedCalls() throws IOException {
        assertFixtureMethods(transform(BiomeCallFixtures.class));
        assertFixtureMethods(transform(BiomeCallTileFixture.class));
    }

    @Test
    public void blockParametersLoadMiddleParameter() throws IOException {
        MethodNode method = method(transform(BiomeCallFixtures.class), "rewrittenBlockParameters");
        List<AbstractInsnNode> yLoad = yLoad(method);

        Assertions.assertEquals(1, yLoad.size());
        Assertions.assertEquals(
            Opcodes.ILOAD,
            yLoad.get(0)
                .getOpcode());
        Assertions.assertEquals(2, ((VarInsnNode) yLoad.get(0)).var);
    }

    @Test
    public void instanceMethodParametersSkipThis() throws IOException {
        MethodNode method = method(transform(BiomeCallFixtures.class), "rewrittenInstanceBlockParameters");

        Assertions.assertEquals(3, ((VarInsnNode) yLoad(method).get(0)).var);
    }

    @Test
    public void entityPositionIsConvertedLikeX() throws IOException {
        ClassNode node = transform(BiomeCallFixtures.class);

        List<AbstractInsnNode> floor = yLoad(method(node, "rewrittenEntityFloor"));

        Assertions.assertEquals(1, ((VarInsnNode) floor.get(0)).var);
        Assertions.assertEquals("posY", ((FieldInsnNode) floor.get(1)).name);
        Assertions.assertEquals("floor_double", ((MethodInsnNode) floor.get(2)).name);

        List<AbstractInsnNode> cast = yLoad(method(node, "rewrittenEntityCast"));

        Assertions.assertEquals("posY", ((FieldInsnNode) cast.get(1)).name);
        Assertions.assertEquals(
            Opcodes.D2I,
            cast.get(2)
                .getOpcode());
    }

    @Test
    public void tileEntityLoadsYCoordFromSameTile() throws IOException {
        ClassNode node = transform(BiomeCallTileFixture.class);

        List<AbstractInsnNode> own = yLoad(method(node, "rewrittenOwnCoordinates"));

        Assertions.assertEquals(0, ((VarInsnNode) own.get(0)).var);
        Assertions.assertEquals("yCoord", ((FieldInsnNode) own.get(1)).name);

        List<AbstractInsnNode> other = yLoad(method(node, "rewrittenOtherTileCoordinates"));

        Assertions.assertEquals(1, ((VarInsnNode) other.get(0)).var);
        Assertions.assertEquals("yCoord", ((FieldInsnNode) other.get(1)).name);
    }

    @Test
    public void rewrittenClassesPassVerification() throws Exception {
        assertVerifies(BiomeCallFixtures.class);
        assertVerifies(BiomeCallTileFixture.class);
    }

    @Test
    public void excludedClassesAreUntouched() throws IOException {
        byte[] original = read(BiomeCallFixtures.class);
        byte[] result = new Biome3DTransformer()
            .transform("com.cardinalstar.cubicchunks.Foo", "com.cardinalstar.cubicchunks.Foo", original);

        Assertions.assertSame(original, result);
    }

    private static void assertFixtureMethods(ClassNode node) {
        for (MethodNode method : node.methods) {
            int calls2D = 0, calls3D = 0;

            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode call)) continue;

                if (call.name.equals("getBiomeGenForCoords")) calls2D++;
                if (call.name.equals(GETTER_3D)) calls3D++;
            }

            if (method.name.startsWith("rewritten")) {
                Assertions.assertEquals(0, calls2D, method.name + " still calls the 2D getter");
                Assertions.assertEquals(1, calls3D, method.name + " should call the 3D getter once");
            } else if (method.name.startsWith("kept")) {
                Assertions.assertEquals(1, calls2D, method.name + " should still call the 2D getter");
                Assertions.assertEquals(0, calls3D, method.name + " should not call the 3D getter");
            }
        }
    }

    /// Returns the instructions inserted to load Y: everything between the Z argument and the SWAP before the 3D call.
    private static List<AbstractInsnNode> yLoad(MethodNode method) {
        AbstractInsnNode call = null;

        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode m && m.name.equals(GETTER_3D)) call = insn;
        }

        Assertions.assertNotNull(call, method.name + " has no 3D getter call");

        AbstractInsnNode swap = call.getPrevious();

        Assertions.assertEquals(Opcodes.SWAP, swap.getOpcode());

        // The Y load is a receiver load, an optional field read and an optional conversion: at most 3 instructions,
        // starting with a local variable load
        List<AbstractInsnNode> insns = new ArrayList<>();
        AbstractInsnNode insn = swap.getPrevious();

        while (insns.size() < 3 && insn != null) {
            insns.add(0, insn);

            if (insn instanceof VarInsnNode) break;

            insn = insn.getPrevious();
        }

        return insns;
    }

    private static MethodNode method(ClassNode node, String name) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name)) return method;
        }

        throw new AssertionError("No method " + name);
    }

    private static ClassNode transform(Class<?> clazz) throws IOException {
        ClassNode node = new ClassNode();
        new ClassReader(transformBytes(clazz)).accept(node, 0);

        return node;
    }

    private static byte[] transformBytes(Class<?> clazz) throws IOException {
        return new Biome3DTransformer().transform(clazz.getName(), clazz.getName(), read(clazz));
    }

    private static byte[] read(Class<?> clazz) throws IOException {
        try (InputStream in = clazz.getResourceAsStream(
            "/" + clazz.getName()
                .replace('.', '/') + ".class")) {
            Assertions.assertNotNull(in);

            return IOUtils.toByteArray(in);
        }
    }

    /// Defines the transformed class in its own class loader, which makes the JVM verify its bytecode.
    private static void assertVerifies(Class<?> clazz) throws Exception {
        byte[] bytes = transformBytes(clazz);

        ClassLoader loader = new ClassLoader(Biome3DTransformerTest.class.getClassLoader()) {

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(clazz.getName())) return super.loadClass(name, resolve);

                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);

                    return loaded != null ? loaded : defineClass(name, bytes, 0, bytes.length);
                }
            }
        };

        Class<?> loaded = Class.forName(clazz.getName(), true, loader);

        Assertions.assertNotSame(clazz, loaded);
    }
}
