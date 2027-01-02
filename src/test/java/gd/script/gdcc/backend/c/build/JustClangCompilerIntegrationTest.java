package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.justclang.CompileRequest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Execution(ExecutionMode.SAME_THREAD)
class JustClangCompilerIntegrationTest {
    // The independent format and inspection cases can reuse runtime objects in either order.
    @TempDir
    static Path matrixRoot;
    private static final List<TargetPlatform> TARGETS = List.of(
            TargetPlatform.MACOS_X86_64, TargetPlatform.MACOS_AARCH64,
            TargetPlatform.LINUX_AARCH64, TargetPlatform.WINDOWS_X86_64, TargetPlatform.LINUX_X86_64);

    @BeforeAll
    static void requireHost() {
        assumeTrue(TARGETS.contains(TargetPlatform.getNativePlatform()) && JustClangCompiler.isAvailable());
    }

    @Test
    void coldWarmAndEditedEntryUseOnlyCurrentObjects(@TempDir Path project) throws Exception {
        var host = TargetPlatform.getNativePlatform();
        var first = build(project, host, COptimizationLevel.DEBUG, false);
        assertTrue(first.buildLog().startsWith("[gdcc] clang object cache: 0 hits, 5 misses"), first::buildLog);
        var warm = build(project, host, COptimizationLevel.DEBUG, false);
        assertTrue(warm.buildLog().startsWith("[gdcc] clang object cache: 5 hits, 0 misses"), warm::buildLog);
        var entry = project.resolve("entry.c");
        var original = Files.readString(entry);
        var include = project.resolve("include");
        var dirs = List.of(include.resolve("gdcc"), include.resolve("godot"));
        var files = List.of(entry, include.resolve("godot/godot_binding.c"), include.resolve("gdcc/minicoro.c"),
                include.resolve("gdcc/gdcc_coroutine.c"), include.resolve("gdcc/gdcc_hrx.c"));
        var clang = compiler();
        Files.writeString(entry, "#error expected_failure\n");
        var failed = clang.compile(project, dirs, files, "probe", COptimizationLevel.DEBUG, host);
        assertFalse(failed.success());
        assertTrue(failed.buildLog().contains("expected_failure"), failed::buildLog);
        assertTrue(failed.artifacts().isEmpty());
        Files.writeString(entry, original + "\n" + NativeArtifactInspector.EXPORT_MACRO_DEFINITION
                + "\nGDCC_TEST_EXPORT int changed(void) { return 42; }\n");
        var edited = clang.compile(project, dirs, files, "probe", COptimizationLevel.DEBUG, host);
        assertTrue(edited.success(), edited::buildLog);
        assertTrue(edited.buildLog().startsWith("[gdcc] clang object cache: 4 hits, 1 misses"), edited::buildLog);
        NativeArtifactInspector.assertExportsSymbol(edited.artifacts().getFirst(), "changed");
    }

    static List<TargetPlatform> targets() {
        return TARGETS;
    }

    static List<TargetPlatform> targetsRequiringExternalExportTools() {
        return TARGETS.stream().filter(target -> !target.isWindows()).toList();
    }

    @Test
    void alternatingPlatformsReuseOnlyMatchingObjects(@TempDir Path project) throws Exception {
        var source = Files.writeString(project.resolve("switch.c"), """
                int gdextension_entry(int a, int b, int c) { return a + b + c; }
                """);
        var clang = compiler();
        for (var cold : List.of(true, false)) {
            for (var target : List.of(TargetPlatform.LINUX_X86_64, TargetPlatform.WEB_WASM32, TargetPlatform.LINUX_AARCH64)) {
                var result = clang.compile(project, List.of(), List.of(source), "probe", COptimizationLevel.DEBUG, target);
                assertTrue(result.success(), result::buildLog);
                assertTrue(result.buildLog().contains(cold ? "0 hits, 1 misses" : "1 hits, 0 misses"), result::buildLog);
                var artifact = result.artifacts().getFirst();
                assertEquals(project.resolve(target.sharedLibraryFileName("probe")), artifact);
                var bytes = ByteBuffer.wrap(Files.readAllBytes(artifact)).order(ByteOrder.LITTLE_ENDIAN);
                if (target == TargetPlatform.WEB_WASM32) {
                    assertEquals(0x6d736100, bytes.getInt(0));
                } else {
                    assertEquals(0x464c457f, bytes.getInt(0));
                    assertEquals(target == TargetPlatform.LINUX_AARCH64 ? 183 : 62, bytes.getShort(18));
                }
            }
        }
    }

