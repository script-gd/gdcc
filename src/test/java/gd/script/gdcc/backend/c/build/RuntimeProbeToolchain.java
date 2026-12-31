package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.util.ZigTestUtil;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/// Host executable probes share their sources, defines and include paths across the embedded
/// compiler and the two command-line toolchains.
///
/// The tinycc leg links `-lm -lpthread` on Linux (tcc resolves host libc/CRT through its
/// configured multiarch paths — the host dev-package dependency is a documented tcc backend
/// difference) and nothing extra on Windows, where the runtime archive's startup objects and the
/// bundled import definitions cover CRT/Win32. Executables get the `.exe` suffix on Windows.
final class RuntimeProbeToolchain {
    static final Path GODOT_INCLUDE_DIR = Path.of("src/main/c/codegen/include_451/godot").toAbsolutePath().normalize();
    static final Path GDCC_INCLUDE_DIR = Path.of("src/main/c/codegen/include_common/gdcc").toAbsolutePath().normalize();

    private static final Duration COMPILE_TIMEOUT = Duration.ofSeconds(180);
    private static final Duration RUN_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(10);
    /// The one-time zig runtime-artifact generation can take many minutes on a loaded host
    /// (see [RuntimeProbeToolchain#warmZigRuntimeCache]), far beyond [COMPILE_TIMEOUT].
    private static final Duration WARMUP_TIMEOUT = Duration.ofMinutes(10);

    /// Serializes the zig cache warm-up so concurrent probe rounds pay the generation once.
    private static final Object zigWarmupLock = new Object();
    private static volatile boolean zigCacheWarmed;

    private final boolean tcc;
    private final @Nullable Path binary;
    /// `-B` runtime root for the tcc leg; null keeps the compiler's built-in search paths.
    private final @Nullable Path runtimeRoot;

    private RuntimeProbeToolchain(boolean tcc, @Nullable Path binary, @Nullable Path runtimeRoot) {
        this.tcc = tcc;
        this.binary = binary;
        this.runtimeRoot = runtimeRoot;
    }

    /// The zig baseline leg, or null when no zig is discoverable on this host.
    static @Nullable RuntimeProbeToolchain zig() {
        var zig = ZigUtil.findZig();
        return zig == null ? null : new RuntimeProbeToolchain(false, zig, null);
    }

    /// The tinycc leg, or null when no patched CLI work tree is available (see
    /// [TinyCcCliTestSupport#findTinyCcCli]).
    static @Nullable RuntimeProbeToolchain tcc() {
        var cli = TinyCcCliTestSupport.findTinyCcCli();
        if (cli == null) {
            return null;
        }
        return new RuntimeProbeToolchain(true, cli, TinyCcCliTestSupport.resolveRuntimeRoot(cli));
    }

    static @NotNull RuntimeProbeToolchain clang() {
        assumeTrue(TargetPlatform.getNativePlatform() != TargetPlatform.WINDOWS_AARCH64
                && JustClangCompiler.isAvailable());
        return new RuntimeProbeToolchain(false, null, null);
    }

    boolean isTcc() {
        return tcc;
    }

    @NotNull String label() {
        return binary == null ? "clang" : tcc ? "tcc" : "zig";
    }

