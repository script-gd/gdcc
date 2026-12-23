package gd.script.gdcc.test_suite.benchmark;

import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("throughput")
class GdScriptBenchmarkCompileTest {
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
                    var result = new GdScriptBenchmarkRunner().compileBenchmarkCase(scriptPath);
                    assertTrue(result.buildResult().success(), () -> "Expected successful release build for " + scriptPath);
                    assertTrue(result.buildResult().buildLog().startsWith("[gdcc] clang object cache"),
                            result.buildResult()::buildLog);
                    assertTrue(
                            result.requireDynamicLibraryArtifact().getFileName().toString().contains("_release_"),
                            () -> "Benchmark artifact should encode release optimization in filename: "
                                    + result.requireDynamicLibraryArtifact().getFileName()
                    );
                }
        ));
    }
}
