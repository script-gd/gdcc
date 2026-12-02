package gd.script.gdcc.insn;

/// An instruction shape available in the SSA representation.
///
/// @param <P> representation phase of this instruction instance
public sealed interface HirInstruction<P extends Phase> extends Instruction<P>
        permits HirTerminator, LiteralIntInsn {
}
