package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.ObjectClass;
import gd.script.gdcc.hir.HirInstructionFacts.SignalTarget;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeSignalResolver;
import gd.script.gdcc.scope.resolver.ScopeTypeParsers;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Exact registry-backed Object and Signal declarations.
final class RegistryHirTypeFacts {
    private RegistryHirTypeFacts() {
    }

    static @Nullable ObjectClass findObjectClass(ClassRegistry registry, HirInstructionFacts facts, String name) {
        var definition = findObjectDefinition(registry, facts, name);
        if (definition == null) {
            return null;
        }
        var isAbstract = definition.isAbstract();
        if (definition instanceof ExtensionGdClass engine) {
            return new ObjectClass(ScopeOwnerKind.ENGINE, engine.getSuperName(), isAbstract,
                    !isAbstract && engine.isInstantiable());
        }
        return new ObjectClass(ScopeOwnerKind.GDCC, definition.getSuperName(), isAbstract, !isAbstract);
    }

    static @Nullable SignalTarget findSignal(ClassRegistry registry, HirInstructionFacts facts,
                                             String receiverName, String signalName) {
        if (!isCanonicalIdentifier(signalName)) {
            return null;
        }
        try {
            for (var owner : readObjectChain(registry, facts, receiverName)) {
                if (owner instanceof ExtensionGdClass engine && engine.signals() == null) {
                    return null;
                }
                var signal = ScopeSignalResolver.findUniqueDeclaredSignal(owner, signalName);
                if (signal == null) {
                    continue;
                }
                if (signal instanceof ExtensionGdClass.SignalInfo engine && engine.arguments() == null) {
                    return null;
                }
                var site = "Signal declaration '" + owner.getName() + "." + signalName + "'";
                var type = GdSignalType.from(signal, parameter -> {
                    if (parameter == null) {
                        throw new IllegalArgumentException(site + " has a missing parameter");
                    }
                    return parameter instanceof ExtensionGdClass.SignalInfo.SignalArgument extensionArgument
                            ? readExtensionType(extensionArgument.type(), site, registry, facts)
                            : parameter.getType();
                });
                HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, site);
                return new SignalTarget(owner.getName(), type);
            }
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
        return null;
    }

    /// Reads the actual owners in order once the HIR chain rules have proved the entire chain.
    static @NotNull List<ClassDef> readObjectChain(ClassRegistry registry, HirInstructionFacts facts, String name) {
        if (!HirTypeInstructionVerifier.hasKnownObjectChain(new GdObjectType(name), facts)) {
            return List.of();
        }
        var chain = new ArrayList<ClassDef>();
        var current = name;
        while (!current.isEmpty()) {
            var definition = findObjectDefinition(registry, facts, current);
            if (definition == null) {
                return List.of();
            }
            chain.add(definition);
            current = definition.getSuperName();
        }
        return chain;
    }

    private static @Nullable ClassDef findObjectDefinition(ClassRegistry registry, HirInstructionFacts facts,
                                                            String name) {
        if (!isCanonicalIdentifier(name) || facts.findObjectSuperclass(name) == null) {
            return null;
        }
        var definition = registry.getClassDef(new GdObjectType(name));
        return definition != null && (definition instanceof ExtensionGdClass || definition.isGdccClass())
                ? definition : null;
    }

    /// Reads a present signature metadata type. Callers must distinguish an absent return declaration
    /// from a malformed argument, and reject Void wherever a value type is required.
    static @NotNull GdType readExtensionType(@Nullable String name, String site,
                                            ClassRegistry registry, HirInstructionFacts facts) {
        if (name == null) {
            throw new IllegalArgumentException(site + " has missing type metadata");
        }
        return ScopeTypeParsers.parseExactExtensionTypeMetadata(name, site,
                leaf -> resolveMetadataLeaf(leaf, registry, facts),
                (enumName, bitfield) -> matchesEnumDeclaration(enumName, bitfield, registry, facts));
    }

    private static boolean matchesEnumDeclaration(String name, boolean bitfield, ClassRegistry registry,
                                                  HirInstructionFacts facts) {
        var global = registry.findGlobalEnum(name);
        var separator = name.indexOf('.');
        if (separator < 0 || separator != name.lastIndexOf('.')) {
            return global != null && global.isBitfield() == bitfield;
        }

        var ownerName = name.substring(0, separator);
        var localKinds = findOwnEnumKinds(registry, ownerName, name.substring(separator + 1));
        // A full global key can contain a dot. An ambiguous type prefix alone is not a
        // competing declaration, but an actual same-named class enum is.
        if (global != null) {
            return global.isBitfield() == bitfield && localKinds.findAny().isEmpty();
        }
        if (facts.isAmbiguousTypeName(ownerName)) {
            return false;
        }
        var matches = localKinds.limit(2).toList();
        return matches.size() == 1 && matches.getFirst() == bitfield;
    }

    private static Stream<Boolean> findOwnEnumKinds(ClassRegistry registry, String ownerName, String name) {
        // Inspect both raw extension domains without choosing a winner by type identity.
        var builtin = registry.findBuiltinClass(ownerName);
        var builtinKinds = builtin != null && builtin.enums() != null
                ? builtin.enums().stream().filter(info -> info != null && name.equals(info.name()))
                .map(ExtensionBuiltinClass.ClassEnum::isBitfield) : Stream.<Boolean>empty();
        var engineKinds = registry.getClassDef(new GdObjectType(ownerName)) instanceof ExtensionGdClass engine
                && engine.enums() != null
                ? engine.enums().stream().filter(info -> info != null && name.equals(info.name()))
                .map(ExtensionGdClass.ClassEnum::isBitfield) : Stream.<Boolean>empty();
        return Stream.concat(builtinKinds, engineKinds);
    }

    private static @Nullable GdType resolveMetadataLeaf(String name, ClassRegistry registry, HirInstructionFacts facts) {
        if (!isCanonicalIdentifier(name)) {
            return null;
        }
        if (name.equals("void") || name.equals("Void")) {
            return GdVoidType.VOID;
        }
        var type = HirTypeInstructionVerifier.resolveTarget(name, facts);
        if (type instanceof GdObjectType && readObjectChain(registry, facts, name).isEmpty()) {
            return null;
        }
        return type != null && name.equals(type.getTypeName()) ? type : null;
    }
}
