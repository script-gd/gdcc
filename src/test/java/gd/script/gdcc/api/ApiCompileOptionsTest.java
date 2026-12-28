package gd.script.gdcc.api;

import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiCompileOptionsTest {
    @Test
    void legacyOptionsDefaultWebSizesOnlyForWeb() {
        var legacy = new CompileOptions(GodotVersion.V451, null, COptimizationLevel.DEBUG,
                TargetPlatform.WEB_WASM32, false, "/out", null, true);
        assertNull(legacy.webCoroStackKiB());
        assertNull(legacy.webCoroAsyncifyKiB());
        assertEquals(new WebCoroutineBudget(256, 16), legacy.effectiveWebCoroutineBudget());
        var partial = new CompileOptions(GodotVersion.V451, null, COptimizationLevel.DEBUG,
                TargetPlatform.WEB_WASM32, false, "/out", null, true, null, 24);
        assertEquals(new WebCoroutineBudget(256, 24), partial.effectiveWebCoroutineBudget());
        assertThrows(IllegalArgumentException.class, () -> new CompileOptions(GodotVersion.V451, null,
                COptimizationLevel.DEBUG, TargetPlatform.WEB_WASM32, false, "/out", null, true, 31, 1));
        assertNull(new CompileOptions(GodotVersion.V451, null, COptimizationLevel.DEBUG,
                TargetPlatform.LINUX_X86_64, false, "/out", null, true, 31, 0).effectiveWebCoroutineBudget());
    }

    @Test
    void switchingTargetInvalidatesAnalysisEvenWhenSourceIsUnchanged() {
        try (var api = new API()) {
            api.createModule("demo", "Demo");
            api.putFile("demo", "/src/main.gd", """
                    class_name VersionProbe
                    extends RefCounted

                    func probe(v: Vector2) -> Vector2:
                        return v.inverse()
                    """);
            assertTrue(api.analyze("demo").hasErrors());
            var defaults = CompileOptions.defaults();
            assertEquals(GodotVersion.V451, defaults.godotVersion());
            for (var version : List.of(GodotVersion.V480, GodotVersion.V451)) {
                var previous = Objects.requireNonNull(api.getLatestAnalysisSnapshot("demo"));
                api.setCompileOptions("demo", new CompileOptions(version, null, defaults.optimizationLevel(),
                        defaults.targetPlatform(), false, defaults.outputMountRoot()));
                var current = api.getModuleContentVersion("demo").contentVersion();
                assertTrue(current > previous.snapshotVersion());
                var analysis = api.analyze("demo");
                assertTrue(analysis.completed());
                assertEquals(version == GodotVersion.V451, analysis.hasErrors(), analysis::toString);
                var refreshed = Objects.requireNonNull(api.getLatestAnalysisSnapshot("demo"));
                assertEquals(current, refreshed.snapshotVersion());
                assertEquals(version, refreshed.godotVersion());
            }
        }
    }

    @Test
    void setCompileOptionsReplacesModuleSnapshotAndDoesNotLeakAcrossRecreate() {
        var api = new API();
        api.createModule("demo", "Demo");

        var projectPath = Path.of("tmp", "demo-build");
        var updatedOptions = new CompileOptions(
                GodotVersion.V451,
                projectPath,
                COptimizationLevel.RELEASE,
                TargetPlatform.WEB_WASM32,
                true,
                " /artifacts "
        );

        var returned = api.setCompileOptions("demo", updatedOptions);

        assertEquals(updatedOptions, returned);
        assertEquals(projectPath, returned.projectPath());
        assertEquals(COptimizationLevel.RELEASE, returned.optimizationLevel());
        assertEquals(TargetPlatform.WEB_WASM32, returned.targetPlatform());
        assertEquals("/artifacts", returned.outputMountRoot());
        assertEquals(returned, api.getCompileOptions("demo"));
        assertEquals(returned, api.getModule("demo").compileOptions());

        api.deleteModule("demo");
        var recreated = api.createModule("demo", "Demo Recreated");

        assertEquals(CompileOptions.defaults(), recreated.compileOptions());
        assertEquals(CompileOptions.defaults(), api.getCompileOptions("demo"));
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    void compileOptionsBoundaryValidationAndApiSetterFailuresStayExplicit() {
        var nullGodotVersion = assertThrows(
                NullPointerException.class,
                () -> new CompileOptions(null, null, COptimizationLevel.DEBUG, TargetPlatform.WEB_WASM32, false, "/build")
        );
        assertEquals("godotVersion must not be null", nullGodotVersion.getMessage());

        var blankProjectPath = assertThrows(
                IllegalArgumentException.class,
                () -> new CompileOptions(
                        GodotVersion.V451,
                        Path.of(""),
                        COptimizationLevel.DEBUG,
                        TargetPlatform.WEB_WASM32,
                        false,
                        "/build"
                )
        );
        assertEquals("projectPath must not be blank", blankProjectPath.getMessage());

        var nullOptimization = assertThrows(
                NullPointerException.class,
                () -> new CompileOptions(GodotVersion.V451, null, null, TargetPlatform.WEB_WASM32, false, "/build")
        );
        assertEquals("optimizationLevel must not be null", nullOptimization.getMessage());

        var nullTargetPlatform = assertThrows(
                NullPointerException.class,
                () -> new CompileOptions(GodotVersion.V451, null, COptimizationLevel.DEBUG, null, false, "/build")
        );
        assertEquals("targetPlatform must not be null", nullTargetPlatform.getMessage());

        var invalidMountRoot = assertThrows(
                IllegalArgumentException.class,
                () -> new CompileOptions(
                        GodotVersion.V451,
                        null,
                        COptimizationLevel.DEBUG,
                        TargetPlatform.WEB_WASM32,
                        false,
                        "build/output"
                )
        );
        assertEquals("outputMountRoot path must start with '/': 'build/output'", invalidMountRoot.getMessage());

        var blankMountRoot = assertThrows(
                IllegalArgumentException.class,
                () -> new CompileOptions(
                        GodotVersion.V451,
                        null,
                        COptimizationLevel.DEBUG,
                        TargetPlatform.WEB_WASM32,
                        false,
                        "   "
                )
        );
        assertEquals("outputMountRoot must not be blank", blankMountRoot.getMessage());

        var api = new API();
        api.createModule("demo", "Demo");

        var nullCompileOptions = assertThrows(
                NullPointerException.class,
                () -> api.setCompileOptions("demo", null)
        );
        assertEquals("compileOptions must not be null", nullCompileOptions.getMessage());
    }

    @Test
    void automaticCompilerDependsOnTargetNotOptimizationOrHost() {
        var defaults = CompileOptions.defaults();
        assertNull(defaults.cCompilerKind());
        for (var platform : TargetPlatform.values()) {
            var expected = switch (platform) {
                case LINUX_X86_64, LINUX_AARCH64, WINDOWS_X86_64, WINDOWS_AARCH64, MACOS_X86_64, MACOS_AARCH64,
                     WEB_WASM32 -> CCompilerKind.JUSTCLANG;
                case LINUX_RISCV64, ANDROID_X86_64, ANDROID_AARCH64 -> CCompilerKind.ZIG_CC;
            };
            if (platform == defaults.targetPlatform()) {
                assertEquals(expected, defaults.effectiveCCompilerKind());
            }
            for (var level : COptimizationLevel.values()) {
                var auto = new CompileOptions(GodotVersion.V451, null, level, platform, false, "/build");
                var explicitNull = new CompileOptions(GodotVersion.V451, null, level, platform, false, "/build", null);
                assertEquals(auto, explicitNull);
                assertNull(auto.cCompilerKind());
                assertEquals(expected, auto.effectiveCCompilerKind(), platform + " " + level);
                for (var explicit : CCompilerKind.values()) {
                    var options = new CompileOptions(GodotVersion.V451, null, level, platform, false, "/build", explicit);
                    assertEquals(explicit, options.effectiveCCompilerKind(), platform + " " + level);
                }
            }
        }
    }

    @Test
    void apiSetCompileOptionsRoundTripsTheCompilerKind() {
        var api = new API();
        api.createModule("demo", "Demo");

        var zig = new CompileOptions(
                GodotVersion.V451, null, COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform(),
                false, CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, CCompilerKind.ZIG_CC);
        assertEquals(CCompilerKind.ZIG_CC, api.setCompileOptions("demo", zig).cCompilerKind());
        assertEquals(zig, api.getCompileOptions("demo"));

        var auto = new CompileOptions(
                GodotVersion.V451, null, COptimizationLevel.RELEASE, TargetPlatform.getNativePlatform(),
                false, CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, null);
        assertNull(api.setCompileOptions("demo", auto).cCompilerKind());
        assertEquals(auto, api.getCompileOptions("demo"));
    }

    @Test
    void stripNativeSymbolsDefaultsToFalseAndRoundTripsThroughTheApi() {
        // Every pre-strip constructor shape leaves the flag unset, so existing builds keep
        // zig's default DWARF output and full symbol table byte-identically.
        assertNull(CompileOptions.defaults().stripNativeSymbols());
        assertFalse(CompileOptions.defaults().isStripNativeSymbols());
        var sixArg = new CompileOptions(
                GodotVersion.V451, null, COptimizationLevel.RELEASE, TargetPlatform.LINUX_X86_64, false, "/build");
        assertNull(sixArg.stripNativeSymbols());
        assertFalse(sixArg.isStripNativeSymbols());
        var sevenArgNull = new CompileOptions(
                GodotVersion.V451, null, COptimizationLevel.RELEASE, TargetPlatform.LINUX_X86_64, false, "/build", null);
        assertFalse(sevenArgNull.isStripNativeSymbols());

        var api = new API();
        api.createModule("demo", "Demo");
        var stripped = new CompileOptions(
                GodotVersion.V451, null, COptimizationLevel.RELEASE, TargetPlatform.LINUX_X86_64,
                false, CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, CCompilerKind.ZIG_CC, true);
        assertTrue(stripped.isStripNativeSymbols());
        assertEquals(stripped, api.setCompileOptions("demo", stripped));
        assertTrue(api.getCompileOptions("demo").isStripNativeSymbols());
    }
}
