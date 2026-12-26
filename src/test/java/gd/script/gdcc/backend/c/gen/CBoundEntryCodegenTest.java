package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CBoundEntryCodegenTest {
    private static CodegenContext context() throws IOException {
        var project = new ProjectInfo("bindings", GodotVersion.V451, Path.of(".")) {
        };
        return new CodegenContext(project, new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static LirFunctionDef method(LirClassDef owner, String name) {
        var method = new LirFunctionDef(name);
        method.setReturnType(GdVoidType.VOID);
        method.addParameter(new LirParameterDef("self", new GdObjectType(owner.getName()), null, method));
        owner.addFunction(method);
        return method;
    }

    private static CGenHelper helper(LirClassDef... owners) throws IOException {
        var context = context();
        for (var owner : owners) {
            context.classRegistry().addGdccClass(owner);
        }
        return new CGenHelper(context, List.of(owners));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyTheSlotIntroducerRegistersDispatch(boolean coroutine) throws Exception {
        var root = new LirClassDef("Root", "Node");
        var base = new LirClassDef("Base", "Root");
        var mid = new LirClassDef("Mid", "Base");
        var leaf = new LirClassDef("Leaf", "Mid");
        var sibling = new LirClassDef("Sibling", "Root");
        var first = method(base, "score");
        var second = method(mid, "score");
        var last = method(leaf, "score");
        for (var score : List.of(first, second, last)) {
            score.setCoroutine(coroutine);
            score.addParameter(new LirParameterDef("count", GdIntType.INT, "default_count", score));
        }
        var independent = method(sibling, "score");
        var own = method(leaf, "own");
        var helper = helper(root, base, mid, leaf, sibling);

        assertEquals("Base_score$dispatch", helper.renderRegistrationEntry(base, first));
        assertTrue(helper.renderRegistrationEntry(mid, second).isEmpty());
        assertTrue(helper.renderRegistrationEntry(leaf, last).isEmpty());
        assertEquals("Sibling_score$bound", helper.renderRegistrationEntry(sibling, independent));
        assertEquals("Leaf_own$bound", helper.renderRegistrationEntry(leaf, own));
        assertEquals("&Base_score$default_ud", helper.renderBoundUserdata(base, first));
        assertEquals("&Leaf_score$default_ud", helper.renderBoundUserdata(leaf, last));
        assertEquals("Leaf_own", helper.renderBoundUserdata(leaf, own));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyNativeCallbacksOnNonToolClassesNeedAFrameGate(boolean tool) throws Exception {
        var owner = new LirClassDef("Actor", "Node");
        owner.setTool(tool);
        var process = method(owner, "_process");
        process.addParameter(new LirParameterDef("delta", GdFloatType.FLOAT, null, process));
        var helper = helper(owner);
        assertEquals(!tool, helper.needsEditorFrameGate(owner, process));
        assertEquals(tool ? "Actor__process$bound" : "Actor__process$virtual",
                helper.renderVirtualEntryName(owner, process.getName()));
        assertEquals("Actor__process$bound", helper.renderRegistrationEntry(owner, process));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Node", "ScriptLanguageExtension", "PhysicsServer2DExtension", "PhysicsServer3DExtension"})
    void constructorsAreNeverRegisteredButNativeInitCallbacksStayCallable(String parent) throws Exception {
        var owner = new LirClassDef("Child", parent);
        var init = method(owner, "_init");
        var helper = helper(owner);

        assertTrue(helper.renderRegistrationEntry(owner, init).isEmpty());
        assertEquals(!parent.equals("Node"), helper.needsBoundEntry(owner, init));
    }

    @ParameterizedTest
    @CsvSource({
            "score, bound",
            "score, dispatch",
            "score, dispatch_call",
            "score, dispatch_ptrcall",
            "_process, virtual",
            "_process, virtual_ptrcall",
            "_ready, virtual",
            "_ready, virtual_ptrcall"
    })
    void generatedEntryCannotAliasAParameterDefaultHelper(String method, String parameter) throws IOException {
        var codegen = prepareBindingCollision(method, parameter, true);
        var error = assertThrows(IllegalStateException.class, codegen::generate);
        var symbol = "Probe__default_" + method + "$" + parameter;
        assertTrue(error.getMessage().contains("C file-scope symbol conflict: '" + symbol + "'"), error::getMessage);
        assertTrue(error.getMessage().contains("Probe._default_" + method + "$" + parameter), error::getMessage);
        assertTrue(error.getMessage().contains("Probe__default." + method), error::getMessage);
    }

    @ParameterizedTest
    @CsvSource({"score, dispatch", "_process, virtual_ptrcall", "_ready, virtual"})
    void unusedEntryNamesRemainAvailableToParameterDefaultHelpers(String method, String parameter) throws IOException {
        assertFalse(prepareBindingCollision(method, parameter, false).generate().isEmpty());
    }

    private static CCodegen prepareBindingCollision(String method, String parameter, boolean emitAdapter) throws IOException {
        var context = context();
        var diagnostics = new DiagnosticManager();
        var parser = new GdScriptParserService();
        var defaults = parser.parseUnit(Path.of("probe.gd"), """
                class_name Probe
                extends RefCounted
                func %s(%s: int = 1) -> int:
                    return %s
                """.formatted(method, parameter, parameter), diagnostics);
        var owner = parser.parseUnit(Path.of("owner.gd"), (emitAdapter ? "" : "@tool\n") + """
                class_name Probe__default
                extends Node
                func score() -> int:
                    return 1
                func _process(delta: float) -> void:
                    pass
                """ + (emitAdapter ? "@onready var stamp: int = 7\n" : ""), diagnostics);
        var child = parser.parseUnit(Path.of("child.gd"), """
                class_name ProbeChild
                extends Probe__default
                """ + (emitAdapter ? "func score() -> int:\n    return 2\n" : ""), diagnostics);
        var module = new FrontendModule("bindings", List.of(defaults, owner, child));
        var lowered = new FrontendLoweringPassManager().lower(module, context.classRegistry(), diagnostics);
        assertNotNull(lowered, () -> diagnostics.snapshot().asList().toString());
        var codegen = new CCodegen();
        codegen.prepare(context, lowered);
        return codegen;
    }

    @ParameterizedTest
    @ValueSource(strings = {"gdcc_bound_entry", "gdcc_class_call_virtual_entry", "gdcc_class_member_taken"})
    void generatedBindingSymbolsCannotBeUsedAsClassNames(String name) throws Exception {
        var codegen = new CCodegen();
        codegen.prepare(context(), new LirModule("bindings", List.of(new LirClassDef(name, "Node"))));
        var error = assertThrows(IllegalStateException.class, codegen::generate);
        assertTrue(error.getMessage().contains(name), error::getMessage);
    }

    @Test
    void formerPerClassCallbackNameIsAvailableToUserClasses() throws Exception {
        var codegen = new CCodegen();
        codegen.prepare(context(), new LirModule("bindings", List.of(
                new LirClassDef("Owner", "Node"), new LirClassDef("Owner_class_call_virtual_with_data", "Node"))));
        assertFalse(codegen.generate().isEmpty());
    }
}
