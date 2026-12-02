package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

/// Defines an integer literal with its full signed 64-bit payload.
///
/// @param <P> the instruction phase
/// @param result the destination for the result, if present
/// @param value the integer payload
public record LiteralIntInsn<P extends Phase>(
        @Nullable Def<P> result,
        long value
) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_INT;
    }

    public static LiteralIntInsn<Lir> lir(@Nullable String resultId, long value) {
        return new LiteralIntInsn<>(LirSlot.ofNullableId(resultId), value);
    }
}
