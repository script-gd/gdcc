package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// @param mode `RAW` targets the declaring GDCC class's static property storage even when
///             the lookup starts in a derived class.
public record StoreStaticInsn<P extends Phase>(
        @NotNull String className,
        @NotNull String staticName,
        @NotNull Use<P> value,
        @NotNull PropertyAccessMode mode
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    public StoreStaticInsn {
        Objects.requireNonNull(mode, "mode");
    }

    public StoreStaticInsn(@NotNull String className, @NotNull String staticName, @NotNull Use<P> value) {
        this(className, staticName, value, PropertyAccessMode.DEFAULT);
    }

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.STORE_STATIC;
    }

    public static StoreStaticInsn<Lir> lir(
            @NotNull String className,
            @NotNull String staticName,
            @NotNull String valueId
    ) {
        return lir(className, staticName, valueId, PropertyAccessMode.DEFAULT);
    }

    public static StoreStaticInsn<Lir> lir(
            @NotNull String className,
            @NotNull String staticName,
            @NotNull String valueId,
            @NotNull PropertyAccessMode mode
    ) {
        return new StoreStaticInsn<>(className, staticName, new LirSlot(valueId), mode);
    }
}

