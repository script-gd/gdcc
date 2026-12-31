package gd.script.gdcc.rpc;

import com.google.gson.JsonParser;
import dev.superice.gdparser.frontend.ast.ClassDeclaration;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.SignalStatement;
import gd.script.gdcc.api.API;
import gd.script.gdcc.api.AnalysisResult;
import gd.script.gdcc.api.AnalyzeOptions;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// The bootstrap engine test exercises the frame pump and completion timing.
@Tag("editor_addon")
class EditorAddonClientAnalysisTest {
    private static final Path CLIENT_SOURCE_PATH = Path.of("src/editor_addon/addons/gdcc/gdcc_rpc_client.gd3");
    private static final Path PLUGIN_MANIFEST_PATH = Path.of("src/editor_addon/addons/gdcc/plugin.cfg");
    private static final Path PLUGIN_SCRIPT_PATH = Path.of("src/editor_addon/addons/gdcc/plugin.gd");

    @Test
    void clientLibraryAnalyzesAndLowersCleanly() throws IOException {
        var api = new API();
        api.createModule("editor-addon", "Editor Addon Client");
        // The API collects `.gd3` virtual paths directly as compile/analyze sources; no
        // extension mapping is needed.
        api.putFile("editor-addon", "/src/gdcc_rpc_client.gd3", clientSource());

        var result = api.analyze("editor-addon", new AnalyzeOptions(true));

        assertEquals(AnalysisResult.Outcome.COMPLETED, result.outcome(), () -> diagnosticsText(result));
        assertFalse(result.hasErrors(), () -> diagnosticsText(result));
        assertEquals(AnalysisResult.LoweringStatus.SUCCEEDED, result.loweringStatus(), () -> diagnosticsText(result));
        assertEquals(List.of("/src/gdcc_rpc_client.gd3"), result.sourcePaths());
    }

    @Test
    void clientDeclaresTypedRequestAndCallbackSignatures() throws IOException {
        var source = clientSource();
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(CLIENT_SOURCE_PATH, source, diagnostics);
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
        var bytes = source.getBytes(StandardCharsets.UTF_8);
        var functions = unit.ast().statements().stream().filter(FunctionDeclaration.class::isInstance)
                .map(FunctionDeclaration.class::cast).toList();
        var callback = functions.stream().filter(fn -> fn.name().equals("_on_request_completed"))
                .findFirst().orElseThrow();
        assertEquals(List.of("result:int", "response_code:int", "headers:PackedStringArray", "body:PackedByteArray"),
                callback.parameters().stream().map(param -> normalizedSource(bytes, param)).toList());
        var request = functions.stream().filter(fn -> fn.name().equals("call_rpc")).findFirst().orElseThrow();
        assertEquals(List.of("method:String", "params:Dictionary={}"),
                request.parameters().stream().map(param -> normalizedSource(bytes, param)).toList());
        var returnType = request.returnType();
        assertNotNull(returnType);
        assertEquals("PendingRequest", normalizedSource(bytes, returnType));
        var pending = unit.ast().statements().stream().filter(ClassDeclaration.class::isInstance)
                .map(ClassDeclaration.class::cast).filter(type -> type.name().equals("PendingRequest"))
                .findFirst().orElseThrow();
        var signal = pending.body().statements().stream().filter(SignalStatement.class::isInstance)
                .map(SignalStatement.class::cast).filter(decl -> decl.name().equals("completed"))
                .findFirst().orElseThrow();
        assertEquals(List.of("response:Dictionary"),
                signal.parameters().stream().map(param -> normalizedSource(bytes, param)).toList());
    }

    private static String normalizedSource(byte[] source, Node node) {
        var range = node.range();
        return new String(source, range.startByte(), range.endByte() - range.startByte(), StandardCharsets.UTF_8)
                .replaceAll("\\s+", "");
    }

    /// Parse-level gate for the interpreted plugin scripts: editor-only APIs (`EditorPlugin`,
    /// `EditorInterface`) are not gdcc compile targets, so the automated check stops at
    /// parsing — analysis would reject the editor API surface by design.
    /// File-level acceptance for the plugin manifest: all five regular fields must be
    /// present with non-empty values inside the `[plugin]` section (section-scoped, so a field
    /// stranded in a comment or another section cannot pass), otherwise the editor's plugin
    /// page may not list or enable the addon.
    @Test
    void pluginManifestDeclaresAllRequiredFields() throws IOException {
        var manifest = Files.readString(PLUGIN_MANIFEST_PATH);
        var section = pluginSection(manifest);
        for (var field : List.of("name", "description", "author", "version")) {
            assertTrue(Pattern.compile("(?m)^" + field + "=\"[^\"]+\"$").matcher(section).find(),
                    () -> "plugin.cfg [plugin] section missing a non-empty field: " + field);
        }
        assertTrue(Pattern.compile("(?m)^script=\"plugin\\.gd\"$").matcher(section).find(),
                "plugin.cfg [plugin] section must point script at plugin.gd");
    }

