package gd.script.gdcc.cli;

import gd.script.gdcc.api.API;
import gd.script.gdcc.api.ModuleSnapshot;
import gd.script.gdcc.api.VfsEntrySnapshot;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.ClassIconRegistrationProbe;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.cli.CliCompileTestSupport.Terminal;

import gd.script.gdcc.util.FileLockGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Project-mode end-to-end coverage: `gdcc <project.godot> [x.gd ...]` collects auto-discovered
/// `.gd3` plus explicit `.gd` into one module compile, with project settings merged under
/// explicit CLI options.
class GdccCommandProjectIntegrationTest {
    @Test
    void mappedIconsUseDeclaringResourcePathsAndAFailedBuildKeepsThePublication(@TempDir Path tempDir) throws Exception {
        var root = tempDir.resolve("game");
        var project = writeProject(root, "Icons", "");
        var hero = writeFile(root.resolve("actors/hero.gd3"), "@icon('../art/hero.svg')\nclass_name Hero\nextends Node\n");
        writeFile(root.resolve("enemies/boss.gd3"), "class_name Boss\nextends Hero\n");
        var helper = writeFile(root.resolve("other/helper.gd"), "@icon('helper.png')\nclass_name Helper\nextends Node\n");
        var build = tempDir.resolve("build/icons");
        var terminal = new Terminal();
        var code = terminal.command().commandLine().execute("-o", build.toString(), "--prefix", "Game",
                "--class-map", "Hero=Player", project.toString(), helper.toString());
        assertEquals(0, code, terminal.errText());
        assertTrue(terminal.api.getLastCompileResult("icons").diagnostics().isEmpty(), terminal.errText());
        assertEquals(Map.of("Player", "res://art/hero.svg", "GameBoss", "res://art/hero.svg",
                        "GameHelper", "res://other/helper.png"),
                ClassIconRegistrationProbe.capture(tempDir, Files.readString(build.resolve("entry.c"))));
        var bin = root.resolve("bin");
        var descriptor = bin.resolve("gdcc.gdextension");
        var previous = Files.readString(descriptor);
        var config = GodotConfigFile.parse(previous, descriptor.toString());
        var library = config.findEntry("libraries", canonicalLibraryKey(TargetPlatform.getNativePlatform())).orElseThrow();
        var path = root.resolve(assertInstanceOf(GodotConfigFile.StringValue.class, library.value()).text().substring(6));
        var published = Files.readString(path);
        writeFile(hero, "@icon(1)\nclass_name Hero\nextends Node\n");
        var retry = new Terminal();
        assertEquals(GdccCommand.EXIT_COMPILE_FAILED,
                retry.command().commandLine().execute("-o", build.toString(), project.toString(), helper.toString()));
        assertTrue(retry.errText().contains("res://actors/hero.gd3"), retry.errText());
        assertEquals(previous, Files.readString(descriptor));
        assertEquals(published, Files.readString(path));
    }

