package gd.script.gdcc.insn;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/// An instruction whose results and inputs use the same phase representation.
///
/// @param <P> representation phase of this instruction instance
public sealed interface Instruction<P extends Phase> permits LirInstruction, HirInstruction {
    /// Returns the operation's identity.
    Opcode opcode();

    /// Returns the sole result position, or null if this instruction has no result.
    /// An instruction with multiple results rejects this query.
    @Nullable Def<P> result();

    /// Returns an immutable list of all result positions in the order defined by the instruction.
    default List<Def<P>> results() {
        var result = result();
        return result == null ? List.of() : List.of(result);
    }
}
