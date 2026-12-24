package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendMemberCollisionTest {
    private final GdScriptParserService parser = new GdScriptParserService();
    private final DiagnosticManager diagnostics = new DiagnosticManager();

    private FrontendModule module(String parent, String child) {
        var leaf = parser.parseUnit(Path.of("leaf.gd"), "class_name Leaf\nextends Middle\n" + child + "\n", diagnostics);
        var mid = parser.parseUnit(Path.of("mid.gd"), "class_name Middle\nextends Ancestor\n", diagnostics);
        var root = parser.parseUnit(Path.of("base.gd"), "class_name Ancestor\nextends Node\n" + parent + "\n", diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> diagnostics.snapshot().toString());
        return new FrontendModule("members", List.of(leaf, mid, root));
    }

    private void checkLeafConflict(FrontendModule module, int line, String... fragments) throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        assertNull(new FrontendLoweringPassManager().lower(module, registry, diagnostics));
        var conflicts = diagnostics.snapshot().asList().stream().filter(d -> d.category().equals("sema.class_skeleton")).toList();
        assertEquals(1, conflicts.size(), () -> diagnostics.snapshot().toString());
        var conflict = conflicts.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, conflict.severity());
        assertEquals("leaf.gd", conflict.sourcePath());
        assertEquals(line, conflict.range().start().line());
        for (var fragment : fragments) {
            assertTrue(conflict.message().contains(fragment), conflict::message);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "static func key(): pass, static func key(): pass, static method, static method",
            "static func key(): pass, func key(): pass, static method, instance method",
            "func key(): pass, static func key(): pass, instance method, static method",
            "var key: int, var key: int, instance property, instance property",
            "func key(): pass, var key: int, instance method, instance property",
            "static func key(): pass, var key: int, static method, instance property",
            "signal key, var key: int, signal, instance property",
            "var key: int, func key(): pass, instance property, instance method",
            "signal key, func key(): pass, signal, instance method",
            "signal key, static func key(): pass, signal, static method",
            "func key(): pass, signal key, instance method, signal",
            "static func key(): pass, signal key, static method, signal",
            "var key: int, signal key, instance property, signal"
    })
    void checksGrandparentEvenWhenChildIsParsedFirst(String parent, String child, String inherited, String local)
            throws IOException {
        checkLeafConflict(module(parent, child), 3, "Ancestor", "Leaf", "key", inherited, local);
    }

    @ParameterizedTest
    @CsvSource({"signal key, func key(): pass", "var key: int, static func key(): pass"})
    void sameClassConflictIsOnMethodRegardlessOfSourceOrder(String member, String method) throws IOException {
        checkLeafConflict(module("pass", method + "\n" + member), 3, "Leaf", "key");
    }

    @Test
    void checksNestedClassHierarchy() throws IOException {
        checkLeafConflict(module("pass", """
                class Base:
                    var key: int
                class Derived extends Base:
                    var key: int
                """), 6, "Base", "Derived", "key");
    }

    @Test
    void stillChecksTheRejectedMethodsBody() throws IOException {
        checkLeafConflict(module("signal key", """
                func key() -> int:
                    return "wrong type"
                """), 3, "signal", "instance method");
        assertTrue(diagnostics.snapshot().asList().stream().anyMatch(d -> d.category().equals("sema.type_check")
                        && d.severity() == FrontendDiagnosticSeverity.ERROR && d.range().start().line() == 4),
                () -> diagnostics.snapshot().toString());
    }

    @Test
    void preservesOverridesSignalsIndependentClassesAndNonRegisteredMembers() throws IOException {
        var module = module("""
                func key() -> int: return 1
                signal changed
                static func _static_init() -> void: pass
                static var storage: int
                """, """
                func key() -> int: return 2
                signal changed
                static func _static_init() -> void: pass
                var storage: int
                class Unrelated:
                    static func key() -> void: pass
                    var changed: int
                """);
        assertNotNull(new FrontendLoweringPassManager().lower(module,
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics), () -> diagnostics.snapshot().toString());
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.snapshot().toString());
    }
}
