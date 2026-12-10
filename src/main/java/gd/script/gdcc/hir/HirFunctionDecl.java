package gd.script.gdcc.hir;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// A class member's contract for linking and call resolution, separate from its [HirFunction] body.
///
/// Module publication links declarations before verifying bodies. An abstract member has no body;
/// a concrete member is published with a frozen body whose name, ordered parameter types
/// (including any receiver), and return type match this declaration.
///
/// @param name        the member name
/// @param isStatic    whether the function has no instance receiver
/// @param isAbstract  whether the declaration has no implementation
/// @param isVararg    whether the contract permits extra arguments
/// @param isHidden    whether the declaration is excluded from ordinary binding
/// @param annotations the direct annotations in declaration order
/// @param parameters  the named parameters in signature order, including any instance receiver
/// @param returnType  the declared return type
/// @param body        the original CFG, or null for an abstract declaration or a body yet to be authored
public record HirFunctionDecl(
        @NotNull String name,
        boolean isStatic,
        boolean isAbstract,
        boolean isVararg,
        boolean isHidden,
        @NotNull List<HirAnnotation> annotations,
        @NotNull List<HirParameter> parameters,
        @NotNull GdType returnType,
        @Nullable HirFunction body
) {
    public HirFunctionDecl {
        annotations = List.copyOf(annotations);
        parameters = List.copyOf(parameters);
    }

    @NotNull HirFunctionSignature bodySignature() {
        return new HirFunctionSignature(parameters.stream().map(HirParameter::type).toList(), returnType);
    }

    @NotNull HirFunctionDecl withBody(@NotNull HirFunction body) {
        return new HirFunctionDecl(name, isStatic, isAbstract, isVararg, isHidden, annotations,
                parameters, returnType, body);
    }
}
