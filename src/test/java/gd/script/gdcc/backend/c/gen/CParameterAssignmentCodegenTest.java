package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringPassManager;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.DestructInsn;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.scope.ClassRegistry;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CParameterAssignmentCodegenTest {
    private static LirClassDef owner;

    @BeforeAll
    static void generate() throws Exception {
        var source = """
                class_name ParameterStorage
                extends RefCounted

                var label: String

                func change_vector(value: Vector2) -> void:
                    value.x = 1.0

                func change_transform(value: Transform2D) -> void:
                    value.origin.x = 1.0

                func replace_text(value: String, other: String, early: bool) -> String:
                    if early:
                        return value
                    value = value
                    value = other
                    return value

                func replace_variant(value: Variant, other: Variant, early: bool) -> Variant:
                    if early:
                        return value
                    value = value
                    value = other
                    return value

                func replace_packed(value: PackedInt32Array, other: PackedInt32Array, early: bool) -> PackedInt32Array:
                    if early:
                        return value
                    value = value
                    value = other
                    return value

                func replace_object(value: RefCounted, other: RefCounted, early: bool) -> RefCounted:
                    if early:
                        return value
                    value = value
                    value = null
                    value = other
                    return value

                func clear_node(value: Node) -> void:
                    value = null
                """;
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "parameter_storage.gd"), source, diagnostics);
        var registry = new ClassRegistry(ExtensionApiLoader.loadVersion(GodotVersion.V451));
        var module = new FrontendLoweringPassManager().lower(
                new FrontendModule("parameter_storage", List.of(unit)), registry, diagnostics);
        assertFalse(diagnostics.hasErrors(), diagnostics.snapshot()::toString);
        assertNotNull(module);

        // Only full generation attaches the common cleanup block and synthesized property setter.
        var codegen = new CCodegen();
        var project = new ProjectInfo("parameter_storage", GodotVersion.V451, Path.of(".")) {
        };
        codegen.prepare(new CodegenContext(project, registry), module);
        codegen.generate();
        owner = module.getClassDefs().getFirst();
    }

    @ParameterizedTest
    @CsvSource({"change_vector, x", "change_transform, origin"})
    void finalSetterTargetsLocalCopy(String name, String rootProperty) {
        var function = requireFunction(name);
        var copy = requireCopy(function);
        var receivers = new ArrayList<String>();
        for (var block : function) {
            for (var insn : block.getInstructions()) {
                if (insn instanceof StorePropertyInsn<Lir> store && store.propertyName().equals(rootProperty)) {
                    receivers.add(LirSlot.useId(store.object()));
                }
            }
        }
        assertFalse(receivers.isEmpty());
        assertTrue(receivers.stream().allMatch(copy::equals), () -> "Expected " + copy + ", got " + receivers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"replace_text", "replace_variant", "replace_packed", "replace_object"})
    void cleansOwnedParameterAndReturnLocalsOnce(String name) {
        var function = requireFunction(name);
        requireCopy(function);
        var parameterType = function.getParameter("value").type();
        // In these fixtures, reads of the replacement also own values of the parameter type,
        // even when those slots are neither the parameter copy nor a return source.
        for (var local : function.getVariables().values()) {
            if (!local.ref() && local.type().equals(parameterType)) {
                assertEquals(List.of("__finally__"), cleanupSites(function, local.id()), local.id());
            }
        }
        assertNoBorrowedCleanup(function);
    }

    @Test
    void plainNodeCopyIsNotReferenceCounted() {
        var function = requireFunction("clear_node");
        assertTrue(cleanupSites(function, requireCopy(function)).isEmpty());
        assertNoBorrowedCleanup(function);
    }

    @Test
    void generatedSetterDoesNotDestroyItsBorrowedValue() {
        var property = owner.getProperties().stream().filter(p -> p.getName().equals("label")).findFirst().orElseThrow();
        var setterName = property.getSetterFunc();
        assertNotNull(setterName, "Expected a generated setter for label");
        var setter = requireFunction(setterName);
        assertNoBorrowedCleanup(setter);
        var writes = new ArrayList<PropertyAccessMode>();
        for (var block : setter) {
            for (var insn : block.getInstructions()) {
                if (insn instanceof StorePropertyInsn<Lir> store && store.propertyName().equals("label")) {
                    writes.add(store.mode());
                }
            }
        }
        assertEquals(List.of(PropertyAccessMode.RAW), writes);
    }

    private static @NotNull LirFunctionDef requireFunction(@NotNull String name) {
        return owner.getFunctions().stream().filter(f -> f.getName().equals(name)).findFirst().orElseThrow();
    }

    private static @NotNull String requireCopy(@NotNull LirFunctionDef function) {
        // Follow the prepare edge rather than mistaking an ordinary later read for a copy.
        var prepare = function.getBasicBlock(function.getEntryBlockId());
        var entry = function.getBasicBlock(prepare.getSuccessorIds().getFirst());
        for (var insn : entry.getNonTerminatorInstructions()) {
            if (insn instanceof AssignInsn(var target, var source) && "value".equals(LirSlot.useId(source))) {
                var id = LirSlot.defId(target);
                assertNotNull(id);
                var copy = function.getVariableById(id);
                assertNotNull(copy);
                assertFalse(copy.ref());
                assertEquals(function.getParameter("value").type(), copy.type());
                return id;
            }
        }
        throw new AssertionError("Missing local copy of value in " + function.getName());
    }

    private static void assertNoBorrowedCleanup(@NotNull LirFunctionDef function) {
        for (var parameter : function.getParameters()) {
            assertEquals(List.of(), cleanupSites(function, parameter.getName()), parameter.getName());
        }
    }

    private static @NotNull List<String> cleanupSites(@NotNull LirFunctionDef function, @NotNull String slot) {
        var sites = new ArrayList<String>();
        for (var block : function) {
            for (var insn : block.getInstructions()) {
                if (insn instanceof DestructInsn destruct && slot.equals(LirSlot.useId(destruct.variable()))) {
                    sites.add(block.id());
                }
            }
        }
        return sites;
    }
}
