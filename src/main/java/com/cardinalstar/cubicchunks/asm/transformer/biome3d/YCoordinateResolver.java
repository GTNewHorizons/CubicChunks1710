package com.cardinalstar.cubicchunks.asm.transformer.biome3d;

import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;
import org.objectweb.asm.util.Printer;

import com.cardinalstar.cubicchunks.asm.transformer.biome3d.CoordinateFields.Axis;

/// Works out which Y coordinate belongs with the X and Z passed to a 2D biome getter call, by looking at where X and Z
/// came from. It only recognises a few unambiguous patterns, and gives up on anything else:
///
/// - X and Z are int parameters with an int parameter between them, e.g. `(World world, int x, int y, int z)`. Y is
/// the middle parameter.
/// - X and Z are a tile entity's `xCoord`/`zCoord`. Y is its `yCoord`.
/// - X and Z are an entity's `posX`/`posZ`, floored or cast to an int. Y is its `posY`, converted the same way.
///
/// X and Z may also have an offset added (or subtracted, for the left operand), as in `x + dx`. The offset is treated
/// as horizontal, so Y is not offset.
///
/// Every value involved must be unchanged between where X and Z were read and the call, so that Y comes from the same
/// object or the same parameter values.
final class YCoordinateResolver {

    private final MethodNode method;
    private final Frame<SourceValue>[] frames;
    private final boolean[] intParameterSlots;

    /// Assumption: `frames` is the result of analysing `method` with a
    /// [org.objectweb.asm.tree.analysis.SourceInterpreter], and `method` hasn't been modified since.
    YCoordinateResolver(MethodNode method, Frame<SourceValue>[] frames) {
        this.method = method;
        this.frames = frames;
        this.intParameterSlots = findIntParameterSlots(method);
    }

    /// Returns instructions that push the Y coordinate for a biome getter call, or null if it can't be determined.
    @Nullable
    InsnList resolve(MethodInsnNode call) {
        Frame<SourceValue> frame = frameAt(call);

        // Unreachable code is never analysed
        if (frame == null) return null;

        AbstractInsnNode x = singleSource(frame.getStack(frame.getStackSize() - 2));
        AbstractInsnNode z = singleSource(frame.getStack(frame.getStackSize() - 1));

        if (x == null || z == null) return null;

        InsnList y = fromParameters(x, z, frame);

        if (y == null) y = fromFields(x, z, frame);

        return y;
    }

    /// Describes where a call's X and Z arguments came from, for reporting calls that couldn't be resolved.
    String describeArguments(MethodInsnNode call) {
        Frame<SourceValue> frame = frameAt(call);

        if (frame == null) return "unreachable";

        return "x from " + describe(frame.getStack(frame.getStackSize() - 2))
            + ", z from "
            + describe(frame.getStack(frame.getStackSize() - 1));
    }

    @Nullable
    private InsnList fromParameters(AbstractInsnNode x, AbstractInsnNode z, Frame<SourceValue> callFrame) {
        AbstractInsnNode xLoad = stripOffset(x, insn -> parameterSlot(insn) != -1);
        AbstractInsnNode zLoad = stripOffset(z, insn -> parameterSlot(insn) != -1);

        if (xLoad == null || zLoad == null) return null;

        int xSlot = parameterSlot(xLoad);
        int ySlot = xSlot + 1;

        if (parameterSlot(zLoad) != xSlot + 2) return null;
        if (!isIntParameter(ySlot) || !isUnmodified(callFrame, ySlot)) return null;

        InsnList y = new InsnList();
        y.add(new VarInsnNode(Opcodes.ILOAD, ySlot));

        return y;
    }

    @Nullable
    private InsnList fromFields(AbstractInsnNode x, AbstractInsnNode z, Frame<SourceValue> callFrame) {
        AbstractInsnNode xLeaf = stripOffset(x, insn -> readCoordinate(insn, Axis.X) != null);
        AbstractInsnNode zLeaf = stripOffset(z, insn -> readCoordinate(insn, Axis.Z) != null);

        if (xLeaf == null || zLeaf == null) return null;

        CoordinateRead xRead = readCoordinate(xLeaf, Axis.X);
        CoordinateRead zRead = readCoordinate(zLeaf, Axis.Z);

        // Both are non-null, since stripOffset only returns instructions that passed the predicate
        assert xRead != null && zRead != null;

        if (xRead.fields != zRead.fields || xRead.receiverSlot != zRead.receiverSlot) return null;
        if (!sameConversion(xRead.conversion, zRead.conversion)) return null;
        if (!receiverUnchanged(xRead, callFrame) || !receiverUnchanged(zRead, callFrame)) return null;

        InsnList y = new InsnList();
        y.add(new VarInsnNode(Opcodes.ALOAD, xRead.receiverSlot));
        y.add(
            new FieldInsnNode(
                Opcodes.GETFIELD,
                xRead.field.owner,
                xRead.fields.yNameFor(xRead.field.name),
                xRead.fields.desc));

        if (xRead.conversion != null) {
            y.add(xRead.conversion.clone(null));
        }

        return y;
    }

    /// A read of an X or Z coordinate field from an object in a local variable, optionally converted to an int.
    private static final class CoordinateRead {

        final CoordinateFields fields;
        final FieldInsnNode field;
        final VarInsnNode receiverLoad;
        final int receiverSlot;
        @Nullable
        final AbstractInsnNode conversion;

