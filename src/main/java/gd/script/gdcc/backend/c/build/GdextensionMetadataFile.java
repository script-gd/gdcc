package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class GdextensionMetadataFile {
    public static final @NotNull String ENTRY_SYMBOL = "gdextension_entry";
    private static final String WEB_FEATURES = ".wasm32.nothreads.web_extensions";
    public static final String WEB_PROJECT_KEY = "web" + WEB_FEATURES;

    private GdextensionMetadataFile() {
    }

    public static @NotNull Path write(
            @NotNull Path metadataPath,
            @NotNull Path libraryPath,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform,
            @NotNull GodotVersion version
    ) throws IOException {
        var metadataDir = Objects.requireNonNull(metadataPath, "metadataPath must not be null")
                .toAbsolutePath()
                .normalize()
                .getParent();
        if (metadataDir != null) {
            Files.createDirectories(metadataDir);
        }
        var libraryText = metadataDir == null
                ? pathText(libraryPath)
                : pathText(metadataDir.relativize(libraryPath.toAbsolutePath().normalize()));
        Files.writeString(
                metadataPath,
                render(libraryText, optimizationLevel, targetPlatform, version),
                StandardCharsets.UTF_8
        );
        return metadataPath;
    }

    /// Renders the single-platform metadata. `reloadable = true` is always declared (both
    /// here and in `renderMultiPlatform`): the editor only honors hot reload for `reloadable`
    /// extensions, and the engine ignores the flag for release exports, so no CLI opt-out is
    /// needed. For hot reload to work, every creatable class must supply
    /// `recreate_instance_func`; otherwise Godot disables it for the whole extension.
    /// Web libraries share the flag but omit the reload callbacks.
    public static @NotNull String render(
            @NotNull String libraryPath,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform,
            @NotNull GodotVersion version
    ) {
        var key = libraryKey(optimizationLevel, targetPlatform);
        var compatibilityKeys = compatibilityLibraryKeys(targetPlatform);
        var libraries = new StringBuilder();
        libraries.append(key).append(" = \"").append(Objects.requireNonNull(libraryPath, "libraryPath must not be null")).append("\"");
        for (var compatibilityKey : compatibilityKeys) {
            if (compatibilityKey.equals(key)) {
                continue;
            }
            libraries.append("\n").append(compatibilityKey).append(" = \"").append(libraryPath).append("\"");
        }
        return renderDescriptor(version, libraries);
    }

    public static @NotNull String libraryKey(
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform
    ) {
        return platformFeature(targetPlatform)
                + "."
                + Objects.requireNonNull(optimizationLevel, "optimizationLevel must not be null")
                .name()
                .toLowerCase(Locale.ROOT)
                + (targetPlatform == TargetPlatform.WEB_WASM32 ? WEB_FEATURES : "");
    }

    /// Renders metadata with one arch-qualified `[libraries]` entry per platform, used when a
    /// single install ships binaries for several platforms or architectures (an unqualified
    /// `libraryKey` would collide for two builds of the same platform family, e.g. Linux
    /// x86_64 vs AArch64). Every platform also gets a release/debug compatibility alias
    /// pointing at the same binary, mirroring `render(...)`'s compatibility keys.
    public static @NotNull String renderMultiPlatform(
            @NotNull java.util.Map<TargetPlatform, String> libraryPathByPlatform,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull GodotVersion version
    ) {
        if (libraryPathByPlatform.isEmpty()) {
            throw new IllegalArgumentException("libraryPathByPlatform must not be empty");
        }
        var compatibilityLevel = optimizationLevel == COptimizationLevel.DEBUG
                ? COptimizationLevel.RELEASE
                : COptimizationLevel.DEBUG;
        var libraries = new StringBuilder();
        for (var entry : libraryPathByPlatform.entrySet()) {
            var libraryPath = Objects.requireNonNull(entry.getValue(), "libraryPath must not be null");
            if (!libraries.isEmpty()) {
                libraries.append("\n");
            }
            libraries.append(archQualifiedLibraryKey(optimizationLevel, entry.getKey()))
                    .append(" = \"").append(libraryPath).append("\"")
                    .append("\n")
                    .append(archQualifiedLibraryKey(compatibilityLevel, entry.getKey()))
                    .append(" = \"").append(libraryPath).append("\"");
        }
        return renderDescriptor(version, libraries);
    }

    private static @NotNull String renderDescriptor(@NotNull GodotVersion version, @NotNull StringBuilder libraries) {
        return """
                [configuration]

                entry_symbol = "%s"
                compatibility_minimum = "%s"
                reloadable = true

                [libraries]
                %s
                """.formatted(
                ENTRY_SYMBOL,
                version.compatibilityMinimum,
                libraries
        );
    }

    /// Arch-qualified library key (`linux.debug.arm64`) using Godot's architecture names —
    /// which differ from gdcc's `HardwareArchitecture` spellings (`aarch64` → `arm64`).
    public static @NotNull String archQualifiedLibraryKey(
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform
    ) {
        var key = libraryKey(optimizationLevel, targetPlatform);
        return targetPlatform == TargetPlatform.WEB_WASM32 ? key : key + "." + godotArchitectureName(targetPlatform);
    }

    private static @NotNull String godotArchitectureName(@NotNull TargetPlatform targetPlatform) {
        return targetPlatform.godotArchitectureFeature();
    }

    private static @NotNull String platformFeature(@NotNull TargetPlatform targetPlatform) {
        return Objects.requireNonNull(targetPlatform, "targetPlatform must not be null").godotPlatformFeature();
    }

    private static @NotNull List<String> compatibilityLibraryKeys(@NotNull TargetPlatform targetPlatform) {
        return List.of(libraryKey(COptimizationLevel.RELEASE, targetPlatform),
                libraryKey(COptimizationLevel.DEBUG, targetPlatform));
    }

    private static @NotNull String pathText(@NotNull Path path) {
        return path.toString().replace('\\', '/');
    }
}
