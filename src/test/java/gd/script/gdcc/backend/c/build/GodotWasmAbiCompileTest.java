package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.backend.c.gen.binding.GodotAbiFixture;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GodotWasmAbiCompileTest {
    private static final JustClangSession SESSION = JustClangSession.PROCESS;
    private static final Path ROOT = Path.of("src/main/c/codegen").toAbsolutePath();

    @TempDir
    Path directory;

    @BeforeAll
    static void prepareCompiler() throws IOException, InterruptedException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        SESSION.prepare();
    }

    @ParameterizedTest
    @EnumSource
    void compilesWebBindingAndChecksNativeLayout(GodotVersion version) throws Exception {
        var target = Target.WASM32_EMSCRIPTEN;
        var binding = compile(version, target, include(version).resolve("godot_binding.c"), List.of());
        assertTrue(binding.succeeded(), binding::diagnostics);

        var source = builtinProbe(version, "float_32");
        // The dump lists native fields but not their padding. RID contains a uint64_t,
        // whereas the Vector storage of a packed array is aligned like its data pointer.
        source.append("""
                static_assert(sizeof(void *) == 4);
                static_assert(alignof(godot_Object *) == alignof(GDExtensionObjectPtr));
                static_assert(alignof(godot_Object *) == 4);
                static_assert(sizeof(GDObjectInstanceID) == 8);
                static_assert(alignof(godot_ObjectID) == 8);
                static_assert(alignof(godot_RID) == 8);
                static_assert(alignof(godot_Callable) == 8);
                static_assert(alignof(godot_Signal) == 8);
                static_assert(alignof(godot_Variant) == 8);
                static_assert(alignof(godot_String) == 4);
                static_assert(alignof(godot_StringName) == 4);
                static_assert(alignof(godot_NodePath) == 4);
                static_assert(alignof(godot_Array) == 4);
                static_assert(alignof(godot_Dictionary) == 4);
                static_assert(alignof(godot_Glyph) == 8);
                static_assert(offsetof(godot_Glyph, font_rid) == 24);
                static_assert(offsetof(godot_Glyph, font_size) == 32);
                static_assert(offsetof(godot_Glyph, index) == 36);
                static_assert(alignof(godot_PhysicsServer2DExtensionRayResult) == 8);
                static_assert(offsetof(godot_PhysicsServer2DExtensionRayResult, collider_id) == 24);
                static_assert(offsetof(godot_PhysicsServer2DExtensionRayResult, collider) == 32);
                static_assert(offsetof(godot_PhysicsServer2DExtensionRayResult, shape) == 36);
                static_assert(sizeof(godot_PhysicsServer2DExtensionRayResult) == 40);
                static_assert(offsetof(godot_ScriptLanguageExtensionProfilingInfo, call_count) == 8);
                """);
        // Godot 4.5 omits the trailing span_index from its Glyph registration.
        if (version == GodotVersion.V480) {
            source.append("""
                    static_assert(offsetof(godot_Glyph, span_index) == 40);
                    static_assert(sizeof(godot_Glyph) == 48);
                    """);
        }
        checkLayouts(version, target, Files.writeString(directory.resolve("web.c"), source));
    }

    @ParameterizedTest
    @EnumSource
    void keepsDesktopLayout(GodotVersion version) throws Exception {
        var source = builtinProbe(version, "float_64").append("""
                static_assert(sizeof(void *) == 8);
                static_assert(offsetof(godot_Glyph, font_rid) == 24);
                static_assert(offsetof(godot_Glyph, font_size) == 32);
                static_assert(offsetof(godot_Glyph, index) == 36);
                static_assert(offsetof(godot_PhysicsServer2DExtensionRayResult, shape) == 40);
                static_assert(sizeof(godot_PhysicsServer2DExtensionRayResult) == 48);
                """);
        if (version == GodotVersion.V480) {
            source.append("static_assert(offsetof(godot_Glyph, span_index) == 40);\n");
        }
        checkLayouts(version, Target.LINUX_X64, Files.writeString(directory.resolve("desktop.c"), source));
    }

    private void checkLayouts(GodotVersion version, Target target, Path source) throws IOException, InterruptedException {
        var checkedIn = compile(version, target, source, List.of());
        assertTrue(checkedIn.succeeded(), checkedIn::diagnostics);
        var generated = directory.resolve("generated");
        GodotAbiFixture.generate(version, generated);
        var current = compile(version, target, source, generatedIncludes(generated));
        assertTrue(current.succeeded(), current::diagnostics);
    }

    private static List<String> generatedIncludes(Path generated) {
        // The repository supplies gdextension_interface.h, but must not mask a missing ABI header.
        for (var header : List.of("godot_abi.h", "godot_builtin_layout.h", "godot_builtin_sizes.h",
                "godot_builtin_types.h", "godot_native_structures.h")) {
            assertTrue(Files.isRegularFile(generated.resolve(header)), header);
        }
        return List.of("-I" + generated);
    }

    @ParameterizedTest
    @EnumSource
    void desktopOnlyApiCompilesForDesktopButRejectsWeb(GodotVersion version) throws Exception {
        var generated = directory.resolve("desktop-only");
        GodotAbiFixture.generateDesktopOnly(version, generated);
        var options = generatedIncludes(generated);
        var desktop = compile(version, Target.LINUX_X64,
                Files.writeString(directory.resolve("desktop.c"), builtinProbe(version, "float_64")), options);
        assertTrue(desktop.succeeded(), desktop::diagnostics);
        var web = compile(version, Target.WASM32_EMSCRIPTEN,
                Files.writeString(directory.resolve("web.c"), "#include <godot_abi.h>\n"), options);
        assertFalse(web.succeeded());
        assertTrue(web.diagnostics().contains("does not support 32-bit Godot builtin ABI"), web::diagnostics);
    }

    @ParameterizedTest
    @EnumSource
    void rejectsDoublePrecisionAndFreestandingWasm(GodotVersion version) throws Exception {
        var source = Files.writeString(directory.resolve("unsupported.c"), "#include <godot_builtin_sizes.h>\n");
        var doublePrecision = compile(version, Target.WASM32_EMSCRIPTEN, source, List.of("-DREAL_T_IS_DOUBLE"));
        assertFalse(doublePrecision.succeeded());
        assertTrue(doublePrecision.diagnostics().contains("single-precision Godot real_t"), doublePrecision::diagnostics);
        var freestanding = compile(version, Target.WASM32, source, List.of());
        assertFalse(freestanding.succeeded());
        assertTrue(freestanding.diagnostics().contains("does not support 32-bit Godot builtin ABI"), freestanding::diagnostics);
    }

    // Compare the actual C declarations to the source API, not to the generated size macros.
    private static StringBuilder builtinProbe(GodotVersion version, String configuration) throws IOException {
        var api = ExtensionApiLoader.loadVersion(version);
        var source = new StringBuilder("""
                #include <godot_abi.h>
                static_assert(sizeof(godot_real_t) == sizeof(float));
                """);
        var sizes = api.builtinClassSizes().stream()
                .filter(table -> table.buildConfiguration().equals(configuration)).findFirst().orElseThrow();
        for (var size : sizes.sizes()) {
            if (size.name().equals("Nil")) {
                continue;
            }
            var type = size.name().equals("Object") ? "Object *" : size.name();
            source.append("static_assert(sizeof(godot_%s) == %d);\n".formatted(type, size.size()));
            if (configuration.equals("float_32") && type.startsWith("Packed") && type.endsWith("Array")) {
                source.append("static_assert(alignof(godot_%s) == alignof(void *));\n".formatted(type));
            }
        }
        var offsets = api.builtinClassMemberOffsets().stream()
                .filter(table -> table.buildConfiguration().equals(configuration)).findFirst().orElseThrow();
        for (var builtin : offsets.classes()) {
            for (var member : builtin.members()) {
                source.append("static_assert(offsetof(godot_%s, %s) == %d);\n"
                        .formatted(builtin.name(), member.member(), member.offset()));
            }
        }
        return source;
    }

    private static Path include(GodotVersion version) {
        return ROOT.resolve("include_" + version.getShortVersion()).resolve("godot");
    }

    private ToolResult compile(GodotVersion version, Target target, Path source, List<String> options)
            throws IOException, InterruptedException {
        var flags = new ArrayList<>(List.of("-std=c23", "-O0"));
        flags.addAll(options);
        flags.add("-I" + include(version));
        var request = new CompileRequest(target, source, directory.resolve(source.getFileName() + ".o"), flags);
        var result = SESSION.invoke(engine -> engine.emit(request, false));
        assertTrue(result.canRunAgain(), result::diagnostics);
        return result;
    }
}
