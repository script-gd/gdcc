package gd.script.gdcc.rpc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static gd.script.gdcc.rpc.RpcHttpTestClient.params;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/// Exercises the installed jar layout, not the Gradle test classpath. Neither an existing
/// compiler cache nor toolchain environment variables may satisfy a packaged-build assertion.
final class RpcPackagedServer {
    private RpcPackagedServer() {
    }

    interface Scenario {
        void run(RpcHttpTestClient rpc, List<String> kinds, Path systemCache) throws Exception;
    }

    static void run(Path tempDir, Scenario scenario) throws Exception {
        run(tempDir, _ -> {
        }, scenario);
    }

    static void run(Path tempDir, Consumer<ProcessBuilder> configure, Scenario scenario) throws Exception {
        var host = TargetPlatform.getNativePlatform();
        var jar = System.getProperty("gdcc.test.jar");
        Assumptions.assumeTrue(jar != null, "Run via Gradle to build the production jar");
        var home = Files.createDirectory(tempDir.resolve("home"));
        var output = tempDir.resolve("server.log");
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var javaBin = Path.of(System.getProperty("java.home"), "bin", host.isWindows() ? "java.exe" : "java");
        var builder = new ProcessBuilder(javaBin.toString(), "--enable-native-access=ALL-UNNAMED",
                "-Duser.home=" + home, "-jar", jar, "serve", "--host", "127.0.0.1", "--port", Integer.toString(port))
                .redirectErrorStream(true).redirectOutput(output.toFile());
        var environment = builder.environment();
        for (var key : List.of("GDCC_TINYCC_HOME", "GDCC_TINYCC_TCC", "ZIG", "ZIG_HOME", "ZIG_ROOT", "zig", "Path", "path")) {
            environment.remove(key);
        }
        var bin = Files.createDirectory(tempDir.resolve("bin"));
        if (host.isMacOS()) {
            // libtcc uses posix_spawnp for ad-hoc signing. Expose only the system signer, not the host toolchain.
            Files.createSymbolicLink(bin.resolve("codesign"), Path.of("/usr/bin/codesign"));
        }
        environment.put("PATH", bin.toString());
        environment.put("HOME", home.toString());
        environment.put("LOCALAPPDATA", home.toString());
        environment.put("USERPROFILE", home.toString());
        var xdgCache = tempDir.resolve("xdg-cache");
        environment.put("XDG_CACHE_HOME", xdgCache.toString());
        environment.put("GDCC_SHARED_C_COMPILER_CACHE", tempDir.resolve("compiler-cache").toString());
        environment.put("GDCC_SHARED_INCLUDE", tempDir.resolve("include-cache").toString());
        configure.accept(builder);
        var process = builder.start();
        try {
            var rpc = new RpcHttpTestClient(URI.create("http://127.0.0.1:" + port + "/rpc"));
            var ready = false;
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            while (process.isAlive() && System.nanoTime() < deadline) {
                try {
                    ready = rpc.callForResult("server.ping", null).getAsString().equals("pong");
                    break;
                } catch (IOException _) {
                    Thread.sleep(100);
                }
            }
            assertTrue(ready, "Packaged server did not start: " + Files.readString(output));
            var kinds = rpc.callForResult("server.availableCCompilerKinds", null).getAsJsonArray()
                    .asList().stream().map(JsonElement::getAsString).toList();
            rpc.callForResult("module.create", params("moduleId", "packaged", "moduleName", "Packaged"));
            rpc.callForResult("vfs.putFile", params("moduleId", "packaged", "path", "/src/main.gd",
                    "content", """
                            class_name PackagedProbe
                            extends RefCounted
                            func value() -> int:
                                return 1
                            """));
            var systemCache = host.isWindows() ? home : host.isMacOS() ? home.resolve("Library/Caches") : xdgCache;
            scenario.run(rpc, kinds, systemCache);
            rpc.callForResult("server.shutdown", null);
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Packaged server did not shut down");
            assertEquals(0, process.exitValue(), Files.readString(output));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    static JsonObject options(RpcHttpTestClient rpc, Path tempDir) throws Exception {
        var options = rpc.callForResult("options.get", params("moduleId", "packaged")).getAsJsonObject();
        assertTrue(options.get("cCompilerKind").isJsonNull());
        assertEquals("DEBUG", options.get("optimizationLevel").getAsString());
        options.addProperty("projectPath", tempDir.resolve("project").toString());
        return options;
    }

    static JsonObject compile(RpcHttpTestClient rpc, JsonObject options) throws Exception {
        rpc.callForResult("options.set", params("moduleId", "packaged", "compileOptions", options));
        var taskId = rpc.callForResult("compile.start", params("moduleId", "packaged"))
                .getAsJsonObject().get("taskId").getAsLong();
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
        while (System.nanoTime() < deadline) {
            var task = rpc.callForResult("compile.getTask", params("taskId", taskId)).getAsJsonObject();
            if (Set.of("SUCCEEDED", "FAILED", "CANCELED").contains(task.get("state").getAsString())) {
                return task;
            }
            Thread.sleep(100);
        }
        return fail("Timed out waiting for packaged build " + taskId);
    }

    static void assertBuild(RpcHttpTestClient rpc, JsonObject options, String cacheLabel) throws Exception {
        var task = compile(rpc, options);
        assertEquals("SUCCEEDED", task.get("state").getAsString(), task::toString);
        var result = task.getAsJsonObject("result");
        assertEquals("SUCCESS", result.get("outcome").getAsString());
        var snapshot = result.getAsJsonObject("compileOptions");
        assertEquals(options.get("cCompilerKind"), snapshot.get("cCompilerKind"));
        assertEquals(options.get("optimizationLevel"), snapshot.get("optimizationLevel"));
        assertTrue(result.get("buildLog").getAsString().contains(cacheLabel), result::toString);
        assertTrue(Files.isRegularFile(Path.of(result.getAsJsonArray("artifacts").get(0).getAsString())));
    }
}
