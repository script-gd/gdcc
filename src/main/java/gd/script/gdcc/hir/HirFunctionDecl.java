package gd.script.gdcc.hir;

import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.stream.Stream;

/// A class member's declared signature and flags, separate from its [HirFunction] body.
///
/// An abstract member has no body;
/// a concrete member is published with a frozen body whose name, ordered parameter types
/// (including any receiver or captures), lambda role and capture boundary, return type
/// and coroutine flag match this declaration.
///
/// @param name        the member name
/// @param isStatic    whether the function has no instance receiver
/// @param isAbstract  whether the declaration has no implementation
/// @param isVararg    whether the contract permits extra arguments
/// @param isHidden    whether the declaration is excluded from ordinary binding
/// @param isCoroutine whether this function is a coroutine, independent of the presence of a body
/// @param lambda      the capture layout and optional identity, or null for an ordinary function
/// @param annotations the direct annotations in declaration order
/// @param parameters  the named parameters in declaration order, including any receiver but not captures
/// @param returnType  the declared return type
/// @param returnOwnership the declared result role, absent for void
/// @param body        the original CFG, or null for an abstract declaration or a body yet to be authored
public record HirFunctionDecl(
        @NotNull String name,
        boolean isStatic,
        boolean isAbstract,
        boolean isVararg,
        boolean isHidden,
        boolean isCoroutine,
        @Nullable HirLambda lambda,
        @NotNull List<HirAnnotation> annotations,
        @NotNull List<HirParameter> parameters,
        @NotNull GdType returnType,
        @Nullable HirOwnership returnOwnership,
        @Nullable HirFunction body
) {
    public HirFunctionDecl(@NotNull String name, boolean isStatic, boolean isAbstract, boolean isVararg,
                           boolean isHidden, boolean isCoroutine, @NotNull List<HirAnnotation> annotations,
                           @NotNull List<HirParameter> parameters, @NotNull GdType returnType,
                           @Nullable HirOwnership returnOwnership, @Nullable HirFunction body) {
        this(name, isStatic, isAbstract, isVararg, isHidden, isCoroutine, null, annotations, parameters, returnType, returnOwnership, body);
    }

    public HirFunctionDecl(@NotNull String name, boolean isStatic, boolean isAbstract, boolean isVararg,
                           boolean isHidden, @NotNull List<HirAnnotation> annotations,
                           @NotNull List<HirParameter> parameters, @NotNull GdType returnType,
                           @Nullable HirOwnership returnOwnership, @Nullable HirFunction body) {
        this(name, isStatic, isAbstract, isVararg, isHidden, false, annotations, parameters, returnType, returnOwnership, body);
    }

    public HirFunctionDecl {
        HirFunctionSignature.checkReturnOwnership(returnType, returnOwnership);
        annotations = List.copyOf(annotations);
        parameters = List.copyOf(parameters);
    }

    public boolean isLambda() {
        return lambda != null;
    }

    /// Returns the entry prefix, empty for both ordinary functions and captureless lambdas.
    public @NotNull List<HirCapture> captures() {
        return lambda == null ? List.of() : lambda.captures();
    }

    public @NotNull List<HirOwnership> entryOwnerships() {
        return Stream.concat(captures().stream().map(HirCapture::ownership),
                parameters.stream().map(HirParameter::ownership)).toList();
    }

    @NotNull HirFunctionSignature bodySignature() {
        var inputs = Stream.concat(captures().stream().map(HirCapture::type),
                parameters.stream().map(HirParameter::type)).toList();
        return new HirFunctionSignature(inputs, entryOwnerships(), returnType, returnOwnership,
                isCoroutine, isLambda(), captures().size());
    }

    @NotNull HirFunctionDecl withBody(@NotNull HirFunction body) {
        return new HirFunctionDecl(name, isStatic, isAbstract, isVararg, isHidden, isCoroutine, lambda, annotations,
                parameters, returnType, returnOwnership, body);
    }
}
