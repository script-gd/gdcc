package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record StorePropertyInsn<P extends Phase>(
        @NotNull String propertyName,
        @NotNull Use<P> object,
        @NotNull Use<P> value
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.STORE_PROPERTY;
    }

    public static StorePropertyInsn<Lir> lir(
            @NotNull String propertyName,
            @NotNull String objectId,
            @NotNull String valueId
    ) {
        return new StorePropertyInsn<>(propertyName, new LirSlot(objectId), new LirSlot(valueId));
    }
}

