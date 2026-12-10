package gd.script.gdcc.hir;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// A property declaration with optional same-owner helper references.
///
/// @param name        the member name
/// @param type        the property type
/// @param isStatic    whether the property belongs to the class rather than an instance
/// @param annotations the direct annotations in declaration order
/// @param initFunc    the initializer helper name, if present
/// @param getterFunc  the instance getter name, if present
/// @param setterFunc  the instance setter name, if present
public record HirProperty(
        @NotNull String name,
        @NotNull GdType type,
        boolean isStatic,
        @NotNull List<HirAnnotation> annotations,
        @Nullable String initFunc,
        @Nullable String getterFunc,
        @Nullable String setterFunc
) {
    public HirProperty {
        annotations = List.copyOf(annotations);
    }
}
