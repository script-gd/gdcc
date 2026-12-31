package gd.script.gdcc.backend.c.gen;

import java.util.Arrays;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public final class GeneratedCAssertions {
    private GeneratedCAssertions() {
    }

    public static void assertRegisteredClasses(String entrySource, String... expected) {
        var classNames = Pattern.compile(
                        "\\bgodot_classdb_register_extension_class\\d*\\s*\\([^,]+,\\s*GD_STATIC_SN\\(u8\"([^\"]+)\"\\)")
                .matcher(entrySource)
                .results()
                .map(match -> match.group(1))
                .sorted()
                .toList();
        assertEquals(Arrays.stream(expected).sorted().toList(), classNames, entrySource);
    }

    static void assertNoCleanup(String body, String slot) {
        var call = Pattern.compile("\\b(?:try_)?(?:release|destroy)_object\\s*\\([^;]*?(?<![\\w$])"
                + Pattern.quote(slot) + "(?![\\w$])");
        assertFalse(call.matcher(body).find(), body);
    }

    static void assertBorrowedUnpack(String body, String type) {
        var old = requireTemp(body, "__gdcc_tmp_old_obj_");
        var prefix = "gdcc_" + type + "_fat_ptr";
        var capture = body.indexOf(prefix + " " + old + " = $result;");
        var assign = body.indexOf("$result = " + prefix + "_from_variant(&$variant);");
        var own = body.indexOf("own_object(" + prefix + "_live_object($result));");
        var release = body.indexOf("release_object(" + prefix + "_live_object(" + old + "));");
        assertTrue(capture >= 0 && capture < assign && assign < own && own < release, body);
        assertEquals(1, Pattern.compile("\\b(?:try_)?own_object\\s*\\(").matcher(body).results().count(), body);
        assertEquals(1, Pattern.compile("\\b(?:try_)?release_object\\s*\\(").matcher(body).results().count(), body);
    }

    static String requireTemp(String body, String prefix) {
        var temp = Pattern.compile(Pattern.quote(prefix) + "\\d+\\b").matcher(body);
        assertTrue(temp.find(), () -> "Missing temporary " + prefix + " in:\n" + body);
        return temp.group();
    }
}
