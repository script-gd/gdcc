package gd.script.gdcc.insn;

public sealed interface TypeInstruction<P extends Phase> extends LirInstruction<P>
        permits GetVariantTypeInsn, GetClassNameInsn, ObjectCastInsn, BuiltinCastInsn,
                IsInstanceOfInsn, PackVariantInsn, UnpackVariantInsn, VariantIsNilInsn,
                ObjectIsNullInsn {
}
