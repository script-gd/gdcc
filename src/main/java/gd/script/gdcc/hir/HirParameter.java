package gd.script.gdcc.hir;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// A named function parameter in declaration order.
///
/// @param name             the declared parameter name
/// @param type             the parameter type
/// @param defaultValueFunc the same-owner helper name, if present
public record HirParameter(@NotNull String name, @NotNull GdType type, @Nullable String defaultValueFunc) {
}
