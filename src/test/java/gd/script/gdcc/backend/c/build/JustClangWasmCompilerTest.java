package gd.script.gdcc.backend.c.build;

import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Isolated
class JustClangWasmCompilerTest {
    private static final String PLAIN = """
            int gdextension_entry(int a, int b, int c) { return a + b + c; }
            """;
    private static final String COROUTINE = """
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
            """;

    @TempDir
    Path directory;
    private Path source;
    private Path output;
    private final Probe engine = new Probe();
    private final JustClangSession session = new JustClangSession(() -> engine);
    private JustClangCompiler compiler;
    private int spaceChecks;

    @BeforeEach
    void prepare() throws IOException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        engine.real = JustClangEngine.open();
        compiler = new JustClangCompiler(session, Map.of(), _ -> {
            spaceChecks++;
            if (engine.fault == Fault.LINK_SPACE || engine.fault == Fault.TRANSFORM_SPACE && spaceChecks == 2) {
                return 0;
            }
            return 64L << 20;
        }, "test");
        source = Files.writeString(directory.resolve("entry.c"), PLAIN);
        output = directory.resolve("fixture.wasm");
    }

    private CCompileResult build(boolean coroutine) {
        return compiler.compile(directory, List.of(), List.of(source), "fixture", COptimizationLevel.DEBUG,
                TargetPlatform.WEB_WASM32, false, coroutine, WebCoroutineBudget.DEFAULT);
    }

    @Test
    void eachBudgetAffectsAllObjectsButNeverCachesTheLinkedOrTransformedModule() throws Exception {
        Files.writeString(source, COROUTINE);
        var other = Files.writeString(directory.resolve("other.c"), """
                int buffer_bytes(void) { return GDCC_WEB_CORO_ASYNCIFY_BYTES; }
                """);
        var budgets = List.of(WebCoroutineBudget.DEFAULT, new WebCoroutineBudget(320, 16),
                new WebCoroutineBudget(320, 24), WebCoroutineBudget.DEFAULT);
        for (var i = 0; i < budgets.size(); i++) {
            var budget = budgets.get(i);
            var inputs = List.of(source, other);
            var result = compiler.compile(directory, List.of(), inputs, "fixture", COptimizationLevel.DEBUG,
                    TargetPlatform.WEB_WASM32, true, true, budget);
            assertTrue(result.success(), result::buildLog);
            assertEquals(List.of(output), result.artifacts());
            assertTrue(Files.size(output) > 0);
            Files.delete(output);
            assertEquals(i + 1, engine.links);
            assertEquals(i + 1, engine.transforms);
            if (i == budgets.size() - 1) {
                assertTrue(engine.emits.isEmpty());
                assertTrue(result.buildLog().contains("2 hits, 0 misses"), result::buildLog);
            } else {
                assertEquals(inputs.size(), engine.emits.size());
                assertEquals(Set.copyOf(inputs), Set.copyOf(engine.emits.stream().map(CompileRequest::source).toList()));
                // Let Clang evaluate each request's definitions without changing the cached source inputs.
                var check = Files.writeString(directory.resolve("check.c"), """
                        _Static_assert(GDCC_WEB_CORO_STACK_BYTES == %d, "wrong stack budget");
                        _Static_assert(GDCC_WEB_CORO_ASYNCIFY_BYTES == %d, "wrong Asyncify budget");
                        """.formatted(budget.stackKiB() * 1024L, budget.asyncifyKiB() * 1024L));
                var object = directory.resolve("check.o");
                for (var request : engine.emits) {
                    var probe = new CompileRequest(request.target(), check, object, request.arguments());
                    var verified = engine.real.emit(probe, false);
                    assertTrue(verified.succeeded(), verified::diagnostics);
                }
                Files.delete(object);
                Files.delete(check);
            }
            engine.emits.clear();
        }
        assertNoTemporaryFiles();
    }

    @Test
    void synchronousModuleDoesNotInvokeAsyncify() {
        var result = build(false);
        assertTrue(result.success(), result::buildLog);
        assertEquals(1, engine.links);
        assertEquals(0, engine.transforms);
    }

    @Test
    void releaseAcceptsOptimizedStringComparisonsAndDiagnostics() throws IOException {
        Files.writeString(source, """
                #include <stdio.h>
                #include <string.h>
                int gdextension_entry(const char *owner, const char *method, int valid) {
                    char name[256];
                    snprintf(name, sizeof(name), "GDCC.static_gdcc(%s.%s)", owner, method);
                    if (!valid) fputs("Missing packed array getter", stderr);
                    return strcmp(name, "GDCC.static_gdcc(ProjectionUtils.validate_shadow_atlas_quadrant_subdivision)") == 0;
                }
                """);
        var result = compiler.compile(directory, List.of(), List.of(source), "fixture", COptimizationLevel.RELEASE,
                TargetPlatform.WEB_WASM32);
        assertTrue(result.success(), result::buildLog);
        assertEquals(List.of(output), result.artifacts());
    }

    @Test
    void rejectsUnrelatedLibcFunctionsEvenWhenTheHostExportsThem() throws IOException {
        Files.writeString(source, """
                #include <stdio.h>
                int gdextension_entry(int a, int b, int c) { return getchar(); }
                """);
        var result = build(false);
        assertFalse(result.success());
        assertTrue(result.buildLog().contains("undefined symbol: getchar"), result::buildLog);
        assertTrue(result.artifacts().isEmpty());
        assertFalse(Files.exists(output));
    }

    private enum Fault {
        TRANSFORM_FAILURE("Asyncify failed"),
        UNUSABLE(JustClangSession.RESTART),
        LINK_SPACE("64 MiB"),
        TRANSFORM_SPACE("64 MiB"),
        WRITE_FAILURE("No space left on device"),
        CANCELLED("interrupted"),
        MISSING_MAIN("Asyncify did not select _mco_main"),
        LEFTOVER_IMPORT("asyncify."),
        MISSING_CONTROLS("asyncify_"),
        NO_DYLINK("dylink.0"),
        SHARED_MEMORY("non-shared"),
        WRONG_ENTRY("gdextension_entry"),
        UNEXPECTED_HOST("env.gdcc_hrx_missing"),
        WRONG_HOST_TYPE("env.free"),
        WRONG_RUNTIME_TYPE("env.__multi3"),
        UNEXPECTED_MODULE("other.free"),
        UNRESOLVED_DATA("godot_missing");

        final String diagnostic;

        Fault(String diagnostic) {
            this.diagnostic = diagnostic;
        }
    }

    @ParameterizedTest
    @EnumSource
    void failedBuildPreservesTheLastModuleAndCleansUp(Fault fault) throws Exception {
        var first = build(false);
        assertTrue(first.success(), first::buildLog);
        var previous = Files.readAllBytes(output);
        spaceChecks = 0;
        engine.fault = fault;
        var candidate = switch (fault) {
            case MISSING_MAIN -> COROUTINE.replace("_mco_main", "other_name");
            case NO_DYLINK, SHARED_MEMORY, MISSING_CONTROLS -> PLAIN.replace("a + b + c", "a - b - c");
            case WRONG_ENTRY -> "double gdextension_entry(int a, int b, int c) { return a; }";
            case UNEXPECTED_HOST -> explicitImport("env", "gdcc_hrx_missing");
            case WRONG_HOST_TYPE -> explicitImport("env", "free");
            case WRONG_RUNTIME_TYPE -> explicitImport("env", "__multi3");
            case UNEXPECTED_MODULE -> explicitImport("other", "free");
            case UNRESOLVED_DATA ->
                    "extern int godot_missing; int gdextension_entry(int a,int b,int c){return godot_missing;}";
            default -> COROUTINE;
        };
        Files.writeString(source, candidate);
        var asyncify = switch (fault) {
            case NO_DYLINK, SHARED_MEMORY, WRONG_ENTRY, UNEXPECTED_HOST, WRONG_HOST_TYPE,
                 WRONG_RUNTIME_TYPE, UNEXPECTED_MODULE, UNRESOLVED_DATA -> false;
            default -> true;
        };
        var result = build(asyncify);
        var interrupted = Thread.interrupted();
        assertFalse(result.success(), result::buildLog);
        assertTrue(result.artifacts().isEmpty());
        assertTrue(result.buildLog().contains(fault.diagnostic), result::buildLog);
        assertEquals(fault == Fault.CANCELLED, interrupted);
        if (fault == Fault.UNUSABLE) {
            assertTrue(build(false).buildLog().contains(JustClangSession.RESTART));
        }
        if (fault == Fault.TRANSFORM_SPACE) {
            assertEquals(2, engine.links);
            assertEquals(0, engine.transforms);
        }
        if (fault == Fault.MISSING_MAIN) {
            assertTrue(result.buildLog().contains("non-existing function name: _mco_main"), result::buildLog);
        }
        assertArrayEquals(previous, Files.readAllBytes(output));
        assertNoTemporaryFiles();
    }

    private static String explicitImport(String owner, String name) {
        return """
                __attribute__((import_module("%s"), import_name("%s"))) int imported(void);
                int gdextension_entry(int a, int b, int c) { return imported(); }
                """.formatted(owner, name);
    }

    private void assertNoTemporaryFiles() throws IOException {
        try (var files = Files.walk(directory)) {
            var unexpected = files.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .filter(path -> !path.toString().matches("entry\\.c|other\\.c|fixture\\.wasm"))
                    .filter(path -> !path.startsWith(Path.of("compiler-cache", "justclang-obj"))
                            || !path.getFileName().toString().matches("[0-9a-f]+\\.o"))
                    .toList();
            assertEquals(List.of(), unexpected);
        }
    }

    private static final class Probe implements JustClangEngine {
        private JustClangEngine real;
        private Fault fault;
        private final List<CompileRequest> emits = new ArrayList<>();
        private int links;
        private int transforms;

        @Override
        public ToolResult emit(CompileRequest request, boolean bitcode) throws IOException {
            emits.add(request);
            if (fault == Fault.SHARED_MEMORY) {
                var flags = new ArrayList<>(request.arguments());
                flags.add("-matomics");
                request = new CompileRequest(request.target(), request.source(), request.output(), flags);
            }
            return real.emit(request, bitcode);
        }

        @Override
        public ToolResult link(LinkRequest request) throws IOException {
            links++;
            if (fault == Fault.SHARED_MEMORY) {
                var flags = new ArrayList<>(request.arguments());
                flags.addAll(List.of("--shared-memory", "--max-memory=268435456"));
                request = new LinkRequest(request.target(), OutputKind.SHARED_LIBRARY, request.output(), request.inputs(), flags);
            }
            var result = real.link(request);
            if (fault == Fault.NO_DYLINK && result.succeeded()) {
                var module = Files.readAllBytes(request.output());
                assertEquals(0, module[8]);
                assertTrue(module[9] > 0, "Fixture has a single-byte custom section length");
                var end = 10 + module[9];
                System.arraycopy(module, end, module, 8, module.length - end);
                Files.write(request.output(), Arrays.copyOf(module, module.length - end + 8));
            }
            return result;
        }

        @Override
        public ToolResult asyncify(AsyncifyRequest request) throws IOException {
            transforms++;
            if (fault == Fault.LEFTOVER_IMPORT || fault == Fault.MISSING_CONTROLS) {
                Files.copy(request.input(), request.output(), StandardCopyOption.REPLACE_EXISTING);
                return new ToolResult(0, true, "");
            }
            var result = real.asyncify(request);
            if (fault == Fault.CANCELLED) {
                Thread.currentThread().interrupt();
            } else if (fault == Fault.WRITE_FAILURE) {
                throw new IOException("No space left on device");
            } else if (fault == Fault.UNUSABLE || fault == Fault.TRANSFORM_FAILURE) {
                return new ToolResult(1, fault != Fault.UNUSABLE, "transformation error");
            }
            return result;
        }
    }
}