    @Test
    void alternatingModesReuseOnlyMatchingObjects(@TempDir Path project) throws Exception {
        var host = TargetPlatform.getNativePlatform();
        for (var cold : List.of(true, false)) {
            for (var level : List.of(COptimizationLevel.DEBUG, COptimizationLevel.RELEASE)) {
                var result = build(project, host, level, false);
                assertTrue(result.buildLog().startsWith("[gdcc] clang object cache: " +
                        (cold ? "0 hits, 5 misses" : "5 hits, 0 misses")), result::buildLog);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("targets")
    void crossCompilation(TargetPlatform target) throws Exception {
        var project = Files.createDirectories(matrixRoot.resolve(target.name()));
        for (var level : List.of(COptimizationLevel.DEBUG, COptimizationLevel.RELEASE)) {
            var built = build(project, target, level, false);
            var artifact = built.artifacts().getFirst();
            var bytes = ByteBuffer.wrap(Files.readAllBytes(artifact)).order(ByteOrder.LITTLE_ENDIAN);
            if (target.isWindows()) {
                var pe = PeExportReader.parse(artifact);
                assertEquals(0x8664, pe.machine());
                assertTrue(pe.dll());
                assertTrue(pe.exportedSymbols().contains("gdextension_entry"));
                assertEquals(2, built.artifacts().size());
                assertTrue(built.artifacts().getLast().toString().endsWith(".pdb"));
                assertFalse(Files.exists(project.resolve(artifact.getFileName().toString().replace(".dll", ".lib"))));
                var stripped = build(project, target, level, true);
                assertEquals(List.of(artifact), stripped.artifacts());
                assertFalse(Files.exists(built.artifacts().getLast()));
            } else if (target.isMacOS()) {
                assertEquals(0xfeedfacf, bytes.getInt(0));
                assertEquals(target == TargetPlatform.MACOS_AARCH64 ? 0x0100000c : 0x01000007, bytes.getInt(4));
                assertEquals(6, bytes.getInt(12)); // MH_DYLIB
                // dyld keeps images with MH_HAS_TLV_DESCRIPTORS resident even after dlclose.
                assertEquals(0, bytes.getInt(24) & 0x00800000, target + " " + level + " must be unloadable");
            } else {
                assertEquals(0x464c457f, bytes.getInt(0));
                assertEquals(target == TargetPlatform.LINUX_AARCH64 ? 183 : 62, bytes.getShort(18));
                assertEquals(3, bytes.getShort(16)); // ET_DYN
            }
        }
    }

    @ParameterizedTest
    @EnumSource(COptimizationLevel.class)
    void crossCompileWindowsArm64(COptimizationLevel level, @TempDir Path project) throws Exception {
        var target = TargetPlatform.WINDOWS_AARCH64;
        var info = new CProjectInfo("probe", GodotVersion.V480, project, level, target, CCompilerKind.JUSTCLANG);
        var pe = PeExportReader.parse(build(info).artifacts().getFirst());
        assertEquals(0xaa64, pe.machine());
        assertTrue(pe.dll());
        assertTrue(pe.exportedSymbols().contains("gdextension_entry"));
    }

    @ParameterizedTest
    @MethodSource("targetsRequiringExternalExportTools")
    void inspectExportsAndSymbolTables(TargetPlatform target) throws Exception {
        var project = Files.createDirectories(matrixRoot.resolve(target.name()));
        for (var level : List.of(COptimizationLevel.DEBUG, COptimizationLevel.RELEASE)) {
            var artifact = build(project, target, level, false).artifacts().getFirst();
            if (target.isMacOS()) {
                var exports = inspect("llvm-objdump", "--macho", "--exports-trie", artifact.toString());
                assertTrue(exports.lines().anyMatch(line -> line.endsWith(" _gdextension_entry")), exports);
            } else {
                var exports = inspect("llvm-nm", "-D", "--defined-only", artifact.toString());
                assertTrue(exports.lines().anyMatch(line -> line.endsWith(" T gdextension_entry")), exports);
                assertTrue(inspect("llvm-readelf", "-S", artifact.toString()).contains(".symtab"));
                var stripped = build(project, target, level, true);
                assertFalse(inspect("llvm-readelf", "-S", stripped.artifacts().getFirst().toString()).contains(".symtab"));
            }
        }
    }

    @ParameterizedTest
    @MethodSource("targets")
    void checkSummaries(TargetPlatform target) throws Exception {
        var project = Files.createDirectories(matrixRoot.resolve(target.name()));
        build(project, target, COptimizationLevel.RELEASE, false);
        if (target.isWindows()) {
            build(project, target, COptimizationLevel.RELEASE, true);
        }
        try (var files = Files.list(project.resolve("compiler-cache/justclang-obj"))) {
            var units = files.filter(p -> p.toString().endsWith(".bc")).toList();
            // Windows strip changes the compilation flags as well as the link flags.
            assertEquals(target.isWindows() ? 10 : 5, units.size());
            for (var unit : units) {
                var dump = inspect("llvm-bcanalyzer", unit.toString());
                assertTrue(dump.contains("(GLOBALVAL_SUMMARY_BLOCK)"), unit::toString);
                assertFalse(dump.contains("FULL_LTO_GLOBALVAL_SUMMARY_BLOCK"));
            }
        }
        // Inlining alone is not evidence of ThinLTO: LLD accepts ordinary bitcode too.
        var flags = new ArrayList<>(List.of("-std=c23", "-O2", "-Wno-macro-redefined", "-Wno-pointer-sign",
                "-I" + project.resolve("include/gdcc"), "-I" + project.resolve("include/godot")));
        if (!target.isWindows()) {
            flags.add("-fPIC");
        } else {
            flags.addAll(List.of("-g", "-gcodeview"));
        }
        var plain = project.resolve("plain.bc");
        var clangTarget = Objects.requireNonNull(target.justClangTarget());
        var request = new CompileRequest(clangTarget, project.resolve("entry.c"), plain, flags);
        var result = JustClangSession.PROCESS.invoke(engine -> engine.emit(request, true));
        assertTrue(result.succeeded() && result.canRunAgain(), result::diagnostics);
        assertFalse(inspect("llvm-bcanalyzer", plain.toString()).contains("GLOBALVAL_SUMMARY_BLOCK"));
    }

    private static String inspect(String tool, String... args) throws Exception {
        var suffix = TargetPlatform.getNativePlatform().isWindows() ? ".exe" : "";
        var binary = TinyCcCliTestSupport.findOnPath(tool + suffix);
        // Distribution packages often expose only versioned LLVM commands.
        for (var version = 22; binary == null && version >= 14; version--) {
            binary = TinyCcCliTestSupport.findOnPath(tool + "-" + version + suffix);
        }
        assumeTrue(binary != null, tool + " is needed to inspect foreign binaries");
        var command = new ArrayList<>(List.of(binary.toString()));
        command.addAll(List.of(args));
        var run = RuntimeProbeToolchain.runProcess(command, Duration.ofSeconds(30), null);
        assertEquals(0, run.exitCode(), run::diagnostic);
        return run.output();
    }

    private static JustClangCompiler compiler() {
        return new JustClangCompiler(JustClangSession.PROCESS, Map.of(), p -> Files.getFileStore(p).getUsableSpace());
    }

    private static CBuildResult build(Path project, TargetPlatform target, COptimizationLevel level, boolean strip)
            throws IOException {
        return build(new CProjectInfo("probe", GodotVersion.V451, project, level, target, CCompilerKind.JUSTCLANG, strip));
    }

    private static CBuildResult build(CProjectInfo info) throws IOException {
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(info, new ClassRegistry(ExtensionApiLoader.loadVersion(info.godotVersion()))),
                new LirModule("probe", List.of()));
        var builder = new CProjectBuilder(compiler(), Map.of());
        builder.setIgnoreSharedInclude(true);
        var result = builder.buildProject(info, codegen);
        assertTrue(result.success(), result::buildLog);
        return result;
    }
}
