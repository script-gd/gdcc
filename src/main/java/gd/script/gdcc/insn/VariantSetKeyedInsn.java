package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantSetKeyedInsn<P extends Phase>(
        @NotNull Use<P> keyedVariant,
        @NotNull Use<P> key,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_SET_KEYED;
    }

    public static VariantSetKeyedInsn<Lir> lir(
            @NotNull String keyedVariantId,
            @NotNull String keyId,
            @NotNull String valueId
    ) {
        return new VariantSetKeyedInsn<>(new LirSlot(keyedVariantId), new LirSlot(keyId), new LirSlot(valueId));
    }
}

