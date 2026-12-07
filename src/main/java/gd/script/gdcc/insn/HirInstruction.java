package gd.script.gdcc.insn;

/// An instruction shape available in the SSA representation.
///
/// @param <P> representation phase of this instruction instance
public sealed interface HirInstruction<P extends Phase> extends Instruction<P>
        permits HirTerminator, LiteralIntInsn, LiteralBoolInsn, LiteralFloatInsn, LiteralStringInsn,
        LiteralStringNameInsn, LiteralNodePathInsn, LiteralNullInsn, LiteralNilInsn,
        UnaryOpInsn, BinaryOpInsn,
        GetVariantTypeInsn, VariantIsNilInsn, ObjectIsNullInsn, GetClassNameInsn,
        ObjectCastInsn, BuiltinCastInsn, IsInstanceOfInsn, PackVariantInsn, UnpackVariantInsn,
        NopInsn, LineNumberInsn, AssertInsn, AssertObjectLiveInsn,
        ConstructBuiltinInsn, ConstructArrayInsn, ConstructDictionaryInsn, ConstructContainerLiteralInsn,
        ConstructObjectInsn, ConstructSignalInsn, ConstructCallableInsn, ConstructStandaloneCallableInsn,
        CallGlobalInsn, CallMethodInsn, CallStaticMethodInsn, CallIntrinsicInsn,
        VariantGetInsn, VariantGetKeyedInsn, VariantGetNamedInsn, VariantGetIndexedInsn,
        VariantSetInsn, VariantSetKeyedInsn, VariantSetNamedInsn, VariantSetIndexedInsn,
        LoadPropertyInsn, StorePropertyInsn, LoadStaticInsn, StoreStaticInsn {
}
