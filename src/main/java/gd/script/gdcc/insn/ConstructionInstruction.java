package gd.script.gdcc.insn;

public sealed interface ConstructionInstruction<P extends Phase> extends LirInstruction<P>
        permits ConstructBuiltinInsn, ConstructArrayInsn, ConstructDictionaryInsn, ConstructContainerLiteralInsn,
                ConstructObjectInsn, ConstructSignalInsn, ConstructCallableInsn, ConstructStandaloneCallableInsn,
                ConstructLambdaInsn, UnaryOpInsn, BinaryOpInsn, LifecycleInstruction {
}
