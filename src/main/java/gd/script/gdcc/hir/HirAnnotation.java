package gd.script.gdcc.hir;

import org.jetbrains.annotations.NotNull;

/// An annotation attached directly to a declaration.
///
/// @param key   the annotation key, unique within the declaration
/// @param value the original free-form value, which may be empty
public record HirAnnotation(@NotNull String key, @NotNull String value) {
}
