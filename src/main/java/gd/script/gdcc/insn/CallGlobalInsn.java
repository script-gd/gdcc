package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Calls a global function with ordered arguments.
///
/// @param <P>          the instruction phase
/// @param result       the destination for the result, if present
/// @param functionName the global function name
/// @param args         the argument list, retained by reference
public record CallGlobalInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String functionName,
        @NotNull List<Operand<P>> args
) implements CallInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_GLOBAL;
    }

    public static CallGlobalInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String functionName,
            @NotNull List<Operand<Lir>> args
    ) {
        return new CallGlobalInsn<>(LirSlot.ofNullableId(resultId), functionName, args);
    }

    public static CallGlobalInsn<Lir> lir(@NotNull String functionName, @NotNull List<Operand<Lir>> args) {
        return lir(null, functionName, args);
    }
}

