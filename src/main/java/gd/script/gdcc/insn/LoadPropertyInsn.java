package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// @param mode `RAW` reads a GDCC instance field directly. `DEFAULT` still calls the getter
///             when the receiver is `self` inside that getter.
public record LoadPropertyInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String propertyName,
        @NotNull Use<P> object,
        @NotNull PropertyAccessMode mode
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    public LoadPropertyInsn {
        Objects.requireNonNull(mode, "mode");
    }

    public LoadPropertyInsn(@Nullable Def<P> result, @NotNull String propertyName, @NotNull Use<P> object) {
        this(result, propertyName, object, PropertyAccessMode.DEFAULT);
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LOAD_PROPERTY;
    }

    public static LoadPropertyInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String propertyName,
            @NotNull String objectId
    ) {
        return lir(resultId, propertyName, objectId, PropertyAccessMode.DEFAULT);
    }

    public static LoadPropertyInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String propertyName,
            @NotNull String objectId,
            @NotNull PropertyAccessMode mode
    ) {
        return new LoadPropertyInsn<>(LirSlot.ofNullableId(resultId), propertyName, new LirSlot(objectId), mode);
    }
}

