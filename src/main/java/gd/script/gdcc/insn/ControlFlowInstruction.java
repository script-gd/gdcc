package gd.script.gdcc.insn;

public sealed interface ControlFlowInstruction<P extends Phase> extends LirTerminator<P>
        permits GotoInsn, GoIfInsn, ReturnInsn {
}
