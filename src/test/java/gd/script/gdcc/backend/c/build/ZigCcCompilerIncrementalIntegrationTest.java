package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.scope.ClassRegistry;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Real-zig integration gate for the two-phase compile: the same project is built twice with
/// only the entry-level TU rewritten in between — the exact shape of an incremental user-code
/// rebuild where zig's per-TU content cache absorbs the runtime TUs. Both rounds must succeed,
/// the artifact naming contract must hold, and the rebuilt shared library must keep exporting
/// `gdextension_entry`. Build time is intentionally never asserted.
///
/// CONCURRENT: each method owns an independent project under its per-method `@TempDir`.
@Execution(ExecutionMode.CONCURRENT)
public class ZigCcCompilerIncrementalIntegrationTest {

    @Test
    public void rebuildAfterEntryTuChangeSucceedsAndKeepsArtifactNaming(@TempDir Path tempDir) throws IOException {
        checkIncrementalRebuild(tempDir, COptimizationLevel.DEBUG);
    }

    @Test
    public void rebuiltReleaseArtifactKeepsGdextensionEntryExportedUnderThinLto(@TempDir Path tempDir) throws IOException {
        checkIncrementalRebuild(tempDir, COptimizationLevel.RELEASE);
    }

    private static void checkIncrementalRebuild(Path tempDir, COptimizationLevel level) throws IOException {
        Assumptions.assumeTrue(ZigUtil.findZig() != null, "Zig not found");
        var nm = isElfHost() ? findNm() : null;
        if (level == COptimizationLevel.RELEASE) {
            Assumptions.assumeTrue(nm != null, "llvm-nm/nm on an ELF host is required for the ThinLTO export check");
        }

        var projectDir = Files.createDirectories(tempDir.resolve("project"));
        var target = TargetPlatform.getNativePlatform();
        var info = new CProjectInfo("testproj", GodotVersion.V451, projectDir, level, target);
        var first = new CProjectBuilder().buildProject(info, prepareCodegen(info));
        assertTrue(first.success(), first::buildLog);
        var expectedFileName = target.sharedLibraryFileName(outputBaseName(info));
        var artifact = first.artifacts().getFirst();
        assertEquals(expectedFileName, artifact.getFileName().toString());
        if (nm != null) {
            assertFalse(dumpDynamicDefinedSymbols(nm, artifact).contains("gdcc_incremental_probe"));
        }

        var second = recompileAfterEntryTouch(projectDir, info);
        assertTrue(second.success(), second::buildLog);
        var rebuilt = second.artifacts().getFirst();
        assertEquals(expectedFileName, rebuilt.getFileName().toString());
        assertTrue(Files.isRegularFile(rebuilt));
        assertFalse(second.artifacts().stream().anyMatch(path -> path.getFileName().toString().endsWith(".o")),
                "intermediate objects must not enter artifacts: " + second.artifacts());

        if (nm != null) {
            var symbols = dumpDynamicDefinedSymbols(nm, rebuilt);
            assertTrue(symbols.lines().anyMatch(line -> line.endsWith(" T gdextension_entry")), symbols);
            assertTrue(symbols.lines().anyMatch(line -> line.endsWith(" T gdcc_incremental_probe")), symbols);
        }
    }

    /// Rewrites only the entry-level TU (a cache-missing content change) and recompiles with
    /// inputs identical to what `CProjectBuilder` collected, driving the public
    /// `ZigCcCompiler.compile(...)` production entry point directly.
    private static @NotNull CCompileResult recompileAfterEntryTouch(@NotNull Path projectDir, @NotNull CProjectInfo projectInfo) throws IOException {
        var entryC = projectDir.resolve("entry.c");
        Files.writeString(entryC, Files.readString(entryC) + "\n" + NativeArtifactInspector.EXPORT_MACRO_DEFINITION
                + "GDCC_TEST_EXPORT int gdcc_incremental_probe(void) { return 42; }\n");
        var includeRoot = new CProjectBuilder().resolveIncludeRoot(projectDir, projectInfo.godotVersion());
        var includeDirs = List.of(includeRoot.resolve("gdcc"), includeRoot.resolve("godot"));
        // Mirror the runtime TU list from CProjectBuilder constants so a newly added runtime
        // source (e.g. gdcc_hrx.c) can never be silently dropped from the incremental link.
        var cFiles = new ArrayList<Path>();
        cFiles.add(entryC);
        cFiles.add(includeRoot.resolve(CProjectBuilder.GODOT_RUNTIME_SOURCE_PATH));
        for (var runtimeSourcePath : CProjectBuilder.GDCC_RUNTIME_SOURCE_PATHS) {
            cFiles.add(includeRoot.resolve(runtimeSourcePath));
        }
        return new ZigCcCompiler().compile(projectDir, includeDirs, cFiles, outputBaseName(projectInfo),
                projectInfo.getOptimizationLevel(), projectInfo.getTargetPlatform());
    }

    /// Mirrors the output-base-name rule of `CProjectBuilder.buildProject(...)`.
    private static @NotNull String outputBaseName(@NotNull CProjectInfo projectInfo) {
        return projectInfo.projectName() + "_" + projectInfo.getOptimizationLevel().name().toLowerCase(Locale.ROOT)
                + "_" + projectInfo.getTargetPlatform().architecture.name().toLowerCase(Locale.ROOT);
    }

    private static @NotNull CCodegen prepareCodegen(@NotNull CProjectInfo projectInfo) throws IOException {
        var codegen = new CCodegen();
        var api = ExtensionApiLoader.loadVersion(GodotVersion.V451);
        var context = new CodegenContext(projectInfo, new ClassRegistry(api));
        codegen.prepare(context, new LirModule(projectInfo.projectName(), List.of()));
        return codegen;
    }

    /// Prefers `llvm-nm` (bundled with LLVM toolchains) over binutils `nm`; both accept the
    /// GNU-style `-D --defined-only` flags used by the symbol dump below.
    private static @Nullable String findNm() {
        for (var candidate : List.of("llvm-nm", "nm")) {
            try {
                var probe = new ProcessBuilder(candidate, "--version").redirectErrorStream(true).start();
                probe.getInputStream().readAllBytes();
                if (probe.waitFor() == 0) {
                    return candidate;
                }
            } catch (IOException exception) {
                // Candidate not installed; try the next one.
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    private static boolean isElfHost() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    private static @NotNull String dumpDynamicDefinedSymbols(@NotNull String nm, @NotNull Path library) throws IOException {
        try {
            var dump = new ProcessBuilder(nm, "-D", "--defined-only", library.toString()).redirectErrorStream(true).start();
            var output = new String(dump.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (dump.waitFor() != 0) {
                throw new IOException("nm failed on " + library + ":\n" + output);
            }
            return output;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while dumping symbols of " + library);
        }
    }
}
