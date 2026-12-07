package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// `value` stores the normalized runtime payload, not the raw `^"..."` source lexeme.
///
/// Producers must strip the `NodePath` literal syntax and decode escapes before publishing this
/// instruction. The backend deliberately performs no raw-lexeme shape rejection: a decoded payload
/// may legitimately look like a lexeme (e.g. `^"foo"` decoded from `^"^\"foo\""`).
///
/// @param <P>    the instruction phase
/// @param result the destination for the result, if present
/// @param value  the decoded literal payload
public record LiteralNodePathInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String value
) implements NewDataInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.LITERAL_NODE_PATH;
    }

    public static LiteralNodePathInsn<Lir> lir(@Nullable String resultId, @NotNull String value) {
        return new LiteralNodePathInsn<>(LirSlot.ofNullableId(resultId), value);
    }
}
