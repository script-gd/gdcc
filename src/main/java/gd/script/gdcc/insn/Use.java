package gd.script.gdcc.insn;

/// Identifies a slot or SSA value read by an instruction.
///
/// @param <P> phase of the read
public sealed interface Use<P extends Phase> extends Operand<P> permits LirSlot, HirUse {
}
