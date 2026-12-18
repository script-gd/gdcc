package gd.script.gdcc.hir;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

/// A signal parameter, which has no default-value helper.
///
/// @param name the declared parameter name
/// @param type the parameter type
public record HirSignalParameter(@NotNull String name, @NotNull GdType type) {
}
