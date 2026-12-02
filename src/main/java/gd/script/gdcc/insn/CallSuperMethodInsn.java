package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes the lexical parent method on the indicated receiver.
///
/// @param result the destination for the result, if present
/// @param methodName the method name
/// @param object the object read by the instruction
/// @param args the argument list, retained by reference
public record CallSuperMethodInsn(
        @Nullable Def<Lir> result,
        @NotNull String methodName,
        @NotNull Use<Lir> object,
        @NotNull List<Operand<Lir>> args
) implements CallInstruction<Lir> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_SUPER_METHOD;
    }

    public static CallSuperMethodInsn lir(
            @Nullable String resultId,
            @NotNull String methodName,
            @NotNull String objectId,
            @NotNull List<Operand<Lir>> args
    ) {
        return new CallSuperMethodInsn(LirSlot.ofNullableId(resultId), methodName, new LirSlot(objectId), args);
    }
}

