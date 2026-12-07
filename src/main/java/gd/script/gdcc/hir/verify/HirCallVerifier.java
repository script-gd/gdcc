package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.CallSignature;
import gd.script.gdcc.hir.HirInstructionFacts.MethodCandidate;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.GdScriptLanguageUtility;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.scope.resolver.ScopeOverloadSelection;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.util.type.BuiltinOperatorMetadata;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.findObjectUpcastDistance;
import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.hasKnownObjectChain;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR2;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR4;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR2I;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR3I;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR4I;

/// Checks direct calls without filling defaults or converting SSA arguments.
final class HirCallVerifier {
    private HirCallVerifier() {
    }

    static void checkGlobal(@Nullable String name, List<GdType> args, @Nullable GdType result,
                            HirInstructionFacts facts, String position) {
        var target = requireIdentifier(name, "utility", position);
        if (target.startsWith("godot_") || target.equals("gdcc_variant_requires_writeback")) {
            throw invalid(position, "'" + target + "' is not a canonical utility name for HIR");
        }
        var synthetic = GdScriptLanguageUtility.find(target);
        CallSignature signature;
        if (synthetic != null) {
            if (synthetic.directCName() == null) {
                throw invalid(position, "utility '" + target + "' does not have a direct runtime route");
            }
            if (synthetic == GdScriptLanguageUtility.RANGE && (args.isEmpty() || args.size() > 3)) {
                throw invalid(position, "utility 'range' requires one to three Variant arguments");
            }
            var parameters = synthetic.parameters().stream()
                    .map(parameter -> syntheticType(parameter.type()))
                    .toList();
            signature = new CallSignature(parameters, syntheticType(synthetic.returnType()),
                    parameters.size(), synthetic.isVararg());
        } else {
            var utility = facts.findExtensionUtilitySignature(target);
            if (utility == null || utility.utilityHash() <= 0 || utility.utilityHash() > 0xffff_ffffL) {
                throw invalid(position, "no exact extension utility route for '" + target + "'");
            }
            signature = utility.signature();
        }
        var site = position + " utility '" + target + "'";
        checkSignature(signature, facts, site);
        var unsupportedSlot = findUnsupportedContainerDeclarationSlot(signature, facts);
        if (unsupportedSlot != null) {
            throw invalidContainerDeclaration(site, unsupportedSlot);
        }
        if (hasUnsupportedPackedVarargs(signature, null)) {
            throw invalid(site, "a variadic utility cannot have native PackedArray parameters or return type");
        }
        if (hasMismatchedArguments(signature, args, facts)) {
            throw invalid(site, "fixed arguments must match the full signature and all variadic arguments must be Variant");
        }
        checkResult(signature.returnType(), result, facts, site);
    }

    static void checkMethod(@Nullable String name, GdType receiver, List<GdType> args, @Nullable GdType result,
                            HirInstructionFacts facts, String position) {
        var method = requireIdentifier(name, "method", position);
        var site = position + " method '" + method + "'";
        checkReceiver(receiver, facts, site);
        checkMethodCandidates(facts.findInstanceMethodCandidates(receiver, method), receiver, false,
                args, result, facts, site);
    }

    static void checkStaticMethod(@Nullable String owner, @Nullable String name, List<GdType> args,
                                  @Nullable GdType result, HirInstructionFacts facts, String position) {
        var canonicalOwner = requireIdentifier(owner, "static owner", position);
        var method = requireIdentifier(name, "method", position);
        var site = position + " method '" + canonicalOwner + "." + method + "'";
        var ownerType = HirTypeInstructionVerifier.resolveLeaf(canonicalOwner, facts);
        if (ownerType == null) {
            throw invalid(site, "unknown or ambiguous canonical static owner");
        }
        checkReceiver(ownerType, facts, site);
        checkMethodCandidates(facts.findStaticMethodCandidates(canonicalOwner, method), ownerType, true,
                args, result, facts, site);
    }

