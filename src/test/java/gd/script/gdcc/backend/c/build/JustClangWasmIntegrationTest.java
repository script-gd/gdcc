package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.api.CompileOptions;
import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static gd.script.gdcc.backend.c.build.TargetPlatform.WEB_WASM32;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Isolated
class JustClangWasmIntegrationTest {
    @TempDir
    Path directory;

    @Test
    void explicitUnsupportedBackendsRejectWebBeforeToolchainLookup() throws IOException {
        var lookups = new AtomicInteger();
        var zig = new ZigCcCompiler(CProcessLauncher.processBuilder(), () -> {
            lookups.incrementAndGet();
            return null;
        });
        var tiny = new TinyCcCompiler(() -> {
            lookups.incrementAndGet();
            throw new IOException("No TinyCC bundle");
        }, (_, _, _) -> fail("Unexpected TinyCC invocation"));
        var source = Files.writeString(directory.resolve("test.c"), "int x;");
        for (var compiler : List.of(zig, tiny)) {
            var result = compiler.compile(directory, List.of(), List.of(source), "test", COptimizationLevel.DEBUG, WEB_WASM32);
            assertFalse(result.success());
            assertEquals("Web targets require the JustClang backend (--backend justclang)", result.buildLog());
            assertTrue(result.artifacts().isEmpty());
            assertFalse(Files.exists(directory.resolve("test.wasm")));
        }
        assertEquals(0, lookups.get());
    }

