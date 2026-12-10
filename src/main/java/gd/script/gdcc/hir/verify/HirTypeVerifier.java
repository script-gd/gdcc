package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdAABBType;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBasisType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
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
import gd.script.gdcc.type.PrimitiveSize;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/// Checks the HIR type domain without relying on assignment or ABI rules.
final class HirTypeVerifier {
    private enum Visit {
        ACTIVE,
        CHECKED
    }

    private final IdentityHashMap<GdType, Visit> visits = new IdentityHashMap<>();
    private final @Nullable HirInstructionFacts objectFacts;

    private HirTypeVerifier(@Nullable HirInstructionFacts objectFacts) {
        this.objectFacts = objectFacts;
    }

    static void checkValueType(@Nullable GdType type, @NotNull String position) {
        checkRootType(type, null, position, false);
    }

    /// Checks the value type and requires a complete canonical class chain at each Object node.
    static void checkValueTypeWithKnownObjectChains(
            @Nullable GdType type, @NotNull HirInstructionFacts facts, @NotNull String position) {
        checkRootType(type, facts, position, false);
    }

    static void checkRootType(@Nullable GdType type, @Nullable HirInstructionFacts objectFacts,
                              @NotNull String position, boolean allowVoid) {
        new HirTypeVerifier(objectFacts).checkType(type, position, allowVoid);
    }

    /// Compares exact semantic types after both graphs have been checked and while they remain unchanged.
    static boolean sameValidatedType(@NotNull GdType left, @NotNull GdType right) {
        return new TypeComparison().compare(left, right);
    }

    /// Describes a checked type in a mismatch diagnostic, including state not shown in its usual name.
    static @NotNull String describeValidatedType(@NotNull GdType type) {
        return HirTypeDescription.describe(type);
    }

    private void checkType(@Nullable GdType root, @NotNull String position, boolean allowVoid) {
        var pending = new ArrayDeque<CheckStep>();
        pending.push(new CheckType(root, new TypePosition(null, position), allowVoid));
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case CheckType(var type, var location, var canBeVoid) -> enterType(pending, type, location, canBeVoid);
                case FinishType(var type, var location) -> finishType(type, location);
            }
        }
    }

    private void enterType(
            ArrayDeque<CheckStep> pending, @Nullable GdType type, TypePosition position, boolean allowVoid) {
        if (type == null) {
            throw new InvalidHirFunctionException(position.describe() + ": missing type");
        }
        // A shared void node can be legal in a return and illegal in a value position.
        if (!allowVoid && type instanceof GdVoidType) {
            throw invalidType(position, type, "void is only allowed as a return type");
        }
        var visit = visits.get(type);
        if (visit == Visit.CHECKED) {
            return;
        }
        if (visit == Visit.ACTIVE) {
            throw invalidType(position, type, "type graph contains a cycle");
        }
        visits.put(type, Visit.ACTIVE);
        pending.push(new FinishType(type, position));
        switch (type) {
            case GdCompilerType _ -> throw invalidType(position, type, "compiler-only type is not allowed in HIR");
            case GdObjectType object -> {
                var className = object.className();
                // GdObjectType does not enforce its non-null class name at construction.
                //noinspection ConstantValue
                if (className == null || className.isBlank()) {
                    throw invalidType(position, type, "missing canonical class name");
                }
                if (objectFacts != null && !HirTypeInstructionVerifier.hasKnownObjectChain(object, objectFacts)) {
                    throw invalidType(position, type, "Object '" + className + "' has no known canonical class chain");
                }
            }
            case GdPureVectorType vector -> {
                var dimension = vector.getDimension();
                if (dimension < 2 || dimension > 4) {
                    throw invalidType(position, type, "unsupported vector dimension " + dimension);
                }
            }
            case GdArrayType array ->
                    pending.push(new CheckType(array.getValueType(), position.child(" array element"), false));
            case GdDictionaryType dictionary -> {
                pending.push(new CheckType(dictionary.getValueType(), position.child(" dictionary value"), false));
                pending.push(new CheckType(dictionary.getKeyType(), position.child(" dictionary key"), false));
            }
            case GdPackedNumericArrayType(_, var element) ->
                    pending.push(new CheckType(element, position.child(" Packed element"), false));
            case GdPackedVectorArrayType(var element) ->
                    pending.push(new CheckType(element, position.child(" Packed element"), false));
            case GdSignalType(var parameters) -> pushParameters(pending, parameters, position, " Signal parameter ");
            case GdCallableType callable -> {
                pending.push(new CheckType(callable.returnType, position.child(" Callable return"), true));
                pushParameters(pending, callable.arguments, position, " Callable parameter ");
            }
            default -> {
                if (!isStateless(type)) {
                    throw invalidType(position, type, "unsupported HIR type");
                }
            }
        }
    }

    private void finishType(@NotNull GdType type, TypePosition position) {
        // Check the container shape only after each member's type graph has passed validation.
        switch (type) {
            case GdArrayType array -> checkContainerMember(array.getValueType(), position, " array element");
            case GdDictionaryType dictionary -> {
                checkContainerMember(dictionary.getKeyType(), position, " dictionary key");
                checkContainerMember(dictionary.getValueType(), position, " dictionary value");
            }
            case GdPackedNumericArrayType(var size, var element) -> {
                var supported = size == PrimitiveSize.SIZE_32 || size == PrimitiveSize.SIZE_64
                        || (size == PrimitiveSize.SIZE_8 && element instanceof GdIntType);
                if (!supported) {
                    var width = size == null ? "null" : Integer.toString(size.toInt());
                    throw invalidType(position, type,
                            "unsupported Packed numeric width " + width + " for " + element.getClass().getSimpleName());
                }
            }
            case GdPackedVectorArrayType(var element) -> {
                if (!(element instanceof GdFloatVectorType || element instanceof GdColorType)) {
                    throw invalidType(position, type,
                            "unsupported Packed vector element " + element.getClass().getSimpleName());
                }
            }
            default -> {}
        }
        visits.put(type, Visit.CHECKED);
    }

    private static void checkContainerMember(GdType member, TypePosition position, String role) {
        var isTypedContainer = switch (member) {
            case GdArrayType array -> !array.isGenericArray();
            case GdDictionaryType dictionary -> !dictionary.isGenericDictionary();
            default -> false;
        };
        if (isTypedContainer) {
            throw invalidType(position.child(role), member, "directly nested typed container is not allowed");
        }
    }

    private static void pushParameters(
            ArrayDeque<CheckStep> pending, @Nullable List<GdType> parameters, TypePosition position, String prefix) {
        if (parameters == null) {
            return;
        }
        for (var iterator = parameters.listIterator(parameters.size()); iterator.hasPrevious(); ) {
            var index = iterator.nextIndex();
            pending.push(new CheckType(iterator.previous(), position.child(prefix + index), false));
        }
    }

    private static @NotNull InvalidHirFunctionException invalidType(
            TypePosition position, @NotNull GdType type, @NotNull String reason) {
        // The type itself may be cyclic: even Object.toString() can call its recursive hashCode().
        return new InvalidHirFunctionException(position.describe() + ": " + type.getClass().getSimpleName() + ": " + reason);
    }

    private sealed interface CheckStep {}

    private record CheckType(@Nullable GdType type, TypePosition position, boolean allowVoid) implements CheckStep {}

    private record FinishType(@NotNull GdType type, TypePosition position) implements CheckStep {}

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
        private record TypePair(@NotNull GdType left, @NotNull GdType right) {}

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
                default -> false;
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
