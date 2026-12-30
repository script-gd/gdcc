package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.build.CBuildResult;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.CProjectBuilder;
import gd.script.gdcc.backend.c.build.CProjectInfo;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.ZigUtil;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.exception.InvalidInsnException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdTransform2DType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class COperatorInsnGenEngineTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    @Test
    @DisplayName("operator insns should run E1/E2/E4/E5/E6/E7 and string/vector/matrix in real engine")
    void operatorInsnsShouldRunCoreEngineScenariosInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/operator_engine_runtime");
        Files.createDirectories(tempDir);
        var operatorClass = newRuntimeOperatorEngineClass();
        var buildResult = buildProject(tempDir, "operator_engine_runtime", operatorClass);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(entrySource.contains("pow("), entrySource);
        assertTrue(entrySource.contains("pow_int("), entrySource);
        assertTrue(entrySource.contains("godot_variant_evaluate(GDEXTENSION_VARIANT_OP_ADD"), entrySource);
        assertTrue(entrySource.contains("godot_variant_evaluate(GDEXTENSION_VARIANT_OP_DIVIDE"), entrySource);
        assertTrue(entrySource.contains("gdcc_eval_binary_in_int_array_to_bool"), entrySource);
        assertTrue(entrySource.contains("GDEXTENSION_VARIANT_TYPE_INT"), entrySource);
        assertTrue(entrySource.contains("GDEXTENSION_VARIANT_TYPE_STRING"), entrySource);
        assertTrue(entrySource.contains("GDEXTENSION_VARIANT_TYPE_VECTOR2"), entrySource);
        assertTrue(entrySource.contains("godot_new_int_with_Variant"), entrySource);
        assertTrue(entrySource.contains("godot_new_String_with_Variant"), entrySource);
        assertTrue(entrySource.contains("godot_new_Vector2_with_Variant"), entrySource);
        assertFalse(entrySource.contains("gdcc_eval_binary_add_variant"), entrySource);

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "OperatorNode",
                        operatorClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(runtimeScript())
        ), TARGET);
        var metadata = Files.readString(runner.descriptorPath());
        assertTrue(metadata.lines().anyMatch(line -> line.equals("compatibility_minimum = \"" + TARGET.compatibilityMinimum + "\"")),
                () -> "Wrong compatibility minimum for " + TARGET.version + ":\n" + metadata);

        var runResult = runner.runWithCompleteOutput(GodotGdextensionTestRunner.defaultRunOptions(true));
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        for (var marker : List.of(
                "E1 power check passed.",
                "E2 object/nil compare check passed.",
                "E4 IN original-order check passed.",
                "E5 variant mixed check passed.",
                "E5 variant string->variant check passed.",
                "E5 variant->bool unpack check passed.",
                "E5 variant->concrete unpack check passed.",
                "E6 runtime fail-path check passed.",
                "Variant unpack lifetime check passed.",
                "Variant error lifetime check passed.",
                "E7 lifecycle stress check passed.",
                "string concat check passed.",
                "string compare check passed.",
                "vector add check passed.",
                "matrix multiply check passed."
        )) {
            assertTrue(combinedOutput.contains(marker), "Missing marker '" + marker + "'.\nOutput:\n" + combinedOutput);
        }
        var expectedFailure = "godot_variant_evaluate failed for operator 'DIVIDE'";
        var expectedUnpackError = "variant_evaluate type check failed for operator 'ADD': expected int";
        assertEquals(1, combinedOutput.lines().filter(line -> line.contains(expectedFailure)).count(), combinedOutput);
        var failures = combinedOutput.lines().filter(line -> line.contains("check failed")).toList();
        assertEquals(1, failures.size(), combinedOutput);
        assertTrue(failures.getFirst().contains(expectedUnpackError), combinedOutput);
        assertFalse(combinedOutput.contains("ObjectDB"), combinedOutput);
    }

    @Test
    @DisplayName("E3 should fail-fast when original-order metadata is missing")
    void shouldFailFastWhenOriginalOrderMetadataIsMissing() throws IOException {
        var tempDir = Path.of("tmp/test/operator_engine_e3");
        Files.createDirectories(tempDir);

        var operatorClass = newCompileFailClass(
                "GDOperatorEngineE3Node",
                "string_gt_int",
                GdBoolType.BOOL,
                "left",
                GdStringType.STRING,
                "right",
                GdIntType.INT,
                GodotOperator.GREATER
        );
        var ex = assertThrows(
                RuntimeException.class,
                () -> buildProjectWithCompileGuard(tempDir, "operator_engine_e3", operatorClass)
        );
        var invalidInsn = extractInvalidInsnCause(ex);
        assertInstanceOf(InvalidInsnException.class, invalidInsn);
        assertTrue(
                invalidInsn.getMessage().contains("Binary operator metadata is missing for signature (String, GREATER, int)"),
                invalidInsn.getMessage()
        );
    }

    @Test
    @DisplayName("E4 reverse IN should fail-fast and not use swapped metadata")
    void reverseInShouldFailFastWithoutSwapFallback() throws IOException {
        var tempDir = Path.of("tmp/test/operator_engine_e4");
        Files.createDirectories(tempDir);

        var operatorClass = newCompileFailClass(
                "GDOperatorEngineE4Node",
                "array_in_int",
                GdBoolType.BOOL,
                "left",
                new GdArrayType(GdVariantType.VARIANT),
                "right",
                GdIntType.INT,
                GodotOperator.IN
        );
        var ex = assertThrows(
                RuntimeException.class,
                () -> buildProjectWithCompileGuard(tempDir, "operator_engine_e4", operatorClass)
        );
        var invalidInsn = extractInvalidInsnCause(ex);
        assertInstanceOf(InvalidInsnException.class, invalidInsn);
        assertTrue(
                invalidInsn.getMessage().contains("Binary operator metadata is missing for signature (Array, IN, int)"),
                invalidInsn.getMessage()
        );
    }

    @Test
    @DisplayName("variant_evaluate should compile non-Variant result and emit runtime unpack type check")
    void variantEvaluateShouldCompileNonVariantResultWithRuntimeUnpackCheck() throws IOException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/operator_engine_variant_type_guard");
        Files.createDirectories(tempDir);

        var operatorClass = newVariantToBoolClass();
        var buildResult = buildProject(tempDir, "operator_engine_variant_type_guard", operatorClass);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(entrySource.contains("godot_variant_evaluate(GDEXTENSION_VARIANT_OP_EQUAL"), entrySource);
        assertTrue(entrySource.contains("gdcc_check_variant_type_builtin"), entrySource);
        assertTrue(entrySource.contains("GDEXTENSION_VARIANT_TYPE_BOOL"), entrySource);
        assertTrue(entrySource.contains("godot_new_bool_with_Variant"), entrySource);
    }

    private static boolean isZigMissing() {
        return ZigUtil.findZig() == null;
    }

    private static @NotNull CBuildResult buildProject(@NotNull Path tempDir,
                                                      @NotNull String projectName,
                                                      @NotNull LirClassDef operatorClass) throws IOException {
        var projectInfo = new CProjectInfo(
                projectName,
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var module = new LirModule(projectName + "_module", List.of(operatorClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        return builder.buildProject(projectInfo, codegen);
    }

    private static void buildProjectWithCompileGuard(@NotNull Path tempDir,
                                                     @NotNull String projectName,
                                                     @NotNull LirClassDef operatorClass) throws IOException {
        var projectInfo = new CProjectInfo(
                projectName,
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder((_, _, _, _, _, _) -> {
            throw new AssertionError("Compiler should not be invoked for codegen fail-fast scenario");
        });
        builder.initProject(projectInfo);

        var module = new LirModule(projectName + "_module", List.of(operatorClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        builder.buildProject(projectInfo, codegen);
    }

    private static @NotNull LirClassDef newRuntimeOperatorEngineClass() {
        var clazz = new LirClassDef("GDOperatorEngineNode", "Node");
        clazz.setSourceFile("operator_engine.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newBinaryMethod(
                "pow_float_int",
                GdFloatType.FLOAT,
                selfType,
                "left",
                GdFloatType.FLOAT,
                "right",
                GdIntType.INT,
                GodotOperator.POWER
        ));
        clazz.addFunction(newBinaryMethod(
                "pow_int_int",
                GdIntType.INT,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                GdIntType.INT,
                GodotOperator.POWER
        ));
        clazz.addFunction(newBinaryMethod(
                "obj_eq",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdObjectType.OBJECT,
                "right",
                GdObjectType.OBJECT,
                GodotOperator.EQUAL
        ));
        clazz.addFunction(newObjectNullCompareMethod("obj_eq_local_null", selfType, GodotOperator.EQUAL));
        clazz.addFunction(newObjectParamVsLocalNullMethod("obj_eq_param_with_local_null", selfType, GodotOperator.EQUAL));
        clazz.addFunction(newBinaryMethod(
                "obj_ne",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdObjectType.OBJECT,
                "right",
                GdObjectType.OBJECT,
                GodotOperator.NOT_EQUAL
        ));
        clazz.addFunction(newNilToNilMethod("nil_eq_nil", selfType, GodotOperator.EQUAL));
        clazz.addFunction(newNilToNilMethod("nil_ne_nil", selfType, GodotOperator.NOT_EQUAL));
        clazz.addFunction(newNilVsLocalObjectNullMethod("nil_eq_local_obj_null", selfType, GodotOperator.EQUAL));
        clazz.addFunction(newNilLocalCompareMethod(
                "nil_eq_obj",
                selfType,
                "right",
                GdObjectType.OBJECT,
                GodotOperator.EQUAL
        ));
        clazz.addFunction(newNilLocalCompareMethod(
                "nil_eq_int",
                selfType,
                "right",
                GdIntType.INT,
                GodotOperator.EQUAL
        ));
        clazz.addFunction(newBinaryMethod(
                "contains_int_in_array",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                new GdArrayType(GdVariantType.VARIANT),
                GodotOperator.IN
        ));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_add_to_variant",
                GdVariantType.VARIANT,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                GdIntType.INT,
                GodotOperator.ADD,
                false
        ));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_equal_to_bool",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                GdIntType.INT,
                GodotOperator.EQUAL,
                true
        ));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_add_to_int",
                GdIntType.INT,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                GdIntType.INT,
                GodotOperator.ADD,
                false
        ));
        // The same successful evaluation can either pass or fail the result slot's type check.
        var arrayType = new GdArrayType(GdVariantType.VARIANT);
        clazz.addFunction(newBinaryMethod("add_array", arrayType, selfType,
                "left", GdVariantType.VARIANT, "right", arrayType, GodotOperator.ADD));
        clazz.addFunction(newBinaryMethod("add_array_to_int", GdIntType.INT, selfType,
                "left", GdVariantType.VARIANT, "right", arrayType, GodotOperator.ADD));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_concat_to_string_unpack",
                GdStringType.STRING,
                selfType,
                "left",
                GdStringType.STRING,
                "right",
                GdStringType.STRING,
                GodotOperator.ADD,
                false
        ));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_add_vec2_to_vec2",
                GdFloatVectorType.VECTOR2,
                selfType,
                "left",
                GdFloatVectorType.VECTOR2,
                "right",
                GdFloatVectorType.VECTOR2,
                GodotOperator.ADD,
                false
        ));
        clazz.addFunction(newBinaryMethod("variant_divide_to_variant", GdVariantType.VARIANT, selfType,
                "left", GdVariantType.VARIANT, "right", GdVariantType.VARIANT, GodotOperator.DIVIDE));
        clazz.addFunction(newBinaryMethod("variant_modulo", GdVariantType.VARIANT, selfType,
                "left", GdVariantType.VARIANT, "right", GdVariantType.VARIANT, GodotOperator.MODULE));
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_concat_to_variant",
                GdVariantType.VARIANT,
                selfType,
                "left",
                GdStringType.STRING,
                "right",
                GdStringType.STRING,
                GodotOperator.ADD,
                true
        ));
        clazz.addFunction(newBinaryMethod(
                "concat_text",
                GdStringType.STRING,
                selfType,
                "left",
                GdStringType.STRING,
                "right",
                GdStringType.STRING,
                GodotOperator.ADD
        ));
        clazz.addFunction(newBinaryMethod(
                "equals_text",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdStringType.STRING,
                "right",
                GdStringType.STRING,
                GodotOperator.EQUAL
        ));
        clazz.addFunction(newBinaryMethod(
                "add_vec2",
                GdFloatVectorType.VECTOR2,
                selfType,
                "left",
                GdFloatVectorType.VECTOR2,
                "right",
                GdFloatVectorType.VECTOR2,
                GodotOperator.ADD
        ));
        clazz.addFunction(newBinaryMethod(
                "mul_transform2d",
                GdTransform2DType.TRANSFORM2D,
                selfType,
                "left",
                GdTransform2DType.TRANSFORM2D,
                "right",
                GdTransform2DType.TRANSFORM2D,
                GodotOperator.MULTIPLY
        ));
        return clazz;
    }

    private static @NotNull LirClassDef newCompileFailClass(@NotNull String className,
                                                            @NotNull String methodName,
                                                            @NotNull GdType returnType,
                                                            @NotNull String leftName,
                                                            @NotNull GdType leftType,
                                                            @NotNull String rightName,
                                                            @NotNull GdType rightType,
                                                            @NotNull GodotOperator operator) {
        var clazz = new LirClassDef(className, "Node");
        clazz.setSourceFile("operator_engine_fail.gd");
        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newBinaryMethod(
                methodName,
                returnType,
                selfType,
                leftName,
                leftType,
                rightName,
                rightType,
                operator
        ));
        return clazz;
    }

    private static @NotNull LirClassDef newVariantToBoolClass() {
        var clazz = new LirClassDef("GDOperatorEngineVariantTypeGuardNode", "Node");
        clazz.setSourceFile("operator_engine_variant_type_guard.gd");
        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newPackedVariantBinaryMethod(
                "variant_equal_to_bool",
                GdBoolType.BOOL,
                selfType,
                "left",
                GdIntType.INT,
                "right",
                GdIntType.INT,
                GodotOperator.EQUAL,
                true
        ));
        return clazz;
    }

    private static @NotNull LirFunctionDef newBinaryMethod(@NotNull String name,
                                                           @NotNull GdType returnType,
                                                           @NotNull GdObjectType selfType,
                                                           @NotNull String leftName,
                                                           @NotNull GdType leftType,
                                                           @NotNull String rightName,
                                                           @NotNull GdType rightType,
                                                           @NotNull GodotOperator operator) {
        var func = newMethod(name, returnType, selfType);
        func.addParameter(new LirParameterDef(leftName, leftType, null, func));
        func.addParameter(new LirParameterDef(rightName, rightType, null, func));
        func.createAndAddVariable("result", returnType);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, leftName, rightName));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newNilToNilMethod(@NotNull String name,
                                                             @NotNull GdObjectType selfType,
                                                             @NotNull GodotOperator operator) {
        var func = newMethod(name, GdBoolType.BOOL, selfType);
        func.createAndAddVariable("left_nil", GdNilType.NIL);
        func.createAndAddVariable("right_nil", GdNilType.NIL);
        func.createAndAddVariable("result", GdBoolType.BOOL);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "left_nil", "right_nil"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newNilLocalCompareMethod(@NotNull String name,
                                                                    @NotNull GdObjectType selfType,
                                                                    @NotNull String rightName,
                                                                    @NotNull GdType rightType,
                                                                    @NotNull GodotOperator operator) {
        var func = newMethod(name, GdBoolType.BOOL, selfType);
        func.addParameter(new LirParameterDef(rightName, rightType, null, func));
        func.createAndAddVariable("left_nil", GdNilType.NIL);
        func.createAndAddVariable("result", GdBoolType.BOOL);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "left_nil", rightName));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newNilVsLocalObjectNullMethod(@NotNull String name,
                                                                         @NotNull GdObjectType selfType,
                                                                         @NotNull GodotOperator operator) {
        var func = newMethod(name, GdBoolType.BOOL, selfType);
        func.createAndAddVariable("left_nil", GdNilType.NIL);
        func.createAndAddVariable("right_obj", GdObjectType.OBJECT);
        func.createAndAddVariable("result", GdBoolType.BOOL);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "left_nil", "right_obj"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newObjectNullCompareMethod(@NotNull String name,
                                                                      @NotNull GdObjectType selfType,
                                                                      @NotNull GodotOperator operator) {
        var func = newMethod(name, GdBoolType.BOOL, selfType);
        func.createAndAddVariable("left_obj", GdObjectType.OBJECT);
        func.createAndAddVariable("right_obj", GdObjectType.OBJECT);
        func.createAndAddVariable("result", GdBoolType.BOOL);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "left_obj", "right_obj"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newObjectParamVsLocalNullMethod(@NotNull String name,
                                                                           @NotNull GdObjectType selfType,
                                                                           @NotNull GodotOperator operator) {
        var func = newMethod(name, GdBoolType.BOOL, selfType);
        func.addParameter(new LirParameterDef("obj", GdObjectType.OBJECT, null, func));
        func.createAndAddVariable("null_obj", GdObjectType.OBJECT);
        func.createAndAddVariable("result", GdBoolType.BOOL);
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "null_obj", "obj"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newPackedVariantBinaryMethod(@NotNull String name,
                                                                        @NotNull GdType returnType,
                                                                        @NotNull GdObjectType selfType,
                                                                        @NotNull String leftName,
                                                                        @NotNull GdType leftType,
                                                                        @NotNull String rightName,
                                                                        @NotNull GdType rightType,
                                                                        @NotNull GodotOperator operator,
                                                                        boolean packRight) {
        var func = newMethod(name, returnType, selfType);
        func.addParameter(new LirParameterDef(leftName, leftType, null, func));
        func.addParameter(new LirParameterDef(rightName, rightType, null, func));
        var rightOperandId = rightName;
        func.createAndAddVariable("left_variant", GdVariantType.VARIANT);
        if (packRight) {
            func.createAndAddVariable("right_variant", GdVariantType.VARIANT);
            rightOperandId = "right_variant";
        }
        func.createAndAddVariable("result", returnType);

        entry(func).appendInstruction(PackVariantInsn.lir("left_variant", leftName));
        if (packRight) {
            entry(func).appendInstruction(PackVariantInsn.lir("right_variant", rightName));
        }
        entry(func).appendInstruction(BinaryOpInsn.lir("result", operator, "left_variant", rightOperandId));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static @NotNull LirFunctionDef newMethod(@NotNull String name,
                                                     @NotNull GdType returnType,
                                                     @NotNull GdObjectType selfType) {
        var func = new LirFunctionDef(name);
        func.setReturnType(returnType);
        func.addParameter(new LirParameterDef("self", selfType, null, func));
        func.addBasicBlock(new LirBasicBlock("entry"));
        func.setEntryBlockId("entry");
        return func;
    }

    private static @NotNull LirBasicBlock entry(@NotNull LirFunctionDef functionDef) {
        return Objects.requireNonNull(functionDef.getBasicBlock("entry"));
    }

    private static @NotNull InvalidInsnException extractInvalidInsnCause(@NotNull Throwable throwable) {
        for (var current = throwable; current != null; current = current.getCause()) {
            if (current instanceof InvalidInsnException invalidInsn) {
                return invalidInsn;
            }
        }
        throw new AssertionError("InvalidInsnException cause not found", throwable);
    }

    private static @NotNull String runtimeScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "OperatorNode"
                const EPSILON = 0.0001
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    _check_e1_power(target)
                    _check_e2_object_nil_compare(target)
                    _check_e4_in_original_order(target)
                    _check_e5_variant_mixed(target)
                    _check_e5_variant_string_to_variant(target)
                    _check_e5_variant_to_bool_unpack(target)
                    _check_e5_variant_to_concrete_unpack(target)
                    _check_e6_runtime_fail_path(target)
                    _check_unpack_lifetime(target)
                    _check_error_lifetime(target)
                    _check_e7_lifecycle_stress(target)
                    _check_string_ops(target)
                    _check_vector_ops(target)
                    _check_matrix_ops(target)
                
                func _check_e1_power(target: Node) -> void:
                    var float_result = float(target.call("pow_float_int", 2.5, 3))
                    var int_result = int(target.call("pow_int_int", 3, 4))
                    var int_negative_exp_result = int(target.call("pow_int_int", 2, -3))
                    if _scalar_close(float_result, 15.625) and int_result == 81 and int_negative_exp_result == 0:
                        print("E1 power check passed.")
                    else:
                        push_error("E1 power check failed.")
                
                func _check_e2_object_nil_compare(target: Node) -> void:
                    var a = Node.new()
                    var b = Node.new()
                    var cond = true
                    cond = cond and bool(target.call("obj_eq_local_null"))
                    cond = cond and not bool(target.call("obj_eq_param_with_local_null", a))
                    cond = cond and bool(target.call("obj_eq", a, a))
                    cond = cond and bool(target.call("obj_ne", a, b))
                    cond = cond and bool(target.call("nil_eq_nil"))
                    cond = cond and not bool(target.call("nil_ne_nil"))
                    cond = cond and bool(target.call("nil_eq_local_obj_null"))
                    cond = cond and not bool(target.call("nil_eq_obj", a))
                    cond = cond and not bool(target.call("nil_eq_int", 42))
                    a.free()
                    b.free()
                    if cond:
                        print("E2 object/nil compare check passed.")
                    else:
                        push_error("E2 object/nil compare check failed.")
                
                func _check_e4_in_original_order(target: Node) -> void:
                    var arr = [1, 2, 3]
                    var in_true = bool(target.call("contains_int_in_array", 2, arr))
                    var in_false = bool(target.call("contains_int_in_array", 9, arr))
                    if in_true and not in_false:
                        print("E4 IN original-order check passed.")
                    else:
                        push_error("E4 IN original-order check failed.")
                
                func _check_e5_variant_mixed(target: Node) -> void:
                    var result_variant = target.call("variant_add_to_variant", 2, 3)
                    if int(result_variant) == 5:
                        print("E5 variant mixed check passed.")
                    else:
                        push_error("E5 variant mixed check failed.")
                
                func _check_e5_variant_string_to_variant(target: Node) -> void:
                    var result_variant = target.call("variant_concat_to_variant", "a", "b")
                    if typeof(result_variant) == TYPE_STRING and str(result_variant) == "ab":
                        print("E5 variant string->variant check passed.")
                    else:
                        push_error("E5 variant string->variant check failed.")
                
                func _check_e5_variant_to_bool_unpack(target: Node) -> void:
                    var equal_true = bool(target.call("variant_equal_to_bool", 7, 7))
                    var equal_false = bool(target.call("variant_equal_to_bool", 7, 9))
                    if equal_true and not equal_false:
                        print("E5 variant->bool unpack check passed.")
                    else:
                        push_error("E5 variant->bool unpack check failed.")
                
                func _check_e5_variant_to_concrete_unpack(target: Node) -> void:
                    var int_result = int(target.call("variant_add_to_int", 2, 3))
                    var string_result = str(target.call("variant_concat_to_string_unpack", "a", "b"))
                    var vec_result = target.call("variant_add_vec2_to_vec2", Vector2(1.0, 2.0), Vector2(3.0, 4.0))
                    var ok = int_result == 5
                    ok = ok and string_result == "ab"
                    ok = ok and typeof(vec_result) == TYPE_VECTOR2 and _vec2_close(vec_result, Vector2(4.0, 6.0))
                    if ok:
                        print("E5 variant->concrete unpack check passed.")
                    else:
                        push_error("E5 variant->concrete unpack check failed.")
                
                func _check_e6_runtime_fail_path(target: Node) -> void:
                    var fallback_value = target.call("variant_divide_to_variant", "a", "b")
                    if fallback_value == null:
                        print("E6 runtime fail-path check passed.")
                    else:
                        push_error("E6 runtime fail-path check failed.")
                
                func _check_unpack_lifetime(target: Node) -> void:
                    var item := RefCounted.new()
                    var before := item.get_reference_count()
                    var matched := _check_array_result(target, item, false)
                    var after_success := item.get_reference_count()
                    var rejected := _check_array_result(target, item, true)
                    if matched and rejected and after_success == before and item.get_reference_count() == before:
                        print("Variant unpack lifetime check passed.")
                    else:
                        push_error("Variant unpack lifetime check failed.")

                # Drop both caller-side arrays before reading the element's reference count.
                func _check_array_result(target: Node, item: RefCounted, reject: bool) -> bool:
                    if reject:
                        return target.call("add_array_to_int", [], [item]) == 0
                    return target.call("add_array", [], [item]) == [item]

                func _check_error_lifetime(target: Node) -> void:
                    if OS.get_static_memory_usage() <= 0:
                        push_error("Static memory accounting unavailable.")
                        return
                    # Exclude error logging and warm both paths before measuring live engine allocations.
                    var report_errors := Engine.print_error_messages
                    Engine.print_error_messages = false
                    var valid := _evaluate(target, 2, [1, 2])
                    var rejected := _evaluate(target, 0, [1])
                    var growth := []
                    for round_index in 4:
                        var control := _batch_growth(target, 2, [1, 2])
                        var failed := _batch_growth(target, 0, [1])
                        if round_index > 0:
                            growth.append(control)
                            growth.append(failed)
                    Engine.print_error_messages = report_errors
                    print("Variant memory deltas (success, failure): ", growth)
                    if valid == [5, 0, "1:2"] and rejected == [null, null, null] and growth.max() <= 0:
                        print("Variant error lifetime check passed.")
                    else:
                        push_error("Variant error lifetime check failed: %s, %s" % [valid, rejected])

                func _batch_growth(target: Node, divisor: int, args: Array) -> int:
                    var start := OS.get_static_memory_usage()
                    for _i in 32:
                        _evaluate(target, divisor, args)
                    return OS.get_static_memory_usage() - start

                func _evaluate(target: Node, divisor: int, args: Array) -> Array:
                    return [target.call("variant_divide_to_variant", 10, divisor),
                            target.call("variant_modulo", 10, divisor),
                            target.call("variant_modulo", "%s:%s", args)]

                func _check_e7_lifecycle_stress(target: Node) -> void:
                    var ok = true
                    for _i in range(2000):
                        var s = str(target.call("variant_concat_to_variant", "a", "b"))
                        if s != "ab":
                            ok = false
                            break
                    if ok:
                        print("E7 lifecycle stress check passed.")
                    else:
                        push_error("E7 lifecycle stress check failed.")
                
                func _check_string_ops(target: Node) -> void:
                    var concat_result = str(target.call("concat_text", "Hello, ", "GDCC"))
                    var equal_true = bool(target.call("equals_text", "abc", "abc"))
                    var equal_false = bool(target.call("equals_text", "abc", "xyz"))
                    if concat_result == "Hello, GDCC":
                        print("string concat check passed.")
                    else:
                        push_error("string concat check failed.")
                    if equal_true and not equal_false:
                        print("string compare check passed.")
                    else:
                        push_error("string compare check failed.")
                
                func _check_vector_ops(target: Node) -> void:
                    var vec_a = Vector2(1.5, -2.0)
                    var vec_b = Vector2(0.5, 3.0)
                    var vec_result = target.call("add_vec2", vec_a, vec_b)
                    if typeof(vec_result) == TYPE_VECTOR2 and _vec2_close(vec_result, vec_a + vec_b):
                        print("vector add check passed.")
                    else:
                        push_error("vector add check failed.")
                
                func _check_matrix_ops(target: Node) -> void:
                    var left_t = Transform2D(Vector2(1.0, 0.0), Vector2(0.0, 1.0), Vector2(2.0, 3.0))
                    var right_t = Transform2D(Vector2(0.0, -1.0), Vector2(1.0, 0.0), Vector2(4.0, -2.0))
                    var matrix_result = target.call("mul_transform2d", left_t, right_t)
                    var expected_t = left_t * right_t
                    if typeof(matrix_result) == TYPE_TRANSFORM2D and _transform2d_close(matrix_result, expected_t):
                        print("matrix multiply check passed.")
                    else:
                        push_error("matrix multiply check failed.")
                
                func _scalar_close(a: float, b: float) -> bool:
                    return absf(a - b) <= EPSILON
                
                func _vec2_close(a: Vector2, b: Vector2) -> bool:
                    return _scalar_close(a.x, b.x) and _scalar_close(a.y, b.y)
                
                func _transform2d_close(a: Transform2D, b: Transform2D) -> bool:
                    return _vec2_close(a.x, b.x) and _vec2_close(a.y, b.y) and _vec2_close(a.origin, b.origin)
                """;
    }
}
