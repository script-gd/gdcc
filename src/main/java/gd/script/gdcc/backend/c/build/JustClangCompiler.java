package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.util.GdccVersion;
import gd.script.justclang.AsyncifyOptions;
import gd.script.justclang.AsyncifyRequest;
import gd.script.justclang.CompileRequest;
import gd.script.justclang.LinkRequest;
import gd.script.justclang.OutputKind;
import gd.script.justclang.Target;
import gd.script.justclang.ToolResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// In-process Clang and LLD. A compiler is safe to share between projects; only the engine
/// and its failure state are process-wide. Cache accounting belongs to a single locked round.
public final class JustClangCompiler implements CCompiler {
    private static final String INTERRUPTED = "Failed to run clang: interrupted";
    private static final long MIN_LINK_SPACE = 64L << 20;

    private final JustClangSession session;
    private final Map<String, String> environment;
    private final DiskSpace space;
    private final String compilerVersion;

    public JustClangCompiler() {
        this(JustClangSession.PROCESS, System.getenv(), path -> Files.getFileStore(path).getUsableSpace());
    }

    JustClangCompiler(JustClangSession session, Map<String, String> environment, DiskSpace space) {
        this(session, environment, space, GdccVersion.current().justclang());
    }

    JustClangCompiler(JustClangSession session, Map<String, String> environment, DiskSpace space, String compilerVersion) {
        this.session = session;
        this.environment = environment;
        this.space = space;
        this.compilerVersion = compilerVersion;
    }

    interface DiskSpace {
        long usable(Path directory) throws IOException;
    }

    public static boolean supports(@NotNull TargetPlatform platform) {
        return platform.justClangTarget() != null;
    }

    public static boolean isAvailable() {
        final TargetPlatform host;
        try {
            host = TargetPlatform.getNativePlatform();
        } catch (IllegalStateException unsupportedHost) {
            return false;
        }
        return JustClangSession.PROCESS.isAvailable(host);
    }

    @Override
    public CCompileResult compile(@NotNull Path projectDir, @NotNull List<Path> includeDirs, @NotNull List<Path> cFiles,
                                  @NotNull String outputBaseName, @NotNull COptimizationLevel optimizationLevel,
                                  @NotNull TargetPlatform targetPlatform) {
        return compile(projectDir, includeDirs, cFiles, outputBaseName, optimizationLevel, targetPlatform, false);
    }

    @Override
    public CCompileResult compile(@NotNull Path projectDir, @NotNull List<Path> includeDirs, @NotNull List<Path> cFiles,
                                  @NotNull String outputBaseName, @NotNull COptimizationLevel optimizationLevel,
                                  @NotNull TargetPlatform targetPlatform, boolean stripNativeSymbols) {
        return compile(projectDir, includeDirs, cFiles, outputBaseName, optimizationLevel, targetPlatform,
                stripNativeSymbols, false, null);
    }

