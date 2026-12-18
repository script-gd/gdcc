package gd.script.gdcc.hir;

import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Function signature without a second set of SSA definitions for the inputs.
///
/// @param parameterTypes      declared input types, captures first, independent of the entry SSA definitions
/// @param parameterOwnerships declared input roles in the same order
/// @param returnType          the declared return type, not the state returned by a coroutine call
/// @param returnOwnership     the declared result role, absent for void
/// @param isCoroutine         whether the function is declared as a coroutine
/// @param isLambda            whether the body belongs to a lambda, including a captureless lambda
/// @param captureCount        number of leading inputs supplied by the closure rather than the caller
public record HirFunctionSignature(@NotNull List<GdType> parameterTypes,
                                   @NotNull List<HirOwnership> parameterOwnerships,
                                   @NotNull GdType returnType, @Nullable HirOwnership returnOwnership,
                                   boolean isCoroutine, boolean isLambda, int captureCount) {
    public HirFunctionSignature(@NotNull List<GdType> parameterTypes, @NotNull List<HirOwnership> parameterOwnerships,
                                @NotNull GdType returnType, @Nullable HirOwnership returnOwnership, boolean isCoroutine) {
        this(parameterTypes, parameterOwnerships, returnType, returnOwnership, isCoroutine, false, 0);
    }

    public HirFunctionSignature(@NotNull List<GdType> parameterTypes, @NotNull List<HirOwnership> parameterOwnerships,
                                @NotNull GdType returnType, @Nullable HirOwnership returnOwnership) {
        this(parameterTypes, parameterOwnerships, returnType, returnOwnership, false);
    }

    public HirFunctionSignature {
        parameterTypes = List.copyOf(parameterTypes);
        parameterOwnerships = List.copyOf(parameterOwnerships);
        if (parameterOwnerships.size() != parameterTypes.size()) {
            throw new IllegalArgumentException("Expected one ownership per signature input");
        }
        checkReturnOwnership(returnType, returnOwnership);
        if (captureCount < 0 || captureCount > parameterTypes.size() || (!isLambda && captureCount != 0)) {
            throw new IllegalArgumentException("Invalid capture count for function signature: " + captureCount);
        }
    }

    static void checkReturnOwnership(GdType type, @Nullable HirOwnership ownership) {
        if ((Objects.requireNonNull(type, "returnType") instanceof GdVoidType) != (ownership == null)) {
            throw new IllegalArgumentException("Return ownership must be present exactly for non-void returns");
        }
    }
}
