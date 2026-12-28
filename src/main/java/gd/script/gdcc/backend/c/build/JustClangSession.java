package gd.script.gdcc.backend.c.build;

import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;

import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;

/// One session per JVM. LLVM serializes calls internally, but its mutex cannot be interrupted.
/// Queue outside it and release between translation units so other projects can make progress.
final class JustClangSession {
    static final JustClangSession PROCESS = new JustClangSession(JustClangEngine::open);
    static final String RESTART = "The in-process Clang engine must be restarted; restart the GDCC server or process.";

    private final ReentrantLock lock = new ReentrantLock(true);
    private final Opener opener;
    private volatile JustClangEngine engine;
    private volatile boolean invalid;

    JustClangSession(Opener opener) {
        this.opener = opener;
    }

    boolean isAvailable(TargetPlatform host) {
        var target = host.justClangTarget();
        if (target == null || invalid) {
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

    ToolResult invoke(Call call) throws IOException, InterruptedException {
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
