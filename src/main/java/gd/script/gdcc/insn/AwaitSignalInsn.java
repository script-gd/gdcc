package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

/// Waits for the next emission of a Signal without consuming the signal. This is an
/// effectful, potentially suspending instruction even when its result is unused.
///
/// @param result the value on normal continuation: Variant nil for no arguments, the
///               argument itself for one, or an Array of Variants for multiple arguments
/// @param signal the signal to await
public record AwaitSignalInsn(@NotNull HirDef result, @NotNull Use<Hir> signal) implements HirInstruction<Hir> {
    @Override
    public HirOpcode opcode() {
        return HirOpcode.AWAIT_SIGNAL;
    }
}
