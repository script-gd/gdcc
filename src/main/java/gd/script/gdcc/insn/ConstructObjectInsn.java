package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record ConstructObjectInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String className
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_OBJECT;
    }

    public static ConstructObjectInsn<Lir> lir(@Nullable String resultId, @NotNull String className) {
        return new ConstructObjectInsn<>(LirSlot.ofNullableId(resultId), className);
    }
}

