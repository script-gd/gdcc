package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionFacts.PropertyAccessor;
import gd.script.gdcc.hir.HirInstructionFacts.PropertyTarget;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.findObjectUpcastDistance;
import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.isCanonicalIdentifier;

/// Checks a declared property access independently of the receiver's liveness guard.
final class HirPropertyAccessVerifier {
    private HirPropertyAccessVerifier() {
    }

    static void checkLoad(String name, GdType receiver, GdType result, HirInstructionFacts facts, String position) {
        var target = requireTarget(name, receiver, facts, position);
        if (!target.isReadable()) {
            throw invalid(position, "property '" + name + "' is not readable");
        }
        var declaredType = target.declaredType();
        checkDeclaredValueType(declaredType, facts, position + " property declaration");
        if (receiver instanceof GdObjectType) {
            var getter = requireAccessor(target, target.getter(), 0, "getter", position);
            var getterReturn = getter.signature().returnType();
            checkDeclaredValueType(getterReturn, facts, position + " getter return");
            checkCompatible(getterReturn, declaredType, facts, position + " getter return");
        }
        checkCompatible(declaredType, result, facts, position + " result");
    }

    static void checkStore(String name, GdType receiver, GdType value, HirInstructionFacts facts, String position) {
        if (!(receiver instanceof GdObjectType)) {
            throw invalid(position + " receiver", "property writes require an Object with a known engine declaration");
        }
        var target = requireTarget(name, receiver, facts, position);
        if (!target.isWritable()) {
            throw invalid(position, "property '" + name + "' is not writable");
        }
        var declaredType = target.declaredType();
        checkDeclaredValueType(declaredType, facts, position + " property declaration");
        var setter = requireAccessor(target, target.setter(), 1, "setter", position);
        if (!(setter.signature().returnType() instanceof GdVoidType)) {
            throw invalid(position + " setter", "expected a void return");
        }
        var parameter = setter.signature().fixedTypes().getLast();
        checkDeclaredValueType(parameter, facts, position + " setter parameter");
        // The emitted argument is upcast to the property type, not the setter's formal type.
        if (declaredType instanceof GdObjectType) {
            HirFunctionVerifier.checkType(declaredType, parameter, position + " setter parameter");
        } else {
            checkCompatible(declaredType, parameter, facts, position + " setter parameter");
        }
        checkCompatible(value, declaredType, facts, position + " value");
    }

    private static PropertyTarget requireTarget(
            String name, GdType receiver, HirInstructionFacts facts, String position) {
        if (!isCanonicalIdentifier(name)) {
            throw invalid(position, "expected a canonical property name, got '" + name + "'");
        }
        if (receiver instanceof GdNilType || !HirVariantTypeSupport.supportsPayload(receiver, facts)) {
            throw invalid(position + " receiver", "expected a known Object or builtin property receiver");
        }
        var target = facts.findPropertyTarget(receiver, name);
        if (target == null) {
            throw invalid(position, "no proven property declaration for '" + name + "'");
        }
        var owner = target.declaringOwner();
        if (receiver instanceof GdObjectType object) {
            if (target.ownerKind() != ScopeOwnerKind.ENGINE
                    || findObjectUpcastDistance(object, new GdObjectType(owner), facts) < 0) {
                throw invalid(position, "property '" + name + "' requires a known engine declaring owner");
            }
            var ownerClass = facts.findObjectClass(owner);
            if (ownerClass == null || ownerClass.ownerKind() != ScopeOwnerKind.ENGINE
                    || !ownerClass.superName().equals(facts.findObjectSuperclass(owner))) {
                throw invalid(position, "invalid engine property declaring owner '" + owner + "'");
            }
        } else if (target.ownerKind() != ScopeOwnerKind.BUILTIN || !owner.equals(receiver.getTypeName())) {
            throw invalid(position, "property '" + name + "' requires a known builtin component");
        }
        return target;
    }

    private static PropertyAccessor requireAccessor(PropertyTarget target, @Nullable PropertyAccessor accessor,
                                                    int valueCount, String role, String position) {
        var site = position + " " + role;
        if (accessor == null || !isCanonicalIdentifier(accessor.name()) || accessor.methodHash() == 0) {
            throw invalid(site, "expected a known engine " + role + " with a nonzero method-bind hash");
        }
        // The receiver is passed as the property owner's fat pointer. No second upcast is emitted.
        if (!target.declaringOwner().equals(accessor.declaringOwner())) {
            throw invalid(site, "accessor owner '" + accessor.declaringOwner()
                    + "' does not match the property receiver ABI for '" + target.declaringOwner() + "'");
        }
        var signature = accessor.signature();
        var indexed = accessor.fixedIndex() != null;
        if (signature.isVararg() || signature.fixedTypes().size() != valueCount + (indexed ? 1 : 0)) {
            throw invalid(site, "wrong fixed parameter shape for the property accessor");
        }
        if (indexed) {
            HirFunctionVerifier.checkType(GdIntType.INT, signature.fixedTypes().getFirst(), site + " fixed index");
        }
        return accessor;
    }

    private static void checkDeclaredValueType(GdType type, HirInstructionFacts facts, String position) {
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(type, facts, position);
        if (!HirVariantTypeSupport.supportsContainer(type, facts)) {
            throw invalid(position, "unsupported typed container declaration");
        }
    }

    private static void checkCompatible(GdType actual, GdType expected, HirInstructionFacts facts, String position) {
        if (!HirCallValueCompatibility.isCompatible(actual, expected, facts)) {
            throw invalid(position, "cannot use " + HirTypeVerifier.describeValidatedType(actual)
                    + " as " + HirTypeVerifier.describeValidatedType(expected));
        }
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }
}
