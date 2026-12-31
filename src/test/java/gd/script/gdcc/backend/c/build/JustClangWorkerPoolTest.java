package gd.script.gdcc.backend.c.build;

import com.google.gson.Gson;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opentest4j.AssertionFailedError;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JustClangWorkerPoolTest {
    private static final ToolResult OK = new ToolResult(0, true, "");
    private final List<Process> started = new CopyOnWriteArrayList<>();
    private final AtomicReference<String> mode = new AtomicReference<>("ready");
    private JustClangWorkerPool pool;
    private JustClangSession session;
    @TempDir
    Path project;

    private Process start() throws IOException {
        var java = Path.of(System.getProperty("java.home"), "bin", File.separatorChar == '\\' ? "java.exe" : "java");
        var path = String.join(File.pathSeparator, JustClangWorker.location(JustClangTestPeer.class),
                JustClangWorker.location(JustClangProtocol.class), JustClangWorker.location(Target.class),
                JustClangWorker.location(Gson.class));
        var builder = new ProcessBuilder(java.toString(), "-cp", path, JustClangTestPeer.class.getName(),
                mode.getAndSet("ready"), project.toString());
        var process = builder.start();
        started.add(process);
        return process;
    }

    private void startPool(int count, Duration startup, Duration keepAlive) {
        pool = new JustClangWorkerPool(this::start, startup, keepAlive);
        session = new JustClangSession(() -> fail("parent engine should not open"), pool);
        assertEquals(count, session.configure(count));
    }

    private void startPool(int count) {
        startPool(count, Duration.ofSeconds(10), Duration.ofMinutes(5));
    }

    @AfterEach
    void close() {
        if (pool != null) {
            pool.close();
        }
        assertTrue(started.stream().noneMatch(Process::isAlive));
    }

    private ToolResult emit(String file) throws IOException, InterruptedException {
        var request = new CompileRequest(Target.LINUX_X64, project.resolve(file), project.resolve(file + ".o"));
        return session.invoke(engine -> engine.emit(request, false));
    }

    @Test
    void failedRoundDoesNotLaunchAWorkerForItsQueuedSibling() throws Exception {
        startPool(2);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var source = Files.writeString(project.resolve("fatal.c"), "broken");
        session.invoke(_ -> {
            var result = compiler.compile(project, List.of(), List.of(source, source),
                    "broken", COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
            assertFalse(result.success());
            assertTrue(result.buildLog().contains("fatal.c"), result::buildLog);
            assertEquals(2, started.size());
            return OK;
        });
    }

    @Test
    void cancellationAfterPartialDesktopLinkKeepsLibraryAndSymbols() throws Exception {
        startPool(2);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var source = Files.writeString(project.resolve("entry.c"), "int entry;");
        var dll = Files.writeString(project.resolve("partial.dll"), "old library");
        var pdb = Files.writeString(project.resolve("partial.pdb"), "old symbols");
        var task = new FutureTask<>(() -> compiler.compile(project, List.of(), List.of(source), "partial",
                COptimizationLevel.DEBUG, TargetPlatform.WINDOWS_X86_64));
        var owner = Thread.ofPlatform().start(task);
        try {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(project.resolve("partial.started")) && !task.isDone() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(Files.exists(project.resolve("partial.started")));
        } finally {
            owner.interrupt();
        }
        var result = task.get(5, TimeUnit.SECONDS);
        assertEquals("Failed to run clang: interrupted", result.buildLog());
        assertTrue(result.artifacts().isEmpty());
        assertEquals("old library", Files.readString(dll));
        assertEquals("old symbols", Files.readString(pdb));
        assertFalse(Files.exists(project.resolve("partial.lib")));
        try (var files = Files.list(project)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith(".gdcc-")));
        }
    }

    @ParameterizedTest
    @EnumSource(value = TargetPlatform.class, names = {"WINDOWS_X86_64", "MACOS_X86_64"})
    void desktopWorkerEmbedsFinalLibraryAndSymbolNames(TargetPlatform target) throws Exception {
        assumeTrue(JustClangCompiler.isAvailable());
        pool = new JustClangWorkerPool();
        pool.configure(2);
        session = new JustClangSession(() -> fail("unexpected local engine"), pool);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var source = Files.writeString(project.resolve("entry.c"), """
                #ifdef _WIN32
                __declspec(dllexport)
                #endif
                int gdextension_entry(void) { return 1; }
                """);
        var result = compiler.compile(project, List.of(), List.of(source), "desktop", COptimizationLevel.DEBUG, target);
        assertTrue(result.success(), result::buildLog);
        var library = result.artifacts().getFirst();
        var binary = Files.readAllBytes(library);
        var expected = target.isWindows() ? project.resolve("desktop.pdb").toAbsolutePath().normalize().toString()
                : "@rpath/libdesktop.dylib";
        assertReference(binary, target, expected);
        // Change only the in-memory metadata, preserving the basename and
        // avoiding the staging prefix so a substring check would still pass.
        var wrong = "other/" + Path.of(expected).getFileName();
        reference(binary, target).setString(0, wrong);
        assertEquals(wrong, reference(binary, target).getString(0));
        assertThrows(AssertionFailedError.class, () -> assertReference(binary, target, expected));
        if (target.isWindows()) {
            var pdb = project.resolve("desktop.pdb");
            assertEquals(List.of(library, pdb), result.artifacts());
            assertTrue(Files.size(pdb) > 0);
            assertFalse(Files.exists(project.resolve("desktop.lib")));
            var strip = compiler.compile(project, List.of(), List.of(source), "desktop",
                    COptimizationLevel.DEBUG, target, true);
            assertTrue(strip.success(), strip::buildLog);
            assertFalse(Files.exists(pdb));
        }
    }

    private static void assertReference(byte[] image, TargetPlatform target, String expected) {
        assertEquals(expected, reference(image, target).getString(0));
    }

    private static MemorySegment reference(byte[] image, TargetPlatform target) {
        if (target.isWindows()) {
            return PeExportReader.requireCodeViewPdbPath(image);
        }
        var binary = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0xfeedfacf, binary.getInt(0));
        var commands = binary.slice(32, binary.getInt(20)).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0, offset = 0; i < binary.getInt(16); i++) {
            var size = commands.getInt(offset + 4);
            assertTrue(size >= 8 && size <= commands.limit() - offset);
            if (commands.getInt(offset) == 0xd) { // LC_ID_DYLIB
                assertTrue(size >= 24);
                var name = commands.getInt(offset + 8);
                assertTrue(name >= 24 && name < size);
                return MemorySegment.ofArray(image).asSlice(32L + offset + name, size - name);
            }
            offset += size;
        }
        return fail("missing Mach-O LC_ID_DYLIB");
    }

    @Test
    void completedParallelUnitIsReusableAfterItsSiblingFails() throws Exception {
        startPool(2);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var good = Files.writeString(project.resolve("completed.c"), "int done;");
        var broken = Files.writeString(project.resolve("wait-error.c"), "bad");
        var result = compiler.compile(project, List.of(), List.of(broken, good), "test",
                COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
        assertFalse(result.success());
        assertTrue(result.buildLog().contains("wait-error.c"), result::buildLog);
        var retry = compiler.compile(project, List.of(), List.of(good), "test",
                COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
        assertTrue(retry.success(), retry::buildLog);
        assertTrue(retry.buildLog().contains("1 hits, 0 misses"), retry::buildLog);
    }

    @Test
    void fourProcessesCompileOneProjectAndPreserveSourceOrderOnHitsAndMisses() throws Exception {
        startPool(4);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var sources = List.of("b.c", "a.c", "空 格.c", "d.c", "e.c");
        var paths = sources.stream().map(project::resolve).toList();
        for (var path : paths) {
            Files.writeString(path, "int test;");
        }
        for (var summary : List.of("0 hits, 5 misses", "5 hits, 0 misses")) {
            var result = compiler.compile(project, List.of(), paths, "test",
                    COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
            assertTrue(result.success(), result::buildLog);
            assertTrue(result.buildLog().contains(summary), result::buildLog);
            assertEquals(String.join("", sources), Files.readString(result.artifacts().getFirst()));
            assertEquals(4, started.size());
        }
        var old = Files.writeString(project.resolve("libtest.so"), "previous");
        var failure = compiler.compile(project, List.of(), List.of(project.resolve("error.c"), paths.getFirst()),
                "test", COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
        assertFalse(failure.success());
        assertTrue(failure.buildLog().contains("error.c"), failure::buildLog);
        assertEquals("previous", Files.readString(old));
        try (var objects = Files.list(project.resolve("obj/justclang"))) {
            assertEquals(0, objects.count());
        }
    }

    @Test
    void queuedCallDoesNotExceedLimitAndExpansionAdmitsItDuringLocalCall() throws Exception {
        startPool(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        session = new JustClangSession(() -> {
            entered.countDown();
            try {
                assertTrue(release.await(15, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            throw new IOException("in-process engine unavailable");
        }, pool);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var local = executor.submit(() -> assertThrows(IOException.class, session::prepare));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(2, session.configure(2));
                var busy = new CountDownLatch(1);
                var first = executor.submit(() -> session.invoke(engine -> {
                    assertInstanceOf(JustClangWorker.class, engine);
                    busy.countDown();
                    assertTrue(release.await(15, TimeUnit.SECONDS));
                    return OK;
                }));
                assertTrue(busy.await(10, TimeUnit.SECONDS));
                var next = executor.submit(() -> emit("a.c"));
                assertThrows(TimeoutException.class, () -> next.get(200, TimeUnit.MILLISECONDS));
                assertEquals(1, started.size());
                assertEquals(3, session.configure(3));
                assertTrue(next.get(10, TimeUnit.SECONDS).succeeded());
                assertEquals(2, started.size());
                release.countDown();
                assertEquals(OK, first.get());
                assertTrue(local.get().getMessage().contains("in-process engine unavailable"));
                assertEquals(3, session.configure(1));
                assertEquals(3, session.configure(null));
                assertThrows(IllegalArgumentException.class, () -> session.configure(0));
                assertEquals(Integer.MAX_VALUE, session.configure(Integer.MAX_VALUE));
            } finally {
                release.countDown();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"fatal.c", "crash.c", "sequence.c", "oversize.c"})
    void onlyInvalidWorkersAreReplaced(String failure) throws Exception {
        startPool(2);
        assertFalse(emit("error.c").succeeded());
        var worker = started.getFirst();
        assertTrue(worker.isAlive());
        if (failure.equals("fatal.c")) {
            assertFalse(emit(failure).canRunAgain());
        } else {
            assertThrows(IOException.class, () -> emit(failure));
        }
        assertFalse(worker.isAlive());
        assertTrue(emit("ok.c").succeeded());
        assertEquals(2, started.size());
    }

    @Test
    void canceledRoundReapsEveryWriterBeforeUnlockAndCleanup() throws Exception {
        startPool(2);
        var compiler = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
        var sources = List.of(project.resolve("hang.c"), project.resolve("hang2.c"));
        for (var source : sources) {
            Files.writeString(source, "int test;");
        }
        var compile = new FutureTask<>(() -> {
            var result = compiler.compile(project, List.of(), sources, "test",
                    COptimizationLevel.DEBUG, TargetPlatform.LINUX_X86_64);
            assertTrue(Thread.currentThread().isInterrupted());
            return result;
        });
        var owner = Thread.ofPlatform().start(compile);
        try {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            for (var source : sources) {
                var marker = project.resolve(source.getFileName() + ".started");
                while (!Files.exists(marker) && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertTrue(Files.exists(marker));
            }
            assertEquals(2, started.size());
            var info = new CProjectInfo("locked", GodotVersion.V480, project, COptimizationLevel.DEBUG,
                    TargetPlatform.LINUX_X86_64, CCompilerKind.JUSTCLANG);
            var builder = new CProjectBuilder(compiler, Map.of());
            var init = new FutureTask<>(() -> assertThrows(InterruptedIOException.class, () -> builder.initProject(info)));
            var waiter = Thread.ofPlatform().start(init);
            try {
                assertThrows(TimeoutException.class, () -> init.get(200, TimeUnit.MILLISECONDS));
                assertFalse(Files.exists(project.resolve("include")));
            } finally {
                waiter.interrupt();
            }
            init.get(5, TimeUnit.SECONDS);
        } finally {
            owner.interrupt();
        }
        var result = compile.get(5, TimeUnit.SECONDS);
        assertFalse(result.success());
        assertEquals("Failed to run clang: interrupted", result.buildLog());
        assertTrue(started.stream().noneMatch(Process::isAlive));
        assertFalse(Files.exists(project.resolve("libtest.so")));
        try (var objects = Files.list(project.resolve("obj/justclang"))) {
            assertEquals(0, objects.count());
        }
    }

    @Test
    void cancellationReapsOnlyTheOccupiedWorker() throws Exception {
        startPool(2);
        var task = new FutureTask<>(() -> {
            assertThrows(IOException.class, () -> emit("hang.c"));
            return Thread.currentThread().isInterrupted();
        });
        var thread = Thread.ofPlatform().start(task);
        try {
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(project.resolve("hang.c.o")) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertTrue(Files.exists(project.resolve("hang.c.o")));
            assertTrue(emit("ok.c").succeeded());
        } finally {
            thread.interrupt();
        }
        assertTrue(task.get(5, TimeUnit.SECONDS));
        assertFalse(started.getFirst().isAlive());
        assertTrue(started.getLast().isAlive());
        assertTrue(emit("next.c").succeeded());
        assertEquals(2, started.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"incompatible", "timeout"})
    void badOrLateStartupDoesNotPrepareLinkOutput(String scenario) {
        startPool(2, Duration.ofSeconds(1), Duration.ofMinutes(5));
        mode.set(scenario);
        assertThrows(IOException.class, () -> session.invoke(_ -> fail("not ready")));
        assertFalse(started.getFirst().isAlive());
    }

    @Test
    void reapingIdleWorkersDoesNotResetLimit() throws Exception {
        startPool(4, Duration.ofSeconds(10), Duration.ofMillis(100));
        assertTrue(emit("first.c").succeeded());
        assertTrue(started.getFirst().waitFor(5, TimeUnit.SECONDS));
        assertEquals(4, session.configure(1));
        assertTrue(emit("second.c").succeeded());
        assertEquals(2, started.size());
    }
}
