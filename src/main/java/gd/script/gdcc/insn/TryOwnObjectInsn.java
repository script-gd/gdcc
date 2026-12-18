package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Attempts to acquire ownership for the object in a LIR slot.
///
/// @param object the object read by the instruction
/// @param provenance the origin used by lifecycle validation
public record TryOwnObjectInsn(
        @NotNull Use<Lir> object,
        @NotNull LifecycleProvenance provenance
) implements LifecycleInstruction<Lir> {

    public TryOwnObjectInsn {
        Objects.requireNonNull(LirSlot.useId(object), "objectId");
        Objects.requireNonNull(provenance, "provenance");
    }

    @Override
    @Nullable
    public Def<Lir> result() {
        return null;
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.TRY_OWN_OBJECT;
    }

    @Override
    public @NotNull LifecycleProvenance getProvenance() {
        return provenance;
    }

    public static TryOwnObjectInsn lir(@NotNull String objectId, @NotNull LifecycleProvenance provenance) {
        return new TryOwnObjectInsn(new LirSlot(objectId), provenance);
    }

    public static TryOwnObjectInsn lir(@NotNull String objectId) {
        return lir(objectId, LifecycleProvenance.UNKNOWN);
    }
}
