package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// Pins the `.gdextension` rendering: arch-qualified Godot library keys (Godot's `arm64`
/// spelling, not gdcc's `aarch64`) plus debug/release compatibility aliases, because two
/// builds of the same platform family would otherwise collide on one key. Both render entry
/// points must also declare `reloadable = true` — the editor-side hot reload prerequisite.
class GdextensionMetadataFileTest {
    @ParameterizedTest
    @CsvSource({"V451,4.5", "V480,4.8"})
    void renderEmitsReloadableConfigurationWithCompatibilityKeys(GodotVersion version, String minimum) {
        var rendered = GdextensionMetadataFile.render(
                "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so",
                COptimizationLevel.DEBUG,
                TargetPlatform.LINUX_X86_64, version);

        assertEquals("""
                [configuration]

                entry_symbol = "gdextension_entry"
                compatibility_minimum = "%s"
                reloadable = true

                [libraries]
                linux.debug = "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so"
                linux.release = "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so"
                """.formatted(minimum), rendered);
    }

    @ParameterizedTest
    @CsvSource({"V451,4.5", "V480,4.8"})
    void renderMultiPlatformEmitsArchQualifiedKeysWithCompatibilityAliases(GodotVersion version, String minimum) {
        var libraryPathByPlatform = new LinkedHashMap<TargetPlatform, String>();
        libraryPathByPlatform.put(TargetPlatform.WINDOWS_X86_64, "res://addons/gdcc/bin/gdcc_for_editor_debug_x86_64.dll");
        libraryPathByPlatform.put(TargetPlatform.LINUX_X86_64, "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so");
        libraryPathByPlatform.put(TargetPlatform.LINUX_AARCH64, "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.so");
        libraryPathByPlatform.put(TargetPlatform.MACOS_AARCH64, "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.dylib");

        var rendered = GdextensionMetadataFile.renderMultiPlatform(libraryPathByPlatform, COptimizationLevel.DEBUG, version);

        assertEquals("""
                [configuration]

                entry_symbol = "gdextension_entry"
                compatibility_minimum = "%s"
                reloadable = true

                [libraries]
                windows.debug.x86_64 = "res://addons/gdcc/bin/gdcc_for_editor_debug_x86_64.dll"
                windows.release.x86_64 = "res://addons/gdcc/bin/gdcc_for_editor_debug_x86_64.dll"
                linux.debug.x86_64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so"
                linux.release.x86_64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_x86_64.so"
                linux.debug.arm64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.so"
                linux.release.arm64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.so"
                macos.debug.arm64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.dylib"
                macos.release.arm64 = "res://addons/gdcc/bin/libgdcc_for_editor_debug_aarch64.dylib"
                """.formatted(minimum), rendered);
    }

    @Test
    void archQualifiedLibraryKeyCoversEveryPlatformWithGodotArchNames() {
        var expectedKeys = new LinkedHashMap<TargetPlatform, String>();
        expectedKeys.put(TargetPlatform.WINDOWS_X86_64, "windows.debug.x86_64");
        expectedKeys.put(TargetPlatform.WINDOWS_AARCH64, "windows.debug.arm64");
        expectedKeys.put(TargetPlatform.LINUX_X86_64, "linux.debug.x86_64");
        expectedKeys.put(TargetPlatform.LINUX_AARCH64, "linux.debug.arm64");
        expectedKeys.put(TargetPlatform.LINUX_RISCV64, "linux.debug.rv64");
        expectedKeys.put(TargetPlatform.MACOS_X86_64, "macos.debug.x86_64");
        expectedKeys.put(TargetPlatform.MACOS_AARCH64, "macos.debug.arm64");
        expectedKeys.put(TargetPlatform.ANDROID_X86_64, "android.debug.x86_64");
        expectedKeys.put(TargetPlatform.ANDROID_AARCH64, "android.debug.arm64");
        expectedKeys.put(TargetPlatform.WEB_WASM32, "web.debug.wasm32.nothreads.web_extensions");

        for (var entry : expectedKeys.entrySet()) {
            assertEquals(entry.getValue(),
                    GdextensionMetadataFile.archQualifiedLibraryKey(COptimizationLevel.DEBUG, entry.getKey()));
        }
        // The whole enum must be covered; a new platform missing from the mapping fails here.
        assertEquals(TargetPlatform.values().length, expectedKeys.size());
    }

    @Test
    void bothWebAliasesRequireSingleThreadedExtensionSupport() {
        var expected = """
                web.release.wasm32.nothreads.web_extensions = "demo.wasm"
                web.debug.wasm32.nothreads.web_extensions = "demo.wasm"
                """;
        var web = TargetPlatform.WEB_WASM32;
        var rendered = GdextensionMetadataFile.render("demo.wasm", COptimizationLevel.RELEASE, web, GodotVersion.V480);
        assertEquals(expected, rendered.split("\\[libraries]\\n")[1]);
        var libraries = new LinkedHashMap<TargetPlatform, String>();
        libraries.put(web, "demo.wasm");
        assertEquals(rendered, GdextensionMetadataFile.renderMultiPlatform(
                libraries, COptimizationLevel.RELEASE, GodotVersion.V480));
    }

    @Test
    void renderMultiPlatformRejectsEmptyInput() {
        assertThrows(IllegalArgumentException.class,
                () -> GdextensionMetadataFile.renderMultiPlatform(new LinkedHashMap<>(), COptimizationLevel.DEBUG, GodotVersion.V451));
    }
}
