package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.ScopeMethodResolutionException;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.AbstractMethodContract;
import gd.script.gdcc.hir.HirInstructionFacts.InstanceDeclaration;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.FunctionDef;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeMethodResolver;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Reads the inherited requirements and nearest declarations from external metadata.
final class RegistryHirAbstractMethodFacts {
    private RegistryHirAbstractMethodFacts() {
    }

    static @Nullable List<AbstractMethodContract> findContracts(
            ClassRegistry registry, HirInstructionFacts facts, String start) {
        try {
            var chain = RegistryHirTypeFacts.readObjectChain(registry, facts, start);
            if (chain.isEmpty()) {
                return null;
            }
            var requirements = new ArrayList<AbstractMethodContract>();
            var nearest = new HashMap<String, InstanceDeclaration>();
            for (var owner : chain.reversed()) {
                var methods = RegistryHirMethodFacts.readCompleteDeclarations(owner);
                if (methods == null || !readOwner(registry, facts, owner, methods, requirements, nearest)) {
                    return null;
                }
            }
            return requirements.stream()
                    .map(contract -> new AbstractMethodContract(contract.name(), contract.declaringOwner(),
                            contract.signature(), nearest.get(contract.name())))
                    .toList();
        } catch (IllegalArgumentException | InvalidHirFunctionException | ScopeMethodResolutionException
                 | UnsupportedOperationException ex) {
            return null;
        }
    }

    private static boolean readOwner(ClassRegistry registry, HirInstructionFacts facts, ClassDef owner,
                                     List<? extends FunctionDef> methods, List<AbstractMethodContract> requirements,
                                     Map<String, InstanceDeclaration> nearest) {
        var kind = owner instanceof ExtensionGdClass ? ScopeOwnerKind.ENGINE : ScopeOwnerKind.GDCC;
        var counts = new LinkedHashMap<String, Integer>();
        for (var method : methods) {
            if (isRequirement(method)) {
                if (method instanceof ExtensionGdClass.ClassMethod engine
                        ? engine.isStatic() || !engine.isVirtual()
                        : !owner.isAbstract() || !(method instanceof LirFunctionDef lir) || lir.isCoroutine()
                          || method.isLambda() || !method.getCaptures().isEmpty()) {
                    return false;
                }
                counts.putIfAbsent(method.getName(), 0);
            }
        }
        for (var method : methods) {
            var name = method.getName();
            if (!method.isStatic() && (counts.containsKey(name) || nearest.containsKey(name))) {
                counts.merge(name, 1, Integer::sum);
            }
        }
        for (var entry : counts.entrySet()) {
            var name = entry.getKey();
            if (kind == ScopeOwnerKind.GDCC) {
                RegistryHirMethodFacts.checkGdccSignatureRoots(owner, methods, name, false, facts);
            }
            var matches = ScopeMethodResolver.readDeclaredMethods(kind, owner, name, 0, false,
                    (type, site) -> RegistryHirTypeFacts.readExtensionType(type, site, registry, facts));
            if (matches.size() != entry.getValue() || matches.isEmpty()) {
                return false;
            }
            var selected = new InstanceDeclaration(owner.getName(), null, false);
            for (var match : matches) {
                var candidate = RegistryHirMethodFacts.toCandidate(match, facts);
                if (isRequirement(match.function())) {
                    requirements.add(new AbstractMethodContract(name, candidate.declaringOwner(), candidate.signature()));
                }
                if (matches.size() == 1) {
                    // A matching native method name is not evidence of a required virtual's implementation.
                    var bindable = kind == ScopeOwnerKind.GDCC && candidate.isBindable()
                            && HirModuleTypeVerifier.isBindableInstanceName(name);
                    selected = new InstanceDeclaration(candidate.declaringOwner(), candidate.signature(), bindable);
                }
            }
            nearest.put(name, selected);
        }
        return true;
    }

    private static boolean isRequirement(FunctionDef method) {
        return method instanceof ExtensionGdClass.ClassMethod engine ? engine.isRequired()
                : method.isAbstract() && !method.isStatic() && !method.isHidden();
    }
}
