package gd.script.gdcc.backend.c.build;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import gd.script.justclang.AsyncifyOptions;
import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.jetbrains.annotations.Nullable;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.UTF_8;

/// Only GDCC's native operations cross this boundary. No object deserialization,
/// arbitrary toolchain overrides, or transfer of source/object contents.
final class JustClangProtocol {
    static final AsyncifyOptions ASYNCIFY = AsyncifyOptions.builder()
            .ignoreImports(true).ignoreIndirectCalls(true).addFunction("_mco_main").build();
    static final int READY = 0x47444302; // GDC, protocol version 2
    private static final int MAX_FRAME = 16 << 20;

    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private JustClangProtocol() {
    }

    enum Operation {COMPILE, BITCODE, LINK, ASYNCIFY}

    record Request(Operation operation, Target target, @Nullable OutputKind kind, List<String> inputs,
                   String output, List<String> flags) {
        static Request emit(CompileRequest request, boolean bitcode) {
            if (request.toolchain() != null) {
                throw new IllegalArgumentException("Expected default JustClang toolchain");
            }
            return new Request(bitcode ? Operation.BITCODE : Operation.COMPILE,
                    request.target(), null, List.of(request.source().toString()), request.output().toString(), request.arguments());
        }

        static Request link(LinkRequest request) {
            if (request.toolchain() != null) {
                throw new IllegalArgumentException("Expected default JustClang toolchain");
            }
            return new Request(Operation.LINK, request.target(), request.kind(),
                    request.inputs().stream().map(Path::toString).toList(), request.output().toString(), request.arguments());
        }

        static Request asyncify(AsyncifyRequest request) {
            if (request.options() != ASYNCIFY) {
                throw new IllegalArgumentException("Expected GDCC Asyncify options");
            }
            return new Request(Operation.ASYNCIFY, Target.WASM32, null, List.of(request.input().toString()),
                    request.output().toString(), List.of());
        }

        ToolResult execute(JustClangEngine engine) throws IOException {
            var destination = Path.of(output);
            return switch (operation) {
                case COMPILE, BITCODE -> engine.emit(new CompileRequest(target, Path.of(inputs.getFirst()),
                        destination, flags), operation == Operation.BITCODE);
                case LINK -> engine.link(new LinkRequest(target, Objects.requireNonNull(kind), destination,
                        inputs.stream().map(Path::of).toList(), flags));
                case ASYNCIFY -> engine.asyncify(new AsyncifyRequest(Path.of(inputs.getFirst()), destination, ASYNCIFY));
            };
        }
    }

    static void write(DataOutputStream out, long sequence, Object message) throws IOException {
        var bytes = JSON.toJson(message).getBytes(UTF_8);
        checkSize(bytes.length);
        out.writeLong(sequence);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    static <T> T read(DataInputStream in, long sequence, Class<T> type) throws IOException {
        if (in.readLong() != sequence) {
            throw new IOException("Unexpected JustClang worker response number");
        }
        var size = in.readInt();
        checkSize(size);
        var bytes = new byte[size];
        in.readFully(bytes);
        var message = JSON.fromJson(new String(bytes, UTF_8), type);
        if (message == null) {
            throw new IOException("Empty JustClang worker message");
        }
        return message;
    }

    private static void checkSize(int size) throws IOException {
        if (size < 1 || size > MAX_FRAME) {
            throw new IOException("Invalid JustClang frame length " + size);
        }
    }
}
