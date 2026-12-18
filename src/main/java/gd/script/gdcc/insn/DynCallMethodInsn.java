package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Invokes a late-bound Variant or Object method with the original receiver effects.
/// As for [CallMethodInsn], the lifetime contract requires `consume` or `take` on the
/// receiver. A plain read does not end its name. Structural validation requires `post`.
///
/// @param returnResult the materialized return value, or null to discard the raw return
/// @param post         the receiver after this call, defined independently of the return value
/// @param methodName   the static method name to look up at runtime
/// @param receiver     the receiver used by the late call
/// @param args         the already evaluated arguments in call order
public record DynCallMethodInsn(
        @Nullable HirDef returnResult,
        @Nullable HirDef post,
        @NotNull String methodName,
        @NotNull Use<Hir> receiver,
        @NotNull List<Operand<Hir>> args
) implements HirInstruction<Hir> {
    @Override
    public HirOpcode opcode() {
        return HirOpcode.DYN_CALL_METHOD;
    }

    @Override
    public @Nullable HirDef result() {
        if (returnResult != null && post != null) {
            throw new IllegalStateException("A multi-result instruction has no single result; use results()");
        }
        return post == null ? returnResult : post;
    }

    @Override
    public @NotNull List<Def<Hir>> results() {
        return returnResult == null || post == null
                ? HirInstruction.super.results()
                : List.of(returnResult, post);
    }
}
