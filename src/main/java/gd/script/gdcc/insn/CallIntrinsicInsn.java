package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes a compiler intrinsic identified by its name.
///
/// @param <P>           the instruction phase
/// @param result        the destination for the result, if present
/// @param intrinsicName the intrinsic name
/// @param args          the argument list, retained by reference
public record CallIntrinsicInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String intrinsicName,
        @NotNull List<Operand<P>> args
) implements CallInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_INTRINSIC;
    }

    public static CallIntrinsicInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String intrinsicName,
            @NotNull List<Operand<Lir>> args
    ) {
        return new CallIntrinsicInsn<>(LirSlot.ofNullableId(resultId), intrinsicName, args);
    }
}

