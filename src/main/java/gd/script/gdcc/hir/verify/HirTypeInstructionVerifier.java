package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.util.type.ExplicitCastDecision;
import gd.script.gdcc.util.type.ExplicitCastSupport;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;

/// Checks the resolved routes of instructions that name a target type in text.
final class HirTypeInstructionVerifier {
    private static final int MAX_OBJECT_CHAIN_LENGTH = 1024;

    private HirTypeInstructionVerifier() {
    }

    static void checkObjectCast(@Nullable String targetName, GdType source, @Nullable GdType result,
                                HirInstructionFacts facts, String position) {
        if (!(resolveLeaf(targetName, facts) instanceof GdObjectType target)) {
            throw invalid(position, "expected a known canonical Object target, got '" + targetName + "'");
        }
        checkObjectChain(target, facts, position, "target");
        checkObjectSource(source, facts, position);
        switch (classify(source, target, facts)) {
            case IDENTITY, OBJECT_UPCAST, OBJECT_RUNTIME_CAST -> {
            }
            default ->
                    throw invalid(position, "object_cast cannot cast " + describe(source) + " to " + describe(target));
        }
        if (result != null) {
            HirFunctionVerifier.checkType(target, result, position + " result");
        }
    }

    static void checkBuiltinCast(@Nullable String targetName, GdType source, GdType result,
                                 HirInstructionFacts facts, String position) {
        var target = requireTarget(targetName, facts, position);
        if (target instanceof GdObjectType || target instanceof GdVariantType || target instanceof GdNilType
                || HirVariantTypeSupport.extensionType(target) == null) {
            throw invalid(position, "expected a runtime builtin target, got " + describe(target));
        }
        if (((source instanceof GdCallableType && target instanceof GdCallableType)
                || (source instanceof GdSignalType && target instanceof GdSignalType))
                && !HirTypeVerifier.sameValidatedType(source, target)) {
            throw invalid(position, "builtin_cast cannot change a Callable or Signal signature");
        }
        checkObjectSource(source, facts, position);
        if (classify(source, target, facts) != ExplicitCastDecision.BUILTIN_RUNTIME_CAST) {
            throw invalid(position, "builtin_cast requires a runtime builtin conversion; cannot cast "
                    + describe(source) + " to " + describe(target) + " on that route");
        }
        if (!(source instanceof GdVariantType) && !HirVariantTypeSupport.supportsPayload(source, facts)) {
            throw invalid(position, "cannot pack builtin_cast source " + describe(source));
        }
        // Container arguments constrain the result declaration, not the payload. The runtime cast
        // targets the base family; consumers needing matching metadata must establish it separately.
        HirFunctionVerifier.checkType(target, result, position + " result");
    }

    static void checkInstanceOf(@Nullable String targetName, GdType source, HirInstructionFacts facts, String position) {
        var target = requireTarget(targetName, facts, position);
        switch (target) {
            case GdVariantType _ -> throw invalid(position, "Variant is not a type-test target");
            case GdNilType _ when source instanceof GdVariantType ->
                    throw invalid(position, "Nil has no runtime type-test route for a Variant value");
            case GdObjectType _ -> checkObjectSource(source, facts, position);
            default -> {
            }
        }
        if (hasNilLeaf(target)) {
            throw invalid(position, "typed-container target '" + targetName + "' cannot distinguish a Nil leaf from Variant");
        }
    }

    private static GdType requireTarget(@Nullable String name, HirInstructionFacts facts, String position) {
        var target = resolveTarget(name, facts);
        if (target == null || target instanceof GdVoidType) {
            throw invalid(position, "unknown or unsupported target type '" + name + "'");
        }
        HirTypeVerifier.checkValueType(target, position + " target");
        if (target instanceof GdObjectType object) {
            checkObjectChain(object, facts, position, "target");
        }
        if (!HirVariantTypeSupport.supportsContainer(target, facts)) {
            throw invalid(position, "target type '" + name + "' is not supported by the typed-container ABI");
        }
        return target;
    }

    private static boolean hasNilLeaf(GdType target) {
        return switch (target) {
            case GdArrayType array -> array.getValueType() instanceof GdNilType;
            case GdDictionaryType dictionary -> dictionary.getKeyType() instanceof GdNilType
                    || dictionary.getValueType() instanceof GdNilType;
            default -> false;
        };
    }

