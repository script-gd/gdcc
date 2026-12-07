package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record PackVariantInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> value
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.PACK_VARIANT;
    }

    public static PackVariantInsn<Lir> lir(@Nullable String resultId, @NotNull String valueId) {
        return new PackVariantInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(valueId));
    }
}

