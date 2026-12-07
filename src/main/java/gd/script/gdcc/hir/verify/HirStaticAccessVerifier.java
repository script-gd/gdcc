package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;

import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.BUILTIN_CONSTANT;
import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.GDCC_FIELD;
import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Verifies the static storage and read-only value routes without resolving instance accessors.
final class HirStaticAccessVerifier {
    static final String GLOBAL_SCOPE = "@GlobalScope";

    private HirStaticAccessVerifier() {
    }

    static void checkLoad(String startOwner, String name, GdType result, HirInstructionFacts facts, String at) {
        var target = requireTarget(startOwner, name, facts, at);
        // The builtin constant materializer dispatches on the result type, not the declaration type.
        var matches = target.kind() == BUILTIN_CONSTANT
                ? HirTypeVerifier.sameValidatedType(target.type(), result)
                : HirCallValueCompatibility.isCompatible(target.type(), result, facts);
        if (!matches) {
            throw invalid(at + " result", "expected a materialized " + describe(target.type())
                    + ", got " + describe(result));
        }
    }

    static void checkStore(String startOwner, String name, GdType value, HirInstructionFacts facts, String at) {
        var target = requireTarget(startOwner, name, facts, at);
        if (target.kind() != GDCC_FIELD || !target.isWritable()) {
            throw invalid(at, "only a writable GDCC static field can be stored");
        }
        if (!HirCallValueCompatibility.isCompatible(value, target.type(), facts)) {
            throw invalid(at + " value", "expected a materialized " + describe(target.type())
                    + ", got " + describe(value));
        }
    }

    static boolean isUnverifiedOwner(String owner, HirInstructionFacts facts) {
        return !GLOBAL_SCOPE.equals(owner) && (owner == null || facts.isAmbiguousTypeName(owner)
                || Arrays.stream(owner.split("\\.", -1)).anyMatch(part -> !isCanonicalIdentifier(part)));
    }

    /// Static field access copies an existing value; Nil only has dedicated materialization routes.
    static boolean supportsGdccFieldCopy(@Nullable GdType type) {
        return type != null && !(type instanceof GdNilType);
    }

    private static HirInstructionFacts.StaticAccessTarget requireTarget(
            String startOwner, String name, HirInstructionFacts facts, String at) {
        if (isUnverifiedOwner(startOwner, facts)) {
            throw invalid(at + " owner", "expected an unambiguous canonical static owner");
        }
        if (!isCanonicalIdentifier(name)) {
            throw invalid(at + " name", "expected an exact static member name");
        }
        var target = facts.findStaticAccessTarget(startOwner, name);
        if (target == null || !startOwner.equals(target.startOwner()) || !matchesRoute(target, facts)) {
            throw invalid(at, "no verified static target '" + startOwner + "." + name + "'");
        }
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(target.type(), facts, at + " declaration type");
        if ((target.kind() == GDCC_FIELD && !supportsGdccFieldCopy(target.type()))
                || !HirVariantTypeSupport.supportsContainer(target.type(), facts)) {
            throw invalid(at + " declaration type", "unsupported static storage type " + describe(target.type()));
        }
        return target;
    }

    private static boolean matchesRoute(HirInstructionFacts.StaticAccessTarget target, HirInstructionFacts facts) {
        var start = target.startOwner();
        var declaring = target.declaringOwner();
        var type = target.type();
        var global = GLOBAL_SCOPE.equals(start);
        var direct = start.equals(declaring);
        return switch (target.kind()) {
            case SINGLETON -> global && direct && type instanceof GdObjectType(var name)
                    && isObjectOwner(name, ScopeOwnerKind.ENGINE, facts);
            case GLOBAL_INT -> global && direct && type instanceof GdIntType;
            case GLOBAL_ENUM -> !global && direct && type instanceof GdIntType;
            case BUILTIN_CONSTANT -> direct && isCanonicalIdentifier(start);
            case BUILTIN_ENUM -> direct && isCanonicalIdentifier(start) && type instanceof GdIntType;
            case ENGINE_CONSTANT, ENGINE_ENUM -> type instanceof GdIntType
                    && isInheritanceRoute(start, declaring, ScopeOwnerKind.ENGINE, facts);
            case GDCC_FIELD -> isInheritanceRoute(start, declaring, ScopeOwnerKind.GDCC, facts);
        };
    }

    private static boolean isInheritanceRoute(String start, String declaring, ScopeOwnerKind kind,
                                              HirInstructionFacts facts) {
        return isObjectOwner(start, kind, facts) && isObjectOwner(declaring, kind, facts)
                && HirTypeInstructionVerifier.findObjectUpcastDistance(
                new GdObjectType(start), new GdObjectType(declaring), facts) >= 0;
    }

    private static boolean isObjectOwner(String name, ScopeOwnerKind kind, HirInstructionFacts facts) {
        var owner = facts.findObjectClass(name);
        return owner != null && owner.ownerKind() == kind;
    }

    private static String describe(GdType type) {
        return HirTypeVerifier.describeValidatedType(type);
    }

    private static InvalidHirFunctionException invalid(String at, String detail) {
        return new InvalidHirFunctionException(at + ": " + detail);
    }
}
