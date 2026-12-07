package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record LoadPropertyInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String propertyName,
        @NotNull Use<P> object
) implements LoadStoreInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LOAD_PROPERTY;
    }

    public static LoadPropertyInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String propertyName,
            @NotNull String objectId
    ) {
        return new LoadPropertyInsn<>(LirSlot.ofNullableId(resultId), propertyName, new LirSlot(objectId));
    }
}

