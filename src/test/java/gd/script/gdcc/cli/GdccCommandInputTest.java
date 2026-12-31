package gd.script.gdcc.cli;

import gd.script.gdcc.api.API;
import gd.script.gdcc.api.CompileOptions;
import gd.script.gdcc.api.ModuleSnapshot;
import gd.script.gdcc.api.VfsEntrySnapshot;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.ClassIconRegistrationProbe;
import gd.script.gdcc.backend.c.build.GdextensionMetadataFile;
import gd.script.gdcc.backend.c.build.ModuleLocalGodotBindingFixtureProjectBuilder;
import gd.script.gdcc.cli.CliCompileTestSupport.Terminal;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.util.FileLockGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GdccCommandInputTest {
    @Test
    void relativeOutputsResolveInWorkingDirectory(@TempDir Path tempDir) throws Exception {
        // The filesystem caches the process working directory; changing user.dir cannot isolate relative paths.
        var log = tempDir.resolve("output.log");
        var process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                GdccCommandInputTest.class.getName(), tempDir.toString()
        ).directory(tempDir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Timed out testing relative CLI output");
            assertEquals(0, process.exitValue(), Files.readString(log));
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    public static void main(String[] args) throws IOException {
        var cwd = Path.of(args[0]);
        assertTrue(Files.isSameFile(cwd, Path.of("")));
        missingOutputUsesInputFileStemsAsModuleTarget(cwd);
        missingOutputKeepsRepeatedInputFileStems(cwd);
        outputWithoutParentUsesNamedDirectoryUnderCurrentWorkingDirectoryBeforeTaskCreation(cwd);
    }

    @Test
    void loadsInputFilesIntoOneModuleWithStableVirtualPathsAndDisplayPaths(@TempDir Path tempDir) throws IOException {
        var firstSource = writeSource(tempDir.resolve("one/main.gd"), validSource("FirstMain"));
        var secondSource = writeSource(tempDir.resolve("two/main.gd"), validSource("SecondMain"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                firstSource.toString(),
                secondSource.toString()
        );

        assertEquals(0, exitCode);
        assertEquals(List.of("demo"), terminal.api.listModules().stream().map(ModuleSnapshot::moduleId).toList());
        assertEquals(List.of("0000", "0001"), terminal.api.listDirectory("demo", "/src").stream()
                .map(VfsEntrySnapshot::name)
                .toList());

        assertSourceFile(terminal.api, "/src/0000/main.gd", firstSource.toString(), validSource("FirstMain"));
        assertSourceFile(terminal.api, "/src/0001/main.gd", secondSource.toString(), validSource("SecondMain"));
        assertEquals(List.of(firstSource.toString(), secondSource.toString()), terminal.api.getLastCompileResult("demo").sourcePaths());
    }

    private static void missingOutputUsesInputFileStemsAsModuleTarget(Path tempDir) throws IOException {
        var playerSource = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var enemySource = writeSource(tempDir.resolve("enemy.gd"), validSource("Enemy"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(playerSource.toString(), enemySource.toString());

        assertEquals(0, exitCode);
        assertEquals(List.of("player_enemy"), terminal.api.listModules().stream().map(ModuleSnapshot::moduleId).toList());
        assertEquals(Path.of("player_enemy").toAbsolutePath().normalize(),
                terminal.api.getCompileOptions("player_enemy").projectPath());
        assertEquals(List.of(playerSource.toString(), enemySource.toString()),
                CliCompileTestSupport.awaitLastResult(terminal.api, "player_enemy").sourcePaths());
    }

    private static void missingOutputKeepsRepeatedInputFileStems(Path tempDir) throws IOException {
        var firstSource = writeSource(tempDir.resolve("one/main.gd"), validSource("FirstMain"));
        var secondSource = writeSource(tempDir.resolve("two/main.gd"), validSource("SecondMain"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(firstSource.toString(), secondSource.toString());

        assertEquals(0, exitCode);
        assertEquals(List.of("main_main"), terminal.api.listModules().stream().map(ModuleSnapshot::moduleId).toList());
        assertEquals(Path.of("main_main").toAbsolutePath().normalize(),
                terminal.api.getCompileOptions("main_main").projectPath());
    }

    @Test
    void duplicateHostFileArgumentsStayDistinctInVirtualFileSystem(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validDefaultSource());
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_COMPILE_FAILED, exitCode);
        assertTrue(terminal.errText().contains("Compile failed: FRONTEND_FAILED"), terminal.errText());
        assertSourceFile(terminal.api, "/src/0000/player.gd", source.toString(), validDefaultSource());
        assertSourceFile(terminal.api, "/src/0001/player.gd", source.toString(), validDefaultSource());
    }

    @Test
    void missingInputFileFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var existingSource = writeSource(tempDir.resolve("player.gd"), validSource("ExistingPlayer"));
        var missingSource = tempDir.resolve("missing.gd");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                existingSource.toString(),
                missingSource.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Input file does not exist"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void directoryInputFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var directory = tempDir.resolve("source-dir");
        Files.createDirectories(directory);
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                directory.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Input path is a directory"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void nonGdInputFileFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var textFile = writeSource(tempDir.resolve("player.txt"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                textFile.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Input file must use .gd extension"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    /// File mode shares the output-directory lock with project mode: a second run targeting the
    /// same output must fail before creating a module.
    @Test
    void outputLockContentionFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var workDir = tempDir.resolve("build/demo");
        Files.createDirectories(workDir);
        var terminal = new Terminal();

        try (var ignored = FileLockGuard.tryAcquire(workDir.resolve(".gdcc.lock"))) {
            var exitCode = terminal.command().commandLine().execute(
                    "-o", workDir.toString(), source.toString());

            assertEquals(GdccCommand.EXIT_USAGE, exitCode);
            assertTrue(terminal.errText().contains("locked by another gdcc run"), terminal.errText());
            terminal.assertCompilerNotInvoked();
            assertTrue(terminal.api.listModules().isEmpty());
        }
    }

    @Test
    void invalidOutputPathFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var blankOutput = new Terminal();
        var rootOutput = new Terminal();

        var blankExitCode = blankOutput.command().commandLine().execute("-o", "", source.toString());
        var rootExitCode = rootOutput.command().commandLine().execute("-o", tempDir.getRoot().toString(), source.toString());

        assertEquals(GdccCommand.EXIT_USAGE, blankExitCode);
        assertTrue(blankOutput.errText().contains("Output path must not be blank"), blankOutput.errText());
        blankOutput.assertCompilerNotInvoked();
        assertTrue(blankOutput.api.listModules().isEmpty());

        assertEquals(GdccCommand.EXIT_USAGE, rootExitCode);
        assertTrue(rootOutput.errText().contains("Output path must include a module name"), rootOutput.errText());
        rootOutput.assertCompilerNotInvoked();
        assertTrue(rootOutput.api.listModules().isEmpty());
    }

    @Test
    void apiModuleCreationFailureIsRenderedAsUsageError(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();
        terminal.api.createModule("demo", "Existing Demo");

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Module 'demo' already exists"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertEquals(0, terminal.api.getModule("demo").rootEntryCount());
    }

    @ParameterizedTest
    @CsvSource({"4.5.1,V451", "4.8,V480", "4.8.0,V480"})
    void setsCompileOptionsFromOutputTargetAndGdeVersion(String gde, GodotVersion expected, @TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--gde",
                gde,
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(0, exitCode);
        var options = terminal.api.getCompileOptions("demo");
        assertEquals(expected, options.godotVersion());
        assertEquals(tempDir.resolve("build/demo").toAbsolutePath().normalize(), options.projectPath());
        assertDefaultNonCliCompileOptions(options);
    }

    @Test
    void unsupportedGdeReportsSupportedVersionsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();
        assertEquals(GdccCommand.EXIT_USAGE, terminal.command().commandLine().execute(
                "--gde", "4.8.1", "-o", tempDir.resolve("build/demo").toString(), source.toString()));
        var error = terminal.errText();
        assertTrue(error.contains("4.8.1") && error.contains("4.5.1") && error.contains("4.8.0"), error);
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void setsCompileOptionsFromOptimizationAndTargetOptions(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--optimize",
                "release",
                "--target",
                "web-wasm32",
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(0, exitCode);
        var options = terminal.api.getCompileOptions("demo");
        assertEquals(COptimizationLevel.RELEASE, options.optimizationLevel());
        assertEquals(TargetPlatform.WEB_WASM32, options.targetPlatform());
        assertEquals(new WebCoroutineBudget(256, 16), options.effectiveWebCoroutineBudget());
        assertFalse(options.strictMode());
        assertEquals(CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, options.outputMountRoot());
    }

    @Test
    void webFileModeUsesOnlyExplicitOptionsAndDefaultsEvenWithProject(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var project = Files.writeString(tempDir.resolve("project.godot"), """
                [gdcc]
                build/web_coro_stack_kib=31
                build/web_coro_asyncify_kib=24
                """);
        var terminal = new Terminal();
        var code = terminal.command().commandLine().execute("--target", "web-wasm32", "--web-coro-stack-kib", "320",
                "--project", project.toString(), "-o", tempDir.resolve("demo").toString(), source.toString());
        assertEquals(0, code, terminal.errText());
        assertEquals(new WebCoroutineBudget(320, 16), terminal.api.getCompileOptions("demo").effectiveWebCoroutineBudget());
    }

    @ParameterizedTest
    @CsvSource({"stack, 31", "asyncify, 0", "stack, 1.5", "asyncify, text", "stack, 4194287", "asyncify, 4294967297"})
    void invalidWebOptionsAreUsageErrorsBeforeCompilation(String size, String value, @TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();
        var code = terminal.command().commandLine().execute("--target", "web-wasm32", "--web-coro-" + size + "-kib",
                value, "-o", tempDir.resolve("demo").toString(), source.toString());
        assertEquals(GdccCommand.EXIT_USAGE, code);
        assertTrue(terminal.errText().replace('-', '_').contains("web_coro_" + size + "_kib"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void macosTargetOptionSelectsMacosPlatform(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--target",
                "macos-aarch64",
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(0, exitCode);
        assertEquals(TargetPlatform.MACOS_AARCH64, terminal.api.getCompileOptions("demo").targetPlatform());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void projectSidecarDoesNotTurnFileInputIntoAResourceLabel(boolean sidecar, @TempDir Path tempDir) throws Exception {
        var project = writeSource(tempDir.resolve("game/project.godot"), "config_version=5\n");
        var source = writeSource(tempDir.resolve("game/actors/hero.gd"),
                "@icon('../hero.svg')\nclass_name Hero\nextends Node\n");
        var build = tempDir.resolve("build/demo");
        var terminal = new Terminal();
        var cli = terminal.command().commandLine();
        var code = sidecar
                ? cli.execute("--project", project.toString(), "-o", build.toString(), source.toString())
                : cli.execute("-o", build.toString(), source.toString());
        assertEquals(0, code, terminal.errText());
        var warnings = terminal.errText().lines().filter(line -> line.startsWith("WARNING ")).toList();
        assertEquals(1, warnings.size(), terminal.errText());
        var warning = warnings.getFirst();
        assertTrue(warning.startsWith("WARNING sema.icon_path_without_base "
                + source.toString().replace('\\', '/') + ":1:1:"), warning);
        assertTrue(warning.contains("res://") && warning.contains("project.godot"), warning);
        assertEquals(sidecar, Files.isRegularFile(build.resolve("demo.gdextension")));
        assertEquals(Map.of("Hero", ""), ClassIconRegistrationProbe.capture(tempDir, Files.readString(build.resolve("entry.c"))));
    }

    @Test
    void projectOptionGeneratesGdextensionMetadataWhenInputsBelongToThatGodotProject(@TempDir Path tempDir)
            throws IOException {
        var projectFile = writeSource(tempDir.resolve("game/project.godot"), "config_version=5\n");
        var playerSource = writeSource(tempDir.resolve("game/src/player.gd"), validSource("Player"));
        var enemySource = writeSource(tempDir.resolve("game/src/enemy.gd"), validSource("Enemy"));
        var outputDir = tempDir.resolve("build/demo");
        var metadataPath = outputDir.resolve("demo.gdextension");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--project", projectFile.toString(),
                "-o", outputDir.toString(),
                playerSource.toString(),
                enemySource.toString()
        );

        assertEquals(0, exitCode);
        assertTrue(Files.isRegularFile(metadataPath));
        assertTrue(terminal.outText().contains("Metadata: " + metadataPath), terminal.outText());

        var targetPlatform = TargetPlatform.getNativePlatform();
        var expectedOutputBaseName = "demo_debug_" + targetPlatform.architecture.name().toLowerCase(Locale.ROOT);
        var expectedArtifactName = targetPlatform.sharedLibraryFileName(expectedOutputBaseName);
        var metadata = Files.readString(metadataPath, StandardCharsets.UTF_8);
        assertTrue(metadata.contains("[configuration]"), metadata);
        assertTrue(metadata.contains("entry_symbol = \"gdextension_entry\""), metadata);
        assertTrue(metadata.contains("compatibility_minimum = \"4.5\""), metadata);
        assertTrue(
                metadata.contains(GdextensionMetadataFile.libraryKey(COptimizationLevel.DEBUG, targetPlatform)
                        + " = \"" + expectedArtifactName + "\""),
                metadata
        );
    }

    @Test
    void projectOptionDoesNotGenerateGdextensionMetadataWhenAnInputBelongsToAnotherProject(@TempDir Path tempDir)
            throws IOException {
        var projectFile = writeSource(tempDir.resolve("game/project.godot"), "config_version=5\n");
        writeSource(tempDir.resolve("game/addon/project.godot"), "config_version=5\n");
        var source = writeSource(tempDir.resolve("game/addon/player.gd"), validSource("Player"));
        var outputDir = tempDir.resolve("build/demo");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--project", projectFile.toString(),
                "-o", outputDir.toString(),
                source.toString()
        );

        assertEquals(0, exitCode);
        assertFalse(Files.exists(outputDir.resolve("demo.gdextension")));
        assertFalse(terminal.outText().contains("Metadata:"), terminal.outText());
    }

    @Test
    void invalidProjectOptionFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--project", tempDir.resolve("not_project.txt").toString(),
                "-o", tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("--project must point to a project.godot file"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void missingProjectOptionFileFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--project", tempDir.resolve("game/project.godot").toString(),
                "-o", tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("--project file does not exist"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void nonRegularProjectOptionPathFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        Files.createDirectories(tempDir.resolve("game/project.godot"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--project", tempDir.resolve("game/project.godot").toString(),
                "-o", tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("--project path is not a regular file"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void invalidOptimizationOrTargetFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var invalidOpt = new Terminal();
        var invalidTarget = new Terminal();

        var invalidOptExitCode = invalidOpt.command().commandLine().execute(
                "--opt",
                "fast",
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );
        var invalidTargetExitCode = invalidTarget.command().commandLine().execute(
                "--target",
                "ios-x86-64",
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, invalidOptExitCode);
        assertTrue(invalidOpt.errText().contains("Unsupported --opt value 'fast'"), invalidOpt.errText());
        invalidOpt.assertCompilerNotInvoked();
        assertTrue(invalidOpt.api.listModules().isEmpty());

        assertEquals(GdccCommand.EXIT_USAGE, invalidTargetExitCode);
        assertTrue(invalidTarget.errText().contains("Unsupported --target value 'ios-x86-64'"), invalidTarget.errText());
        invalidTarget.assertCompilerNotInvoked();
        assertTrue(invalidTarget.api.listModules().isEmpty());
    }

    @Test
    void backendOptionSelectsCompilerKindAndDefaultsToAuto(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));

        // Pin a supported cross-target so the assertion is independent of the test host.
        var defaulted = new Terminal();
        var defaultedExitCode = defaulted.command().commandLine().execute(
                "--target", "linux-x86-64", "-o", tempDir.resolve("build/demo_auto").toString(), source.toString());
        assertEquals(0, defaultedExitCode);
        var defaultedOptions = defaulted.api.getCompileOptions("demo_auto");
        assertNull(defaultedOptions.cCompilerKind());
        assertEquals(CCompilerKind.JUSTCLANG, defaultedOptions.effectiveCCompilerKind());

        var tcc = new Terminal();
        var tccExitCode = tcc.command().commandLine().execute(
                "--backend", "tcc", "-o", tempDir.resolve("build/demo_tcc").toString(), source.toString());
        assertEquals(0, tccExitCode);
        assertEquals(CCompilerKind.TINY_CC, tcc.api.getCompileOptions("demo_tcc").cCompilerKind());

        // Spellings are case-insensitive like the other enum-style options.
        var zig = new Terminal();
        var zigExitCode = zig.command().commandLine().execute(
                "--backend", "ZIG", "-o", tempDir.resolve("build/demo_zig").toString(), source.toString());
        assertEquals(0, zigExitCode);
        assertEquals(CCompilerKind.ZIG_CC, zig.api.getCompileOptions("demo_zig").cCompilerKind());

        var clang = new Terminal();
        assertEquals(0, clang.command().commandLine().execute(
                "--backend", "JustClang", "-o", tempDir.resolve("build/demo_clang").toString(), source.toString()));
        assertEquals(CCompilerKind.JUSTCLANG, clang.api.getCompileOptions("demo_clang").cCompilerKind());
    }

    @Test
    void invalidBackendValueFailsBeforeCreatingModule(@TempDir Path tempDir) throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "--backend",
                "clang",
                "-o",
                tempDir.resolve("build/demo").toString(),
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Unsupported --backend value 'clang'"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    private static void outputWithoutParentUsesNamedDirectoryUnderCurrentWorkingDirectoryBeforeTaskCreation(Path tempDir)
            throws IOException {
        var source = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", "demo",
                "--class-map", "Player=Runtime__sub__Player",
                source.toString()
        );

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("reserved gdcc class-name sequence"), terminal.errText());
        assertEquals(Path.of("demo").toAbsolutePath().normalize(), terminal.api.getCompileOptions("demo").projectPath());
        terminal.assertCompilerNotInvoked();
    }

    @Test
    void outputTargetsUnderSharedParentUseIndependentHostBuildDirectories(@TempDir Path tempDir)
            throws IOException {
        var playerSource = writeSource(tempDir.resolve("player.gd"), validSource("Player"));
        var enemySource = writeSource(tempDir.resolve("enemy.gd"), validSource("Enemy"));
        var terminal = new Terminal();

        var playerExitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/player").toString(),
                playerSource.toString()
        );
        var enemyExitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/enemy").toString(),
                enemySource.toString()
        );

        assertEquals(0, playerExitCode);
        assertEquals(0, enemyExitCode);
        assertEquals(tempDir.resolve("build/player").toAbsolutePath().normalize(),
                terminal.api.getCompileOptions("player").projectPath());
        assertEquals(tempDir.resolve("build/enemy").toAbsolutePath().normalize(),
                terminal.api.getCompileOptions("enemy").projectPath());
        assertEquals(
                List.of(
                        tempDir.resolve("build/player/entry.c").toAbsolutePath().normalize(),
                        tempDir.resolve("build/player/engine_method_binds.h").toAbsolutePath().normalize(),
                        tempDir.resolve("build/player/object_fat_ptr_types.h").toAbsolutePath().normalize(),
                        tempDir.resolve("build/player/entry.h").toAbsolutePath().normalize()
                ),
                terminal.api.getLastCompileResult("player").generatedFiles()
        );
        assertEquals(
                List.of(
                        tempDir.resolve("build/enemy/entry.c").toAbsolutePath().normalize(),
                        tempDir.resolve("build/enemy/engine_method_binds.h").toAbsolutePath().normalize(),
                        tempDir.resolve("build/enemy/object_fat_ptr_types.h").toAbsolutePath().normalize(),
                        tempDir.resolve("build/enemy/entry.h").toAbsolutePath().normalize()
                ),
                terminal.api.getLastCompileResult("enemy").generatedFiles()
        );
    }

    @Test
    void moduleLocalBindingOutputKeepsCliGeneratedLinksAndNativeInputsStable(@TempDir Path tempDir)
            throws IOException {
        var source = writeSource(tempDir.resolve("module_local.gd"), validSource("ModuleLocalCliSmoke"));
        var outputDir = tempDir.resolve("build/demo");
        var compiler = CliCompileTestSupport.TestCompiler.succeeding();
        var builder = new ModuleLocalGodotBindingFixtureProjectBuilder(compiler);
        builder.setIgnoreSharedInclude(true);
        var terminal = new Terminal(
                compiler,
                CliCompileTestSupport.newApi(builder)
        );

        var exitCode = terminal.command().commandLine().execute(
                "-o",
                outputDir.toString(),
                source.toString()
        );

        var result = CliCompileTestSupport.awaitLastResult(terminal.api, "demo");
        var normalizedOutputDir = outputDir.toAbsolutePath().normalize();

        assertEquals(0, exitCode);
        assertEquals(
                List.of(
                        outputDir.resolve("entry.c").toAbsolutePath().normalize(),
                        outputDir.resolve("engine_method_binds.h").toAbsolutePath().normalize(),
                        outputDir.resolve("object_fat_ptr_types.h").toAbsolutePath().normalize(),
                        outputDir.resolve("entry.h").toAbsolutePath().normalize()
                ),
                result.generatedFiles()
        );
        assertEquals(
                List.of(
                        "/__build__/generated/entry.c",
                        "/__build__/generated/engine_method_binds.h",
                        "/__build__/generated/object_fat_ptr_types.h",
                        "/__build__/generated/entry.h",
                        "/__build__/artifacts/" + result.artifacts().getFirst().getFileName()
                ),
                result.outputLinks().stream().map(VfsEntrySnapshot.LinkEntrySnapshot::virtualPath).toList()
        );
        assertEquals(
                List.of(
                        normalizedOutputDir.resolve("entry.c"),
                        normalizedOutputDir.resolve("include/godot/godot_binding.c"),
                        normalizedOutputDir.resolve("include/gdcc/minicoro.c"),
                        normalizedOutputDir.resolve("include/gdcc/gdcc_coroutine.c"),
                        normalizedOutputDir.resolve("include/gdcc/gdcc_hrx.c")
                ),
                compiler.lastCFiles().stream().map(path -> path.toAbsolutePath().normalize()).toList()
        );
        assertEquals(
                List.of(
                        normalizedOutputDir.resolve("include/gdcc"),
                        normalizedOutputDir.resolve("include/godot")
                ),
                compiler.lastIncludeDirs().stream().map(path -> path.toAbsolutePath().normalize()).toList()
        );

        var bindHeader = Files.readString(outputDir.resolve("engine_method_binds.h"), StandardCharsets.UTF_8);
        assertTrue(bindHeader.contains("static inline godot_int godot_Probe_READY(void)"), bindHeader);
    }

    private static void assertSourceFile(API api, String virtualPath, String displayPath, String source) {
        var entry = assertInstanceOf(VfsEntrySnapshot.FileEntrySnapshot.class, api.readEntry("demo", virtualPath));
        assertEquals(virtualPath, entry.virtualPath());
        assertEquals(displayPath, entry.path());
        assertEquals(source, api.readFile("demo", virtualPath));
    }

    private static Path writeSource(Path path, String source) throws IOException {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, source, StandardCharsets.UTF_8);
    }

    private static String validSource(String className) {
        return """
                class_name %s
                extends RefCounted
                
                func value() -> int:
                    return 3
                """.formatted(className);
    }

    private static String validDefaultSource() {
        return """
                extends RefCounted
                
                func value() -> int:
                    return 3
                """;
    }

    private static void assertDefaultNonCliCompileOptions(CompileOptions options) {
        assertEquals(COptimizationLevel.DEBUG, options.optimizationLevel());
        assertEquals(TargetPlatform.getNativePlatform(), options.targetPlatform());
        assertFalse(options.strictMode());
        assertEquals(CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, options.outputMountRoot());
    }
}
