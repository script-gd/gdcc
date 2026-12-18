package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// A variable slot that can be read as an input or written as a result.
///
/// @param id the unmodified slot identifier
public record LirSlot(@NotNull String id) implements Use<Lir>, Def<Lir> {
    /// Represents an optional slot without allocating a slot for an absent identifier.
    @Contract("null -> null;!null -> !null")
    public static @Nullable LirSlot ofNullableId(@Nullable String id) {
        return id == null ? null : new LirSlot(id);
    }

    /// Returns the identifier of a slot read by an LIR instruction, or null if absent.
    @Contract("null -> null;!null -> !null")
    public static @Nullable String useId(@Nullable Use<Lir> use) {
        return switch (use) {
            case null -> null;
            case LirSlot slot -> slot.id();
        };
    }

    /// Returns the identifier of a slot written by an LIR instruction, or null if absent.
    @Contract("null -> null;!null -> !null")
    public static @Nullable String defId(@Nullable Def<Lir> def) {
        return switch (def) {
            case null -> null;
            case LirSlot slot -> slot.id();
        };
    }
}
