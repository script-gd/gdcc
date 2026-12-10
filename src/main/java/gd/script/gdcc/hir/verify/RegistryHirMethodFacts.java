package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.ScopeMethodResolutionException;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.MethodCandidate;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.FunctionDef;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeMethodResolver;
import gd.script.gdcc.scope.resolver.ScopeResolvedMethod;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.util.type.BuiltinOperatorMetadata;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Reads candidate declarations without interpreting argument or result compatibility.
final class RegistryHirMethodFacts {
    private RegistryHirMethodFacts() {
    }

    static @NotNull List<MethodCandidate> findInstanceMethods(ClassRegistry registry, HirInstructionFacts facts,
                                                              GdType receiver, String name) {
        if (isUnsupportedMethodName(name)) {
            return List.of();
        }
        try {
            HirTypeVerifier.checkValueType(receiver, "method receiver");
            if (receiver instanceof GdObjectType(var className)) {
                return readMethods(RegistryHirTypeFacts.readObjectChain(registry, facts, className), registry,
                        facts, name, false);
            }
            if (receiver instanceof GdNilType || receiver instanceof GdVariantType) {
                return List.of();
            }
            var builtin = findBuiltin(registry, BuiltinOperatorMetadata.operandName(receiver));
            return builtin == null ? List.of() : readMethods(List.of(builtin), registry, facts, name, false);
        } catch (IllegalArgumentException | InvalidHirFunctionException | ScopeMethodResolutionException ex) {
            return List.of();
        }
    }

    static @NotNull List<MethodCandidate> findStaticMethods(ClassRegistry registry, HirInstructionFacts facts,
                                                            String ownerName, String name) {
        if (isUnsupportedMethodName(name) || !isCanonicalIdentifier(ownerName)
                || facts.isAmbiguousTypeName(ownerName)) {
            return List.of();
        }
        try {
            var builtin = findBuiltin(registry, ownerName);
            var owners = builtin == null ? RegistryHirTypeFacts.readObjectChain(registry, facts, ownerName)
                    : List.of(builtin);
            return readMethods(owners, registry, facts, name, true);
        } catch (IllegalArgumentException | InvalidHirFunctionException | ScopeMethodResolutionException ex) {
            return List.of();
        }
    }

    private static boolean isUnsupportedMethodName(String name) {
        return !isCanonicalIdentifier(name) || name.equals("_init") || name.equals("new");
    }

    /// Keeps missing metadata distinct from a complete empty candidate set at an external Object boundary.
    static @Nullable List<MethodCandidate> findCompleteObjectMethods(ClassRegistry registry, HirInstructionFacts facts,
                                                                     String ownerName, String name, boolean isStatic) {
        if (isUnsupportedMethodName(name)) {
            return List.of();
        }
        try {
            var owners = RegistryHirTypeFacts.readObjectChain(registry, facts, ownerName);
            if (owners.isEmpty()) {
                return null;
            }
            for (var owner : owners) {
                if (readCompleteDeclarations(owner) == null) {
                    return null;
                }
            }
            return readMethods(owners, registry, facts, name, isStatic);
        } catch (IllegalArgumentException | InvalidHirFunctionException | ScopeMethodResolutionException
                 | UnsupportedOperationException ex) {
            return null;
        }
    }

    static @Nullable List<? extends FunctionDef> readCompleteDeclarations(ClassDef owner) {
        var methods = owner instanceof ExtensionGdClass engine ? engine.methods() : owner.getFunctions();
        if (methods == null) {
            return null;
        }
        for (var method : methods) {
            var name = switch (method) {
                case null -> null;
                case ExtensionGdClass.ClassMethod engine -> engine.name();
                default -> method.getName();
            };
            if (name == null || name.isBlank()) {
                return null;
            }
        }
        return methods;
    }

    /// Checks raw roots before the shared resolver creates non-null parameter and method records.
    static void checkGdccSignatureRoots(ClassDef owner, List<? extends FunctionDef> declarations,
                                        String name, boolean isStatic, HirInstructionFacts facts) {
        for (var method : declarations) {
            if (method == null || !name.equals(method.getName()) || method.isStatic() != isStatic) {
                continue;
            }
            var site = "Method declaration '" + owner.getName() + "." + name + "'";
            if (!(method instanceof LirFunctionDef lir)) {
                throw new IllegalArgumentException(site + " has no supported GDCC function declaration");
            }
            HirModuleTypeVerifier.checkReturnType(lir.getReturnType(), facts, site + " return");
            for (var i = 0; i < lir.getParameterCount(); i++) {
                var parameter = lir.getParameter(i);
                HirModuleTypeVerifier.checkValueType(parameter == null ? null : parameter.getType(), facts,
                        site + " parameter " + (i + 1));
            }
        }
    }