    @Test
    void chineseCatalogCoversEditorMessagesAndPreservesFormatArguments() throws IOException {
        var addonDir = PLUGIN_SCRIPT_PATH.getParent();
        var catalog = new LinkedHashMap<String, String>();
        var entries = Pattern.compile("(?m)^msgid (\".*\")\\Rmsgstr (\".*\")$")
                .matcher(Files.readString(addonDir.resolve("locale/zh.po")));
        var placeholders = Pattern.compile("%[sd]");
        while (entries.find()) {
            var message = JsonParser.parseString(entries.group(1)).getAsString();
            if (message.isEmpty()) {
                continue;
            }
            var translated = JsonParser.parseString(entries.group(2)).getAsString();
            assertNull(catalog.put(message, translated), "duplicate catalog key: " + message);
            assertFalse(translated.isBlank(), "empty translation: " + message);
            assertFalse(message.codePoints().anyMatch(code -> Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN),
                    "source messages must default to English: " + message);
            assertEquals(placeholders.matcher(message).results().map(MatchResult::group).toList(),
                    placeholders.matcher(translated).results().map(MatchResult::group).toList(),
                    "translation must preserve argument order and types: " + message);
        }
        assertTrue(catalog.size() > 50, "editor catalog missing");
        var visibleMessages = Pattern.compile(
                "(?:\\btr|\\b_log|\\b_log_error|\\.add_item)\\(\\s*(\"(?:[^\"\\\\]|\\\\.)*\")"
                        + "|\\.(?:text|tooltip_text)\\s*=\\s*(\"(?:[^\"\\\\]|\\\\.)*\")"
                        + "|\\b_compiler_warning\\s*=\\s*(\"(?:[^\"\\\\]|\\\\.)*\")"
                        + "|\\b_(?:button|label|inline_label)\\([^,]+,\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");
        var technicalLabels = Set.of("GDCC", "gdcc", "Zig", "GD3", "✔", "»");
        try (var sources = Files.list(addonDir)) {
            for (var path : sources.filter(path -> path.toString().endsWith(".gd") || path.toString().endsWith(".gd3")).toList()) {
                var messages = visibleMessages.matcher(stripComments(Files.readString(path)));
                while (messages.find()) {
                    var literal = messages.group(1) != null ? messages.group(1)
                            : messages.group(2) != null ? messages.group(2)
                              : messages.group(3) != null ? messages.group(3) : messages.group(4);
                    var message = JsonParser.parseString(literal).getAsString();
                    if (!message.isEmpty() && !technicalLabels.contains(message)) {
                        assertTrue(catalog.containsKey(message), () -> path.getFileName() + " missing translation: " + message);
                    }
                }
            }
        }
        for (var message : List.of("Clang (Builtin)", "TinyCC (Builtin)", "Not connected", "Unknown")) {
            assertTrue(catalog.containsKey(message), "missing dynamic display translation: " + message);
        }
    }

    @Test
    void settingsCatalogContainsOnlyAddonPropertyNames() throws IOException {
        var source = Files.readString(PLUGIN_SCRIPT_PATH.resolveSibling("locale/zh_properties.po"));
        var names = new LinkedHashMap<String, String>();
        var entries = Pattern.compile("(?m)^msgid (\".*\")\\Rmsgstr (\".*\")$").matcher(source);
        while (entries.find()) {
            var name = JsonParser.parseString(entries.group(1)).getAsString();
            if (!name.isEmpty()) {
                var translated = JsonParser.parseString(entries.group(2)).getAsString();
                assertNull(names.put(name, translated), "duplicate property translation: " + name);
                assertFalse(translated.isBlank(), "empty property translation: " + name);
            }
        }
        assertEquals(Set.of("Gdcc", "Compilation Server", "Launch Command", "Just Clang Processes", "Build",
                "Godot Version", "Target Platform", "Web Coro Stack Kib", "Web Coro Asyncify Kib",
                "Optimization Level", "Strict Mode", "C Compiler Kind", "Excluded Globs"), names.keySet());
        assertEquals("JustClang 最大进程数", names.get("Just Clang Processes"));
        assertFalse(source.contains("msgctxt"), "native property names use an empty translation context");
        assertFalse(names.containsKey("Host"), "do not override Godot's built-in property translations");
        assertFalse(names.containsKey("Port"), "do not override Godot's built-in property translations");
        assertFalse(names.containsKey("Sync"), "do not override Godot's built-in property translations");
    }

    /// Extracts the `[plugin]` section body (up to the next section header or EOF). The header
    /// must occupy its own line so commented-out or trailing text cannot fake the section.
    private static String pluginSection(String manifest) {
        var normalized = manifest.replace("\r\n", "\n");
        var headerMatcher = Pattern.compile("(?m)^\\[plugin]$").matcher(normalized);
        assertTrue(headerMatcher.find(), "plugin.cfg must declare a [plugin] section header line");
        var bodyStart = headerMatcher.end();
        var nextSection = normalized.indexOf("\n[", bodyStart);
        return nextSection < 0 ? normalized.substring(bodyStart) : normalized.substring(bodyStart, nextSection);
    }

    private static String clientSource() throws IOException {
        return Files.readString(CLIENT_SOURCE_PATH).replace("\r\n", "\n");
    }

    /// Removes `#` comments per line while respecting double-quoted string literals. This is
    /// sufficient for the client source, which uses neither triple-quoted strings nor `#`
    /// inside string literals.
    private static String stripComments(String source) {
        var codeOnly = new StringBuilder(source.length());
        for (var line : source.split("\n", -1)) {
            var inString = false;
            var end = line.length();
            for (var index = 0; index < line.length(); index++) {
                var character = line.charAt(index);
                if (character == '"') {
                    inString = !inString;
                } else if (character == '#' && !inString) {
                    end = index;
                    break;
                }
            }
            codeOnly.append(line, 0, end).append('\n');
        }
        return codeOnly.toString();
    }

    private static String diagnosticsText(AnalysisResult result) {
        var text = new StringBuilder("Analysis diagnostics:\n");
        for (var diagnostic : result.diagnostics().asList()) {
            text.append(diagnostic.severity())
                    .append(' ')
                    .append(diagnostic.category())
                    .append(' ')
                    .append(diagnostic.message())
                    .append('\n');
        }
        return text.toString();
    }
}
