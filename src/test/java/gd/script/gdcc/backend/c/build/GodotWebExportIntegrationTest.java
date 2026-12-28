package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GodotWebExportIntegrationTest {
    @TempDir(factory = WebExportProject.Workspace.class)
    Path workspace;
    private WebExportProject game;
    private Path browser;
    private String engine;

    @BeforeEach
    void prepare() throws Exception {
        var target = GodotVersion.find(System.getenv().getOrDefault("GDCC_TEST_GODOT_TARGET", "4.5.1"));
        assertNotNull(target, "Invalid GDCC_TEST_GODOT_TARGET");
        var version = switch (target) {
            case V451 -> "4.5.2";
            case V480 -> "4.8";
        };
        engine = target == GodotVersion.V451 ? version : "4.8.0";
        var editor = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        var path = System.getenv("GDCC_WEB_BROWSER");
        browser = path == null ? null : Path.of(path).toAbsolutePath();
        requireAvailable(editor != null && Files.isExecutable(editor), "GODOT_BIN");
        requireAvailable(browser != null && Files.isRegularFile(browser) && Files.isExecutable(browser), "GDCC_WEB_BROWSER");
        requireAvailable(JustClangCompiler.isAvailable(), "JustClang");
        var templates = Path.of("tmp/wasm-templates", version + ".stable").toAbsolutePath();
        for (var name : List.of("web_dlink_nothreads_debug.zip", "web_dlink_nothreads_release.zip",
                "web_nothreads_debug.zip", "web_dlink_debug.zip")) {
            requireAvailable(Files.isRegularFile(templates.resolve(name)), templates.resolve(name).toString());
        }
        game = new WebExportProject(workspace, editor, templates, target);
        var banner = game.godot("--version");
        assertTrue(banner.startsWith(version + ".stable."), banner);
    }

    private static void requireAvailable(boolean present, String prerequisite) {
        if ("1".equals(System.getenv("GDCC_REQUIRE_WEB_TESTS"))) {
            assertTrue(present, prerequisite);
        } else {
            assumeTrue(present, prerequisite);
        }
    }

    @Test
    void removesAsyncifyAfterLastAwait() throws Exception {
        var file = game.project.resolve("one.gd3");
        Files.writeString(file, """
                class_name Once
                extends Node
                func wait_frame() -> void:
                    await get_tree().process_frame
                """);
        game.prepare("godot.demo");
        game.compile("--target", "web-wasm32", "--opt", "debug");
        var prefix = "gdcc_godot.demo_web_debug_wasm32-";
        WasmSideModule.check(Files.readAllBytes(library(game.project.resolve("bin"), prefix)), true);
        Files.delete(file);
        for (var mode : List.of("debug", "release")) {
            compile(mode);
            var page = game.export(mode, true, false);
            var extension = library(page.getParent(), "gdcc_godot.demo_web_" + mode + "_wasm32-");
            WasmSideModule.check(Files.readAllBytes(extension), false);
            var result = load(page, "");
            result.checkSuccess(extension.getFileName().toString(), engine, mode);
            assertTrue(result.lines().contains("GDCC_ASYNCIFY 0"), result::toString);
            removeExport(page);
        }
    }

    @Test
    void runsCompiledCoroutines() throws Exception {
        for (var fixture : List.of("coroutine/await_signal_args", "coroutine/await_dynamic_signal", "coroutine/await_loop",
                "coroutine/await_recursive", "coroutine/await_engine_signal", "lambda/lambda_await_nested",
                "lambda/lambda_await_signal_connect_callback", "lambda/lambda_await_awaited_by_named",
                "runtime/virtual/onready_coroutine_entry_init", "coroutine/await_emitter_release")) {
            game.addFixture(fixture);
        }
        WebCoroutineCases.addStress(game);
        game.prepare("Jam#2");
        assertAll(() -> exercise("debug", true), () -> exercise("release", true));
    }

    @Test
    void preserves256LocalsAcrossAwait() throws Exception {
        WebCoroutineCases.addLocals(game, 256);
        game.prepare("Jam#2");
        assertAll(() -> exercise("debug", false), () -> exercise("release", false));
    }

    @Test
    void reportsAsyncifyExhaustionInTheEngine() throws Exception {
        // ThinLTO keeps the int64 locals in Wasm. Exceed 1 KiB by only a few bytes inside
        // the 16-byte guard. Recalibrate the local count if a compiler or engine update changes usage.
        WebCoroutineCases.addLocals(game, 113);
        game.prepare("Live");
        compile("debug");
        compile("release");
        var normal = game.export("release", true, false);
        var library = library(normal.getParent(), "Live_web_release_wasm32-");
        load(normal, "").checkSuccess(library.getFileName().toString(), engine, "release");
        var used = measure(normal, library.getFileName().toString(), "release").get("locals_113");
        assertTrue(used > 1024 && used <= 1040, "Expected a shallow crossing of the guard: " + used);
        removeExport(normal);
        game.compile("--target", "web-wasm32", "--opt", "release", "--web-coro-asyncify-kib", "1");
        var page = game.export("release", true, false);
        for (var attempt = 0; attempt < 2; attempt++) {
            var failed = load(page, "");
            assertTrue(failed.lines().contains("GDCC_BEGIN locals_113"), failed::toString);
            checkExhaustion(failed, WebCoroutineBudget.ASYNCIFY_SETTING, 1);
        }
        removeExport(page);
    }

    private void exercise(String mode, boolean negatives) throws Exception {
        compile(mode);
        var page = game.export(mode, true, false);
        var extension = library(page.getParent(), "Jam_2_web_" + mode + "_wasm32-");
        var name = extension.getFileName().toString();
        WasmSideModule.check(Files.readAllBytes(extension), true);
        var result = load(page, "");
        result.checkSuccess(name, engine, mode);
        assertTrue(result.lines().contains("GDCC_ASYNCIFY 5"), result::toString);
        var samples = measure(page, name, mode);
        if (!negatives) {
            removeExport(page);
            return;
        }
        if (mode.equals("release")) {
            assertTrue(samples.get("locals_128") >= samples.get("locals_8") + 120 * Long.BYTES, samples::toString);
        }
        for (var fault : List.of("stack", "buffer")) {
            var failed = load(page, probe().replace("__FAULT__", fault));
            if (fault.equals("stack")) {
                checkExhaustion(failed, WebCoroutineBudget.STACK_SETTING, 256);
            } else {
                checkExhaustion(failed, WebCoroutineBudget.ASYNCIFY_SETTING, 16);
            }
        }
        Files.delete(extension);
        var missing = load(page, "");
        assertEquals(1, missing.errors().size(), missing::toString);
        assertTrue(missing.errors().getFirst().matches("404 http://127\\.0\\.0\\.1:\\d+/" + Pattern.quote(name)),
                missing::toString);
        assertThrows(AssertionError.class, () -> missing.checkSuccess(name, engine, mode));
        removeExport(page);
        if (mode.equals("debug")) {
            checkWrongPreset(false, false, name);
            checkWrongPreset(true, true, name);
        }
    }

    private void checkExhaustion(WebExportBrowser.Run failed, String setting, int kib) {
        assertTrue(failed.lines().contains("GDCC_ENGINE " + engine), failed::toString);
        var region = setting.equals(WebCoroutineBudget.STACK_SETTING) ? "C stack" : "Asyncify buffer";
        assertEquals(List.of("ERROR: Web coroutine " + region + " exhausted (" + kib + " KiB); increase "
                + setting + " and rebuild"), failed.errors(), failed::toString);
        assertFalse(failed.lines().contains("GDCC_WEB_PASS"));
    }

    private static String probe() throws IOException {
        return WebExportProject.resource("web/watermark.js") + "\n" + WebExportProject.resource("web/measure.js");
    }

    private Map<String, Integer> measure(Path page, String library, String mode) throws Exception {
        var observed = load(page, probe());
        observed.checkSuccess(library, engine, mode);
        var samples = observed.lines().stream().filter(l -> l.startsWith("GDCC_BYTES ")).toList();
        var used = new LinkedHashMap<String, Integer>();
        for (var sample : samples) {
            var fields = sample.split(" ");
            var stack = Integer.parseInt(fields[2]);
            var buffer = Integer.parseInt(fields[3]);
            var exits = Integer.parseInt(fields[4]);
            assertTrue(stack > 0 && stack <= 192 * 1024, sample);
            assertTrue(buffer > 0 && buffer <= 12 * 1024, sample);
            assertTrue(exits >= 2, sample);
            assertNull(used.put(fields[1], buffer), sample);
        }
        assertEquals(game.caseNames(), List.copyOf(used.keySet()), observed::toString);
        return used;
    }

    private void checkWrongPreset(boolean extensions, boolean threads, String library) throws Exception {
        var page = game.export("debug", extensions, threads);
        assertFalse(Files.exists(page.resolveSibling(library)));
        var result = load(page, "");
        assertFalse(result.requests().contains("/" + library), result::toString);
        assertTrue(result.lines().contains("GDCC_ENGINE " + engine), result::toString);
        assertTrue(result.lines().contains("GDCC_MODE debug"), result::toString);
        assertTrue(result.lines().contains("GDCC_NO_LIBRARY"), result::toString);
        // Godot reports source locations as separate console errors; line numbers vary by engine.
        var messages = result.errors().stream()
                .filter(line -> !line.matches(" +at: \\w+ \\(core/extension/\\w+\\.cpp:\\d+\\)"))
                .toList();
        assertEquals(List.of(
                "ERROR: No GDExtension library found for current OS and architecture (web.wasm32) "
                        + "in configuration file: res://bin/gdcc.gdextension",
                "ERROR: GDExtension dynamic library not found: 'res://bin/gdcc.gdextension'.",
                "ERROR: Error loading extension: 'res://bin/gdcc.gdextension'."
        ), messages, result::toString);
        removeExport(page);
    }

    private void compile(String mode) throws Exception {
        game.compile("--target", "web-wasm32", "--opt", mode);
        if (mode.equals("debug")) {
            // First discovery queues documentation generation. Immediate shutdown during --import
            // can unload the extension before that work runs (godotengine/godot#111048).
            game.godot("--editor", "--quit-after", "180");
            var log = game.godot("--import");
            assertTrue(Files.readString(game.project.resolve(".godot/extension_list.cfg"))
                    .contains("res://bin/gdcc.gdextension"), log);
        }
    }

    private WebExportBrowser.Run load(Path page, String probe) throws Exception {
        var profile = Files.createTempDirectory(workspace, "profile-");
        var result = new WebExportBrowser().load(browser, profile, page, probe);
        System.out.println(engine + " " + page.getFileName() + ": " + result);
        return result;
    }

    private static Path library(Path directory, String prefix) throws IOException {
        try (var files = Files.list(directory)) {
            var pattern = Pattern.compile(Pattern.quote(prefix) + "[0-9a-f]{16}\\.wasm");
            var found = files.filter(f -> pattern.matcher(f.getFileName().toString()).matches()).toList();
            assertEquals(1, found.size(), prefix);
            return found.getFirst();
        }
    }

    private static void removeExport(Path page) throws IOException {
        try (var files = Files.walk(page.getParent())) {
            for (var file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }
}
