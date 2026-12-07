package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

/// Constructs an empty array with an optional element type hint.
///
/// @param <P>       the instruction phase
/// @param result    the destination for the result, if present
/// @param className the optional element type hint
public record ConstructArrayInsn<P extends Phase>(
        @Nullable Def<P> result,
        @Nullable String className
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_ARRAY;
    }

    public static ConstructArrayInsn<Lir> lir(@Nullable String resultId, @Nullable String className) {
        return new ConstructArrayInsn<>(LirSlot.ofNullableId(resultId), className);
    }
}

