package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantSetInsn<P extends Phase>(
        @NotNull Use<P> variant,
        @NotNull Use<P> key,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_SET;
    }

    public static VariantSetInsn<Lir> lir(
            @NotNull String variantId,
            @NotNull String keyId,
            @NotNull String valueId
    ) {
        return new VariantSetInsn<>(new LirSlot(variantId), new LirSlot(keyId), new LirSlot(valueId));
    }
}

