package gd.script.gdcc.backend.c.build;

import gd.script.justclang.ToolResult;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/// Test peer for deterministic protocol failures and cancellation during pipe I/O.
final class JustClangTestPeer {
    static void main(String[] args) throws Exception {
        var in = new DataInputStream(System.in);
        var out = new DataOutputStream(System.out);
        switch (args[0]) {
            case "timeout" -> new CountDownLatch(1).await();
            case "incompatible" -> {
                out.writeInt(-1);
                out.flush();
                return;
            }
        }
        out.writeInt(JustClangProtocol.READY);
        out.flush();
        for (long sequence = 1; ; sequence++) {
            JustClangProtocol.Request request;
            try {
                request = JustClangProtocol.read(in, sequence, JustClangProtocol.Request.class);
            } catch (EOFException _) {
                return;
            }
            var output = Path.of(request.output());
            if (output.getFileName().toString().equals("partial.dll")) {
                Files.writeString(output, "partial");
                var pdb = request.flags().stream().filter(arg -> arg.startsWith("/pdb:")).findFirst().orElseThrow();
                Files.writeString(Path.of(pdb.substring(5)), "partial");
                Files.writeString(output.resolveSibling("partial.lib"), "partial");
                Files.writeString(Path.of(args[1], "partial.started"), "ready");
                new CountDownLatch(1).await();
            }
            var source = Path.of(request.inputs().getFirst()).getFileName().toString();
            switch (source) {
                case "wait-error.c" -> {
                    var marker = Path.of(args[1], "completed");
                    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (!Files.exists(marker) && System.nanoTime() < deadline) {
                        Thread.sleep(10);
                    }
                    JustClangProtocol.write(out, sequence, new ToolResult(1, true, source));
                }
                case "hang.c", "hang2.c" -> {
                    Files.writeString(Path.of(request.inputs().getFirst() + ".started"), "started");
                    Files.writeString(output, "started");
                    new CountDownLatch(1).await();
                }
                case "crash.c" -> {
                    System.err.print("broken peer");
                    System.exit(2);
                }
                case "oversize.c" -> {
                    out.writeLong(sequence);
                    out.writeInt(Integer.MAX_VALUE);
                    out.flush();
                }
                case "sequence.c" -> JustClangProtocol.write(out, sequence + 1, new ToolResult(0, true, ""));
                case "error.c", "fatal.c" ->
                        JustClangProtocol.write(out, sequence, new ToolResult(1, source.equals("error.c"), source));
                default -> {
                    if (request.operation() == JustClangProtocol.Operation.LINK) {
                        var inputs = new StringBuilder();
                        for (var input : request.inputs()) {
                            inputs.append(Files.readString(Path.of(input)));
                        }
                        Files.writeString(output, inputs);
                    } else {
                        Files.writeString(output, source);
                        if (source.equals("completed.c")) {
                            Files.writeString(Path.of(args[1], "completed"), "ready");
                        }
                    }
                    JustClangProtocol.write(out, sequence, new ToolResult(0, true, source));
                }
            }
        }
    }
}
