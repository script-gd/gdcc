package gd.script.gdcc.backend.c.build;

import com.google.gson.Gson;
import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.JustClang;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.ToolResult;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// Exclusively leased through startup, one operation and (on failure) process exit.
/// A cancellation can therefore never kill a later request on the same worker.
final class JustClangWorker implements JustClangEngine, AutoCloseable {
    private static final int MAX_ERROR_BYTES = 8192;
    private final Process process;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final Thread drain;
    private boolean ready;
    private long sequence;

    JustClangWorker(Process process) {
        this.process = process;
        in = new DataInputStream(process.getInputStream());
        out = new DataOutputStream(process.getOutputStream());
        drain = Thread.ofPlatform().daemon().name("JustClang stderr " + process.pid()).start(this::drainErrors);
    }

    static ProcessBuilder command() throws IOException {
        var executable = File.separatorChar == '\\' ? "java.exe" : "java";
        var java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        var entry = JustClangWorkerMain.class;
        var pid = Long.toString(ProcessHandle.current().pid());
        if (entry.getModule().isNamed()) {
            return new ProcessBuilder(java, "--enable-native-access=gd.script.justclang", "--module-path",
                    System.getProperty("jdk.module.path"), "-m", entry.getModule().getName() + "/" + entry.getName(), pid);
        }
        // A Gradle test worker's java.class.path may contain only its bootstrap jar.
        var path = String.join(File.pathSeparator, location(entry), location(JustClang.class), location(Gson.class));
        return new ProcessBuilder(java, "--enable-native-access=ALL-UNNAMED", "-cp", path, entry.getName(), pid);
    }

    static String location(Class<?> type) throws IOException {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IOException("Cannot locate " + type, e);
        }
    }

    private void drainErrors() {
        try (var stream = process.getErrorStream()) {
            var buffer = new byte[MAX_ERROR_BYTES];
            for (int n; (n = stream.read(buffer)) >= 0; ) {
                errors.write(buffer, 0, Math.min(n, MAX_ERROR_BYTES - errors.size()));
            }
        } catch (IOException ignored) {
            // Process termination may close the stream.
        }
    }

    void prepare(Duration timeout) throws IOException {
        if (!ready) {
            exchange(() -> {
                if (in.readInt() != JustClangProtocol.READY) {
                    throw new IOException("Incompatible JustClang worker");
                }
                return null;
            }, timeout);
            ready = true;
        }
    }

    boolean alive() {
        return process.isAlive();
    }

    @Override
    public ToolResult emit(CompileRequest request, boolean bitcode) throws IOException {
        return run(JustClangProtocol.Request.emit(request, bitcode));
    }

    @Override
    public ToolResult link(LinkRequest request) throws IOException {
        return run(JustClangProtocol.Request.link(request));
    }

    @Override
    public ToolResult asyncify(AsyncifyRequest request) throws IOException {
        return run(JustClangProtocol.Request.asyncify(request));
    }

    private ToolResult run(JustClangProtocol.Request request) throws IOException {
        return exchange(() -> {
            JustClangProtocol.write(out, ++sequence, request);
            return JustClangProtocol.read(in, sequence, ToolResult.class);
        }, Duration.ofMinutes(15));
    }

    private <T> T exchange(Callable<T> operation, Duration timeout) throws IOException {
        // A process pipe read/write is not interruptible. Wait on the exchange instead,
        // and stop its process on cancellation before releasing the caller's project lock.
        var task = new FutureTask<>(operation);
        Thread.ofVirtual().start(task);
        try {
            return task.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            close();
            Thread.currentThread().interrupt();
            throw new IOException("JustClang worker interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            close();
            var cause = e instanceof TimeoutException ? "timeout" : e.getCause().toString();
            throw new IOException("JustClang worker failed (" + cause + "): " + errors.toString(StandardCharsets.UTF_8), e);
        }
    }

    @Override
    public void close() {
        // Process.destroyForcibly can wait on a pipe writer holding the stream lock.
        if (alive()) {
            process.toHandle().destroyForcibly();
        }
        boolean interrupted = false;
        while (true) {
            try {
                process.waitFor();
                drain.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