    @Override
    public CCompileResult compile(@NotNull Path projectDir, @NotNull List<Path> includeDirs, @NotNull List<Path> cFiles,
                                  @NotNull String outputBaseName, @NotNull COptimizationLevel optimizationLevel,
                                  @NotNull TargetPlatform targetPlatform, boolean stripNativeSymbols,
                                  boolean hasCoroutines, @Nullable WebCoroutineBudget webCoroutineBudget) {
        var target = targetPlatform.justClangTarget();
        if (target == null) {
            return failure("Unsupported Clang target " + targetPlatform + "; use --backend zig.");
        }
        if (cFiles.isEmpty()) {
            return failure("No C files to compile");
        }
        var directory = projectDir.toAbsolutePath().normalize();
        var projectLock = CProjectBuildLock.require(directory);
        try {
            session.prepare(!target.isWasm());
            projectLock.lockInterruptibly();
            try {
                var includes = includeDirs.stream().map(p -> p.toAbsolutePath().normalize()).toList();
                var round = new Round(directory, targetPlatform, target, includes,
                        optimizationLevel == COptimizationLevel.RELEASE, stripNativeSymbols,
                        hasCoroutines, webCoroutineBudget);
                return round.build(cFiles, outputBaseName);
            } finally {
                projectLock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(INTERRUPTED);
        } catch (IOException | RuntimeException | LinkageError e) {
            return failure(Thread.currentThread().isInterrupted() ? INTERRUPTED : "Failed to run clang: " + e.getMessage());
        }
    }

    private static CCompileResult failure(String message) {
        return new CCompileResult(false, message, List.of());
    }

    private static @NotNull List<String> compileFlags(@NotNull List<Path> includes, @NotNull TargetPlatform platform,
                                                      boolean thin, boolean strip, @Nullable WebCoroutineBudget budget) {
        var flags = new ArrayList<>(List.of("-std=c23", thin ? "-O2" : "-O0", "-Wno-macro-redefined", "-Wno-pointer-sign"));
        if (thin) {
            flags.add(Objects.requireNonNull(CLtoMode.THIN.cliFlag()));
        }
        if (!platform.isWindows()) {
            flags.add("-fPIC");
        } else if (!strip) {
            flags.addAll(List.of("-g", "-gcodeview"));
        }
        if (platform == TargetPlatform.WEB_WASM32) {
            flags.addAll(Objects.requireNonNullElse(budget, WebCoroutineBudget.DEFAULT).compileFlags());
        }
        for (var include : includes) {
            flags.add("-I" + include);
        }
        return List.copyOf(flags);
    }

    private static @NotNull List<String> linkFlags(@NotNull Target target, @Nullable Path pdb, boolean thin, boolean strip) {
        var flags = new ArrayList<String>();
        var family = target.family();
        if (thin) {
            // Do not enable LLD's disk cache: an unwritable cache can terminate the entire JVM.
            flags.add(family == Target.Family.WINDOWS ? "/opt:lldlto=2" : "--lto-O2");
        }
        flags.addAll(switch (family) {
            case WINDOWS -> pdb == null ? List.of() : List.of("/debug", "/pdb:" + pdb);
            // The Linux template supplies -s. LLD honors the last strip option, so -S keeps
            // the symbol table (not DWARF) for backtraces.
            case LINUX -> strip ? List.of() : List.of("-S");
            case MACOS -> strip ? List.of("-S", "-x") : List.of();
            case WASM -> List.of();
        });
        return flags;
    }

    private final class Round {
        private final Path directory;
        private final TargetPlatform platform;
        private final Target target;
        private final boolean thin;
        private final boolean strip;
        private final boolean asyncify;
        private final List<Path> temporaryFiles = new ArrayList<>();
        private final List<Path> includes;
        private final List<String> flags;
        private final Path root;
        private List<String> trees = List.of();
        private final CObjectCache cache;
        private final List<Path> hits = new ArrayList<>();
        private final StringBuilder diagnostics = new StringBuilder();
        private int misses;
        private @Nullable String cacheProblem;

        Round(Path directory, TargetPlatform platform, Target target, List<Path> includes, boolean thin, boolean strip,
              boolean hasCoroutines, @Nullable WebCoroutineBudget budget) {
            this.directory = directory;
            this.platform = platform;
            this.target = target;
            this.includes = includes;
            this.thin = thin;
            this.strip = strip;
            asyncify = target.isWasm() && hasCoroutines;
            flags = compileFlags(includes, platform, thin, strip, budget);
            cache = CObjectCache.justClang(flags, thin);
            root = CCompilerCacheRoot.resolve(directory, environment);
        }

        CCompileResult build(List<Path> sources, String base) throws InterruptedException {
            try {
                // A class-directory launch can lack generated metadata. Never share bitcode
                // between unrelated toolchains that both identify themselves as "unknown".
                if ("unknown".equals(compilerVersion)) {
                    cacheProblem = "unknown JustClang version";
                } else {
                    try {
                        trees = CObjectCache.hashIncludeTrees(includes);
                    } catch (IOException | RuntimeException e) {
                        cacheProblem = e.toString();
                    }
                }
                var inputs = new ArrayList<Path>();
                for (var source : sources) {
                    checkInterrupted();
                    inputs.add(compileUnit(source.toAbsolutePath().normalize(), inputs.size()));
                }
                checkInterrupted();
                var output = directory.resolve(platform.sharedLibraryFileName(base));
                var pdb = platform.isWindows() && !strip ? directory.resolve(base + ".pdb") : null;
                var flags = linkFlags(target, pdb, thin, strip);
                var linked = output;
                if (target.isWasm()) {
                    linked = temporaryFile(".wasm");
                    var allowed = Files.writeString(temporaryFile(".txt"), WasmSideModule.allowedSymbols());
                    flags.add("--export=gdextension_entry");
                    flags.add("--allow-undefined-file=" + allowed);
                    // Binaryen selects _mco_main by its name and strips names after the transform.
                    if (strip && !asyncify) {
                        flags.add("--strip-all");
                    }
                }
                var request = new LinkRequest(target, OutputKind.SHARED_LIBRARY, linked, inputs, flags);
                var result = session.invoke(engine -> link(engine, request, base));
                if (!result.canRunAgain()) {
                    // Corrupt hits can permanently poison LLD. Ordinary link errors must not
                    // remove shared inputs already selected by another project.
                    for (var hit : hits) {
                        try {
                            Files.deleteIfExists(hit);
                        } catch (IOException e) {
                            diagnostics.append("Cannot remove cached input: ").append(e).append('\n');
                        }
                    }
                }
                checkResult(result, "link");
                if (target.isWasm()) {
                    publishWasm(linked, output);
                    return new CCompileResult(true, log(), List.of(output));
                }
                if (platform.isWindows()) {
                    Files.deleteIfExists(directory.resolve(base + ".lib"));
                }
                var artifacts = pdb == null ? List.of(output) : List.of(output, pdb);
                for (var artifact : artifacts) {
                    checkOutput(artifact);
                }
                return new CCompileResult(true, log(), artifacts);
            } catch (IOException | RuntimeException | LinkageError e) {
                checkInterrupted();
                return failure(log() + "\nFailed to run clang: " + e.getMessage());
            } finally {
                for (var file : temporaryFiles) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException e) {
                        diagnostics.append("Cannot remove temporary file: ").append(e).append('\n');
                    }
                }
            }
        }

