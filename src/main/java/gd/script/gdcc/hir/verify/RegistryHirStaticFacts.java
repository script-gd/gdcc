package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionEnumValue;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.gdextension.ExtensionSingleton;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind;
import gd.script.gdcc.hir.HirInstructionFacts.StaticAccessTarget;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.scope.ResolveRestriction;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.ScopeValueKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.util.type.BuiltinConstructorShimSignatures;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static gd.script.gdcc.hir.verify.HirStaticAccessVerifier.GLOBAL_SCOPE;
import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Proves the existing static routes without changing their registry winners or materializing values.
final class RegistryHirStaticFacts {
    private static final Pattern INTEGER = Pattern.compile("[+-]?(?:0|[1-9][0-9]*)");
    private static final Pattern DECIMAL = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    private RegistryHirStaticFacts() {
    }

    static @Nullable StaticAccessTarget findStaticAccessTarget(
            ClassRegistry registry, HirInstructionFacts facts, String startOwner, String name) {
        if (HirStaticAccessVerifier.isUnverifiedOwner(startOwner, facts) || !isCanonicalIdentifier(name)) {
            return null;
        }
        try {
            if (GLOBAL_SCOPE.equals(startOwner)) {
                return findGlobalValue(registry, facts, name);
            }
            var globalEnum = registry.findGlobalEnum(startOwner);
            if (globalEnum != null) {
                // A real dotted global key is not an alias for a class enum with the same spelling.
                RegistryHirTypeFacts.readExtensionType((globalEnum.isBitfield() ? "bitfield::" : "enum::") + startOwner,
                        "static global enum", registry, facts);
                return findEnumValue(globalEnum.values(), name) != null
                        ? intTarget(startOwner, startOwner, StaticAccessKind.GLOBAL_ENUM) : null;
            }
            if (!isCanonicalIdentifier(startOwner)) {
                return null;
            }
            var builtin = registry.findBuiltinClass(startOwner);
            if (builtin != null) {
                return findBuiltinValue(builtin, facts, registry, startOwner, name);
            }
            var chain = RegistryHirTypeFacts.readObjectChain(registry, facts, startOwner);
            if (chain.isEmpty()) {
                return null;
            }
            return chain.getFirst() instanceof ExtensionGdClass
                    ? findEngineValue(chain, startOwner, name)
                    : findGdccField(chain, startOwner, name);
        } catch (IllegalArgumentException | InvalidHirFunctionException _) {
            return null;
        }
    }

    private static @Nullable StaticAccessTarget findGlobalValue(
            ClassRegistry registry, HirInstructionFacts facts, String name) {
        if (registry.isSingleton(name)) {
            var type = registry.findSingletonType(name);
            var binding = registry.resolveValueHere(name, ResolveRestriction.staticContext()).allowedValueOrNull();
            if (type == null || binding == null || binding.kind() != ScopeValueKind.SINGLETON
                    || !(binding.declaration() instanceof ExtensionSingleton(var lookupName, var declaredType))
                    || !name.equals(lookupName) || !type.className().equals(declaredType)) {
                return null;
            }
            var owner = facts.findObjectClass(type.className());
            return owner != null && owner.ownerKind() == ScopeOwnerKind.ENGINE
                    && HirTypeInstructionVerifier.hasKnownObjectChain(type, facts)
                    ? new StaticAccessTarget(GLOBAL_SCOPE, GLOBAL_SCOPE, StaticAccessKind.SINGLETON, type, false)
                    : null;
        }
        return registry.findGlobalConstant(name) != null
                ? intTarget(GLOBAL_SCOPE, GLOBAL_SCOPE, StaticAccessKind.GLOBAL_INT) : null;
    }

    private static @Nullable StaticAccessTarget findBuiltinValue(
            ExtensionBuiltinClass builtin, HirInstructionFacts facts, ClassRegistry registry, String start, String name) {
        var constant = findUnique(builtin.constants(), candidate -> name.equals(candidate.name()));
        if (constant != null) {
            var rawType = constant.type();
            if (rawType == null) {
                return null;
            }
            var type = RegistryHirTypeFacts.readExtensionType(rawType, "static builtin constant", registry, facts);
            // Static literal generation uses the ordinary declared-type parser, not the signature parser.
            var legacyType = registry.tryResolveDeclaredType(rawType);
            return legacyType != null && HirTypeVerifier.sameValidatedType(type, legacyType)
                    && hasBuiltinLiteralRoute(type, constant.value(), facts)
                    ? new StaticAccessTarget(start, start, StaticAccessKind.BUILTIN_CONSTANT, type, false)
                    : null;
        }
        return hasClassEnumValue(builtin.enums(), ExtensionBuiltinClass.ClassEnum::name,
                ExtensionBuiltinClass.ClassEnum::values, name)
                ? intTarget(start, start, StaticAccessKind.BUILTIN_ENUM) : null;
    }

    private static @Nullable StaticAccessTarget findEngineValue(List<ClassDef> chain, String start, String name) {
        if (!chain.stream().allMatch(ExtensionGdClass.class::isInstance)) {
            return null;
        }
        // The whole engine constant search precedes the enum search, even for a nearer enum value.
        for (var definition : chain) {
            var owner = (ExtensionGdClass) definition;
            var constant = findUnique(owner.constants(), candidate -> name.equals(candidate.name()));
            if (constant != null) {
                return constant.value() != null && isInteger(constant.value().trim())
                        ? intTarget(start, owner.name(), StaticAccessKind.ENGINE_CONSTANT) : null;
            }
        }
        for (var definition : chain) {
            var owner = (ExtensionGdClass) definition;
            if (hasClassEnumValue(owner.enums(), ExtensionGdClass.ClassEnum::name,
                    ExtensionGdClass.ClassEnum::values, name)) {
                return intTarget(start, owner.name(), StaticAccessKind.ENGINE_ENUM);
            }
        }
        return null;
    }