    static void checkIntrinsic(@Nullable String name, List<GdType> args, GdType result, String position) {
        var site = position + " intrinsic '" + name + "'";
        var signature = switch (name) {
            case "c_int_to_float" -> new IntrinsicSignature(INT, FLOAT);
            case "c_vector2i_to_vector2" -> new IntrinsicSignature(VECTOR2I, VECTOR2);
            case "c_vector3i_to_vector3" -> new IntrinsicSignature(VECTOR3I, VECTOR3);
            case "c_vector4i_to_vector4" -> new IntrinsicSignature(VECTOR4I, VECTOR4);
            case null, default -> throw invalid(site, "unsupported HIR intrinsic");
        };
        if (args.size() != 1 || !HirTypeVerifier.sameValidatedType(args.getFirst(), signature.argument())) {
            throw invalid(site, "expected one " + signature.argument().getTypeName() + " argument");
        }
        HirFunctionVerifier.checkType(signature.result(), result, site + " result");
    }

    private static void checkMethodCandidates(
            List<MethodCandidate> candidates, GdType receiver, boolean isStatic, List<GdType> args,
            @Nullable GdType result, HirInstructionFacts facts, String position) {
        var applicable = new ArrayList<MethodCandidate>();
        String firstUnsupportedSlot = null;
        for (var candidate : candidates) {
            if (candidate == null || !candidate.hasDirectCallAbi() || candidate.isCoroutine()
                    || !matchesDeclaringOwner(candidate, receiver, facts)) {
                continue;
            }
            var signature = candidate.signature();
            var supportedRoute = switch (candidate.ownerKind()) {
                case BUILTIN -> (isStatic || candidate.isBuiltinConst()) && candidate.methodHash() != 0
                        && !hasUnsupportedPackedVarargs(signature, isStatic ? null : receiver);
                case ENGINE -> candidate.methodHash() != 0;
                // GDCC method declarations have only a fixed parameter ABI.
                case GDCC -> !signature.isVararg();
            };
            if (!supportedRoute) {
                continue;
            }
            checkSignature(signature, facts, position);
            if (hasMismatchedArguments(signature, args, facts)) {
                continue;
            }
            var unsupportedSlot = findUnsupportedContainerDeclarationSlot(signature, facts);
            if (unsupportedSlot == null) {
                applicable.add(candidate);
            } else if (firstUnsupportedSlot == null) {
                firstUnsupportedSlot = unsupportedSlot;
            }
        }
        var nearest = ScopeOverloadSelection.nearestOwner(applicable, MethodCandidate::ownerDistance);
        var preferred = ScopeOverloadSelection.prefer(nearest, candidate -> !candidate.signature().isVararg());
        var selected = ScopeOverloadSelection.uniqueMostSpecific(preferred,
                (candidate, baseline) -> ScopeOverloadSelection.isStrictlyMoreSpecific(args,
                        index -> fixedTypeAt(candidate.signature(), index),
                        index -> fixedTypeAt(baseline.signature(), index),
                        (_, actual, expected) -> compatibilityRank(actual, expected, facts)));
        if (selected == null) {
            if (applicable.isEmpty() && firstUnsupportedSlot != null) {
                throw invalidContainerDeclaration(position, firstUnsupportedSlot);
            }
            throw invalid(position, "no unique exact call route for the supplied arguments");
        }
        checkResult(selected.signature().returnType(), result, facts, position);
    }

    private static void checkReceiver(GdType receiver, HirInstructionFacts facts, String position) {
        if (receiver instanceof GdObjectType object) {
            if (!hasKnownObjectChain(object, facts) || objectOwnerKind(object.className(), facts) == null) {
                throw invalid(position, "unknown or ambiguous canonical Object owner '" + object.className() + "'");
            }
            return;
        }
        if (receiver instanceof GdNilType || !HirVariantTypeSupport.supportsPayload(receiver, facts)) {
            throw invalid(position, "expected a known Object or builtin method receiver");
        }
    }

    private static boolean matchesDeclaringOwner(MethodCandidate candidate, GdType receiver,
                                                 HirInstructionFacts facts) {
        var owner = candidate.declaringOwner();
        if (receiver instanceof GdObjectType object) {
            var distance = findObjectUpcastDistance(object, new GdObjectType(owner), facts);
            return distance >= 0 && distance == candidate.ownerDistance()
                    && candidate.ownerKind() == objectOwnerKind(owner, facts);
        }
        return candidate.ownerKind() == ScopeOwnerKind.BUILTIN && candidate.ownerDistance() == 0
                && BuiltinOperatorMetadata.operandName(receiver).equals(owner);
    }

    private static @Nullable ScopeOwnerKind objectOwnerKind(String name, HirInstructionFacts facts) {
        var definition = facts.findObjectClass(name);
        if (definition == null || (definition.ownerKind() != ScopeOwnerKind.ENGINE
                && definition.ownerKind() != ScopeOwnerKind.GDCC)
                || !definition.superName().equals(facts.findObjectSuperclass(name))) {
            return null;
        }
        return definition.ownerKind();
    }

