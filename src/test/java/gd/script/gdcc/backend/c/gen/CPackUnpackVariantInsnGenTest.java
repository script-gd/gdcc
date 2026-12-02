package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.exception.InvalidInsnException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.TypeInstruction;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdccCoroStateType;
import gd.script.gdcc.type.GdccForRangeIterType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CPackUnpackVariantInsnGenTest {
    @Test
    @DisplayName("pack_variant of Packed*Array is an identity-sharing Variant holder copy")
    void packPackedArraySharesIdentityThroughVariantHolderCopy() {
        // pack never crosses the struct boundary; the Variant copy shares the underlying array
        // (three-way sharing).
        var body = generatePackedBody(true);
        assertTrue(body.contains("$variant = godot_new_Variant_with_Variant(&$packed);"), body);
        assertFalse(body.contains("godot_new_Variant_with_PackedInt32Array"), body);
    }

    @Test
    @DisplayName("unpack_variant to Packed*Array emits exact-kind share / Array conversion / error branches")
    void unpackPackedArrayEmitsCheckedShareAndArrayConversion() {
        // Unpack contract: exact-kind payload shares identity; Array payload converts
        // through whitelist (d) `new_from_array` (independent array, interpreter-anchored);
        // anything else is a runtime type error. No struct unpack helper may appear.
        var body = generatePackedBody(false);
        assertTrue(body.contains(
                "if (gdcc_packed_ref_is(&$variant, GDEXTENSION_VARIANT_TYPE_PACKED_INT32_ARRAY)) {"), body);
        // Carrier-first overwrite: the identity-sharing copy is materialized BEFORE the old slot
        // is destroyed, so the branch stays correct even under source/target aliasing.
        assertTrue(body.contains(" = godot_new_Variant_with_Variant(&$variant);"), body);
        var copyIndex = body.indexOf("godot_new_Variant_with_Variant(&$variant)");
        var destroyIndex = body.indexOf("godot_Variant_destroy(&$packed);");
        assertTrue(copyIndex >= 0 && destroyIndex >= 0 && copyIndex < destroyIndex,
                "holder copy must be produced before the old slot is destroyed:\n" + body);
        assertTrue(body.contains("godot_variant_get_type(&$variant) == GDEXTENSION_VARIANT_TYPE_ARRAY"), body);
        assertTrue(body.contains("gdcc_packed_int32_array_new_from_array(&"), body);
        assertTrue(body.contains("GDCC_PRINT_RUNTIME_ERROR"), body);
        assertFalse(body.contains("godot_new_PackedInt32Array_with_Variant"), body);
    }

    /// Builds `entry` with one PackVariantInsn (packed -> variant) or UnpackVariantInsn
    /// (variant -> packed) between a PackedInt32Array local and a Variant local.
    private @org.jetbrains.annotations.NotNull String generatePackedBody(boolean packDirection) {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef(packDirection ? "pack_packed" : "unpack_packed");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("packed", gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(packDirection
                ? PackVariantInsn.lir("variant", "packed")
                : UnpackVariantInsn.lir("packed", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));
        return codegen.generateFuncBody(workerClass, func);
    }

    @Test
    @DisplayName("unpack_variant to String should use assignment semantics")
    void unpackVariantToStringShouldUseAssignmentSemantics() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_string");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdStringType.STRING);
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("godot_String_destroy(&$result);"));
        assertTrue(body.contains("$result = godot_new_String_with_Variant(&$variant);"));
    }

    @Test
    @DisplayName("unpack_variant to int should use numeric Variant helper")
    void unpackVariantToIntShouldUseNumericVariantHelper() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_int");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdIntType.INT);
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("$result = godot_new_int_with_Variant(&$variant);"));
    }

    @Test
    @DisplayName("unpack_variant to RefCounted object should release and consume owned return")
    void unpackVariantToRefCountedObjectShouldReleaseAndConsumeOwnedReturn() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_object");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", new GdObjectType("RefCounted"));
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var api = new ExtensionAPI(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(new ExtensionGdClass("RefCounted", true, true, "Object", "core", List.of(), List.of(), List.of(), List.of(), List.of())),
                List.of(),
                List.of()
        );
        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, api, List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("__gdcc_tmp_old_obj_"), "Should capture old object into temp before overwriting");
        assertTrue(body.contains("= $result;"), "Captured old temp should be initialized from result slot");
        assertTrue(body.contains("$result = gdcc_RefCounted_fat_ptr_from_variant(&$variant);"), body);
        assertFalse(body.contains("own_object($result)"), "OWNED return should not be owned again");
        assertTrue(
                body.contains("release_object(gdcc_RefCounted_fat_ptr_live_object(__gdcc_tmp_old_obj_")
                        || body.contains("release_object(__gdcc_tmp_old_obj_"),
                "Should release captured old value:\n" + body
        );

        var captureIndex = body.indexOf("= $result;");
        var assignIndex = body.indexOf("$result = gdcc_RefCounted_fat_ptr_from_variant(&$variant);");
        var releaseOldIndex = body.indexOf("release_object(");
        assertTrue(captureIndex < assignIndex, "Capture should happen before assignment");
        assertTrue(assignIndex < releaseOldIndex, "Assignment should happen before release of old value");
    }

    @Test
    @DisplayName("unpack_variant to typed Array should use normalized Array symbol without generic suffix")
    void unpackVariantToTypedArrayShouldUseNormalizedArraySymbol() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_typed_array");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", new GdArrayType(GdStringNameType.STRING_NAME));
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("$result = godot_new_Array_with_Variant(&$variant);"));
        assertFalse(body.contains("godot_new_Array["));
    }

    @Test
    @DisplayName("pack_variant from GDCC object should use gdcc object pack path")
    void packVariantFromGdccObjectShouldUseObjectPackPath() {
        var targetClass = new LirClassDef("TargetClass", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("pack_object");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdVariantType.VARIANT);
        func.createAndAddVariable("value", new GdObjectType("TargetClass"));

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(PackVariantInsn.lir("result", "value"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass, targetClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass, targetClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("godot_Variant_destroy(&$result);"));
        assertTrue(body.contains("$result = gdcc_TargetClass_fat_ptr_to_variant($value);"), body);
        assertFalse(body.contains("godot_new_Variant_with_Object("));
    }

    @Test
    @DisplayName("pack_variant from typed Array should use normalized Array symbol without generic suffix")
    void packVariantFromTypedArrayShouldUseNormalizedArraySymbol() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("pack_typed_array");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdVariantType.VARIANT);
        func.createAndAddVariable("value", new GdArrayType(GdStringNameType.STRING_NAME));

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(PackVariantInsn.lir("result", "value"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("$result = godot_new_Variant_with_Array(&$value);"));
        assertFalse(body.contains("godot_new_Variant_with_Array["));
    }

    @Test
    @DisplayName("unpack_variant to typed Dictionary should use normalized Dictionary symbol without generic suffix")
    void unpackVariantToTypedDictionaryShouldUseNormalizedDictionarySymbol() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_typed_dictionary");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", new GdDictionaryType(GdStringNameType.STRING_NAME, GdVariantType.VARIANT));
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var body = codegen.generateFuncBody(workerClass, func);
        assertTrue(body.contains("$result = godot_new_Dictionary_with_Variant(&$variant);"));
        assertFalse(body.contains("godot_new_Dictionary["));
    }

    @Test
    @DisplayName("pack_variant without a result should report the missing result slot")
    void packVariantShouldRejectMissingResult() {
        var ex = assertInvalidVariantResult(PackVariantInsn.lir(null, "value"));
        assertTrue(ex.getMessage().contains("Instruction does not have a result variable ID"), ex.getMessage());
    }

    @Test
    @DisplayName("unpack_variant should report an unknown result before an unknown source")
    void unpackVariantShouldRejectUnknownResultBeforeSource() {
        var ex = assertInvalidVariantResult(UnpackVariantInsn.lir("unknown_result", "unknown_variant"));
        assertTrue(ex.getMessage().contains("Result variable ID 'unknown_result' not found in function"), ex.getMessage());
    }

    private InvalidInsnException assertInvalidVariantResult(TypeInstruction<Phase.Lir> instruction) {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("invalid_variant_result");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("value", GdIntType.INT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(instruction);
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));
        return assertThrows(InvalidInsnException.class, () -> codegen.generateFuncBody(workerClass, func));
    }

    @Test
    @DisplayName("pack_variant should reject compiler-only source")
    void packVariantShouldRejectCompilerOnlySource() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("pack_compiler_only");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdVariantType.VARIANT);
        func.createAndAddVariable("value", GdccForRangeIterType.FOR_RANGE_ITER);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(PackVariantInsn.lir("result", "value"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var ex = assertThrows(InvalidInsnException.class, () -> codegen.generateFuncBody(workerClass, func));
        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("compiler-only type leaked into Variant pack source variable 'value'"), ex.getMessage());
    }

    @Test
    @DisplayName("unpack_variant should reject compiler-only target")
    void unpackVariantShouldRejectCompilerOnlyTarget() {
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_compiler_only");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdccForRangeIterType.FOR_RANGE_ITER);
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("result", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var ex = assertThrows(InvalidInsnException.class, () -> codegen.generateFuncBody(workerClass, func));
        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("compiler-only type leaked into Variant unpack target: GdccForRangeIter"), ex.getMessage());
    }

    @Test
    @DisplayName("pack_variant should reject coroutine state source")
    void packVariantShouldRejectCoroStateSource() {
        // Negative: the erased coroutine state type must never cross the Variant boundary.
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("pack_coro_state");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("result", GdVariantType.VARIANT);
        func.createAndAddVariable("state", GdccCoroStateType.CORO_STATE);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(PackVariantInsn.lir("result", "state"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var ex = assertThrows(InvalidInsnException.class, () -> codegen.generateFuncBody(workerClass, func));
        assertTrue(ex.getMessage().contains("compiler-only type leaked into Variant pack source variable 'state'"), ex.getMessage());
    }

    @Test
    @DisplayName("unpack_variant should reject coroutine state target")
    void unpackVariantShouldRejectCoroStateTarget() {
        // Negative: a Variant can never materialize a coroutine state reference.
        var workerClass = new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
        var func = new LirFunctionDef("unpack_coro_state");
        func.setReturnType(GdVoidType.VOID);
        func.createAndAddVariable("state", GdccCoroStateType.CORO_STATE);
        func.createAndAddVariable("variant", GdVariantType.VARIANT);

        var entry = new LirBasicBlock("entry");
        entry.appendInstruction(UnpackVariantInsn.lir("state", "variant"));
        entry.appendInstruction(ReturnInsn.lir(null));
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        workerClass.addFunction(func);

        var module = new LirModule("test_module", List.of(workerClass));
        var codegen = newCodegen(module, emptyApi(), List.of(workerClass));

        var ex = assertThrows(InvalidInsnException.class, () -> codegen.generateFuncBody(workerClass, func));
        assertTrue(ex.getMessage().contains("compiler-only type leaked into Variant unpack target: GdccCoroState"), ex.getMessage());
    }

    private ExtensionAPI emptyApi() {
        return new ExtensionAPI(null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    private CCodegen newCodegen(LirModule module, ExtensionAPI api, List<LirClassDef> gdccClasses) {
        var classRegistry = new ClassRegistry(api);
        for (var gdccClass : gdccClasses) {
            classRegistry.addGdccClass(gdccClass);
        }
        ProjectInfo projectInfo = new ProjectInfo("TestProject", GodotVersion.V451, Path.of(".")) {
        };
        var ctx = new CodegenContext(projectInfo, classRegistry);
        var codegen = new CCodegen();
        codegen.prepare(ctx, module);
        return codegen;
    }
}