    /// Resolves an unambiguous builtin or Object name, or a one-level container with resolved leaves.
    /// Callers still check their own ABI requirements and any required complete Object chains.
    static @Nullable GdType resolveTarget(@Nullable String name, HirInstructionFacts facts) {
        if (name == null || name.codePoints().anyMatch(HirTypeInstructionVerifier::isControlOrIgnorable)) {
            return null;
        }
        if (name.startsWith("Array[") && name.endsWith("]")) {
            if (hasConflictingBuiltinName("Array", facts)) {
                return null;
            }
            var element = resolveLeaf(trimSpaces(name.substring(6, name.length() - 1)), facts);
            return element == null ? null : new GdArrayType(element);
        }
        if (name.startsWith("Dictionary[") && name.endsWith("]")) {
            var comma = name.indexOf(',', 11);
            if (comma < 0 || hasConflictingBuiltinName("Dictionary", facts)) {
                return null;
            }
            var key = resolveLeaf(trimSpaces(name.substring(11, comma)), facts);
            var value = resolveLeaf(trimSpaces(name.substring(comma + 1, name.length() - 1)), facts);
            return key == null || value == null ? null : new GdDictionaryType(key, value);
        }
        return resolveLeaf(name, facts);
    }

    /// Resolves one canonical type atom without admitting a structured container hint.
    static @Nullable GdType resolveLeaf(@Nullable String name, HirInstructionFacts facts) {
        if (name == null || isMalformedIdentifier(name) || name.equals("null") || name.equals("Void")
                || facts.isAmbiguousTypeName(name)) {
            return null;
        }
        var builtin = ClassRegistry.tryParseStrictTextType(name, null);
        if (builtin != null && !(builtin instanceof GdObjectType)) {
            return facts.findObjectSuperclass(name) == null ? builtin : null;
        }
        return facts.findObjectSuperclass(name) != null ? new GdObjectType(name) : null;
    }

    private static boolean hasConflictingBuiltinName(String name, HirInstructionFacts facts) {
        return facts.isAmbiguousTypeName(name) || facts.findObjectSuperclass(name) != null;
    }

    static boolean isCanonicalIdentifier(@Nullable String text) {
        return text != null && !isMalformedIdentifier(text);
    }

    private static boolean isMalformedIdentifier(String text) {
        return !text.equals(text.trim()) || !ClassRegistry.isLegalGodotIdentifier(text)
                || text.codePoints().anyMatch(HirTypeInstructionVerifier::isControlOrIgnorable);
    }

    private static boolean isControlOrIgnorable(int codePoint) {
        return Character.isISOControl(codePoint) || Character.isIdentifierIgnorable(codePoint);
    }

    private static String trimSpaces(String text) {
        var start = 0;
        var end = text.length();
        while (start < end && text.charAt(start) == ' ') {
            start++;
        }
        while (start < end && text.charAt(end - 1) == ' ') {
            end--;
        }
        return text.substring(start, end);
    }

    private static ExplicitCastDecision classify(GdType source, GdType target, HirInstructionFacts facts) {
        return ExplicitCastSupport.classifyWithFacts(source, target, HirTypeVerifier::sameValidatedType,
                (from, to) -> findObjectUpcastDistance(from, to, facts) >= 0, HirVariantTypeSupport::extensionType);
    }

    private static void checkObjectSource(GdType source, HirInstructionFacts facts, String position) {
        if (source instanceof GdObjectType object) {
            checkObjectChain(object, facts, position, "source");
        }
    }

    private static void checkObjectChain(GdObjectType object, HirInstructionFacts facts, String position, String role) {
        if (!hasKnownObjectChain(object, facts)) {
            throw invalid(position, "Object " + role + " '" + object.className() + "' has an invalid or incomplete class chain");
        }
    }

    static boolean hasKnownObjectChain(GdObjectType object, HirInstructionFacts facts) {
        return walkObjectChain(object, null, facts) >= 0;
    }

    /// Returns the distance to an ancestor (zero for identity), or -1 if the relation or full chain is unknown.
    static int findObjectUpcastDistance(GdObjectType source, GdObjectType target, HirInstructionFacts facts) {
        return walkObjectChain(source, target, facts);
    }

    /// Checks the entire chain even after finding the requested ancestor.
    private static int walkObjectChain(GdObjectType source, @Nullable GdObjectType target, HirInstructionFacts facts) {
        var seen = new HashSet<String>();
        var current = source.className();
        var distance = target == null ? 0 : -1;
        for (var depth = 0; depth < MAX_OBJECT_CHAIN_LENGTH; depth++) {
            // The registry's public identifier check trims; here every raw facts hop must be exact.
            if (isMalformedIdentifier(current) || !seen.add(current)) {
                return -1;
            }
            var builtin = ClassRegistry.tryParseStrictTextType(current, null);
            if ((builtin != null && !(builtin instanceof GdObjectType)) || facts.isAmbiguousTypeName(current)) {
                return -1;
            }
            if (target != null && current.equals(target.className())) {
                distance = depth;
            }
            var parent = facts.findObjectSuperclass(current);
            if (parent == null) {
                return -1;
            }
            if (parent.isEmpty()) {
                return distance;
            }
            current = parent;
        }
        return -1;
    }

    private static String describe(GdType type) {
        return HirTypeVerifier.describeValidatedType(type);
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }
}
