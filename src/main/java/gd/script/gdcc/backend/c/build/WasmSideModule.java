package gd.script.gdcc.backend.c.build;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Godot's dynamic loader supplies the memory, table and relocation globals. Only the
/// remaining C and compiler runtime symbols belong in LLD's allow-list. Explicit Wasm imports bypass that list,
/// so check their module, kind and type in the binary that will actually be published.
final class WasmSideModule {
    private static final int VOID = 0;
    private static final int I32 = 0x7f;
    private static final int I64 = 0x7e;
    private static final int F64 = 0x7c;
    private static final Map<String, Signature> HOST_FUNCTIONS = Map.ofEntries(
            Map.entry("__assert_fail", signature(VOID, I32, I32, I32, I32)),
            // LLVM can widen integer sums to i128. wasm32 passes a result pointer and two split operands.
            Map.entry("__multi3", signature(VOID, I32, I64, I64, I64, I64)),
            Map.entry("abort", signature(VOID)),
            Map.entry("calloc", signature(I32, I32, I32)),
            Map.entry("free", signature(VOID, I32)),
            Map.entry("fflush", signature(I32, I32)),
            Map.entry("fputc", signature(I32, I32, I32)),
            Map.entry("fputs", signature(I32, I32, I32)),
            Map.entry("fprintf", signature(I32, I32, I32, I32)),
            // LLVM folds integer-only fprintf and constant string output into these calls.
            Map.entry("fiprintf", signature(I32, I32, I32, I32)),
            Map.entry("fwrite", signature(I32, I32, I32, I32, I32)),
            Map.entry("puts", signature(I32, I32)),
            Map.entry("snprintf", signature(I32, I32, I32, I32, I32)),
            Map.entry("vsnprintf", signature(I32, I32, I32, I32, I32)),
            Map.entry("strcmp", signature(I32, I32, I32)),
            Map.entry("memcmp", signature(I32, I32, I32, I32)),
            Map.entry("memcpy", signature(I32, I32, I32, I32)),
            Map.entry("memset", signature(I32, I32, I32, I32)),
            Map.entry("fmod", signature(F64, F64, F64)),
            Map.entry("pow", signature(F64, F64, F64)),
            // A power-of-two base can turn pow into exp2, or ldexp for a narrow integer exponent.
            Map.entry("exp2", signature(F64, F64)),
            Map.entry("ldexp", signature(F64, F64, I32)),
            Map.entry("emscripten_stack_get_current", signature(I32)),
            Map.entry("_emscripten_stack_restore", signature(VOID, I32))
    );
    private static final Map<String, Signature> CONTROLS = Map.of(
            "asyncify_start_unwind", signature(VOID, I32),
            "asyncify_stop_unwind", signature(VOID),
            "asyncify_start_rewind", signature(VOID, I32),
            "asyncify_stop_rewind", signature(VOID),
            "asyncify_get_state", signature(I32)
    );

    private record Signature(List<Integer> parameters, List<Integer> results) {
    }

    private static Signature signature(int result, Integer... parameters) {
        return new Signature(List.of(parameters), result == VOID ? List.of() : List.of(result));
    }

    static String allowedSymbols() {
        return String.join("\n", HOST_FUNCTIONS.keySet()) + "\nstderr\n";
    }

    private final List<Signature> types = new ArrayList<>();
    private final List<Signature> functions = new ArrayList<>();
    private final Map<String, Signature> exports = new HashMap<>();
    private int importedFunctions;
    private boolean importsMemory;

    private WasmSideModule() {
    }

