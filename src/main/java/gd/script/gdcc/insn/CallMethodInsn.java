package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes a method on the indicated receiver.
///
/// @param <P>        the instruction phase
/// @param result     the destination for the result, if present
/// @param methodName the method name
/// @param object     the object read by the instruction
/// @param args       the argument list, retained by reference
public record CallMethodInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String methodName,
        @NotNull Use<P> object,
        @NotNull List<Operand<P>> args
) implements CallInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_METHOD;
    }

    public static CallMethodInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String methodName,
            @NotNull String objectId,
            @NotNull List<Operand<Lir>> args
    ) {
        return new CallMethodInsn<>(LirSlot.ofNullableId(resultId), methodName, new LirSlot(objectId), args);
    }
}

