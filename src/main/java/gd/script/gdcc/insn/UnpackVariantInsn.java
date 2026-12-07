package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record UnpackVariantInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.UNPACK_VARIANT;
    }

    public static UnpackVariantInsn<Lir> lir(@Nullable String resultId, @NotNull String variantId) {
        return new UnpackVariantInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(variantId));
    }
}

