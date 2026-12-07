package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.util.type.BuiltinConstructorShimSignatures;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.hasKnownObjectChain;
import static gd.script.gdcc.hir.verify.HirTypeVerifier.describeValidatedType;
import static gd.script.gdcc.hir.verify.HirTypeVerifier.sameValidatedType;

/// Checks construction routes using the validated types of the SSA result and operands.
final class HirConstructionVerifier {
    private HirConstructionVerifier() {
    }

    static void checkBuiltin(GdType result, List<GdType> arguments, HirInstructionFacts facts, String position) {
        if (result instanceof GdObjectType || result instanceof GdVariantType
                || HirVariantTypeSupport.extensionType(result) == null) {
            throw invalid(position, "expected a builtin result type, got " + describeValidatedType(result));
        }
        for (var i = 0; i < arguments.size(); i++) {
            var argument = arguments.get(i);
            var argumentPosition = position + " argument " + (i + 1);
            if (argument instanceof GdObjectType object && !hasKnownObjectChain(object, facts)) {
                throw invalid(argumentPosition, describeValidatedType(object) + " has no known canonical class chain");
            }
            checkContainerAbi(argument, facts, argumentPosition);
        }

        switch (result) {
            case GdArrayType array when !array.isGenericArray() -> {
                checkFreshContainer(result, facts, position);
                if (arguments.size() > 1
                        || (!arguments.isEmpty() && !(arguments.getFirst() instanceof GdArrayType))) {
                    throw invalid(position, "typed Array constructor expects zero arguments or one Array argument");
                }
                return;
            }
            case GdDictionaryType dictionary when !dictionary.isGenericDictionary() -> {
                checkFreshContainer(result, facts, position);
                if (arguments.size() > 1
                        || (!arguments.isEmpty() && !(arguments.getFirst() instanceof GdDictionaryType))) {
                    throw invalid(position, "typed Dictionary constructor expects zero arguments or one Dictionary argument");
                }
                return;
            }
            case GdPackedArrayType packed -> {
                if (arguments.size() > 1 || (!arguments.isEmpty()
                        && !(arguments.getFirst() instanceof GdArrayType)
                        && !sameValidatedType(packed, arguments.getFirst()))) {
                    throw invalid(position,
                            "Packed constructor expects zero arguments, one same-family Packed argument, or one Array argument");
                }
            }
            default -> {}
        }

        checkBuiltinSignature(result, arguments, facts, position);
    }

    static void checkArray(@Nullable String hint, GdType result, HirInstructionFacts facts, String position) {
        switch (result) {
            case GdArrayType array -> {
                checkHint(hint, array.getValueType(), facts, position + " element");
                checkFreshContainer(array, facts, position);
            }
            case GdPackedArrayType packed -> {
                if (hint != null) {
                    throw invalid(position, "Packed array construction must not provide an element hint");
                }
                checkBuiltinSignature(packed, List.of(), facts, position);
            }
            default -> throw invalid(position, "expected an Array or Packed array result, got "
                    + describeValidatedType(result));
        }
    }

    static void checkDictionary(@Nullable String keyHint, @Nullable String valueHint, GdType result,
                                HirInstructionFacts facts, String position) {
        if (!(result instanceof GdDictionaryType dictionary)) {
            throw invalid(position, "expected a Dictionary result, got " + describeValidatedType(result));
        }
        checkHint(keyHint, dictionary.getKeyType(), facts, position + " key");
        checkHint(valueHint, dictionary.getValueType(), facts, position + " value");
        checkFreshContainer(dictionary, facts, position);
    }

    static void checkContainerLiteral(GdType result, List<GdType> elements, HirInstructionFacts facts, String position) {
        switch (result) {
            case GdArrayType array -> {
                checkFreshContainer(array, facts, position);
                for (var i = 0; i < elements.size(); i++) {
                    checkLiteralSlot(array.getValueType(), elements.get(i), array.isGenericArray(), facts,
                            position + " element " + (i + 1));
                }
            }
            case GdDictionaryType dictionary -> {
                if ((elements.size() & 1) != 0) {
                    throw invalid(position, "Dictionary literal requires an even number of key/value operands");
                }
                checkFreshContainer(dictionary, facts, position);
                for (var i = 0; i < elements.size(); i += 2) {
                    var pair = i / 2 + 1;
                    checkLiteralSlot(dictionary.getKeyType(), elements.get(i), dictionary.isGenericDictionary(), facts,
                            position + " key " + pair);
                    checkLiteralSlot(dictionary.getValueType(), elements.get(i + 1), dictionary.isGenericDictionary(),
                            facts, position + " value " + pair);
                }
            }
            default -> throw invalid(position, "expected an Array or Dictionary literal result, got "
                    + describeValidatedType(result));
        }
    }