    static void check(byte[] bytes, boolean asyncified) throws IOException {
        try {
            new WasmSideModule().read(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), asyncified);
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException malformed) {
            throw new IOException("Malformed Wasm module", malformed);
        }
    }

    private void read(ByteBuffer module, boolean asyncified) throws IOException {
        if (module.getInt() != 0x6d736100 || module.getInt() != 1) {
            throw new IOException("Invalid Wasm header");
        }
        if (module.get() != 0) {
            throw new IOException("Missing leading dylink.0 section");
        }
        var dylink = vector(module);
        if (!name(dylink).equals("dylink.0") || u32(dylink) != 1) {
            throw new IOException("Missing dylink.0 memory info");
        }
        var memoryInfo = vector(dylink);
        for (var i = 0; i < 4; i++) {
            u32(memoryInfo);
        }
        if (memoryInfo.hasRemaining()) {
            throw new IOException("Malformed dylink.0 memory info");
        }
        while (module.hasRemaining()) {
            var id = module.get();
            var section = vector(module);
            switch (id) {
                case 1 -> {
                    for (var count = u32(section); count > 0; count--) {
                        if (section.get() != 0x60) {
                            throw new IOException("Expected a Wasm function type");
                        }
                        types.add(new Signature(values(section), values(section)));
                    }
                }
                case 2 -> readImports(section);
                case 3 -> {
                    for (var count = u32(section); count > 0; count--) {
                        functions.add(types.get(u32(section)));
                    }
                }
                case 5 -> throw new IOException("Wasm extension must import the host memory");
                case 7 -> readExports(section);
                default -> {
                    continue;
                }
            }
            if (section.hasRemaining()) {
                throw new IOException("Trailing data in Wasm section " + id);
            }
        }
        if (!importsMemory) {
            throw new IOException("Missing non-shared env.memory import");
        }
        checkExport("gdextension_entry", signature(I32, I32, I32, I32));
        if (asyncified) {
            for (var control : CONTROLS.entrySet()) {
                checkExport(control.getKey(), control.getValue());
            }
        }
    }

    private void readImports(ByteBuffer section) throws IOException {
        for (var count = u32(section); count > 0; count--) {
            var owner = name(section);
            var field = name(section);
            var kind = section.get();
            var env = owner.equals("env");
            var valid = switch (kind) {
                case 0 -> {
                    var type = types.get(u32(section));
                    functions.add(type);
                    importedFunctions++;
                    yield env && type.equals(HOST_FUNCTIONS.get(field));
                }
                case 1 -> env && field.equals("__indirect_function_table") && section.get() == 0x70
                        && readLimits(section);
                case 2 -> {
                    if (importsMemory || !env || !field.equals("memory") || !readLimits(section)) {
                        throw new IOException("Expected one non-shared wasm32 env.memory import");
                    }
                    importsMemory = true;
                    yield true;
                }
                case 3 -> {
                    var type = section.get();
                    var mutable = section.get();
                    yield type == I32 && switch (field) {
                        case "__stack_pointer" -> env && mutable == 1;
                        case "__memory_base", "__table_base" -> env && mutable == 0;
                        case "stderr" -> owner.equals("GOT.mem") && mutable == 1;
                        default -> false;
                    };
                }
                default -> false;
            };
            if (!valid) {
                throw new IOException("Unsupported Wasm import or type: " + owner + "." + field);
            }
        }
    }

    private void readExports(ByteBuffer section) throws IOException {
        for (var count = u32(section); count > 0; count--) {
            var field = name(section);
            var kind = section.get();
            var index = u32(section);
            // Re-exporting an import does not implement an extension entry or an Asyncify control.
            if (kind == 0 && index >= importedFunctions) {
                exports.put(field, functions.get(index));
            }
        }
    }

    private void checkExport(String field, Signature expected) throws IOException {
        if (!expected.equals(exports.get(field))) {
            throw new IOException("Missing or incorrectly typed Wasm function export: " + field);
        }
    }

    private static boolean readLimits(ByteBuffer section) throws IOException {
        var flags = u32(section);
        if (flags > 1) {
            return false;
        }
        u32(section);
        if (flags == 1) {
            u32(section);
        }
        return true;
    }

    private static List<Integer> values(ByteBuffer section) throws IOException {
        var values = new ArrayList<Integer>();
        var bytes = vector(section);
        while (bytes.hasRemaining()) {
            values.add(Byte.toUnsignedInt(bytes.get()));
        }
        return values;
    }

    private static String name(ByteBuffer section) throws IOException {
        return StandardCharsets.UTF_8.decode(vector(section)).toString();
    }

    private static ByteBuffer vector(ByteBuffer data) throws IOException {
        var size = u32(data);
        var bytes = data.slice(data.position(), size);
        data.position(data.position() + size);
        return bytes;
    }

    // Wasm lengths and indices are unsigned LEB128. A Java buffer cannot address 2 GiB or more.
    private static int u32(ByteBuffer bytes) throws IOException {
        var value = 0;
        for (var shift = 0; shift < 32; shift += 7) {
            var next = bytes.get();
            if (shift == 28 && (next & 0xf8) != 0) {
                break;
            }
            value |= (next & 0x7f) << shift;
            if (next >= 0) {
                return value;
            }
        }
        throw new IOException("Invalid Wasm length or index");
    }
}
