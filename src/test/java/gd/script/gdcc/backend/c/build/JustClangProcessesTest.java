package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.c.build.probe.JustClangHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JustClangProcessesTest {
    @TempDir
    Path project;

    @Test
    void initialConfigurationIsLazyAndValidatesOnlySelectedSource() throws Exception {
        assertEquals("initial=1", run(null, null, "default", false, false, true));
        assertEquals("initial=3", run("3", null, "default", false, false, true));
        assertEquals("initial=4", run("invalid", "4", "default", false, false, true));
        assertEquals("initial=2", run("invalid", "0", "2", false, false, true));
        assertTrue(run("0", null, "default", false, false, false).contains("GDCC_JUSTCLANG_PROCESSES"));
        assertTrue(run("1", "2147483648", "default", false, false, false).contains("gdcc.justclang.processes"));
        assertTrue(run(null, null, "-1", false, false, false).contains("positive integer"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void packagedAndModuleHostsGrowOnceReuseAndStopChildrenWithoutPath(boolean module) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable());
        var output = run(null, null, "default", module, true, true);
        assertTrue(output.contains("limit=1 children=0"), output);
        assertEquals(2, output.lines().filter("limit=2 children=1"::equals).count(), output);
        var children = output.lines().filter(line -> line.startsWith("child="))
                .map(line -> Long.parseLong(line.substring(6))).distinct().toList();
        assertEquals(1, children.size(), output);
        assertFalse(ProcessHandle.of(children.getFirst()).map(ProcessHandle::isAlive).orElse(false), output);
        assertTrue(Files.size(project.resolve("module.wasm")) > 0);
    }

    private String run(String env, String property, String explicit, boolean module, boolean compile, boolean success)
            throws Exception {
        var jar = System.getProperty("gdcc.test.jar");
        var deps = System.getProperty("gdcc.test.modulePath");
        assumeTrue(jar != null && (!module || deps != null));
        var classes = Path.of(JustClangHost.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        var command = new ArrayList<>(List.of(java.toString()));
        if (property != null) {
            command.add("-Dgdcc.justclang.processes=" + property);
        }
        if (module) {
            command.addAll(List.of("--module-path", jar + File.pathSeparator + deps, "--add-modules", "gdcc",
                    "--add-exports", "gdcc/gd.script.gdcc.backend.c.build=ALL-UNNAMED",
                    "--enable-native-access=gd.script.justclang", "-cp", classes.toString()));
        } else {
            command.addAll(List.of("--enable-native-access=ALL-UNNAMED", "-cp", classes + File.pathSeparator + jar));
        }
        command.addAll(List.of(JustClangHost.class.getName(), explicit));
        if (compile) {
            command.add(project.toString());
        }
        var log = project.resolve("host.log");
        var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        var environment = builder.environment();
        environment.remove("GDCC_JUSTCLANG_PROCESSES");
        environment.remove("GDCC_SHARED_C_COMPILER_CACHE");
        if (env != null) {
            environment.put("GDCC_JUSTCLANG_PROCESSES", env);
        }
        environment.put("PATH", project.toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), () -> "timeout: " + command);
            var output = Files.readString(log).strip();
            assertEquals(success, process.exitValue() == 0, output);
            return compile || !success ? output : output.lines().filter(line -> line.startsWith("initial="))
                    .findFirst().orElseThrow();
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor();
            }
        }
    }
}
