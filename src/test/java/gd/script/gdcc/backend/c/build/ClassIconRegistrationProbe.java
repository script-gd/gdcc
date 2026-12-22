package gd.script.gdcc.backend.c.build;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/// Execute the generated registration statements against the real ABI struct. Only unrelated
/// callbacks and the engine's string interners are stubbed; the compiler decodes the UTF-8 literals.
/// The ABI erases `String *` to `const void *`, so verify provenance before reading the payload.
public final class ClassIconRegistrationProbe {
    private static final Pattern REGISTRATION = Pattern.compile(
            "GDExtensionClassCreationInfo5\\s+creation_info\\s*=.*?&creation_info\\s*\\);", Pattern.DOTALL);
    private static final Pattern CALLBACK = Pattern.compile("(creation_info\\.\\w+_func\\s*=\\s*)\\w+;");

    private ClassIconRegistrationProbe() {
    }

    /// Maps each class to its registered icon path, in registration order.
    /// An empty value denotes a NULL icon pointer.
    public static Map<String, String> capture(Path workDir, String entryC) throws Exception {
        var toolchain = RuntimeProbeToolchain.tcc();
        if (toolchain == null) {
            toolchain = RuntimeProbeToolchain.zig();
        }
        Assumptions.assumeTrue(toolchain != null, "class registration probe requires TinyCC or Zig");
        var probe = new StringBuilder("""
                #include <stdbool.h>
                #include <stdio.h>
                #include <stdlib.h>
                #include <gdextension/gdextension_interface.h>
                typedef struct { const char *utf8; } probe_string;
                static probe_string pending;
                static probe_string *make_string(const char *utf8) {
                    if (pending.utf8) exit(2);
                    pending.utf8 = utf8;
                    return &pending;
                }
                #define GD_STATIC_S(s) make_string((const char *)(s))
                #define GD_STATIC_SN(s) ((const char *)(s))
                #define class_library NULL
                static void godot_classdb_register_extension_class5(void *library, const char *name,
                        const char *parent, const GDExtensionClassCreationInfo5 *info) {
                    if (info->icon_path != (pending.utf8 ? &pending : NULL)) {
                        fprintf(stderr, "%s: expected a Godot String pointer\\n", name);
                        exit(3);
                    }
                    if (pending.utf8 && !*pending.utf8) exit(4);
                    printf("%s=%s\\n", name, pending.utf8 ? pending.utf8 : "");
                    pending.utf8 = NULL;
                }
                int main(void) {
                """);
        var registrations = REGISTRATION.matcher(entryC);
        while (registrations.find()) {
            probe.append("{\n").append(CALLBACK.matcher(registrations.group()).replaceAll("$1NULL;")).append("\n}\n");
        }
        var run = toolchain.compileLinkAndRun(workDir, "icons", probe.append("return 0;\n}\n").toString(),
                List.of(), List.of());
        assertEquals(0, run.exitCode(), run::diagnostic);
        var icons = new LinkedHashMap<String, String>();
        for (var line : run.output().lines().toList()) {
            var parts = line.split("=", 2);
            assertEquals(2, parts.length, run::diagnostic);
            assertNull(icons.put(parts[0], parts[1]), "duplicate registration: " + parts[0]);
        }
        return icons;
    }
}
