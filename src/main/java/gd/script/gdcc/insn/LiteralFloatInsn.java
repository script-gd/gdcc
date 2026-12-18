package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

public record LiteralFloatInsn<P extends Phase>(
        @Nullable Def<P> result,
        double value
) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_FLOAT;
    }

    public static LiteralFloatInsn<Lir> lir(@Nullable String resultId, double value) {
        return new LiteralFloatInsn<>(LirSlot.ofNullableId(resultId), value);
    }
}