    @Test
    void projectEntryCompilesDiscoveredGd3IntoDefaultWorkDirectory(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "AlphaGame", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("Alpha"));
        writeFile(tempDir.resolve("game/nested/b.gd3"), validSource("Beta"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(projectFile.toString());

        assertEquals(0, exitCode);
        var moduleId = singleModuleId(terminal);
        var workDir = tempDir.resolve("game/.godot/gdcc/cli").resolve(moduleId).toRealPath();
        assertEquals(workDir, terminal.api.getCompileOptions(moduleId).projectPath());

        assertEntry(terminal, moduleId, "/src/a.gd3", "res://a.gd3");
        assertEntry(terminal, moduleId, "/src/nested/b.gd3", "res://nested/b.gd3");
        var result = CliCompileTestSupport.awaitLastResult(terminal.api, moduleId);
        assertEquals(List.of("res://a.gd3", "res://nested/b.gd3"), result.sourcePaths());
    }

    @Test
    void explicitGdJoinsGd3InOneModuleAndCrossReferencesCompile(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/shared.gd3"), """
                class_name SharedBox
                extends RefCounted
                
                func value() -> int:
                    return 3
                """);
        var helper = writeFile(tempDir.resolve("game/helper.gd"), """
                extends SharedBox
                
                func double() -> int:
                    return value() * 2
                """);
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/demo").toString(),
                projectFile.toString(),
                helper.toString()
        );

        assertEquals(0, exitCode, terminal.errText());
        assertEntry(terminal, "demo", "/src/shared.gd3", "res://shared.gd3");
        assertEntry(terminal, "demo", "/src/helper.gd", "res://helper.gd");
        var result = CliCompileTestSupport.awaitLastResult(terminal.api, "demo");
        assertEquals(List.of("res://helper.gd", "res://shared.gd3"), result.sourcePaths());
    }

    @Test
    void unlistedGdWithSyntaxErrorsNeverEntersTheModule(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/ok.gd3"), validSource("Ok"));
        writeFile(tempDir.resolve("game/broken.gd"), "this is not gdscript (((\n");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/demo").toString(),
                projectFile.toString()
        );

        // The unspecified .gd would fail the frontend had it been collected; success proves it
        // stayed outside both the VFS and the compile task.
        assertEquals(0, exitCode, terminal.errText());
        assertEntry(terminal, "demo", "/src/ok.gd3", "res://ok.gd3");
        assertEquals(List.of("ok.gd3"), terminal.api.listDirectory("demo", "/src").stream()
                .map(VfsEntrySnapshot::name).toList());
    }

    @Test
    void projectSettingsApplyAndExplicitCliOptionsOverride(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", """
                [gdcc]
                build/optimization_level="RELEASE"
                build/strict_mode=true
                build/c_compiler_kind="ZIG_CC"
                """);
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var inherited = new Terminal();
        var overridden = new Terminal();

        var inheritedExit = inherited.command().commandLine().execute(
                "-o", tempDir.resolve("build/inherit").toString(),
                projectFile.toString());
        var overriddenExit = overridden.command().commandLine().execute(
                "--opt", "debug", "--backend", "tcc",
                "-o", tempDir.resolve("build/explicit").toString(),
                projectFile.toString());

        assertEquals(0, inheritedExit);
        var inheritedOptions = inherited.api.getCompileOptions("inherit");
        assertEquals(COptimizationLevel.RELEASE, inheritedOptions.optimizationLevel());
        assertTrue(inheritedOptions.strictMode());
        assertEquals(CCompilerKind.ZIG_CC, inheritedOptions.cCompilerKind());

        assertEquals(0, overriddenExit);
        var overriddenOptions = overridden.api.getCompileOptions("explicit");
        assertEquals(COptimizationLevel.DEBUG, overriddenOptions.optimizationLevel());
        assertTrue(overriddenOptions.strictMode());
        assertEquals(CCompilerKind.TINY_CC, overriddenOptions.cCompilerKind());
    }

    @Test
    void warnsOnlyAfterPublishingAcrossVersions(@TempDir Path directory) throws IOException {
        var project = writeProject(directory.resolve("game"), "Versions", "");
        writeFile(project.resolveSibling("a.gd3"), validSource("A"));
        var descriptor = project.resolveSibling("bin/gdcc.gdextension");
        var web = "web.wasm32.nothreads.web_extensions";
        var nativeTarget = TargetPlatform.getNativePlatform();
        var host = nativeTarget.godotPlatformFeature() + "." + nativeTarget.godotArchitectureFeature();
        var warning = "WARNING: compatibility_minimum changed from ";
        assertFalse(publishVersion(project, "4.5.1", true).contains(warning));
        assertFalse(publishVersion(project, "4.8.0", true).contains(warning));
        assertTrue(publishVersion(project, "4.5.1", false).contains(
                warning + "4.8 to 4.5. Rebuild these targets with Godot 4.5: " + web));
        assertFalse(publishVersion(project, "4.5.1", false).contains(warning));
        assertTrue(publishVersion(project, "4.8.0", true).contains(
                warning + "4.5 to 4.8. Rebuild these targets with Godot 4.8: " + host));

        var before = Files.readString(descriptor);
        var mapped = GodotConfigFile.parse(before, descriptor.toString()).findEntry("libraries", host).orElseThrow();
        var path = assertInstanceOf(GodotConfigFile.StringValue.class, mapped.value()).text();
        Files.writeString(project.resolveSibling(path.substring("res://".length())), "unexpected");
        var failed = new Terminal();
        assertEquals(1, failed.command().commandLine().execute("--gde", "4.5.1", project.toString()), failed.errText());
        assertTrue(failed.errText().contains("Publish failed: "), failed.errText());
        assertFalse(failed.errText().contains(warning));
        assertEquals(before, Files.readString(descriptor));
        Files.writeString(descriptor, before.replaceAll("(?m)^compatibility_minimum.*$", ""));
        assertFalse(publishVersion(project, "4.5.1", true).contains(warning));
    }

    private static String publishVersion(Path project, String version, boolean web) {
        var terminal = new Terminal();
        var args = new ArrayList<>(List.of("--gde", version));
        if (web) {
            args.addAll(List.of("--target", "web-wasm32"));
        }
        args.add(project.toString());
        assertEquals(0, terminal.command().commandLine().execute(args.toArray(String[]::new)), terminal.errText());
        assertTrue(terminal.outText().contains("Published: "));
        return terminal.errText();
    }

    @Test
    void targetIsIndependentOfEditorPlatformSettings(@TempDir Path tempDir) throws IOException {
        var project = writeProject(tempDir.resolve("game"), "Game", """
                [gdcc]
                build/target_platform="WEB_WASM32"
                build/target_platform.web="UNKNOWN"
                build/web_coro_stack_kib=31
                """);
        writeFile(project.resolveSibling("a.gd3"), validSource("A"));
        var host = new Terminal();
        assertEquals(0, host.command().commandLine().execute(project.toString()), host.errText());
        assertEquals(TargetPlatform.getNativePlatform(), host.api.getCompileOptions(singleModuleId(host)).targetPlatform());
        var explicit = new Terminal();
        assertEquals(0, explicit.command().commandLine().execute("--target", "linux-aarch64", project.toString()), explicit.errText());
        assertEquals(TargetPlatform.LINUX_AARCH64, explicit.api.getCompileOptions(singleModuleId(explicit)).targetPlatform());
    }

    @Test
    void webBudgetOverridesApplyIndependentlyEvenAtDefaultValues(@TempDir Path tempDir) throws IOException {
        var project = writeProject(tempDir.resolve("game"), "Game", """
                [gdcc]
                build/web_coro_stack_kib=320
                build/web_coro_asyncify_kib=24
                """);
        writeFile(project.resolveSibling("a.gd3"), validSource("A"));
        var cases = Map.of(
                List.<String>of(), new WebCoroutineBudget(320, 24),
                List.of("--web-coro-stack-kib", "256"), new WebCoroutineBudget(256, 24),
                List.of("--web-coro-asyncify-kib", "16"), new WebCoroutineBudget(320, 16));
        for (var entry : cases.entrySet()) {
            var terminal = new Terminal();
            var args = new ArrayList<>(entry.getKey());
            args.addAll(List.of("--target", "web-wasm32", project.toString()));
            var code = terminal.command().commandLine().execute(args.toArray(String[]::new));
            assertEquals(0, code, terminal.errText());
            assertEquals(entry.getValue(), terminal.api.getCompileOptions(singleModuleId(terminal)).effectiveWebCoroutineBudget());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"zig", "tcc"})
    void explicitUnsupportedWebBackendFailsWithoutPublishing(String backend, @TempDir Path tempDir) throws IOException {
        var root = tempDir.resolve("game");
        var project = writeProject(root, "Game", "");
        writeFile(root.resolve("a.gd3"), validSource("A"));
        var previous = "[configuration]\ngdcc_managed=true\n[libraries]\nweb.wasm32=\"res://bin/old.wasm\"\n";
        var descriptor = writeFile(root.resolve("bin/gdcc.gdextension"), previous);
        var library = writeFile(root.resolve("bin/old.wasm"), "previous");
        var output = new StringWriter();
        var errors = new StringWriter();
        try (var api = new API()) {
            var command = new GdccCommand(api, new PrintWriter(output), new PrintWriter(errors));
            var exit = command.commandLine().execute("--target", "web-wasm32", "--backend", backend,
                    "-o", tempDir.resolve("build/demo").toString(), project.toString());
            assertEquals(GdccCommand.EXIT_COMPILE_FAILED, exit, errors::toString);
            assertTrue(errors.toString().contains("Web targets require the JustClang backend"), errors::toString);
            assertTrue(api.getLastCompileResult("demo").artifacts().isEmpty());
        }
        assertEquals(previous, Files.readString(descriptor));
        assertEquals("previous", Files.readString(library));
        try (var files = Files.walk(tempDir)) {
            assertEquals(List.of(library), files.filter(path -> path.toString().endsWith(".wasm")).toList());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"stack_kib=31", "asyncify_kib=0", "stack_kib=\"256\"", "asyncify_kib=1.5",
            "stack_kib.web=256", "asyncify_kib.debug=16", "stack_kib=4294967552", "asyncify_kib=4194047",
            "stack_kib=-0xffffffffffffff00", "asyncify_kib=-0xfffffffffffffff0", "stack_kib=+0x8000000000000000"})
    void invalidWebProjectSettingsCannotBeMaskedByCliOrAffectDesktop(String value, @TempDir Path tempDir) throws IOException {
        var project = writeProject(tempDir.resolve("game"), "Game", "[gdcc]\nbuild/web_coro_" + value + "\n");
        writeFile(project.resolveSibling("a.gd3"), validSource("A"));
        if (value.contains("0x")) {
            var unmasked = new Terminal();
            assertEquals(GdccCommand.EXIT_USAGE, unmasked.command().commandLine().execute(
                    "--target", "web-wasm32", project.toString()), value);
            unmasked.assertCompilerNotInvoked();
        }
        var web = new Terminal();
        var exit = web.command().commandLine().execute("--target", "web-wasm32", "--web-coro-stack-kib", "256",
                "--web-coro-asyncify-kib", "16", project.toString());
        assertEquals(GdccCommand.EXIT_USAGE, exit, web.errText());
        assertTrue(web.errText().contains("web_coro_" + value.split("[.=]")[0]), web.errText());
        web.assertCompilerNotInvoked();
        assertTrue(web.api.listModules().isEmpty());

        var desktop = new Terminal();
        assertEquals(0, desktop.command().commandLine().execute("--target", "linux-x86-64", project.toString()), desktop.errText());
        var options = desktop.api.getCompileOptions(singleModuleId(desktop));
        assertNull(options.webCoroStackKiB());
        assertNull(options.webCoroAsyncifyKiB());
    }

    @Test
    void explicitGdOnlyWithoutAnyGd3IsALegalSourceSet(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        var helper = writeFile(tempDir.resolve("game/helper.gd"), validSource("Helper"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/demo").toString(),
                projectFile.toString(), helper.toString()
        );

        assertEquals(0, exitCode, terminal.errText());
        assertEntry(terminal, "demo", "/src/helper.gd", "res://helper.gd");
    }

    @Test
    void multipleProjectPositionalsFailBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var first = writeProject(tempDir.resolve("one"), "One", "");
        var second = writeProject(tempDir.resolve("two"), "Two", "");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(first.toString(), second.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Only one project.godot"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void nonGdCompanionArgumentFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var gd3Arg = writeFile(tempDir.resolve("game/b.gd3"), validSource("B"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                projectFile.toString(), gd3Arg.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("only .gd"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void badProjectConfigFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", """
                [gdcc]
                build/optimization_level="TURBO"
                """);
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("optimization_level"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void missingProjectFileFailsBeforeModuleCreation(@TempDir Path tempDir) {
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                tempDir.resolve("game/project.godot").toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("does not exist"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void emptyProjectSourceSetFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("no sources to compile"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void outputInsideProjectResourceTreeFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("game/build").toString(),
                projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("outside the project resource tree"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void outputCollidingWithExistingFileIsUsageErrorBeforeModule(@TempDir Path tempDir)
            throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var occupied = writeFile(tempDir.resolve("occupied"), "x\n");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", occupied.toString(), projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("non-directory"), terminal.errText());
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    @Test
    void mismatchedProjectOptionFailsWhileMatchIsAccepted(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        var otherProject = writeProject(tempDir.resolve("other"), "Other", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var mismatched = new Terminal();
        var matched = new Terminal();

        var mismatchedExit = mismatched.command().commandLine().execute(
                "--project", otherProject.toString(),
                "-o", tempDir.resolve("build/mismatch").toString(),
                projectFile.toString());
        var matchedExit = matched.command().commandLine().execute(
                "--project", projectFile.toString(),
                "-o", tempDir.resolve("build/match").toString(),
                projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, mismatchedExit);
        assertTrue(mismatched.errText().contains("same project.godot"), mismatched.errText());
        assertTrue(mismatched.api.listModules().isEmpty());

        // Matching --project is accepted but emits no sidecar .gdextension in project mode.
        assertEquals(0, matchedExit, matched.errText());
        assertFalse(Files.exists(tempDir.resolve("build/match/match.gdextension")));
        assertFalse(matched.outText().contains("Metadata:"), matched.outText());
    }

    @Test
    void frontendFailureInCollectedSourcesIsCompileFailureNotUsageError(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/broken.gd3"), "this is not gdscript (((\n");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/demo").toString(),
                projectFile.toString());

        assertEquals(GdccCommand.EXIT_COMPILE_FAILED, exitCode);
        assertTrue(terminal.errText().contains("Compile failed"), terminal.errText());
        assertEquals(List.of("demo"), terminal.api.listModules().stream().map(ModuleSnapshot::moduleId).toList());
    }

    // ------------------------------------------------------------------ publish

    /// The publish contract end-to-end: one module, one task, library named by
    /// `<name>_<platform>_<level>_<arch>-<hash16>`, descriptor under `bin/` and no sidecar
    /// `.gdextension` next to the build output.
    @Test
    void successfulProjectBuildPublishesLibraryAndDescriptor(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "AlphaGame", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("Alpha"));
        var workDir = tempDir.resolve("build/demo");
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(
                "-o", workDir.toString(), projectFile.toString());

        assertEquals(0, exitCode, terminal.errText());
        var binDir = tempDir.resolve("game/bin");
        var descriptorPath = binDir.resolve("gdcc.gdextension");
        var platform = TargetPlatform.getNativePlatform();
        var libraries = Files.list(binDir)
                .filter(p -> p.getFileName().toString().endsWith(libraryExtension(platform)))
                .map(p -> p.getFileName().toString())
                .toList();
        assertEquals(1, libraries.size(), "exactly one published library expected");
        var libName = libraries.getFirst();
        assertTrue(
                libName.matches(publishedLibraryNameRegex(platform)),
                "unexpected library name: " + libName
        );
        assertEquals("dummy", Files.readString(binDir.resolve(libName)));

        var descriptor = GodotConfigFile.parse(Files.readString(descriptorPath), descriptorPath.toString());
        var managed = descriptor.findEntry("configuration", "gdcc_managed").orElseThrow().value();
        assertTrue(assertInstanceOf(GodotConfigFile.BoolValue.class, managed).flag());
        var entrySymbol = descriptor.findEntry("configuration", "entry_symbol").orElseThrow().value();
        assertEquals("gdextension_entry", assertInstanceOf(GodotConfigFile.StringValue.class, entrySymbol).text());
        var linux = descriptor.findEntry("libraries", canonicalLibraryKey(platform)).orElseThrow().value();
        assertEquals("res://bin/" + libName, assertInstanceOf(GodotConfigFile.StringValue.class, linux).text());
        var owned = descriptor.findEntry("configuration", "gdcc_libraries").orElseThrow().value();
        assertEquals(List.of("res://bin/" + libName),
                assertInstanceOf(GodotConfigFile.StringArrayValue.class, owned).items());

        // The publisher reports the descriptor under the project root's real path, which differs
        // from @TempDir on Windows (8.3 names) and macOS (/var -> /private/var).
        assertTrue(terminal.outText().contains("Published: " + descriptorPath.toRealPath()), terminal.outText());
        assertFalse(Files.exists(workDir.resolve("demo.gdextension")));
        assertEquals(1, terminal.api.listModules().size());
    }

    /// Debug then release target the same `platform.arch` key; publishing twice replaces the
    /// mapping while the earlier library file is left in `bin/`.
    @Test
    void debugThenReleaseRepublishUpdatesTheCanonicalKey(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var binDir = tempDir.resolve("game/bin");
        var first = new Terminal();
        var second = new Terminal();

        assertEquals(0, first.command().commandLine().execute(
                "-o", tempDir.resolve("build/one").toString(), projectFile.toString()));
        assertEquals(0, second.command().commandLine().execute(
                "--opt", "release",
                "-o", tempDir.resolve("build/two").toString(), projectFile.toString()));

        var descriptor = GodotConfigFile.parse(
                Files.readString(binDir.resolve("gdcc.gdextension")), "gdcc.gdextension");
        var platform = TargetPlatform.getNativePlatform();
        var mapping = assertInstanceOf(GodotConfigFile.StringValue.class,
                descriptor.findEntry("libraries", canonicalLibraryKey(platform)).orElseThrow().value()).text();
        var releaseInfix = platform.godotPlatformFeature() + "_release_"
                + platform.godotArchitectureFeature() + "-";
        assertTrue(mapping.contains(releaseInfix), mapping);
        assertEquals(2, Files.list(binDir)
                .filter(p -> p.getFileName().toString().endsWith(libraryExtension(platform))).count());
    }

    @Test
    void unmanagedDescriptorFailsBeforeModuleCreationAndStaysUntouched(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var descriptorPath = writeFile(
                tempDir.resolve("game/bin/gdcc.gdextension"),
                "[configuration]\n\nentry_symbol=\"gdextension_entry\"\n");
        var original = Files.readString(descriptorPath);
        var terminal = new Terminal();

        var exitCode = terminal.command().commandLine().execute(projectFile.toString());

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("unmanaged"), terminal.errText());
        assertEquals(original, Files.readString(descriptorPath));
        terminal.assertCompilerNotInvoked();
        assertTrue(terminal.api.listModules().isEmpty());
    }

    // ------------------------------------------------------------------ locking

    /// Same-JVM acquisition reports contention via OverlappingFileLockException, which is exactly
    /// how a second CLI run must fail — before the module exists.
    @Test
    void projectLockContentionFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var projectLock = tempDir.resolve("game/.godot/gdcc/cli/publish.lock");
        var terminal = new Terminal();

        try (var ignored = FileLockGuard.tryAcquire(projectLock)) {
            var exitCode = terminal.command().commandLine().execute(
                    "-o", tempDir.resolve("build/demo").toString(), projectFile.toString());

            assertEquals(GdccCommand.EXIT_USAGE, exitCode);
            assertTrue(terminal.errText().contains("already being published"), terminal.errText());
            terminal.assertCompilerNotInvoked();
            assertTrue(terminal.api.listModules().isEmpty());
        }
    }

    @Test
    void outputLockContentionFailsBeforeModuleCreation(@TempDir Path tempDir) throws IOException {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var workDir = tempDir.resolve("build/demo");
        Files.createDirectories(workDir);
        var terminal = new Terminal();

        try (var ignored = FileLockGuard.tryAcquire(workDir.resolve(".gdcc.lock"))) {
            var exitCode = terminal.command().commandLine().execute(
                    "-o", workDir.toString(), projectFile.toString());

            assertEquals(GdccCommand.EXIT_USAGE, exitCode);
            assertTrue(terminal.errText().contains("locked by another gdcc run"), terminal.errText());
            terminal.assertCompilerNotInvoked();
            assertTrue(terminal.api.listModules().isEmpty());
        }
    }

    /// Real two-process mutual exclusion: a separate JVM holding the project lock must block a
    /// run using a different `-o` for the same project, and an output-lock holder must block a
    /// run reusing that directory.
    @Test
    void locksAreExclusiveAcrossProcesses(@TempDir Path tempDir) throws Exception {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));

        // Case 1: project lock held by another process; this run uses a different -o.
        var projectLock = tempDir.resolve("game/.godot/gdcc/cli/publish.lock");
        var holder = LockHolderProcess.spawn(projectLock);
        try {
            assertEquals(LockHolderProcess.ACQUIRED_MARKER, LockHolderProcess.awaitMarker(holder));
            var terminal = new Terminal();
            var exitCode = terminal.command().commandLine().execute(
                    "-o", tempDir.resolve("build/other").toString(), projectFile.toString());
            assertEquals(GdccCommand.EXIT_USAGE, exitCode, terminal.errText());
            terminal.assertCompilerNotInvoked();
        } finally {
            holder.destroyForcibly();
            holder.waitFor();
        }

        // Case 2: output lock held by another process on the very -o this run wants.
        var workDir = tempDir.resolve("build/demo");
        Files.createDirectories(workDir);
        var outputHolder = LockHolderProcess.spawn(workDir.resolve(".gdcc.lock"));
        try {
            assertEquals(LockHolderProcess.ACQUIRED_MARKER, LockHolderProcess.awaitMarker(outputHolder));
            var terminal = new Terminal();
            var exitCode = terminal.command().commandLine().execute(
                    "-o", workDir.toString(), projectFile.toString());
            assertEquals(GdccCommand.EXIT_USAGE, exitCode, terminal.errText());
            terminal.assertCompilerNotInvoked();
        } finally {
            outputHolder.destroyForcibly();
            outputHolder.waitFor();
        }
    }

    /// Interrupting a run requests cancellation but the locks stay held until the task reaches a
    /// terminal state — only then may the next run take them.
    @Test
    void cancellationKeepsLocksUntilTheTaskTerminates(@TempDir Path tempDir) throws Exception {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var compiler = CliCompileTestSupport.TestCompiler.blockingSuccessUninterruptible();
        var terminal = new Terminal(compiler);
        var projectLock = tempDir.resolve("game/.godot/gdcc/cli/publish.lock");
        var workDir = tempDir.resolve("build/demo");

        var exitCode = new AtomicInteger(-1);
        var run = new Thread(() ->
                exitCode.set(terminal.command().commandLine().execute(
                        "-o", workDir.toString(), projectFile.toString())));
        run.start();
        try {
            assertTrue(compiler.awaitEntered(), "compiler did not start");

            run.interrupt();
            // Wait until the run thread actually consumed the interrupt — the flag disappearing
            // means cancellation was requested and the CLI is now in the terminal-state wait,
            // the window a premature lock release would have to live in.
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (run.isInterrupted() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            assertFalse(run.isInterrupted(), "run thread never consumed the interrupt");

            // While the cancelled-but-still-running task has not terminated, both locks must
            // stay held — probe continuously so a release-and-regrab window cannot slip past.
            var holdDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
            while (System.nanoTime() < holdDeadline) {
                try (var probe = FileLockGuard.tryAcquire(projectLock)) {
                    assertNull(probe, "project lock was released while the cancelled task still runs");
                }
                try (var probe = FileLockGuard.tryAcquire(workDir.resolve(".gdcc.lock"))) {
                    assertNull(probe, "output lock was released while the cancelled task still runs");
                }
                Thread.sleep(2);
            }
        } finally {
            compiler.release();
        }

        run.join(TimeUnit.SECONDS.toMillis(30));
        assertFalse(run.isAlive(), "run thread did not finish after compiler release");
        assertEquals(GdccCommand.EXIT_INTERRUPTED, exitCode.get());

        try (var reacquired = FileLockGuard.tryAcquire(projectLock)) {
            assertNotNull(reacquired);
        }
        try (var reacquired = FileLockGuard.tryAcquire(workDir.resolve(".gdcc.lock"))) {
            assertNotNull(reacquired);
        }
    }

    /// An interrupt landing mid-publication (after the library install, before the descriptor
    /// commit) is a cancellation, not a publish failure: the run exits 130 and the descriptor is
    /// never committed. The barrier proves the publish path was actually reached; an
    /// unreferenced library may legitimately be left installed.
    @Test
    void interruptionAtPublishTimeReturns130WithoutCommit(@TempDir Path tempDir) throws Exception {
        var projectFile = writeProject(tempDir.resolve("game"), "Game", "");
        writeFile(tempDir.resolve("game/a.gd3"), validSource("A"));
        var barrierReached = new CountDownLatch(1);
        var releasePublish = new CountDownLatch(1);
        var previousBarrier = GodotProjectPublisher.midPublishBarrier;
        GodotProjectPublisher.midPublishBarrier = () -> {
            barrierReached.countDown();
            try {
                releasePublish.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var terminal = new Terminal(CliCompileTestSupport.TestCompiler.succeeding());
        var exitCode = new AtomicInteger(-1);

        var run = new Thread(() -> exitCode.set(terminal.command().commandLine().execute(
                "-o", tempDir.resolve("build/demo").toString(), projectFile.toString())));
        try {
            run.start();
            assertTrue(barrierReached.await(30, TimeUnit.SECONDS),
                    "publish never reached the mid-publication barrier");
            run.interrupt();
            releasePublish.countDown();
            run.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(run.isAlive(), "run thread did not finish");
            assertEquals(GdccCommand.EXIT_INTERRUPTED, exitCode.get());
            assertFalse(Files.exists(tempDir.resolve("game/bin/gdcc.gdextension")));
        } finally {
            GodotProjectPublisher.midPublishBarrier = previousBarrier;
            releasePublish.countDown();
            run.join(TimeUnit.SECONDS.toMillis(5));
        }
    }

    private static void assertEntry(Terminal terminal, String moduleId, String virtualPath, String displayPath) {
        var entry = assertInstanceOf(
                VfsEntrySnapshot.FileEntrySnapshot.class, terminal.api.readEntry(moduleId, virtualPath));
        assertEquals(virtualPath, entry.virtualPath());
        assertEquals(displayPath, entry.path());
        assertFalse(terminal.api.readFile(moduleId, virtualPath).isBlank());
    }

    private static String singleModuleId(Terminal terminal) {
        var modules = terminal.api.listModules();
        assertEquals(1, modules.size());
        return modules.getFirst().moduleId();
    }

    private static Path writeProject(Path root, String name, String extra) throws IOException {
        var projectFile = root.resolve("project.godot");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(projectFile,
                "config_version=5\n\n[application]\nconfig/name=\"" + name + "\"\n" + extra,
                StandardCharsets.UTF_8);
        return projectFile;
    }

    private static Path writeFile(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private static String validSource(String className) {
        return """
                class_name %s
                extends RefCounted
                
                func value() -> int:
                    return 3
                """.formatted(className);
    }

    /// The canonical `[libraries]` key for the given platform (`<platform>.<arch>`).
    private static String canonicalLibraryKey(TargetPlatform platform) {
        return platform.godotPlatformFeature() + "." + platform.godotArchitectureFeature();
    }

    /// The host platform's shared-library file extension (`.so`, `.dll`, `.dylib`, `.wasm`).
    private static String libraryExtension(TargetPlatform platform) {
        var full = platform.sharedLibraryFileName("MARKERX");
        return full.substring(full.indexOf("MARKERX") + "MARKERX".length());
    }

    /// Regex for a published library file name on the given platform:
    /// `<libPrefix?><project>_<platform>_<level>_<arch>-<hash16>.<ext>` with exactly 16 lowercase
    /// hex characters.
    private static String publishedLibraryNameRegex(TargetPlatform platform) {
        var base = "AlphaGame_" + platform.godotPlatformFeature() + "_debug_"
                + platform.godotArchitectureFeature() + "-";
        var sample = platform.sharedLibraryFileName(base + "0000000000000000");
        return Pattern.quote(sample).replace("0000000000000000", "\\E[0-9a-f]{16}\\Q");
    }
}
