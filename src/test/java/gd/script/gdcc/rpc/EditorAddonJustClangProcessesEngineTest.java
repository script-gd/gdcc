package gd.script.gdcc.rpc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.EngineTest;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Tag("editor_addon")
@EngineTest
class EditorAddonJustClangProcessesEngineTest {
    @Test
    void settingsGrowLivePoolAndWarnUntilRestart(@TempDir Path tempDir) throws Exception {
        var godot = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        assumeTrue(godot != null && EditorAddonProjectInstaller.supportsNativeTests());
        var target = GdScriptUnitTestCompileRunner.requireTestTarget();
        var platform = TargetPlatform.getNativePlatform();
        var compiled = EditorAddonProjectInstaller.compileClientLibrary(tempDir.resolve("build"), platform, target);
        assertTrue(compiled.success(), compiled::buildLog);
        var project = tempDir.resolve("project");
        EditorAddonProjectInstaller.copyProject(Path.of("src/editor_addon/addons/gdcc"), project.resolve("addons/gdcc"));
        EditorAddonProjectInstaller.installExtension(project, EditorAddonProjectInstaller.EXTENSION_SUB_DIR,
                compiled.artifacts(), EditorAddonProjectInstaller.EXTENSION_FILE_NAME,
                COptimizationLevel.DEBUG, platform, true, target);
        var driver = Files.createDirectories(project.resolve("addons/process_test"));
        Files.writeString(driver.resolve("plugin.cfg"), """
                [plugin]
                name="JustClang process test"
                description="Editor configuration checks"
                author="GDCC"
                version="1.0"
                script="plugin.gd"
                """);
        Files.writeString(driver.resolve("plugin.gd"), DRIVER);
        Files.writeString(project.resolve("project.godot"), """
                config_version=5
                [application]
                config/name="JustClang test"
                [editor_plugins]
                enabled=PackedStringArray("res://addons/process_test/plugin.cfg", "res://addons/gdcc/plugin.cfg")
                [gdcc]
                compilation_server/just_clang_processes="2"
                """);
        Files.writeString(project.resolve("probe.gd3"), "class_name ProcessProbe\nextends RefCounted\n");
        for (var round : List.of("lost", "live", "restart", "inherit")) {
            var directory = Files.createDirectory(tempDir.resolve(round));
            RpcPackagedServer.run(directory, builder -> {
                builder.environment().put("GDCC_JUSTCLANG_PROCESSES", round.equals("lost") ? "1" : "8");
                if (round.equals("inherit")) {
                    builder.command().addAll(List.of("--justclang-processes", "4"));
                }
            }, (rpc, _, _) -> {
                if (round.equals("live") || round.equals("lost")) {
                    runWithDelayedReply(godot, project, directory, rpc, round);
                } else {
                    runEditor(godot, project, directory, rpc.port(), round);
                }
                assertEquals(round.equals("lost") ? 5 : 4,
                        rpc.callForResult("server.configureJustClangProcesses", null).getAsInt());
            });
        }
    }

