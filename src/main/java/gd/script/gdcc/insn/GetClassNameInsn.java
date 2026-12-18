package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record GetClassNameInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> value
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.GET_CLASS_NAME;
    }

    public static GetClassNameInsn<Lir> lir(@Nullable String resultId, @NotNull String id) {
        return new GetClassNameInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(id));
    }
}

