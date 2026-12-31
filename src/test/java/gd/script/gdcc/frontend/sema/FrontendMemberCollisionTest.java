package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.EngineMemberKind;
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

    private FrontendModule engineModule(String declaration, DiagnosticManager reports) {
        return engineModule("Node2D", declaration, reports);
    }

    private FrontendModule engineModule(String engine, String declaration, DiagnosticManager reports) {
        var leaf = parser.parseUnit(Path.of("leaf.gd"), "class_name Leaf\nextends Middle\n" + declaration + "\n", reports);
        var mid = parser.parseUnit(Path.of("mid.gd"), "class_name Middle\nextends " + engine + "\n", reports);
        assertTrue(reports.isEmpty(), () -> reports.snapshot().toString());
        return new FrontendModule("engineNames", List.of(leaf, mid));
    }

    @ParameterizedTest
    @CsvSource({
            "Node2D, visible, true, true",
            "Node2D, ready, true, true",
            "Node2D, NOTIFICATION_READY, true, true",
            "Node2D, ProcessMode, true, true",
            "Node2D, PROCESS_MODE_INHERIT, true, true",
            "Control, custom_maximum_size, false, true",
            "AnimationNodeBlendSpace2D, triangles, true, false",
            "RefCounted, visible, false, false"
    })
    void checksAccessorRegistrationAgainstOnlyTheTargetEngineAncestors(String engine, String method,
                                                                       boolean occupied451, boolean occupied480)
            throws IOException {
        for (var version : GodotVersion.values()) {
            var reports = new DiagnosticManager();
            var module = engineModule(engine, """
                    var shown: bool: get = %s, set = set_shown
                    func %s() -> bool: return shown
                    func set_shown(value: bool) -> void: shown = value
                    """.formatted(method, method), reports);
            var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(version));
            var lowered = new FrontendLoweringPassManager().lower(module, registry, reports);
            var all = reports.snapshot().asList();
            var occupied = version == GodotVersion.V480 ? occupied480 : occupied451;
            assertNotNull(lowered, all::toString);
            var owner = lowered.getClassDefs().stream().filter(c -> !c.getProperties().isEmpty()).findFirst().orElseThrow();
            assertEquals(method, owner.getProperties().getFirst().getGetterFunc());
            assertEquals(occupied, EngineMemberKind.hasNonMethodAncestor(registry, owner, method));
            var warnings = all.stream().filter(d -> d.severity() == FrontendDiagnosticSeverity.WARNING).toList();
            assertEquals(warnings, all);
            assertEquals(occupied && version == GodotVersion.V480 ? 1 : 0, warnings.size(), all::toString);
            if (!warnings.isEmpty()) {
                assertEquals("sema.class_skeleton", warnings.getFirst().category());
                assertEquals(4, warnings.getFirst().range().start().line());
                assertTrue(warnings.getFirst().message().contains("Leaf." + method));
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
            "func position(): pass, instance method, Node2D.position, property, WARNING",
            "static func ready(): pass, static method, Node.ready, signal, WARNING",
            "func NOTIFICATION_READY(): pass, instance method, Node.NOTIFICATION_READY, constant, WARNING",
            "func ProcessMode(): pass, instance method, Node.ProcessMode, enum, WARNING",
            "func PROCESS_MODE_INHERIT(): pass, instance method, Node.PROCESS_MODE_INHERIT, enum value, WARNING",
            "func get_index(): pass, instance method, Node.get_index, non-virtual method, ERROR",
            "func draw_ellipse(): pass, instance method, CanvasItem.draw_ellipse, non-virtual method, ERROR",
            "var position: Vector2, instance property, Node2D.position, property, ERROR",
            "var get_index: int, instance property, Node.get_index, non-virtual method, ERROR",
            "var PROCESS_MODE_INHERIT: int, instance property, Node.PROCESS_MODE_INHERIT, enum value, ERROR",
            "signal draw_ellipse, signal, CanvasItem.draw_ellipse, non-virtual method, ERROR",
            "signal PROCESS_MODE_ALWAYS, signal, Node.PROCESS_MODE_ALWAYS, enum value, ERROR"
    })
    void checksEngineNamesOnlyForUniqueMemberTargets(String declaration, String local, String qualified,
                                                     String inherited, FrontendDiagnosticSeverity severity) throws IOException {
        for (var version : GodotVersion.values()) {
            var reports = new DiagnosticManager();
            var lowered = new FrontendLoweringPassManager().lower(engineModule(declaration, reports),
                    new ClassRegistry(ExtensionApiLoader.loadVersion(version)), reports);
            var all = reports.snapshot().asList();
            assertEquals(version == GodotVersion.V480 && severity == FrontendDiagnosticSeverity.ERROR,
                    lowered == null, all::toString);
            var conflicts = all.stream().filter(d -> d.category().equals("sema.class_skeleton")).toList();
            if (version == GodotVersion.V451) {
                assertTrue(conflicts.isEmpty(), all::toString);
                continue;
            }
            assertEquals(1, conflicts.size(), all::toString);
            var conflict = conflicts.getFirst();
            assertEquals(severity, conflict.severity());
            assertEquals("leaf.gd", conflict.sourcePath());
            assertEquals(3, conflict.range().start().line());
            assertTrue(conflict.message().contains(local + " 'Leaf."), conflict::message);
            assertTrue(conflict.message().contains(inherited + " '" + qualified + "'"), conflict::message);
        }
    }

    @Test
    void keepsTypeCheckingAfterEngineMethodCollision() throws IOException {
        var module = engineModule("func get_index() -> int:\n    return \"bad\"", diagnostics);
        assertNull(new FrontendLoweringPassManager().lower(module,
                new ClassRegistry(ExtensionApiLoader.loadVersion(GodotVersion.V480)), diagnostics));
        var errors = diagnostics.snapshot().asList().stream().filter(d -> d.severity() == FrontendDiagnosticSeverity.ERROR).toList();
        assertTrue(errors.stream().anyMatch(d -> d.category().equals("sema.class_skeleton") && d.range().start().line() == 3));
        assertTrue(errors.stream().anyMatch(d -> d.category().equals("sema.type_check") && d.range().start().line() == 4));
    }

    @Test
    void virtualMethodsAndInitializersDoNotOccupyEngineNames() throws IOException {
        for (var version : GodotVersion.values()) {
            var reports = new DiagnosticManager();
            var module = engineModule("""
                    func _init() -> void: pass
                    static func _static_init() -> void: pass
                    func _ready() -> void: pass
                    """, reports);
            assertNotNull(new FrontendLoweringPassManager().lower(module,
                    new ClassRegistry(ExtensionApiLoader.loadVersion(version)), reports), () -> reports.snapshot().toString());
            assertTrue(reports.isEmpty(), () -> reports.snapshot().toString());
        }
    }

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
    @CsvSource({
            "func key(): pass, signal key, 3",
            "signal key, func key(): pass, 4",
            "static func key(): pass, var key: int, 3",
            "var key: int, static func key(): pass, 4"
    })
    void sameClassConflictIsOnMethodRegardlessOfSourceOrder(String first, String second, int methodLine) throws IOException {
        checkLeafConflict(module("pass", first + "\n" + second), methodLine, "Leaf", "key");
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
