package gd.script.gdcc.insn;

import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// A marker belongs to one use, not the referenced definition. A plain read never ends
/// the name or transfers ownership, even where the operation requires an explicit marker.
///
/// @param id   the identity of the value in its function
/// @param mode the transfer or last-use marker at this position
public record HirUse(@NotNull ValueId id, @NotNull Mode mode) implements Use<Hir> {
    public enum Mode {
        /// Borrow or read a trivial value.
        PLAIN,
        /// Promise last use on this path without transferring or releasing a holding.
        CONSUME,
        /// Transfer one owned holding and end the sender's use of this name.
        TAKE
    }

    public HirUse(@NotNull ValueId id) {
        this(id, Mode.PLAIN);
    }

    public HirUse {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(mode, "mode");
    }
}
