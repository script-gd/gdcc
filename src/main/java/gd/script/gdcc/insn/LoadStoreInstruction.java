package gd.script.gdcc.insn;

public sealed interface LoadStoreInstruction<P extends Phase> extends LirInstruction<P>
        permits AssignInsn, LoadPropertyInsn, LoadStaticInsn, StorePropertyInsn,
                StoreStaticInsn {
}
