package gd.script.gdcc.insn;

/// An instruction shape that ends a block in the SSA representation.
///
/// @param <P> representation phase of this terminator instance
public sealed interface HirTerminator<P extends Phase> extends HirInstruction<P> permits GotoInsn, GoIfInsn, ReturnInsn {
}
