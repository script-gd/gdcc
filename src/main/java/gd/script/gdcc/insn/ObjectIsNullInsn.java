package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public record ObjectIsNullInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> object
) implements TypeInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.OBJECT_IS_NULL;
    }

    public static ObjectIsNullInsn<Lir> lir(@Nullable String resultId, @NotNull String objectId) {
        return new ObjectIsNullInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(objectId));
    }
}

