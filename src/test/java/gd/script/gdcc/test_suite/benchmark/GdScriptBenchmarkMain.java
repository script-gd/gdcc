package gd.script.gdcc.test_suite.benchmark;

import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.ZigCcCompiler;
import gd.script.gdcc.backend.c.build.ZigUtil;

import java.util.List;
import java.util.Objects;

public final class GdScriptBenchmarkMain {
    private GdScriptBenchmarkMain() {
    }

    static void main(String... args) throws Exception {
        var runner = runnerFor(args);
        if (runner.usesZig()) {
            requireZig();
        }
        requireGodotBinary();
        runner.resetReport();
        var scriptPaths = runner.listBenchmarkResourcePaths();
        if (scriptPaths.isEmpty()) {
            throw new IllegalStateException("Expected at least one bundled benchmark case");
        }

        runBenchmarkCases(runner, scriptPaths);
        System.out.println("[gdcc-benchmark] report=" + runner.outputPath().toAbsolutePath());
    }

    static GdScriptBenchmarkRunner runnerFor(String... args) {
        Objects.requireNonNull(args);
        if (args.length == 0) {
            return new GdScriptBenchmarkRunner();
        }
        if (args.length == 2 && args[0].equals("--backend")) {
            return switch (args[1]) {
                case "justclang" -> new GdScriptBenchmarkRunner();
                case "zig" ->
                        new GdScriptBenchmarkRunner(Thread.currentThread().getContextClassLoader(), new ZigCcCompiler());
                default -> throw new IllegalArgumentException("Expected --backend justclang or --backend zig");
            };
        }
        throw new IllegalArgumentException("Usage: benchmark [--backend justclang|zig]");
    }

    private static void runBenchmarkCases(GdScriptBenchmarkRunner runner, List<String> scriptPaths) throws Exception {
        for (var scriptPath : scriptPaths) {
            var result = runner.compileAndRunBenchmarkCase(scriptPath);
            if (!result.runResult().stopSignalSeen()) {
                throw new IllegalStateException("Benchmark run did not reach shutdown for " + scriptPath);
            }
            if (!result.runResult().combinedOutput().contains(GdScriptBenchmarkRunner.RESULT_LINE_PREFIX)) {
                throw new IllegalStateException("Benchmark output missed result lines for " + scriptPath);
            }
            if (!result.runResult().combinedOutput().contains(GdScriptBenchmarkRunner.expectedPassMarker(scriptPath))) {
                throw new IllegalStateException("Benchmark output missed pass marker for " + scriptPath);
            }
            if (result.report().cases().stream().noneMatch(caseSummary -> caseSummary.casePath().equals(scriptPath))) {
                throw new IllegalStateException("Merged report missed case " + scriptPath);
            }
        }
    }

    private static void requireZig() {
        if (ZigUtil.findZig() == null) {
            throw new IllegalStateException("Zig not found; install zig before running benchmarks.");
        }
    }

    private static void requireGodotBinary() {
        if (GodotGdextensionTestRunner.findGodotBinaryFromEnv() == null) {
            throw new IllegalStateException("GODOT_BIN must point to a runnable Godot binary before running benchmarks.");
        }
    }
}