        CoordinateRead(CoordinateFields fields, FieldInsnNode field, VarInsnNode receiverLoad,
            @Nullable AbstractInsnNode conversion) {
            this.fields = fields;
            this.field = field;
            this.receiverLoad = receiverLoad;
            this.receiverSlot = receiverLoad.var;
            this.conversion = conversion;
        }
    }

    /// Matches `local.field` or, for double fields, `floor_double(local.field)` / `(int) local.field`.
    @Nullable
    private CoordinateRead readCoordinate(AbstractInsnNode insn, Axis axis) {
        AbstractInsnNode conversion = null;
        AbstractInsnNode read = insn;

        if (isIntConversion(insn)) {
            conversion = insn;
            read = singleSource(stackTop(frameAt(insn)));
        }

        if (!(read instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD) return null;

        CoordinateFields fields = CoordinateFields.of(field.name, field.desc, axis);

        if (fields == null || fields.isDouble() != (conversion != null)) return null;

        if (!(singleSource(stackTop(frameAt(field))) instanceof VarInsnNode receiver)) return null;
        if (receiver.getOpcode() != Opcodes.ALOAD) return null;

        return new CoordinateRead(fields, field, receiver, conversion);
    }

    /// True if the local holding the object is the same at the call as where the coordinate was read.
    private boolean receiverUnchanged(CoordinateRead read, Frame<SourceValue> callFrame) {
        Frame<SourceValue> loadFrame = frameAt(read.receiverLoad);

        return loadFrame != null && loadFrame.getLocal(read.receiverSlot)
            .equals(callFrame.getLocal(read.receiverSlot));
    }

    private static boolean isIntConversion(AbstractInsnNode insn) {
        if (insn.getOpcode() == Opcodes.D2I) return true;

        return insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
            && "net/minecraft/util/MathHelper".equals(call.owner)
            && ("floor_double".equals(call.name) || "func_76128_c".equals(call.name))
            && "(D)I".equals(call.desc);
    }

    private static boolean sameConversion(@Nullable AbstractInsnNode a, @Nullable AbstractInsnNode b) {
        if (a == null || b == null) return a == b;

        return a.getOpcode() == b.getOpcode();
    }

    /// Returns the slot of an unmodified int parameter that `insn` loads, or -1.
    private int parameterSlot(AbstractInsnNode insn) {
        if (!(insn instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ILOAD) return -1;
        if (!isIntParameter(load.var)) return -1;

        Frame<SourceValue> frame = frameAt(load);

        return frame != null && isUnmodified(frame, load.var) ? load.var : -1;
    }

    private boolean isIntParameter(int slot) {
        return slot < intParameterSlots.length && intParameterSlots[slot];
    }

    /// A local that was never stored to still holds the value it had on method entry, which has no source
    /// instructions.
    private static boolean isUnmodified(Frame<SourceValue> frame, int slot) {
        return frame.getLocal(slot).insns.isEmpty();
    }

    /// Returns `insn` if it matches, or the operand of an offset (`a + b` or `a - b`) that matches. Only the left
    /// operand of a subtraction is considered, since `offset - x` mirrors the coordinate.
    @Nullable
    private AbstractInsnNode stripOffset(AbstractInsnNode insn, Predicate<AbstractInsnNode> matches) {
        if (matches.test(insn)) return insn;

        int opcode = insn.getOpcode();

        if (opcode != Opcodes.IADD && opcode != Opcodes.ISUB) return null;

        Frame<SourceValue> frame = frameAt(insn);

        if (frame == null) return null;

        AbstractInsnNode left = singleSource(frame.getStack(frame.getStackSize() - 2));
        AbstractInsnNode right = singleSource(frame.getStack(frame.getStackSize() - 1));

        if (left != null && matches.test(left)) return left;
        if (opcode == Opcodes.IADD && right != null && matches.test(right)) return right;

        return null;
    }

    @Nullable
    private Frame<SourceValue> frameAt(AbstractInsnNode insn) {
        return frames[method.instructions.indexOf(insn)];
    }

    @Nullable
    private static SourceValue stackTop(@Nullable Frame<SourceValue> frame) {
        if (frame == null || frame.getStackSize() == 0) return null;

        return frame.getStack(frame.getStackSize() - 1);
    }

    /// Returns the instruction that produced a value, or null if there were several (e.g. from different branches).
    @Nullable
    private static AbstractInsnNode singleSource(@Nullable SourceValue value) {
        if (value == null || value.insns.size() != 1) return null;

        return value.insns.iterator()
            .next();
    }

    private static boolean[] findIntParameterSlots(MethodNode method) {
        boolean[] slots = new boolean[method.maxLocals];
        int slot = (method.access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;

        for (Type arg : Type.getArgumentTypes(method.desc)) {
            if (arg.getSort() == Type.INT && slot < slots.length) slots[slot] = true;

            slot += arg.getSize();
        }

        return slots;
    }

    private static String describe(SourceValue value) {
        if (value.insns.size() != 1) return value.insns.size() + " sources";

        AbstractInsnNode insn = value.insns.iterator()
            .next();
        String opcode = insn.getOpcode() >= 0 ? Printer.OPCODES[insn.getOpcode()] : "?";

        if (insn instanceof VarInsnNode var) return opcode + " " + var.var;
        if (insn instanceof FieldInsnNode field) return opcode + " " + field.owner + "." + field.name;
        if (insn instanceof MethodInsnNode call) return opcode + " " + call.owner + "." + call.name;

        return opcode;
    }
}
