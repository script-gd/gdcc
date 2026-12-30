package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.backend.c.gen.insn.IndexLoadInsnGen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.exception.InvalidInsnException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.Phase;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdExtensionTypeEnum;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdccForRangeIterType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndexLoadInsnGenTest {
    @Test
    @DisplayName("variant_get with Variant self/key/result should avoid operand pack and use variant copy back")
    void variantGetVariantKeyVariantResult() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get(&$self, &$key"), body);
        assertTrue(body.contains("$result = godot_new_Variant_with_Variant(&__gdcc_tmp_idx_ret_"), body);
        assertFalse(body.contains("__gdcc_tmp_idx_self_variant_"), body);
        assertFalse(body.contains("__gdcc_tmp_idx_key_variant_"), body);
    }

    @Test
    @DisplayName("variant_get should pack non-Variant self operand")
    void variantGetNonVariantSelfPack() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_new_Variant_with_Array(&$self)"), body);
        assertTrue(body.contains("godot_Variant_destroy(&__gdcc_tmp_idx_self_variant_"), body);
    }

    @Test
    @DisplayName("variant_get should pack non-Variant key operand")
    void variantGetNonVariantKeyPack() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_new_Variant_with_int($key)"), body);
        assertTrue(body.contains("godot_Variant_destroy(&__gdcc_tmp_idx_key_variant_"), body);
    }

    @Test
    @DisplayName("variant_get should unpack to non-Variant result type")
    void variantGetNonVariantResultUnpack() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdIntType.INT, false)
                )
        );

        assertTrue(body.contains("$result = godot_new_int_with_Variant(&__gdcc_tmp_idx_ret_"), body);
    }

    @Test
    void variantGetIndexedUnpacksPackedColorRegardlessOfElementIdentity() {
        var canonical = GdPackedVectorArrayType.PACKED_COLOR_ARRAY;
        var fresh = new GdPackedVectorArrayType(new GdColorType());
        assertNotEquals(canonical, fresh);

        var canonicalBody = generatePackedColorIndexBody(canonical);
        var freshBody = generatePackedColorIndexBody(fresh);

        assertEquals(canonicalBody, freshBody);
        assertEquals(GdExtensionTypeEnum.PACKED_COLOR_ARRAY, canonical.getGdExtensionType());
        assertEquals(canonical.getGdExtensionType(), fresh.getGdExtensionType());
        var getter = Pattern.compile(
                "godot_variant_get_indexed\\([^,]+,\\s*\\(GDExtensionInt\\)\\$idx,\\s*&([A-Za-z_]\\w*),"
                        + "\\s*&[A-Za-z_]\\w*,\\s*&[A-Za-z_]\\w*\\);").matcher(freshBody);
        assertTrue(getter.find(), freshBody);
        var variant = getter.group(1);

        var unpack = Pattern.compile(
                        "\\b([A-Za-z_]\\w*)\\s*=\\s*godot_new_Array_with_Variant\\(&%s\\);".formatted(variant))
                .matcher(freshBody);
        assertTrue(unpack.find(), freshBody);
        assertInOrder(freshBody, getter.group(),
                "if (gdcc_packed_ref_is(&%s, GDEXTENSION_VARIANT_TYPE_PACKED_COLOR_ARRAY))".formatted(variant),
                "godot_new_Variant_with_Variant(&%s)".formatted(variant),
                unpack.group(),
                "$result = gdcc_packed_color_array_new_from_array(&%s);".formatted(unpack.group(1)));
    }

    @Test
    void packedVectorExtensionTypesKeepTheirExistingFamilyBoundary() {
        assertEquals(GdExtensionTypeEnum.PACKED_VECTOR2_ARRAY,
                new GdPackedVectorArrayType(new GdFloatVectorType(2)).getGdExtensionType());
        assertEquals(GdExtensionTypeEnum.PACKED_VECTOR3_ARRAY,
                new GdPackedVectorArrayType(new GdFloatVectorType(3)).getGdExtensionType());
        assertEquals(GdExtensionTypeEnum.PACKED_VECTOR4_ARRAY,
                new GdPackedVectorArrayType(new GdFloatVectorType(4)).getGdExtensionType());
        assertThrows(IllegalStateException.class,
                () -> new GdPackedVectorArrayType(new GdIntVectorType(2)).getGdExtensionType());
        assertThrows(IllegalArgumentException.class, () -> new GdPackedVectorArrayType(new GdFloatVectorType(5)));
    }

    @Test
    @DisplayName("variant_get should reject compiler-only result target")
    void variantGetCompilerOnlyResultFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetInsn.lir("result", "self", "key"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("key", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdccForRangeIterType.FOR_RANGE_ITER, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("compiler-only type leaked into index load result target variable 'result'"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get should fail-fast when resultId is missing")
    void variantGetMissingResultFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetInsn.lir(null, "self", "key"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("key", GdVariantType.VARIANT, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("missing required result variable ID"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get should fail-fast when result variable is ref")
    void variantGetRefResultFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetInsn.lir("result", "self", "key"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("key", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdVariantType.VARIANT, true)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("cannot be a reference"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get should fail-fast when self operand does not exist")
    void variantGetMissingVariantOperandFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetInsn.lir("result", "missing_self", "key"),
                        List.of(
                                new VariableSpec("key", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdVariantType.VARIANT, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("self operand variable ID 'missing_self'"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get should fail-fast when key operand does not exist")
    void variantGetMissingKeyOperandFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetInsn.lir("result", "self", "missing_key"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdVariantType.VARIANT, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("key operand variable ID 'missing_key'"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get_keyed should emit godot_variant_get_keyed call")
    void variantGetKeyedBasic() {
        var body = generateBody(
                VariantGetKeyedInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_keyed(&$self, &$key"), body);
        assertReadCleanup(body);
    }

    @Test
    @DisplayName("variant_get_keyed should support ref key variable without extra address-of")
    void variantGetKeyedRefKeyVar() {
        var body = generateBody(
                VariantGetKeyedInsn.lir("result", "self", "key_ref"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key_ref", GdVariantType.VARIANT, true),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_keyed(&$self, $key_ref"), body);
        assertFalse(body.contains("__gdcc_tmp_idx_key_variant_"), body);
    }

    @Test
    @DisplayName("variant_get_named should emit StringName variable call")
    void variantGetNamedBasic() {
        var body = generateBody(
                VariantGetNamedInsn.lir("result", "self", "name"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("name", GdStringNameType.STRING_NAME, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_named(&$self, &$name"), body);
        assertFalse(body.contains("GD_STATIC_SN("), body);
        assertReadCleanup(body);
    }

    @Test
    @DisplayName("variant_get_named should emit r_valid check and runtime error branch")
    void variantGetNamedEmitsValidCheck() {
        var body = generateBody(
                VariantGetNamedInsn.lir("result", "self", "name"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("name", GdStringNameType.STRING_NAME, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("if (!__gdcc_tmp_idx_valid_"), body);
        assertTrue(body.contains(
                "GDCC_PRINT_RUNTIME_ERROR(\"variant_get_named failed: self=$self, name=$name, result=$result\""
        ), body);
        assertTrue(body.contains("goto __finally__;"), body);
    }

    @Test
    @DisplayName("variant_get_named should support ref StringName variable without extra address-of")
    void variantGetNamedRefNameVar() {
        var body = generateBody(
                VariantGetNamedInsn.lir("result", "self", "name_ref"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("name_ref", GdStringNameType.STRING_NAME, true),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_named(&$self, $name_ref"), body);
    }

    @Test
    @DisplayName("variant_get_named should pack non-Variant self and unpack non-Variant result")
    void variantGetNamedNonVariantSelf() {
        var body = generateBody(
                VariantGetNamedInsn.lir("result", "self", "name"),
                List.of(
                        new VariableSpec("self", new GdDictionaryType(GdVariantType.VARIANT, GdVariantType.VARIANT), false),
                        new VariableSpec("name", GdStringNameType.STRING_NAME, false),
                        new VariableSpec("result", GdIntType.INT, false)
                )
        );

        assertTrue(body.contains("godot_new_Variant_with_Dictionary(&$self)"), body);
        assertTrue(body.contains("$result = godot_new_int_with_Variant(&__gdcc_tmp_idx_ret_"), body);
    }

    @Test
    @DisplayName("variant_get_named invalid branch should destroy return then self temp")
    void variantGetNamedInvalidBranchDestroyOrder() {
        var body = generateBody(
                VariantGetNamedInsn.lir("result", "self", "name"),
                List.of(
                        new VariableSpec("self", new GdDictionaryType(GdVariantType.VARIANT, GdVariantType.VARIANT), false),
                        new VariableSpec("name", GdStringNameType.STRING_NAME, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertInOrder(
                body,
                "GDCC_PRINT_RUNTIME_ERROR(\"variant_get_named failed: self=$self, name=$name, result=$result\"",
                "godot_Variant_destroy(&__gdcc_tmp_idx_ret_",
                "godot_Variant_destroy(&__gdcc_tmp_idx_self_variant_",
                "goto __finally__;"
        );
    }

    @Test
    @DisplayName("variant_get_named should fail-fast when name operand is not StringName")
    void variantGetNamedNonStringNameFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetNamedInsn.lir("result", "self", "name"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("name", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdVariantType.VARIANT, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("must be StringName"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get_indexed should emit indexed call and oob check")
    void variantGetIndexedBasic() {
        var body = generateBody(
                VariantGetIndexedInsn.lir("result", "self", "idx"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("idx", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_indexed(&$self, (GDExtensionInt)$idx"), body);
        assertTrue(body.contains("if (__gdcc_tmp_idx_oob_"), body);
        assertReadCleanup(body);
    }

    @Test
    @DisplayName("variant_get_indexed should accept ref int index")
    void variantGetIndexedRefIntIndex() {
        var body = generateBody(
                VariantGetIndexedInsn.lir("result", "self", "idx_ref"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("idx_ref", GdIntType.INT, true),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_variant_get_indexed(&$self, (GDExtensionInt)$idx_ref"), body);
    }

    @Test
    @DisplayName("variant_get_indexed should pack non-Variant self and unpack non-Variant result")
    void variantGetIndexedNonVariantSelf() {
        var body = generateBody(
                VariantGetIndexedInsn.lir("result", "self", "idx"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("idx", GdIntType.INT, false),
                        new VariableSpec("result", GdIntType.INT, false)
                )
        );

        assertTrue(body.contains("godot_new_Variant_with_Array(&$self)"), body);
        assertTrue(body.contains("$result = godot_new_int_with_Variant(&__gdcc_tmp_idx_ret_"), body);
    }

    @Test
    @DisplayName("variant_get should emit r_valid check and runtime error branch")
    void variantGetEmitsValidCheck() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("if (!__gdcc_tmp_idx_valid_"), body);
        assertTrue(body.contains("GDCC_PRINT_RUNTIME_ERROR(\"variant_get failed: self=$self, key=$key, result=$result\""), body);
        assertTrue(body.contains("goto __finally__;"), body);
    }

    @Test
    @DisplayName("variant_get invalid branch should destroy temps in reverse init order")
    void variantGetInvalidBranchDestroyOrder() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("key", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertInOrder(
                body,
                "GDCC_PRINT_RUNTIME_ERROR(\"variant_get failed: self=$self, key=$key, result=$result\"",
                "godot_Variant_destroy(&__gdcc_tmp_idx_ret_",
                "godot_Variant_destroy(&__gdcc_tmp_idx_key_variant_",
                "godot_Variant_destroy(&__gdcc_tmp_idx_self_variant_",
                "goto __finally__;"
        );
    }

    @Test
    @DisplayName("variant_get_indexed should emit r_oob check and runtime error branch")
    void variantGetIndexedEmitsOobCheck() {
        var body = generateBody(
                VariantGetIndexedInsn.lir("result", "self", "idx"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("idx", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("if (__gdcc_tmp_idx_oob_"), body);
        assertTrue(body.contains("variant_get_indexed index out of bounds: index=$idx"), body);
    }

    @Test
    @DisplayName("variant_get_indexed oob branch should destroy return then self temp")
    void variantGetIndexedOobDestroyOrder() {
        var body = generateBody(
                VariantGetIndexedInsn.lir("result", "self", "idx"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("idx", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertInOrder(
                body,
                "variant_get_indexed index out of bounds: index=$idx",
                "godot_Variant_destroy(&__gdcc_tmp_idx_ret_",
                "godot_Variant_destroy(&__gdcc_tmp_idx_self_variant_",
                "goto __finally__;"
        );
    }

    @Test
    @DisplayName("variant_get_indexed should fail-fast when index operand is not int")
    void variantGetIndexedNonIntIndexFails() {
        var ex = assertThrows(
                InvalidInsnException.class,
                () -> generateBody(
                        VariantGetIndexedInsn.lir("result", "self", "idx"),
                        List.of(
                                new VariableSpec("self", GdVariantType.VARIANT, false),
                                new VariableSpec("idx", GdVariantType.VARIANT, false),
                                new VariableSpec("result", GdVariantType.VARIANT, false)
                        )
                )
        );

        assertInstanceOf(InvalidInsnException.class, ex);
        assertTrue(ex.getMessage().contains("must be int"), ex.getMessage());
    }

    @Test
    @DisplayName("variant_get should destroy temporary packed operands")
    void variantGetDestroysTempPackVars() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("key", GdIntType.INT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertTrue(body.contains("godot_Variant_destroy(&__gdcc_tmp_idx_key_variant_"), body);
        assertTrue(body.contains("godot_Variant_destroy(&__gdcc_tmp_idx_self_variant_"), body);
    }

    @Test
    @DisplayName("variant_get should destroy temporary return variant")
    void variantGetDestroysRetVariant() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", GdVariantType.VARIANT, false),
                        new VariableSpec("key", GdVariantType.VARIANT, false),
                        new VariableSpec("result", GdVariantType.VARIANT, false)
                )
        );

        assertReadCleanup(body);
    }

    @Test
    void mismatchedPackedPayloadReleasesResultAndBothPackedInputs() {
        var body = generateBody(
                VariantGetInsn.lir("result", "self", "key"),
                List.of(
                        new VariableSpec("self", new GdArrayType(GdVariantType.VARIANT), false),
                        new VariableSpec("key", GdIntType.INT, false),
                        new VariableSpec("result", GdPackedVectorArrayType.PACKED_COLOR_ARRAY, false)
                )
        );
        assertTrue(body.contains("Cannot assign Variant of incompatible payload type"), body);
        assertReadCleanup(body, 1, 2);
    }

    private static void assertReadCleanup(@NotNull String body, int... boxedArgs) {
        var read = Pattern.compile("godot_variant_get\\w*\\(([^,]+),\\s*([^,]+),\\s*&([\\w$]+),[^;]*;").matcher(body);
        assertTrue(read.find(), body);
        var result = read.group(3);
        var remaining = body.substring(read.end());
        assertTrue(Pattern.compile("GDCC_PRINT_RUNTIME_ERROR\\(\"variant_get\\w* failed:").matcher(remaining).find(), body);
        assertFalse(Pattern.compile(Pattern.quote(result) + "\\s*=(?!=)").matcher(remaining).find(), body);

        // The result and any boxed inputs are owned until the read is consumed or rejected.
        var owned = new ArrayList<String>();
        owned.add("&" + result);
        for (var arg : boxedArgs) {
            owned.add(read.group(arg));
        }
        var jumps = Pattern.compile("\\{([^{}]*?)\\b(?:goto|return)\\b[^{}]*}").matcher(remaining);
        var success = new StringBuilder();
        while (jumps.find()) {
            assertReleasedOnce(jumps.group(1), owned);
            jumps.appendReplacement(success, "");
        }
        jumps.appendTail(success);
        assertEquals(-1, success.indexOf("GDCC_PRINT_RUNTIME_ERROR("), "Error path falls through:\n" + success);
        var consume = success.indexOf("godot_new_Variant_with_Variant(&" + result + ")");
        assertTrue(consume >= 0, body);
        assertReleasedOnce(success.toString(), owned);
        assertTrue(success.indexOf("godot_Variant_destroy(&" + result + ")") > consume, body);
    }

    private static void assertReleasedOnce(@NotNull String path, @NotNull List<String> addresses) {
        for (var address : addresses) {
            var destroy = "godot_Variant_destroy(" + address + ")";
            assertTrue(path.contains(destroy), path);
            assertEquals(path.indexOf(destroy), path.lastIndexOf(destroy), path);
        }
    }

    private @NotNull String generatePackedColorIndexBody(GdPackedVectorArrayType resultType) {
        var workerClass = newTestClass();
        var func = newVoidFunction("packed_color_index_load");
        func.createAndAddVariable("self", new GdArrayType(GdPackedVectorArrayType.PACKED_COLOR_ARRAY));
        func.createAndAddVariable("idx", GdIntType.INT);
        func.createAndAddVariable("result", resultType);
        var entry = entry(func);
        entry.appendInstruction(VariantGetIndexedInsn.lir("result", "self", "idx"));
        entry.appendInstruction(ReturnInsn.lir(null));
        workerClass.addFunction(func);

        var registry = new ClassRegistry(emptyApi());
        var projectInfo = new ProjectInfo("TestProject", GodotVersion.V451, Path.of(".")) {
        };
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, registry), new LirModule("index_load_test", List.of(workerClass)));
        return codegen.generateFuncBody(workerClass, func);
    }

    private @NotNull String generateBody(@NotNull LirInstruction<Phase.Lir> instruction,
                                         @NotNull List<VariableSpec> variableSpecs) {
        var workerClass = newTestClass();
        var func = newVoidFunction("index_load_test");
        for (var variableSpec : variableSpecs) {
            if (variableSpec.ref()) {
                func.createAndAddRefVariable(variableSpec.id(), variableSpec.type());
            } else {
                func.createAndAddVariable(variableSpec.id(), variableSpec.type());
            }
        }

        var entry = entry(func);
        entry.appendInstruction(instruction);
        workerClass.addFunction(func);

        var bodyBuilder = newBodyBuilder(workerClass, func);
        bodyBuilder.beginBasicBlock(entry.id());
        bodyBuilder.setCurrentPosition(entry, 0, instruction);
        new IndexLoadInsnGen().generateCCode(bodyBuilder);
        return bodyBuilder.build();
    }

    private @NotNull LirClassDef newTestClass() {
        return new LirClassDef("Worker", "RefCounted", false, false, Map.of(), List.of(), List.of(), List.of());
    }

    private @NotNull LirFunctionDef newVoidFunction(@NotNull String name) {
        var func = new LirFunctionDef(name);
        func.setReturnType(GdVoidType.VOID);
        return func;
    }

    private @NotNull LirBasicBlock entry(@NotNull LirFunctionDef func) {
        var entry = new LirBasicBlock("entry");
        func.addBasicBlock(entry);
        func.setEntryBlockId("entry");
        return entry;
    }

    private @NotNull CBodyBuilder newBodyBuilder(@NotNull LirClassDef clazz, @NotNull LirFunctionDef func) {
        var classRegistry = new ClassRegistry(emptyApi());
        classRegistry.addGdccClass(clazz);
        var projectInfo = new ProjectInfo("TestProject", GodotVersion.V451, Path.of(".")) {
        };
        var ctx = new CodegenContext(projectInfo, classRegistry);
        var helper = new CGenHelper(ctx, List.of(clazz));
        return new CBodyBuilder(helper, clazz, func);
    }

    private void assertInOrder(@NotNull String body, @NotNull String... fragments) {
        var from = -1;
        for (var fragment : fragments) {
            var idx = body.indexOf(fragment, from + 1);
            assertTrue(idx >= 0, "Missing fragment: " + fragment + "\n" + body);
            from = idx;
        }
    }

    private @NotNull ExtensionAPI emptyApi() {
        return new ExtensionAPI(
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
    }

    private record VariableSpec(@NotNull String id, @NotNull GdType type, boolean ref) {
    }
}
