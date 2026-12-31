package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EngineTest
class WasmRuntimeSelectionTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    private static final JustClangSession SESSION = JustClangSession.PROCESS;
    private static final String FIXTURE = """
            class_name WebFixture
            extends Node
            
            signal ping(value: int)
            var owned: RefCounted
            static var saved: RefCounted
            
            func arm(capture: RefCounted) -> void:
                var handler = func(value: int) -> void:
                    capture.call("record", value)
                ping.connect(handler, Object.CONNECT_ONE_SHOT)
            
            func hold(first: RefCounted, second: RefCounted) -> void:
                owned = first
                saved = second
            
            func utility() -> Callable:
                return lerp
            
            func powers(exponent: float, values: PackedInt32Array) -> float:
                var total := 2.0 ** exponent + 10.0 ** exponent
                for value in values:
                    total += 2.0 ** float(value)
                return total
            
            """;

    private enum Scenario {
        SYNC(""),
        NAMED("""
                func wait_for_ping(event: Variant, factory: Callable) -> void:
                    var token: RefCounted = factory.call()
                    var value = await event
                    print("probe:resumed")
                    token.call("record", value)
                """),
        LAMBDA_ONLY("""
                func make_waiter() -> Callable:
                    return func() -> void:
                        await ping
                """);

        final String functions;

        Scenario(String functions) {
            this.functions = functions;
        }
    }

    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource
    void selectsRuntimeFromTargetAndLoweredFunctions(Scenario scenario) throws IOException {
        var desktop = build(TargetPlatform.getNativePlatform(), scenario).names();
        assertTrue(desktop.containsAll(List.of("entry.c", "godot_binding.c", "minicoro.c",
                "gdcc_coroutine.c", "gdcc_hrx.c")), desktop::toString);

        // Reuse the output tree, including a stale translation unit outside the include tree.
        Files.writeString(directory.resolve("gdcc_hrx.c"), "#error stale runtime\n");
        var web = build(TargetPlatform.WEB_WASM32, scenario).names();
        assertTrue(web.containsAll(List.of("entry.c", "godot_binding.c")), web::toString);
        assertFalse(web.contains("gdcc_hrx.c"), web::toString);
        for (var source : List.of("minicoro.c", "gdcc_coroutine.c")) {
            assertEquals(scenario != Scenario.SYNC, web.contains(source), source);
        }
    }

    @ParameterizedTest
    @EnumSource
    void debugObjectsDoNotRequireDesktopRuntime(Scenario scenario) throws Exception {
        var inputs = build(TargetPlatform.WEB_WASM32, scenario);
        var objects = compile(inputs, Target.WASM32_EMSCRIPTEN);
        var nm = TinyCcCliTestSupport.findOnPath("llvm-nm");
        assumeTrue(nm != null, "llvm-nm is required to inspect Wasm object symbols");
        for (var object : objects) {
            var symbols = RuntimeProbeToolchain.runProcess(
                    List.of(nm.toString(), "-u", "-j", object.toString()), Duration.ofSeconds(15), directory);
            assertEquals(0, symbols.exitCode(), symbols::diagnostic);
            var names = symbols.outputLines();
            assertFalse(names.stream().anyMatch(name -> name.contains("gdcc_hrx")
                            || name.contains("mmap") || name.contains("munmap") || name.contains("mprotect")
                            || name.contains("pthread_") || name.contains("tls_") || name.contains("TlsGetValue")),
                    symbols::diagnostic);
            if (object.endsWith("entry.c.o")) {
                assertTrue(names.contains("godot_initialize_interface"), symbols::diagnostic);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
            "V451, DEBUG, SYNC", "V451, RELEASE, NAMED",
            "V480, DEBUG, LAMBDA_ONLY", "V480, RELEASE, SYNC"
    })
    void buildsLoadableSideModules(GodotVersion version, COptimizationLevel level, Scenario scenario) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        var node = TinyCcCliTestSupport.findOnPath(TargetPlatform.getNativePlatform().isWindows() ? "node.exe" : "node");
        assumeTrue(node != null, "Node.js is required to validate the WebAssembly module");
        var builder = new CProjectBuilder(new JustClangCompiler(), Map.of());
        // A fresh prepare would change compiled_at in the generated translation unit.
        var codegen = prepare(new CProjectInfo("web_fixture", version, directory, level,
                TargetPlatform.WEB_WASM32, CCompilerKind.JUSTCLANG, false), scenario);
        for (var strip : List.of(false, true)) {
            var budget = strip && scenario == Scenario.LAMBDA_ONLY
                    ? new WebCoroutineBudget(320, 24) : WebCoroutineBudget.DEFAULT;
            var info = new CProjectInfo("web_fixture", version, directory, level, TargetPlatform.WEB_WASM32,
                    CCompilerKind.JUSTCLANG, strip, budget);
            var result = builder.buildProject(info, codegen);
            assertTrue(result.success(), result::buildLog);
            if (strip) {
                var count = captureInputs(info, codegen).sources().size();
                var expected = scenario == Scenario.LAMBDA_ONLY
                        ? "0 hits, " + count + " misses" : count + " hits, 0 misses";
                assertTrue(result.buildLog().contains(": " + expected), result::buildLog);
            }
            var artifact = result.artifacts().getFirst();
            assertEquals("web_fixture_" + level.name().toLowerCase() + "_wasm32.wasm", artifact.getFileName().toString());
            var check = RuntimeProbeToolchain.runProcess(List.of(node.toString(), "-e", """
                    const assert = require('node:assert/strict');
                    const m = new WebAssembly.Module(require('node:fs').readFileSync(process.argv[1]));
                    assert.equal(WebAssembly.Module.customSections(m, 'dylink.0').length, 1);
                    const imports = WebAssembly.Module.imports(m);
                    assert.ok(imports.some(i => i.module === 'env' && i.name === 'memory' && i.kind === 'memory'));
                    assert.ok(imports.every(i => i.module !== 'asyncify' && !/^(gdcc_|godot_|mco_)/.test(i.name)));
                    const exports = WebAssembly.Module.exports(m).filter(e => e.kind === 'function').map(e => e.name);
                    assert.ok(exports.includes('gdextension_entry'));
                    const controls = exports.filter(e => e.startsWith('asyncify_'));
                    assert.equal(controls.length, process.argv[2] === 'SYNC' ? 0 : 5);
                    if (process.argv[2] === 'SYNC') {
                        assert.equal(WebAssembly.Module.customSections(m, 'name').length, process.argv[3] === 'true' ? 0 : 1);
                    }
                    """, artifact.toString(), scenario.name(), strip.toString()), Duration.ofSeconds(15), directory);
            assertEquals(0, check.exitCode(), check::diagnostic);
        }
    }

    @ParameterizedTest
    @CsvSource({"gdcc_coroutine.c, gdcc_coro_", "minicoro.c, mco_", "godot_binding.c, godot_"})
    void omittingRuntimeCodeFailsTheLink(String omittedFile, String symbolPrefix) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        var inputs = build(TargetPlatform.WEB_WASM32, Scenario.NAMED);
        var missingRuntime = inputs.sources().stream().filter(path -> !path.endsWith(omittedFile)).toList();
        var result = new JustClangCompiler().compile(directory, inputs.includes(), missingRuntime, "broken",
                COptimizationLevel.DEBUG, TargetPlatform.WEB_WASM32, false, true, WebCoroutineBudget.DEFAULT);
        assertFalse(result.success());
        assertTrue(result.buildLog().contains("link failed"), result::buildLog);
        assertTrue(result.buildLog().contains("undefined symbol: " + symbolPrefix), result::buildLog);
        assertFalse(Files.exists(directory.resolve("broken.wasm")));
    }

    @Test
    void directOnlyEntryReleasesCapturesObjectsAndStaticsInGodot() throws Exception {
        var run = runInGodot(Scenario.SYNC, """
                if not obj.call("utility").is_valid():
                    return
                obj.call("hold", Tracker.new("field"), Tracker.new("static"))
                obj.call("arm", Tracker.new("capture"))
                print("probe:armed")
                obj.emit_signal("ping", 42)
                obj.emit_signal("ping", 99)
                """);
        assertProbeEvents(run, List.of("probe:armed", "probe:call:42", "probe:free:capture:true", "probe:destroy",
                "probe:free:field:true", "probe:unload", "probe:free:static:true", "probe:registered:false"));
    }

    @Test
    void signalResumesOnceAndEmitterDestructionCancelsWithoutResuming() throws Exception {
        // free_instance releases parameters even if cancellation is broken. The factory leaves
        // the tracker owned by a stack local that can only be released by unwinding the body.
        var run = runInGodot(Scenario.NAMED, """
                var emitter = ClassDB.instantiate("RuntimeWebFixture")
                obj.call("wait_for_ping", emitter.ping, func(): return Tracker.new("completed"))
                print("probe:waiting")
                emitter.emit_signal("ping", 42)
                emitter.emit_signal("ping", 99)
                print("probe:emitted")
                obj.call("wait_for_ping", emitter.ping, func(): return Tracker.new("cancelled"))
                print("probe:cancelling")
                emitter.free()
                print("probe:emitter-gone")
                """);
        assertProbeEvents(run, List.of("probe:waiting", "probe:resumed", "probe:call:42", "probe:free:completed:true",
                "probe:emitted", "probe:cancelling", "probe:free:cancelled:true", "probe:emitter-gone",
                "probe:destroy", "probe:unload", "probe:registered:false"));
    }

    private static void assertProbeEvents(RuntimeProbeToolchain.ProbeRun run, List<String> expected) {
        var events = run.outputLines().stream().filter(line -> line.startsWith("probe:")).toList();
        assertAll(
                () -> assertEquals(expected, events, run::diagnostic),
                () -> assertFalse(run.output().contains("ERROR:"), run::diagnostic)
        );
    }

    private RuntimeProbeToolchain.ProbeRun runInGodot(Scenario scenario, String steps)
            throws IOException, InterruptedException {
        var godot = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        var host = TargetPlatform.getNativePlatform();
        var target = host.justClangTarget();
        assumeTrue(godot != null && target != null, "Requires GODOT_BIN and a native JustClang target");

        // Run the Web-generated entry with its direct-only Callable path on a native engine.
        // This exercises actual Godot ownership, not a mock of custom Callable reference counts.
        var inputs = build(TargetPlatform.WEB_WASM32, scenario);
        var objects = compile(inputs, target);
        var library = directory.resolve(host.sharedLibraryFileName("probe"));
        var link = new LinkRequest(target, OutputKind.SHARED_LIBRARY, library, objects);
        var linked = SESSION.invoke(engine -> engine.link(link));
        assertTrue(linked.succeeded() && linked.canRunAgain(), linked::diagnostics);
        Files.writeString(directory.resolve("project.godot"), "config_version=5\n");
        Files.writeString(directory.resolve("probe.gdextension"), GdextensionMetadataFile.render(
                "res://" + library.getFileName(), COptimizationLevel.DEBUG, host, TARGET));
        Files.writeString(directory.resolve("driver.gd"), """
                extends SceneTree
                
                class Tracker extends RefCounted:
                    var label: String
                    func _init(name: String):
                        label = name
                    func record(value: int):
                        print("probe:call:", value)
                    func _notification(what: int):
                        if what == NOTIFICATION_PREDELETE:
                            print("probe:free:", label, ":", ClassDB.class_exists("RuntimeWebFixture"))
                
                func _initialize():
                    var path = "res://probe.gdextension"
                    if GDExtensionManager.load_extension(path) != GDExtensionManager.LOAD_STATUS_OK:
                        return
                    var obj = ClassDB.instantiate("RuntimeWebFixture")
                %s
                    print("probe:destroy")
                    obj.free()
                    print("probe:unload")
                    if GDExtensionManager.unload_extension(path) != GDExtensionManager.LOAD_STATUS_OK:
                        return
                    print("probe:registered:", ClassDB.class_exists("RuntimeWebFixture"))
                    quit()
                """.formatted(steps.indent(4)));
        var run = RuntimeProbeToolchain.runGodot(
                List.of(godot.toString(), "--headless", "--quit", "--script", "driver.gd"), Duration.ofSeconds(30), directory);
        assertEquals(0, run.exitCode(), run::diagnostic);
        return run;
    }

    private record Inputs(List<Path> includes, List<Path> sources) {
        List<String> names() {
            return sources.stream().map(path -> path.getFileName().toString()).toList();
        }
    }

    private Inputs build(TargetPlatform target, Scenario scenario) throws IOException {
        var info = new CProjectInfo("web_fixture", TARGET, directory, COptimizationLevel.DEBUG, target);
        return captureInputs(info, prepare(info, scenario));
    }

    private static Inputs captureInputs(CProjectInfo info, CCodegen codegen) throws IOException {
        var inputs = new ArrayList<Inputs>();
        var builder = new CProjectBuilder((_, includes, sources, _, _, _) -> {
            inputs.add(new Inputs(includes, sources));
            return new CCompileResult(true, "", List.of());
        }, Map.of());
        assertTrue(builder.buildProject(info, codegen).success());
        return inputs.getFirst();
    }

    private CCodegen prepare(CProjectInfo info, Scenario scenario) throws IOException {
        var diagnostics = new DiagnosticManager();
        var source = new GdScriptParserService().parseUnit(directory.resolve("web_fixture.gd"),
                FIXTURE + scenario.functions, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        var module = new FrontendModule("web_fixture", List.of(source), Map.of("WebFixture", "RuntimeWebFixture"));
        var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(info.godotVersion()));
        var lowered = new FrontendLoweringPassManager().lower(module, registry, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        assertNotNull(lowered);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(info, registry), lowered);
        return codegen;
    }

    private List<Path> compile(Inputs inputs, Target target) throws IOException, InterruptedException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        SESSION.prepare();
        var flags = new ArrayList<>(List.of("-std=c23", "-O0", "-Wno-macro-redefined", "-Wno-pointer-sign"));
        if (target.family() != Target.Family.WINDOWS) {
            flags.add("-fPIC");
        }
        if (target != Target.WASM32_EMSCRIPTEN) {
            flags.add("-DGDCC_NO_HRX=1");
        } else {
            flags.addAll(WebCoroutineBudget.DEFAULT.compileFlags());
        }
        inputs.includes().forEach(include -> flags.add("-I" + include));
        var objects = new ArrayList<Path>();
        for (var source : inputs.sources()) {
            var object = directory.resolve(source.getFileName() + ".o");
            var request = new CompileRequest(target, source, object, flags);
            var result = SESSION.invoke(engine -> engine.emit(request, false));
            assertTrue(result.succeeded() && result.canRunAgain(), result::diagnostics);
            objects.add(object);
        }
        return objects;
    }
}
