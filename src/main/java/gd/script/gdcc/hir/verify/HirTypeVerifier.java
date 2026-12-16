package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdAABBType;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBasisType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdNodePathType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedNumericArrayType;
import gd.script.gdcc.type.GdPackedStringArrayType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdPlaneType;
import gd.script.gdcc.type.GdProjectionType;
import gd.script.gdcc.type.GdPureVectorType;
import gd.script.gdcc.type.GdQuaternionType;
import gd.script.gdcc.type.GdRect2Type;
import gd.script.gdcc.type.GdRect2iType;
import gd.script.gdcc.type.GdRidType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdTransform2DType;
import gd.script.gdcc.type.GdTransform3DType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.type.GdccForPackedArrayIterType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;


/// Structural operations on type expressions stored in HIR.
public final class HirTypeVerifier {
    private enum Visit {
        ACTIVE,
        CHECKED
    }

    private final IdentityHashMap<GdType, Visit> visits = new IdentityHashMap<>();

    private HirTypeVerifier() {
    }

    /// Checks that the type expression is finite and all required components are present.
    public static void checkShape(@Nullable GdType root, String position) {
        new HirTypeVerifier().checkType(root, position);
    }

    /// Class names must occupy one identifier, independently of what that identifier resolves to.
    public static boolean isClassName(@Nullable String name) {
        return name != null && ClassRegistry.isLegalGodotIdentifier(name)
                && name.codePoints().noneMatch(cp -> HirSymbolVerifier.isWhitespace(cp)
                || Character.isISOControl(cp) || Character.isIdentifierIgnorable(cp));
    }

    /// Compares two descriptions of the same type, without resolving names or checking assignability.
    public static boolean sameShape(GdType left, GdType right) {
        return new TypeComparison().compare(left, right);
    }

