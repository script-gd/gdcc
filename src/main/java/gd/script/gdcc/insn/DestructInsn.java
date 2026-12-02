package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Destroys the value in a LIR slot.
///
/// @param variable the slot whose stored value is destroyed
/// @param provenance the origin used by lifecycle validation
public record DestructInsn(
        @NotNull Use<Lir> variable,
        @NotNull LifecycleProvenance provenance
) implements LifecycleInstruction<Lir> {

    public DestructInsn {
        Objects.requireNonNull(LirSlot.useId(variable), "variableId");
        Objects.requireNonNull(provenance, "provenance");
    }

    @Override
    public @Nullable Def<Lir> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.DESTRUCT;
    }

    @Override
    public @NotNull LifecycleProvenance getProvenance() {
        return provenance;
    }

    public static DestructInsn lir(@NotNull String variableId, @NotNull LifecycleProvenance provenance) {
        return new DestructInsn(new LirSlot(variableId), provenance);
    }

    public static DestructInsn lir(@NotNull String variableId) {
        return lir(variableId, LifecycleProvenance.UNKNOWN);
    }
}