    /// Compiles `source` plus the given runtime TUs into one executable, runs it, and returns the
    /// run result. A compile/link failure fails the test immediately with the full command and
    /// compiler output; the caller asserts on the run's exit code and output.
    @NotNull ProbeRun compileLinkAndRun(
            @NotNull Path workDir,
            @NotNull String probeName,
            @NotNull String source,
            @NotNull List<Path> runtimeSources,
            @NotNull List<String> extraDefines
    ) throws IOException, InterruptedException {
        var baseName = probeName + "_" + label();
        var probeSource = workDir.resolve(baseName + ".c");
        Files.writeString(probeSource, source, StandardCharsets.UTF_8);
        var executable = workDir.resolve(baseName + (isWindowsHost() ? ".exe" : ""));

        var common = new ArrayList<>(List.of("-D_DEFAULT_SOURCE", "-I" + GODOT_INCLUDE_DIR, "-I" + GDCC_INCLUDE_DIR));
        for (var define : extraDefines) {
            common.add("-D" + define);
        }
        if (binary == null) {
            var sources = new ArrayList<>(List.of(probeSource));
            sources.addAll(runtimeSources);
            buildExecutable(executable, sources, common);
            return runProcess(List.of(executable.toString()), RUN_TIMEOUT, null);
        }
        var command = new ArrayList<String>();
        command.add(binary.toString());
        if (!tcc) {
            command.add("cc");
            command.add("-std=c23");
        } else {
            if (runtimeRoot != null) {
                command.add("-B");
                command.add(runtimeRoot.toString());
            }
            command.add("-std=c11");
        }
        command.addAll(common);
        command.add(probeSource.toString());
        for (var runtimeSource : runtimeSources) {
            command.add(runtimeSource.toString());
        }
        if (tcc && !isWindowsHost()) {
            command.add("-lm");
            command.add("-lpthread");
        }
        command.add("-o");
        command.add(executable.toString());
        if (!tcc) {
            ZigTestUtil.addMacosNativeTarget(command);
            warmZigRuntimeCache(workDir);
        }

        var build = runProcess(command, COMPILE_TIMEOUT, null);
        assertEquals(0, build.exitCode(), build::diagnostic);
        return runProcess(List.of(executable.toString()), RUN_TIMEOUT, null);
    }

    private static void buildExecutable(Path executable, List<Path> sources, List<String> common)
            throws IOException, InterruptedException {
        var session = JustClangSession.PROCESS;
        session.prepare();
        var target = Objects.requireNonNull(TargetPlatform.getNativePlatform().justClangTarget());
        var flags = new ArrayList<>(List.of("-std=c23", "-O0", "-Wno-macro-redefined", "-Wno-pointer-sign"));
        flags.addAll(common);
        var objects = new ArrayList<Path>();
        for (var source : sources) {
            var object = executable.resolveSibling(executable.getFileName() + "." + objects.size() + ".o");
            var request = new CompileRequest(target, source, object, flags);
            var result = session.invoke(engine -> engine.emit(request, false));
            assertTrue(result.succeeded() && result.canRunAgain(), result::diagnostics);
            objects.add(object);
        }
        var link = new LinkRequest(target, OutputKind.EXECUTABLE, executable, objects);
        var result = session.invoke(engine -> engine.link(link));
        assertTrue(result.succeeded() && result.canRunAgain(), result::diagnostics);
    }

    /// zig generates the target runtime (compiler_rt archive, CRT objects, import libraries —
    /// tens of megabytes) into the global cache the first time a host-target `zig cc` links
    /// against a cold cache. CI restores a `~/AppData/Local/zig` snapshot that can predate
    /// those artifacts, so whichever probe compiles first in a run pays that generation under
    /// full machine load — minutes on a busy Windows runner, well past [COMPILE_TIMEOUT].
    /// Pay it once per test worker here under a dedicated generous budget, with the same flag
    /// profile as the real compile, so every actual probe lands on a warm cache and keeps the
    /// tight per-compile deadline for genuine hangs. A warm-up that times out or fails is a
    /// real toolchain problem and fails the calling test just like a probe compile would.
    private void warmZigRuntimeCache(@NotNull Path workDir) throws IOException, InterruptedException {
        if (zigCacheWarmed) {
            return;
        }
        synchronized (zigWarmupLock) {
            if (zigCacheWarmed) {
                return;
            }
            var warmupSource = workDir.resolve("zig_cache_warmup.c");
            Files.writeString(warmupSource, "int main(void) { return 0; }\n", StandardCharsets.UTF_8);
            var warmupExe = workDir.resolve("zig_cache_warmup" + (isWindowsHost() ? ".exe" : ""));
            var command = new ArrayList<String>();
            command.add(binary.toString());
            command.add("cc");
            command.add("-std=c23");
            command.add("-D_DEFAULT_SOURCE");
            command.add("-I" + GODOT_INCLUDE_DIR);
            command.add("-I" + GDCC_INCLUDE_DIR);
            command.add(warmupSource.toString());
            command.add("-o");
            command.add(warmupExe.toString());
            ZigTestUtil.addMacosNativeTarget(command);
            var warm = runProcess(command, WARMUP_TIMEOUT, null);
            assertEquals(0, warm.exitCode(), warm::diagnostic);
            zigCacheWarmed = true;
        }
    }

