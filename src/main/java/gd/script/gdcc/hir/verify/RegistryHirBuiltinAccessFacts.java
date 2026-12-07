package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.BuiltinNamedLookup;
import gd.script.gdcc.hir.HirInstructionFacts.BuiltinNamedLookupKind;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.util.type.BuiltinOperatorMetadata;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.Objects;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Reads builtin indexing and component declarations, without choosing an instruction route.
final class RegistryHirBuiltinAccessFacts {
    private RegistryHirBuiltinAccessFacts() {
    }

    static @Nullable GdType findIndexedElementType(ClassRegistry registry, HirInstructionFacts facts, GdType receiver) {
        try {
            var builtin = findBuiltin(registry, facts, receiver);
            return builtin == null || builtin.indexingReturnType() == null ? null
                    : readValueType(registry, facts, builtin.indexingReturnType(), "Indexed element of '" + builtin.name() + "'");
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
    }

    static @Nullable BuiltinNamedLookup findNamedLookup(ClassRegistry registry, HirInstructionFacts facts,
                                                       GdType receiver) {
        try {
            var builtin = findBuiltin(registry, facts, receiver);
            return builtin == null ? null : readNamedLookup(registry, facts, builtin, receiver);
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
    }

    private static @Nullable BuiltinNamedLookup readNamedLookup(ClassRegistry registry, HirInstructionFacts facts,
                                                               ExtensionBuiltinClass builtin, GdType receiver) {
        var methodCallable = hasMethodCallable(registry, facts, builtin, receiver);
        var members = builtin.members();
        if (members == null || members.isEmpty()) {
            return !methodCallable ? null : new BuiltinNamedLookup(members == null
                    ? BuiltinNamedLookupKind.MIXED_OR_UNKNOWN : BuiltinNamedLookupKind.METHOD_ONLY, null);
        }

        var names = new HashSet<String>();
        var duplicates = new HashSet<String>();
        for (var member : members) {
            if (member != null && isCanonicalIdentifier(member.name()) && !names.add(member.name())) {
                duplicates.add(member.name());
            }
        }
        GdType firstComponentType = null;
        var allComponentsProved = true;
        var sameComponentType = true;
        for (var member : members) {
            var type = member == null || !isCanonicalIdentifier(member.name()) || duplicates.contains(member.name())
                    ? null : readComponentType(registry, facts, builtin.name(), member);
            if (type == null) {
                allComponentsProved = false;
            } else if (firstComponentType == null) {
                firstComponentType = type;
            } else if (!HirTypeVerifier.sameValidatedType(firstComponentType, type)) {
                sameComponentType = false;
            }
        }
        if (!methodCallable && firstComponentType == null) {
            return null;
        }
        // A malformed member or an incomplete method table is not evidence that a
        // competing named route is absent.
        var methods = builtin.methods();
        if (allComponentsProved && methods != null && methods.isEmpty()) {
            return new BuiltinNamedLookup(BuiltinNamedLookupKind.COMPONENTS_ONLY,
                    sameComponentType ? firstComponentType : null);
        }
        return new BuiltinNamedLookup(BuiltinNamedLookupKind.MIXED_OR_UNKNOWN, null);
    }

    private static @Nullable GdType readComponentType(ClassRegistry registry, HirInstructionFacts facts,
                                                      String owner, ExtensionBuiltinClass.MemberInfo member) {
        try {
            return readValueType(registry, facts, member.type(), "Builtin member '" + owner + "." + member.name() + "'");
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
    }

    // Godot looks up the name in the builtin method table, including static entries.
    // This proves the Callable carrier, not how a later call would dispatch it.
    private static boolean hasMethodCallable(ClassRegistry registry, HirInstructionFacts facts,
                                             ExtensionBuiltinClass builtin, GdType receiver) {
        var methods = builtin.methods();
        return methods != null && methods.stream()
                .filter(Objects::nonNull)
                .filter(method -> !method.isVirtual() && method.hash() != 0L && isCanonicalIdentifier(method.name()))
                .anyMatch(method -> {
                    var name = method.name();
                    if (methods.stream().filter(other -> other != null && name.equals(other.name()))
                            .limit(2).count() != 1) {
                        return false;
                    }
                    var declarations = method.isStatic()
                            ? RegistryHirMethodFacts.findStaticMethods(registry, facts, builtin.name(), name)
                            : RegistryHirMethodFacts.findInstanceMethods(registry, facts, receiver, name);
                    return declarations.size() == 1 && declarations.getFirst().methodHash() == method.hash();
                });
    }

    static @Nullable ExtensionBuiltinClass findBuiltin(ClassRegistry registry, HirInstructionFacts facts,
                                                       GdType receiver) {
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(receiver, facts, "builtin access receiver");
        if (receiver instanceof GdObjectType || receiver instanceof GdNilType
                || !HirVariantTypeSupport.supportsPayload(receiver, facts)) {
            return null;
        }
        var name = BuiltinOperatorMetadata.operandName(receiver);
        if (!isCanonicalIdentifier(name) || facts.isAmbiguousTypeName(name)) {
            return null;
        }
        var builtin = registry.findBuiltinClass(name);
        return builtin != null && name.equals(builtin.name()) ? builtin : null;
    }

    private static @Nullable GdType readValueType(ClassRegistry registry, HirInstructionFacts facts,
                                                  @Nullable String rawType, String site) {
        var type = RegistryHirTypeFacts.readExtensionType(rawType, site, registry, facts);
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, site);
        return HirVariantTypeSupport.supportsContainer(type, facts) ? type : null;
    }
}
