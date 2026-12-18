package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Reads a condition and transfers control along the selected edge.
///
/// @param <P> the instruction phase
/// @param condition the Boolean value that controls the instruction
/// @param yes the edge taken when the condition is true
/// @param no the edge taken when the condition is false
public record GoIfInsn<P extends Phase>(
        @NotNull Use<P> condition,
        @NotNull Edge<P> yes,
        @NotNull Edge<P> no
) implements ControlFlowInstruction<P>, HirTerminator<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.GO_IF;
    }

    public static GoIfInsn<Lir> lir(
            @NotNull String conditionVarId,
            @NotNull String trueBbId,
            @NotNull String falseBbId
    ) {
        return new GoIfInsn<>(new LirSlot(conditionVarId), new LirEdge(trueBbId), new LirEdge(falseBbId));
    }
}

