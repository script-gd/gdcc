package gd.script.gdcc.rpc;

import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RpcPackagedJustClangIntegrationTest {
    @Test
    void automaticDebugAndReleaseBuildWithoutZig(@TempDir Path tempDir) throws Exception {
        var host = TargetPlatform.getNativePlatform();
        assumeTrue(List.of(TargetPlatform.LINUX_X86_64, TargetPlatform.LINUX_AARCH64,
                TargetPlatform.MACOS_X86_64, TargetPlatform.MACOS_AARCH64, TargetPlatform.WINDOWS_X86_64).contains(host));
        RpcPackagedServer.run(tempDir, (rpc, kinds, _) -> {
            assertTrue(kinds.contains("JUSTCLANG"), kinds::toString);
            if (host != TargetPlatform.LINUX_X86_64 || !Boolean.parseBoolean(System.getenv("CI"))) {
                assumeFalse(kinds.contains("ZIG_CC"), "Zig is installed in a fixed system location");
            }
            assertFalse(kinds.contains("ZIG_CC"), kinds::toString);
            var options = RpcPackagedServer.options(rpc, tempDir);
            for (var level : List.of("DEBUG", "RELEASE")) {
                options.addProperty("optimizationLevel", level);
                RpcPackagedServer.assertBuild(rpc, options, "clang object cache");
            }
        });
    }

    @Test
    void automaticWebBuildUsesPackagedClangWithEmptyPath(@TempDir Path tempDir) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        RpcPackagedServer.run(tempDir, (rpc, kinds, _) -> {
            assertTrue(kinds.contains("JUSTCLANG"), kinds::toString);
            var options = RpcPackagedServer.options(rpc, tempDir);
            options.addProperty("targetPlatform", "WEB_WASM32");
            for (var level : List.of("DEBUG", "RELEASE")) {
                options.addProperty("optimizationLevel", level);
                RpcPackagedServer.assertBuild(rpc, options, "clang object cache");
            }
            for (var backend : List.of("ZIG_CC", "TINY_CC")) {
                options.addProperty("cCompilerKind", backend);
                var task = RpcPackagedServer.compile(rpc, options);
                assertEquals("FAILED", task.get("state").getAsString(), task::toString);
                var result = task.getAsJsonObject("result");
                assertEquals("BUILD_FAILED", result.get("outcome").getAsString());
                assertTrue(result.getAsJsonArray("artifacts").isEmpty());
                assertTrue(result.get("buildLog").getAsString().contains("Web targets require the JustClang backend"));
            }
        });
    }

    @Test
    void failedNativeExtractionLeavesServerResponsiveAndCanBeRetried(@TempDir Path tempDir) throws Exception {
        assumeTrue(TargetPlatform.getNativePlatform() == TargetPlatform.LINUX_X86_64);
        RpcPackagedServer.run(tempDir, (rpc, kinds, cache) -> {
            assertTrue(kinds.contains("JUSTCLANG"));
            var blocker = Files.createDirectories(cache).resolve("justclang");
            // Discovery must not extract anything; a regular file here prevents the first open.
            Files.createFile(blocker);
            var options = RpcPackagedServer.options(rpc, tempDir);
            var task = RpcPackagedServer.compile(rpc, options);
            assertEquals("FAILED", task.get("state").getAsString(), task::toString);
            var result = task.getAsJsonObject("result");
            assertEquals("BUILD_FAILED", result.get("outcome").getAsString());
            var log = result.get("buildLog").getAsString();
            assertTrue(log.contains("Cannot load JustClang") && log.contains("--backend zig"), log);
            assertEquals("pong", rpc.callForResult("server.ping", null).getAsString());
            Files.delete(blocker);
            RpcPackagedServer.assertBuild(rpc, options, "clang object cache");
        });
    }
}
