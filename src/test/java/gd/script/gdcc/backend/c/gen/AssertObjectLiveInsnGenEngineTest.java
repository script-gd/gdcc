package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.CProjectBuilder;
import gd.script.gdcc.backend.c.build.CProjectInfo;
import gd.script.gdcc.backend.c.build.EngineTest;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.GodotProjectFixture;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralNullInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EngineTest
class AssertObjectLiveInsnGenEngineTest {
    @TempDir
    private Path workspace;

    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    private static final int SENTINEL = 73;
    private static final String GUARDED_SLOT = "guard_probe_target";

    @Test
    void explicitGuardContinuesForLiveObjectAndReturnsDefaultForNull() throws IOException, InterruptedException {
        GodotProjectFixture.requireNativeCompiler();
        if (GodotGdextensionTestRunner.findGodotBinaryFromEnv() == null) {
            Assumptions.abort("GODOT_BIN not found; skipping object live guard integration test");
            return;
        }

        var tempParent = Files.createDirectories(workspace);
        var tempDir = Files.createTempDirectory(tempParent, "assert_object_live_engine_");
        var projectDir = Files.createDirectory(tempDir.resolve("project"));
        var runtimeDir = Files.createDirectory(tempDir.resolve("runtime"));
        Files.copy(Path.of("test_project/project.godot"), runtimeDir.resolve("project.godot"));
        // The normal stop marker can end collection before stderr is drained. This fixture waits for process exit.
        Files.writeString(runtimeDir.resolve("root.gd"), "extends Node3D\n");

        var owner = newProbeClass();
        var projectInfo = new CProjectInfo("assert_object_live_engine", TARGET, projectDir,
                COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform(), GodotProjectFixture.nativeCompiler());
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)),
                new LirModule("assert_object_live_engine_module", List.of(owner)));
        var build = new CProjectBuilder().buildProject(projectInfo, codegen);
        assertTrue(build.success(), () -> "Native build should succeed.\n" + build.buildLog());

        GodotGdextensionTestRunner.GodotRunResult run;
        try (var runner = new GodotGdextensionTestRunner(runtimeDir)) {
            runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                    build.artifacts(),
                    List.of(new GodotGdextensionTestRunner.SceneNodeSpec("GuardProbe", owner.getName(), ".", Map.of())),
                    new GodotGdextensionTestRunner.TestScriptSpec("""
                            extends Node

                            func _ready() -> void:
                                var probe = get_parent().get_node("GuardProbe")
                                var live = probe.call("probe_live_guard", true)
                                if typeof(live) == TYPE_INT:
                                    printerr("live guard returned int ", live)
                                printerr("calling guard with null object")
                                var absent = probe.call("probe_live_guard", false)
                                if typeof(absent) == TYPE_INT:
                                    printerr("null guard returned int ", absent)
                                get_tree().quit()
                            """)
            ), TARGET);
            run = runner.run(true);
        }
        assertFalse(run.stopSignalSeen() || run.timedOut(), run::combinedOutput);
        assertEquals(0, run.exitCode(), run::combinedOutput);

        // Compare the two returns and associate the existing diagnostic with the second call on one stream.
        var stderr = run.stderr();
        var liveReturn = stderr.indexOf("live guard returned int " + SENTINEL + System.lineSeparator());
        var nullCall = stderr.indexOf("calling guard with null object");
        var diagnostic = stderr.indexOf("assert_object_live failed: object '" + GUARDED_SLOT + "' is null or freed");
        var nullReturnLine = "null guard returned int 0" + System.lineSeparator();
        var nullReturn = stderr.indexOf(nullReturnLine);
        assertTrue(liveReturn >= 0 && liveReturn < nullCall && nullCall < diagnostic && diagnostic < nullReturn,
                run::combinedOutput);
        IO.println(stderr.substring(liveReturn, nullReturn + nullReturnLine.length()).stripTrailing());
    }

    private static LirClassDef newProbeClass() {
        var owner = new LirClassDef("GDAssertObjectLiveProbe", "Node");
        owner.setSourceFile("assert_object_live_engine.gd");
        var selfType = new GdObjectType(owner.getName());
        var probe = new LirFunctionDef("probe_live_guard", "entry");
        probe.setReturnType(GdIntType.INT);
        probe.addParameter(new LirParameterDef("self", selfType, null, probe));
        probe.addParameter(new LirParameterDef("use_live_object", GdBoolType.BOOL, null, probe));
        probe.createAndAddVariable(GUARDED_SLOT, selfType);
        probe.createAndAddVariable("sentinel", GdIntType.INT);
        probe.addBasicBlock(new LirBasicBlock("entry", List.of(
                LiteralNullInsn.lir(GUARDED_SLOT),
                GoIfInsn.lir("use_live_object", "set_live_object", "check")
        )));
        probe.addBasicBlock(new LirBasicBlock("set_live_object", List.of(
                AssignInsn.lir(GUARDED_SLOT, "self"),
                GotoInsn.lir("check")
        )));
        probe.addBasicBlock(new LirBasicBlock("check", List.of(
                AssertObjectLiveInsn.lir(GUARDED_SLOT),
                LiteralIntInsn.lir("sentinel", SENTINEL),
                ReturnInsn.lir("sentinel")
        )));
        owner.addFunction(probe);
        return owner;
    }
}
