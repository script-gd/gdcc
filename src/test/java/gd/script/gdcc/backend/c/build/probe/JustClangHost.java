package gd.script.gdcc.backend.c.build.probe;

import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.JustClangProcesses;
import gd.script.gdcc.backend.c.build.TargetPlatform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/// Standalone host for testing startup configuration and shutdown with a fresh JVM.
public final class JustClangHost {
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
        var compiler = new JustClangCompiler();
        for (var count : List.of(1, 2, 1)) {
            var actual = JustClangProcesses.configureProcesses(count);
            var result = compiler.compile(project, List.of(), List.of(source), "module",
                    COptimizationLevel.RELEASE, TargetPlatform.WEB_WASM32, true, true, null);
            if (!result.success()) {
                throw new AssertionError(result.buildLog());
            }
            try (var children = ProcessHandle.current().children()) {
                var pids = children.map(ProcessHandle::pid).toList();
                System.out.println("limit=" + actual + " children=" + pids.size());
                pids.forEach(pid -> System.out.println("child=" + pid));
            }
        }
    }
}
