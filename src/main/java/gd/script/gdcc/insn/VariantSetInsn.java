package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Writes a Variant address determined by the evaluated key.
///
/// @param <P>     the instruction phase
/// @param result  the receiver after the successful write in HIR, absent in LIR
/// @param variant the receiver read for the write
/// @param key     the evaluated address
/// @param value   the evaluated value to write
public record VariantSetInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> variant,
        @NotNull Use<P> key,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    public VariantSetInsn {
        if (result != null && !(result instanceof HirDef)) {
            throw new IllegalArgumentException("A Variant setter result must be a HIR definition");
        }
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
        return new VariantSetInsn<>(null, new LirSlot(variantId), new LirSlot(keyId), new LirSlot(valueId));
    }
}