    static void checkObject(@Nullable String className, GdType result, HirInstructionFacts facts, String position) {
        if (!(HirTypeInstructionVerifier.resolveLeaf(className, facts) instanceof GdObjectType target)
                || !hasKnownObjectChain(target, facts)) {
            throw invalid(position, "unknown or unsupported Object class '" + className + "'");
        }
        var canonicalName = target.className();
        var objectClass = facts.findObjectClass(canonicalName);
        if (objectClass == null || (objectClass.ownerKind() != ScopeOwnerKind.ENGINE
                && objectClass.ownerKind() != ScopeOwnerKind.GDCC)
                || !Objects.equals(objectClass.superName(), facts.findObjectSuperclass(canonicalName))) {
            throw invalid(position, "unknown construction facts for Object class '" + canonicalName + "'");
        }
        if (objectClass.isAbstract() || !objectClass.isConstructible()) {
            throw invalid(position, "Object class '" + canonicalName + "' is abstract or not constructible");
        }
        checkExactType(target, result, position + " result");
    }

    private static void checkBuiltinSignature(
            GdType result, List<GdType> arguments, HirInstructionFacts facts, String position) {
        var bindingCopy = arguments.size() == 1 && sameBindingFamily(result, arguments.getFirst());
        var signatures = facts.findBuiltinConstructorParameters(result);
        var matched = false;
        for (var parameters : signatures) {
            if (parameters == null) {
                throw invalid(position, "missing builtin constructor signature");
            }
            if (parameters.size() != arguments.size()) {
                continue;
            }
            for (var i = 0; i < parameters.size(); i++) {
                HirTypeVerifier.checkValueTypeWithKnownObjectChains(parameters.get(i), facts,
                        position + " signature parameter " + (i + 1));
            }
            // A same-family copy uses the raw engine signature but preserves the source's declared binding type.
            if (bindingCopy ? sameBindingFamily(result, parameters.getFirst()) : matchesParameters(parameters, arguments)) {
                if (matched) {
                    throw invalid(position, "ambiguous builtin constructor signature for " + describeValidatedType(result));
                }
                matched = true;
            }
        }
        if (matched) {
            if (bindingCopy) {
                checkExactType(arguments.getFirst(), result, position + " copy result");
            }
            return;
        }
        var shim = BuiltinConstructorShimSignatures.flatFloatParameterTypes(result, arguments.size());
        if (shim == null || !matchesParameters(shim, arguments)) {
            var actual = arguments.stream().map(HirTypeVerifier::describeValidatedType).toList();
            throw invalid(position, "no exact builtin constructor signature for " + describeValidatedType(result)
                    + " with arguments " + actual);
        }
    }

    private static boolean sameBindingFamily(GdType left, GdType right) {
        return (left instanceof GdCallableType && right instanceof GdCallableType)
                || (left instanceof GdSignalType && right instanceof GdSignalType);
    }

    private static boolean matchesParameters(List<GdType> parameters, List<GdType> arguments) {
        for (var i = 0; i < parameters.size(); i++) {
            var parameter = parameters.get(i);
            var argument = arguments.get(i);
            // The engine's raw Array and Dictionary parameters consume any ABI-supported member of that family.
            if (!(parameter instanceof GdArrayType array && array.isGenericArray() && argument instanceof GdArrayType)
                    && !(parameter instanceof GdDictionaryType dictionary && dictionary.isGenericDictionary()
                    && argument instanceof GdDictionaryType)
                    && !sameValidatedType(parameter, argument)) {
                return false;
            }
        }
        return true;
    }

    private static void checkHint(
            @Nullable String hint, GdType actual, HirInstructionFacts facts, String position) {
        var expected = hint == null ? GdVariantType.VARIANT : HirTypeInstructionVerifier.resolveLeaf(hint, facts);
        if (expected == null || hint != null && !hint.equals(expected.getTypeName())) {
            throw invalid(position, "unknown or unsupported type hint '" + hint + "'");
        }
        checkExactType(expected, actual, position + " type hint");
    }

    private static void checkFreshContainer(GdType type, HirInstructionFacts facts, String position) {
        checkContainerAbi(type, facts, position);
        // The constructor emits the same NIL tag and empty class name for a Nil and a Variant leaf.
        if (switch (type) {
            case GdArrayType array -> array.getValueType() instanceof GdNilType;
            case GdDictionaryType dictionary -> dictionary.getKeyType() instanceof GdNilType
                    || dictionary.getValueType() instanceof GdNilType;
            default -> false;
        }) {
            throw invalid(position, "typed-container constructor cannot distinguish a Nil leaf from Variant");
        }
    }

    private static void checkContainerAbi(GdType type, HirInstructionFacts facts, String position) {
        if (!HirVariantTypeSupport.supportsContainer(type, facts)) {
            throw invalid(position, describeValidatedType(type) + " is not supported by the typed-container ABI");
        }
    }

    private static void checkLiteralSlot(GdType expected, GdType actual, boolean plain, HirInstructionFacts facts,
                                         String position) {
        if (!plain) {
            checkExactType(expected, actual, position);
        } else if (!(actual instanceof GdVariantType) && !HirVariantTypeSupport.supportsPayload(actual, facts)) {
            throw invalid(position, "cannot pack " + describeValidatedType(actual) + " as Variant");
        }
    }

    private static void checkExactType(GdType expected, GdType actual, String position) {
        if (!sameValidatedType(expected, actual)) {
            throw invalid(position, "expected " + describeValidatedType(expected) + ", got " + describeValidatedType(actual));
        }
    }

    private static InvalidHirFunctionException invalid(String position, String detail) {
        return new InvalidHirFunctionException(position + ": " + detail);
    }
}
