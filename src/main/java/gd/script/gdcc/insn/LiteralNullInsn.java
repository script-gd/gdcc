package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

public record LiteralNullInsn<P extends Phase>(
        @Nullable Def<P> result) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_NULL;
    }

    public static LiteralNullInsn<Lir> lir(@Nullable String resultId) {
        return new LiteralNullInsn<>(LirSlot.ofNullableId(resultId));
    }
}

