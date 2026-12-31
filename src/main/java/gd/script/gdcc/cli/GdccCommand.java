package gd.script.gdcc.cli;

import dev.superice.gdparser.frontend.ast.ClassNameStatement;
import gd.script.gdcc.api.API;
import gd.script.gdcc.api.CompileOptions;
import gd.script.gdcc.api.CompileResult;
import gd.script.gdcc.api.CompileTaskEvent;
import gd.script.gdcc.api.CompileTaskSnapshot;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.GdextensionMetadataFile;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.exception.CliLockException;
import gd.script.gdcc.exception.GdccException;
import gd.script.gdcc.exception.GdccPublishException;
import gd.script.gdcc.frontend.FrontendClassNameContract;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.logger.GdccLogger;
import gd.script.gdcc.util.ConsoleOutputUtil;
import gd.script.gdcc.util.FileLockGuard;
import gd.script.gdcc.util.GdccVersion;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.IVersionProvider;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

@Command(
        name = "gdcc",
        mixinStandardHelpOptions = true,
        versionProvider = GdccCommand.VersionProvider.class,
        description = "Compile GDScript/GD3 sources into a GDCC module, or a whole Godot project when one project.godot is passed."
)
public final class GdccCommand implements Callable<Integer> {
    static final int EXIT_COMPILE_FAILED = 1;
    static final int EXIT_USAGE = 2;
    static final int EXIT_INTERRUPTED = 130;
    private static final long POLL_INTERVAL_MILLIS = 10;

    /// Lock guarding the `-o` work directory (both modes) against concurrent gdcc runs.
    private static final String OUTPUT_LOCK_FILE_NAME = ".gdcc.lock";
    /// Per-project lock guarding `bin/` publishes across different `-o` work directories.
    private static final String PUBLISH_LOCK_FILE_NAME = "publish.lock";

    private final @NotNull API api;
    private final @NotNull GdScriptParserService parserService;
    private final @NotNull PrintWriter out;
    private final @NotNull PrintWriter err;

    @Parameters(
            index = "0..*",
            arity = "1..*",
            paramLabel = "files",
            description = "GDScript .gd source files to compile into one module, or one project.godot " +
                    "to compile the whole project (auto-discovered .gd3 plus any listed .gd files)."
    )
    List<Path> files = new ArrayList<>();

    @Option(
            names = {"-o", "--output"},
            paramLabel = "<output>",
            description = "Output target path. Defaults to input filenames without .gd suffixes joined by underscores in file mode. " +
                    "In project mode this selects the internal build directory (default .godot/gdcc/cli/<project-identity>/); the publish target stays the project's bin/."
    )
    Path output;

    @Option(
            names = "--prefix",
            paramLabel = "<prefix>",
            description = "Canonical name prefix for top-level source classes."
    )
    String prefix;

    @Option(
            names = "--class-map",
            paramLabel = "Source=Canonical",
            description = "Explicit top-level source-to-canonical class mapping. May be repeated."
    )
    List<String> classMaps = new ArrayList<>();

    @Option(
            names = "--gde",
            defaultValue = "4.5.1",
            paramLabel = "<version>",
            description = "Godot GDExtension API version: 4.5.1 (default) or 4.8.0 (also 4.8). "
                    + "Project mode also defaults to 4.5.1, independently of the editor target."
    )
    String gde = "4.5.1";

    @Option(
            names = {"--opt", "--optimize"},
            defaultValue = "debug",
            paramLabel = "<level>",
            description = "Optimization level. Supported: debug, release. Defaults to debug."
    )
    String opt = "debug";

    @Option(
            names = "--target",
            paramLabel = "<platform>",
            description = "Target platform. Supported: windows-x86-64, windows-aarch64, linux-x86-64, linux-aarch64, linux-riscv64, macos-x86-64, macos-aarch64, android-x86-64, android-aarch64, web-wasm32. Defaults to the native host platform."
    )
    String target;

    @Option(names = "--web-coro-stack-kib", paramLabel = "<KiB>",
            description = "Web C stack per coroutine in KiB (default 256, minimum 32).")
    String webCoroStackKiB;

    @Option(names = "--web-coro-asyncify-kib", paramLabel = "<KiB>",
            description = "Web Asyncify buffer per coroutine in KiB (default 16, minimum 1).")
    String webCoroAsyncifyKiB;

