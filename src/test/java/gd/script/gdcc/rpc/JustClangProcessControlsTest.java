package gd.script.gdcc.rpc;

import gd.script.gdcc.backend.c.build.JustClangCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static gd.script.gdcc.rpc.RpcHttpTestClient.params;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JustClangProcessControlsTest {
    private static final String CONFIGURE = "server.configureJustClangProcesses";

    @Test
    void liveServerGrowsWithoutShrinkingAndRestartsAtSavedLimit(@TempDir Path tempDir) throws Exception {
        RpcPackagedServer.run(Files.createDirectory(tempDir.resolve("initial")), builder -> {
            builder.environment().put("GDCC_JUSTCLANG_PROCESSES", "9");
            builder.command().add(1, "-Dgdcc.justclang.processes=bad");
            builder.command().addAll(List.of("--justclang-processes", "2"));
        }, (rpc, _, _) -> {
            assertEquals(2, rpc.callForResult(CONFIGURE, null).getAsInt());
            for (var invalid : List.of("3", 0, -1, true, 4.5, 4294967301L)) {
                var error = rpc.call(CONFIGURE, params("maxProcesses", invalid)).getAsJsonObject("error");
                assertEquals(-32602, error.get("code").getAsInt());
            }
            assertEquals(2, rpc.callForResult(CONFIGURE, null).getAsInt());
            for (var requested : List.of(4, 2, 3)) {
                assertEquals(4, rpc.callForResult(CONFIGURE, params("maxProcesses", requested)).getAsInt());
            }
            assertEquals(4, rpc.callForResult(CONFIGURE, null).getAsInt());
        });
        RpcPackagedServer.run(Files.createDirectory(tempDir.resolve("restart")),
                builder -> builder.command().add(1, "-Dgdcc.justclang.processes=8"), (rpc, _, _) -> {
            assertEquals(3, rpc.callForResult(CONFIGURE, params("maxProcesses", 3)).getAsInt());
            assertEquals(3, rpc.callForResult(CONFIGURE, null).getAsInt());
        });
    }

    @Test
    void liveConfigurationSurvivesLegacyOptionsAndCompiles(@TempDir Path tempDir) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        RpcPackagedServer.run(tempDir, builder -> {
            builder.command().add(1, "-Dgdcc.justclang.processes=1");
            builder.environment().put("GDCC_JUSTCLANG_PROCESSES", "4");
        }, (rpc, _, _) -> {
            assertEquals(1, rpc.callForResult(CONFIGURE, null).getAsInt());
            assertEquals(2, rpc.callForResult(CONFIGURE, params("maxProcesses", 2)).getAsInt());
            var options = RpcPackagedServer.options(rpc, tempDir);
            options.addProperty("cCompilerKind", "JUSTCLANG");
            options.addProperty("godotVersion", "V480");
            RpcPackagedServer.assertBuild(rpc, options, "clang object cache");
            assertEquals(2, rpc.callForResult(CONFIGURE, null).getAsInt());
        });
    }
}
