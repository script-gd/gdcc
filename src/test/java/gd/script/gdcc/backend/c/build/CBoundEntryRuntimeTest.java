package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CBoundEntryRuntimeTest {
    @Test
    void generatedVirtualLookupDistinguishesConstructorsFromNativeCallbacks(@TempDir Path directory) throws Exception {
        var toolchain = RuntimeProbeToolchain.clang();
        var diagnostics = new DiagnosticManager();
        var parser = new GdScriptParserService();
        // Class typedefs can share names with local variables in the dispatch and _ready adapters.
        var base = parser.parseUnit(directory.resolve("base.gd"), """
                class_name entry
                extends Node
                func _init() -> void:
                    pass
                func score() -> int:
                    return 1
                """, diagnostics);
        var child = parser.parseUnit(directory.resolve("child.gd"), """
                class_name userdata
                extends entry
                @onready var stamp: int = 7
                func score() -> int:
                    return 2
                """, diagnostics);
        var callbacks = List.of("ScriptLanguageExtension", "PhysicsServer2DExtension", "PhysicsServer3DExtension");
        var units = new ArrayList<>(List.of(base, child));
        for (var parent : callbacks) {
            units.add(parser.parseUnit(directory.resolve(parent + ".gd"), """
                    class_name Probe%s
                    extends %s
                    func _init() -> void:
                        pass
                    """.formatted(parent, parent), diagnostics));
        }
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var module = new FrontendModule("bindings", units);
        var lowered = new FrontendLoweringPassManager().lower(module, registry, diagnostics);
        assertNotNull(lowered, () -> diagnostics.snapshot().asList().toString());
        var project = new CProjectInfo("bindings", GodotVersion.V451, directory,
                COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform());
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(project, registry), lowered);
        for (var file : codegen.generate()) {
            file.saveTo(directory);
        }

        var sources = new ArrayList<Path>();
        sources.add(RuntimeProbeToolchain.GODOT_INCLUDE_DIR.resolve("godot_binding.c"));
        for (var source : CProjectBuilder.GDCC_RUNTIME_SOURCE_PATHS) {
            sources.add(RuntimeProbeToolchain.GDCC_INCLUDE_DIR.resolve(Path.of(source).getFileName()));
        }
        // Substitute only StringName construction/comparison so lookup runs without a live ClassDB.
        var run = toolchain.compileLinkAndRun(directory, "init_lookup", """
                #include "entry.h"
                #undef GD_STATIC_SN
                #define GD_STATIC_SN(text) ((godot_StringName *)(text))
                #define godot_StringName_op_equal_StringName(a,b) (strcmp((const char *)(a), (const char *)(b)) == 0)
                #include "entry.c"

                int main(void) {
                    if (entry_class_get_virtual_with_data(NULL, "_init", 0) != NULL) return 1;
                    if (ProbeScriptLanguageExtension_class_get_virtual_with_data(NULL, "_init", 0)
                            != &ProbeScriptLanguageExtension__init$bound) return 2;
                    if (ProbePhysicsServer2DExtension_class_get_virtual_with_data(NULL, "_init", 0)
                            != &ProbePhysicsServer2DExtension__init$bound) return 3;
                    if (ProbePhysicsServer3DExtension_class_get_virtual_with_data(NULL, "_init", 0)
                            != &ProbePhysicsServer3DExtension__init$bound) return 4;
                    if (ProbeScriptLanguageExtension_class_get_virtual_with_data(NULL, "unknown", 0) != NULL) return 5;
                    if (userdata_class_get_virtual_with_data(NULL, "_ready", 0) != &userdata__ready$virtual) return 6;
                    return 0;
                }
                """, sources, List.of());
        assertEquals(0, run.exitCode(), run::diagnostic);
    }
}
