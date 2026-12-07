package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// User-level condition assertion (`gdcc_low_ir.md` §Misc Instructions).
///
/// Contract summary:
/// - No result (`ReturnKind.NONE`). A textual `$r = assert $c;` prefix is accepted by the
///   generic parser and silently discarded here; `result()` is always `null`.
/// - `condition` is required and must already be `bool`. Truthiness normalization is
///   frontend lowering's job; this instruction does not booleanize other types.
/// - `message` is optional. When present it must be assignable to `String`.
/// - Not a lifecycle instruction: no provenance, no retain/release/destroy.
/// - Not a terminator: it sits in the ordinary instruction region of a basic block.
///
/// @param <P>       the instruction phase
/// @param condition the Boolean value that controls the instruction
/// @param message   the optional message value
public record AssertInsn<P extends Phase>(
        @NotNull Use<P> condition,
        @Nullable Use<P> message
) implements MiscInstruction<P>, HirInstruction<P> {

    public AssertInsn {
        Objects.requireNonNull(condition, "conditionId must not be null");
        if (condition instanceof LirSlot(var conditionId)) {
            Objects.requireNonNull(conditionId, "conditionId must not be null");
        }
    }

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.ASSERT;
    }

    public static AssertInsn<Lir> lir(@NotNull String conditionId, @Nullable String messageId) {
        return new AssertInsn<>(new LirSlot(conditionId), LirSlot.ofNullableId(messageId));
    }
}
