package gd.script.gdcc.hir;

import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// One field in a lambda's ordered capture layout.
///
/// @param name      the declared field name, independent of any SSA display name
/// @param type      the declared capture type, independent of the entry SSA definition
/// @param ownership the declared role inherited by the entry parameter on XML read
public record HirCapture(@NotNull String name, @NotNull GdType type, @NotNull HirOwnership ownership) {
    public HirCapture {
        Objects.requireNonNull(ownership, "ownership");
    }
}
