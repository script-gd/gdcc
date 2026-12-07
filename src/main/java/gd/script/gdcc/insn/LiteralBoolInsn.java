package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

public record LiteralBoolInsn<P extends Phase>(
        @Nullable Def<P> result,
        boolean value
) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_BOOL;
    }

    public static LiteralBoolInsn<Lir> lir(@Nullable String resultId, boolean value) {
        return new LiteralBoolInsn<>(LirSlot.ofNullableId(resultId), value);
    }
}
