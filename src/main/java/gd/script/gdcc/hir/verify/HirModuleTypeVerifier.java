package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Applies the HIR type domain to module declarations.
public final class HirModuleTypeVerifier {
    private HirModuleTypeVerifier() {
    }

    /// Tests whether an abstract contract's name admits the ordinary instance binding route.
    public static boolean isBindableInstanceName(@Nullable String name) {
        return HirTypeInstructionVerifier.isCanonicalIdentifier(name) && !"_init".equals(name) && !"new".equals(name);
    }

    /// Checks a value type, requiring a complete canonical chain for every Object type in its graph.
    public static void checkValueType(@Nullable GdType type, @NotNull HirInstructionFacts facts,
                                      @NotNull String position) {
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, Objects.requireNonNull(facts, "facts"), position);
    }

    /// Checks a return type with the same Object proof, allowing a direct `void` return.
    public static void checkReturnType(@Nullable GdType type, @NotNull HirInstructionFacts facts,
                                       @NotNull String position) {
        HirTypeVerifier.checkRootType(type, Objects.requireNonNull(facts, "facts"), position, true);
    }

    /// Compares two already checked, unchanged type graphs for exact semantic equality.
    public static boolean sameType(@NotNull GdType left, @NotNull GdType right) {
        return HirTypeVerifier.sameValidatedType(left, right);
    }
}
