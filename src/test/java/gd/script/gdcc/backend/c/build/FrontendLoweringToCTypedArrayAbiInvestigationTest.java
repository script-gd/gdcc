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
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FrontendLoweringToCTypedArrayAbiInvestigationTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    @Test
    void lowerFrontendTypedArrayOutwardMetadataPublishesArrayTypeHintAfterPhaseB() throws Exception {
        if (ZigUtil.findZig() == null) {
            Assumptions.abort("Zig not found; skipping typed array ABI metadata investigation");
            return;
        }

        var tempDir = Path.of("tmp/test/frontend_typed_array_metadata_probe");
        Files.createDirectories(tempDir);

        var module = parseModule(
                tempDir.resolve("typed_array_metadata_probe.gd"),
                typedArrayMetadataProbeSource(),
                Map.of("TypedArrayMetadataProbe", "RuntimeTypedArrayMetadataProbe")
        );
        var diagnostics = new DiagnosticManager();
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadVersion(TARGET));
        var lowered = new FrontendLoweringPassManager().lower(module, classRegistry, diagnostics);

        assertNotNull(lowered, () -> "Lowering returned null with diagnostics: " + diagnostics.snapshot());
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected frontend diagnostics: " + diagnostics.snapshot());

        var projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);
        var projectInfo = new CProjectInfo(
                "frontend_typed_array_metadata_probe",
                TARGET,
                projectDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, classRegistry), lowered);

        var buildResult = new CProjectBuilder().buildProject(projectInfo, codegen);
        var entryHeader = Files.readString(projectDir.resolve("entry.h"));
        var entrySource = Files.readString(projectDir.resolve("entry.c"));

        assertTrue(buildResult.success(), () -> "Native build should succeed. Build log:\n" + buildResult.buildLog());
        assertTrue(entryHeader.contains("godot_PROPERTY_HINT_ARRAY_TYPE"), entryHeader);
        assertTrue(entryHeader.contains("GD_STATIC_S(u8\"StringName\")"), entryHeader);
        assertTrue(entrySource.contains("godot_PROPERTY_HINT_ARRAY_TYPE"), entrySource);
        assertTrue(entrySource.contains("GD_STATIC_S(u8\"StringName\")"), entrySource);
        assertTrue(entryHeader.contains("godot_Array_get_typed_builtin"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_class_name"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_script"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_is_same_typed"), entryHeader);
    }

    @Test
    void lowerFrontendTypedArrayMethodAbiExactTypedArrayKeepsRunningAfterPhaseAAndPublishesMetadata() throws Exception {
        if (ZigUtil.findZig() == null) {
            Assumptions.abort("Zig not found; skipping typed array method ABI investigation");
            return;
        }

        var tempDir = Path.of("tmp/test/frontend_typed_array_method_abi_probe");
        Files.createDirectories(tempDir);

        var module = parseModule(
                tempDir.resolve("typed_array_method_abi_probe.gd"),
                typedArrayMethodAbiSource(),
                Map.of("TypedArrayMethodAbiProbe", "RuntimeTypedArrayMethodAbiProbe")
        );
        var diagnostics = new DiagnosticManager();
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadVersion(TARGET));
        var lowered = new FrontendLoweringPassManager().lower(module, classRegistry, diagnostics);

        assertNotNull(lowered, () -> "Lowering returned null with diagnostics: " + diagnostics.snapshot());
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected frontend diagnostics: " + diagnostics.snapshot());

        var projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);
        var projectInfo = new CProjectInfo(
                "frontend_typed_array_method_abi_probe",
                TARGET,
                projectDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, classRegistry), lowered);

        var buildResult = new CProjectBuilder().buildProject(projectInfo, codegen);
        var entryHeader = Files.readString(projectDir.resolve("entry.h"));

        assertTrue(buildResult.success(), () -> "Native build should succeed. Build log:\n" + buildResult.buildLog());
        assertTrue(entryHeader.contains("godot_PROPERTY_HINT_ARRAY_TYPE"), entryHeader);
        assertTrue(entryHeader.contains("GD_STATIC_S(u8\"StringName\")"), entryHeader);
        assertTrue(entryHeader.contains("godot_Array_get_typed_builtin"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_class_name"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_script"), entryHeader);

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "TypedArrayMethodAbiProbeNode",
                        "RuntimeTypedArrayMethodAbiProbe",
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(typedArrayMethodExactProbeScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(
                runResult.stopSignalSeen(),
                () -> "The exact typed-array method probe should now reach the stop signal.\nOutput:\n" + combinedOutput
        );
        assertContainsAll(
                combinedOutput,
                "frontend typed array method ABI exact setup passed.",
                "frontend typed array method ABI exact before call.",
                "frontend typed array method ABI exact after call.",
                GodotGdextensionTestRunner.TEST_STOP_SIGNAL
        );
        assertFalse(combinedOutput.contains("CrashHandlerException"), combinedOutput);
        assertFalse(combinedOutput.contains("signal 11"), combinedOutput);
    }

    @Test
    void lowerFrontendTypedArrayPropertyAbiExactTypedArrayKeepsRunningAndPublishesMetadata() throws Exception {
        if (ZigUtil.findZig() == null) {
            Assumptions.abort("Zig not found; skipping typed array property ABI investigation");
            return;
        }

        var tempDir = Path.of("tmp/test/frontend_typed_array_property_abi_probe");
        Files.createDirectories(tempDir);

        var module = parseModule(
                tempDir.resolve("typed_array_property_abi_probe.gd"),
                typedArrayPropertyAbiSource(),
                Map.of("TypedArrayPropertyAbiProbe", "RuntimeTypedArrayPropertyAbiProbe")
        );
        var diagnostics = new DiagnosticManager();
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadVersion(TARGET));
        var lowered = new FrontendLoweringPassManager().lower(module, classRegistry, diagnostics);

        assertNotNull(lowered, () -> "Lowering returned null with diagnostics: " + diagnostics.snapshot());
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected frontend diagnostics: " + diagnostics.snapshot());

        var projectDir = tempDir.resolve("project");
        Files.createDirectories(projectDir);
        var projectInfo = new CProjectInfo(
                "frontend_typed_array_property_abi_probe",
                TARGET,
                projectDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, classRegistry), lowered);

        var buildResult = new CProjectBuilder().buildProject(projectInfo, codegen);
        var entryHeader = Files.readString(projectDir.resolve("entry.h"));
        var entrySource = Files.readString(projectDir.resolve("entry.c"));

        assertTrue(buildResult.success(), () -> "Native build should succeed. Build log:\n" + buildResult.buildLog());
        assertTrue(entrySource.contains("godot_PROPERTY_HINT_ARRAY_TYPE"), entrySource);
        assertTrue(entrySource.contains("GD_STATIC_S(u8\"StringName\")"), entrySource);
        assertTrue(entryHeader.contains("godot_Array_get_typed_builtin"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_class_name"), entryHeader);
        assertFalse(entryHeader.contains("godot_Array_get_typed_script"), entryHeader);
        var init = entrySource.indexOf("godot_TypedArray(godot_StringName) RuntimeTypedArrayPropertyAbiProbe__field_init_payloads(");
        assertTrue(init >= 0, entrySource);
        var body = entrySource.substring(init, entrySource.indexOf("\n}", init));
        var call = Pattern.compile("godot_new_Array_with_Array_int_StringName_Variant\\([^;]*"
                + "GDEXTENSION_VARIANT_TYPE_STRING_NAME,\\s*GD_STATIC_SN\\(u8\"\"\\),\\s*&(\\w+)\\);").matcher(body);
        assertTrue(call.find(), body);
        var input = call.group(1);
        var beforeCall = body.substring(0, call.start());
        // The ABI adapter can copy the nil carrier into a separate argument temporary.
        var copy = Pattern.compile("godot_Variant\\s+" + input + "\\s*=\\s*(\\w+);").matcher(beforeCall);
        if (copy.find()) {
            input = copy.group(1);
            beforeCall = beforeCall.substring(0, copy.start());
        }
        assertTrue(beforeCall.contains("godot_Variant " + input + " = godot_new_Variant_nil();"), body);

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "TypedArrayPropertyAbiProbeNode",
                        "RuntimeTypedArrayPropertyAbiProbe",
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(typedArrayPropertyExactProbeScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(
                runResult.stopSignalSeen(),
                () -> "The exact typed-array property probe should now reach the stop signal.\nOutput:\n" + combinedOutput
        );
        assertContainsAll(
                combinedOutput,
                "frontend typed array property ABI exact before set.",
                "frontend typed array property ABI exact after set.",
                GodotGdextensionTestRunner.TEST_STOP_SIGNAL
        );
        assertFalse(combinedOutput.contains("CrashHandlerException"), combinedOutput);
        assertFalse(combinedOutput.contains("signal 11"), combinedOutput);
    }

    private static @NotNull FrontendModule parseModule(
            @NotNull Path sourcePath,
            @NotNull String source,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        var parser = new GdScriptParserService();
        var parseDiagnostics = new DiagnosticManager();
        var unit = parser.parseUnit(sourcePath, source, parseDiagnostics);
        assertTrue(parseDiagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + parseDiagnostics.snapshot());
        return new FrontendModule("frontend_typed_array_abi_probe_module", List.of(unit), topLevelCanonicalNameMap);
    }

    private static @NotNull String typedArrayMetadataProbeSource() {
        return """
                class_name TypedArrayMetadataProbe
                extends Node
                
                var payloads: Array[StringName]
                
                func accept_payloads(values: Array[StringName]) -> int:
                    return values.size()
                
                func echo_payloads(values: Array[StringName]) -> Array[StringName]:
                    return values
                """;
    }

    private static @NotNull String typedArrayMethodAbiSource() {
        return """
                class_name TypedArrayMethodAbiProbe
                extends Node
                
                var accepted_calls: int
                
                func accept_payloads(payloads: Array[StringName]) -> int:
                    accepted_calls += 1
                    return accepted_calls * 10 + payloads.size()
                
                func read_accept_calls() -> int:
                    return accepted_calls
                """;
    }

    private static @NotNull String typedArrayPropertyAbiSource() {
        return """
                class_name TypedArrayPropertyAbiProbe
                extends Node
                
                var payloads: Array[StringName]
                
                func read_payload_size() -> int:
                    return payloads.size()
                """;
    }

    private static @NotNull String typedArrayMethodExactProbeScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "TypedArrayMethodAbiProbeNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var exact: Array[StringName] = [&"root", &"leaf"]
                    if exact.get_typed_builtin() == TYPE_STRING_NAME:
                        print("frontend typed array method ABI exact setup passed.")
                    else:
                        push_error("frontend typed array method ABI exact setup failed.")
                
                    print("frontend typed array method ABI exact before call.")
                    if target.call("accept_payloads", exact) != 12 or target.call("read_accept_calls") != 1:
                        push_error("typed array method result or invocation count did not match")
                        return
                    print("frontend typed array method ABI exact after call.")
                    print("Test stop.")
                """;
    }

    private static @NotNull String typedArrayPropertyExactProbeScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "TypedArrayPropertyAbiProbeNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var exact: Array[StringName] = [&"root"]
                    if exact.get_typed_builtin() == TYPE_STRING_NAME:
                        print("frontend typed array property ABI exact setup passed.")
                    else:
                        push_error("frontend typed array property ABI exact setup failed.")
                
                    print("frontend typed array property ABI exact before set.")
                    target.payloads = exact
                    var actual = target.payloads
                    if target.call("read_payload_size") != 1 or actual != exact or not actual.is_same_typed(exact):
                        push_error("typed array property did not keep the assigned elements and type")
                        return
                    print("frontend typed array property ABI exact after set.")
                    print("Test stop.")
                """;
    }

    private static void assertContainsAll(@NotNull String text, @NotNull String... needles) {
        for (var needle : needles) {
            assertTrue(
                    text.contains(needle),
                    () -> "Missing fragment `" + needle + "` in:\n" + text
            );
        }
    }
}
