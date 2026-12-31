package gd.script.gdcc.backend.c.build;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TypedContainerGuardAssertions {
    private TypedContainerGuardAssertions() {
    }

    static void assertObjectGuard(String header, boolean dictionary) {
        var prefix = dictionary ? "godot_Dictionary_get_typed_value_" : "godot_Array_get_typed_";
        var compact = header.replaceAll("\\s+", "");
        var scriptRead = Pattern.compile("godot_Variant(\\w+)=" + prefix + "script\\(&(\\w+)\\);").matcher(compact);
        assertTrue(scriptRead.find(), header);
        var script = scriptRead.group(1);
        var probe = scriptRead.group(2);
        assertTrue(compact.contains(prefix + "builtin(&" + probe + ")!=(godot_int)GDEXTENSION_VARIANT_TYPE_OBJECT;"), header);
        assertTrue(compact.contains(prefix + "class_name(&" + probe + ");"), header);
        if (dictionary) {
            assertTrue(compact.contains("godot_Dictionary_get_typed_key_builtin(&" + probe
                    + ")!=(godot_int)GDEXTENSION_VARIANT_TYPE_STRING_NAME;"), header);
        }

        var evaluate = Pattern.compile("godot_variant_evaluate\\(GDEXTENSION_VARIANT_OP_EQUAL,&" + script
                + ",&(\\w+),\\(GDExtensionUninitializedVariantPtr\\)&(\\w+),&(\\w+)\\);").matcher(compact);
        assertTrue(evaluate.find(scriptRead.end()), header);
        var setup = compact.substring(scriptRead.end(), evaluate.start());
        var nil = evaluate.group(1);
        var result = evaluate.group(2);
        var valid = evaluate.group(3);
        assertTrue(setup.contains("godot_Variant" + nil + "=godot_new_Variant_nil();"), header);
        assertTrue(setup.contains("godot_Variant" + result + ";"), header);
        assertFalse(setup.contains(result + "=") || setup.contains("&" + result), header);
        assertTrue(compact.contains(valid + "&&godot_new_bool_with_Variant(&" + result + ")"), header);
        assertTrue(compact.contains("if(" + valid + "){godot_Variant_destroy(&" + result + ");"), header);
    }
}
