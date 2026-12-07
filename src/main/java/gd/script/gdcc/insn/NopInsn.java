package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

public final class NopInsn<P extends Phase> implements MiscInstruction<P>, HirInstruction<P> {
    public NopInsn() {
    }

    public static NopInsn<Lir> lir() {
        return new NopInsn<>();
    }

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.NOP;
    }
}

