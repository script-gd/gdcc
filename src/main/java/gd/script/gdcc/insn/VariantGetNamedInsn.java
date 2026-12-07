package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Reads a member using a name supplied by a value, not a fixed attribute.
///
/// @param <P>          the instruction phase
/// @param result       the destination for the result, if present
/// @param namedVariant the receiver whose member is accessed
/// @param name         the value supplying the member name
public record VariantGetNamedInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> namedVariant,
        @NotNull Use<P> name
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_GET_NAMED;
    }

    public static VariantGetNamedInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String namedVariantId,
            @NotNull String nameId
    ) {
        return new VariantGetNamedInsn<>(
                LirSlot.ofNullableId(resultId),
                new LirSlot(namedVariantId),
                new LirSlot(nameId)
        );
    }
}

