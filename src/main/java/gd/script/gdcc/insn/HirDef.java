package gd.script.gdcc.insn;

import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// A typed result that defines an SSA value rather than writing to an existing slot.
///
/// @param id   the identity of the value in its function
/// @param type the type of the defined value
/// @param ownership the resource responsibility of this SSA definition
public record HirDef(@NotNull ValueId id, @NotNull GdType type, @NotNull HirOwnership ownership) implements Def<Hir> {
    public HirDef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(ownership, "ownership");
    }
}
