package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Transfers control to its target without reading a condition.
///
/// @param <P> the instruction phase
/// @param target the destination edge
public record GotoInsn<P extends Phase>(
        @NotNull Edge<P> target
) implements ControlFlowInstruction<P>, HirTerminator<P> {

    @Override
    public @Nullable Def<P> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.GOTO;
    }

    public static GotoInsn<Lir> lir(@NotNull String targetBbId) {
        return new GotoInsn<>(new LirEdge(targetBbId));
    }
}
