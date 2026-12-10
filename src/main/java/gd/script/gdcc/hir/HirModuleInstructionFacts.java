package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.frontend.FrontendClassNameContract;
import gd.script.gdcc.hir.verify.HirModuleTypeVerifier;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// An isolated view of local declarations and borrowed external facts.
final class HirModuleInstructionFacts implements HirInstructionFacts {
    private final Map<String, HirClass> localClasses;
    private final HirInstructionFacts external;

    private HirModuleInstructionFacts(Map<String, HirClass> localClasses, HirInstructionFacts external) {
        this.localClasses = Map.copyOf(localClasses);
        this.external = external;
    }

    static @NotNull HirModuleInstructionFacts create(List<HirClass> classes, HirInstructionFacts external) {
        Objects.requireNonNull(external, "external");
        var localClasses = new HashMap<String, HirClass>();
        for (var owner : classes) {
            var name = owner.name();
            // Draft declarations may reach linking with a missing canonical name.
            //noinspection ConstantValue
            if (name == null) {
                throw new InvalidHirModuleException("Missing canonical class name");
            }
            if (localClasses.putIfAbsent(name, owner) != null) {
                throw new InvalidHirModuleException("Duplicate local class '" + name + "'");
            }
        }
        for (var owner : classes) {
            var name = owner.name();
            if (name.startsWith("compiler::") || FrontendClassNameContract.startsWithCoroStateClassPrefix(name)
                    || name.contains(FrontendClassNameContract.CORO_STATE_CLASS_SEPARATOR)) {
                throw new InvalidHirModuleException("Class '" + name + "' uses a reserved compiler name");
            }
            if (!name.equals(name.strip()) || !ClassRegistry.isLegalGodotIdentifier(name)) {
                throw new InvalidHirModuleException("Invalid canonical class name '" + name + "'");
            }
            if (ClassRegistry.tryParseStrictTextType(name, null) != null) {
                throw new InvalidHirModuleException("Class '" + name + "' conflicts with a builtin type");
            }
            var occupancy = external.exactCanonicalNameStatus(name);
            if (occupancy == CanonicalNameStatus.OCCUPIED) {
                throw new InvalidHirModuleException("Class '" + name + "' conflicts with an external type");
            }
            if (occupancy != CanonicalNameStatus.AVAILABLE) {
                throw new InvalidHirModuleException("Cannot prove class name '" + name
                        + "' is available: external name occupancy is unknown");
            }
        }
        return new HirModuleInstructionFacts(localClasses, external);
    }