    /// Runs a process to completion with a hard deadline. Output goes to a temporary FILE (merged
    /// stdout/stderr) instead of a pipe + reader thread: after the process is reaped the file is
    /// complete, so there is no reader to strand and no cross-thread `close()` cancellation
    /// question (Linux does not guarantee that closing a pipe fd wakes a blocked native read; a
    /// grandchild holding the pipe could then outlive the whole cleanup path). A timeout or
    /// interruption destroys the child forcibly and converges it before this method returns,
    /// fails or propagates — no probe/compiler process can outlive its test (on Windows a survivor
    /// would also keep the temporary directory's DLLs locked). Interrupts are deferred through
    /// cleanup, restored, and the original [InterruptedException] then propagates.
    static @NotNull ProbeRun runProcess(@NotNull List<String> command, @NotNull Duration timeout, @Nullable Path workingDirectory)
            throws IOException, InterruptedException {
        return runProcess(command, timeout, workingDirectory, null);
    }

    static @NotNull ProbeRun runGodot(@NotNull List<String> command, @NotNull Duration timeout, @NotNull Path project)
            throws IOException, InterruptedException {
        return runProcess(command, timeout, project, project.resolve(".home"));
    }

    private static @NotNull ProbeRun runProcess(List<String> command, Duration timeout, @Nullable Path workingDirectory,
                                               @Nullable Path godotHome) throws IOException, InterruptedException {
        var outputFile = Files.createTempFile("gdcc-probe-", ".log");
        try {
            var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(outputFile.toFile());
            if (workingDirectory != null) {
                builder.directory(workingDirectory.toFile());
            }
            if (godotHome != null) {
                GodotProjectFixture.isolateUser(builder, godotHome);
            }
            var process = builder.start();
            final boolean exited;
            try {
                exited = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                // Cancel path: kill + reap the child, then restore the status and let the original
                // exception propagate.
                process.destroyForcibly();
                awaitProcessQuietly(process);
                Thread.currentThread().interrupt();
                throw e;
            }
            if (!exited) {
                process.destroyForcibly();
                // The kill is only a request; the reap must be confirmed before the timeout
                // failure can be trusted not to leak anything.
                if (!awaitProcessQuietly(process)) {
                    fail("process did not die within " + CLEANUP_TIMEOUT + " after destroyForcibly:\n" + String.join(" ", command));
                }
                fail("process did not exit within " + timeout + ":\n" + String.join(" ", command) + "\n" + Files.readString(outputFile, StandardCharsets.UTF_8));
            }
            return new ProbeRun(command, process.exitValue(), Files.readString(outputFile, StandardCharsets.UTF_8));
        } finally {
            // Best-effort log cleanup that can never replace the process outcome: on Windows a
            // surviving descendant holding the inherited file handle makes deletion fail, and an
            // IOException here must not mask the round's result. The file then stays for the OS
            // temp sweeper (deleteOnExit is only a JVM-lifetime backstop, not a guarantee).
            try {
                Files.deleteIfExists(outputFile);
            } catch (IOException cleanupFailure) {
                outputFile.toFile().deleteOnExit();
            }
        }
    }

    /// Waits for the child to die, swallowing (and re-asserting afterwards) interrupts so a
    /// cleanup round cannot be abandoned mid-reap.
    private static boolean awaitProcessQuietly(@NotNull Process process) {
        var deadline = System.nanoTime() + CLEANUP_TIMEOUT.toNanos();
        var interrupted = false;
        try {
            while (true) {
                var remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    return process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static boolean isWindowsHost() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /// One process invocation: the command line, its exit code and the merged stdout/stderr text.
    record ProbeRun(@NotNull List<String> command, int exitCode, @NotNull String output) {
        String diagnostic() {
            return String.join(" ", command) + "\n" + output;
        }

        /// Output lines with CR/LF normalized, so assertions compare equal on Windows hosts where
        /// the C runtime translates `\n` to `\r\n` on text streams.
        @NotNull List<String> outputLines() {
            return output.replace("\r\n", "\n").lines().toList();
        }
    }
}
