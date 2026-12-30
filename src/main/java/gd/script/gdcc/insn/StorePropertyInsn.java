package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// @param mode `RAW` writes a GDCC instance field directly. `DEFAULT` still calls the setter
///             when the receiver is `self` inside that setter.
public record StorePropertyInsn<P extends Phase>(
        @NotNull String propertyName,
        @NotNull Use<P> object,
        @NotNull Use<P> value,
        @NotNull PropertyAccessMode mode
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    public StorePropertyInsn {
        Objects.requireNonNull(mode, "mode");
    }

    public StorePropertyInsn(@NotNull String propertyName, @NotNull Use<P> object, @NotNull Use<P> value) {
        this(propertyName, object, value, PropertyAccessMode.DEFAULT);
    }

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
        return lir(propertyName, objectId, valueId, PropertyAccessMode.DEFAULT);
    }

    public static StorePropertyInsn<Lir> lir(
            @NotNull String propertyName,
            @NotNull String objectId,
            @NotNull String valueId,
            @NotNull PropertyAccessMode mode
    ) {
        return new StorePropertyInsn<>(propertyName, new LirSlot(objectId), new LirSlot(valueId), mode);
    }
}

