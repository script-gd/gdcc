package gd.script.gdcc.insn;

public sealed interface CallInstruction<P extends Phase> extends LirInstruction<P>
        permits CallGlobalInsn, CallMethodInsn, CallSuperMethodInsn, CallStaticMethodInsn,
                CallIntrinsicInsn {
}