    @Option(
            names = "--backend",
            paramLabel = "<backend>",
            description = "C compiler backend. Supported: justclang, zig, tcc. Web requires justclang. " +
                    "Defaults to justclang for web-wasm32 and Linux, Windows and macOS on x86-64 or ARM64, " +
                    "otherwise zig. Same default for debug and release."
    )
    String backend;

    @Option(names = "--justclang-processes", paramLabel = "<count>",
            description = "Maximum JustClang processes. 1 (default) compiles in-process; larger limits use persistent workers.")
    Integer justClangProcesses;

    @Option(
            names = "--project",
            paramLabel = "<project.godot>",
            description = "Godot project.godot file. In file mode, when every input belongs to this project, emit <output>/<output-name>.gdextension. " +
                    "In project mode it must reference the positional project.godot and emits no sidecar file."
    )
    Path project;

    @Option(
            names = {"-v", "--verbose"},
            description = "Increase output verbosity. Repeat for more detail."
    )
    boolean[] verbosity = new boolean[0];

    /// Injected so project mode can tell explicitly-passed options (`--opt`, `--backend`) from
    /// their declared defaults — project settings only fill in what the user did not pass.
    @Spec
    CommandSpec commandSpec;

    public GdccCommand() {
        this(new API(), ConsoleOutputUtil.stdoutWriter(), ConsoleOutputUtil.stderrWriter());
    }

    GdccCommand(@NotNull API api, @NotNull PrintWriter out, @NotNull PrintWriter err) {
        this.api = Objects.requireNonNull(api, "api must not be null");
        parserService = new GdScriptParserService();
        this.out = Objects.requireNonNull(out, "out must not be null");
        this.err = Objects.requireNonNull(err, "err must not be null");
    }

    public static int execute(@NotNull String[] args) {
        var previousPlainOutput = GdccLogger.isPlainOutput();
        GdccLogger.setPlainOutput(true);
        try {
            return new GdccCommand().commandLine().execute(args);
        } finally {
            GdccLogger.setPlainOutput(previousPlainOutput);
        }
    }

    public @NotNull CommandLine commandLine() {
        var commandLine = new CommandLine(this);
        commandLine.setOut(out);
        commandLine.setErr(err);
        return commandLine;
    }

    int verbosityLevel() {
        return verbosity.length;
    }

    @Override
    public @NotNull Integer call() {
        try {
            if (justClangProcesses != null && justClangProcesses < 1) {
                return failUsage("--justclang-processes must be positive");
            }
            var projectPositionals = projectPositionalFiles();
            if (projectPositionals.size() > 1) {
                return failUsage("Only one project.godot may be given per invocation: " + projectPositionals);
            }
            if (projectPositionals.size() == 1) {
                return callProjectMode(projectPositionals.getFirst());
            }

            var sourceInputs = sourceInputs();
            var outputTarget = outputTarget(sourceInputs);
            var gdextensionMetadataTarget = gdextensionMetadataTarget(sourceInputs, outputTarget);
            var compileOptions = compileOptions(outputTarget, targetPlatform(), null);
            return runCompilation(sourceInputs, outputTarget, gdextensionMetadataTarget, compileOptions, null);
        } catch (CliInterruptedException exception) {
            return EXIT_INTERRUPTED;
        } catch (IOException exception) {
            return failUsage("I/O failure: " + exception.getMessage());
        } catch (GdccException | IllegalArgumentException exception) {
            return failUsage(exception.getMessage());
        }
    }

    /// Project mode: exactly one `project.godot` positional triggers whole-project compilation —
    /// auto-discovered `.gd3` plus explicitly passed `.gd` sources compile in one module, with
    /// project settings supplying defaults that explicit CLI options still override.
    ///
    /// The project publish lock is taken before the output lock (a fixed order both modes share)
    /// so two runs on the same project with different `-o` cannot race `bin/`, and lock
    /// contention fails before any module exists.
    private int callProjectMode(@NotNull Path projectArgument) throws IOException {
        var platform = targetPlatform();
        var projectInput = GodotProjectInput.load(projectArgument, platform);
        var outputTarget = projectOutputTarget(projectInput);
        validateProjectOptionForProjectMode(projectInput);

        var collector = new GodotProjectSourceCollector();
        var prepared = collector.readSources(collector.collect(projectInput, nonProjectArguments()));
        var sourceInputs = projectSourceInputs(prepared);
        var compileOptions = compileOptions(outputTarget, platform, projectInput.config());
        // Publishing lands in bin/gdcc.gdextension, so the file-mode sidecar metadata is not
        // generated for project mode even when --project is also given.
        try (var ignored = requireLock(
                projectInput.cliCacheRoot().resolve(PUBLISH_LOCK_FILE_NAME),
                "project " + projectInput.projectRoot() + " is already being published by another gdcc run")) {
            return runCompilation(sourceInputs, outputTarget, null, compileOptions, projectInput);
        }
    }

