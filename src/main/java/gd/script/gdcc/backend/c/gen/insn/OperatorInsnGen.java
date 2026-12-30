package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.lir.LirVariable;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.insn.LirSlot.defId;
import static gd.script.gdcc.insn.LirSlot.useId;

/// C code generator for `UNARY_OP` and `BINARY_OP`.
///
/// It validates instruction wiring, routes generation through `OperatorResolver`,
/// emits the selected operator path, and fails fast for unresolved paths.
public final class OperatorInsnGen implements CInsnGen<LirInstruction<Lir>> {
    private final @NotNull OperatorResolver resolver = new OperatorResolver();

    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.UNARY_OP, GdInstruction.BINARY_OP);
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var instruction = bodyBuilder.getCurrentInsn(this);
        switch (instruction) {
            case UnaryOpInsn<Lir> unaryOpInsn -> emitUnary(bodyBuilder, unaryOpInsn);
            case BinaryOpInsn<Lir> binaryOpInsn -> emitBinary(bodyBuilder, binaryOpInsn);
            default -> throw bodyBuilder.invalidInsn(
                    "Unsupported operator instruction type: " + instruction.getClass().getSimpleName());
        }
    }

    private void emitUnary(@NotNull CBodyBuilder bodyBuilder,
                           @NotNull UnaryOpInsn<Lir> instruction) {
        var resultVar = resolveRequiredResultVariable(bodyBuilder, defId(instruction.result()));
        var operandVar = resolveOperandVariable(bodyBuilder, useId(instruction.operand()), "operand");
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, operandVar, "operator operand");

        var decision = resolver.resolveUnaryPath(bodyBuilder, instruction.op(), operandVar.type());
        if (decision.path() == OperatorResolver.OperatorPath.UNIMPLEMENTED) {
            throwUnimplementedPath(bodyBuilder, "unary", instruction.op().name(), decision.reason(),
                    operandVar.type(), null);
            return;
        }

        if (decision.semanticResultType() == null) {
            throw bodyBuilder.invalidInsn(
                    "Resolved operator path '" + decision.path() + "' is missing semantic result type");
        }
        validateResultCompatibility(bodyBuilder, decision.path(), decision.semanticResultType(), resultVar);

        if (decision.path() == OperatorResolver.OperatorPath.BUILTIN_EVALUATOR) {
            emitUnaryBuiltinEvaluator(
                    bodyBuilder,
                    resultVar,
                    instruction.op(),
                    operandVar,
                    decision.semanticResultType()
            );
        } else {
            throw bodyBuilder.invalidInsn(
                    "Unary operator path '" + decision.path() + "' is not valid in current stage");
        }
    }

    private void emitBinary(@NotNull CBodyBuilder bodyBuilder,
                            @NotNull BinaryOpInsn<Lir> instruction) {
        var resultVar = resolveRequiredResultVariable(bodyBuilder, defId(instruction.result()));
        var leftVar = resolveOperandVariable(bodyBuilder, useId(instruction.left()), "left");
        var rightVar = resolveOperandVariable(bodyBuilder, useId(instruction.right()), "right");
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, leftVar, "operator left operand");
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, rightVar, "operator right operand");

        var decision = resolver.resolveBinaryPath(bodyBuilder, instruction.op(), leftVar.type(), rightVar.type());
        if (decision.path() == OperatorResolver.OperatorPath.UNIMPLEMENTED) {
            throwUnimplementedPath(bodyBuilder, "binary", instruction.op().name(), decision.reason(),
                    leftVar.type(), rightVar.type());
            return;
        }

        if (decision.semanticResultType() == null) {
            throw bodyBuilder.invalidInsn(
                    "Resolved operator path '" + decision.path() + "' is missing semantic result type");
        }
        validateResultCompatibility(bodyBuilder, decision.path(), decision.semanticResultType(), resultVar);

        switch (decision.path()) {
            case PRIMITIVE_FAST_PATH ->
                    emitPrimitiveFastPath(bodyBuilder, resultVar, instruction.op(), leftVar, rightVar, decision.semanticResultType());
            case PRIMITIVE_COMPARISON ->
                    emitPrimitiveComparison(bodyBuilder, resultVar, instruction.op(), leftVar, rightVar);
            case OBJECT_COMPARISON -> emitObjectComparison(bodyBuilder, resultVar, instruction.op(), leftVar, rightVar);
            case NIL_COMPARISON -> emitNilComparison(bodyBuilder, resultVar, instruction.op(), leftVar, rightVar);
            case VARIANT_EVALUATE ->
                    emitBinaryVariantEvaluate(bodyBuilder, resultVar, instruction.op(), leftVar, rightVar);
            case BUILTIN_EVALUATOR -> emitBinaryBuiltinEvaluator(
                    bodyBuilder,
                    resultVar,
                    instruction.op(),
                    leftVar,
                    rightVar,
                    decision.semanticResultType()
            );
        }
    }

    private void emitPrimitiveFastPath(@NotNull CBodyBuilder bodyBuilder,
                                       @NotNull LirVariable resultVar,
                                       @NotNull GodotOperator op,
                                       @NotNull LirVariable leftVar,
                                       @NotNull LirVariable rightVar,
                                       @NotNull GdType semanticResultType) {
        var leftCode = bodyBuilder.valueOfVar(leftVar).generateCode();
        var rightCode = bodyBuilder.valueOfVar(rightVar).generateCode();
        var useFloatMath = isFloatPrimitiveType(leftVar.type()) || isFloatPrimitiveType(rightVar.type());
        emitPrimitiveFastPathPreCheck(bodyBuilder, op, leftVar, rightVar, leftCode, rightCode, useFloatMath);
        var expression = switch (op) {
            case ADD -> "(" + leftCode + " + " + rightCode + ")";
            case SUBTRACT -> "(" + leftCode + " - " + rightCode + ")";
            case MULTIPLY -> "(" + leftCode + " * " + rightCode + ")";
            case DIVIDE -> "(" + leftCode + " / " + rightCode + ")";
            case MODULE -> useFloatMath
                    ? "fmod(" + leftCode + ", " + rightCode + ")"
                    : "(" + leftCode + " % " + rightCode + ")";
            case POWER -> renderPowerFastPathExpr(bodyBuilder, leftVar, rightVar, leftCode, rightCode, useFloatMath);
            case SHIFT_LEFT -> "(" + leftCode + " << " + rightCode + ")";
            case SHIFT_RIGHT -> "(" + leftCode + " >> " + rightCode + ")";
            case BIT_AND -> "(" + leftCode + " & " + rightCode + ")";
            case BIT_OR -> "(" + leftCode + " | " + rightCode + ")";
            case BIT_XOR -> "(" + leftCode + " ^ " + rightCode + ")";
            case AND -> "((" + leftCode + ") && (" + rightCode + "))";
            case OR -> "((" + leftCode + ") || (" + rightCode + "))";
            case XOR -> "((" + leftCode + " ? 1 : 0) != (" + rightCode + " ? 1 : 0))";
            default -> throw bodyBuilder.invalidInsn(
                    "Primitive fast path does not support operator '" + op.name() + "'"
            );
        };
        bodyBuilder.assignExpr(bodyBuilder.targetOfVar(resultVar), expression, semanticResultType);
    }

    private void emitPrimitiveFastPathPreCheck(@NotNull CBodyBuilder bodyBuilder,
                                               @NotNull GodotOperator op,
                                               @NotNull LirVariable leftVar,
                                               @NotNull LirVariable rightVar,
                                               @NotNull String leftCode,
                                               @NotNull String rightCode,
                                               boolean useFloatMath) {
        var leftIsInt = leftVar.type() instanceof GdIntType;
        var rightIsInt = rightVar.type() instanceof GdIntType;
        var bothInt = leftIsInt && rightIsInt;

        var guardRule = switch (op) {
            case DIVIDE -> bothInt
                    ? new PrimitiveFastPathGuardRule(
                    "gdcc_int_division_by_zero(" + rightCode + ")",
                    "integer division by zero")
                    : new PrimitiveFastPathGuardRule(
                    "gdcc_float_division_by_zero(" + rightCode + ")",
                    "floating division by zero");
            case MODULE -> bothInt
                    ? new PrimitiveFastPathGuardRule(
                    "gdcc_int_division_by_zero(" + rightCode + ")",
                    "integer modulo by zero")
                    : new PrimitiveFastPathGuardRule(
                    "gdcc_float_division_by_zero(" + rightCode + ")",
                    "floating modulo by zero");
            case SHIFT_LEFT -> bothInt
                    ? new PrimitiveFastPathGuardRule(
                    "gdcc_int_shift_left_invalid(" + leftCode + ", " + rightCode + ")",
                    "invalid shift amount or negative left operand")
                    : PrimitiveFastPathGuardRule.NOOP;
            case SHIFT_RIGHT -> bothInt
                    ? new PrimitiveFastPathGuardRule(
                    "gdcc_int_shift_right_invalid(" + rightCode + ")",
                    "invalid shift amount")
                    : PrimitiveFastPathGuardRule.NOOP;
            default -> PrimitiveFastPathGuardRule.NOOP;
        };
        if (!useFloatMath && (op == GodotOperator.DIVIDE || op == GodotOperator.MODULE) && !bothInt) {
            throw bodyBuilder.invalidInsn(
                    "Primitive fast path expected integer operands for '" + op.name() + "', but got '" +
                            leftVar.type().getTypeName() + "' and '" + rightVar.type().getTypeName() + "'"
            );
        }
        emitPrimitiveFastPathGuardFailure(bodyBuilder, guardRule.invalidConditionExpr(), op, guardRule.reason());
    }

    private void emitPrimitiveFastPathGuardFailure(@NotNull CBodyBuilder bodyBuilder,
                                                   @NotNull String invalidConditionExpr,
                                                   @NotNull GodotOperator op,
                                                   @NotNull String reason) {
        bodyBuilder.appendLine("if (" + invalidConditionExpr + ") {");
        InsnGenSupport.emitRuntimeFailureReturn(
                bodyBuilder,
                "Primitive fast path guard failed for operator '" + op.name() + "': " + reason
        );
        bodyBuilder.appendLine("}");
    }

    private @NotNull String renderPowerFastPathExpr(@NotNull CBodyBuilder bodyBuilder,
                                                    @NotNull LirVariable leftVar,
                                                    @NotNull LirVariable rightVar,
                                                    @NotNull String leftCode,
                                                    @NotNull String rightCode,
                                                    boolean useFloatMath) {
        if (useFloatMath) {
            return "pow(" + leftCode + ", " + rightCode + ")";
        }
        var leftIsInt = leftVar.type() instanceof GdIntType;
        var rightIsInt = rightVar.type() instanceof GdIntType;
        if (leftIsInt && rightIsInt) {
            return "pow_int(" + leftCode + ", " + rightCode + ")";
        }
        throw bodyBuilder.invalidInsn(
                "POWER fast path cannot decide between pow and pow_int for operand types '" +
                        leftVar.type().getTypeName() + "' and '" + rightVar.type().getTypeName() + "'"
        );
    }

    private boolean isFloatPrimitiveType(@NotNull GdType type) {
        return type instanceof GdFloatType;
    }

    private void emitUnaryBuiltinEvaluator(@NotNull CBodyBuilder bodyBuilder,
                                           @NotNull LirVariable resultVar,
                                           @NotNull GodotOperator op,
                                           @NotNull LirVariable operandVar,
                                           @NotNull GdType semanticResultType) {
        var helperFunctionName = resolver.renderUnaryEvaluatorHelperName(op, operandVar.type(), semanticResultType);
        // Evaluator helpers keep the native packed ABI (`const godot_Packed*Array*` operand /
        // raw struct result); packed positions adapt through the internal pointer / wrap_temp
        // boundary instead of the generic storage rendering.
        var unaryParamTypes = List.of(operandVar.type());
        if (PackedNativeAbiCallSupport.requiresPackedAdaptation(semanticResultType, unaryParamTypes)) {
            PackedNativeAbiCallSupport.emitCall(
                    bodyBuilder,
                    bodyBuilder.targetOfVar(resultVar),
                    helperFunctionName,
                    semanticResultType,
                    unaryParamTypes,
                    List.of(bodyBuilder.valueOfVar(operandVar))
            );
            return;
        }
        bodyBuilder.callAssign(
                bodyBuilder.targetOfVar(resultVar),
                helperFunctionName,
                semanticResultType,
                List.of(bodyBuilder.valueOfVar(operandVar))
        );
    }

    private void emitBinaryBuiltinEvaluator(@NotNull CBodyBuilder bodyBuilder,
                                            @NotNull LirVariable resultVar,
                                            @NotNull GodotOperator op,
                                            @NotNull LirVariable leftVar,
                                            @NotNull LirVariable rightVar,
                                            @NotNull GdType semanticResultType) {
        var helperFunctionName = resolver.renderBinaryEvaluatorHelperName(
                op,
                leftVar.type(),
                rightVar.type(),
                semanticResultType
        );
        // Same native-ABI adaptation as the unary route: e.g. `int in PackedInt32Array` keeps the
        // scalar left operand by value while the packed right operand passes its internal pointer.
        var binaryParamTypes = List.of(leftVar.type(), rightVar.type());
        if (PackedNativeAbiCallSupport.requiresPackedAdaptation(semanticResultType, binaryParamTypes)) {
            PackedNativeAbiCallSupport.emitCall(
                    bodyBuilder,
                    bodyBuilder.targetOfVar(resultVar),
                    helperFunctionName,
                    semanticResultType,
                    binaryParamTypes,
                    List.of(bodyBuilder.valueOfVar(leftVar), bodyBuilder.valueOfVar(rightVar))
            );
            return;
        }
        bodyBuilder.callAssign(
                bodyBuilder.targetOfVar(resultVar),
                helperFunctionName,
                semanticResultType,
                List.of(bodyBuilder.valueOfVar(leftVar), bodyBuilder.valueOfVar(rightVar))
        );
    }

    private void emitBinaryVariantEvaluate(@NotNull CBodyBuilder bodyBuilder,
                                           @NotNull LirVariable resultVar,
                                           @NotNull GodotOperator op,
                                           @NotNull LirVariable leftVar,
                                           @NotNull LirVariable rightVar) {
        var leftOperand = InsnGenSupport.materializeVariantOperand(bodyBuilder, leftVar, "op_left_variant");
        var rightOperand = InsnGenSupport.materializeVariantOperand(bodyBuilder, rightVar, "op_right_variant");

        var resultVariant = bodyBuilder.newTempVariable("op_eval_result", GdVariantType.VARIANT);
        bodyBuilder.declareUninitializedTempVar(resultVariant);
        var validFlag = bodyBuilder.newTempVariable("op_eval_valid", GdBoolType.BOOL, "false");
        bodyBuilder.declareTempVar(validFlag);
        var leftArgCode = InsnGenSupport.renderArgumentCode(bodyBuilder, leftOperand.variantValue(), "operator instruction");
        var rightArgCode = InsnGenSupport.renderArgumentCode(bodyBuilder, rightOperand.variantValue(), "operator instruction");
        bodyBuilder.appendLine(
                "godot_variant_evaluate(" +
                        resolver.resolveVariantOperatorEnumLiteral(op) +
                        ", " + leftArgCode +
                        ", " + rightArgCode +
                        ", &" + resultVariant.name() +
                        ", &" + validFlag.name() +
                        ");"
        );
        // Godot constructs the result before evaluation. Even an invalid operation can return an owned error String.
        resultVariant.setInitialized(true);
        bodyBuilder.appendLine("if (!" + validFlag.name() + ") {");
        bodyBuilder.appendLine(
                "GDCC_PRINT_RUNTIME_ERROR(\"godot_variant_evaluate failed for operator '" + op.name() +
                        "'\", __func__, __FILE__, __LINE__);"
        );
        emitVariantEvaluateFailureReturn(bodyBuilder, resultVariant, leftOperand, rightOperand);
        bodyBuilder.appendLine("}");
        restoreEvaluateTemps(resultVariant, leftOperand, rightOperand);

        if (resultVar.type() instanceof GdVariantType) {
            // Variant slot write must avoid "copy temp -> plain assignment -> destroy temp".
            // Use constructor call assignment directly so target owns the copied value safely.
            bodyBuilder.callAssign(
                    bodyBuilder.targetOfVar(resultVar),
                    "godot_new_Variant_with_Variant",
                    GdVariantType.VARIANT,
                    List.of(resultVariant)
            );
        } else {
            emitVariantUnpackTypeCheck(
                    bodyBuilder,
                    op,
                    resultVariant,
                    resultVar.type(),
                    leftOperand,
                    rightOperand
            );
            // Object unpack is BORROWED; destination slot retain must happen before Variant destroy.
            InsnGenSupport.unpackVariantAssign(
                    bodyBuilder,
                    bodyBuilder.targetOfVar(resultVar),
                    resultVar.type(),
                    resultVariant,
                    "variant_evaluate result target",
                    leftOperand.tempVar(), rightOperand.tempVar(), resultVariant
            );
        }

        bodyBuilder.destroyTempVar(resultVariant);
        if (rightOperand.tempVar() != null) {
            bodyBuilder.destroyTempVar(rightOperand.tempVar());
        }
        if (leftOperand.tempVar() != null) {
            bodyBuilder.destroyTempVar(leftOperand.tempVar());
        }
    }

    private void emitVariantUnpackTypeCheck(@NotNull CBodyBuilder bodyBuilder,
                                            @NotNull GodotOperator op,
                                            @NotNull CBodyBuilder.TempVar resultVariant,
                                            @NotNull GdType targetType,
                                            @NotNull InsnGenSupport.VariantOperand leftOperand,
                                            @NotNull InsnGenSupport.VariantOperand rightOperand) {
        var typeCheckExpr = renderVariantUnpackTypeCheckExpr(bodyBuilder, resultVariant, targetType);
        bodyBuilder.appendLine("if (!(" + typeCheckExpr + ")) {");
        // resultVariant is initialized here; destroy it with source temps before default-return.
        InsnGenSupport.emitRuntimeFailureReturn(
                bodyBuilder,
                "variant_evaluate type check failed for operator '" + op.name() +
                        "': expected " + targetType.getTypeName(),
                leftOperand.tempVar(),
                rightOperand.tempVar(),
                resultVariant
        );
        bodyBuilder.appendLine("}");
        restoreEvaluateTemps(resultVariant, leftOperand, rightOperand);
    }

    /// Emitting cleanup clears the builder's initialization flags, but the guard's
    /// fallthrough still owns the evaluated result and any packed operands.
    private static void restoreEvaluateTemps(@NotNull CBodyBuilder.TempVar resultVariant,
                                             @NotNull InsnGenSupport.VariantOperand leftOperand,
                                             @NotNull InsnGenSupport.VariantOperand rightOperand) {
        resultVariant.setInitialized(true);
        if (leftOperand.tempVar() != null) {
            leftOperand.tempVar().setInitialized(true);
        }
        if (rightOperand.tempVar() != null) {
            rightOperand.tempVar().setInitialized(true);
        }
    }

    private @NotNull String renderVariantUnpackTypeCheckExpr(@NotNull CBodyBuilder bodyBuilder,
                                                             @NotNull CBodyBuilder.TempVar resultVariant,
                                                             @NotNull GdType targetType) {
        if (targetType instanceof GdObjectType objectType) {
            return renderVariantObjectTypeCheckExpr(resultVariant, objectType);
        }
        var expectedTypeLiteral = resolver.resolveVariantTypeEnumLiteral(bodyBuilder, targetType);
        return "gdcc_check_variant_type_builtin(&" + resultVariant.name() + ", " + expectedTypeLiteral + ")";
    }

    private @NotNull String renderVariantObjectTypeCheckExpr(@NotNull CBodyBuilder.TempVar resultVariant,
                                                             @NotNull GdObjectType targetObjectType) {
        // Object targets keep using the registered canonical class name as the runtime identity surface.
        // exact match still passes, and subclass fallback stays enabled for both engine/native and GDCC
        // objects so Variant -> Object unpack remains aligned with ClassDB inheritance.
        var expectedClassLiteral = CBodyBuilder.renderStaticStringNameLiteral(targetObjectType.getTypeName());
        return "gdcc_check_variant_type_object(&" + resultVariant.name() + ", " +
                expectedClassLiteral + ", true)";
    }

    private void emitVariantEvaluateFailureReturn(@NotNull CBodyBuilder bodyBuilder,
                                                  @NotNull CBodyBuilder.TempVar resultVariant,
                                                  @NotNull InsnGenSupport.VariantOperand leftOperand,
                                                  @NotNull InsnGenSupport.VariantOperand rightOperand) {
        bodyBuilder.destroyTempVar(resultVariant);
        if (rightOperand.tempVar() != null) {
            bodyBuilder.destroyTempVar(rightOperand.tempVar());
        }
        if (leftOperand.tempVar() != null) {
            bodyBuilder.destroyTempVar(leftOperand.tempVar());
        }

        bodyBuilder.returnDefault();
    }

    private void emitPrimitiveComparison(@NotNull CBodyBuilder bodyBuilder,
                                         @NotNull LirVariable resultVar,
                                         @NotNull GodotOperator op,
                                         @NotNull LirVariable leftVar,
                                         @NotNull LirVariable rightVar) {
        var leftCode = bodyBuilder.valueOfVar(leftVar).generateCode();
        var rightCode = bodyBuilder.valueOfVar(rightVar).generateCode();
        var expression = switch (op) {
            case EQUAL -> leftCode + " == " + rightCode;
            case NOT_EQUAL -> leftCode + " != " + rightCode;
            case LESS -> leftCode + " < " + rightCode;
            case LESS_EQUAL -> leftCode + " <= " + rightCode;
            case GREATER -> leftCode + " > " + rightCode;
            case GREATER_EQUAL -> leftCode + " >= " + rightCode;
            default -> throw bodyBuilder.invalidInsn(
                    "Primitive comparison path only supports compare operators, but got '" + op.name() + "'");
        };
        bodyBuilder.assignExpr(bodyBuilder.targetOfVar(resultVar), "(" + expression + ")", GdBoolType.BOOL);
    }

    private void emitObjectComparison(@NotNull CBodyBuilder bodyBuilder,
                                      @NotNull LirVariable resultVar,
                                      @NotNull GodotOperator op,
                                      @NotNull LirVariable leftVar,
                                      @NotNull LirVariable rightVar) {
        if (op != GodotOperator.EQUAL && op != GodotOperator.NOT_EQUAL) {
            throw bodyBuilder.invalidInsn("Object comparison supports only == and !=");
        }

        // Compare equality-normalized raw Godot pointers as the equality key.
        // null∪freed fold to NULL; live sides materialize Godot raw without dead GDCC wrapper UAF.
        // Do not compare fat structs or instance_id as the equality key; do not recover ID from raw.
        if (!(leftVar.type() instanceof GdObjectType leftObjectType) ||
                !(rightVar.type() instanceof GdObjectType rightObjectType)) {
            throw bodyBuilder.invalidInsn("object comparison requires object operands");
        }
        var leftCode = bodyBuilder.valueOfVar(leftVar).generateCode();
        var rightCode = bodyBuilder.valueOfVar(rightVar).generateCode();
        var leftRaw = bodyBuilder.renderEqualityNormalizedRaw(leftCode, leftObjectType);
        var rightRaw = bodyBuilder.renderEqualityNormalizedRaw(rightCode, rightObjectType);
        var operator = op == GodotOperator.EQUAL ? " == " : " != ";
        bodyBuilder.assignExpr(
                bodyBuilder.targetOfVar(resultVar),
                "(" + leftRaw + operator + rightRaw + ")",
                GdBoolType.BOOL
        );
    }

    private void emitNilComparison(@NotNull CBodyBuilder bodyBuilder,
                                   @NotNull LirVariable resultVar,
                                   @NotNull GodotOperator op,
                                   @NotNull LirVariable leftVar,
                                   @NotNull LirVariable rightVar) {
        if (op != GodotOperator.EQUAL && op != GodotOperator.NOT_EQUAL) {
            throw bodyBuilder.invalidInsn("Nil comparison specialization supports only == and !=");
        }

        var leftIsNil = leftVar.type() instanceof GdNilType;
        var rightIsNil = rightVar.type() instanceof GdNilType;

        if (leftIsNil && rightIsNil) {
            var expression = Boolean.toString(op == GodotOperator.EQUAL);
            bodyBuilder.assignExpr(bodyBuilder.targetOfVar(resultVar), "(" + expression + ")", GdBoolType.BOOL);
            return;
        }

        var objectVar = leftIsNil ? rightVar : leftVar;
        if (!(objectVar.type() instanceof GdObjectType)) {
            var expression = Boolean.toString(op != GodotOperator.EQUAL);
            bodyBuilder.assignExpr(bodyBuilder.targetOfVar(resultVar), "(" + expression + ")", GdBoolType.BOOL);
            return;
        }

        // Object-vs-nil uses the same (raw, id) null/freed query as object_is_null.
        var objectCode = bodyBuilder.valueOfVar(objectVar).generateCode();
        var isNullExpr = bodyBuilder.renderObjectIsNullExpr(objectCode);
        var expression = op == GodotOperator.EQUAL
                ? "(" + isNullExpr + ")"
                : "(!" + isNullExpr + ")";
        bodyBuilder.assignExpr(bodyBuilder.targetOfVar(resultVar), expression, GdBoolType.BOOL);
    }

    private void throwUnimplementedPath(@NotNull CBodyBuilder bodyBuilder,
                                        @NotNull String insnName,
                                        @NotNull String opName,
                                        @NotNull String reason,
                                        @NotNull GdType leftType,
                                        GdType rightType) {
        Objects.requireNonNull(bodyBuilder);
        Objects.requireNonNull(insnName);
        Objects.requireNonNull(opName);
        Objects.requireNonNull(reason);
        Objects.requireNonNull(leftType);

        var rightTypeText = rightType == null ? "" : ", rightType='" + rightType.getTypeName() + "'";
        throw bodyBuilder.invalidInsn(
                "Operator path is not implemented for " + insnName + " operator '" + opName + "' " +
                        "(leftType='" + leftType.getTypeName() + "'" + rightTypeText + "): " + reason
        );
    }

    private void validateResultCompatibility(@NotNull CBodyBuilder bodyBuilder,
                                             @NotNull OperatorResolver.OperatorPath resolvedPath,
                                             @NotNull GdType semanticResultType,
                                             @NotNull LirVariable resultVar) {
        if (resolvedPath == OperatorResolver.OperatorPath.VARIANT_EVALUATE) {
            validateVariantEvaluateResultTarget(bodyBuilder, resultVar);
            return;
        }
        if (!bodyBuilder.classRegistry().checkAssignable(semanticResultType, resultVar.type())) {
            throw bodyBuilder.invalidInsn(
                    "Operator result type '" + semanticResultType.getTypeName() +
                            "' is not assignable to result variable '" + resultVar.id() +
                            "' of type '" + resultVar.type().getTypeName() + "'");
        }
    }

    private void validateVariantEvaluateResultTarget(@NotNull CBodyBuilder bodyBuilder,
                                                     @NotNull LirVariable resultVar) {
        if (resultVar.type() instanceof GdVoidType) {
            throw bodyBuilder.invalidInsn("variant_evaluate result variable cannot be void");
        }
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, resultVar, "operator result target");
        if (resultVar.type() instanceof GdVariantType) {
            return;
        }
        // Variant result is unpacked at runtime. Ensure target type is mappable to GDExtension enum first.
        resolver.resolveVariantTypeEnumLiteral(bodyBuilder, resultVar.type());
    }

    private @NotNull LirVariable resolveRequiredResultVariable(@NotNull CBodyBuilder bodyBuilder,
                                                               String resultId) {
        if (resultId == null || resultId.isBlank()) {
            throw bodyBuilder.invalidInsn("Operator instruction missing required result variable ID");
        }
        var resultVar = bodyBuilder.func().getVariableById(resultId);
        if (resultVar == null) {
            throw bodyBuilder.invalidInsn("Result variable ID '" + resultId + "' not found in function");
        }
        if (resultVar.ref()) {
            throw bodyBuilder.invalidInsn("Result variable ID '" + resultId + "' cannot be a reference");
        }
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, resultVar, "operator result target");
        return resultVar;
    }

    private @NotNull LirVariable resolveOperandVariable(@NotNull CBodyBuilder bodyBuilder,
                                                        @NotNull String variableId,
                                                        @NotNull String role) {
        var variable = bodyBuilder.func().getVariableById(variableId);
        if (variable == null) {
            throw bodyBuilder.invalidInsn("Operator " + role + " operand variable ID '" + variableId + "' not found in function");
        }
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, variable, "operator " + role + " operand");
        return variable;
    }

    private record PrimitiveFastPathGuardRule(@NotNull String invalidConditionExpr,
                                              @NotNull String reason) {
        private static final @NotNull PrimitiveFastPathGuardRule NOOP =
                new PrimitiveFastPathGuardRule("false", "no guard violation");

        private PrimitiveFastPathGuardRule {
            Objects.requireNonNull(invalidConditionExpr);
            Objects.requireNonNull(reason);
        }
    }
}
