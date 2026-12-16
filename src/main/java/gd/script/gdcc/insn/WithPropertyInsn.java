package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

/// Produces a builtin value with one declared member replaced, leaving the input value unchanged.
///
/// @param result       the updated value
/// @param propertyName the static member name
/// @param receiver     the original value
/// @param value        the replacement member value
public record WithPropertyInsn(@NotNull HirDef result, @NotNull String propertyName,
                               @NotNull Use<Hir> receiver, @NotNull Use<Hir> value)
        implements HirInstruction<Hir> {
    @Override
    public HirOpcode opcode() {
        return HirOpcode.WITH_PROPERTY;
    }
}