    /// The shared compile tail for both modes: the class map is resolved before the module is
    /// created so mapping errors stay pre-module usage failures, then one module takes all
    /// sources through a single compile task.
    ///
    /// The output-directory lock is held from before module creation until result handling —
    /// including the `bin` publish for project mode — finishes. A non-null `publishProject` also
    /// triggers the pre-compile `bin`/descriptor validation: everything about the existing
    /// installation is known-good before the first generated file lands.
    private int runCompilation(
            @NotNull List<SourceInput> sourceInputs,
            @NotNull OutputTarget outputTarget,
            @Nullable GdextensionMetadataTarget gdextensionMetadataTarget,
            @NotNull CompileOptions compileOptions,
            @Nullable GodotProjectInput publishProject
    ) throws IOException {
        var topLevelCanonicalNameMap = topLevelCanonicalNameMap(sourceInputs);
        if (justClangProcesses != null || compileOptions.effectiveCCompilerKind() == CCompilerKind.JUSTCLANG) {
            api.configureJustClangProcesses(justClangProcesses);
        }

        try (var ignored = requireLock(
                outputTarget.projectPath().resolve(OUTPUT_LOCK_FILE_NAME),
                "output directory " + outputTarget.projectPath() + " is locked by another gdcc run")) {
            var publishPlan = publishProject == null
                    ? null
                    : GodotProjectPublisher.prepare(publishProject, compileOptions);
            api.createModule(outputTarget.moduleId(), outputTarget.moduleName());
            api.setCompileOptions(outputTarget.moduleId(), compileOptions);
            api.setTopLevelCanonicalNameMap(outputTarget.moduleId(), topLevelCanonicalNameMap);
            for (var sourceInput : sourceInputs) {
                // hostPath is the resolved host input path; it lands in the compile-time class
                // metadata as `source_path` while displayPath drives diagnostics/source_res_path.
                api.putFile(
                        outputTarget.moduleId(),
                        sourceInput.virtualPath(),
                        sourceInput.source(),
                        sourceInput.displayPath(),
                        sourceInput.hostPath().toString()
                );
            }

            var taskId = api.compile(outputTarget.moduleId());
            var completedSnapshot = waitForTask(taskId);
            return renderCompletedTask(completedSnapshot, gdextensionMetadataTarget, publishPlan);
        }
    }

    /// Acquires `lockFile` as an exclusive cross-process lock or fails the run — contention is a
    /// usage-level error reported before module creation, never a silent wait.
    private @NotNull FileLockGuard requireLock(@NotNull Path lockFile, @NotNull String description) throws IOException {
        var guard = FileLockGuard.tryAcquire(lockFile);
        if (guard == null) {
            throw new CliLockException(description + " (" + lockFile + ")");
        }
        return guard;
    }

    /// Positional arguments whose file name is exactly `project.godot`; position does not matter.
    private @NotNull List<Path> projectPositionalFiles() {
        var matches = new ArrayList<Path>();
        for (var file : files) {
            if (isProjectFile(file)) {
                matches.add(file);
            }
        }
        return matches;
    }

    private @NotNull List<Path> nonProjectArguments() {
        var result = new ArrayList<Path>(files.size());
        for (var file : files) {
            if (!isProjectFile(file)) {
                result.add(file);
            }
        }
        return result;
    }

    private static boolean isProjectFile(@NotNull Path file) {
        var fileName = file.getFileName();
        return fileName != null && fileName.toString().equals(GodotProjectInput.PROJECT_FILE_NAME);
    }

    /// True when the user actually passed `name` on this invocation's command line, as opposed to
    /// the option holding its annotation default. Needed only for project-mode option merging.
    private boolean matchedOption(@NotNull String name) {
        var commandLine = commandSpec == null ? null : commandSpec.commandLine();
        var parseResult = commandLine == null ? null : commandLine.getParseResult();
        if (parseResult == null) {
            return false;
        }
        for (var option : parseResult.matchedOptions()) {
            if (List.of(option.names()).contains(name)) {
                return true;
            }
        }
        return false;
    }

    private @NotNull OutputTarget projectOutputTarget(@NotNull GodotProjectInput projectInput) {
        return outputTargetFromDir(projectInput.workDirectory(output));
    }

