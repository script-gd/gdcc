package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.UtilityTarget;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/// Reads the complete declaration of an exact, real extension utility.
final class RegistryHirUtilityFacts {
    private RegistryHirUtilityFacts() {
    }

    static @Nullable UtilityTarget findExtensionUtility(ClassRegistry registry, HirInstructionFacts facts, String name) {
        if (!HirTypeInstructionVerifier.isCanonicalIdentifier(name)) {
            return null;
        }
        var declaration = registry.findUtilityFunction(name);
        if (declaration == null || declaration.arguments() == null) {
            return null;
        }
        var site = "extension utility '" + name + "'";
        var parameters = new ArrayList<GdType>(declaration.arguments().size());
        var requiredFixedCount = 0;
        try {
            for (var argument : declaration.arguments()) {
                if (argument == null || argument.name() == null || argument.name().isBlank()) {
                    return null;
                }
                var defaultValue = argument.defaultValue();
                if (defaultValue == null) {
                    if (requiredFixedCount != parameters.size()) {
                        return null;
                    }
                    requiredFixedCount++;
                } else if (defaultValue.isBlank()) {
                    return null;
                }
                var argumentSite = site + " parameter " + parameters.size();
                var type = RegistryHirTypeFacts.readExtensionType(argument.type(), argumentSite, registry, facts);
                HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, argumentSite);
                parameters.add(type);
            }
            var returnSite = site + " return type";
            var returnType = declaration.returnType() == null ? GdVoidType.VOID
                    : RegistryHirTypeFacts.readExtensionType(declaration.returnType(), returnSite, registry, facts);
            if (!(returnType instanceof GdVoidType)) {
                HirTypeVerifier.checkValueTypeWithKnownObjectChains(returnType, facts, returnSite);
            }
            return new UtilityTarget(
                    new CallSignature(parameters, returnType, requiredFixedCount, declaration.isVararg()),
                    Integer.toUnsignedLong(declaration.hash()));
        } catch (IllegalArgumentException | InvalidHirFunctionException ex) {
            return null;
        }
    }
}
