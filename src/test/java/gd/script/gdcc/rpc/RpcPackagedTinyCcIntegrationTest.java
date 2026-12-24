package gd.script.gdcc.rpc;

import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RpcPackagedTinyCcIntegrationTest {
    @Test
    void packagedServerDiscoversAndBuildsExplicitTinyCc(@TempDir Path tempDir) throws Exception {
        var host = TargetPlatform.getNativePlatform();
        Assumptions.assumeTrue(Set.of(TargetPlatform.WINDOWS_X86_64, TargetPlatform.LINUX_X86_64,
                TargetPlatform.LINUX_AARCH64, TargetPlatform.MACOS_AARCH64).contains(host));
        RpcPackagedServer.run(tempDir, (rpc, kinds, systemCache) -> {
            assertTrue(kinds.contains("TINY_CC"), "The shipped jar must expose TinyCC without GDCC_TINYCC_HOME: " + kinds);
            var options = RpcPackagedServer.options(rpc, tempDir);
            options.addProperty("cCompilerKind", "TINY_CC");
            RpcPackagedServer.assertBuild(rpc, options, "tcc object cache");
            try (var files = Files.walk(systemCache.resolve("gdcc/tinycc"))) {
                assertTrue(files.anyMatch(file -> file.getFileName().toString().equals(".ready")),
                        "The shipped bundle must be extracted and verified into the empty cache");
            }
        });
    }
}
