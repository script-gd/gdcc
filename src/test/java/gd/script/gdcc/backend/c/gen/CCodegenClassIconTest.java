package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.ProjectInfo;
import gd.script.gdcc.backend.c.build.ClassIconRegistrationProbe;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.parser.DomLirParser;
import gd.script.gdcc.lir.parser.DomLirSerializer;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CCodegenClassIconTest {
    @Test
    void registrationUsesTheNearestDeclarationAfterXmlRoundtrip(@TempDir Path workDir) throws Exception {
        var hero = new LirClassDef("GameHero", "Node");
        var boss = new LirClassDef("Boss", "GameHero");
        var last = new LirClassDef("FinalBoss", "Boss");
        var elite = new LirClassDef("Elite", "FinalBoss");
        var plain = new LirClassDef("GameHero__sub__Plain", "Node");
        var inherited = new LirClassDef("GameHero__sub__Child", "Boss");
        var a = "res://art/角色 & \"a\" \\😀7.svg";
        var b = "uid://another";
        hero.setAnnotation("icon", a);
        last.setAnnotation("icon", b);
        var module = new LirModule("icons", List.of(elite, last, inherited, boss, plain, hero));
        for (var expected : List.of(List.of(a, b), List.of(a, a), List.of("", ""))) {
            var xml = new DomLirSerializer().serializeToString(module);
            var parsed = new DomLirParser(new ClassRegistry(ExtensionApiLoader.loadDefault())).parse(new StringReader(xml));
            var icons = ClassIconRegistrationProbe.capture(workDir, generate(parsed));
            assertEquals(Map.of("GameHero", expected.getFirst(), "Boss", expected.getFirst(),
                    "FinalBoss", expected.getLast(), "Elite", expected.getLast(),
                    plain.getName(), "", inherited.getName(), expected.getFirst()), icons);
            assertEquals(List.of("GameHero", "Boss", "FinalBoss", "Elite"),
                    icons.keySet().stream().filter(name -> !name.contains("__sub__")).toList());
            assertFalse(parsed.getClassDefs().stream().filter(c -> c.getName().equals("Boss"))
                    .findFirst().orElseThrow().hasAnnotation("icon"));
            if (!last.removeAnnotation("icon")) {
                hero.removeAnnotation("icon");
            }
        }
    }

    @Test
    void hiddenCoroutineStateDoesNotReceiveItsOwnersIcon(@TempDir Path workDir) throws Exception {
        var worker = new LirClassDef("Worker", "RefCounted");
        worker.setAnnotation("icon", "res://worker.svg");
        var function = new LirFunctionDef("run", "entry");
        function.setReturnType(GdVoidType.VOID);
        function.setCoroutine(true);
        function.addParameter(new LirParameterDef("self", new GdObjectType("Worker"), null, function));
        var entry = new LirBasicBlock("entry");
        entry.setTerminator(ReturnInsn.lir(null));
        function.addBasicBlock(entry);
        worker.addFunction(function);
        assertEquals(Map.of("Worker", "res://worker.svg", "_gdcc_coro_state_Worker__coro__run", ""),
                ClassIconRegistrationProbe.capture(workDir, generate(new LirModule("icons", List.of(worker)))));
    }

    @Test
    void malformedExternalLirCannotSilentlyInherit() {
        for (var invalid : List.of("", "art/hero.svg", "res://x\0y", "res://\ufffe", "res://\ud800")) {
            var base = new LirClassDef("Base", "Node");
            base.setAnnotation("icon", "res://a");
            var child = new LirClassDef("Child", "Base");
            child.setAnnotation("icon", invalid);
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> generate(new LirModule("icons", List.of(base, child))));
            assertTrue(failure.getMessage().contains("Child"), failure::getMessage);
        }
    }

    private static String generate(LirModule module) throws Exception {
        var project = new ProjectInfo("icons", GodotVersion.V451, Path.of(".")) {};
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(project, new ClassRegistry(ExtensionApiLoader.loadDefault())), module);
        var entry = codegen.generate().stream().filter(file -> file.filePath().equals("entry.c")).findFirst().orElseThrow();
        return new String(entry.contentWriter());
    }
}
