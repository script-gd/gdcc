package gd.script.gdcc.backend.c.build.probe;

import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.JustClangProcesses;
import gd.script.gdcc.backend.c.build.TargetPlatform;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// Standalone host for testing startup configuration and shutdown with a fresh JVM.
public final class JustClangHost {
    private static final String WORKER_MAIN = "gd.script.gdcc.backend.c.build.JustClangWorkerMain";

    static void main(String[] args) throws Exception {
        var requested = args[0].equals("default") ? null : Integer.valueOf(args[0]);
        var limit = JustClangProcesses.configureProcesses(requested);
        System.out.println("initial=" + limit);
        if (args.length == 1) {
            return;
        }
        var project = Path.of(args[1]);
        var source = Files.writeString(project.resolve("entry.c"), """
                __attribute__((import_module("asyncify"), import_name("start_unwind"))) void start_unwind(void *);
                __attribute__((import_module("asyncify"), import_name("start_rewind"))) void start_rewind(void *);
                __attribute__((import_module("asyncify"), import_name("stop_unwind"))) void stop_unwind(void);
                __attribute__((import_module("asyncify"), import_name("stop_rewind"))) void stop_rewind(void);
                __attribute__((noinline)) int _mco_main(int kind, void *data) {
                    if (kind) { start_unwind(data); stop_unwind(); }
                    else { start_rewind(data); stop_rewind(); }
                    return GDCC_WEB_CORO_STACK_BYTES;
                }
                int gdextension_entry(int kind, void *data, int c) { return _mco_main(kind, data) + c; }
                """);
        // Keep an unrelated child alive on every platform. Without a file, jar reads the open stdin pipe.
        var jar = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "jar.exe" : "jar");
        var helper = new ProcessBuilder(jar.toString(), "--list").start();
        try {
            compileRounds(project, source, helper);
        } finally {
            helper.destroyForcibly().waitFor();
        }
    }

    private static void compileRounds(Path project, Path source, Process helper) throws Exception {
        var compiler = new JustClangCompiler();
        for (var count : List.of(1, 2, 1)) {
            var actual = JustClangProcesses.configureProcesses(count);
            var result = compiler.compile(project, List.of(), List.of(source), "module",
                    COptimizationLevel.RELEASE, TargetPlatform.WEB_WASM32, true, true, null);
            if (!result.success()) {
                throw new AssertionError(result.buildLog());
            }
            if (!helper.isAlive()) {
                throw new AssertionError("Unrelated child exited early");
            }
            try (var children = ProcessHandle.current().children()) {
                var pids = children.filter(child -> isWorker(child, helper.pid())).map(ProcessHandle::pid).toList();
                System.out.println("limit=" + actual + " children=" + pids.size());
                pids.forEach(pid -> System.out.println("child=" + pid));
            }
        }
    }

    private static boolean isWorker(ProcessHandle child, long helperPid) {
        var info = child.info();
        if (!child.isAlive()) {
            return false;
        }
        var args = info.arguments().orElse(null);
        if (args != null && args.length >= 2) {
            var entry = args[args.length - 2];
            if (entry.equals(WORKER_MAIN) || entry.equals("gdcc/" + WORKER_MAIN)) {
                if (!args[args.length - 1].equals(Long.toString(ProcessHandle.current().pid()))) {
                    throw new AssertionError("Wrong parent for worker " + child.pid());
                }
                return true;
            }
        }

        // Windows may omit arguments. Only workers use the Java launcher in this isolated host.
        var command = info.command();
        if (command.isEmpty()) {
            if (child.pid() == helperPid) {
                return false;
            }
            throw new AssertionError("Cannot identify live child " + child.pid());
        }
        var name = Path.of(command.get()).getFileName().toString();
        if (!name.equalsIgnoreCase("java") && !name.equalsIgnoreCase("java.exe")) {
            System.out.println("other=" + name);
            return false;
        }
        if (args != null && args.length > 0) {
            throw new AssertionError("Unexpected Java child " + child.pid());
        }
        return true;
    }
}
