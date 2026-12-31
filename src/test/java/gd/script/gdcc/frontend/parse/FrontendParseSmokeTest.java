package gd.script.gdcc.frontend.parse;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FrontendParseSmokeTest {
    @Test
    void parseUnitMapsMalformedScriptToFrontendErrorDiagnostic() {
        var source = """
                class_name Broken
                extends Node
                
                func _ready(
                    pass
                """;

        var parserService = new GdScriptParserService();
        var diagnostics = new DiagnosticManager();
        var sourcePath = Path.of("tmp", "broken.gd");
        var unit = parserService.parseUnit(sourcePath, source, diagnostics);
        var snapshot = diagnostics.snapshot();

        assertNotNull(unit.ast());
        assertFalse(snapshot.isEmpty());
        assertTrue(
                snapshot.asList().stream()
                        .anyMatch(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
        );

        var firstDiagnostic = snapshot.getFirst();
        assertEquals(FrontendDiagnostic.sourcePathText(sourcePath), firstDiagnostic.sourcePath());
    }
}