    @Override
    public @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String canonicalName) {
        return localClasses.containsKey(canonicalName) ? CanonicalNameStatus.OCCUPIED
                : external.exactCanonicalNameStatus(canonicalName);
    }

    @Override
    public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
        return !localClasses.containsKey(canonicalName) && external.isAmbiguousTypeName(canonicalName);
    }

    @Override
    public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
        var local = localClasses.get(canonicalName);
        if (local != null) {
            return local.superName();
        }
        var parent = external.findObjectSuperclass(canonicalName);
        // A borrowed external declaration cannot depend on a class in the module being linked.
        return parent != null && !localClasses.containsKey(parent) ? parent : null;
    }

    @Override
    public @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
        var local = localClasses.get(canonicalName);
        return local != null ? new ObjectClass(ScopeOwnerKind.GDCC, local.superName(), local.isAbstract(), !local.isAbstract())
                : external.findObjectClass(canonicalName);
    }

    @Override
    public @NotNull List<List<GdType>> findBuiltinConstructorParameters(@NotNull GdType resultFamily) {
        return external.findBuiltinConstructorParameters(resultFamily);
    }

    @Override
    public @Nullable UtilityTarget findExtensionUtilitySignature(@NotNull String name) {
        return external.findExtensionUtilitySignature(name);
    }

    @Override
    public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
        return external.resolveUnaryOperatorReturnType(op, operand);
    }

    @Override
    public @Nullable GdType resolveBinaryOperatorReturnType(
            @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
        return external.resolveBinaryOperatorReturnType(op, left, right);
    }

    @Override
    public @Nullable GdType findBuiltinIndexedElementType(@NotNull GdType receiver) {
        return external.findBuiltinIndexedElementType(receiver);
    }

    @Override
    public @Nullable BuiltinNamedLookup findBuiltinNamedLookup(@NotNull GdType receiver) {
        return external.findBuiltinNamedLookup(receiver);
    }

    @Override
    public @NotNull List<MethodCandidate> findInstanceMethodCandidates(@NotNull GdType receiver, @NotNull String name) {
        if (!(receiver instanceof GdObjectType(var owner)) || !localClasses.containsKey(owner)) {
            return external.findInstanceMethodCandidates(receiver, name);
        }
        var candidates = findLocalMethodCandidates(owner, name, false);
        return candidates == null ? List.of() : candidates;
    }

    @Override
    public @NotNull List<MethodCandidate> findStaticMethodCandidates(@NotNull String owner, @NotNull String name) {
        if (!localClasses.containsKey(owner)) {
            return external.findStaticMethodCandidates(owner, name);
        }
        var candidates = findLocalMethodCandidates(owner, name, true);
        return candidates == null ? List.of() : candidates;
    }

    @Override
    public @Nullable List<MethodCandidate> findCompleteInstanceMethodCandidates(@NotNull GdType receiver, @NotNull String name) {
        return receiver instanceof GdObjectType(var owner) && localClasses.containsKey(owner)
                ? findLocalMethodCandidates(owner, name, false)
                : external.findCompleteInstanceMethodCandidates(receiver, name);
    }

    @Override
    public @Nullable List<MethodCandidate> findCompleteStaticMethodCandidates(@NotNull String owner, @NotNull String name) {
        return localClasses.containsKey(owner) ? findLocalMethodCandidates(owner, name, true)
                : external.findCompleteStaticMethodCandidates(owner, name);
    }

    private @Nullable List<MethodCandidate> findLocalMethodCandidates(String start, String name, boolean isStatic) {
        if (name.equals("_init") || name.equals("new")) {
            return List.of();
        }
        var chain = readLocalChain(start);
        if (chain == null) {
            return null;
        }
        var candidates = new ArrayList<MethodCandidate>();
        for (var distance = 0; distance < chain.local().size(); distance++) {
            var owner = chain.local().get(distance);
            for (var method : owner.functions()) {
                if (name.equals(method.name()) && method.isStatic() == isStatic) {
                    var hasDirectCallAbi = !method.isAbstract() || !isStatic && !method.isHidden() && owner.isAbstract();
                    candidates.add(new MethodCandidate(projectSignature(method), owner.name(), ScopeOwnerKind.GDCC,
                            distance, false, false, hasDirectCallAbi, !method.isAbstract() && !method.isHidden(), 0));
                }
            }
        }
        if (!chain.externalStart().isEmpty()) {
            var externalCandidates = isStatic ? external.findCompleteStaticMethodCandidates(chain.externalStart(), name)
                    : external.findCompleteInstanceMethodCandidates(new GdObjectType(chain.externalStart()), name);
            if (externalCandidates == null) {
                return null;
            }
            if (!externalCandidates.isEmpty()) {
                var owners = readExternalChain(chain.externalStart());
                if (owners == null) {
                    return null;
                }
                for (var candidate : externalCandidates) {
                    if (candidate == null || candidate.ownerDistance() < 0 || candidate.ownerDistance() >= owners.size()
                            || !owners.get(candidate.ownerDistance()).equals(candidate.declaringOwner())
                            || hasInvalidExternalSignature(candidate.signature(), candidate.declaringOwner() + "." + name)) {
                        return null;
                    }
                    var declaration = external.findObjectClass(candidate.declaringOwner());
                    if (declaration == null || declaration.ownerKind() != candidate.ownerKind()) {
                        return null;
                    }
                    candidates.add(new MethodCandidate(candidate.signature(), candidate.declaringOwner(),
                            candidate.ownerKind(), chain.local().size() + candidate.ownerDistance(), candidate.isCoroutine(),
                            candidate.isBuiltinConst(), candidate.hasDirectCallAbi(), candidate.isBindable(), candidate.methodHash()));
                }
            }
        }
        return List.copyOf(candidates);
    }

    @Override
    public @Nullable SignalTarget findSignalType(@NotNull String receiver, @NotNull String name) {
        var chain = readLocalChain(receiver);
        if (chain == null) {
            return null;
        }
        for (var owner : chain.local()) {
            for (var signal : owner.signals()) {
                if (name.equals(signal.name())) {
                    return new SignalTarget(owner.name(), new GdSignalType(
                            signal.parameters().stream().map(HirSignalParameter::type).toList()));
                }
            }
        }
        return chain.externalStart().isEmpty() ? null : external.findSignalType(chain.externalStart(), name);
    }

    @Override
    public @Nullable PropertyTarget findPropertyTarget(@NotNull GdType receiver, @NotNull String name) {
        if (!(receiver instanceof GdObjectType(var owner)) || !localClasses.containsKey(owner)) {
            return external.findPropertyTarget(receiver, name);
        }
        var chain = readLocalChain(owner);
        if (chain == null) {
            return null;
        }
        for (var declaration : chain.local()) {
            if (declaration.properties().stream().anyMatch(property -> property.name().equals(name))) {
                // A local declaration shadows an ancestor property but does not prove a GDCC accessor route.
                return null;
            }
        }
        return chain.externalStart().isEmpty() ? null
                : external.findPropertyTarget(new GdObjectType(chain.externalStart()), name);
    }

    @Override
    public @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String start, @NotNull String name) {
        if (!localClasses.containsKey(start)) {
            return readExternalStaticTarget(start, name);
        }
        var chain = readLocalChain(start);
        if (chain == null) {
            return null;
        }
        for (var owner : chain.local()) {
            for (var property : owner.properties()) {
                if (property.isStatic() && name.equals(property.name())) {
                    return property.type() instanceof GdNilType ? null
                            : new StaticAccessTarget(start, owner.name(), StaticAccessKind.GDCC_FIELD, property.type(), true);
                }
            }
        }
        if (chain.externalStart().isEmpty()) {
            return null;
        }
        var target = readExternalStaticTarget(chain.externalStart(), name);
        return target != null && chain.externalStart().equals(target.startOwner())
                && target.kind() == StaticAccessKind.GDCC_FIELD
                ? new StaticAccessTarget(start, target.declaringOwner(), target.kind(), target.type(), target.isWritable())
                : null;
    }

    private @Nullable StaticAccessTarget readExternalStaticTarget(String start, String name) {
        var target = external.findStaticAccessTarget(start, name);
        if (target != null && target.kind() == StaticAccessKind.GDCC_FIELD) {
            if (localClasses.containsKey(target.declaringOwner())) {
                return null;
            }
            try {
                HirModuleTypeVerifier.checkValueType(target.type(), external,
                        "External static field '" + target.declaringOwner() + "." + name + "'");
            } catch (InvalidHirFunctionException ex) {
                return null;
            }
        }
        return target;
    }

    @Override
    public @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(@NotNull String ownerName) {
        if (!localClasses.containsKey(ownerName)) {
            return external.findAbstractInstanceContracts(ownerName);
        }
        var chain = readLocalChain(ownerName);
        if (chain == null) {
            return null;
        }
        var inherited = chain.externalStart().isEmpty() ? List.<AbstractMethodContract>of()
                : external.findAbstractInstanceContracts(chain.externalStart());
        if (inherited == null) {
            return null;
        }
        var nearest = new HashMap<String, InstanceDeclaration>();
        if (!inherited.isEmpty()) {
            var owners = readExternalChain(chain.externalStart());
            if (owners == null) {
                return null;
            }
            for (var contract : inherited) {
                if (hasInvalidExternalContract(contract, owners)) {
                    return null;
                }
                if (nearest.containsKey(contract.name())
                        && !sameNearestDeclaration(nearest.get(contract.name()), contract.nearest())) {
                    return null;
                }
                nearest.put(contract.name(), contract.nearest());
            }
        }
        var requirements = new ArrayList<>(inherited);
        for (var owner : chain.local().reversed()) {
            for (var method : owner.functions()) {
                var name = method.name();
                var required = method.isAbstract() && !method.isHidden();
                if (method.isStatic() || !required && !nearest.containsKey(name)) {
                    continue;
                }
                var signature = projectSignature(method);
                if (required) {
                    requirements.add(new AbstractMethodContract(name, owner.name(), signature));
                }
                var bindable = !method.isAbstract() && !method.isHidden() && HirModuleTypeVerifier.isBindableInstanceName(name);
                nearest.put(name, new InstanceDeclaration(owner.name(), signature, bindable));
            }
        }
        return requirements.stream().map(contract -> new AbstractMethodContract(
                contract.name(), contract.declaringOwner(), contract.signature(), nearest.get(contract.name()))).toList();
    }

    /// Checks a contract only after its source and nearest declaration types have both been validated.
    static boolean isImplemented(AbstractMethodContract contract) {
        var nearest = contract.nearest();
        return nearest != null && nearest.signature() != null && nearest.isBindable()
                && HirModuleTypeVerifier.isBindableInstanceName(contract.name())
                && sameSignature(contract.signature(), nearest.signature());
    }

    @Contract("null, _ -> true")
    private boolean hasInvalidExternalContract(@Nullable AbstractMethodContract contract, List<String> owners) {
        if (contract == null) {
            return true;
        }
        var sourceDistance = owners.indexOf(contract.declaringOwner());
        var name = contract.name();
        if (sourceDistance < 0 || name.isBlank()
                || hasInvalidExternalSignature(contract.signature(), contract.declaringOwner() + "." + name)) {
            return true;
        }
        var nearest = contract.nearest();
        if (nearest == null) {
            return false;
        }
        var nearestDistance = owners.indexOf(nearest.declaringOwner());
        if (nearestDistance < 0 || nearestDistance > sourceDistance) {
            return true;
        }
        if (nearest.isBindable()) {
            var owner = external.findObjectClass(nearest.declaringOwner());
            if (nearestDistance == sourceDistance || owner == null || owner.ownerKind() != ScopeOwnerKind.GDCC) {
                return true;
            }
        }
        return nearest.signature() != null
                && hasInvalidExternalSignature(nearest.signature(), nearest.declaringOwner() + "." + name);
    }

    private static boolean sameNearestDeclaration(@Nullable InstanceDeclaration left,
                                                  @Nullable InstanceDeclaration right) {
        if (left == right) {
            return true;
        }
        if (left == null || right == null || left.isBindable() != right.isBindable()
                || !left.declaringOwner().equals(right.declaringOwner())) {
            return false;
        }
        var leftSignature = left.signature();
        var rightSignature = right.signature();
        return leftSignature == rightSignature || leftSignature != null && rightSignature != null
                && leftSignature.requiredFixedCount() == rightSignature.requiredFixedCount()
                && sameSignature(leftSignature, rightSignature);
    }

    private boolean hasInvalidExternalSignature(CallSignature signature, String site) {
        try {
            for (var parameterType : signature.fixedTypes()) {
                HirModuleTypeVerifier.checkValueType(parameterType, external, site + " parameter");
            }
            HirModuleTypeVerifier.checkReturnType(signature.returnType(), external, site + " return");
            return false;
        } catch (InvalidHirFunctionException ex) {
            return true;
        }
    }

    private @Nullable List<String> readExternalChain(String start) {
        var names = new ArrayList<String>();
        var seen = new HashSet<String>();
        var current = start;
        while (!current.isEmpty()) {
            if (localClasses.containsKey(current) || !seen.add(current)) {
                return null;
            }
            names.add(current);
            current = external.findObjectSuperclass(current);
            if (current == null) {
                return null;
            }
        }
        return names;
    }

    private static CallSignature projectSignature(HirFunctionDecl method) {
        var parameters = method.parameters().subList(method.isStatic() ? 0 : 1, method.parameters().size());
        var required = 0;
        while (required < parameters.size() && parameters.get(required).defaultValueFunc() == null) {
            required++;
        }
        return new CallSignature(parameters.stream().map(HirParameter::type).toList(), method.returnType(),
                required, method.isVararg());
    }

    private static boolean sameSignature(CallSignature left, CallSignature right) {
        if (left.isVararg() != right.isVararg() || left.fixedTypes().size() != right.fixedTypes().size()
                || !HirModuleTypeVerifier.sameType(left.returnType(), right.returnType())) {
            return false;
        }
        for (var i = 0; i < left.fixedTypes().size(); i++) {
            if (!HirModuleTypeVerifier.sameType(left.fixedTypes().get(i), right.fixedTypes().get(i))) {
                return false;
            }
        }
        return true;
    }

    private @Nullable LocalChain readLocalChain(String start) {
        var chain = new ArrayList<HirClass>();
        var seen = new HashSet<String>();
        var current = start;
        for (var owner = localClasses.get(current); owner != null; owner = localClasses.get(current)) {
            if (!seen.add(current)) {
                return null;
            }
            chain.add(owner);
            current = owner.superName();
        }
        return new LocalChain(chain, current);
    }

    /// @param local         local declarations, most derived first
    /// @param externalStart the first borrowed ancestor, or empty at a known root
    private record LocalChain(List<HirClass> local, String externalStart) {
    }
}
