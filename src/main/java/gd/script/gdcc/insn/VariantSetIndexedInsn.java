package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Writes an indexed member using an evaluated integer index.
///
/// @param <P>     the instruction phase
/// @param result  the receiver after the successful write in HIR, absent in LIR
/// @param variant the receiver read for the write
/// @param index   the evaluated index
/// @param value   the evaluated value to write
public record VariantSetIndexedInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant,
        @NotNull Use<P> index,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    public VariantSetIndexedInsn {
        if (result != null && !(result instanceof HirDef)) {
            throw new IllegalArgumentException("A Variant setter result must be a HIR definition");
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_SET_INDEXED;
    }

    public static VariantSetIndexedInsn<Lir> lir(
            @NotNull String variantId,
            @NotNull String indexId,
            @NotNull String valueId
    ) {
        return new VariantSetIndexedInsn<>(null, new LirSlot(variantId), new LirSlot(indexId), new LirSlot(valueId));
    }
}

