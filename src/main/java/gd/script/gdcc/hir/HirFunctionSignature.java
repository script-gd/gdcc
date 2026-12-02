package gd.script.gdcc.hir;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// Function types without a second set of SSA definitions for the inputs.
///
/// @param parameterTypes ordered types of the entry block parameters
/// @param returnType the declared return type
public record HirFunctionSignature(@NotNull List<GdType> parameterTypes, @NotNull GdType returnType) {
    public HirFunctionSignature {
        parameterTypes = List.copyOf(parameterTypes);
        Objects.requireNonNull(returnType, "returnType");
    }
}
