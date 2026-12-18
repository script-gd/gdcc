package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes a class-level method without a receiver value.
///
/// @param <P>        the instruction phase
/// @param result     the destination for the result, if present
/// @param className  the class name used for the operation
/// @param methodName the method name
/// @param args       the argument list, retained by reference
public record CallStaticMethodInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String className,
        @NotNull String methodName,
        @NotNull List<Operand<P>> args
) implements CallInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_STATIC_METHOD;
    }

    public static CallStaticMethodInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String className,
            @NotNull String methodName,
            @NotNull List<Operand<Lir>> args
    ) {
        return new CallStaticMethodInsn<>(LirSlot.ofNullableId(resultId), className, methodName, args);
    }
}

