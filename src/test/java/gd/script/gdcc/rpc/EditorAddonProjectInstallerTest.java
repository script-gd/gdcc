package gd.script.gdcc.rpc;

import gd.script.gdcc.backend.c.build.TargetPlatform;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("editor_addon")
class EditorAddonProjectInstallerTest {
    @Test
    void distributionRequiresBothMacArchitecturesAndBindsBothModes(@TempDir Path root) throws IOException {
        var source = Files.createDirectory(root.resolve("addon"));
        var stage = root.resolve("stage");
        var archive = root.resolve("addon.zip");
        var libraries = new LinkedHashMap<TargetPlatform, List<Path>>();
        var names = Map.of(
                TargetPlatform.LINUX_X86_64, "linux.x86_64.so", TargetPlatform.LINUX_AARCH64, "linux.arm64.so",
                TargetPlatform.WINDOWS_X86_64, "windows.x86_64.dll", TargetPlatform.MACOS_AARCH64, "macos.arm64.dylib",
                TargetPlatform.MACOS_X86_64, "macos.x86_64.dylib");
        for (var entry : names.entrySet()) {
            libraries.put(entry.getKey(), List.of(Files.writeString(root.resolve(entry.getValue()), entry.getValue())));
        }
        var intel = libraries.remove(TargetPlatform.MACOS_X86_64);
        assertThrows(IOException.class, () -> EditorAddonProjectInstaller.writeDistribution(source, stage, libraries, archive));
        assertFalse(Files.exists(archive));
        libraries.put(TargetPlatform.MACOS_X86_64, intel);
        EditorAddonProjectInstaller.writeDistribution(source, stage, libraries, archive);
        try (var zip = new ZipFile(archive.toFile())) {
            var descriptor = new String(zip.getInputStream(zip.getEntry("addons/gdcc/gdcc_for_editor.gdextension")).readAllBytes());
            assertTrue(descriptor.contains("reloadable = false"));
            for (var name : names.values()) {
                var parts = name.split("\\.");
                var path = "addons/gdcc/bin/" + name;
                assertEquals(name, new String(zip.getInputStream(zip.getEntry(path)).readAllBytes()));
                for (var mode : List.of("debug", "release")) {
                    assertTrue(descriptor.contains(parts[0] + "." + mode + "." + parts[1] + " = \"res://" + path + "\""), descriptor);
                }
            }
        }
    }

    @Test
    void copyProjectExcludesCachesAndGameBuildsButKeepsAddonResources(@TempDir Path tempDir) throws IOException {
        var source = Files.createDirectories(tempDir.resolve("source"));
        Files.createDirectories(source.resolve(".godot"));
        Files.writeString(source.resolve(".godot/extension_list.cfg"), "res://bin/gdcc.gdextension");
        Files.createDirectories(source.resolve("bin"));
        Files.writeString(source.resolve("bin/gdcc.gdextension"), "game build");
        Files.writeString(source.resolve("bin/game.dll"), "game library");
        Files.createDirectories(source.resolve("addons/gdcc/bin"));
        Files.writeString(source.resolve("addons/gdcc/bin/editor.dll"), "editor library");
        Files.writeString(source.resolve("project.godot"), "project settings");
        var target = tempDir.resolve("target");

        EditorAddonProjectInstaller.copyProject(source, target);

        assertFalse(Files.exists(target.resolve(".godot")));
        assertFalse(Files.exists(target.resolve("bin")));
        assertEquals("editor library", Files.readString(target.resolve("addons/gdcc/bin/editor.dll")));
        assertEquals("project settings", Files.readString(target.resolve("project.godot")));
        assertEquals("game library", Files.readString(source.resolve("bin/game.dll")));
    }
}
