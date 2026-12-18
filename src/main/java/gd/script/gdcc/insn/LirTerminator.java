package gd.script.gdcc.insn;

/// An instruction shape that ends a block in the slot-based representation.
///
/// @param <P> representation phase of this terminator instance
public sealed interface LirTerminator<P extends Phase> extends LirInstruction<P> permits ControlFlowInstruction {
}
