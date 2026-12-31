package gd.script.gdcc.util;

import gd.script.justclang.Target;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GdccVersionTest {
    @Test
    void currentAgreesWithGeneratedMetadataAndPackagedJar() throws Exception {
        var metadata = new Properties();
        try (var stream = GdccVersion.class.getResourceAsStream("/gdcc-version.properties")) {
            metadata.load(stream);
        }
        var compilerJar = Path.of(Target.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var first = GdccVersion.current();
        var jar = System.getProperty("gdcc.test.jar");
        if (jar != null) {
            assertEquals("gdcc-" + first.version() + ".jar", Path.of(jar).getFileName().toString());
        }
        assertAll(
                () -> assertEquals(metadata.getProperty("version"), first.version()),
                () -> assertEquals("justclang-" + first.justclang() + ".jar", compilerJar.getFileName().toString()),
                () -> assertFalse(first.branch().isBlank()),
                () -> assertTrue(first.commit().matches("unknown|[0-9a-fA-F]{7,}"), first.commit())
        );
    }

    @Test
    void legacyMetadataDoesNotInventACompilerVersion() {
        var metadata = new Properties();
        metadata.setProperty("version", "1.0");
        assertEquals("unknown", GdccVersion.fromProperties(metadata).justclang());
        metadata.setProperty("justclang", "  ");
        assertEquals("unknown", GdccVersion.fromProperties(metadata).justclang());
    }

    @Test
    void displayTextIncludesVersionBranchAndCommit() {
        var info = GdccVersion.current();

        assertEquals("gdcc " + info.version() + " (" + info.branch() + " " + info.commit() + ")", GdccVersion.displayText());
    }
}
