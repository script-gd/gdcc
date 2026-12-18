package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// `$result = await $operand` — suspends the enclosing coroutine until the operand produces a
/// result, then publishes that result as the instruction value (contract: `gdcc_low_ir.md`
/// §Coroutine Instructions).
///
/// Contract summary:
/// - `result` is REQUIRED (`ReturnKind.REQUIRED`); a missing result fails at parse time.
/// - The operand static type selects the backend dispatch path: `GdSignalType` → signal path,
///   `compiler::GdccCoroState` → coroutine state path (the operand is an OWNED single-consumer
///   reference that `await` consumes, resetting the source slot to moved-from `NULL`),
///   `GdVariantType` → dynamic path.
/// - The result type is the frontend-published await result type (callee declared return type;
///   `void` callee → `Variant` holding nil), declared on the result variable itself; it is
///   deliberately not validated at the LIR model layer and is checked by the backend generator.
/// - Await may only appear inside a function whose `isCoroutine` marker is `true`.
///
/// Await is an ordinary value-producing instruction: it never splits basic blocks and is not
/// a terminator, so `entryBlockId` / terminator integrity rules are unaffected.
///
/// @param result the destination for the result
/// @param operand the awaitable value read from its source slot
public record AwaitInsn(
        @NotNull Def<Lir> result,
        @NotNull Use<Lir> operand
) implements CoroutineInstruction<Lir> {

    public AwaitInsn {
        Objects.requireNonNull(LirSlot.defId(result), "resultId must not be null");
        Objects.requireNonNull(LirSlot.useId(operand), "operandId must not be null");
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.AWAIT;
    }

    public static AwaitInsn lir(@NotNull String resultId, @NotNull String operandId) {
        return new AwaitInsn(new LirSlot(resultId), new LirSlot(operandId));
    }
}
