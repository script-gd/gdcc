package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/// Reads fixed builtin constructor parameters without selecting an overload.
final class RegistryHirConstructorFacts {
    private RegistryHirConstructorFacts() {
    }

    static List<List<GdType>> findParameters(ClassRegistry registry, HirInstructionFacts facts, GdType resultFamily) {
        if (resultFamily instanceof GdObjectType || resultFamily instanceof GdVariantType
                || resultFamily instanceof GdVoidType || resultFamily instanceof GdCompilerType) {
            return List.of();
        }
        var ownerName = abiName(resultFamily);
        var owner = registry.findBuiltinClass(ownerName);
        if (owner == null || owner.constructors() == null) {
            return List.of();
        }
        var signatures = new ArrayList<List<GdType>>();
        var indices = new HashSet<Integer>();
        var typeUseSite = "parameter of builtin constructor " + ownerName;
        for (var constructor : owner.constructors()) {
            if (constructor == null || constructor.index() < 0 || !ownerName.equals(constructor.className())
                    || constructor.arguments() == null || !indices.add(constructor.index())) {
                return List.of();
            }
            var parameters = new ArrayList<GdType>();
            for (var argument : constructor.arguments()) {
                var name = argument == null ? null : argument.type();
                if (name == null) {
                    return List.of();
                }
                GdType type;
                try {
                    type = RegistryHirTypeFacts.readExtensionType(name, typeUseSite, registry, facts);
                } catch (IllegalArgumentException _) {
                    return List.of();
                }
                // The wrapper's symbol uses the original parameter names; it has no alias or typed-container suffix.
                if (type instanceof GdVoidType || !abiName(type).equals(name)) {
                    return List.of();
                }
                parameters.add(type);
            }
            signatures.add(List.copyOf(parameters));
        }
        return List.copyOf(signatures);
    }

    private static String abiName(GdType type) {
        return switch (type) {
            case GdArrayType _ -> "Array";
            case GdDictionaryType _ -> "Dictionary";
            default -> type.getTypeName();
        };
    }
}
