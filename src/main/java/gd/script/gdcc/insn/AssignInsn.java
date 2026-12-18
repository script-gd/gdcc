package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Writes to an existing LIR slot rather than defining a new value.
///
/// @param result the slot to overwrite
/// @param source the value copied into the destination slot
public record AssignInsn(
        @Nullable Def<Lir> result,
        @NotNull Use<Lir> source
) implements LoadStoreInstruction<Lir> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.ASSIGN;
    }

    public static AssignInsn lir(@Nullable String resultId, @NotNull String sourceId) {
        return new AssignInsn(LirSlot.ofNullableId(resultId), new LirSlot(sourceId));
    }
}

