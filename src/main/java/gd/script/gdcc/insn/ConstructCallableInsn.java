package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Materializes a `godot_Callable` from an instance receiver and a compile-time method name.
///
/// Object/self receivers use `godot_new_Callable_with_Object_StringName`. Non-Object builtin
/// receivers use `godot_Callable_create` after an in-generator temporary Variant pack.
/// Static and utility references never produce this instruction.
///
/// @param <P>        the instruction phase
/// @param result     the destination for the result, if present
/// @param receiver   the object providing the named member
/// @param methodName the method name
public record ConstructCallableInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> receiver,
        @NotNull String methodName
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_CALLABLE;
    }

    public static ConstructCallableInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String receiverVarId,
            @NotNull String methodName
    ) {
        return new ConstructCallableInsn<>(
                LirSlot.ofNullableId(resultId),
                new LirSlot(receiverVarId),
                methodName
        );
    }
}