    private static @Nullable ExtensionBuiltinClass findBuiltin(ClassRegistry registry, String name) {
        var type = ClassRegistry.tryParseStrictTextType(name, null);
        return type == null || type instanceof GdObjectType || type instanceof GdNilType
                || type instanceof GdVoidType || type instanceof GdVariantType || !name.equals(type.getTypeName())
                ? null : registry.findBuiltinClass(name);
    }

    private static @NotNull List<MethodCandidate> readMethods(List<? extends ClassDef> owners, ClassRegistry registry,
                                                              HirInstructionFacts facts, String name, boolean isStatic) {
        var candidates = new ArrayList<MethodCandidate>();
        for (var distance = 0; distance < owners.size(); distance++) {
            var owner = owners.get(distance);
            var kind = switch (owner) {
                case ExtensionBuiltinClass builtin when builtin.methods() != null -> ScopeOwnerKind.BUILTIN;
                case ExtensionGdClass engine when engine.methods() != null -> ScopeOwnerKind.ENGINE;
                case ClassDef gdcc when gdcc.isGdccClass() -> ScopeOwnerKind.GDCC;
                default -> null;
            };
            if (kind == null) {
                return List.of();
            }
            if (kind == ScopeOwnerKind.GDCC) {
                checkGdccSignatureRoots(owner, owner.getFunctions(), name, isStatic, facts);
            }
            for (var method : ScopeMethodResolver.readDeclaredMethods(kind, owner, name, distance, isStatic,
                    (type, site) -> RegistryHirTypeFacts.readExtensionType(type, site, registry, facts))) {
                candidates.add(toCandidate(method, facts));
            }
        }
        return List.copyOf(candidates);
    }

    static @NotNull MethodCandidate toCandidate(ScopeResolvedMethod method, HirInstructionFacts facts) {
        var function = method.function();
        var ownerName = method.ownerClass().getName();
        var site = "Method declaration '" + ownerName + "." + method.methodName() + "'";
        if (method.ownerKind() == ScopeOwnerKind.GDCC && !(function instanceof LirFunctionDef)) {
            throw new IllegalArgumentException(site + " has no supported GDCC function declaration");
        }
        var types = new ArrayList<GdType>();
        var requiredCount = 0;
        for (var parameter : method.parameters()) {
            HirTypeVerifier.checkValueTypeWithKnownObjectChains(parameter.type(), facts, site + " parameter");
            if (!parameter.hasDefaultValue()) {
                if (requiredCount != types.size()) {
                    throw new IllegalArgumentException(site + " has a required parameter after a default");
                }
                requiredCount++;
            }
            types.add(parameter.type());
        }
        if (!(method.returnType() instanceof GdVoidType)) {
            HirTypeVerifier.checkValueTypeWithKnownObjectChains(method.returnType(), facts, site + " return");
        }
        var signature = new CallSignature(types, method.returnType(), requiredCount, method.isVararg());
        var isCoroutine = function instanceof LirFunctionDef gdcc && gdcc.isCoroutine();
        var isBuiltinConst = function instanceof ExtensionBuiltinClass.ClassMethod builtin && builtin.isConst();
        // Lambda declarations are outside the ordinary call route, even without captured arguments.
        // Inspect actual captures: malformed non-lambda declarations can still carry them.
        var ordinaryFunction = !function.isLambda() && function.getCaptures().isEmpty();
        // An abstract GDCC declaration has no ordinary body. Only a visible instance
        // method on an abstract class can be called through a virtual slot.
        var hasDirectCallAbi = ordinaryFunction
                && (method.ownerKind() != ScopeOwnerKind.GDCC || !function.isAbstract()
                || !method.isStatic() && !function.isHidden() && !isCoroutine && method.ownerClass().isAbstract());
        var isBindable = ordinaryFunction && !function.isAbstract() && !function.isHidden() && !isCoroutine;
        var hash = switch (function) {
            case ExtensionBuiltinClass.ClassMethod builtin -> builtin.hash();
            case ExtensionGdClass.ClassMethod engine -> engine.hash();
            default -> 0L;
        };
        return new MethodCandidate(signature, ownerName, method.ownerKind(), method.ownerDistance(), isCoroutine,
                isBuiltinConst, hasDirectCallAbi, isBindable, hash);
    }
}
