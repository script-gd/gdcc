package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Constructs a callable from ordered captures.
///
/// @param result the destination for the result, if present
/// @param lambdaName the identity of the lambda function
/// @param captures the ordered captures, snapshotted on construction
public record ConstructLambdaInsn(
        @Nullable Def<Lir> result,
        @NotNull String lambdaName,
        @NotNull List<Operand<Lir>> captures
) implements ConstructionInstruction<Lir> {

    public ConstructLambdaInsn {
        lambdaName = StringUtil.requireNonBlank(lambdaName, "lambdaName");
        captures = List.copyOf(Objects.requireNonNull(captures, "captures must not be null"));
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_LAMBDA;
    }

    public static ConstructLambdaInsn lir(
            @Nullable String resultId,
            @NotNull String lambdaName,
            @NotNull List<Operand<Lir>> captures
    ) {
        return new ConstructLambdaInsn(LirSlot.ofNullableId(resultId), lambdaName, captures);
    }
}

