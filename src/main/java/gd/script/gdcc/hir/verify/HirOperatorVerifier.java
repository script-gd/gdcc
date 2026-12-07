package gd.script.gdcc.hir.verify;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.enums.GodotOperator.OperatorArity;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPrimitiveType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static gd.script.gdcc.hir.verify.HirTypeVerifier.describeValidatedType;

/// Checks operators using the already validated types of their operands and result.
final class HirOperatorVerifier {
    private HirOperatorVerifier() {
    }

    static void checkUnary(@Nullable GodotOperator operator, GdType operand, GdType result,
                           HirInstructionFacts facts, String position) {
        var op = requireOperator(operator, OperatorArity.UNARY, position);
        if (operand instanceof GdVariantType) {
            throw invalid(position, "unary operator " + op + " has no Variant evaluator");
        }
        if (op == GodotOperator.NOT && operand instanceof GdBoolType) {
            checkStaticResult(GdBoolType.BOOL, result, position);
            return;
        }
        var expected = facts.resolveUnaryOperatorReturnType(op, operand);
        if (expected == null) {
            throw invalid(position, "unsupported static signature for unary operator " + op + " on "
                    + describeValidatedType(operand));
        }
        checkObjectChain(operand, facts, position, "operand");
        checkMetadataResult(expected, result, facts, position);
    }

    static void checkBinary(@Nullable GodotOperator operator, GdType left, GdType right, GdType result,
                            HirInstructionFacts facts, String position) {
        var op = requireOperator(operator, OperatorArity.BINARY, position);
        if (left instanceof GdVariantType || right instanceof GdVariantType) {
            checkVariantOperand(left, facts, position, "left operand");
            checkVariantOperand(right, facts, position, "right operand");
            if (!(result instanceof GdVariantType) && !HirVariantTypeSupport.supportsPayload(result, facts)) {
                throw invalid(position, "cannot unpack Variant result as " + describeValidatedType(result));
            }
            return;
        }

        var comparison = isComparison(op);
        if (comparison && (left instanceof GdNilType || right instanceof GdNilType
                || (left instanceof GdObjectType && right instanceof GdObjectType))) {
            if (op != GodotOperator.EQUAL && op != GodotOperator.NOT_EQUAL) {
                throw unsupportedBinary(op, left, right, position);
            }
            checkStaticResult(GdBoolType.BOOL, result, position);
            return;
        }

        var expected = facts.resolveBinaryOperatorReturnType(op, left, right);
        if (expected == null) {
            throw unsupportedBinary(op, left, right, position);
        }
        if (comparison && left instanceof GdPrimitiveType && right instanceof GdPrimitiveType
                && !(expected instanceof GdBoolType)) {
            throw invalid(position, "primitive comparison operator " + op + " requires a bool signature result");
        }
        checkObjectChain(left, facts, position, "left operand");
        checkObjectChain(right, facts, position, "right operand");
        checkMetadataResult(expected, result, facts, position);
    }

    private static void checkVariantOperand(GdType type, HirInstructionFacts facts, String position, String role) {
        if (!(type instanceof GdVariantType) && !HirVariantTypeSupport.supportsPayload(type, facts)) {
            throw invalid(position, "cannot pack " + role + " of type " + describeValidatedType(type) + " as Variant");
        }
    }

    private static void checkMetadataResult(GdType expected, GdType result, HirInstructionFacts facts, String position) {
        HirTypeVerifier.checkValueTypeWithKnownObjectChains(expected, facts, position + " signature result");
        checkStaticResult(expected, result, position);
    }

    private static void checkStaticResult(GdType expected, GdType result, String position) {
        if (!HirTypeVerifier.sameValidatedType(expected, result)) {
            throw invalid(position + " result", "expected " + describeValidatedType(expected)
                    + ", got " + describeValidatedType(result));
        }
    }

    private static void checkObjectChain(GdType type, HirInstructionFacts facts, String position, String role) {
        if (type instanceof GdObjectType object && !HirTypeInstructionVerifier.hasKnownObjectChain(object, facts)) {
            throw invalid(position + " " + role, describeValidatedType(type) + " has no known canonical class chain");
        }
    }

    private static @NotNull GodotOperator requireOperator(@Nullable GodotOperator op, OperatorArity required,
                                                          String position) {
        if (op == null) {
            throw invalid(position, "missing operator");
        }
        var actual = switch (op) {
            case NEGATE, POSITIVE, BIT_NOT, NOT -> OperatorArity.UNARY;
            case EQUAL, NOT_EQUAL, LESS, LESS_EQUAL, GREATER, GREATER_EQUAL, ADD, SUBTRACT, MULTIPLY,
                 DIVIDE, MODULE, POWER, SHIFT_LEFT, SHIFT_RIGHT, BIT_AND, BIT_OR, BIT_XOR, AND, OR, XOR, IN ->
                    OperatorArity.BINARY;
        };
        if (actual != required) {
            throw invalid(position, "expected a " + operatorKind(required) + " operator, got "
                    + operatorKind(actual) + " operator " + op);
        }
        return op;
    }

    private static String operatorKind(OperatorArity arity) {
        return switch (arity) {
            case UNARY -> "unary";
            case BINARY -> "binary";
        };
    }

    private static boolean isComparison(GodotOperator op) {
        return switch (op) {
            case EQUAL, NOT_EQUAL, LESS, LESS_EQUAL, GREATER, GREATER_EQUAL -> true;
            default -> false;
        };
    }

    private static InvalidHirFunctionException unsupportedBinary(GodotOperator op, GdType left, GdType right,
                                                                 String position) {
        return invalid(position, "unsupported static signature for binary operator " + op + " on "
                + describeValidatedType(left) + " and " + describeValidatedType(right));
    }

    private static InvalidHirFunctionException invalid(String position, String detail) {
        return new InvalidHirFunctionException(position + ": " + detail);
    }
}