        private Path temporaryFile(String extension) throws IOException {
            var file = Files.createTempFile(directory, ".gdcc-", extension);
            temporaryFiles.add(file);
            return file;
        }

        private void publishWasm(Path linked, Path output) throws IOException, InterruptedException {
            checkOutput(linked);
            var candidate = linked;
            if (asyncify) {
                candidate = temporaryFile(".wasm");
                var options = AsyncifyOptions.builder().ignoreImports(true).ignoreIndirectCalls(true)
                        .addFunction("_mco_main").build();
                var request = new AsyncifyRequest(linked, candidate, options);
                var result = session.invoke(engine -> {
                    checkSpace();
                    return engine.asyncify(request);
                });
                checkResult(result, "Asyncify");
                if (result.diagnostics().lines().anyMatch(line ->
                        line.contains("_mco_main") && line.contains("non-existing function name"))) {
                    throw new IOException("Asyncify did not select _mco_main");
                }
                checkOutput(candidate);
            }
            WasmSideModule.check(Files.readAllBytes(candidate), asyncify);
            // Surface deferred write failures before replacing the previous module.
            try (var channel = FileChannel.open(candidate, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            for (var file : temporaryFiles) {
                if (!file.equals(candidate)) {
                    Files.deleteIfExists(file);
                }
            }
            checkInterrupted();
            Files.move(candidate, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temporaryFiles.clear();
        }

        private Path compileUnit(Path source, int index) throws IOException, InterruptedException {
            String key = null;
            if (cacheProblem == null) {
                try {
                    key = cache.requireKey(source, Files.readAllBytes(source), includes, trees,
                            compilerVersion, platform);
                    var hit = cache.findHit(root, key);
                    if (hit != null) {
                        hits.add(hit);
                        return hit;
                    }
                } catch (IOException | RuntimeException e) {
                    cacheProblem = e.toString();
                }
            }
            misses++;
            // Keep a private link input even when staging, fsync or atomic publication fails.
            // This also avoids sending native output to an unwritable shared cache.
            var scratch = target.isWasm() ? temporaryFile(cache.extension())
                    : Files.createDirectories(directory.resolve("obj/justclang")).resolve(index + cache.extension());
            Files.deleteIfExists(scratch);
            var request = new CompileRequest(target, source, scratch, flags);
            checkResult(session.invoke(engine -> engine.emit(request, thin)), "compile " + source);
            checkOutput(scratch);
            if (key != null && cacheProblem == null) {
                try {
                    var temp = cache.newTempObjectPath(root, key);
                    try {
                        Files.copy(scratch, temp, StandardCopyOption.REPLACE_EXISTING);
                        return cache.publish(root, key, temp);
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                } catch (IOException | RuntimeException e) {
                    cacheProblem = e.toString();
                }
            }
            return scratch;
        }

        private void checkSpace() throws IOException, InterruptedException {
            // LLD may SIGBUS when its memory-mapped output runs out of backing storage.
            if (space.usable(directory) < MIN_LINK_SPACE) {
                throw new IOException("Less than 64 MiB available for linking in " + directory);
            }
            // Filesystem queries may block. Honor a cancellation before deleting the last good build.
            checkInterrupted();
        }

        private ToolResult link(JustClangEngine engine, LinkRequest request, String base)
                throws IOException, InterruptedException {
            checkSpace();
            // LLD derives install names and PDB references from the final file name.
            Files.deleteIfExists(request.output());
            if (platform.isWindows()) {
                Files.deleteIfExists(directory.resolve(base + ".pdb"));
                Files.deleteIfExists(directory.resolve(base + ".lib"));
            }
            return engine.link(request);
        }

        private void checkResult(ToolResult result, String action) throws IOException, InterruptedException {
            checkInterrupted();
            if (!result.diagnostics().isBlank()) {
                diagnostics.append(result.diagnostics()).append('\n');
            }
            if (!result.canRunAgain()) {
                throw new IOException(JustClangSession.RESTART);
            }
            if (!result.succeeded()) {
                throw new IOException(action + " failed (exit " + result.exitCode() + ")");
            }
        }

        private String log() {
            var summary = cacheProblem == null ? ": " + hits.size() + " hits, " + misses + " misses"
                    : " unavailable this round: " + cacheProblem;
            return "[gdcc] clang object cache" + summary + (diagnostics.isEmpty() ? "" : "\n" + diagnostics);
        }
    }

    private static void checkOutput(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) == 0) {
            throw new IOException("Missing or empty output: " + file);
        }
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }
}
