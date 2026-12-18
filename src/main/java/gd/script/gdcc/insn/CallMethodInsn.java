package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes a method on the indicated receiver.
/// In HIR the receiver requires explicit last use (`consume`) or transfer (`take`).
/// The mandatory `post` continues its role; defining it does not end a bare input.
///
/// @param <P>          the instruction phase
/// @param returnResult the destination for the returned value, if retained
/// @param post         the post-call receiver for HIR, absent in LIR
/// @param methodName   the method name
/// @param object       the receiver read by the instruction
/// @param args         the argument list, retained by reference
public record CallMethodInsn<P extends Phase>(
        @Nullable Def<P> returnResult,
        @Nullable Def<P> post,
        @NotNull String methodName,
        @NotNull Use<P> object,
        @NotNull List<Operand<P>> args
) implements CallInstruction<P>, HirInstruction<P> {

    public CallMethodInsn {
        if (post != null && !(post instanceof HirDef)) {
            throw new IllegalArgumentException("A call receiver result must be a HIR definition");
        }
    }

    @Override
    public @Nullable Def<P> result() {
        if (returnResult != null && post != null) {
            throw new IllegalStateException("A multi-result instruction has no single result; use results()");
        }
        return post == null ? returnResult : post;
    }

    @Override
    public @NotNull List<Def<P>> results() {
        return returnResult == null || post == null
                ? HirInstruction.super.results()
                : List.of(returnResult, post);
    }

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
        return new CallMethodInsn<>(LirSlot.ofNullableId(resultId), null, methodName, new LirSlot(objectId), args);
    }
}

