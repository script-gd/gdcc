package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// Waits for an internal coroutine state, directly or inside a Variant. This is not a
/// general dynamic await: an arbitrary Object or Variant is not a valid input.
/// The lifetime contract requires `take` even for a completed coroutine. A plain read
/// does not end the name, and `consume` alone does not transfer the holding. Structural
/// validation does not prove this contract. Continue with `post` after the transfer.
/// Cancellation does not continue or publish either result.
///
/// @param resumeResult the coroutine's declared result (Variant nil for void), or a Variant
///                     containing the result when the input is a Variant
/// @param post         a fresh definition of the input's type denoting the same state object,
///                     whether or not this wait suspended
/// @param state        the internal coroutine state or Variant containing it
public record AwaitCoroutineInsn(@NotNull HirDef resumeResult, @NotNull HirDef post, @NotNull Use<Hir> state)
        implements HirInstruction<Hir> {
    public AwaitCoroutineInsn {
        Objects.requireNonNull(resumeResult, "resumeResult");
        Objects.requireNonNull(post, "post");
        Objects.requireNonNull(state, "state");
    }

    @Override
    public HirOpcode opcode() {
        return HirOpcode.AWAIT_COROUTINE;
    }

    @Override
    public HirDef result() {
        throw new IllegalStateException("A multi-result instruction has no single result; use results()");
    }

    @Override
    public List<Def<Hir>> results() {
        return List.of(resumeResult, post);
    }
}
