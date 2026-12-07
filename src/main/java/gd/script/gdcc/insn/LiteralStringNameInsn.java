package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// `value` stores the normalized runtime payload, not the raw `&"..."` source lexeme.
///
/// Producers must strip the `StringName` literal syntax and decode escapes before publishing this
/// instruction.
///
/// @param <P>    the instruction phase
/// @param result the destination for the result, if present
/// @param value  the decoded literal payload
public record LiteralStringNameInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String value
) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_STRING_NAME;
    }

    public static LiteralStringNameInsn<Lir> lir(@Nullable String resultId, @NotNull String value) {
        return new LiteralStringNameInsn<>(LirSlot.ofNullableId(resultId), value);
    }
}

