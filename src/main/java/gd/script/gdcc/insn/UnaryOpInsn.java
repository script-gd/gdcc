package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record UnaryOpInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull GodotOperator op,
        @NotNull Use<P> operand
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.UNARY_OP;
    }

    public static UnaryOpInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull GodotOperator op,
            @NotNull String operandId
    ) {
        return new UnaryOpInsn<>(LirSlot.ofNullableId(resultId), op, new LirSlot(operandId));
    }
}

