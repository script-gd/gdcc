package gd.script.gdcc.rpc;

import gd.script.gdcc.api.API;
import gd.script.gdcc.api.CompileOptions;
import gd.script.gdcc.api.CompileResult;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.GdextensionMetadataFile;
import gd.script.gdcc.backend.c.build.JustClangCompiler;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.enums.GodotVersion;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/// Builds the editor addon's `.gd3` sources as a single `gdcc_for_editor` extension with
/// JustClang. Development installs go into `src/editor_addon/addons/gdcc/`; Release
/// packaging stages the extension separately so it cannot replace a development build.
///
/// Unlike the game test runner, the installer preserves `main.tscn`. A plain `-s` launch
/// needs an explicit extension list, while the editor discovers extensions by scanning.
public final class EditorAddonProjectInstaller {
    static final String MODULE_ID = "gdcc_for_editor";
    static final String EXTENSION_SUB_DIR = "addons/gdcc";
    static final String EXTENSION_FILE_NAME = "gdcc_for_editor.gdextension";
    /// Shipped and development addons keep their compatibility baseline independently of the test API.
    private static final GodotVersion INSTALL_TARGET = GodotVersion.V451;
    private static final Path ADDON_PROJECT_DIR = Path.of("src/editor_addon");
    private static final Path ADDON_SOURCE_DIR = ADDON_PROJECT_DIR.resolve(EXTENSION_SUB_DIR);
    /// Exact text the backend renderer emits; the post-processing rewrite fails fast when the
    /// upstream format drifts instead of silently shipping a hot-reloadable language extension.
    private static final String RELOADABLE_TRUE_MARKER = "reloadable = true";
    private static final String RELOADABLE_FALSE_MARKER = "reloadable = false";
    private static final Path BUILD_ROOT = Path.of("tmp/editor_addon_build");
    static final List<TargetPlatform> DISTRIBUTION_PLATFORMS = List.of(
            TargetPlatform.WINDOWS_X86_64, TargetPlatform.LINUX_X86_64,
            TargetPlatform.LINUX_AARCH64, TargetPlatform.MACOS_AARCH64, TargetPlatform.MACOS_X86_64);
    private static final long COMPILE_TIMEOUT_MINUTES = 15;

    static boolean supportsNativeTests() {
        return JustClangCompiler.isAvailable() && TargetPlatform.getNativePlatform() != TargetPlatform.WINDOWS_AARCH64;
    }

    private EditorAddonProjectInstaller() {
    }

    /// Run from the repository root. With no arguments, install for the host. Pass
    /// `TargetPlatform` names to install multiple architectures, or `--package` alone
    /// to write the five-platform Release archive `build/distributions/gdcc_editor_addon.zip`.
    static void main(String[] args) throws Exception {
        if (!Files.isDirectory(ADDON_SOURCE_DIR)) {
            System.err.println("Addon source directory not found at " + ADDON_SOURCE_DIR.toAbsolutePath()
                    + " — run this from the repository root.");
            System.exit(1);
        }
        if (args.length == 1 && args[0].equals("--package")) {
            buildDistribution();
            return;
        }
        if (args.length == 0) {
            buildNative();
        } else {
            buildPlatforms(parsePlatforms(args));
        }
        System.out.println("Done. Open " + ADDON_PROJECT_DIR.toAbsolutePath()
                + " in the Godot editor and enable the GDCC plugin"
                + " (Project > Project Settings > Plugins).");
    }

    /// Host-platform build: one unqualified-key `.gdextension` (loads for any arch of the
    /// host platform family).
    private static void buildNative() throws IOException {
        var targetPlatform = TargetPlatform.getNativePlatform();
        System.out.println("Compiling " + ADDON_SOURCE_DIR + "/*.gd3 for the host platform ("
                + targetPlatform + ") ...");
        var result = compileClientLibrary(buildDirFor(targetPlatform), targetPlatform, INSTALL_TARGET);
        requireBuildSuccess(result, targetPlatform);
        installExtension(
                ADDON_PROJECT_DIR, EXTENSION_SUB_DIR, result.artifacts(), EXTENSION_FILE_NAME,
                COptimizationLevel.DEBUG, targetPlatform, false);
        printInstalled(result.artifacts());
    }