    @Test
    void releaseLinksIntegerSummationLoops() throws IOException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        var project = new CProjectInfo("web_check", GodotVersion.V480, directory,
                COptimizationLevel.RELEASE, WEB_WASM32, CCompilerKind.JUSTCLANG);
        var codegen = prepare(project, WebExportProject.resource("web/web_check.gd3"));
        var result = new CProjectBuilder(new JustClangCompiler(), Map.of()).buildProject(project, codegen);
        assertTrue(result.success(), result::buildLog);
        assertTrue(Files.isRegularFile(result.artifacts().getFirst()));
    }

    @ParameterizedTest
    @EnumSource
    void automaticBuildUsesTheRightObjectsForEveryBudget(COptimizationLevel level) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        var node = TinyCcCliTestSupport.findOnPath(TargetPlatform.getNativePlatform().isWindows() ? "node.exe" : "node");
        assumeTrue(node != null, "Node.js is required to measure coroutine memory in Wasm");
        var host = Files.writeString(directory.resolve("budget.cjs"), CProbeSources.load("wasm_budget_host.cjs"));
        var engine = new RecordingEngine(JustClangEngine.open(), directory);
        var clang = new JustClangCompiler(new JustClangSession(() -> engine), Map.of(), _ -> 64L << 20);
        var zig = new ZigCcCompiler(CProcessLauncher.processBuilder(), () -> fail("Unexpected Zig lookup"));
        var builder = new CProjectBuilder(Map.of(CCompilerKind.JUSTCLANG, clang, CCompilerKind.ZIG_CC, zig,
                CCompilerKind.TINY_CC, new TinyCcCompiler()), Map.of());
        var initial = project(level, null, null);
        // Preparing once keeps compiled_at and the rest of the generated C inputs fixed.
        var codegen = prepare(initial, """
                class_name BudgetProbe
                extends Node
                signal ready_to_resume
                func suspend() -> void:
                    await ready_to_resume
                """);
        var largerStack = project(level, 320, 16);
        var both = project(level, 320, 24);
        var projects = List.of(initial, largerStack, both, both, initial);
        for (var i = 0; i < projects.size(); i++) {
            engine.emits.clear();
            var result = builder.buildProject(projects.get(i), codegen);
            assertTrue(result.success(), result::buildLog);
            assertEquals(i + 1, engine.links.size());
            assertEquals(i + 1, engine.transforms);
            var inputs = engine.links.get(i).inputs();
            assertFalse(inputs.isEmpty());
            if (i < 3) {
                assertTrue(result.buildLog().contains("0 hits, " + inputs.size() + " misses"), result::buildLog);
                assertEquals(inputs.size(), engine.emits.size());
                assertTrue(engine.emits.stream().allMatch(request -> request.target() == Target.WASM32_EMSCRIPTEN));
            } else {
                assertTrue(result.buildLog().contains(inputs.size() + " hits, 0 misses"), result::buildLog);
                assertTrue(engine.emits.isEmpty());
                assertEquals(Set.copyOf(engine.links.get(i == 3 ? 2 : 0).inputs()), Set.copyOf(inputs));
            }
            var budget = projects.get(i).getWebCoroutineBudget();
            assertNotNull(budget);
            var run = RuntimeProbeToolchain.runProcess(List.of(node.toString(), host.toString(),
                            result.artifacts().getFirst().toString(), Integer.toString(budget.stackKiB()),
                            Integer.toString(budget.asyncifyKiB()), Long.toString(WebCoroutineBudgetTest.expectedAllocationBytes(budget))),
                    Duration.ofSeconds(20), directory);
            assertEquals(0, run.exitCode(), run::diagnostic);
        }
    }

    private CProjectInfo project(COptimizationLevel level, Integer stack, Integer asyncify) {
        var options = new CompileOptions(GodotVersion.V451, directory, level, WEB_WASM32, false,
                CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, null, null, stack, asyncify);
        return new CProjectInfo("budget", options.godotVersion(), directory, level, WEB_WASM32,
                options.effectiveCCompilerKind(), false, options.effectiveWebCoroutineBudget());
    }

    private CCodegen prepare(CProjectInfo project, String script) throws IOException {
        var diagnostics = new DiagnosticManager();
        var source = new GdScriptParserService().parseUnit(directory.resolve(project.projectName() + ".gd"), script, diagnostics);
        var module = new FrontendModule(project.projectName(), List.of(source), Map.of());
        var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(project.godotVersion()));
        var lowered = new FrontendLoweringPassManager().lower(module, registry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        assertNotNull(lowered);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(project, registry), lowered);
        return codegen;
    }

    private static final class RecordingEngine implements JustClangEngine {
        private final JustClangEngine real;
        private final List<CompileRequest> emits = new ArrayList<>();
        private final List<LinkRequest> links = new ArrayList<>();
        private int transforms;

        private final Path probe;

        private RecordingEngine(JustClangEngine real, Path directory) throws IOException {
            this.real = real;
            // The public header requires valid defines. Use fixed sizes unlike every measured budget;
            // the observer must measure the linked runtime, never its own compile-time constants.
            var source = Files.writeString(directory.resolve("observer.c"), CProbeSources.load("wasm_budget_probe.c"));
            probe = directory.resolve("observer.o");
            var flags = new ArrayList<>(new WebCoroutineBudget(32, 1).compileFlags());
            flags.add("-fPIC");
            flags.add("-I" + Path.of("src/main/c/codegen/include_common/gdcc").toAbsolutePath());
            var emitted = real.emit(new CompileRequest(Target.WASM32_EMSCRIPTEN, source, probe, flags), false);
            assertTrue(emitted.succeeded(), emitted::diagnostics);
        }

        @Override
        public ToolResult emit(CompileRequest request, boolean bitcode) throws IOException {
            emits.add(request);
            return real.emit(request, bitcode);
        }

        @Override
        public ToolResult link(LinkRequest request) throws IOException {
            links.add(request);
            var inputs = new ArrayList<>(request.inputs());
            inputs.add(probe);
            var arguments = new ArrayList<>(request.arguments());
            arguments.add("--export=probe_budget");
            return real.link(new LinkRequest(request.target(), OutputKind.SHARED_LIBRARY, request.output(), inputs, arguments));
        }

        @Override
        public ToolResult asyncify(AsyncifyRequest request) throws IOException {
            transforms++;
            return real.asyncify(request);
        }
    }
}
