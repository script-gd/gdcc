package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// @param mode `RAW` requires GDCC static property storage, not a singleton, constant or enum.
public record LoadStaticInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String className,
        @NotNull String staticName,
        @NotNull PropertyAccessMode mode
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    public LoadStaticInsn {
        Objects.requireNonNull(mode, "mode");
    }

    public LoadStaticInsn(@Nullable Def<P> result, @NotNull String className, @NotNull String staticName) {
        this(result, className, staticName, PropertyAccessMode.DEFAULT);
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LOAD_STATIC;
    }

    public static LoadStaticInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String className,
            @NotNull String staticName
    ) {
        return lir(resultId, className, staticName, PropertyAccessMode.DEFAULT);
    }

    public static LoadStaticInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String className,
            @NotNull String staticName,
            @NotNull PropertyAccessMode mode
    ) {
        return new LoadStaticInsn<>(LirSlot.ofNullableId(resultId), className, staticName, mode);
    }
}

