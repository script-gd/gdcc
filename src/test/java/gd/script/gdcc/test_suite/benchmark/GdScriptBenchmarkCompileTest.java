package gd.script.gdcc.test_suite.benchmark;

import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.EngineTest;
import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("throughput")
@EngineTest
class GdScriptBenchmarkCompileTest {
    @TempDir
    private Path workspace;

    @TestFactory
    Stream<DynamicTest> compilesBundledBenchmarkScriptsToReleaseArtifacts() throws Exception {
        Assumptions.assumeTrue(
                JustClangCompiler.isAvailable() && TargetPlatform.getNativePlatform() != TargetPlatform.WINDOWS_AARCH64,
                "Benchmark release builds require a supported JustClang host"
        );
        var runner = new GdScriptBenchmarkRunner();
        var scriptPaths = runner.listBenchmarkResourcePaths();
        assertFalse(scriptPaths.isEmpty(), "Expected at least one bundled benchmark case");

        return scriptPaths.stream().map(scriptPath -> DynamicTest.dynamicTest(
                scriptPath,
                () -> {
                    var caseRunner = new GdScriptBenchmarkRunner();
                    assertEquals(CCompilerKind.JUSTCLANG, caseRunner.compilerKind());
                    var result = caseRunner.compileBenchmarkCase(scriptPath, Files.createTempDirectory(workspace, "release-"));
                    assertTrue(result.buildResult().success(), () -> "Expected successful release build for " + scriptPath);
                    assertEquals(COptimizationLevel.RELEASE, result.projectSetup().optimizationLevel());
                    var library = result.requireDynamicLibraryArtifact();
                    assertTrue(Files.isRegularFile(library) && Files.size(library) > 0, library::toString);
                    assertTrue(
                            library.getFileName().toString().contains("_release_"),
                            () -> "Benchmark artifact should encode release optimization in filename: "
                                    + library.getFileName()
                    );
                }
        ));
    }
}