    private static @Nullable StaticAccessTarget findGdccField(List<ClassDef> chain, String start, String name) {
        if (!(chain.getFirst() instanceof LirClassDef)) {
            return null;
        }
        for (var definition : chain) {
            var field = findUnique(findDeclaredProperties(definition), candidate -> {
                var fieldName = candidate.getName();
                if (fieldName == null) {
                    throw new IllegalArgumentException("missing static declaration name");
                }
                return fieldName.equals(name) && candidate.isStatic();
            });
            if (field != null) {
                // An intervening declaration wins the lookup even if it cannot prove backing storage.
                if (!(definition instanceof LirClassDef)) {
                    return null;
                }
                var type = field.getType();
                return HirStaticAccessVerifier.supportsGdccFieldCopy(type)
                        ? new StaticAccessTarget(start, definition.getName(), StaticAccessKind.GDCC_FIELD, type, true)
                        : null;
            }
        }
        return null;
    }

    private static @Nullable List<? extends PropertyDef> findDeclaredProperties(ClassDef owner) {
        try {
            return owner.getProperties();
        } catch (UnsupportedOperationException _) {
            return null;
        }
    }

    private static StaticAccessTarget intTarget(String start, String owner, StaticAccessKind kind) {
        return new StaticAccessTarget(start, owner, kind, GdIntType.INT, false);
    }

    private static <E> boolean hasClassEnumValue(@Nullable List<E> groups, Function<E, String> groupName,
                                                 Function<E, List<ExtensionEnumValue>> values, String name) {
        var group = findUnique(groups, candidate -> findEnumValue(values.apply(candidate), name) != null);
        if (group == null) {
            return false;
        }
        var declaring = groupName.apply(group);
        if (!isCanonicalIdentifier(declaring)) {
            throw new IllegalArgumentException("invalid static enum declaration");
        }
        return findUnique(groups, candidate -> declaring.equals(groupName.apply(candidate))) != null;
    }

    private static @Nullable ExtensionEnumValue findEnumValue(@Nullable List<ExtensionEnumValue> values, String name) {
        return findUnique(values, candidate -> name.equals(candidate.name()));
    }

    /// Distinguishes an absent declaration from a malformed or ambiguous match that must not fall through.
    private static <T> @Nullable T findUnique(@Nullable List<T> entries, Predicate<T> matches) {
        if (entries == null) {
            throw new IllegalArgumentException("missing static declaration metadata");
        }
        T found = null;
        for (var entry : entries) {
            if (entry == null) {
                throw new IllegalArgumentException("missing static declaration");
            }
            if (matches.test(entry)) {
                if (found != null) {
                    throw new IllegalArgumentException("ambiguous static declaration");
                }
                found = entry;
            }
        }
        return found;
    }

    private static boolean hasBuiltinLiteralRoute(GdType type, @Nullable String raw, HirInstructionFacts facts) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        var text = raw.trim();
        if (type instanceof GdIntType) {
            return isInteger(text);
        }
        if (type instanceof GdFloatType) {
            return isFloat(text);
        }
        if (type instanceof GdBoolType) {
            return "true".equals(text) || "false".equals(text);
        }
        var open = text.indexOf('(');
        if (open < 1 || !text.endsWith(")") || !type.getTypeName().equals(text.substring(0, open))) {
            return false;
        }
        var args = text.substring(open + 1, text.length() - 1).split(",", -1);
        for (var index = 0; index < args.length; index++) {
            args[index] = args[index].trim();
            if (!isFloat(args[index])) {
                return false;
            }
        }
        // Prove the first applicable constructor using actual fixed metadata and flat runtime shims.
        // Do not use the legacy materializer's fallback that guesses types from arbitrary expressions.
        var signatures = facts.findBuiltinConstructorParameters(type);
        if (signatures.isEmpty()) {
            return false;
        }
        for (var signature : signatures) {
            if (signature.size() != args.length) {
                continue;
            }
            var matches = true;
            for (var index = 0; index < args.length && matches; index++) {
                matches = switch (signature.get(index)) {
                    case GdIntType _ -> INTEGER.matcher(args[index]).matches();
                    case GdFloatType _ -> true;
                    case GdBoolType _, GdStringType _, GdStringNameType _, GdArrayType _, GdDictionaryType _ -> false;
                    // A same-arity unproved earlier overload might win the existing C dispatch.
                    default -> throw new IllegalArgumentException("unverified builtin literal parameter");
                };
            }
            if (matches) {
                for (var index = 0; index < args.length; index++) {
                    if (signature.get(index) instanceof GdIntType && !isIntComponent(args[index])) {
                        return false;
                    }
                }
                return true;
            }
        }
        return BuiltinConstructorShimSignatures.flatFloatParameterTypes(type, args.length) != null;
    }

    private static boolean isInteger(String text) {
        if (!INTEGER.matcher(text).matches()) {
            return false;
        }
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException _) {
            return false;
        }
    }

    private static boolean isIntComponent(String text) {
        var value = Long.parseLong(text);
        return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
    }

    private static boolean isFloat(String text) {
        return switch (text.toLowerCase(Locale.ROOT)) {
            case "inf", "+inf", "-inf", "infinity", "+infinity", "-infinity", "nan" -> true;
            default -> DECIMAL.matcher(text).matches()
                    && (text.contains(".") || text.contains("e") || text.contains("E")
                    ? Double.isFinite(Double.parseDouble(text)) : isInteger(text));
        };
    }
}
