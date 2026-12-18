package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Writes a keyed member using an evaluated key.
///
/// @param <P>          the instruction phase
/// @param result       the receiver after the successful write in HIR, absent in LIR
/// @param keyedVariant the receiver read for the write
/// @param key          the evaluated key
/// @param value        the evaluated value to write
public record VariantSetKeyedInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> keyedVariant,
        @NotNull Use<P> key,
        @NotNull Use<P> value
) implements IndexingInstruction<P>, HirInstruction<P> {

    public VariantSetKeyedInsn {
        if (result != null && !(result instanceof HirDef)) {
            throw new IllegalArgumentException("A Variant setter result must be a HIR definition");
        }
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
        return new VariantSetKeyedInsn<>(null, new LirSlot(keyedVariantId), new LirSlot(keyId), new LirSlot(valueId));
    }
}

