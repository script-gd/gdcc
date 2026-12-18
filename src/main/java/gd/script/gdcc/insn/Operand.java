package gd.script.gdcc.insn;

/// An operand whose representation is fixed by its phase.
///
/// @param <P> phase of the operand
public sealed interface Operand<P extends Phase> permits Use, Edge, AttributeOperand, VarargOperand {
}
