package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantGetKeyedInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> keyedVariant,
        @NotNull Use<P> key
) implements IndexingInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_GET_KEYED;
    }

    public static VariantGetKeyedInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String keyedVariantId,
            @NotNull String keyId
    ) {
        return new VariantGetKeyedInsn<>(
                LirSlot.ofNullableId(resultId),
                new LirSlot(keyedVariantId),
                new LirSlot(keyId)
        );
    }
}

