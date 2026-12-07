package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantGetInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant,
        @NotNull Use<P> key
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_GET;
    }

    public static VariantGetInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String variantId,
            @NotNull String keyId
    ) {
        return new VariantGetInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(variantId), new LirSlot(keyId));
    }
}
