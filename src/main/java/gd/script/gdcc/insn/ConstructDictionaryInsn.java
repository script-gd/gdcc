package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

/// Constructs an empty dictionary with independent type hints.
///
/// @param <P>            the instruction phase
/// @param result         the destination for the result, if present
/// @param keyClassName   the optional key type hint
/// @param valueClassName the optional value type hint
public record ConstructDictionaryInsn<P extends Phase>(
        @Nullable Def<P> result,
        @Nullable String keyClassName,
        @Nullable String valueClassName
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_DICTIONARY;
    }

    public static ConstructDictionaryInsn<Lir> lir(
            @Nullable String resultId,
            @Nullable String keyClassName,
            @Nullable String valueClassName
    ) {
        return new ConstructDictionaryInsn<>(LirSlot.ofNullableId(resultId), keyClassName, valueClassName);
    }
}

