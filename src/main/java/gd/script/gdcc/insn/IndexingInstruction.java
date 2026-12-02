package gd.script.gdcc.insn;

public sealed interface IndexingInstruction<P extends Phase> extends LirInstruction<P>
        permits VariantGetInsn, VariantGetKeyedInsn, VariantGetNamedInsn, VariantGetIndexedInsn,
                VariantSetInsn, VariantSetKeyedInsn, VariantSetNamedInsn, VariantSetIndexedInsn {
}