    /// Hold only the response: the real server already accepted the increase when the editor changes back.
    private static void runWithDelayedReply(Path godot, Path project, Path directory, RpcHttpTestClient rpc,
                                            String round) throws Exception {
        var loseReplies = round.equals("lost");
        var applied = new Semaphore(0);
        var release = new Semaphore(0);
        var queries = new AtomicInteger();
        var starts = new AtomicInteger();
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            proxy.setExecutor(executor);
            proxy.createContext("/rpc", exchange -> {
                try (exchange) {
                    var request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)).getAsJsonObject();
                    var method = request.get("method").getAsString();
                    var params = request.getAsJsonObject("params");
                    var reply = new JsonObject();
                    switch (method) {
                        case "test.waitForUpdate" -> reply.addProperty("result", applied.tryAcquire(10, TimeUnit.SECONDS));
                        case "test.release" -> {
                            reply.addProperty("result", starts.get());
                            release.release();
                        }
                        case "compile.start" -> {
                            // Count admissions without loading a new extension and reloading the test driver.
                            starts.incrementAndGet();
                            reply.add("error", RpcHttpTestClient.params("code", -32603, "message", "test build observed"));
                        }
                        default -> {
                            synchronized (rpc) {
                                reply = rpc.call(method, params);
                            }
                            if (method.equals("server.configureJustClangProcesses")) {
                                var update = params.has("maxProcesses");
                                // The first query verifies startup. Drop both increases and the second recovery reply.
                                var delay = update ? params.get("maxProcesses").getAsInt() >= 4
                                        : loseReplies && queries.incrementAndGet() > 1;
                                if (delay) {
                                    applied.release();
                                    if (!release.tryAcquire(15, TimeUnit.SECONDS) || loseReplies && (update || queries.get() == 3)) {
                                        return;
                                    }
                                }
                            }
                        }
                    }
                    reply.addProperty("jsonrpc", "2.0");
                    reply.add("id", request.get("id"));
                    var bytes = reply.toString().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            proxy.start();
            try {
                runEditor(godot, project, directory, proxy.getAddress().getPort(), round);
                if (loseReplies) {
                    assertEquals(3, queries.get(), "Startup probe and one recovery query per lost increase");
                }
                assertEquals(1, starts.get(), "Only the positive control after confirmation may reach compile.start");
            } finally {
                release.release();
                proxy.stop(0);
            }
        }
    }

