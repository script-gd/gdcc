package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record StoreStaticInsn<P extends Phase>(
        @NotNull String className,
        @NotNull String staticName,
        @NotNull Use<P> value
) implements LoadStoreInstruction<P>, HirInstruction<P> {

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
        return new StoreStaticInsn<>(className, staticName, new LirSlot(valueId));
    }
}