    /// Explicit platform set: every platform is cross-compiled by JustClang and registered with
    /// arch-qualified keys in a single `.gdextension`.
    private static void buildPlatforms(List<TargetPlatform> platforms) throws IOException {
        var artifactsByPlatform = new LinkedHashMap<TargetPlatform, List<Path>>();
        for (var platform : platforms) {
            System.out.println("Compiling " + ADDON_SOURCE_DIR + "/*.gd3 for " + platform + " ...");
            var result = compileClientLibrary(buildDirFor(platform), platform, INSTALL_TARGET);
            requireBuildSuccess(result, platform);
            artifactsByPlatform.put(platform, result.artifacts());
        }
        installMultiPlatformExtension(
                ADDON_PROJECT_DIR, EXTENSION_SUB_DIR, artifactsByPlatform,
                EXTENSION_FILE_NAME, COptimizationLevel.DEBUG, false);
        for (var artifacts : artifactsByPlatform.values()) {
            printInstalled(artifacts);
        }
    }

    private static void buildDistribution() throws IOException {
        var artifactsByPlatform = new LinkedHashMap<TargetPlatform, List<Path>>();
        for (var platform : DISTRIBUTION_PLATFORMS) {
            System.out.println("Compiling " + ADDON_SOURCE_DIR + "/*.gd3 for " + platform + " (Release) ...");
            var result = compileClientLibrary(
                    buildDirFor(platform).resolve("release"), platform, INSTALL_TARGET, COptimizationLevel.RELEASE, true);
            result.buildLog().lines().findFirst().ifPresent(System.out::println);
            requireBuildSuccess(result, platform);
            artifactsByPlatform.put(platform, result.artifacts());
        }
        var archive = Path.of("build/distributions/gdcc_editor_addon.zip");
        writeDistribution(ADDON_SOURCE_DIR, BUILD_ROOT.resolve("distribution"), artifactsByPlatform, archive);
        System.out.println("Packaged editor addon: " + archive.toAbsolutePath());
    }

