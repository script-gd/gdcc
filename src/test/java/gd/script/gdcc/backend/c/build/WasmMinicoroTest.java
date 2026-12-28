package gd.script.gdcc.backend.c.build;

import gd.script.justclang.AsyncifyOptions;
import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.JustClang;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class WasmMinicoroTest {
    private static final Target TARGET = Target.WASM32_EMSCRIPTEN;
    private static final JustClangSession SESSION = JustClangSession.PROCESS;
    private static final Path ROOT = Path.of("src/main/c/codegen").toAbsolutePath().normalize();
    private static final Path GDCC = ROOT.resolve("include_common/gdcc");
    private static final Path GODOT = ROOT.resolve("include_451/godot");

    @TempDir
    Path directory;

    @BeforeAll
    static void prepareCompiler() throws IOException, InterruptedException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        SESSION.prepare();
    }

    @ParameterizedTest
    @EnumSource
    void switchesAndUnwindsRealCoroutines(COptimizationLevel level) throws Exception {
        run(level, WebCoroutineBudget.DEFAULT, "switch, cancel, OOM, bounds, guards and deep yield passed");
    }

    @ParameterizedTest
    @EnumSource
    void minimumBudgetHandlesShallowCallsAndReportsDeepYieldOverflow(COptimizationLevel level) throws Exception {
        run(level, new WebCoroutineBudget(32, 1), "switch, cancel, OOM, bounds, guards and deep yield passed");
    }

    @ParameterizedTest
    @EnumSource
    void largestBudgetMatchesActualDescriptorWithoutAllocating(COptimizationLevel level) throws Exception {
        run(level, new WebCoroutineBudget(4_194_286, 16), "size only");
    }

    @ParameterizedTest
    @EnumSource
    void rejectsMissingOrUnsafeByteBudgets(COptimizationLevel level) throws Exception {
        var thin = level == COptimizationLevel.RELEASE;
        var input = GDCC.resolve("minicoro.c");
        var object = directory.resolve(thin ? "minicoro.bc" : "minicoro.o");
        checkSuccess(compile(input, object, WebCoroutineBudget.DEFAULT.compileFlags(), thin));
        var stack = "-DGDCC_WEB_CORO_STACK_BYTES=";
        var buffer = "-DGDCC_WEB_CORO_ASYNCIFY_BYTES=";
        for (var flags : List.of(List.of(stack + "32768u"), List.of(buffer + "1024u"),
                List.of(stack + "31744u", buffer + "1024u"), List.of(stack + "32768u", buffer + "0u"),
                List.of(stack + "32769u", buffer + "1024u"), List.of(stack + "32768u", buffer + "1025u"),
                List.of(stack + "4294949888u", buffer + "16384u"))) {
            var result = compile(input, object, flags, thin);
            assertFalse(result.succeeded(), flags::toString);
            assertTrue(result.canRunAgain() && result.diagnostics().contains("GDCC_WEB_CORO_"), result::diagnostics);
        }
    }

    private void run(COptimizationLevel level, WebCoroutineBudget budget, String expected) throws Exception {
        var node = TinyCcCliTestSupport.findOnPath(TargetPlatform.getNativePlatform().isWindows() ? "node.exe" : "node");
        assumeTrue(node != null, "Node.js is required to run the transformed WebAssembly module");
        var thin = level == COptimizationLevel.RELEASE;
        var probe = Files.writeString(directory.resolve("probe.c"), CProbeSources.load("wasm_minicoro_probe.c"));
        var objects = new ArrayList<Path>();
        for (var file : List.of(probe, GDCC.resolve("gdcc_coroutine.c"), GODOT.resolve("godot_binding.c"))) {
            var object = directory.resolve(file.getFileName() + (thin ? ".bc" : ".o"));
            checkSuccess(compile(file, object, budget.compileFlags(), thin));
            objects.add(object);
        }
        var allowed = Files.writeString(directory.resolve("host.txt"), """
                emscripten_stack_get_current
                _emscripten_stack_restore
                probe_failure
                probe_asyncify_state
                probe_error
                calloc
                free
                snprintf
                fprintf
                vsnprintf
                stderr
                puts
                __assert_fail
                """);
        var arguments = new ArrayList<>(List.of("--export=probe_run", "--export=probe_size",
                "--allow-undefined-file=" + allowed));
        if (thin) {
            arguments.add("--lto-O2");
        }
        var linked = directory.resolve("linked.wasm");
        var link = new LinkRequest(TARGET, OutputKind.SHARED_LIBRARY, linked, objects, arguments);
        checkSuccess(SESSION.invoke(engine -> engine.link(link)));
        var module = directory.resolve("coroutine.wasm");
        var options = AsyncifyOptions.builder().ignoreImports(true).ignoreIndirectCalls(true)
                .addFunction("_mco_main").build();
        checkSuccess(SESSION.invoke(_ -> JustClang.open().asyncify(new AsyncifyRequest(linked, module, options))));

        var host = Files.writeString(directory.resolve("host.cjs"), CProbeSources.load("wasm_minicoro_host.cjs"));
        var run = RuntimeProbeToolchain.runProcess(List.of(node.toString(), host.toString(), module.toString(),
                Long.toString(WebCoroutineBudgetTest.expectedAllocationBytes(budget)), Integer.toString(budget.stackKiB()),
                Integer.toString(budget.asyncifyKiB())), Duration.ofSeconds(20), directory);
        assertEquals(0, run.exitCode(), run::diagnostic);
        assertEquals(expected, run.outputLines().getLast(), run::diagnostic);
    }

    private ToolResult compile(Path input, Path output, List<String> budgetFlags, boolean thin)
            throws IOException, InterruptedException {
        var flags = new ArrayList<>(List.of("-std=c23", "-fPIC", "-Wno-macro-redefined", "-Wno-pointer-sign",
                "-I" + GDCC, "-I" + GODOT, thin ? "-O2" : "-O0"));
        if (thin) {
            flags.add("-flto=thin");
        }
        flags.addAll(budgetFlags);
        var request = new CompileRequest(TARGET, input, output, flags);
        return SESSION.invoke(engine -> engine.emit(request, thin));
    }

    private static void checkSuccess(ToolResult result) {
        assertTrue(result.succeeded() && result.canRunAgain(), result::diagnostics);
    }
}
