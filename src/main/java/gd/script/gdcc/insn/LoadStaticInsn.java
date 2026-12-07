package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record LoadStaticInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String className,
        @NotNull String staticName
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LOAD_STATIC;
    }

    public static LoadStaticInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String className,
            @NotNull String staticName
    ) {
        return new LoadStaticInsn<>(LirSlot.ofNullableId(resultId), className, staticName);
    }
}

