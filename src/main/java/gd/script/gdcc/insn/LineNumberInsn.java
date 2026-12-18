package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

public record LineNumberInsn<P extends Phase>(int lineNumber) implements MiscInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LINE_NUMBER;
    }

    public static LineNumberInsn<Lir> lir(int lineNumber) {
        return new LineNumberInsn<>(lineNumber);
    }
}

