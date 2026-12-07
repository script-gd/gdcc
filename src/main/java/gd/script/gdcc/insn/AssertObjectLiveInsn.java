package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Hard-fail guard before dereferencing an object value.
/// It has no result, does not retain/release/destroy, and needs no lifecycle provenance.
/// Null/freed objects enter the current function's stable runtime-error/default-return cleanup.
///
/// @param <P>    the instruction phase
/// @param object the object read by the instruction
public record AssertObjectLiveInsn<P extends Phase>(
        @NotNull Use<P> object) implements MiscInstruction<P>, HirInstruction<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.ASSERT_OBJECT_LIVE;
    }

    public static AssertObjectLiveInsn<Lir> lir(@NotNull String objectId) {
        return new AssertObjectLiveInsn<>(new LirSlot(objectId));
    }
}