    private @NotNull CompileOptions compileOptions(
            @NotNull OutputTarget outputTarget,
            @NotNull TargetPlatform platform,
            @Nullable GodotProjectConfig config
    ) {
        var defaults = platform != TargetPlatform.WEB_WASM32 ? null
                : config == null ? WebCoroutineBudget.DEFAULT : Objects.requireNonNull(config.webCoroutineBudget());
        return new CompileOptions(
                godotVersion(),
                outputTarget.projectPath(),
                config == null || matchedOption("--opt") ? optimizationLevel() : config.optimizationLevel(),
                platform,
                config != null && config.strictMode(),
                CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT,
                config == null || matchedOption("--backend") ? cCompilerKind() : config.cCompilerKind(),
                null,
                defaults == null ? null : webSize("--web-coro-stack-kib", webCoroStackKiB, defaults.stackKiB()),
                defaults == null ? null : webSize("--web-coro-asyncify-kib", webCoroAsyncifyKiB, defaults.asyncifyKiB())
        );
    }

    private static int webSize(String option, @Nullable String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " must be an integer in KiB, got '" + value + "'", e);
        }
    }

    private @NotNull List<SourceInput> projectSourceInputs(
            @NotNull List<GodotProjectSourceCollector.PreparedSource> preparedSources
    ) {
        var inputs = new ArrayList<SourceInput>(preparedSources.size());
        for (var prepared : preparedSources) {
            var source = prepared.source();
            var fileName = source.hostPath().getFileName().toString();
            var dotIndex = fileName.lastIndexOf('.');
            var stem = dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
            inputs.add(new SourceInput(
                    source.virtualPath(),
                    Path.of(source.virtualPath()),
                    source.hostPath(),
                    stem,
                    prepared.content(),
                    source.displayPath()
            ));
        }
        return inputs;
    }

    /// `--project` keeps its metadata-eligibility meaning in project mode; a different project
    /// than the positional one is rejected, and no sidecar `.gdextension` is emitted (the publish
    /// step writes `bin/gdcc.gdextension` instead).
    private void validateProjectOptionForProjectMode(@NotNull GodotProjectInput projectInput) throws IOException {
        if (project == null) {
            return;
        }
        var projectFile = requireExistingProjectFile(project);
        if (!projectFile.toRealPath().equals(projectInput.projectFile())) {
            throw new IllegalArgumentException(
                    "--project must reference the same project.godot given for project compilation: " + project
            );
        }
    }

    /// Validates an option-supplied project file path without reading it; shared by file-mode
    /// metadata eligibility and project-mode consistency checks.
    private @NotNull Path requireExistingProjectFile(@NotNull Path optionValue) {
        var projectFile = optionValue.toAbsolutePath().normalize();
        var projectFileName = projectFile.getFileName();
        if (projectFileName == null || !GodotProjectInput.PROJECT_FILE_NAME.equals(projectFileName.toString())) {
            throw new IllegalArgumentException("--project must point to a project.godot file: " + optionValue);
        }
        if (Files.notExists(projectFile)) {
            throw new IllegalArgumentException("--project file does not exist: " + optionValue);
        }
        if (!Files.isRegularFile(projectFile)) {
            throw new IllegalArgumentException("--project path is not a regular file: " + optionValue);
        }
        return projectFile;
    }

    private @NotNull OutputTarget outputTarget(@NotNull List<SourceInput> sourceInputs) {
        var target = output == null ? Path.of(defaultOutputName(sourceInputs)) : output;
        if (target.toString().isBlank()) {
            throw new IllegalArgumentException("Output path must not be blank");
        }
        return outputTargetFromDir(target.toAbsolutePath().normalize());
    }

    /// The module id/name pair comes from the resolved work directory's last segment; both modes
    /// share this derivation so the build directory and module identity stay in lockstep.
    private @NotNull OutputTarget outputTargetFromDir(@NotNull Path normalizedOutput) {
        var moduleNamePath = normalizedOutput.getFileName();
        if (moduleNamePath == null) {
            throw new IllegalArgumentException("Output path must include a module name");
        }
        var moduleName = moduleNamePath.toString();
        if (moduleName.isBlank()) {
            throw new IllegalArgumentException("Output path module name must not be blank");
        }
        return new OutputTarget(moduleName, moduleName, normalizedOutput);
    }

    private @NotNull String defaultOutputName(@NotNull List<SourceInput> sourceInputs) {
        var stems = new ArrayList<String>(sourceInputs.size());
        for (var sourceInput : sourceInputs) {
            stems.add(sourceInput.defaultOutputStem());
        }
        return String.join("_", stems);
    }

    private @NotNull GodotVersion godotVersion() {
        var version = GodotVersion.find(gde.strip());
        if (version != null) {
            return version;
        }
        throw new IllegalArgumentException(
                "Unsupported --gde value '" + gde + "'. Supported versions: 4.5.1, 4.8.0 (also 4.8)"
        );
    }

    private @NotNull COptimizationLevel optimizationLevel() {
        return parseEnumOption(COptimizationLevel.class, "--opt", opt);
    }

    private @NotNull TargetPlatform targetPlatform() {
        return target == null ? TargetPlatform.getNativePlatform() : parseEnumOption(TargetPlatform.class, "--target", target);
    }

    private @Nullable CCompilerKind cCompilerKind() {
        return backend == null ? null : parseCCompilerKind(backend);
    }

    /// The CLI spellings `zig`/`tcc` deliberately differ from the enum names (`ZIG_CC`/`TINY_CC`)
    /// that the generic enum parser would derive, so the option gets its own parser.
    private static @NotNull CCompilerKind parseCCompilerKind(@NotNull String value) {
        return switch (StringUtil.requireTrimmedNonBlank(value, "--backend").toLowerCase(Locale.ROOT)) {
            case "justclang" -> CCompilerKind.JUSTCLANG;
            case "zig" -> CCompilerKind.ZIG_CC;
            case "tcc" -> CCompilerKind.TINY_CC;
            default -> throw new IllegalArgumentException(
                    "Unsupported --backend value '" + value + "'. Supported values: justclang, zig, tcc"
            );
        };
    }

    private static <T extends Enum<T>> @NotNull T parseEnumOption(
            @NotNull Class<T> enumClass,
            @NotNull String optionName,
            @NotNull String value
    ) {
        var normalizedValue = StringUtil.requireTrimmedNonBlank(value, optionName)
                .replace('-', '_')
                .toUpperCase(Locale.ROOT);
        for (var candidate : enumClass.getEnumConstants()) {
            if (candidate.name().equals(normalizedValue)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(
                "Unsupported " + optionName + " value '" + value + "'. Supported values: " + supportedEnumValues(enumClass)
        );
    }

    private static <T extends Enum<T>> @NotNull String supportedEnumValues(@NotNull Class<T> enumClass) {
        var values = new ArrayList<String>();
        for (var candidate : enumClass.getEnumConstants()) {
            values.add(candidate.name().toLowerCase(Locale.ROOT).replace('_', '-'));
        }
        return String.join(", ", values);
    }

    private @NotNull List<SourceInput> sourceInputs() throws IOException {
        var normalizedInputs = new ArrayList<SourceInput>(files.size());
        for (var index = 0; index < files.size(); index++) {
            normalizedInputs.add(sourceInput(index, files.get(index)));
        }
        return normalizedInputs;
    }

    private @NotNull SourceInput sourceInput(int index, @NotNull Path input) throws IOException {
        if (input.toString().isBlank()) {
            throw new IllegalArgumentException("Input path must not be blank");
        }

        var normalizedInput = input.toAbsolutePath().normalize();
        if (Files.notExists(normalizedInput)) {
            throw new IllegalArgumentException("Input file does not exist: " + input);
        }
        if (Files.isDirectory(normalizedInput)) {
            throw new IllegalArgumentException("Input path is a directory: " + input);
        }
        if (!Files.isRegularFile(normalizedInput)) {
            throw new IllegalArgumentException("Input path is not a regular file: " + input);
        }
        if (!normalizedInput.getFileName().toString().endsWith(".gd")) {
            throw new IllegalArgumentException("Input file must use .gd extension: " + input);
        }

        var source = Files.readString(normalizedInput, StandardCharsets.UTF_8);
        var virtualPath = virtualSourcePath(index, normalizedInput);
        var fileName = normalizedInput.getFileName().toString();
        var defaultOutputStem = fileName.substring(0, fileName.length() - ".gd".length());
        return new SourceInput(virtualPath, Path.of(virtualPath), normalizedInput, defaultOutputStem, source, input.toString());
    }

    private @NotNull String virtualSourcePath(int index, @NotNull Path normalizedInput) {
        // The index segment keeps duplicate host basenames distinct while preserving the frontend's
        // filename-based default class-name behavior.
        return String.format(Locale.ROOT, "/src/%04d/%s", index, normalizedInput.getFileName());
    }

    private @NotNull Map<String, String> topLevelCanonicalNameMap(@NotNull List<SourceInput> sourceInputs) {
        var mappings = new LinkedHashMap<String, String>();
        if (prefix != null) {
            for (var sourceInput : sourceInputs) {
                var sourceName = resolveTopLevelSourceName(sourceInput);
                if (sourceName == null) {
                    continue;
                }
                mappings.put(sourceName, prefix + sourceName);
            }
        }

        var explicitSourceNames = new HashSet<String>();
        for (var classMap : classMaps) {
            var mapping = explicitClassMap(classMap);
            if (!explicitSourceNames.add(mapping.source())) {
                throw new IllegalArgumentException("Duplicate --class-map source name: " + mapping.source());
            }
            // Reinsert overridden generated entries so explicit mappings appear at their final
            // override position in the stable verbose-output order.
            mappings.remove(mapping.source());
            mappings.put(mapping.source(), mapping.canonical());
        }
        return mappings;
    }

    private @NotNull ClassMap explicitClassMap(@NotNull String classMap) {
        var separatorIndex = classMap.indexOf('=');
        if (separatorIndex < 0 || separatorIndex != classMap.lastIndexOf('=')) {
            throw new IllegalArgumentException("--class-map must use Source=Canonical syntax: " + classMap);
        }
        return new ClassMap(classMap.substring(0, separatorIndex), classMap.substring(separatorIndex + 1));
    }

    private @Nullable String resolveTopLevelSourceName(@NotNull SourceInput sourceInput) {
        var diagnosticManager = new DiagnosticManager();
        var unit = parserService.parseUnit(sourceInput.logicalPath(), sourceInput.source(), diagnosticManager);
        if (diagnosticManager.snapshot().hasErrors()) {
            return null;
        }
        for (var statement : unit.ast().statements()) {
            if (statement instanceof ClassNameStatement classNameStatement) {
                var className = StringUtil.trimToNull(classNameStatement.name());
                if (className != null) {
                    return className;
                }
                break;
            }
        }
        return FrontendClassNameContract.deriveDefaultTopLevelSourceName(sourceInput.logicalPath());
    }

    private @NotNull CompileTaskSnapshot waitForTask(long taskId) {
        var nextEventIndex = 0L;
        var lastRevision = 0L;
        while (true) {
            var snapshot = api.getCompileTask(taskId);
            if (verbosityLevel() > 0 && snapshot.revision() != lastRevision) {
                renderTaskProgress(snapshot);
                lastRevision = snapshot.revision();
            }
            if (verbosityLevel() > 0) {
                nextEventIndex = drainEvents(taskId, nextEventIndex);
            }
            if (snapshot.completed()) {
                if (verbosityLevel() > 0) {
                    drainEvents(taskId, nextEventIndex);
                }
                return snapshot;
            }
            sleepBeforeNextPoll(taskId);
        }
    }

    private void sleepBeforeNextPoll(long taskId) {
        try {
            Thread.sleep(POLL_INTERVAL_MILLIS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            api.cancelCompileTask(taskId);
            // Cancellation is only requested here — keep holding the locks until the task really
            // reaches a terminal state so a following run cannot enter while native tools may
            // still be writing into the work directory.
            waitForTaskTerminal(taskId);
            throw new CliInterruptedException();
        }
    }

    /// Polls until the task is completed without responding to interruption again — the thread is
    /// already on its way out and only stays to observe the cancelled task's terminal state.
    /// Interrupts arriving during the wait are consumed so `parkNanos` actually parks instead of
    /// spinning, and the interrupt status is restored before the cancellation propagates.
    private void waitForTaskTerminal(long taskId) {
        var interrupted = false;
        try {
            while (!api.getCompileTask(taskId).completed()) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(POLL_INTERVAL_MILLIS));
                if (Thread.interrupted()) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private long drainEvents(long taskId, long nextEventIndex) {
        var currentIndex = nextEventIndex;
        while (true) {
            var page = api.listCompileTaskEvents(taskId, currentIndex, API.MAX_COMPILE_TASK_EVENT_PAGE_SIZE);
            if (page.isEmpty()) {
                return currentIndex;
            }
            for (var indexedEvent : page) {
                renderEvent(indexedEvent);
                currentIndex = indexedEvent.index() + 1;
            }
            if (page.size() < API.MAX_COMPILE_TASK_EVENT_PAGE_SIZE) {
                return currentIndex;
            }
        }
    }

    private @Nullable GdextensionMetadataTarget gdextensionMetadataTarget(
            @NotNull List<SourceInput> sourceInputs,
            @NotNull OutputTarget outputTarget
    ) {
        if (project == null) {
            return null;
        }

        var projectFile = requireExistingProjectFile(project);
        for (var sourceInput : sourceInputs) {
            if (!Objects.equals(nearestProjectFile(sourceInput.hostPath().getParent()), projectFile)) {
                return null;
            }
        }
        return new GdextensionMetadataTarget(
                outputTarget.projectPath().resolve(outputTarget.moduleName() + ".gdextension")
        );
    }

    private @Nullable Path nearestProjectFile(@NotNull Path sourceParent) {
        return GodotProjectInput.nearestEnclosingProjectFile(sourceParent);
    }

    private int renderCompletedTask(
            @NotNull CompileTaskSnapshot snapshot,
            @Nullable GdextensionMetadataTarget gdextensionMetadataTarget,
            @Nullable GodotProjectPublisher.PreparedPublish publishPlan
    ) throws IOException {
        var result = Objects.requireNonNull(snapshot.result(), "completed compile task must carry a result");
        Path metadataPath = null;
        Path publishedDescriptor = null;
        String publishFailure = null;
        var publishInterrupted = false;
        if (result.success()) {
            if (gdextensionMetadataTarget != null) {
                metadataPath = writeGdextensionMetadata(result, gdextensionMetadataTarget);
            }
            if (publishPlan != null) {
                if (Thread.currentThread().isInterrupted()) {
                    publishInterrupted = true;
                } else {
                    try {
                        var previous = publishPlan.compatibilityMinimum();
                        publishedDescriptor = publishPlan.publish(result);
                        var warning = publishPlan.versionWarning(previous);
                        if (warning != null) {
                            err.println(warning);
                        }
                    } catch (GdccPublishException exception) {
                        // An interrupted run never commits: mid-publish I/O failure or the
                        // pre-commit interruption check both surface here as cancellation.
                        publishInterrupted = Thread.currentThread().isInterrupted();
                        if (!publishInterrupted) {
                            publishFailure = exception.getMessage();
                        }
                    }
                }
            }
        }
        renderResult(snapshot.moduleId(), result, metadataPath, publishedDescriptor);
        if (publishInterrupted) {
            err.println("Publish interrupted before the descriptor commit; the installation is unchanged");
            return EXIT_INTERRUPTED;
        }
        // A failed publish is reported separately from the successful compile and still counts
        // as an overall failure — the previous installation is untouched either way.
        if (publishFailure != null) {
            err.println("Publish failed: " + publishFailure);
            return EXIT_COMPILE_FAILED;
        }
        if (result.success()) {
            return 0;
        }
        return result.outcome() == CompileResult.Outcome.CANCELED ? EXIT_INTERRUPTED : EXIT_COMPILE_FAILED;
    }

    private @Nullable Path writeGdextensionMetadata(
            @NotNull CompileResult result,
            @NotNull GdextensionMetadataTarget target
    ) throws IOException {
        if (result.artifacts().isEmpty()) {
            return null;
        }
        return GdextensionMetadataFile.write(
                target.metadataPath(),
                result.artifacts().getFirst(),
                result.compileOptions().optimizationLevel(),
                result.compileOptions().targetPlatform(),
                result.compileOptions().godotVersion()
        );
    }

    private void renderResult(
            @NotNull String moduleId,
            @NotNull CompileResult result,
            @Nullable Path gdextensionMetadataPath,
            @Nullable Path publishedDescriptorPath
    ) {
        for (var diagnostic : result.diagnostics().asList()) {
            err.println(formatDiagnostic(diagnostic));
        }
        // Keep verbosity levels additive: -v exposes published VFS outputs, while -vv adds
        // compile inputs and backend file details useful for debugging the API boundary.
        if (verbosityLevel() >= 2) {
            renderDetailedResultInputs(result);
        }
        if (result.success()) {
            out.println("Compiled module " + moduleId);
            for (var artifact : result.artifacts()) {
                out.println("Artifact: " + artifact);
            }
            if (gdextensionMetadataPath != null) {
                out.println("Metadata: " + gdextensionMetadataPath);
            }
            // "Published" states the descriptor file was written — it does not imply the running
            // editor already loaded the extension.
            if (publishedDescriptorPath != null) {
                out.println("Published: " + publishedDescriptorPath);
            }
            if (verbosityLevel() >= 1) {
                renderOutputLinks(result);
            }
            if (verbosityLevel() >= 2 && !result.buildLog().isBlank()) {
                renderBuildLog(out, result.buildLog());
            }
            return;
        }

        err.println("Compile failed: " + result.outcome());
        if (result.failureMessage() != null) {
            err.println(result.failureMessage());
        }
        if (result.outcome() == CompileResult.Outcome.BUILD_FAILED || verbosityLevel() >= 2) {
            if (!result.buildLog().isBlank()) {
                renderBuildLog(err, result.buildLog());
            }
        }
    }

    private void renderDetailedResultInputs(@NotNull CompileResult result) {
        var options = result.compileOptions();
        out.println("Compile option: godotVersion=" + options.godotVersion().version);
        out.println("Compile option: projectPath=" + options.projectPath());
        out.println("Compile option: optimizationLevel=" + options.optimizationLevel());
        out.println("Compile option: targetPlatform=" + options.targetPlatform());
        out.println("Compile option: strictMode=" + options.strictMode());
        out.println("Compile option: outputMountRoot=" + options.outputMountRoot());
        // An absent kind means "auto": show the resolved backend so verbose output states what
        // actually runs instead of echoing a null.
        out.println("Compile option: cCompilerKind=" + (options.cCompilerKind() == null
                ? "auto (" + options.effectiveCCompilerKind() + ")"
                : options.cCompilerKind()));
        for (var sourcePath : result.sourcePaths()) {
            out.println("Source: " + sourcePath);
        }
        if (result.topLevelCanonicalNameMap().isEmpty()) {
            out.println("Top-level canonical map: <empty>");
        } else {
            for (var mapping : result.topLevelCanonicalNameMap().entrySet()) {
                out.println("Top-level canonical map: " + mapping.getKey() + "=" + mapping.getValue());
            }
        }
        for (var generatedFile : result.generatedFiles()) {
            out.println("Generated file: " + generatedFile);
        }
    }

    private void renderOutputLinks(@NotNull CompileResult result) {
        for (var outputLink : result.outputLinks()) {
            out.println("Output link: " + outputLink.virtualPath() + " -> " + outputLink.target());
        }
    }

    private void renderBuildLog(@NotNull PrintWriter writer, @NotNull String buildLog) {
        writer.println("Build log:");
        writer.println(buildLog);
    }

    private @NotNull String formatDiagnostic(@NotNull FrontendDiagnostic diagnostic) {
        return diagnostic.severity()
                + " "
                + diagnostic.category()
                + " "
                + Objects.requireNonNullElse(diagnostic.sourcePath(), "<unknown>")
                + formatRange(diagnostic.range())
                + ": "
                + diagnostic.message();
    }

    private @NotNull String formatRange(@Nullable FrontendRange range) {
        if (range == null) {
            return "";
        }
        return ":" + range.start().line() + ":" + range.start().column();
    }

    private void renderTaskProgress(@NotNull CompileTaskSnapshot snapshot) {
        err.println("Task "
                + snapshot.taskId()
                + " "
                + snapshot.state()
                + " "
                + snapshot.stage()
                + " "
                + Objects.requireNonNullElse(snapshot.stageMessage(), ""));
    }

    private void renderEvent(@NotNull CompileTaskEvent.Indexed indexedEvent) {
        var event = indexedEvent.event();
        err.println("Event " + indexedEvent.index() + " " + event.category() + ": " + event.detail());
    }

    private int failUsage(@NotNull String message) {
        err.println("gdcc: " + message);
        return EXIT_USAGE;
    }

    private record OutputTarget(@NotNull String moduleId, @NotNull String moduleName, @NotNull Path projectPath) {
    }

    private record SourceInput(
            @NotNull String virtualPath,
            @NotNull Path logicalPath,
            @NotNull Path hostPath,
            @NotNull String defaultOutputStem,
            @NotNull String source,
            @NotNull String displayPath
    ) {
    }

    private record ClassMap(@NotNull String source, @NotNull String canonical) {
    }

    private record GdextensionMetadataTarget(@NotNull Path metadataPath) {
    }

    private static final class CliInterruptedException extends RuntimeException {
    }

    public static final class VersionProvider implements IVersionProvider {
        @Override
        public String @NotNull [] getVersion() {
            return new String[]{GdccVersion.displayText()};
        }
    }
}
