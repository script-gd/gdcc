package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Nullable;

/// Exits the current function with or without a value.
///
/// @param <P> the instruction phase
/// @param returnValue the value returned, or null for a return without a value
public record ReturnInsn<P extends Phase>(
        @Nullable Use<P> returnValue
) implements ControlFlowInstruction<P>, HirTerminator<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.RETURN;
    }

    public static ReturnInsn<Lir> lir(@Nullable String returnValueId) {
        return new ReturnInsn<>(LirSlot.ofNullableId(returnValueId));
    }
}

