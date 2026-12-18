package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Materializes a `godot_Signal` from a live object receiver and a compile-time signal name.
///
/// Bare `foo` reads use a fixed `self` receiver. Receiver-qualified `obj.foo` / `self.foo` reads
/// pass the already-materialized object slot. The result is a destroyable builtin value, not an
/// object fat pointer, and does not keep the receiver alive.
///
/// @param <P>        the instruction phase
/// @param result     the destination for the result, if present
/// @param receiver   the object providing the named member
/// @param signalName the compile-time signal name
public record ConstructSignalInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull Use<P> receiver,
        @NotNull String signalName
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_SIGNAL;
    }

    public static ConstructSignalInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String receiverVarId,
            @NotNull String signalName
    ) {
        return new ConstructSignalInsn<>(LirSlot.ofNullableId(resultId), new LirSlot(receiverVarId), signalName);
    }
}
