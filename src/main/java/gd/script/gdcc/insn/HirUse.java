package gd.script.gdcc.insn;

import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// A reference to a value read by an instruction.
///
/// @param id the identity of the value in its function
public record HirUse(@NotNull ValueId id) implements Use<Hir> {
    public HirUse {
        Objects.requireNonNull(id, "id");
    }
}