    /// Stages only interpreted addon assets and this build's native artifacts, then archives
    /// them under `addons/gdcc/`. Existing in-place binaries and imported resource caches are
    /// never copied, so a prior manual or Debug build cannot contaminate the distribution.
    static void writeDistribution(
            Path addonSourceDir,
            Path stagingProjectDir,
            LinkedHashMap<TargetPlatform, List<Path>> artifactsByPlatform,
            Path archive
    ) throws IOException {
        if (!artifactsByPlatform.keySet().equals(new LinkedHashSet<>(DISTRIBUTION_PLATFORMS))) {
            throw new IOException("Editor addon distribution requires exactly these platforms: " + DISTRIBUTION_PLATFORMS);
        }
        if (Files.exists(stagingProjectDir)) {
            clearDirectory(stagingProjectDir);
        }
        var extensionDir = stagingProjectDir.resolve(EXTENSION_SUB_DIR);
        Files.createDirectories(extensionDir);
        try (var walk = Files.walk(addonSourceDir)) {
            for (var source : walk.filter(Files::isRegularFile).sorted().toList()) {
                var relative = addonSourceDir.relativize(source);
                var name = source.getFileName().toString();
                if (relative.getName(0).toString().equals("bin") || isInsideGodotCache(relative)
                        || name.endsWith(".gd3") || name.endsWith(".gd3.uid") || name.endsWith(".import")
                        || relative.toString().equals(EXTENSION_FILE_NAME)) {
                    continue;
                }
                var target = extensionDir.resolve(relative);
                Files.createDirectories(target.getParent());
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        installMultiPlatformExtension(stagingProjectDir, EXTENSION_SUB_DIR, artifactsByPlatform,
                EXTENSION_FILE_NAME, COptimizationLevel.RELEASE, false);
        Files.createDirectories(archive.toAbsolutePath().getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive));
             var walk = Files.walk(extensionDir)) {
            for (var file : walk.filter(Files::isRegularFile).sorted().toList()) {
                zip.putNextEntry(new ZipEntry(stagingProjectDir.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
            }
        }
    }

    private static @NotNull List<TargetPlatform> parsePlatforms(String[] args) {
        var platforms = new LinkedHashSet<TargetPlatform>();
        for (var arg : args) {
            var normalized = arg.trim().replace('-', '_').toUpperCase(Locale.ROOT);
            try {
                platforms.add(TargetPlatform.valueOf(normalized));
            } catch (IllegalArgumentException _) {
                System.err.println("Unknown target platform '" + arg + "'. Valid values: "
                        + Arrays.toString(TargetPlatform.values()));
                System.exit(1);
            }
        }
        return List.copyOf(platforms);
    }

    private static Path buildDirFor(TargetPlatform platform) {
        return BUILD_ROOT.resolve(platform.name().toLowerCase(Locale.ROOT));
    }

    private static void requireBuildSuccess(CompileResult result, TargetPlatform platform) {
        if (result.outcome() != CompileResult.Outcome.SUCCESS) {
            System.err.println("Client library build failed for " + platform + ": " + result.outcome()
                    + "\n" + result.failureMessage()
                    + "\nbuild log:\n" + result.buildLog());
            System.exit(1);
        }
    }

    private static void printInstalled(List<Path> artifacts) {
        for (var artifact : artifacts) {
            System.out.println("Installed: " + ADDON_PROJECT_DIR
                    .resolve(EXTENSION_SUB_DIR)
                    .resolve("bin")
                    .resolve(artifact.getFileName().toString()));
        }
    }

    /// Compiles every addon `.gd3` source (see `listAddonSources`) into a native GDExtension
    /// library under `projectPath` (generated C files and the native artifact land there; only
    /// the artifact is copied on installation). The module id fixes the artifact basename
    /// (`libgdcc_for_editor_debug_<arch>.so` on Linux). All sources go into one module so
    /// cross-class references resolve.
    static CompileResult compileClientLibrary(
            Path projectPath,
            TargetPlatform targetPlatform,
            GodotVersion version
    ) throws IOException {
        return compileClientLibrary(projectPath, targetPlatform, version, COptimizationLevel.DEBUG, false);
    }

    /// Only distribution builds opt into stripping; development installs retain available symbols.
    private static CompileResult compileClientLibrary(
            Path projectPath,
            TargetPlatform targetPlatform,
            GodotVersion version,
            COptimizationLevel optimizationLevel,
            boolean stripNativeSymbols
    ) throws IOException {
        try (var api = new API()) {
            api.createModule(MODULE_ID, "GDCC Editor Extension");
            api.setCompileOptions(MODULE_ID, new CompileOptions(
                    version, projectPath.toAbsolutePath(),
                    optimizationLevel, targetPlatform,
                    false, CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT,
                    CCompilerKind.JUSTCLANG, stripNativeSymbols));
            for (var source : listAddonSources()) {
                // Preserve addon-relative paths, including utility subdirectories. The
                // res:// display label and the host-absolute path feed the compile-time class
                // metadata (`source_res_path`/`source_path`); the class-name erasure admission
                // probe requires `source_path` and fails closed without it.
                var relative = ADDON_SOURCE_DIR.relativize(source).toString().replace('\\', '/');
                api.putFile(MODULE_ID, "/src/" + relative, Files.readString(source),
                        "res://addons/gdcc/" + relative,
                        source.toAbsolutePath().toString().replace('\\', '/'));
            }
            return awaitCompile(api, api.compile(MODULE_ID));
        }
    }

    /// The virtual file and its origin must agree with the class metadata Godot sees.
    ///
    /// @param virtualPath  path in the compiler module
    /// @param displayPath  Godot `res://` path
    /// @param absolutePath source path on the host filesystem
    /// @param source       script text
    record FixtureSource(
            String virtualPath,
            String displayPath,
            String absolutePath,
            String source
    ) {
    }

    /// Compiles an arbitrary fixture source set into a native GDExtension library — the
    /// per-case counterpart of `compileClientLibrary` (engine tests that need a compiled class
    /// with a source path pointing INTO their case project copy, e.g. the class-name-erasure
    /// fixture, cannot reuse the once-per-suite addon build).
    static CompileResult compileFixtureLibrary(
            Path projectPath,
            TargetPlatform targetPlatform,
            GodotVersion version,
            String moduleId,
            String moduleName,
            List<FixtureSource> sources
    ) {
        try (var api = new API()) {
            api.createModule(moduleId, moduleName);
            api.setCompileOptions(moduleId, new CompileOptions(
                    version, projectPath.toAbsolutePath(),
                    COptimizationLevel.DEBUG, targetPlatform,
                    false, CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT, CCompilerKind.ZIG_CC));
            for (var fixture : sources) {
                api.putFile(
                        moduleId, fixture.virtualPath(), fixture.source(),
                        fixture.displayPath(), fixture.absolutePath());
            }
            return awaitCompile(api, api.compile(moduleId));
        }
    }

    private static CompileResult awaitCompile(API api, long taskId) {
        var deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(COMPILE_TIMEOUT_MINUTES);
        while (System.nanoTime() < deadline) {
            var snapshot = api.getCompileTask(taskId);
            if (snapshot.completed()) {
                return Objects.requireNonNull(snapshot.result());
            }
            try {
                //noinspection BusyWait
                Thread.sleep(250);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the client library build");
            }
        }
        throw new AssertionError("Client library build did not complete within the deadline");
    }

    /// Sort by path for a stable VFS layout. Interpreted `.gd` scripts stay out of the module.
    static List<Path> listAddonSources() throws IOException {
        try (var stream = Files.walk(ADDON_SOURCE_DIR)) {
            return stream
                    .filter(path -> path.getFileName().toString().endsWith(".gd3"))
                    .sorted()
                    .toList();
        }
    }

    /// Recursively clears `targetDir` (when it already exists) and copies `sourceDir` into it.
    /// Every `.godot/` directory is skipped so a stale editor cache (imported textures, old
    /// extension lists) can never leak into the copy. Root `bin/` outputs are also excluded so
    /// a manual project Build cannot introduce an extra extension during the test's initial scan.
    /// The test installs its own fresh library and `extension_list.cfg` afterwards.
    static void copyProject(Path sourceDir, Path targetDir) throws IOException {
        if (Files.exists(targetDir)) {
            clearDirectory(targetDir);
        }
        Files.createDirectories(targetDir);
        try (var walk = Files.walk(sourceDir)) {
            for (var source : walk.toList()) {
                var relative = sourceDir.relativize(source);
                if (isInsideGodotCache(relative) || relative.getName(0).toString().equals("bin")) {
                    continue;
                }
                var target = targetDir.resolve(relative);
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(source, target,
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    /// Root-level installation used by the bootstrap engine test's project copy: `bin/` and the
    /// `.gdextension` sit at the project root, and `.godot/extension_list.cfg` is written
    /// because the copy is launched through plain `-s` runtime mode without an editor scan.
    static void installExtension(
            Path projectDir,
            List<Path> artifacts,
            String extensionFileName,
            COptimizationLevel optimizationLevel,
            TargetPlatform targetPlatform,
            GodotVersion version
    ) throws IOException {
        installExtension(projectDir, "", artifacts, extensionFileName, optimizationLevel, targetPlatform, true, version);
    }

    static void installExtension(
            Path projectDir,
            String extensionSubDir,
            List<Path> artifacts,
            String extensionFileName,
            COptimizationLevel optimizationLevel,
            TargetPlatform targetPlatform,
            boolean writeExtensionList
    ) throws IOException {
        installExtension(projectDir, extensionSubDir, artifacts, extensionFileName, optimizationLevel,
                targetPlatform, writeExtensionList, INSTALL_TARGET);
    }

    /// Installs compiled native artifacts as a loadable GDExtension: copies them into `bin/`
    /// under the extension directory and writes the `.gdextension` metadata pointing at the
    /// single dynamic library among them.
    ///
    /// `extensionSubDir` is the extension directory relative to the project root (`""` for the
    /// root itself, `"addons/gdcc"` for the in-place addon install); resource paths inside the
    /// metadata are derived from it. `writeExtensionList` controls whether
    /// `.godot/extension_list.cfg` is (re)written — needed for plain runtime launches, harmful
    /// for the in-place install where the editor manages its own cache.
    static void installExtension(
            Path projectDir,
            String extensionSubDir,
            List<Path> artifacts,
            String extensionFileName,
            COptimizationLevel optimizationLevel,
            TargetPlatform targetPlatform,
            boolean writeExtensionList,
            GodotVersion version
    ) throws IOException {
        var resourcePrefix = "res://" + (extensionSubDir.isEmpty() ? "" : extensionSubDir + "/");
        var extensionDir = projectDir.resolve(extensionSubDir);
        var binDir = extensionDir.resolve("bin");
        Files.createDirectories(binDir);
        var library = copyArtifactsAndFindLibrary(artifacts, binDir, targetPlatform.toString());
        writeExtensionMetadata(
                extensionDir.resolve(extensionFileName),
                GdextensionMetadataFile.render(
                        resourcePrefix + "bin/" + library.getFileName(), optimizationLevel, targetPlatform, version));
        if (writeExtensionList) {
            writeExtensionListFile(projectDir, resourcePrefix + extensionFileName);
        }
    }

    /// Multi-platform variant of `installExtension`: copies every platform's artifacts into the
    /// same `bin/` and registers each platform's dynamic library with an arch-qualified key in
    /// one `.gdextension` (unqualified keys would collide across same-family architectures).
    static void installMultiPlatformExtension(
            Path projectDir,
            String extensionSubDir,
            LinkedHashMap<TargetPlatform, List<Path>> artifactsByPlatform,
            String extensionFileName,
            COptimizationLevel optimizationLevel,
            boolean writeExtensionList
    ) throws IOException {
        var resourcePrefix = "res://" + (extensionSubDir.isEmpty() ? "" : extensionSubDir + "/");
        var extensionDir = projectDir.resolve(extensionSubDir);
        var binDir = extensionDir.resolve("bin");
        Files.createDirectories(binDir);
        var libraryPathByPlatform = new LinkedHashMap<TargetPlatform, String>();
        for (var entry : artifactsByPlatform.entrySet()) {
            var library = copyArtifactsAndFindLibrary(entry.getValue(), binDir, entry.getKey().toString());
            libraryPathByPlatform.put(entry.getKey(), resourcePrefix + "bin/" + library.getFileName());
        }
        writeExtensionMetadata(
                extensionDir.resolve(extensionFileName),
                GdextensionMetadataFile.renderMultiPlatform(libraryPathByPlatform, optimizationLevel, INSTALL_TARGET));
        if (writeExtensionList) {
            writeExtensionListFile(projectDir, resourcePrefix + extensionFileName);
        }
    }

    /// Post-processing applied to EVERY installed `.gdextension`: the addon registers a
    /// `ScriptLanguageExtension` whose instance the engine's `ScriptServer` stores as a raw
    /// pointer, so a hot reload (which destroys and recreates the extension's instances)
    /// would leave the editor holding a dangling pointer. The backend renderer deliberately
    /// keeps emitting `reloadable = true` (its own contract is unchanged); the rewrite lives
    /// here, at the single point all install exits funnel through. Fails fast when the
    /// upstream marker is missing so a renderer format drift can never silently ship a
    /// reloadable language extension.
    private static void writeExtensionMetadata(Path target, String rendered) throws IOException {
        if (!rendered.contains(RELOADABLE_TRUE_MARKER)) {
            throw new IllegalStateException("Rendered .gdextension metadata does not contain '"
                    + RELOADABLE_TRUE_MARKER + "'; the renderer format must have drifted.");
        }
        Files.writeString(
                target,
                rendered.replace(RELOADABLE_TRUE_MARKER, RELOADABLE_FALSE_MARKER),
                StandardCharsets.UTF_8
        );
    }

    /// Copies the artifacts into `binDir` and returns the copied single dynamic library.
    /// Auxiliary artifacts (e.g. PDB files) ride along; exactly one loadable library per call
    /// is contractual.
    private static @NotNull Path copyArtifactsAndFindLibrary(
            List<Path> artifacts,
            Path binDir,
            String platformContext
    ) throws IOException {
        Path library = null;
        for (var artifact : artifacts) {
            if (!Files.exists(artifact)) {
                throw new IOException("Artifact not found: " + artifact);
            }
            var copied = binDir.resolve(artifact.getFileName().toString());
            Files.copy(artifact, copied, StandardCopyOption.REPLACE_EXISTING);
            if (isDynamicLibrary(copied.getFileName().toString())) {
                if (library != null) {
                    throw new IOException("Multiple dynamic library artifacts for " + platformContext
                            + ": " + library + " and " + copied);
                }
                library = copied;
            }
        }
        if (library == null) {
            throw new IOException("No dynamic library artifact for " + platformContext);
        }
        return library;
    }

    private static void writeExtensionListFile(Path projectDir, String extensionResourcePath) throws IOException {
        var extensionListPath = projectDir.resolve(".godot").resolve("extension_list.cfg");
        Files.createDirectories(extensionListPath.getParent());
        Files.writeString(extensionListPath, extensionResourcePath + "\n", StandardCharsets.UTF_8);
    }

    /// Returns whether the file name can be loaded through Godot's GDExtension library table.
    /// Shared with the bootstrap test, which asserts exactly one loadable library per build
    /// (auxiliary artifacts like PDB files may legally accompany it).
    static boolean isDynamicLibrary(String fileName) {
        return fileName.endsWith(".dll")
                || fileName.endsWith(".so")
                || fileName.endsWith(".dylib")
                || fileName.endsWith(".wasm");
    }

    private static boolean isInsideGodotCache(Path relativePath) {
        for (var part : relativePath) {
            if (part.toString().equals(".godot")) {
                return true;
            }
        }
        return false;
    }

    /// Deletes the directory content bottom-up, keeping the root directory itself.
    private static void clearDirectory(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(dir)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
