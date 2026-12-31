package gd.script.gdcc.backend.c.build;

import gd.script.justclang.ToolResult;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/// No internal job queue: callers wait interruptibly for capacity. The same permit
/// covers an in-process call during growth, process startup, and failed-worker cleanup.
final class JustClangWorkerPool implements AutoCloseable {
    private final Semaphore permits = new Semaphore(1, true);
    private final ArrayDeque<Idle> idle = new ArrayDeque<>();
    private final Set<JustClangWorker> workers = new HashSet<>();
    private final Launcher launcher;
    private final Duration startup;
    private final Duration keepAlive;
    private ScheduledExecutorService reaper;
    private Thread shutdownHook;
    private int limit;
    private boolean closed;
    private int failures;
    private long lastFailure;

    interface Launcher {
        Process start() throws IOException;
    }

    private record Idle(JustClangWorker worker, long since) {
    }

    JustClangWorkerPool() {
        this(() -> JustClangWorker.command().start(), Duration.ofMinutes(2), Duration.ofMinutes(5));
    }

    JustClangWorkerPool(Launcher launcher, Duration startup, Duration keepAlive) {
        this.launcher = launcher;
        this.startup = startup;
        this.keepAlive = keepAlive;
    }

    synchronized int configure(@Nullable Integer requested) {
        if (limit == 0 || requested != null) {
            int desired = requested == null ? JustClangProcesses.defaultLimit() : JustClangProcesses.requireValid(requested);
            if (desired > limit) {
                permits.release(desired - Math.max(1, limit));
                limit = desired;
            }
        }
        return limit;
    }

    void prepare(JustClangSession session, boolean suggestZig) throws IOException, InterruptedException {
        if (configure(null) > 1) {
            return;
        }
        permits.acquire();
        try {
            if (configure(null) == 1) {
                session.prepareLocal(suggestZig);
            }
        } finally {
            permits.release();
        }
    }

    ToolResult invoke(JustClangSession.Call call, JustClangSession session, @Nullable AtomicBoolean stopped)
            throws IOException, InterruptedException {
        permits.acquire();
        try {
            if (configure(null) == 1) {
                return session.invokeLocal(call);
            }
            var worker = borrow(stopped);
            boolean invalid = false;
            try {
                worker.prepare(startup);
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                checkRunning(stopped);
                var result = call.run(worker);
                invalid = !result.canRunAgain();
                if (stopped != null && !result.succeeded()) {
                    stopped.set(true);
                }
                return result;
            } finally {
                release(worker, invalid);
            }
        } catch (CancellationException canceled) {
            throw canceled;
        } catch (IOException | InterruptedException | RuntimeException | Error failure) {
            // Mark failure before returning capacity to another lane of this round.
            if (stopped != null) {
                stopped.set(true);
            }
            throw failure;
        } finally {
            permits.release();
        }
    }

    private static void checkRunning(@Nullable AtomicBoolean stopped) {
        if (stopped != null && stopped.get()) {
            throw new CancellationException();
        }
    }

    private synchronized JustClangWorker borrow(@Nullable AtomicBoolean stopped) throws IOException {
        checkRunning(stopped);
        if (closed) {
            throw new IOException("JustClang worker pool closed");
        }
        while (!idle.isEmpty()) {
            var worker = idle.removeLast().worker();
            if (worker.alive()) {
                return worker;
            }
            discard(worker);
        }
        if (failures >= 3 && System.nanoTime() - lastFailure < TimeUnit.SECONDS.toNanos(1)) {
            throw new IOException("Repeated JustClang worker failures; try again shortly");
        }
        if (reaper == null) {
            shutdownHook = new Thread(this::close, "JustClang shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            reaper = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("JustClang idle reaper").factory());
            var period = Math.min(keepAlive.toMillis(), TimeUnit.SECONDS.toMillis(30));
            reaper.scheduleWithFixedDelay(this::reap, period, period, TimeUnit.MILLISECONDS);
        }
        try {
            var worker = new JustClangWorker(launcher.start());
            workers.add(worker);
            return worker;
        } catch (IOException e) {
            recordFailure();
            throw e;
        }
    }

    private synchronized void release(JustClangWorker worker, boolean invalid) {
        if (closed || invalid || !worker.alive()) {
            discard(worker);
            if (!Thread.currentThread().isInterrupted()) {
                recordFailure();
            }
        } else {
            failures = 0;
            idle.addLast(new Idle(worker, System.nanoTime()));
        }
    }

    private void recordFailure() {
        failures++;
        lastFailure = System.nanoTime();
    }

    private void discard(JustClangWorker worker) {
        worker.close();
        workers.remove(worker);
    }

    private synchronized void reap() {
        while (!idle.isEmpty() && System.nanoTime() - idle.getFirst().since() >= keepAlive.toNanos()) {
            discard(idle.removeFirst().worker());
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (reaper != null) {
            reaper.shutdownNow();
            if (Thread.currentThread() != shutdownHook) {
                try {
                    Runtime.getRuntime().removeShutdownHook(shutdownHook);
                } catch (IllegalStateException ignored) {
                    // Shutdown has already started.
                }
            }
        }
        workers.forEach(JustClangWorker::close);
        workers.clear();
        idle.clear();
    }
}
