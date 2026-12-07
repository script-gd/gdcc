package gd.script.gdcc.util.type;

import gd.script.gdcc.type.GdBasisType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdProjectionType;
import gd.script.gdcc.type.GdTransform2DType;
import gd.script.gdcc.type.GdTransform3DType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/// Fixed signatures of builtin constructors supplied by the runtime rather than engine metadata.
public final class BuiltinConstructorShimSignatures {
    private BuiltinConstructorShimSignatures() {
    }

    /// Returns the immutable flat float parameter list, or null when no such shim exists.
    public static @Nullable List<GdType> flatFloatParameterTypes(GdType target, int arity) {
        var expectedArity = switch (target) {
            case GdTransform2DType _ -> 6;
            case GdTransform3DType _ -> 12;
            case GdBasisType _ -> 9;
            case GdProjectionType _ -> 16;
            default -> 0;
        };
        return expectedArity != 0 && arity == expectedArity
                ? Collections.nCopies(expectedArity, GdFloatType.FLOAT)
                : null;
    }
}
