package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EngineTest
class Godot48TargetEngineTest {
    @TempDir
    private Path workspace;

    private static final String BASE = """
            class_name TargetBase
            extends RefCounted

            func score() -> int:
                return -1

            func check_api(v: Vector2, basis: Basis, supported: bool) -> bool:
                return v.inverse() == Vector2(0.5, 0.25) and basis.is_orthonormal() and AccessibilityServer.is_supported() == supported

            func character(code: int) -> String:
                return char(code)

            func write_point(poly: Polygon2D) -> void:
                poly.polygon[0] = Vector2(9, 9)
            """;

    private static final String DRIVER = """
            extends SceneTree
            var existing: TargetBase
            var generation := 1

            func _process(_delta: float) -> bool:
                if generation == 1:
                    existing = ClassDB.instantiate("TargetLeaf")
                elif not FileAccess.file_exists("res://hr_swap.flag"):
                    return false
                elif GDExtensionManager.reload_extension("res://HotReloadTest.gdextension") != OK:
                    print("HR_FAIL reload")
                    return true
                var fresh: TargetBase = ClassDB.instantiate("TargetLeaf")
                if fresh.score() != generation or existing.score() != generation:
                    print("HR_FAIL dispatch")
                    return true
                if not existing.check_api(Vector2(2, 4), Basis.IDENTITY, AccessibilityServer.is_supported()):
                    print("HR_FAIL API")
                    return true
                for code in [0, 0xD800, 0x110000, 4294967295]:
                    if fresh.character(code) != String.chr(0xFFFD):
                        print("HR_FAIL char ", code)
                        return true
                var poly := Polygon2D.new()
                poly.polygon = PackedVector2Array([Vector2.ZERO])
                existing.write_point(poly)
                var point := poly.polygon[0]
                poly.free()
                if point != Vector2(9, 9):
                    print("HR_FAIL writeback ", point)
                    return true
                print("HR_PHASE", generation, "_OK")
                generation += 1
                return generation > 2
            """;

    @Test
    void newApiAndLanguageSemanticsSurviveReloadOnOverridingInstances() throws Exception {
        Assumptions.assumeTrue(GodotGdextensionTestRunner.engineVersion().atLeast(4, 8), "Requires Godot 4.8+");
        GodotProjectFixture.requireNativeCompiler();
        var root = workspace;
        try (var session = new GodotEditorHotReloadTestSession(root.resolve("project"), GodotVersion.V480)) {
            for (var generation = 1; generation <= 2; generation++) {
                var leaf = """
                        class_name TargetLeaf
                        extends TargetBase

                        func score() -> int:
                            return %d
                        """.formatted(generation);
                var library = GodotEditorHotReloadIntegrationTest.buildReloadLibrary("target48",
                        Map.of("base.gd", BASE, "leaf.gd", leaf), root.resolve("build"), GodotVersion.V480);
                if (generation == 1) {
                    session.prepareProject(library, DRIVER);
                    session.start();
                } else {
                    session.swapLibrary(library);
                }
                session.awaitMarker("HR_PHASE" + generation + "_OK");
            }
            assertEquals(0, session.awaitExit(), session::combinedOutput);
            assertTrue(session.failLines().isEmpty(), session::combinedOutput);
            assertFalse(session.combinedOutput().contains("already has member"), session::combinedOutput);
        }
    }
}
