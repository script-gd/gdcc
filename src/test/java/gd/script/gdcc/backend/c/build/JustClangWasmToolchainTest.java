package gd.script.gdcc.backend.c.build;

import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JustClangWasmToolchainTest {
    private static final JustClangSession SESSION = JustClangSession.PROCESS;
    private static final Target TARGET = Target.WASM32_EMSCRIPTEN;

    @TempDir
    Path directory;

    @BeforeAll
    static void prepareCompiler() throws IOException, InterruptedException {
        assumeTrue(JustClangCompiler.isAvailable(), "No bundled JustClang for this host");
        SESSION.prepare();
    }

    @ParameterizedTest
    @EnumSource
    void linksDynamicModuleWithExtensionEntry(COptimizationLevel level) throws Exception {
        var result = link(level, """
                static_assert(sizeof(void *) == 4);
                int gdextension_entry(void *get_proc, void *library, void *init) {
                    return get_proc && library && init;
                }
                """);
        assertTrue(result.succeeded(), result::diagnostics);
        var wasm = ByteBuffer.wrap(Files.readAllBytes(directory.resolve("module.wasm"))).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x6d736100, wasm.getInt());
        assertEquals(1, wasm.getInt());
        // A relocatable object also has the Wasm magic. A side module starts with the
        // dynamic loader metadata and exposes its entry in the function export table.
        assertEquals(0, wasm.get());
        var metadata = readSection(wasm);
        assertEquals("dylink.0", readName(metadata));
        while (wasm.hasRemaining()) {
            var id = wasm.get();
            var section = readSection(wasm);
            if (id == 7) {
                for (var remaining = readU32(section); remaining > 0; remaining--) {
                    var name = readName(section);
                    var kind = section.get();
                    readU32(section);
                    if (name.equals("gdextension_entry")) {
                        assertEquals(0, kind, "The extension entry must be a function");
                        return;
                    }
                }
            }
        }
        fail("Missing gdextension_entry export");
    }

    @ParameterizedTest
    @EnumSource
    void rejectsMissingExtensionEntry(COptimizationLevel level) throws Exception {
        var result = link(level, "int other_function(void) { return 1; }");
        assertFalse(result.succeeded());
        assertTrue(result.diagnostics().contains("gdextension_entry"), result::diagnostics);
    }

    @ParameterizedTest
    @EnumSource
    void rejectsUnresolvedExternal(COptimizationLevel level) throws Exception {
        var result = link(level, """
                extern int missing_external(void);
                int gdextension_entry(void *get_proc, void *library, void *init) {
                    return missing_external();
                }
                """);
        assertFalse(result.succeeded());
        assertTrue(result.diagnostics().contains("missing_external"), result::diagnostics);
    }

    private ToolResult link(COptimizationLevel level, String source) throws IOException, InterruptedException {
        var thin = level == COptimizationLevel.RELEASE;
        var input = Files.writeString(directory.resolve("module.c"), source);
        var object = directory.resolve(thin ? "module.bc" : "module.o");
        var flags = thin ? List.of("-std=c23", "-O2", "-flto=thin") : List.of("-std=c23", "-O0");
        var request = new CompileRequest(TARGET, input, object, flags);
        var compiled = SESSION.invoke(engine -> engine.emit(request, thin));
        assertTrue(compiled.succeeded() && compiled.canRunAgain(), compiled::diagnostics);

        // Godot looks up an exported function, not a Wasm startup routine.
        var export = "--export=gdextension_entry";
        var link = new LinkRequest(TARGET, OutputKind.SHARED_LIBRARY, directory.resolve("module.wasm"),
                List.of(object), thin ? List.of("--lto-O2", export) : List.of(export));
        var result = SESSION.invoke(engine -> engine.link(link));
        assertTrue(result.canRunAgain(), result::diagnostics);
        return result;
    }

    private static ByteBuffer readSection(ByteBuffer wasm) {
        var size = readU32(wasm);
        var section = wasm.slice(wasm.position(), size);
        wasm.position(wasm.position() + size);
        return section;
    }

    private static String readName(ByteBuffer data) {
        var bytes = new byte[readU32(data)];
        data.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    // Wasm encodes section sizes, vector lengths and indices as unsigned LEB128.
    private static int readU32(ByteBuffer data) {
        var value = 0;
        for (var shift = 0; shift < 32; shift += 7) {
            var next = data.get();
            value |= (next & 0x7f) << shift;
            if (next >= 0) {
                return value;
            }
        }
        return fail("Invalid Wasm integer");
    }
}