    private static void runEditor(Path godot, Path project, Path directory, int port, String round) throws Exception {
        int lsp;
        try (var socket = new ServerSocket(0)) {
            lsp = socket.getLocalPort();
        }
        var builder = new ProcessBuilder(godot.toString(), "--headless", "--editor", "--path", project.toString(),
                "--lsp-port", Integer.toString(lsp), "--quit-after", "5000");
        var home = Files.createDirectory(directory.resolve("editor-home"));
        for (var key : List.of("APPDATA", "LOCALAPPDATA", "HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME")) {
            builder.environment().put(key, home.toString());
        }
        builder.environment().put("GDCC_PROCESS_TEST_PORT", Integer.toString(port));
        builder.environment().put("GDCC_PROCESS_TEST_LSP", Integer.toString(lsp));
        builder.environment().put("GDCC_PROCESS_TEST_ROUND", round);
        var log = directory.resolve("editor.log");
        var editor = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(editor.waitFor(90, TimeUnit.SECONDS), "Editor timed out");
        } finally {
            if (editor.isAlive()) {
                editor.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
        var output = Files.readString(log);
        assertEquals(0, editor.exitValue(), output);
        assertFalse(output.contains("SCRIPT ERROR"), output);
        assertTrue(output.contains("JUSTCLANG_EDITOR_OK: " + round), output);
    }

    private static final String DRIVER = """
            @tool
            extends EditorPlugin

            const KEY := "gdcc/compilation_server/just_clang_processes"
            var manager: Node
            var probe: GdccRpcClient
            var notices: Array[String] = []

            func _enter_tree() -> void:
                EditorInterface.get_editor_settings().set_setting("network/language_server/remote_port", int(OS.get_environment("GDCC_PROCESS_TEST_LSP")))
                ProjectSettings.set_setting("gdcc/compilation_server/port", int(OS.get_environment("GDCC_PROCESS_TEST_PORT")))
                if OS.get_environment("GDCC_PROCESS_TEST_ROUND") == "lost":
                    ProjectSettings.set_setting(KEY, "1")
                _run.call_deferred()

            func _run() -> void:
                for sibling in get_parent().get_children():
                    if sibling is EditorPlugin and sibling.get_script() != null and sibling.get_script().resource_path.ends_with("/gdcc/plugin.gd"):
                        manager = sibling._project_manager
                var round := OS.get_environment("GDCC_PROCESS_TEST_ROUND")
                probe = GdccRpcClient.new()
                probe.port = int(OS.get_environment("GDCC_PROCESS_TEST_PORT"))
                add_child(probe)
                manager.just_clang_restart_required.connect(func(message: String): notices.append(message))
                var initial: int = {"lost": 1, "live": 2, "restart": 3, "inherit": 4}[round]
                if ProjectSettings.get_setting(KEY) != str(initial) or not await _ready_at(initial) or not notices.is_empty():
                    return _fail("initial")
                if round == "lost":
                    for value in ["4", "5"]:
                        ProjectSettings.set_setting(KEY, value)
                        if not await _call("test.waitForUpdate"):
                            return _fail("increase not applied")
                        ProjectSettings.set_setting(KEY, "")
                        if await _call("test.release") != 0 or not await _call("test.waitForUpdate"):
                            return _fail("missing recovery query")
                        await manager.build_project()
                        if await _call("test.release") != 0 or not await _check_notice("", value == "5"):
                            return _fail("lost reply " + value)
                    await manager.build_project()
                    ProjectSettings.set_setting(KEY, "2")
                    if ProjectSettings.save() != OK:
                        return _fail("save for next launch")
                elif round == "live":
                    ProjectSettings.set_setting(KEY, "4")
                    if not await _call("test.waitForUpdate") or await _call("server.configureJustClangProcesses") != 4:
                        return _fail("update not applied")
                    for value in ["", "2"]:
                        ProjectSettings.set_setting(KEY, value)
                        await manager.build_project()
                    var premature: Variant = await _call("test.release")
                    if premature != 0:
                        return _fail("compile.start before confirmation: " + str(premature))
                    if not await _check_notice("2") or not await _ready_at(4):
                        return _fail("latest requested limit")
                    for invalid in ["0", "-2", "1.5", "bad", "2147483648"]:
                        ProjectSettings.set_setting(KEY, invalid)
                        var deadline := Time.get_ticks_msec() + 6000
                        while not manager.build_warning().contains("2147483647") and Time.get_ticks_msec() < deadline:
                            await get_tree().process_frame
                        if not manager.build_warning().contains("2147483647"):
                            return _fail("invalid " + invalid)
                    if await _call("server.configureJustClangProcesses") != 4:
                        return _fail("invalid limit not rejected")
                    for value in ["00000000001", "+00000000002", "1", "", "3"]:
                        ProjectSettings.set_setting(KEY, value)
                        if ProjectSettings.save() != OK or not await _check_notice(value):
                            return _fail("decrease " + value)
                    if not await _ready_at(4):
                        return _fail("effective limit")
                    await manager.build_project()
                elif round == "restart":
                    ProjectSettings.set_setting(KEY, "4")
                    if ProjectSettings.save() != OK or not await _ready_at(4) or not notices.is_empty():
                        return _fail("increase")
                else:
                    ProjectSettings.set_setting(KEY, "")
                    if not await _check_notice("") or not await _ready_at(4):
                        return _fail("matching server default")
                print("JUSTCLANG_EDITOR_OK: ", round)
                get_tree().quit()

            func _check_notice(value: String, uncertain: bool = false) -> bool:
                var deadline := Time.get_ticks_msec() + 6000
                while notices.is_empty() and Time.get_ticks_msec() < deadline:
                    await get_tree().process_frame
                if notices.size() != 1 or not notices[0].contains("GDCC"):
                    return false
                if uncertain:
                    if not notices[0].contains("may have changed") and not notices[0].contains("可能已改变"):
                        return false
                elif not notices[0].contains("4"):
                    return false
                elif value == "":
                    if not notices[0].contains("If") and not notices[0].contains("若"):
                        return false
                elif not notices[0].contains(str(value.to_int())):
                    return false
                for child in get_tree().root.find_children("*", "AcceptDialog", true, false):
                    if child.visible and child.dialog_text == notices[0]:
                        child.hide()
                        notices.clear()
                        return true
                return false

            func _call(method: String) -> Variant:
                var reply: Dictionary = await probe.call_rpc(method, {}).completed
                return reply.get("result")

            func _ready_at(expected: int) -> bool:
                var deadline := Time.get_ticks_msec() + 20000
                while Time.get_ticks_msec() < deadline:
                    if manager.can_start_action() and manager.build_warning() == "":
                        return await _call("server.configureJustClangProcesses") == expected
                    await get_tree().process_frame
                return false

            func _fail(step: String) -> void:
                print("JUSTCLANG_EDITOR_FAILED: ", step, " ", notices, " ", manager.build_warning())
                get_tree().quit(1)
            """;
}
