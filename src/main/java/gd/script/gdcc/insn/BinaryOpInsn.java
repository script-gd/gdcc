package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record BinaryOpInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull GodotOperator op,
        @NotNull Use<P> left,
        @NotNull Use<P> right
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.BINARY_OP;
    }

    public static BinaryOpInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull GodotOperator op,
            @NotNull String leftId,
            @NotNull String rightId
    ) {
        return new BinaryOpInsn<>(LirSlot.ofNullableId(resultId), op, new LirSlot(leftId), new LirSlot(rightId));
    }
}