    private static void checkSignature(CallSignature signature, HirInstructionFacts facts, String position) {
        for (var index = 0; index < signature.fixedTypes().size(); index++) {
            HirTypeVerifier.checkValueTypeWithKnownObjectChains(
                    signature.fixedTypes().get(index), facts, position + " declaration parameter " + index);
        }
        if (!(signature.returnType() instanceof GdVoidType)) {
            HirTypeVerifier.checkValueTypeWithKnownObjectChains(
                    signature.returnType(), facts, position + " declaration return type");
        }
    }

    private static @Nullable String findUnsupportedContainerDeclarationSlot(
            CallSignature signature, HirInstructionFacts facts) {
        // Only direct declaration slots require container ABI metadata. A raw formal does not
        // re-encode the carried value's leaves, and a Callable's child signature is not passed.
        var fixedTypes = signature.fixedTypes();
        for (var index = 0; index < fixedTypes.size(); index++) {
            if (!HirVariantTypeSupport.supportsContainer(fixedTypes.get(index), facts)) {
                return "declaration parameter " + index;
            }
        }
        return HirVariantTypeSupport.supportsContainer(signature.returnType(), facts)
                ? null : "declaration return type";
    }

    private static InvalidHirFunctionException invalidContainerDeclaration(String position, String slot) {
        return invalid(position + " " + slot, "type is not supported by the typed-container ABI");
    }

    private static boolean hasUnsupportedPackedVarargs(CallSignature signature, @Nullable GdType receiver) {
        // Packed positions use a separate fixed-arity native ABI on utility and builtin routes.
        return signature.isVararg() && (receiver instanceof GdPackedArrayType
                || signature.returnType() instanceof GdPackedArrayType
                || signature.fixedTypes().stream().anyMatch(GdPackedArrayType.class::isInstance));
    }

    private static boolean hasMismatchedArguments(CallSignature signature, List<GdType> args, HirInstructionFacts facts) {
        var fixed = signature.fixedTypes();
        if (args.size() < fixed.size() || (!signature.isVararg() && args.size() != fixed.size())) {
            return true;
        }
        for (var index = 0; index < args.size(); index++) {
            var actual = args.get(index);
            if (index < fixed.size() ? !HirCallValueCompatibility.isCompatible(actual, fixed.get(index), facts)
                    : !(actual instanceof GdVariantType)) {
                return true;
            }
        }
        return false;
    }

    private static void checkResult(GdType returned, @Nullable GdType result, HirInstructionFacts facts,
                                    String position) {
        if (result == null) {
            return;
        }
        if (returned instanceof GdVoidType) {
            throw invalid(position + " result", "a void call cannot define a result");
        }
        if (!HirCallValueCompatibility.isCompatible(returned, result, facts)) {
            throw invalid(position + " result", "cannot receive " + HirTypeVerifier.describeValidatedType(returned)
                    + " as " + HirTypeVerifier.describeValidatedType(result));
        }
    }

    private static @Nullable GdType fixedTypeAt(CallSignature signature, int index) {
        var fixed = signature.fixedTypes();
        return index < fixed.size() ? fixed.get(index) : null;
    }

    private static int compatibilityRank(GdType actual, GdType expected, HirInstructionFacts facts) {
        if (HirTypeVerifier.sameValidatedType(actual, expected)) {
            return Integer.MAX_VALUE;
        }
        if (actual instanceof GdObjectType source && expected instanceof GdObjectType target) {
            return Integer.MAX_VALUE - findObjectUpcastDistance(source, target, facts);
        }
        return 1; // Applicable types that remain differ by container covariance.
    }

    private static @NotNull GdType syntheticType(String name) {
        return Objects.requireNonNull(ClassRegistry.tryParseStrictTextType(name, null),
                () -> "Unknown synthetic utility type: " + name);
    }

    private static @NotNull String requireIdentifier(@Nullable String name, String role, String position) {
        if (!HirTypeInstructionVerifier.isCanonicalIdentifier(name)) {
            throw invalid(position, "expected a canonical " + role + " name, got '" + name + "'");
        }
        return name;
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }

    private record IntrinsicSignature(GdType argument, GdType result) {
    }
}