    private void checkType(@Nullable GdType root, @NotNull String position) {
        var pending = new ArrayDeque<CheckStep>();
        pending.push(new CheckType(root, new TypePosition(null, position)));
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case CheckType(var type, var location) -> enterType(pending, type, location);
                case FinishType(var type) -> visits.put(type, Visit.CHECKED);
            }
        }
    }

    private void enterType(
            ArrayDeque<CheckStep> pending, @Nullable GdType type, TypePosition position) {
        if (type == null) {
            throw new InvalidHirFunctionException(position.describe() + ": missing type");
        }
        var visit = visits.get(type);
        if (visit == Visit.CHECKED) {
            return;
        }
        if (visit == Visit.ACTIVE) {
            throw invalidType(position, type, "type graph contains a cycle");
        }
        visits.put(type, Visit.ACTIVE);
        pending.push(new FinishType(type));
        switch (type) {
            case GdObjectType(var name) -> {
                if (!isClassName(name)) {
                    throw invalidType(position, type, "expected a canonical class name");
                }
            }
            case GdArrayType array ->
                    pending.push(new CheckType(array.getValueType(), position.child(" array element")));
            case GdDictionaryType dictionary -> {
                pending.push(new CheckType(dictionary.getValueType(), position.child(" dictionary value")));
                pending.push(new CheckType(dictionary.getKeyType(), position.child(" dictionary key")));
            }
            case GdPackedNumericArrayType(var size, var element) -> {
                if (size == null) {
                    throw invalidType(position, type, "missing Packed element size");
                }
                pending.push(new CheckType(element, position.child(" Packed element")));
            }
            case GdPackedVectorArrayType(var element) ->
                    pending.push(new CheckType(element, position.child(" Packed element")));
            case GdSignalType(var parameters) -> pushParameters(pending, parameters, position, " Signal parameter ");
            case GdCallableType callable -> {
                pending.push(new CheckType(callable.returnType, position.child(" Callable return")));
                pushParameters(pending, callable.arguments, position, " Callable parameter ");
            }
            default -> {
            }
        }
    }

    private static void pushParameters(
            ArrayDeque<CheckStep> pending, @Nullable List<GdType> parameters, TypePosition position, String prefix) {
        if (parameters == null) {
            return;
        }
        for (var iterator = parameters.listIterator(parameters.size()); iterator.hasPrevious(); ) {
            var index = iterator.nextIndex();
            pending.push(new CheckType(iterator.previous(), position.child(prefix + index)));
        }
    }

    private static @NotNull InvalidHirFunctionException invalidType(
            TypePosition position, @NotNull GdType type, @NotNull String reason) {
        // The type itself may be cyclic: even Object.toString() can call its recursive hashCode().
        return new InvalidHirFunctionException(position.describe() + ": " + type.getClass().getSimpleName() + ": " + reason);
    }

    private sealed interface CheckStep {
    }

    private record CheckType(@Nullable GdType type, TypePosition position) implements CheckStep {
    }

    private record FinishType(@NotNull GdType type) implements CheckStep {
    }

    private record TypePosition(@Nullable TypePosition parent, String part) {
        private TypePosition child(String part) {
            return new TypePosition(this, part);
        }

        private String describe() {
            var parts = new ArrayDeque<String>();
            for (TypePosition position = this; position != null; position = position.parent) {
                parts.push(position.part);
            }
            return String.join("", parts);
        }
    }

    private static boolean isStateless(@NotNull GdType type) {
        return switch (type) {
            case GdBoolType _, GdIntType _, GdFloatType _, GdNilType _, GdVariantType _, GdVoidType _,
                 GdRidType _, GdStringType _, GdStringNameType _, GdNodePathType _, GdPackedStringArrayType _,
                 GdColorType _, GdAABBType _, GdBasisType _, GdPlaneType _, GdQuaternionType _,
                 GdRect2Type _, GdRect2iType _, GdProjectionType _, GdTransform2DType _, GdTransform3DType _ -> true;
            default -> false;
        };
    }

    private static final class TypeComparison {
        private record TypePair(@NotNull GdType left, @NotNull GdType right) {
        }

        private final ArrayDeque<TypePair> pending = new ArrayDeque<>();
        private final IdentityHashMap<GdType, Set<GdType>> seen = new IdentityHashMap<>();

        private boolean compare(@NotNull GdType left, @NotNull GdType right) {
            push(left, right);
            while (!pending.isEmpty()) {
                var pair = pending.pop();
                if (!compareNode(pair.left(), pair.right())) {
                    return false;
                }
            }
            return true;
        }

        private boolean compareNode(@NotNull GdType left, @NotNull GdType right) {
            if (left == right) {
                return true;
            }
            if (left.getClass() != right.getClass()) {
                return false;
            }
            if (isStateless(left)) {
                return true;
            }
            // A pair need only enqueue its checks once. Every enqueued check must pass.
            if (!seen.computeIfAbsent(left, _ -> Collections.newSetFromMap(new IdentityHashMap<>(1))).add(right)) {
                return true;
            }
            return switch (left) {
                case GdccForPackedArrayIterType iterator ->
                        iterator.familySlug().equals(((GdccForPackedArrayIterType) right).familySlug());
                // Other compiler types carry no state beyond their concrete kind.
                case GdCompilerType _ -> true;
                case GdArrayType array -> {
                    push(array.getValueType(), ((GdArrayType) right).getValueType());
                    yield true;
                }
                case GdDictionaryType dictionary -> {
                    var other = (GdDictionaryType) right;
                    push(dictionary.getValueType(), other.getValueType());
                    push(dictionary.getKeyType(), other.getKeyType());
                    yield true;
                }
                case GdObjectType(var name) -> name.equals(((GdObjectType) right).className());
                case GdPureVectorType vector -> vector.getDimension() == ((GdPureVectorType) right).getDimension();
                case GdPackedNumericArrayType(var size, var element) -> {
                    var other = (GdPackedNumericArrayType) right;
                    if (size != other.elementSize()) {
                        yield false;
                    }
                    push(element, other.elementType());
                    yield true;
                }
                case GdPackedVectorArrayType(var element) -> {
                    push(element, ((GdPackedVectorArrayType) right).elementType());
                    yield true;
                }
                case GdSignalType(var parameters) ->
                        pushParameters(parameters, ((GdSignalType) right).parameterTypes());
                case GdCallableType callable -> {
                    var other = (GdCallableType) right;
                    if (callable.nativeCallable != other.nativeCallable
                            || !pushParameters(callable.arguments, other.arguments)) {
                        yield false;
                    }
                    push(callable.returnType, other.returnType);
                    yield true;
                }
                default -> left.equals(right);
            };
        }

        private void push(@NotNull GdType left, @NotNull GdType right) {
            pending.push(new TypePair(left, right));
        }

        private boolean pushParameters(@Nullable List<GdType> left, @Nullable List<GdType> right) {
            if (left == null || right == null) {
                return left == right;
            }
            if (left.size() != right.size()) {
                return false;
            }
            var rightIterator = right.listIterator(right.size());
            for (var leftIterator = left.listIterator(left.size()); leftIterator.hasPrevious(); ) {
                push(leftIterator.previous(), rightIterator.previous());
            }
            return true;
        }
    }
}
