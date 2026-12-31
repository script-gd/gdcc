package gd.script.gdcc.backend.c.build;

import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static gd.script.gdcc.backend.c.build.COptimizationLevel.DEBUG;
import static gd.script.gdcc.backend.c.build.COptimizationLevel.RELEASE;
import static gd.script.gdcc.backend.c.build.TargetPlatform.LINUX_RISCV64;
import static gd.script.gdcc.backend.c.build.TargetPlatform.LINUX_X86_64;
import static gd.script.gdcc.backend.c.build.TargetPlatform.MACOS_AARCH64;
import static gd.script.gdcc.backend.c.build.TargetPlatform.WEB_WASM32;
import static gd.script.gdcc.backend.c.build.TargetPlatform.WINDOWS_X86_64;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JustClangCompilerTest {
    private static final ToolResult OK = new ToolResult(0, true, "");
    private static final ToolResult ERROR = new ToolResult(1, true, "expected diagnostic");
    private static final ToolResult FATAL = new ToolResult(1, false, "broken input");

    @TempDir
    Path root;
    private Path source;
    private final Fake nativeTools = new Fake();
    private final JustClangSession session = new JustClangSession(() -> nativeTools);
    private final JustClangCompiler compiler = compiler(session);

    @BeforeEach
    void createSource() throws IOException {
        source = Files.writeString(root.resolve("a.c"), "int a;");
    }

    private static JustClangCompiler compiler(JustClangSession session) {
        return new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "test");
    }

    private CCompileResult build(Path project) {
        return compiler.compile(project, List.of(), List.of(source), "sample", DEBUG, LINUX_X86_64);
    }

    @Test
    void orderedInputsAndFlagsSurviveWarmAndPartialHits() throws Exception {
        var dirs = List.of(Files.createDirectory(root.resolve("include b")), Files.createDirectory(root.resolve("a")));
        var second = Files.writeString(root.resolve("b.c"), "int b;");
        var sources = List.of(second, source);
        var first = compiler.compile(root, dirs, sources, "sample", DEBUG, LINUX_X86_64);
        assertEquals("[gdcc] clang object cache: 0 hits, 2 misses", first.buildLog());
        assertEquals(List.of(root.resolve("libsample.so")), first.artifacts());
        assertEquals(sources, nativeTools.emits.stream().map(CompileRequest::source).toList());
        var request = nativeTools.emits.getFirst();
        assertEquals(Target.LINUX_X64, request.target());
        assertEquals(List.of("-std=c23", "-O0", "-Wno-macro-redefined", "-Wno-pointer-sign", "-fPIC",
                "-I" + dirs.getFirst(), "-I" + dirs.getLast()), request.arguments());
        assertEquals(List.of("-S"), nativeTools.links.getFirst().arguments());
        assertEquals("int b;int a;", Files.readString(first.artifacts().getFirst()));
        var warm = compiler.compile(root, dirs, sources, "sample", DEBUG, LINUX_X86_64, true);
        assertEquals("[gdcc] clang object cache: 2 hits, 0 misses", warm.buildLog());
        assertEquals(2, nativeTools.emits.size());
        assertEquals(List.of(), nativeTools.links.getLast().arguments());
        Files.writeString(second, "int c;");
        var edited = compiler.compile(root, dirs, sources, "sample", DEBUG, LINUX_X86_64);
        assertEquals("[gdcc] clang object cache: 1 hits, 1 misses", edited.buildLog());
        assertEquals("int c;int a;", Files.readString(edited.artifacts().getFirst()));
    }

    @Test
    void unavailableHostOrUnsupportedTargetNeverInvokesClang() {
        assertEquals(List.of(CCompilerKind.ZIG_CC), CProjectBuilder.availableCCompilerKinds(Map.of(
                CCompilerKind.JUSTCLANG, () -> session.isAvailable(LINUX_RISCV64), CCompilerKind.ZIG_CC, () -> true)));
        assertFalse(compiler.compile(root, List.of(), List.of(source), "test", DEBUG, LINUX_RISCV64).success());
        assertFalse(compiler.compile(root, List.of(), List.of(), "test", DEBUG, LINUX_X86_64).success());
        assertTrue(nativeTools.emits.isEmpty());
        assertTrue(nativeTools.links.isEmpty());
    }

    @Test
    void webEngineLoadFailureDoesNotSuggestUnsupportedZig() {
        var broken = compiler(new JustClangSession(() -> {
            throw new IOException("extraction");
        }));
        var result = broken.compile(root, List.of(), List.of(source), "test", DEBUG, WEB_WASM32);
        assertFalse(result.success());
        assertTrue(result.buildLog().contains("Cannot load JustClang"), result::buildLog);
        assertFalse(result.buildLog().contains("zig"), result::buildLog);
    }

    @Test
    void releaseUsesOnlyThinBitcodeAndNeverEnablesTheLinkerCache() {
        for (var target : List.of(LINUX_X86_64, MACOS_AARCH64, WINDOWS_X86_64)) {
            var result = compiler.compile(root, List.of(), List.of(source), "sample", RELEASE, target, true);
            assertTrue(result.success(), result::buildLog);
            var emit = nativeTools.emits.getLast();
            assertTrue(nativeTools.bitcode);
            assertTrue(emit.arguments().containsAll(List.of("-O2", "-flto=thin")));
            assertFalse(emit.arguments().contains("-O0"));
            assertEquals(!target.isWindows(), emit.arguments().contains("-fPIC"));
            var link = nativeTools.links.getLast();
            assertTrue(link.inputs().getFirst().toString().endsWith(".bc"));
            assertEquals(target.isWindows() ? List.of("/opt:lldlto=2") : target.isMacOS()
                                                                         ? List.of("--lto-O2", "-S", "-x") : List.of("--lto-O2"), link.arguments());
        }
    }

    @Test
    void windowsSymbolsRequireAFreshPdbAndNoImportLibrary() throws Exception {
        var pdb = Files.writeString(root.resolve("sample.pdb"), "stale");
        var result = compiler.compile(root, List.of(), List.of(source), "sample", RELEASE, WINDOWS_X86_64);
        assertFalse(result.success());
        assertFalse(Files.exists(pdb));
        assertTrue(nativeTools.emits.getFirst().arguments().containsAll(List.of("-g", "-gcodeview")));
        assertEquals(List.of("/opt:lldlto=2", "/debug", "/pdb:" + pdb), nativeTools.links.getFirst().arguments());
        var stripped = compiler.compile(root, List.of(), List.of(source), "sample", RELEASE, WINDOWS_X86_64, true);
        assertTrue(stripped.success());
        assertEquals(2, nativeTools.emits.size());
        assertFalse(nativeTools.emits.getLast().arguments().contains("-g"));
    }

    @Test
    void failedOpenCanBeRetriedAndSuccessfulOpenIsReused() {
        var attempts = new AtomicInteger();
        var retry = compiler(new JustClangSession(() -> {
            switch (attempts.incrementAndGet()) {
                case 1 -> throw new IOException("extraction");
                case 2 -> throw new UnsatisfiedLinkError("runtime");
                case 3 -> throw new IllegalStateException("configuration");
                default -> {
                    return nativeTools;
                }
            }
        }));
        for (var reason : List.of("extraction", "runtime", "configuration")) {
            var result = retry.compile(root, List.of(), List.of(source), "demo", DEBUG, LINUX_X86_64);
            assertFalse(result.success());
            assertTrue(result.buildLog().contains(reason));
            assertTrue(result.buildLog().contains("--backend zig"));
        }
        for (var base : List.of("one", "two")) {
            assertTrue(retry.compile(root, List.of(), List.of(source), base, DEBUG, LINUX_X86_64).success());
        }
        assertEquals(4, attempts.get());
    }

    @Test
    void compileFailureStopsBeforeLinkAndOnlyFatalFailureDisablesEngine() {
        nativeTools.emitResult = ERROR;
        var error = build(root);
        assertFalse(error.success());
        assertTrue(error.buildLog().contains(ERROR.diagnostics()));
        assertFalse(error.buildLog().contains("Command:"));
        nativeTools.emitResult = FATAL;
        var fatal = build(root);
        assertFalse(fatal.success());
        assertTrue(fatal.buildLog().contains("broken input"));
        assertTrue(fatal.buildLog().endsWith(JustClangSession.RESTART));
        assertFalse(session.isAvailable(LINUX_X86_64));
        assertTrue(build(root).buildLog().endsWith(JustClangSession.RESTART));
        assertEquals(2, nativeTools.emits.size());
        assertTrue(nativeTools.links.isEmpty());
    }

    @Test
    void fixingOneFailedUnitReusesAlreadySuccessfulUnits() throws Exception {
        var broken = Files.writeString(root.resolve("broken.c"), "bad");
        var sources = List.of(source, broken);
        nativeTools.afterEmit = () -> {
            if (nativeTools.emits.getLast().source().equals(broken)) {
                nativeTools.emitResult = ERROR;
            }
        };
        var failed = compiler.compile(root, List.of(), sources, "test", DEBUG, LINUX_X86_64);
        assertFalse(failed.success());
        assertTrue(nativeTools.links.isEmpty());
        nativeTools.afterEmit = () -> {};
        nativeTools.emitResult = OK;
        Files.writeString(broken, "int fixed;");
        var retry = compiler.compile(root, List.of(), sources, "test", DEBUG, LINUX_X86_64);
        assertTrue(retry.success(), retry::buildLog);
        assertEquals("[gdcc] clang object cache: 1 hits, 1 misses", retry.buildLog());
        assertEquals(List.of(source, broken, broken), nativeTools.emits.stream().map(CompileRequest::source).toList());
    }

    @Test
    void diskPressureAndDeletionErrorsPreserveOldOutput() throws Exception {
        var old = Files.writeString(root.resolve("libsample.so"), "previous");
        var low = new JustClangCompiler(session, Map.of(), _ -> (64L << 20) - 1);
        var result = low.compile(root, List.of(), List.of(source), "sample", DEBUG, LINUX_X86_64);
        assertFalse(result.success());
        assertTrue(result.buildLog().contains("64 MiB"));
        assertEquals("previous", Files.readString(old));
        Files.delete(old);
        Files.createDirectories(old.resolve("child"));
        assertFalse(build(root).success());
        assertTrue(nativeTools.links.isEmpty());
    }

    @Test
    void missingMetadataCannotReuseAnotherUnversionedCompilersBitcode() {
        var unversioned = new JustClangCompiler(session, Map.of(), _ -> 64L << 20, "unknown");
        for (var i = 0; i < 2; i++) {
            var result = unversioned.compile(root, List.of(), List.of(source), "sample", RELEASE, LINUX_X86_64);
            assertTrue(result.success(), result::buildLog);
            assertTrue(result.buildLog().startsWith("[gdcc] clang object cache unavailable this round:"));
        }
        assertEquals(2, nativeTools.emits.size());
        assertFalse(Files.exists(root.resolve("compiler-cache/justclang-obj")));
    }

    private Path onlyCacheEntry() throws IOException {
        try (var entries = Files.list(root.resolve("compiler-cache/justclang-obj"))) {
            var files = entries.toList();
            assertEquals(1, files.size());
            assertFalse(Files.exists(nativeTools.links.getFirst().inputs().getFirst()));
            return files.getFirst();
        }
    }

    @Test
    void unreadableHitIsRecompiledInsteadOfFailingTheLink() throws Exception {
        assertTrue(build(root).success());
        var cached = onlyCacheEntry();
        assumeTrue(Files.getFileAttributeView(cached, PosixFileAttributeView.class) != null);
        var permissions = Files.getPosixFilePermissions(cached);
        try {
            Files.setPosixFilePermissions(cached, Set.of());
            assumeTrue(!Files.isReadable(cached), "privileged user can still read the entry");
            var result = build(root);
            assertTrue(result.success(), result::buildLog);
            assertEquals(2, nativeTools.emits.size());
        } finally {
            Files.setPosixFilePermissions(cached, permissions);
        }
    }

    @Test
    void cancellationDuringDiskPreflightPreservesPreviousLibrary() throws Exception {
        var old = Files.writeString(root.resolve("libsample.so"), "previous");
        var interrupted = new JustClangCompiler(session, Map.of(), _ -> {
            Thread.currentThread().interrupt();
            return 64L << 20;
        });
        var result = interrupted.compile(root, List.of(), List.of(source), "sample", DEBUG, LINUX_X86_64);
        assertTrue(Thread.interrupted());
        assertEquals("Failed to run clang: interrupted", result.buildLog());
        assertTrue(nativeTools.links.isEmpty());
        assertEquals("previous", Files.readString(old));
    }

    @Test
    void cacheWriteFailureLinksPrivateObject() throws Exception {
        Files.writeString(root.resolve("compiler-cache"), "not a directory");
        var result = build(root);
        assertTrue(result.success(), result::buildLog);
        assertTrue(result.buildLog().startsWith("[gdcc] clang object cache unavailable this round:"));
        assertTrue(nativeTools.links.getFirst().inputs().getFirst().startsWith(root.resolve("obj/justclang")));
    }

    @Test
    void staleOutputCannotMaskMissingLinkOutput() throws Exception {
        var old = Files.writeString(root.resolve("libsample.so"), "old");
        nativeTools.writeLibrary = false;
        var result = build(root);
        assertFalse(result.success());
        assertFalse(Files.exists(old));
        assertTrue(result.artifacts().isEmpty());
    }

    @Test
    void onlyHitsAreRemovedWhenLinkInvalidatesEngine() throws Exception {
        assertTrue(build(root).success());
        var cached = onlyCacheEntry();
        var fresh = Files.writeString(root.resolve("new.c"), "int b;");
        nativeTools.linkResult = FATAL;
        var failed = compiler.compile(root, List.of(), List.of(source, fresh), "sample", DEBUG, LINUX_X86_64);
        assertTrue(failed.buildLog().endsWith(JustClangSession.RESTART), failed::buildLog);
        assertFalse(Files.exists(cached));
        var restarted = new Fake();
        var retry = compiler(new JustClangSession(() -> restarted))
                .compile(root, List.of(), List.of(source, fresh), "sample", DEBUG, LINUX_X86_64);
        assertTrue(retry.success(), retry::buildLog);
        assertEquals(List.of(source), restarted.emits.stream().map(CompileRequest::source).toList());
    }

    @Test
    void interruptionDuringNativeCompileStopsBeforeNextUnitOrLink() {
        nativeTools.afterEmit = Thread.currentThread()::interrupt;
        for (var files : List.of(List.of(source), List.of(source, source))) {
            var result = compiler.compile(root, List.of(), files, "sample", DEBUG, LINUX_X86_64);
            assertTrue(Thread.interrupted());
            assertEquals("Failed to run clang: interrupted", result.buildLog());
        }
        assertEquals(2, nativeTools.emits.size());
        assertTrue(nativeTools.links.isEmpty());
    }

    @Test
    void interruptionWaitingForProjectLockNeverStartsNativeWork() throws Exception {
        var lock = CProjectBuildLock.require(root);
        lock.lock();
        try {
            var task = new FutureTask<>(() -> build(root));
            var worker = Thread.ofPlatform().start(task);
            awaitWaiter(worker);
            worker.interrupt();
            assertEquals("Failed to run clang: interrupted", task.get(5, TimeUnit.SECONDS).buildLog());
            assertTrue(nativeTools.emits.isEmpty());
        } finally {
            lock.unlock();
        }
    }

    enum QueuedLink {CANCEL, INVALIDATE, RECOVERABLE}

    @ParameterizedTest
    @EnumSource(QueuedLink.class)
    void queuedLinkPreservesOutputUntilAdmitted(QueuedLink scenario) throws Exception {
        Files.createDirectory(root.resolve("shared-compiler-cache"));
        var a = Files.createDirectory(root.resolve("one"));
        var b = Files.createDirectory(root.resolve("two"));
        assertTrue(build(a).success());
        var old = Files.writeString(b.resolve("libsample.so"), "old");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        nativeTools.beforeLink = () -> {
            entered.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        nativeTools.linkResult = scenario == QueuedLink.INVALIDATE ? FATAL : ERROR;
        var first = new FutureTask<>(() -> build(a));
        Thread.ofPlatform().start(first);
        var second = new FutureTask<>(() -> build(b));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var waiter = Thread.ofPlatform().start(second);
            awaitWaiter(waiter);
            assertEquals("old", Files.readString(old));
            if (scenario == QueuedLink.CANCEL) {
                waiter.interrupt();
                assertEquals("Failed to run clang: interrupted", second.get(5, TimeUnit.SECONDS).buildLog());
            }
        } finally {
            release.countDown();
        }
        assertFalse(first.get(5, TimeUnit.SECONDS).success());
        var finished = second.get(5, TimeUnit.SECONDS);
        assertEquals(1, nativeTools.emits.size());
        if (scenario == QueuedLink.RECOVERABLE) {
            assertTrue(finished.success(), finished::buildLog);
            assertEquals("int a;", Files.readString(old));
        } else {
            assertFalse(finished.success());
            assertEquals(2, nativeTools.links.size());
            assertEquals("old", Files.readString(old));
        }
    }

    private static void awaitWaiter(Thread thread) throws InterruptedException {
        var deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (thread.getState() != Thread.State.WAITING && thread.isAlive() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertEquals(Thread.State.WAITING, thread.getState());
    }

    private static final class Fake implements JustClangEngine {
        final List<CompileRequest> emits = new ArrayList<>();
        final List<LinkRequest> links = new ArrayList<>();
        ToolResult emitResult = OK;
        ToolResult linkResult = OK;
        Runnable afterEmit = () -> {
        };
        Runnable beforeLink = () -> {
        };
        boolean writeLibrary = true;
        boolean bitcode;

        @Override
        public ToolResult emit(CompileRequest request, boolean bitcode) throws IOException {
            this.bitcode = bitcode;
            emits.add(request);
            Files.copy(request.source(), request.output());
            afterEmit.run();
            return emitResult;
        }

        @Override
        public ToolResult link(LinkRequest request) throws IOException {
            links.add(request);
            beforeLink.run();
            var result = linkResult;
            linkResult = OK;
            if (writeLibrary && result.succeeded()) {
                var data = new StringBuilder();
                for (var input : request.inputs()) {
                    data.append(Files.readString(input));
                }
                Files.writeString(request.output(), data);
            }
            return result;
        }
    }
}
