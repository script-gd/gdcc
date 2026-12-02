package gd.script.gdcc.insn;

public sealed interface NewDataInstruction<P extends Phase> extends LirInstruction<P>
        permits LiteralBoolInsn, LiteralIntInsn, LiteralFloatInsn, LiteralStringInsn,
                LiteralStringNameInsn, LiteralNodePathInsn, LiteralNullInsn, LiteralNilInsn {
}
