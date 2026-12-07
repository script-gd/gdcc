package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record VariantIsNilInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.VARIANT_IS_NIL;
    }

    public static VariantIsNilInsn<Lir> lir(@Nullable String resultId, @NotNull String variantId) {
        return new VariantIsNilInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(variantId));
    }
}

