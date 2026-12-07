package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.ScopeMethodResolutionException;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.PropertyAccessor;
import gd.script.gdcc.hir.HirInstructionFacts.PropertyTarget;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeMethodParameter;
import gd.script.gdcc.scope.resolver.ScopeMethodResolver;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Proves the declared component or engine accessor path without admitting a dynamic fallback.
final class RegistryHirPropertyFacts {
    private RegistryHirPropertyFacts() {
    }

    static @Nullable PropertyTarget findPropertyTarget(ClassRegistry registry, HirInstructionFacts facts,
                                                       GdType receiver, String name) {
        if (!isCanonicalIdentifier(name)) {
            return null;
        }
        try {
            HirTypeVerifier.checkValueType(receiver, "property receiver");
            if (receiver instanceof GdObjectType(var owner)) {
                return findObjectProperty(registry, facts, owner, name);
            }
            return findBuiltinComponent(registry, facts, receiver, name);
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
    }

    private static @Nullable PropertyTarget findObjectProperty(ClassRegistry registry, HirInstructionFacts facts,
                                                               String receiver, String name) {
        var chain = RegistryHirTypeFacts.readObjectChain(registry, facts, receiver);
        for (var owner : chain) {
            if (owner instanceof ExtensionGdClass engine && engine.properties() == null) {
                return null;
            }
            var properties = owner.getProperties();
            if (properties.stream().anyMatch(Objects::isNull)) {
                return null;
            }
            var matches = properties.stream().filter(property -> name.equals(property.getName())).limit(2).toList();
            if (matches.isEmpty()) {
                continue;
            }
            // A nearer unsupported or ambiguous declaration still shadows inherited ones.
            if (matches.size() != 1 || !(owner instanceof ExtensionGdClass engine)
                    || !(matches.getFirst() instanceof ExtensionGdClass.PropertyInfo property)) {
                return null;
            }
            var type = readPropertyType(registry, facts, engine, property);
            if (type == null) {
                return null;
            }
            var getter = property.isReadable()
                    ? findAccessor(registry, facts, engine, property.getter(), type, property.index(), false) : null;
            var setter = property.isWritable()
                    ? findAccessor(registry, facts, engine, property.setter(), type, property.index(), true) : null;
            return new PropertyTarget(ScopeOwnerKind.ENGINE, engine.name(), type,
                    property.isReadable(), property.isWritable(), getter, setter);
        }
        return null;
    }

    private static @Nullable PropertyTarget findBuiltinComponent(ClassRegistry registry, HirInstructionFacts facts,
                                                                 GdType receiver, String name) {
        var builtin = RegistryHirBuiltinAccessFacts.findBuiltin(registry, facts, receiver);
        var owner = receiver.getTypeName();
        if (builtin == null || !owner.equals(builtin.name())
                || builtin.members() == null || builtin.members().stream().anyMatch(Objects::isNull)) {
            return null;
        }
        // This is the same raw declaration that supplies the synthesized property and the C getter.
        var matches = builtin.members().stream().filter(member -> name.equals(member.name())).limit(2).toList();
        if (matches.size() != 1) {
            return null;
        }
        var type = RegistryHirTypeFacts.readExtensionType(matches.getFirst().type(),
                "Builtin member '" + owner + "." + name + "'", registry, facts);
        return isPropertyValue(type, facts) ? new PropertyTarget(ScopeOwnerKind.BUILTIN, owner, type,
                true, false, null, null) : null;
    }

    private static @Nullable GdType readPropertyType(ClassRegistry registry, HirInstructionFacts facts,
                                                     ExtensionGdClass owner, ExtensionGdClass.PropertyInfo property) {
        var site = "Engine property '" + owner.name() + "." + property.name() + "'";
        var rawType = property.type();
        if (rawType == null) {
            return null;
        }
        var type = rawType.indexOf(',') < 0 ? RegistryHirTypeFacts.readExtensionType(rawType, site, registry, facts)
                : readUnionPropertyType(registry, facts, rawType);
        // The exact declaration and the existing C path must agree on its value type.
        return type != null && isPropertyValue(type, facts) && HirTypeVerifier.sameValidatedType(type, property.getType())
                ? type : null;
    }

    /// Editor union hints apply only to property declarations. Prove every member against
    /// this registry rather than trusting an earlier load's process-wide union mapping.
    private static @Nullable GdType readUnionPropertyType(ClassRegistry registry, HirInstructionFacts facts,
                                                          String rawType) {
        var members = rawType.split(",", -1);
        var base = readEngineChain(registry, facts, members[0]);
        if (base.isEmpty()) {
            return null;
        }
        var excluded = members[1].startsWith("-");
        var candidates = new ArrayList<>(base.stream().map(ClassDef::getName).toList());
        var seen = new HashSet<String>();
        seen.add(members[0]);
        for (var index = 1; index < members.length; index++) {
            var member = members[index];
            if (excluded != member.startsWith("-")) {
                return null;
            }
            var name = excluded ? member.substring(1) : member;
            var chain = readEngineChain(registry, facts, name);
            if (!seen.add(name) || chain.isEmpty()) {
                return null;
            }
            var owners = chain.stream().map(ClassDef::getName).toList();
            if (excluded) {
                if (!owners.contains(members[0])) {
                    return null;
                }
            } else {
                candidates.retainAll(owners);
            }
        }
        return candidates.isEmpty() ? null : new GdObjectType(candidates.getFirst());
    }

    private static @Nullable PropertyAccessor findAccessor(ClassRegistry registry, HirInstructionFacts facts,
                                                           ExtensionGdClass owner, @Nullable String name,
                                                           GdType propertyType, @Nullable Integer index,
                                                           boolean isSetter) {
        if (!isCanonicalIdentifier(name) || name.equals("_init") || name.equals("new")) {
            return null;
        }
        var args = accessorArguments(propertyType, index, isSetter);
        try {
            var chain = readEngineChain(registry, facts, owner.name());
            if (chain.isEmpty() || chain.stream().anyMatch(engine -> engine.methods() == null
                    || engine.methods().stream().anyMatch(method -> method == null || method.name() == null
                    || name.equals(method.name()) && hasMalformedAccessorParameters(method)))) {
                return null;
            }
            // Select exactly as the existing property route does, then prove the selected bind
            // with the strict decoder. Filtering out a bad winner could instead admit a different bind.
            var result = ScopeMethodResolver.resolveInstanceMethod(registry, new GdObjectType(owner.name()), name, args);
            if (!(result instanceof ScopeMethodResolver.Resolved(var selected))
                    || !(selected.function() instanceof ExtensionGdClass.ClassMethod method)
                    || selected.ownerKind() != ScopeOwnerKind.ENGINE || method.isStatic() || method.isVirtual()
                    || method.isVararg() || method.hash() == 0L || selected.parameters().size() != args.size()) {
                return null;
            }
            var exactMethods = ScopeMethodResolver.readDeclaredMethods(ScopeOwnerKind.ENGINE, selected.ownerClass(),
                    name, selected.ownerDistance(), false,
                    (type, site) -> RegistryHirTypeFacts.readExtensionType(type, site, registry, facts));
            for (var exact : exactMethods) {
                if (exact.function() != method) {
                    continue;
                }
                var params = exact.parameters().stream().map(ScopeMethodParameter::type).toList();
                var returned = exact.returnType();
                if (!HirTypeVerifier.sameValidatedType(returned, selected.returnType())
                        || isSetter && !(returned instanceof GdVoidType)
                        || !isSetter && (!isPropertyValue(returned, facts)
                        || !HirCallValueCompatibility.isCompatible(returned, propertyType, facts)
                        || !registry.checkAssignable(returned, propertyType))) {
                    return null;
                }
                var requiredCount = 0;
                for (var i = 0; i < params.size(); i++) {
                    var param = params.get(i);
                    if (!isPropertyValue(param, facts)
                            || !HirTypeVerifier.sameValidatedType(param, selected.parameters().get(i).type())
                            || !HirCallValueCompatibility.isCompatible(args.get(i), param, facts)) {
                        return null;
                    }
                    if (!exact.parameters().get(i).hasDefaultValue()) {
                        if (requiredCount != i) {
                            return null;
                        }
                        requiredCount++;
                    }
                }
                return new PropertyAccessor(name, exact.ownerClass().getName(),
                        new CallSignature(params, returned, requiredCount, false), method.hash(), index);
            }
        } catch (IllegalArgumentException | InvalidHirFunctionException | ScopeMethodResolutionException ex) {
            return null;
        }
        return null;
    }

    /// Checks the requested method group before the legacy resolver creates non-null parameter views.
    private static boolean hasMalformedAccessorParameters(ExtensionGdClass.ClassMethod method) {
        return method.arguments() == null || method.arguments().stream().anyMatch(parameter ->
                parameter == null || !isCanonicalIdentifier(parameter.name())
                        || parameter.type() == null || parameter.type().isBlank()
                        || parameter.defaultValue() != null && parameter.defaultValue().isBlank());
    }

    private static List<GdType> accessorArguments(GdType type, @Nullable Integer index, boolean isSetter) {
        if (index == null) {
            return isSetter ? List.of(type) : List.of();
        }
        return isSetter ? List.of(GdIntType.INT, type) : List.of(GdIntType.INT);
    }

    private static List<ExtensionGdClass> readEngineChain(ClassRegistry registry, HirInstructionFacts facts,
                                                          String startOwner) {
        var chain = RegistryHirTypeFacts.readObjectChain(registry, facts, startOwner);
        return chain.stream().allMatch(ExtensionGdClass.class::isInstance)
                ? chain.stream().map(ExtensionGdClass.class::cast).toList() : List.of();
    }

    private static boolean isPropertyValue(GdType type, HirInstructionFacts facts) {
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, "property declaration");
        return HirVariantTypeSupport.supportsContainer(type, facts);
    }
}
