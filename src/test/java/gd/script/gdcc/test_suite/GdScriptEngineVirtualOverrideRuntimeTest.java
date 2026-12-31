package gd.script.gdcc.test_suite;

import gd.script.gdcc.backend.c.build.EngineTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EngineTest
class GdScriptEngineVirtualOverrideRuntimeTest {
    private static final String PHYSICS_PROCESS_SCRIPT_RESOURCE_PATH =
            "runtime/virtual/physics_process_called_and_delta_valid.gd";
    private static final List<String> SCRIPT_RESOURCE_PATHS = List.of(
            PHYSICS_PROCESS_SCRIPT_RESOURCE_PATH,
            "runtime/virtual/engine_virtual_three_level_forwarding.gd",
            "runtime/virtual/mixed_engine_virtual_and_vtable.gd",
            "runtime/virtual/onready_base_before_subclass.gd",
            "runtime/virtual/onready_coroutine_entry_init.gd",
            "runtime/virtual/onready_ctor_window_fail_closed.gd",
            "runtime/virtual/onready_export_override.gd",
            "runtime/virtual/onready_inherited_ready_derived_onready.gd",
            "runtime/virtual/onready_internal_first_call.gd",
            "runtime/virtual/onready_node_literal_lookup.gd",
            "runtime/virtual/onready_node_literal_replay.gd",
            "runtime/virtual/onready_ready_time_init.gd",
            "runtime/virtual/onready_replay_with_request_ready.gd",
            "runtime/virtual/onready_super_no_replay.gd",
            "runtime/virtual/onready_without_user_ready.gd",
            "runtime/virtual/process_called_and_delta_valid.gd",
            "runtime/virtual/ready_called_once.gd",
            "runtime/virtual/ready_parent_chain_dispatch.gd"
    );
    private static final Path SCRIPT_ROOT = Path.of("src", "test", "test_suite", "unit_test", "script");
    private static final Path VALIDATION_ROOT = Path.of("src", "test", "test_suite", "unit_test", "validation");

    @Test
    void virtualRuntimeFixturesRemainBundledAndPaired() throws Exception {
        var discoveredScriptPaths = new GdScriptUnitTestCompileRunner().listScriptResourcePaths();
        for (var scriptResourcePath : SCRIPT_RESOURCE_PATHS) {
            assertTrue(
                    discoveredScriptPaths.contains(scriptResourcePath),
                    () -> "Bundled unit-test script set did not include " + scriptResourcePath
            );
            assertTrue(
                    Files.exists(SCRIPT_ROOT.resolve(scriptResourcePath)),
                    () -> "Source fixture missing on disk: " + scriptResourcePath
            );
            assertTrue(
                    Files.exists(VALIDATION_ROOT.resolve(scriptResourcePath)),
                    () -> "Validation fixture missing on disk: " + scriptResourcePath
            );
        }
    }

    @Test
    void virtualRuntimeFixturesRelyOnEngineDrivenProcessingOnly() throws IOException {
        var manualToggle = Pattern.compile("\\bset_(?:physics_)?process\\s*\\(");
        for (var path : SCRIPT_RESOURCE_PATHS) {
            for (var root : List.of(SCRIPT_ROOT, VALIDATION_ROOT)) {
                var source = Files.readString(root.resolve(path));
                var code = source.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|#[^\\n]*", "");
                assertFalse(manualToggle.matcher(code).find(), path);
                assertFalse(Pattern.compile("(?m)^\\s*#\\s*gdcc-test:\\s*quit_after_frames\\s*=").matcher(source).find(), path);
            }
        }
        assertWaitsForFrame("process_called_and_delta_valid", "process_frame");
        assertWaitsForFrame("engine_virtual_three_level_forwarding", "process_frame");
        assertWaitsForFrame("physics_process_called_and_delta_valid", "physics_frame");
    }

    private static void assertWaitsForFrame(String fixture, String frame) throws IOException {
        var path = VALIDATION_ROOT.resolve("runtime/virtual/" + fixture + ".gd");
        var await = Pattern.compile("(?m)^\\s*await\\s+get_tree\\s*\\(\\s*\\)\\s*\\.\\s*" + frame + "\\b");
        assertTrue(await.matcher(Files.readString(path)).find(), path::toString);
    }
}
