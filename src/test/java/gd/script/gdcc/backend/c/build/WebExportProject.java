package gd.script.gdcc.backend.c.build;

import com.google.gson.Gson;
import gd.script.gdcc.cli.GdccCommand;
import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDirFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

final class WebExportProject {
    static final class Workspace implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context)
                throws IOException {
            return Files.createTempDirectory(Files.createDirectories(Path.of("tmp").toAbsolutePath()), "wasm-export-");
        }
    }

    private final Path editor;
    private final Path templates;
    private final GodotVersion target;
    private final Path home;
    private final Map<String, String> cases = new LinkedHashMap<>();
    final Path project;

    WebExportProject(Path root, Path editor, Path templates, GodotVersion target) throws IOException {
        this.editor = editor;
        this.templates = templates;
        this.target = target;
        home = Files.createDirectory(root.resolve("home"));
        project = Files.createDirectory(root.resolve("project"));
    }

    static String resource(String path) throws IOException {
        try (var stream = WebExportProject.class.getResourceAsStream("/" + path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    void addFixture(String path) throws IOException {
        var name = path.substring(path.lastIndexOf('/') + 1);
        var code = resource("unit_test/script/" + path + ".gd");
        var check = resource("unit_test/validation/" + path + ".gd")
                .replace("__UNIT_TEST_TARGET_NODE_NAME__", "Target")
                .replace("__UNIT_TEST_PASS_MARKER__", "GDCC_CASE " + name);
        addCase(name, code, check);
    }

    void addCase(String name, String code, String check) throws IOException {
        var declaration = Pattern.compile("(?m)^class_name (\\w+)").matcher(code);
        assertTrue(declaration.find(), name);
        cases.put(name, declaration.group(1));
        Files.writeString(project.resolve(name + ".gd3"), code);
        Files.writeString(project.resolve(name + ".gd"), check.stripTrailing() + "\n    set_meta(\"passed\", true)\n");
    }

    List<String> caseNames() {
        return List.copyOf(cases.keySet());
    }

    void prepare(String name) throws Exception {
        Files.writeString(project.resolve("project.godot"), """
                config_version=5

                [application]
                config/name="%s"
                run/main_scene="res://main.tscn"

                [display]
                window/size/viewport_width=800
                window/size/viewport_height=460

                [rendering]
                renderer/rendering_method="gl_compatibility"
                """.formatted(name));
        Files.writeString(project.resolve("main.tscn"), """
                [gd_scene load_steps=2 format=3]
                [ext_resource type="Script" path="res://driver.gd" id="1"]
                [node name="Results" type="Label"]
                offset_right = 800.0
                offset_bottom = 460.0
                horizontal_alignment = 1
                vertical_alignment = 1
                theme_override_font_sizes/font_size = 24
                script = ExtResource("1")
                """);
        Files.writeString(project.resolve("driver.gd"), resource("web/driver.gd").replace("__CASES__", new Gson().toJson(cases)));
        Files.writeString(project.resolve("web_check.gd3"), resource("web/web_check.gd3"));
        compile("--backend", "justclang");
    }

    void compile(String... options) {
        var args = new ArrayList<>(List.of("--gde", target.version));
        args.addAll(List.of(options));
        args.add(project.resolve("project.godot").toString());
        // The static CLI wrapper also toggles the JVM-wide console format.
        assertEquals(0, new GdccCommand().commandLine().execute(args.toArray(String[]::new)), args::toString);
    }

    String godot(String... options) throws Exception {
        var args = new ArrayList<>(List.of(editor.toString(), "--headless", "--path", project.toString()));
        args.addAll(List.of("--lsp-port", Integer.toString(GodotProjectFixture.editorPort())));
        args.addAll(List.of(options));
        var log = home.resolve("editor.log");
        var builder = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile());
        GodotProjectFixture.isolateUser(builder, home);
        var env = builder.environment();
        env.put("XDG_DATA_HOME", home.resolve("data").toString());
        env.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        env.put("XDG_CACHE_HOME", home.resolve("cache").toString());
        env.put("APPDATA", home.resolve("appdata").toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), () -> "Godot timed out: " + args);
            var result = Files.readString(log);
            assertEquals(0, process.exitValue(), result);
            // Godot can write the HTML and exit successfully despite an invalid export preset.
            assertFalse(result.contains("ERROR:"), result);
            assertFalse(result.contains("SCRIPT ERROR"), result);
            return result;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    Path export(String mode, boolean extensions, boolean threads) throws Exception {
        var template = templates.resolve("web" + (extensions ? "_dlink" : "") + (threads ? "" : "_nothreads")
                + "_" + mode + ".zip");
        Files.writeString(project.resolve("export_presets.cfg"), """
                [preset.0]
                name="Web"
                platform="Web"
                runnable=true
                export_filter="all_resources"
                include_filter=""
                exclude_filter=""

                [preset.0.options]
                custom_template/%s="%s"
                variant/extensions_support=%s
                variant/thread_support=%s
                """.formatted(mode, template.toString().replace('\\', '/'), extensions, threads));
        var out = Files.createTempDirectory(project.getParent(), "web-");
        var html = out.resolve(mode.equals("debug") ? "index.html" : "release.html");
        var log = godot("--export-" + mode, "Web", html.toString());
        assertTrue(Files.isRegularFile(html), log);
        return html;
    }
}
