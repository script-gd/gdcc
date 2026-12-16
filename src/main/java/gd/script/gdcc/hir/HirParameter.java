package gd.script.gdcc.hir;

import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// A named function parameter in declaration order.
/// A borrowed parameter is representable but not valid in lifetime-normalized HIR.
///
/// @param name             the declared parameter name
/// @param type             the parameter type
/// @param ownership        the declared role inherited by the entry parameter on XML read
/// @param defaultValueFunc the unresolved default helper name, if present
public record HirParameter(@NotNull String name, @NotNull GdType type, @NotNull HirOwnership ownership,
                           @Nullable String defaultValueFunc) {
    public HirParameter {
        Objects.requireNonNull(ownership, "ownership");
    }
}
