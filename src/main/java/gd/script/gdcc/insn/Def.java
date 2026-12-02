package gd.script.gdcc.insn;

/// Identifies a slot written by an instruction or an SSA value it defines.
/// A result position does not by itself describe an input operand.
///
/// @param <P> phase of the result
public sealed interface Def<P extends Phase> permits LirSlot, HirDef {
}
