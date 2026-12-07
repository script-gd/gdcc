package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Writes a member using a name supplied by a value, not a fixed attribute.
///
/// @param <P>          the instruction phase
/// @param namedVariant the receiver whose member is accessed
/// @param name         the value supplying the member name
/// @param value        the input value
public record VariantSetNamedInsn<P extends Phase>(
        @NotNull Use<P> namedVariant,
        @NotNull Use<P> name,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_SET_NAMED;
    }

    public static VariantSetNamedInsn<Lir> lir(
            @NotNull String namedVariantId,
            @NotNull String nameId,
            @NotNull String valueId
    ) {
        return new VariantSetNamedInsn<>(new LirSlot(namedVariantId), new LirSlot(nameId), new LirSlot(valueId));
    }
}

