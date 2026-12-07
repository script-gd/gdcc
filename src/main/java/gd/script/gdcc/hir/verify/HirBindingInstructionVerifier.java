package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.MethodCandidate;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.util.type.BuiltinOperatorMetadata;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.findObjectUpcastDistance;
import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.hasKnownObjectChain;

/// Validates binding a known declaration without performing a call or selecting by the result type.
final class HirBindingInstructionVerifier {
    private HirBindingInstructionVerifier() {
    }

    static void checkSignal(@Nullable String name, GdType receiver, GdType result,
                            HirInstructionFacts facts, String position) {
        var signalName = requireName(name, position, "signal");
        if (!(receiver instanceof GdObjectType object) || !hasKnownObjectChain(object, facts)) {
            throw invalid(position + " receiver", "expected an Object with a known canonical class chain");
        }
        var target = facts.findSignalType(object.className(), signalName);
        if (target == null) {
            throw invalid(position, "unknown signal '" + signalName + "' on '" + object.className() + "'");
        }
        var owner = target.declaringOwner();
        if (findObjectUpcastDistance(object, new GdObjectType(owner), facts) < 0) {
            throw invalid(position, "signal declaring owner '" + owner + "' is not on the receiver class chain");
        }
        var type = target.type();
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, position + " signal signature");
        HirFunctionVerifier.checkType(type, result, position + " result");
    }

    static void checkCallable(@Nullable String name, GdType receiver, GdType result,
                              HirInstructionFacts facts, String position) {
        var methodName = requireName(name, position, "method");
        if (receiver instanceof GdObjectType object) {
            if (!hasKnownObjectChain(object, facts)) {
                throw invalid(position + " receiver", "expected a known canonical Object class chain");
            }
        } else if (receiver instanceof GdNilType || !HirVariantTypeSupport.supportsPayload(receiver, facts)) {
            throw invalid(position + " receiver", "expected a known Object or builtin instance receiver");
        }
        var candidate = requireNearest(facts.findInstanceMethodCandidates(receiver, methodName), receiver,
                methodName, facts, position);
        checkBindable(candidate, methodName, position);
        checkCallableResult(candidate.signature(), result, facts, position);
    }

    static void checkStandaloneCallable(StandaloneCallableKind kind, String owner, String name, GdType result,
                                        HirInstructionFacts facts, String position) {
        requireName(name, position, "target");
        if (kind == StandaloneCallableKind.UTILITY) {
            if (!owner.isEmpty()) {
                throw invalid(position, "utility owner must be empty");
            }
            var utility = facts.findExtensionUtilitySignature(name);
            if (utility == null || utility.utilityHash() <= 0 || utility.utilityHash() > 0xffff_ffffL) {
                throw invalid(position, "expected a known extension utility with a nonzero hash, got '" + name + "'");
            }
            // This proves the declared binding signature, not the native utility execution ABI.
            checkCallableResult(utility.signature(), result, facts, position);
            return;
        }
        requireName(owner, position, "static owner");
        var start = new GdObjectType(owner);
        if (!hasKnownObjectChain(start, facts)) {
            throw invalid(position, "unknown canonical static owner '" + owner + "'");
        }
        var startKind = requireObjectOwnerKind(owner, facts, position);
        var candidate = requireNearest(facts.findStaticMethodCandidates(owner, name), start, name, facts, position);
        var expectedOwnerKind = kind == StandaloneCallableKind.STATIC_GDCC ? ScopeOwnerKind.GDCC : ScopeOwnerKind.ENGINE;
        if (candidate.ownerKind() != expectedOwnerKind
                || (kind == StandaloneCallableKind.STATIC_GDCC && startKind != ScopeOwnerKind.GDCC)) {
            throw invalid(position, kind.token() + " does not bind the declaration on '" + candidate.declaringOwner() + "'");
        }
        checkBindable(candidate, name, position);
        checkCallableResult(candidate.signature(), result, facts, position);
    }

    private static MethodCandidate requireNearest(List<MethodCandidate> candidates, GdType receiver, String name,
                                                  HirInstructionFacts facts, String position) {
        MethodCandidate nearest = null;
        var ambiguous = false;
        for (var candidate : candidates) {
            if (candidate == null) {
                throw invalid(position, "missing binding declaration for '" + name + "'");
            }
            checkDeclaringOwner(candidate, receiver, facts, position);
            if (nearest == null || candidate.ownerDistance() < nearest.ownerDistance()) {
                nearest = candidate;
                ambiguous = false;
            } else if (candidate.ownerDistance() == nearest.ownerDistance()) {
                ambiguous = true;
            }
        }
        if (nearest == null || ambiguous) {
            throw invalid(position, "expected a unique binding target for '" + name + "'");
        }
        return nearest;
    }

    private static void checkDeclaringOwner(MethodCandidate candidate, GdType receiver,
                                            HirInstructionFacts facts, String position) {
        var owner = candidate.declaringOwner();
        if (receiver instanceof GdObjectType object) {
            var distance = findObjectUpcastDistance(object, new GdObjectType(owner), facts);
            if (distance >= 0 && distance == candidate.ownerDistance()
                    && candidate.ownerKind() == requireObjectOwnerKind(owner, facts, position)) {
                return;
            }
        } else if (candidate.ownerKind() == ScopeOwnerKind.BUILTIN && candidate.ownerDistance() == 0
                && BuiltinOperatorMetadata.operandName(receiver).equals(owner)) {
            return;
        }
        throw invalid(position, "invalid declaring owner or distance for binding on '" + owner + "'");
    }

    private static ScopeOwnerKind requireObjectOwnerKind(String owner, HirInstructionFacts facts, String position) {
        var definition = facts.findObjectClass(owner);
        if (definition == null || (definition.ownerKind() != ScopeOwnerKind.ENGINE
                && definition.ownerKind() != ScopeOwnerKind.GDCC)
                || !definition.superName().equals(facts.findObjectSuperclass(owner))) {
            throw invalid(position, "no matching class declaration for '" + owner + "'");
        }
        return definition.ownerKind();
    }

    private static void checkBindable(MethodCandidate candidate, String name, String position) {
        if (!candidate.isBindable() || candidate.isCoroutine()) {
            throw invalid(position, "declaration of '" + name + "' on '" + candidate.declaringOwner() + "' is not bindable");
        }
    }

    private static void checkCallableResult(CallSignature signature, GdType result,
                                            HirInstructionFacts facts, String position) {
        // Validate the declaration even for plain Callable results, which do not expose its signature.
        var exact = new GdCallableType();
        exact.arguments = signature.fixedTypes();
        exact.returnType = signature.returnType();
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(exact, facts, position + " binding signature");
        if (result instanceof GdCallableType callable && callable.arguments == null
                && callable.returnType instanceof GdVariantType && !callable.nativeCallable) {
            return;
        }
        if (signature.isVararg()) {
            throw invalid(position + " result", "a variable-arity binding requires a plain Callable");
        }
        HirFunctionVerifier.checkType(exact, result, position + " result");
    }

    private static @NotNull String requireName(@Nullable String name, String position, String role) {
        if (!HirTypeInstructionVerifier.isCanonicalIdentifier(name)) {
            throw invalid(position, "expected a canonical " + role + " name, got '" + name + "'");
        }
        return name;
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }
}
