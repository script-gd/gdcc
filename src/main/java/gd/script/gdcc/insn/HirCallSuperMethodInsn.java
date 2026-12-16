package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Calls an instance method on the original lexical `self`, bypassing virtual dispatch.
/// Lookup starts at the parent of `lexicalClass` and stops at the first class declaring
/// the name, even if no overload matches. There is no dynamic fallback.
///
/// Unlike ordinary and dynamic instance calls, this call has no `post` result.
/// The receiver remains usable and denotes the same object, including any mutations
/// made by the call. Discarding the return value does not discard the call's effects.
///
/// @param result       the retained return value, null for void or discard, or the required
///                     coroutine state when starting a coroutine
/// @param lexicalClass the canonical class of the original call site, preserved across inlining
/// @param methodName   the method name, including the enclosing method's name for bare `super(...)`
/// @param receiver     the original lexical self or an alias of it
/// @param args         the already evaluated arguments in call order
public record HirCallSuperMethodInsn(
        @Nullable HirDef result,
        @NotNull String lexicalClass,
        @NotNull String methodName,
        @NotNull Use<Hir> receiver,
        @NotNull List<Operand<Hir>> args
) implements HirInstruction<Hir> {
    @Override
    public GdInstruction opcode() {
        return GdInstruction.CALL_SUPER_METHOD;
    }
}
