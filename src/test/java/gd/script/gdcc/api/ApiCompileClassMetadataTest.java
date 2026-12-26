package gd.script.gdcc.api;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.ClassIconRegistrationProbe;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.util.FileUtil;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Pipeline acceptance for compile-time class metadata: every compiled class — top-level and nested —
/// emits exactly one static `_gdcc_get_metadata_<class>` accessor whose embedded JSON reflects the
/// source snapshot facts that flowed through `vfs.putFile` (displayPath / optional absolutePath).
class ApiCompileClassMetadataTest {
    @Test
    void malformedLabelKeepsItsWarningWithoutBreakingNativeCompilation(@TempDir Path tempDir) throws Exception {
        var build = tempDir.resolve("build");
        try (var api = new API()) {
            Assumptions.assumeTrue(TargetPlatform.getNativePlatform() != TargetPlatform.WINDOWS_AARCH64
                            && api.availableCCompilerKinds().contains(CCompilerKind.JUSTCLANG),
                    "Native metadata compilation requires a supported Clang host");
            var label = "res://\ud800/hero.gd3";
            api.createModule("demo", "Icons");
            api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(build));
            api.putFile("demo", "/src/hero.gd3", "@icon('hero.svg')\nclass_name Hero\nextends Node\n",
                    label, "/host/hero.gd3");
            var analysis = api.analyze("demo");
            // Unlike the recording-compiler cases, this cold build can queue behind other
            // native work in the shared Clang session. Use the packaged-build time budget.
            var result = ApiCompileTestSupport.awaitResult(api, api.compile("demo"), Duration.ofMinutes(2));
            assertTrue(result.success(), () -> result.failureMessage() + "\n" + result.buildLog());
            assertTrue(result.buildLog().startsWith("[gdcc] clang object cache"), result::buildLog);
            assertTrue(Files.isRegularFile(result.artifacts().getFirst()));
            assertEquals(analysis.diagnostics(), result.diagnostics());
            assertEquals(1, result.diagnostics().size());
            var warning = result.diagnostics().asList().getFirst();
            assertEquals("sema.icon_path_without_base", warning.category());
            assertEquals(FrontendDiagnosticSeverity.WARNING, warning.severity());
            assertEquals(label, warning.sourcePath());
            var metadata = readMetadataJson(Files.readString(build.resolve("entry.c")), "Hero").getAsJsonObject("gdcc");
            assertFalse(metadata.has("source_res_path"));
            assertEquals("/host/hero.gd3", metadata.get("source_path").getAsString());
        }
        deleteNativeInputs(build);
    }

    private static void deleteNativeInputs(Path build) throws IOException, InterruptedException {
        // Windows sharing violations surface as FileSystemException, not AccessDeniedException.
        // Both immediate @TempDir deletion attempts can land in the same lock window.
        for (var attempt = 1; ; attempt++) {
            try {
                Files.deleteIfExists(build.resolve("entry.c"));
                Files.deleteIfExists(build.resolve("entry.h"));
                return;
            } catch (FileSystemException e) {
                if (attempt >= FileUtil.ACCESS_DENIED_MAX_ATTEMPTS) {
                    throw e;
                }
                Thread.sleep(FileUtil.ACCESS_DENIED_BACKOFF_MILLIS);
            }
        }
    }

    @Test
    void eachSnapshotResolvesItsOwnIconOrInheritsAfterAWarning(@TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.succeeding();
        var api = ApiCompileTestSupport.newApi(compiler);
        var build = tempDir.resolve("build");
        api.createModule("demo", "Icons");
        api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(build));
        api.putFile("demo", "/src/base.gd3", "@icon('res://a.svg')\nclass_name Hero\nextends Node\n");
        record Upload(String label, String icon, String expected, boolean warning) {
        }
        for (var upload : List.of(
                new Upload("source.gd3", "b.svg", "res://a.svg", true),
                new Upload("res://bad/", "b.svg", "res://a.svg", true),
                new Upload("res://actors/source.gd3", "b.svg", "res://actors/b.svg", false),
                new Upload("res://moved/source.gd3", "b.svg", "res://moved/b.svg", false),
                new Upload("res://moved/source.gd3", "../c.png", "res://c.png", false),
                new Upload("res://moved/source.gd3", null, "res://a.svg", false))) {
            var annotation = upload.icon() == null ? "" : "@icon('" + upload.icon() + "')";
            api.putFile("demo", "/src/0001/boss.gd3", annotation + "\nclass_name Boss\nextends Hero\n",
                    upload.label(), "/host/physical/boss.gd3");
            var analysis = api.analyze("demo", new AnalyzeOptions(true));
            assertEquals(AnalysisResult.LoweringStatus.SUCCEEDED, analysis.loweringStatus());
            var result = ApiCompileTestSupport.awaitResult(api, api.compile("demo"));
            assertTrue(result.success(), result.failureMessage());
            assertTrue(Files.isRegularFile(result.artifacts().getFirst()));
            assertEquals(analysis.diagnostics(), result.diagnostics());
            assertEquals(upload.warning() ? 1 : 0, result.diagnostics().size());
            if (upload.warning()) {
                var warning = result.diagnostics().asList().getFirst();
                assertEquals("sema.icon_path_without_base", warning.category());
                assertEquals(FrontendDiagnosticSeverity.WARNING, warning.severity());
                assertEquals(upload.label(), warning.sourcePath());
                assertEquals(0, warning.range().startByte());
                assertEquals(annotation.length(), warning.range().endByte());
            }
            var entry = Files.readString(build.resolve("entry.c"));
            var metadata = readMetadataJson(entry, "Boss").getAsJsonObject("gdcc");
            assertEquals("/host/physical/boss.gd3", metadata.get("source_path").getAsString());
            assertEquals(1, metadata.get("format").getAsInt());
            assertFalse(metadata.has("icon"));
            assertEquals(Map.of("Hero", "res://a.svg", "Boss", upload.expected()),
                    ClassIconRegistrationProbe.capture(tempDir, entry));
        }
    }

    @Test
    void compileEmitsMetadataAccessorsWithSourceFacts(@TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.succeeding();
        var api = ApiCompileTestSupport.newApi(compiler);
        var projectPath = tempDir.resolve("metadata-project");

        api.createModule("demo", "Metadata Demo");
        api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(projectPath));
        api.putFile("demo", "/src/meta_outer.gd3", """
                class_name MetaOuter
                extends RefCounted
                
                class Inner extends RefCounted:
                    pass
                """, "res://src/meta_outer.gd3", "E:/work/demo/src/meta_outer.gd3");
        api.putFile("demo", "/src/plain.gd3", """
                class_name MetaPlain
                extends RefCounted
                """, "MetaPlainDisplay");

        var result = ApiCompileTestSupport.awaitResult(api, api.compile("demo"));
        assertEquals(CompileResult.Outcome.SUCCESS, result.outcome(), result.failureMessage());

        var entryC = Files.readString(projectPath.resolve("entry.c"));
        var entryH = Files.readString(projectPath.resolve("entry.h"));

        // One accessor definition per class, including the nested class under its canonical name.
        var outerJson = readMetadataJson(entryC, "MetaOuter");
        var innerJson = readMetadataJson(entryC, "MetaOuter__sub__Inner");
        var plainJson = readMetadataJson(entryC, "MetaPlain");

        var outer = outerJson.getAsJsonObject("gdcc");
        assertEquals(1, outer.get("format").getAsInt());
        assertEquals("res://src/meta_outer.gd3", outer.get("source_res_path").getAsString());
        assertEquals("E:/work/demo/src/meta_outer.gd3", outer.get("source_path").getAsString());
        assertEquals("MetaOuter", outer.get("source_name").getAsString());
        assertEquals("Metadata Demo", outer.get("module").getAsString());
        // compiled_at is an RFC-3339 instant; the exact value is wall-clock by design.
        Instant.parse(outer.get("compiled_at").getAsString());
        assertFalse(outer.get("version").getAsString().isBlank());

        var inner = innerJson.getAsJsonObject("gdcc");
        assertEquals("MetaOuter.Inner", inner.get("source_name").getAsString());
        assertEquals("res://src/meta_outer.gd3", inner.get("source_res_path").getAsString());

        // displayPath without the res:// shape keeps the class self-describing but omits
        // source_res_path, and a missing absolutePath omits source_path.
        var plain = plainJson.getAsJsonObject("gdcc");
        assertFalse(plain.has("source_res_path"));
        assertFalse(plain.has("source_path"));
        assertEquals("MetaPlain", plain.get("source_name").getAsString());

        // Static binding: the shared 0-arg Dictionary wrapper carries the STATIC flag, and each
        // class binds its own accessor under the reserved name.
        assertTrue(entryH.contains("gdcc_bind_method_0_arg_ret_Dictionary_static"), entryH);
        var staticBind = entryH.substring(entryH.indexOf("gdcc_bind_method_0_arg_ret_Dictionary_static"));
        assertTrue(staticBind.contains("GDEXTENSION_METHOD_FLAG_STATIC"), staticBind);
        assertEquals(1, countOccurrences(entryH, "GDEXTENSION_METHOD_FLAG_STATIC"), entryH);
        for (var name : List.of("MetaOuter", "MetaOuter__sub__Inner", "MetaPlain")) {
            assertEquals(1, countOccurrences(entryC, "GD_STATIC_SN(u8\"_gdcc_get_metadata_" + name + "\")"), entryC);
        }
    }

    /// Retention contract (mirrors displayPath): re-uploading content without an absolutePath
    /// must not drop the provenance the earlier upload established.
    @Test
    void reuploadWithoutAbsolutePathPreservesEarlierSourcePath(@TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.succeeding();
        var api = ApiCompileTestSupport.newApi(compiler);
        var projectPath = tempDir.resolve("metadata-retention-project");

        api.createModule("demo", "Metadata Retention Demo");
        api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(projectPath));
        api.putFile("demo", "/src/meta_keep.gd3", """
                class_name MetaKeep
                extends RefCounted
                """, "res://src/meta_keep.gd3", "E:/work/demo/src/meta_keep.gd3");
        // Content-only re-upload: no displayPath and no absolutePath.
        api.putFile("demo", "/src/meta_keep.gd3", """
                class_name MetaKeep
                extends RefCounted
                
                func still_there() -> int:
                    return 1
                """);

        var result = ApiCompileTestSupport.awaitResult(api, api.compile("demo"));
        assertEquals(CompileResult.Outcome.SUCCESS, result.outcome(), result.failureMessage());

        var entryC = Files.readString(projectPath.resolve("entry.c"));
        var gdcc = readMetadataJson(entryC, "MetaKeep").getAsJsonObject("gdcc");
        assertEquals("res://src/meta_keep.gd3", gdcc.get("source_res_path").getAsString());
        assertEquals("E:/work/demo/src/meta_keep.gd3", gdcc.get("source_path").getAsString());
    }

    /// API-level anchor for the absolutePath-only upload shape: displayPath null → the VFS keeps
    /// its virtual-path fallback (never res://, so `source_res_path` stays absent) while
    /// `source_path` is still emitted.
    @Test
    void metadataFromAbsolutePathOnlyUpload(@TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.succeeding();
        var api = ApiCompileTestSupport.newApi(compiler);
        var projectPath = tempDir.resolve("metadata-abs-only-project");

        api.createModule("demo", "Metadata Abs-Only Demo");
        api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(projectPath));
        api.putFile("demo", "/src/meta_abs.gd3", """
                class_name MetaAbs
                extends RefCounted
                """, null, "/abs/path/to/meta_abs.gd3");

        var result = ApiCompileTestSupport.awaitResult(api, api.compile("demo"));
        assertEquals(CompileResult.Outcome.SUCCESS, result.outcome(), result.failureMessage());

        var entryC = Files.readString(projectPath.resolve("entry.c"));
        var gdcc = readMetadataJson(entryC, "MetaAbs").getAsJsonObject("gdcc");
        assertEquals("/abs/path/to/meta_abs.gd3", gdcc.get("source_path").getAsString());
        assertFalse(gdcc.has("source_res_path"));
        assertEquals("MetaAbs", gdcc.get("source_name").getAsString());
    }

    /// Extracts the embedded JSON literal of `<className>__gdcc_get_metadata_<className>` from entry.c,
    /// undoes the C literal layer, and parses the JSON (the literal layer is itself anchored by
    /// `CClassMetadataSupportTest`'s escaping matrix).
    private static JsonObject readMetadataJson(String entryC, String className) {
        var pattern = Pattern.compile(
                Pattern.quote(className) + "__gdcc_get_metadata_" + Pattern.quote(className) + "\\s*\\(\\s*\\)[^{]*\\{.*?godot_new_String_with_utf8_chars\\(\"((?:[^\"\\\\]|\\\\.)*)\"\\)",
                Pattern.DOTALL
        );
        var matcher = pattern.matcher(entryC);
        assertTrue(matcher.find(), "metadata accessor not found for " + className + " in:\n" + entryC);
        return JsonParser.parseString(cUnescape(matcher.group(1))).getAsJsonObject();
    }

    private static int countOccurrences(String haystack, String needle) {
        var count = 0;
        var index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    /// Inverse of `StringUtil.escapeStringLiteral` for exactly the escape forms it emits.
    private static String cUnescape(String literal) {
        var out = new StringBuilder(literal.length());
        var i = 0;
        while (i < literal.length()) {
            var ch = literal.charAt(i);
            if (ch != '\\') {
                out.append(ch);
                i++;
                continue;
            }
            var kind = literal.charAt(i + 1);
            switch (kind) {
                case '\\' -> out.append('\\');
                case '"' -> out.append('"');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    out.append((char) Integer.parseInt(literal.substring(i + 2, i + 6), 16));
                    i += 4;
                }
                case 'U' -> {
                    out.appendCodePoint(Integer.parseInt(literal.substring(i + 2, i + 10), 16));
                    i += 8;
                }
                default -> throw new IllegalStateException("unexpected C escape: \\" + kind);
            }
            i += 2;
        }
        return out.toString();
    }
}
