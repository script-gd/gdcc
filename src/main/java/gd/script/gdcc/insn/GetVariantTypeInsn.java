package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record GetVariantTypeInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.GET_VARIANT_TYPE;
    }

    public static GetVariantTypeInsn<Lir> lir(@Nullable String resultId, @NotNull String variantId) {
        return new GetVariantTypeInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(variantId));
    }
}
