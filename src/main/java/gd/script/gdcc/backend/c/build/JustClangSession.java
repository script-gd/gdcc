package gd.script.gdcc.backend.c.build;

import gd.script.justclang.CompileRequest;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/// The production session routes each native operation independently. Injected engines
/// stay local and serialized, irrespective of process-wide configuration.
final class JustClangSession {
    static final JustClangSession PROCESS = new JustClangSession(JustClangEngine::open, new JustClangWorkerPool());
    static final String RESTART = "The in-process Clang engine must be restarted; restart the GDCC server or process.";

    private final ReentrantLock lock = new ReentrantLock(true);
    private final Opener opener;
    private final @Nullable JustClangWorkerPool pool;
    private volatile JustClangEngine engine;
    private volatile boolean invalid;

    JustClangSession(Opener opener) {
        this(opener, null);
    }

    JustClangSession(Opener opener, @Nullable JustClangWorkerPool pool) {
        this.opener = opener;
        this.pool = pool;
    }

    int configure(@Nullable Integer requested) {
        return pool == null ? 1 : pool.configure(requested);
    }

    String restartMessage() {
        return configure(null) == 1 ? RESTART : "JustClang worker invalidated; retry the build.";
    }

    boolean isAvailable(TargetPlatform host) {
        var target = host.justClangTarget();
        if (target == null || (invalid && configure(null) == 1)) {
            return false;
        }
        var library = switch (target.family()) {
            case LINUX -> "libjustclang.so.xz";
            case MACOS -> "libjustclang.dylib.xz";
            case WINDOWS -> "justclang.dll.xz";
            case WASM -> null; // A cross-compilation target, never a JNI host.
        };
        // Class.getResource is scoped to the owning module on the module path.
        return library != null && Target.class.getResource("/META-INF/justclang/native/" + target.id() + "/" + library) != null;
    }

    void prepare() throws IOException, InterruptedException {
        prepare(false);
    }

    void prepare(boolean suggestZig) throws IOException, InterruptedException {
        if (pool != null) {
            pool.prepare(this, suggestZig);
        } else {
            prepareLocal(suggestZig);
        }
    }

    void prepareLocal(boolean suggestZig) throws IOException, InterruptedException {
        if (invalid) {
            throw new IOException(RESTART);
        }
        if (engine != null) {
            return;
        }
        lock.lockInterruptibly();
        try {
            // Only successful opens are retained: missing libraries or an unwritable extraction
            // directory may be fixed between requests to the same server.
            if (engine == null) {
                engine = opener.open();
            }
        } catch (IOException | RuntimeException | LinkageError e) {
            var hint = suggestZig ? "Check the installation or use --backend zig." : "Check the installation.";
            throw new IOException("Cannot load JustClang: " + e + ". " + hint, e);
        } finally {
            lock.unlock();
        }
    }

    /// Results retain source order, with null entries only for work skipped after
    /// another unit failed. No task may outlive the project lock, even on interrupt.
    void emitAll(List<CompileRequest> units, boolean thin, ToolResult[] results) throws IOException, InterruptedException {
        var lanes = Math.min(configure(null), units.size());
        if (pool == null || lanes <= 1) {
            for (int i = 0; i < units.size(); i++) {
                var unit = units.get(i);
                var result = invoke(engine -> engine.emit(unit, thin));
                results[i] = result;
                if (!result.succeeded() || !result.canRunAgain() || Thread.currentThread().isInterrupted()) {
                    break;
                }
            }
            return;
        }

        var next = new AtomicInteger();
        var stopped = new AtomicBoolean();
        Callable<Void> dispatch = () -> {
            try {
                while (!stopped.get()) {
                    int index = next.getAndIncrement();
                    if (index >= units.size()) {
                        break;
                    }
                    results[index] = pool.invoke(engine -> engine.emit(units.get(index), thin), this, stopped);
                }
                return null;
            } catch (CancellationException canceled) {
                if (stopped.get()) {
                    return null;
                }
                stopped.set(true);
                throw canceled;
            } catch (IOException | InterruptedException | RuntimeException | Error failure) {
                stopped.set(true);
                throw failure;
            }
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var task : executor.invokeAll(Collections.nCopies(lanes, dispatch))) {
                task.get();
            }
        } catch (ExecutionException e) {
            if (e.getCause() instanceof InterruptedException interrupted) {
                throw interrupted;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IOException(e.getCause().getMessage(), e.getCause());
        }
    }

    ToolResult invoke(Call call) throws IOException, InterruptedException {
        return pool == null ? invokeLocal(call) : pool.invoke(call, this, null);
    }

    ToolResult invokeLocal(Call call) throws IOException, InterruptedException {
        lock.lockInterruptibly();
        try {
            // Never prepare link outputs until both checks pass. A waiter can outlive the
            // engine that was healthy when it looked up its cached inputs.
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            if (invalid) {
                throw new IOException(RESTART);
            }
            var result = call.run(engine);
            invalid = !result.canRunAgain();
            return result;
        } finally {
            lock.unlock();
        }
    }

    interface Opener {
        JustClangEngine open() throws IOException;
    }

    interface Call {
        ToolResult run(JustClangEngine engine) throws IOException, InterruptedException;
    }
}
