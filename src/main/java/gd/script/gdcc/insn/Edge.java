package gd.script.gdcc.insn;

/// Describes a control-flow target and, for SSA, the values passed to it.
///
/// @param <P> phase of the control-flow target
public sealed interface Edge<P extends Phase> extends Operand<P> permits LirEdge, HirEdge {
}
