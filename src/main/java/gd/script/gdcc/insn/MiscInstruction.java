package gd.script.gdcc.insn;

public sealed interface MiscInstruction<P extends Phase> extends LirInstruction<P>
        permits NopInsn, LineNumberInsn, AssertInsn, AssertObjectLiveInsn {
}
