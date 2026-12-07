package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantSetIndexedInsn<P extends Phase>(
        @NotNull Use<P> variant,
        @NotNull Use<P> index,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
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
        return new VariantSetIndexedInsn<>(new LirSlot(variantId), new LirSlot(indexId), new LirSlot(valueId));
    }
}

