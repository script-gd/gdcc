package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// A branch target without edge arguments.
///
/// @param label the unmodified target block label
public record LirEdge(@NotNull String label) implements Edge<Lir> {
    /// Returns the unmodified label of an LIR edge, or null if absent.
    public static @Nullable String labelOf(@Nullable Edge<Lir> edge) {
        return switch (edge) {
            case null -> null;
            case LirEdge target -> target.label();
        };
    }
}
