package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EngineTest
public class GodotGdextensionTestRunnerTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    @TempDir
    private Path tempDir;

    @Test
    void nativeCompilerPreservesZigOnlyHostsWithoutHidingBundledCompilerFailures() {
        assertEquals(CCompilerKind.ZIG_CC, GodotProjectFixture.nativeCompiler(TargetPlatform.LINUX_RISCV64));
        assertEquals(CCompilerKind.ZIG_CC, GodotProjectFixture.nativeCompiler(TargetPlatform.WINDOWS_AARCH64));
        for (var host : List.of(TargetPlatform.LINUX_X86_64, TargetPlatform.LINUX_AARCH64,
                TargetPlatform.MACOS_X86_64, TargetPlatform.MACOS_AARCH64, TargetPlatform.WINDOWS_X86_64)) {
            assertEquals(CCompilerKind.JUSTCLANG, GodotProjectFixture.nativeCompiler(host), host.name());
        }
    }

    @Test
    void startupTimeoutReapsAProcessThatAppearsAfterTheDeadline() throws Exception {
        var process = new FakeProcess(0, "", true);
        var release = new CountDownLatch(1);
        try {
            var failure = assertThrows(IOException.class, () ->
                    GodotGdextensionTestRunner.startProcess(() -> {
                        release.await();
                        return process;
                    }, Duration.ofMillis(50)));
            assertTrue(failure.getMessage().contains("Timed out"));
        } finally {
            release.countDown();
        }
        assertTrue(process.waitFor(5, TimeUnit.SECONDS));
    }

    @Test
    void concurrentProjectsHaveSeparateTemplatesAndUserHomes() throws Exception {
        var first = GodotProjectFixture.create(tempDir);
        var second = GodotProjectFixture.create(tempDir);
        var script = Files.readString(second.resolve("root.gd"));
        Files.writeString(first.resolve("root.gd"), "changed");
        assertEquals(script, Files.readString(second.resolve("root.gd")));
        assertFalse(Files.exists(second.resolve(".godot")));
        assertFalse(Files.exists(second.resolve("bin")));

        var a = new ProcessBuilder();
        var b = new ProcessBuilder();
        GodotProjectFixture.isolateUser(a, first.resolve(".home"));
        GodotProjectFixture.isolateUser(b, second.resolve(".home"));
        for (var key : List.of("HOME", "APPDATA", "LOCALAPPDATA", "USERPROFILE", "XDG_DATA_HOME",
                "XDG_CONFIG_HOME", "XDG_CACHE_HOME")) {
            assertTrue(Path.of(a.environment().get(key)).startsWith(first));
            assertTrue(Path.of(b.environment().get(key)).startsWith(second));
        }
    }

    @Test
    void completeOutputIncludesDiagnosticsAcrossTheStopMarker() throws Exception {
        Files.writeString(tempDir.resolve("project.godot"), "config_version=5\n");
        Files.writeString(tempDir.resolve("main.tscn"), """
                [gd_scene load_steps=2 format=3]

                [ext_resource type="Script" path="res://probe.gd" id="1"]

                [node name="Probe" type="Node"]
                script = ExtResource("1")
                """);
        Files.writeString(tempDir.resolve("probe.gd"), """
                extends Node
                func _ready():
                    get_tree().quit()

                func _exit_tree():
                    printerr("before stop")
                    print("Test stop.")
                    OS.delay_msec(50)
                    printerr("after stop")
                """);
        try (var runner = new GodotGdextensionTestRunner(tempDir)) {
            var result = runner.runWithCompleteOutput(GodotGdextensionTestRunner.defaultRunOptions(true));
            assertTrue(result.stopSignalSeen(), result::combinedOutput);
            assertTrue(result.stderr().contains("before stop"), result::combinedOutput);
            assertTrue(result.stderr().contains("after stop"), result::combinedOutput);
        }
    }

    @Test
    public void prepareProjectShouldWriteGodotExtensionListConfig() throws Exception {
        var projectDir = tempDir.resolve("project");
        var staleExtensionListPath = projectDir.resolve(".godot").resolve("extension_list.cfg");
        Files.createDirectories(staleExtensionListPath.getParent());
        Files.writeString(staleExtensionListPath, "res://stale.gdextension\n", StandardCharsets.UTF_8);

        var runner = new GodotGdextensionTestRunner(projectDir);
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(createPortableDynamicLibraryArtifacts(), List.of(), null), TARGET);

        assertTrue(Files.isDirectory(projectDir.resolve(".godot")));
        var descriptor = projectDir.resolve("GDExtensionTest.gdextension");
        assertTrue(Files.readAllLines(descriptor).contains("compatibility_minimum = \"" + TARGET.compatibilityMinimum + "\""));
        assertTrue(Files.exists(projectDir.resolve("main.tscn")));
        assertEquals(
                "res://GDExtensionTest.gdextension\n",
                Files.readString(staleExtensionListPath, StandardCharsets.UTF_8)
        );
    }

    @Test
    public void prepareProjectShouldAcceptWasmArtifactAsDynamicLibrary() throws Exception {
        var projectDir = tempDir.resolve("project");
        var artifactDir = tempDir.resolve("artifacts");
        Files.createDirectories(artifactDir);
        var wasmLibrary = artifactDir.resolve("demo_debug_wasm32.wasm");
        Files.writeString(wasmLibrary, "", StandardCharsets.UTF_8);

        var runner = new GodotGdextensionTestRunner(projectDir);
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(List.of(wasmLibrary), List.of(), null), TARGET);

        assertTrue(Files.exists(projectDir.resolve("bin/demo_debug_wasm32.wasm")));
        var gdextensionText = Files.readString(projectDir.resolve("GDExtensionTest.gdextension"), StandardCharsets.UTF_8);
        assertTrue(gdextensionText.contains("res://bin/demo_debug_wasm32.wasm"), gdextensionText);
    }

    @Test
    public void prepareProjectShouldCopyGeneratedArtifactsIntoProjectBin() throws Exception {
        var projectDir = tempDir.resolve("project");
        var artifactDir = tempDir.resolve("artifacts");
        Files.createDirectories(artifactDir);
        var library = artifactDir.resolve("libgdcc_benchmark_release_x86_64.so");
        var header = artifactDir.resolve("entry.h");
        Files.writeString(library, "native-library", StandardCharsets.UTF_8);
        Files.writeString(header, "native-header", StandardCharsets.UTF_8);

        var runner = new GodotGdextensionTestRunner(projectDir);
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                List.of(library, header),
                List.of(),
                null
        ), TARGET);

        assertEquals("native-library", Files.readString(projectDir.resolve("bin/libgdcc_benchmark_release_x86_64.so"), StandardCharsets.UTF_8));
        assertEquals("native-header", Files.readString(projectDir.resolve("bin/entry.h"), StandardCharsets.UTF_8));
    }

    @Test
    public void prepareProjectShouldRejectMissingGeneratedArtifact() throws Exception {
        var projectDir = tempDir.resolve("project");
        var artifactDir = tempDir.resolve("artifacts");
        Files.createDirectories(artifactDir);
        var missingLibrary = artifactDir.resolve("libgdcc_benchmark_release_x86_64.so");

        var runner = new GodotGdextensionTestRunner(projectDir);
        var error = assertThrows(IOException.class, () -> runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                List.of(missingLibrary),
                List.of(),
                null
        ), TARGET));

        assertTrue(error.getMessage().contains("Artifact not found"));
        assertTrue(error.getMessage().contains(missingLibrary.getFileName().toString()));
    }

    @Test
    public void prepareProjectShouldInstallManagedScriptResourcesAndUseReleaseLibraryKey() throws Exception {
        var projectDir = tempDir.resolve("project");
        var runner = new GodotGdextensionTestRunner(projectDir);
        var setup = new GodotGdextensionTestRunner.ProjectSetup(
                createPortableDynamicLibraryArtifacts(),
                List.of(
                        new GodotGdextensionTestRunner.SceneNodeSpec("CompiledTarget", "BenchmarkCompiled", ".", Map.of()),
                        new GodotGdextensionTestRunner.SceneNodeSpec(
                                "InterpreterTarget",
                                "Node",
                                ".",
                                Map.of("process_mode", "1"),
                                "res://benchmark/interpreter/algorithm/int_loop.gd"
                        )
                ),
                List.of(new ScriptResourceSpec(
                        "res://benchmark/interpreter/algorithm/int_loop.gd",
                        "extends Node\n"
                )),
                null,
                COptimizationLevel.RELEASE
        );

        runner.prepareProject(setup, TARGET);

        var installedScript = projectDir.resolve("benchmark/interpreter/algorithm/int_loop.gd");
        assertEquals("extends Node\n", Files.readString(installedScript, StandardCharsets.UTF_8));
        var sceneText = Files.readString(projectDir.resolve("main.tscn"), StandardCharsets.UTF_8);
        var resource = Pattern.compile(
                "(?m)^\\[ext_resource [^]]*path=\"res://benchmark/interpreter/algorithm/int_loop\\.gd\" [^]]*id=\"([^\"]+)\"")
                .matcher(sceneText);
        assertTrue(resource.find(), sceneText);
        var target = Pattern.compile("(?m)^\\[node name=\"InterpreterTarget\"[^]]*]([^\\[]*)").matcher(sceneText);
        assertTrue(target.find(), sceneText);
        assertTrue(target.group(1).contains("script = ExtResource(\"" + resource.group(1) + "\")"), sceneText);
        assertTrue(target.group(1).contains("process_mode = 1"), sceneText);
        var gdextensionText = Files.readString(projectDir.resolve("GDExtensionTest.gdextension"), StandardCharsets.UTF_8);
        assertTrue(gdextensionText.contains("[libraries]"));
        assertTrue(gdextensionText.contains(".release = "), gdextensionText);
        assertTrue(gdextensionText.contains(".debug = "), gdextensionText);
    }

    @Test
    public void prepareProjectShouldRemoveStaleManagedScriptResourcesBetweenCases() throws Exception {
        var projectDir = tempDir.resolve("project");
        var runner = new GodotGdextensionTestRunner(projectDir);
        var staleScript = projectDir.resolve("benchmark/interpreter/stale_case.gd");
        Files.createDirectories(staleScript.getParent());
        Files.writeString(staleScript, "extends Node\n", StandardCharsets.UTF_8);

        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                createPortableDynamicLibraryArtifacts(),
                List.of(),
                List.of(new ScriptResourceSpec(
                        "res://benchmark/interpreter/current_case.gd",
                        "extends Node\n"
                )),
                null,
                COptimizationLevel.RELEASE
        ), TARGET);

        assertFalse(Files.exists(staleScript), "Stale benchmark script should be removed before installing the next case");
        assertTrue(Files.exists(projectDir.resolve("benchmark/interpreter/current_case.gd")));
    }

    @Test
    public void prepareProjectShouldRejectSceneScriptThatWasNotDeclaredAsManagedResource() {
        var projectDir = tempDir.resolve("project");
        var runner = new GodotGdextensionTestRunner(projectDir);

        var error = assertThrows(IOException.class, () -> runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                createPortableDynamicLibraryArtifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "InterpreterTarget",
                        "Node",
                        ".",
                        Map.of(),
                        "res://benchmark/interpreter/missing.gd"
                )),
                List.of(),
                null,
                COptimizationLevel.RELEASE
        ), TARGET));

        assertTrue(error.getMessage().contains("missing.gd"));
    }

    @Test
    public void closeWaitsForTheOwnedProcessAndIsIdempotent() throws Exception {
        var process = new FakeProcess(0, "", true);
        try (var runner = new GodotGdextensionTestRunner(tempDir, process)) {
            assertTrue(process.isAlive());
            // The implicit second close on leaving the block checks idempotence.
            runner.close();
            assertFalse(process.isAlive(), "temporary project cleanup must not race a live Godot process");
        }
    }

    @Test
    public void defaultRunOptionsShouldAllowPerRunFrameBudgetOverride() {
        var runOptions = GodotGdextensionTestRunner.defaultRunOptions(true);
        var customRunOptions = runOptions.withQuitAfterFrames(60);

        assertEquals(10, runOptions.quitAfterFrames());
        assertTrue(runOptions.headless());
        assertEquals(60, customRunOptions.quitAfterFrames());
        assertTrue(customRunOptions.headless());
        assertEquals(runOptions.processTimeout(), customRunOptions.processTimeout());
        assertEquals(runOptions.forceKillDelay(), customRunOptions.forceKillDelay());
    }

    private List<Path> createPortableDynamicLibraryArtifacts() throws Exception {
        var artifactDir = tempDir.resolve("artifacts");
        Files.createDirectories(artifactDir);
        var linuxLibrary = artifactDir.resolve("libgdcc_test.so");
        var windowsLibrary = artifactDir.resolve("gdcc_test.dll");
        var macosLibrary = artifactDir.resolve("libgdcc_test.dylib");
        Files.writeString(linuxLibrary, "", StandardCharsets.UTF_8);
        Files.writeString(windowsLibrary, "", StandardCharsets.UTF_8);
        Files.writeString(macosLibrary, "", StandardCharsets.UTF_8);
        return List.of(linuxLibrary, windowsLibrary, macosLibrary);
    }
}
