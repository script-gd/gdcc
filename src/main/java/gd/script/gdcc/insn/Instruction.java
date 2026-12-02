package gd.script.gdcc.insn;

import org.jetbrains.annotations.Nullable;

/// An instruction whose result and inputs use the same phase representation.
///
/// @param <P> representation phase of this instruction instance
public sealed interface Instruction<P extends Phase> permits LirInstruction, HirInstruction {
    /// Returns the operation's identity.
    Opcode opcode();

    /// Returns the result position, or null if this instruction has no result.
    @Nullable Def<P> result();
}
