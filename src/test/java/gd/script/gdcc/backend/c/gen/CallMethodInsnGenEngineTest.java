package gd.script.gdcc.backend.c.gen;

import gd.script.gdcc.backend.CodegenContext;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.CProjectBuilder;
import gd.script.gdcc.backend.c.build.CProjectInfo;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.ZigUtil;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.LiteralBoolInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirModule;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CallMethodInsnGenEngineTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();


    @Test
    @DisplayName("CALL_METHOD should keep exact engine vararg success, discard and error paths stable in real engine")
    void callMethodEngineVarargShouldRunInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_engine_vararg");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_engine_vararg",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var varargClass = newEngineVarargTestClass();
        var module = new LirModule("call_method_engine_vararg_module", List.of(varargClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(
                entrySource.contains("gdcc_engine_callv_object_call_"),
                "Engine vararg dispatch should route through generated callv helper."
        );
        assertTrue(
                entrySource.contains("gdcc_engine_callv_scenetree_call_group_flags_"),
                "Broader engine vararg families should also route through generated callv helpers."
        );
        assertTrue(entrySource.contains("__gdcc_tmp_argv_"), "Engine vararg dispatch should still emit caller-owned argv/argc.");
        assertFalse(entrySource.contains("godot_Object_call((godot_Object*)$node, &$dispatchMethod, __gdcc_tmp_argv_"), entrySource);

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "CallMethodVarargNode",
                        varargClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(varargTestScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("engine vararg call_method check passed."), "Vararg path should pass.\nOutput:\n" + combinedOutput);
        assertTrue(
                combinedOutput.contains("engine vararg call_group_flags check passed."),
                "A second stock engine vararg family should also pass through the generated helper route.\nOutput:\n" + combinedOutput
        );
        assertTrue(combinedOutput.contains("engine vararg discard call_method check passed."), "Discard path should pass.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("engine vararg error-path check passed."), "Error path should continue after helper cleanup.\nOutput:\n" + combinedOutput);
        assertTrue(
                combinedOutput.contains("engine method call failed: Object.call: invalid target method 'missing_method'"),
                "Helper should emit a stable runtime error with concrete call details for call-error paths.\nOutput:\n" + combinedOutput
        );
        assertFalse(
                combinedOutput.contains("engine method call failed: SceneTree.call_group_flags"),
                "The broader SceneTree vararg anchor should stay on the success path.\nOutput:\n" + combinedOutput
        );
        assertFalse(combinedOutput.contains("check failed"), "No check should fail.\nOutput:\n" + combinedOutput);
    }

    @Test
    @DisplayName("CALL_METHOD should execute the ResourceLoader.load singleton call pair in real engine")
    void callMethodResourceLoaderLoadShouldRunInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_resource_loader_load_engine");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_resource_loader_load_engine",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var probeClass = newResourceLoaderProbeClass();
        var module = new LirModule("call_method_resource_loader_load_engine_module", List.of(probeClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "ResourceLoaderLoadNode",
                        probeClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(resourceLoaderTestScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        // The script compares against the engine's own `load` global as the semantic oracle; the
        // missing-path case asserts the shared null-on-failure contract (ResourceLoader prints
        // its own error on both sides).
        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(
                combinedOutput.contains("resource loader load checks passed."),
                "load semantics should match the engine oracle.\nOutput:\n" + combinedOutput
        );
        assertTrue(
                combinedOutput.contains("resource loader discard check passed."),
                "Discarding the OWNED resource must release it without crashing.\nOutput:\n" + combinedOutput
        );
        assertFalse(combinedOutput.contains("check failed"), "No load check should fail.\nOutput:\n" + combinedOutput);
    }

    @Test
    @DisplayName("CALL_METHOD should support static GDCC dispatch across different GDCC classes in real engine")
    void callMethodBetweenDifferentGdccClassesShouldRunInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_engine_gdcc_cross");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_engine_gdcc_cross",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var hostClass = newGdccCrossCallHostClass();
        var peerClass = newGdccPeerClass();
        var module = new LirModule("call_method_engine_gdcc_cross_module", List.of(hostClass, peerClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(entrySource.contains("GDPeerWorker_echo_value("), "GDCC static dispatch should be generated.");
        assertFalse(entrySource.contains("godot_Object_call("), "GDCC cross-class call should not fallback to OBJECT_DYNAMIC.");
        assertFalse(entrySource.contains("godot_Variant_call("), "GDCC cross-class call should not fallback to VARIANT_DYNAMIC.");

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "GdccCrossCallNode",
                        hostClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(gdccCrossCallTestScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("gdcc cross-class call_method check passed."), "GDCC cross-class path should pass.\nOutput:\n" + combinedOutput);
        assertFalse(combinedOutput.contains("check failed"), "No check should fail.\nOutput:\n" + combinedOutput);
    }

    @Test
    @DisplayName("CALL_METHOD should emit OBJECT_DYNAMIC for parent-typed GDCC receiver and run in real engine")
    void callMethodParentTypedGdccReceiverShouldUseObjectDynamicAndRunInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_engine_parent_dynamic");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_engine_parent_dynamic",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var hostClass = newGdccParentDynamicHostClass();
        var baseClass = newGdccDynamicBaseClass();
        var childClass = newGdccDynamicChildClass();
        var module = new LirModule("call_method_engine_parent_dynamic_module", List.of(hostClass, baseClass, childClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(
                entrySource.contains("godot_Object_call(gdcc_GDBaseDynamicWorker_fat_ptr_live_object($baseRef), GD_STATIC_SN(u8\"child_only_echo\")"),
                "Parent-typed GDCC receiver should use OBJECT_DYNAMIC dispatch with fat live_object conversion."
        );
        assertFalse(
                entrySource.contains("GDChildDynamicWorker_child_only_echo($baseRef"),
                "Parent-typed receiver should not use static GDCC dispatch at call-site."
        );
        assertFalse(entrySource.contains("godot_Variant_call("), "Parent-typed receiver should use OBJECT_DYNAMIC, not VARIANT_DYNAMIC.");

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "GdccParentDynamicNode",
                        hostClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(gdccParentDynamicTestScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("gdcc parent-typed dynamic call_method check passed."), "Parent-typed dynamic path should pass.\nOutput:\n" + combinedOutput);
        assertFalse(combinedOutput.contains("check failed"), "No check should fail.\nOutput:\n" + combinedOutput);
    }

    @Test
    @DisplayName("CALL_METHOD should run GDCC receiver to engine owner static dispatch with safe pointer conversion")
    void callMethodGdccReceiverToEngineOwnerShouldRunWithSafePointerConversion() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_engine_owner_bridge");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_engine_owner_bridge",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var bridgeClass = newGdccEngineOwnerBridgeClass();
        var module = new LirModule("call_method_engine_owner_bridge_module", List.of(bridgeClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        assertTrue(entrySource.contains("gdcc_engine_call_node_get_child_count_"), "Engine dispatch should use the generated exact-engine helper route.");
        assertTrue(
                entrySource.contains("gdcc_GDGdccEngineOwnerBridgeNode_fat_ptr_upcast_to_Node($self)"),
                "Engine dispatch on GDCC receiver should upcast fat self to engine owner fat type."
        );
        assertFalse(entrySource.contains("godot_Node_get_child_count("), "Generated exact-engine route should stop calling the legacy wrapper.");

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "GdccEngineOwnerBridgeNode",
                        bridgeClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(gdccEngineOwnerBridgeTestScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("gdcc receiver engine owner call_method check passed."), "Bridge path should pass.\nOutput:\n" + combinedOutput);
        assertFalse(combinedOutput.contains("check failed"), "No check should fail.\nOutput:\n" + combinedOutput);
    }

    @Test
    @DisplayName("CALL_METHOD should run builtin/exact-engine/object-dynamic/variant-dynamic routes in real engine")
    void callMethodPathsShouldRunInRealGodot() throws IOException, InterruptedException {
        if (isZigMissing()) {
            Assumptions.abort("Zig not found; skipping integration test");
            return;
        }

        var tempDir = Path.of("tmp/test/call_method_engine");
        Files.createDirectories(tempDir);

        var projectInfo = new CProjectInfo(
                "call_method_engine",
                TARGET,
                tempDir,
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform()
        );
        var builder = new CProjectBuilder();
        builder.initProject(projectInfo);

        var callMethodClass = newCallMethodEngineClass();
        var module = new LirModule("call_method_engine_module", List.of(callMethodClass));
        var api = ExtensionApiLoader.loadVersion(TARGET);
        var codegen = new CCodegen();
        codegen.prepare(new CodegenContext(projectInfo, new ClassRegistry(api)), module);

        var buildResult = builder.buildProject(projectInfo, codegen);
        assertTrue(buildResult.success(), "Compilation should succeed. Build log:\n" + buildResult.buildLog());
        assertFalse(buildResult.artifacts().isEmpty(), "Compilation should produce extension artifacts.");

        var entrySource = Files.readString(tempDir.resolve("entry.c"));
        var bindHeader = Files.readString(tempDir.resolve("engine_method_binds.h"));
        assertTrue(entrySource.contains("godot_String_substr"), "Builtin dispatch should be generated.");
        assertTrue(entrySource.contains("gdcc_engine_call_node_get_child_count_"), "Exact engine getter dispatch should use helper route.");
        assertTrue(entrySource.contains("gdcc_engine_call_node_add_child_"), "Exact engine object-parameter dispatch should use helper route.");
        assertTrue(
                entrySource.contains("gdcc_engine_call_arraymesh_add_surface_from_arrays_"),
                "Bitfield-compatible exact engine helper route should be generated."
        );
        assertFalse(entrySource.contains("(const godot_Mesh_ArrayFormat *)&"), "Caller-side helper route should no longer emit wrapper-compatible bitfield casts.");
        assertTrue(
                bindHeader.contains("godot_Mesh_PrimitiveType arg0_slot = (godot_Mesh_PrimitiveType)arg0;"),
                "ArrayMesh helper should materialize the enum slot inside the helper body."
        );
        assertTrue(
                bindHeader.contains("_slot = (godot_Mesh_ArrayFormat)arg"),
                "ArrayMesh helper should materialize the bitfield slot inside the helper body."
        );
        assertFalse(bindHeader.contains("(const godot_Mesh_ArrayFormat *)&"), "Helper body should no longer rely on wrapper-compatible bitfield casts.");
        assertTrue(entrySource.contains("godot_Object_call("), "OBJECT_DYNAMIC dispatch should be generated.");
        assertTrue(entrySource.contains("godot_Variant_call("), "VARIANT_DYNAMIC dispatch should be generated.");
        assertTrue(entrySource.contains("\"call_method_engine.gd(assemble)\""), "VARIANT_DYNAMIC fallback source location should be generated.");

        var runner = new GodotGdextensionTestRunner(Path.of("test_project"));
        runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                buildResult.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(
                        "CallMethodNode",
                        callMethodClass.getName(),
                        ".",
                        Map.of()
                )),
                new GodotGdextensionTestRunner.TestScriptSpec(testScript())
        ), TARGET);

        var runResult = runner.run(true);
        var combinedOutput = runResult.combinedOutput();

        assertTrue(runResult.stopSignalSeen(), "Godot run should emit stop signal.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("builtin call_method check passed."), "Builtin path should pass.\nOutput:\n" + combinedOutput);
        assertTrue(combinedOutput.contains("engine call_method check passed."), "Engine path should pass.\nOutput:\n" + combinedOutput);
        assertTrue(
                combinedOutput.contains("engine exact object-parameter call_method check passed."),
                "Exact object-parameter helper path should pass.\nOutput:\n" + combinedOutput
        );
        assertTrue(
                combinedOutput.contains("engine exact explicit add_child full-args call_method check passed."),
                "Typed receiver add_child should stay stable when bool/enum parameters are passed explicitly.\nOutput:\n" + combinedOutput
        );
        assertTrue(
                combinedOutput.contains("engine bitfield helper call_method check passed."),
                "Bitfield-compatible helper path should pass.\nOutput:\n" + combinedOutput
        );
        assertTrue(combinedOutput.contains("variant dynamic call_method check passed."), "VARIANT_DYNAMIC path should pass.\nOutput:\n" + combinedOutput);
        assertFalse(combinedOutput.contains("check failed"), "No check should fail.\nOutput:\n" + combinedOutput);
    }

    private static boolean isZigMissing() {
        return ZigUtil.findZig() == null;
    }

    private static LirClassDef newCallMethodEngineClass() {
        var clazz = new LirClassDef("GDCallMethodEngineNode", "Node");
        clazz.setSourceFile("call_method_engine.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newBuiltinSubstrFunction(selfType));
        clazz.addFunction(newEngineGetChildCountFunction(selfType));
        clazz.addFunction(newEngineAddChildExactFunction(selfType));
        clazz.addFunction(newEngineAddChildExplicitInternalFunction(selfType));
        clazz.addFunction(newEngineAddSurfaceFromArraysFunction(selfType));
        clazz.addFunction(newObjectDynamicGetInstanceIdFunction(selfType));
        clazz.addFunction(newVariantDynamicToIntFunction(selfType));
        return clazz;
    }

    private static LirClassDef newEngineVarargTestClass() {
        var clazz = new LirClassDef("GDCallMethodVarargNode", "Node");
        clazz.setSourceFile("call_method_vararg_engine.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newEngineVarargCallFunction(selfType));
        clazz.addFunction(newEngineVarargGroupFlagsFunction(selfType));
        clazz.addFunction(newEngineVarargDiscardCallFunction(selfType));
        clazz.addFunction(newEngineVarargMissingMethodFunction(selfType));
        return clazz;
    }

    private static LirClassDef newGdccCrossCallHostClass() {
        var clazz = new LirClassDef("GDGdccCrossCallNode", "Node");
        clazz.setSourceFile("call_method_gdcc_cross_host.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccCrossCallFunction(selfType));
        return clazz;
    }

    /// Probe class exposing the frontend `load`/`preload` rewrite output
    /// (`load_static "@GlobalScope" "ResourceLoader"` + `call_method "load"`) as engine-callable
    /// methods, plus a fire-and-forget discard probe exercising the OWNED-resource release.
    private static LirClassDef newResourceLoaderProbeClass() {
        var clazz = new LirClassDef("GDResourceLoaderLoadNode", "Node");
        clazz.setSourceFile("call_method_resource_loader_load_engine.gd");

        var selfType = new GdObjectType(clazz.getName());

        // probe_load(String) -> bool answers "loaded a non-null Resource" via the typed type-test
        // (`x is Resource` returns false for a null object slot). A Variant-based
        // `is_instance_of(res, TYPE_OBJECT)` probe would NOT work here: packing a typed null
        // object yields an OBJECT Variant with a null payload (Variant(const Object*) sets
        // type=OBJECT unconditionally), matching Godot's own typed-null behavior — so it cannot
        // distinguish a failed load.
        var loadFunc = newMethod("probe_load", GdBoolType.BOOL, selfType);
        loadFunc.addParameter(new LirParameterDef("path", GdStringType.STRING, null, loadFunc));
        loadFunc.createAndAddVariable("loader", new GdObjectType("ResourceLoader"));
        loadFunc.createAndAddVariable("resource", new GdObjectType("Resource"));
        loadFunc.createAndAddVariable("ok", GdBoolType.BOOL);
        entry(loadFunc).appendInstruction(LoadStaticInsn.lir("loader", "@GlobalScope", "ResourceLoader"));
        entry(loadFunc).appendInstruction(CallMethodInsn.lir(
                "resource",
                "load",
                "loader",
                List.of(varRef("path"))
        ));
        entry(loadFunc).appendInstruction(IsInstanceOfInsn.lir("ok", "Resource", "resource"));
        entry(loadFunc).appendInstruction(ReturnInsn.lir("ok"));
        clazz.addFunction(loadFunc);

        var discardFunc = newMethod("probe_load_discard", GdVoidType.VOID, selfType);
        discardFunc.addParameter(new LirParameterDef("path", GdStringType.STRING, null, discardFunc));
        discardFunc.createAndAddVariable("loader", new GdObjectType("ResourceLoader"));
        entry(discardFunc).appendInstruction(LoadStaticInsn.lir("loader", "@GlobalScope", "ResourceLoader"));
        entry(discardFunc).appendInstruction(CallMethodInsn.lir(null, "load", "loader", List.of(varRef("path"))));
        entry(discardFunc).appendInstruction(ReturnInsn.lir(null));
        clazz.addFunction(discardFunc);

        return clazz;
    }

    private static LirClassDef newGdccPeerClass() {
        var clazz = new LirClassDef("GDPeerWorker", "RefCounted");
        clazz.setSourceFile("call_method_gdcc_cross_peer.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccPeerEchoFunction(selfType));
        return clazz;
    }

    private static LirClassDef newGdccParentDynamicHostClass() {
        var clazz = new LirClassDef("GDGdccParentDynamicNode", "Node");
        clazz.setSourceFile("call_method_gdcc_parent_dynamic_host.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccParentDynamicDispatchFunction(selfType));
        return clazz;
    }

    private static LirClassDef newGdccEngineOwnerBridgeClass() {
        var clazz = new LirClassDef("GDGdccEngineOwnerBridgeNode", "Node");
        clazz.setSourceFile("call_method_gdcc_engine_owner_bridge.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccEngineOwnerBridgeFunction(selfType));
        return clazz;
    }

    private static LirClassDef newGdccDynamicBaseClass() {
        var clazz = new LirClassDef("GDBaseDynamicWorker", "RefCounted");
        clazz.setSourceFile("call_method_gdcc_parent_dynamic_base.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccDynamicBasePingFunction(selfType));
        return clazz;
    }

    private static LirClassDef newGdccDynamicChildClass() {
        var clazz = new LirClassDef("GDChildDynamicWorker", "GDBaseDynamicWorker");
        clazz.setSourceFile("call_method_gdcc_parent_dynamic_child.gd");

        var selfType = new GdObjectType(clazz.getName());
        clazz.addFunction(newGdccDynamicChildOnlyEchoFunction(selfType));
        return clazz;
    }

    private static LirFunctionDef newBuiltinSubstrFunction(GdObjectType selfType) {
        var func = newMethod("call_builtin_substr", GdStringType.STRING, selfType);
        func.addParameter(new LirParameterDef("text", GdStringType.STRING, null, func));
        func.addParameter(new LirParameterDef("from", GdIntType.INT, null, func));
        func.addParameter(new LirParameterDef("len", GdIntType.INT, null, func));
        func.createAndAddVariable("result", GdStringType.STRING);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "substr",
                "text",
                List.of(varRef("from"), varRef("len"))
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineGetChildCountFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_get_child_count", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("node", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_child_count",
                "node",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineAddChildExactFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_add_child_exact", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("holder", new GdObjectType("Node"), null, func));
        func.addParameter(new LirParameterDef("child", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "add_child",
                "holder",
                List.of(varRef("child"))
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_child_count",
                "holder",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineAddChildExplicitInternalFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_add_child_exact_full_args", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("holder", new GdObjectType("Node"), null, func));
        func.addParameter(new LirParameterDef("child", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("forceReadableName", GdBoolType.BOOL);
        func.createAndAddVariable("includeInternal", GdBoolType.BOOL);
        func.createAndAddVariable("internalMode", GdIntType.INT);
        func.createAndAddVariable("visibleCount", GdIntType.INT);
        func.createAndAddVariable("totalCount", GdIntType.INT);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(LiteralBoolInsn.lir("forceReadableName", false));
        entry(func).appendInstruction(LiteralBoolInsn.lir("includeInternal", true));
        entry(func).appendInstruction(LiteralIntInsn.lir("internalMode", 1));
        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "add_child",
                "holder",
                List.of(varRef("child"), varRef("forceReadableName"), varRef("internalMode"))
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "visibleCount",
                "get_child_count",
                "holder",
                List.of()
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "totalCount",
                "get_child_count",
                "holder",
                List.of(varRef("includeInternal"))
        ));
        entry(func).appendInstruction(BinaryOpInsn.lir("result", GodotOperator.ADD, "visibleCount", "totalCount"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineAddSurfaceFromArraysFunction(GdObjectType selfType) {
        var func = newMethod("call_array_mesh_add_surface", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("mesh", new GdObjectType("ArrayMesh"), null, func));
        func.addParameter(new LirParameterDef("primitive", GdIntType.INT, null, func));
        func.addParameter(new LirParameterDef("arrays", new GdArrayType(GdVariantType.VARIANT), null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "add_surface_from_arrays",
                "mesh",
                List.of(varRef("primitive"), varRef("arrays"))
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_surface_count",
                "mesh",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newObjectDynamicGetInstanceIdFunction(GdObjectType selfType) {
        var func = newMethod("hidden_object_dynamic_missing_method", GdIntType.INT, selfType);
        func.setHidden(true);
        // A known object type with a missing method keeps OBJECT_DYNAMIC coverage after unknown object fail-fast.
        func.addParameter(new LirParameterDef("obj", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "missing_dynamic_probe",
                "obj",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newVariantDynamicToIntFunction(GdObjectType selfType) {
        var func = newMethod("call_variant_to_int", GdIntType.INT, selfType);
        func.createAndAddVariable("source", GdStringType.STRING);
        func.createAndAddVariable("value", GdVariantType.VARIANT);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(LiteralStringInsn.lir("source", "42"));
        entry(func).appendInstruction(PackVariantInsn.lir("value", "source"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "to_int",
                "value",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineVarargCallFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_vararg_has_method", GdBoolType.BOOL, selfType);
        func.addParameter(new LirParameterDef("node", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("dispatchMethod", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("argMethodName", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("argMethodNameVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("resultVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("resultBool", GdBoolType.BOOL);

        entry(func).appendInstruction(LiteralStringNameInsn.lir("dispatchMethod", "has_method"));
        entry(func).appendInstruction(LiteralStringNameInsn.lir("argMethodName", "queue_free"));
        entry(func).appendInstruction(PackVariantInsn.lir("argMethodNameVariant", "argMethodName"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "resultVariant",
                "call",
                "node",
                List.of(varRef("dispatchMethod"), varRef("argMethodNameVariant"))
        ));
        entry(func).appendInstruction(UnpackVariantInsn.lir("resultBool", "resultVariant"));
        entry(func).appendInstruction(ReturnInsn.lir("resultBool"));
        return func;
    }

    private static LirFunctionDef newEngineVarargGroupFlagsFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_vararg_group_flags_internal_add_child", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("child", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("tree", new GdObjectType("SceneTree"));
        func.createAndAddVariable("flags", GdIntType.INT);
        func.createAndAddVariable("groupName", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("dispatchMethod", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("forceReadableName", GdBoolType.BOOL);
        func.createAndAddVariable("includeInternal", GdBoolType.BOOL);
        func.createAndAddVariable("internalMode", GdIntType.INT);
        func.createAndAddVariable("childVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("forceReadableNameVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("internalModeVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("visibleCount", GdIntType.INT);
        func.createAndAddVariable("totalCount", GdIntType.INT);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "tree",
                "get_tree",
                "self",
                List.of()
        ));
        entry(func).appendInstruction(LiteralIntInsn.lir("flags", 0));
        entry(func).appendInstruction(LiteralStringNameInsn.lir("groupName", "gdcc_exact_group_flags_smoke"));
        entry(func).appendInstruction(LiteralStringNameInsn.lir("dispatchMethod", "add_child"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "add_to_group",
                "self",
                List.of(varRef("groupName"))
        ));
        entry(func).appendInstruction(LiteralBoolInsn.lir("forceReadableName", false));
        entry(func).appendInstruction(LiteralBoolInsn.lir("includeInternal", true));
        entry(func).appendInstruction(LiteralIntInsn.lir("internalMode", 1));
        entry(func).appendInstruction(PackVariantInsn.lir("childVariant", "child"));
        entry(func).appendInstruction(PackVariantInsn.lir("forceReadableNameVariant", "forceReadableName"));
        entry(func).appendInstruction(PackVariantInsn.lir("internalModeVariant", "internalMode"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "call_group_flags",
                "tree",
                List.of(
                        varRef("flags"),
                        varRef("groupName"),
                        varRef("dispatchMethod"),
                        varRef("childVariant"),
                        varRef("forceReadableNameVariant"),
                        varRef("internalModeVariant")
                )
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "visibleCount",
                "get_child_count",
                "self",
                List.of()
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "totalCount",
                "get_child_count",
                "self",
                List.of(varRef("includeInternal"))
        ));
        entry(func).appendInstruction(BinaryOpInsn.lir("result", GodotOperator.ADD, "visibleCount", "totalCount"));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineVarargDiscardCallFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_vararg_discard_set_name", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("node", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("dispatchMethod", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("argMethodName", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("argMethodNameVariant", GdVariantType.VARIANT);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(LiteralStringNameInsn.lir("dispatchMethod", "set_name"));
        entry(func).appendInstruction(LiteralStringNameInsn.lir("argMethodName", "Tagged"));
        entry(func).appendInstruction(PackVariantInsn.lir("argMethodNameVariant", "argMethodName"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                null,
                "call",
                "node",
                List.of(varRef("dispatchMethod"), varRef("argMethodNameVariant"))
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_child_count",
                "node",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newEngineVarargMissingMethodFunction(GdObjectType selfType) {
        var func = newMethod("call_engine_vararg_missing_method_and_continue", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("node", new GdObjectType("Node"), null, func));
        func.createAndAddVariable("dispatchMethod", GdStringNameType.STRING_NAME);
        func.createAndAddVariable("ignoredResult", GdVariantType.VARIANT);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(LiteralStringNameInsn.lir("dispatchMethod", "missing_method"));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "ignoredResult",
                "call",
                "node",
                List.of(varRef("dispatchMethod"))
        ));
        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_child_count",
                "node",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newGdccCrossCallFunction(GdObjectType selfType) {
        var func = newMethod("call_peer_echo", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("peer", new GdObjectType("GDPeerWorker"), null, func));
        func.addParameter(new LirParameterDef("value", GdIntType.INT, null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "echo_value",
                "peer",
                List.of(varRef("value"))
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newGdccPeerEchoFunction(GdObjectType selfType) {
        var func = newMethod("echo_value", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("value", GdIntType.INT, null, func));
        entry(func).appendInstruction(ReturnInsn.lir("value"));
        return func;
    }

    private static LirFunctionDef newGdccParentDynamicDispatchFunction(GdObjectType selfType) {
        var func = newMethod("call_child_only_from_base", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("baseRef", new GdObjectType("GDBaseDynamicWorker"), null, func));
        func.addParameter(new LirParameterDef("value", GdIntType.INT, null, func));
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "child_only_echo",
                "baseRef",
                List.of(varRef("value"))
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newGdccDynamicBasePingFunction(GdObjectType selfType) {
        var func = newMethod("ping", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("value", GdIntType.INT, null, func));
        entry(func).appendInstruction(ReturnInsn.lir("value"));
        return func;
    }

    private static LirFunctionDef newGdccDynamicChildOnlyEchoFunction(GdObjectType selfType) {
        var func = newMethod("child_only_echo", GdIntType.INT, selfType);
        func.addParameter(new LirParameterDef("value", GdIntType.INT, null, func));
        entry(func).appendInstruction(ReturnInsn.lir("value"));
        return func;
    }

    private static LirFunctionDef newGdccEngineOwnerBridgeFunction(GdObjectType selfType) {
        var func = newMethod("call_self_get_child_count", GdIntType.INT, selfType);
        func.createAndAddVariable("result", GdIntType.INT);

        entry(func).appendInstruction(CallMethodInsn.lir(
                "result",
                "get_child_count",
                "self",
                List.of()
        ));
        entry(func).appendInstruction(ReturnInsn.lir("result"));
        return func;
    }

    private static LirFunctionDef newMethod(String name, GdType returnType, GdObjectType selfType) {
        var func = new LirFunctionDef(name);
        func.setReturnType(returnType);
        func.addParameter(new LirParameterDef("self", selfType, null, func));
        func.addBasicBlock(new LirBasicBlock("entry"));
        func.setEntryBlockId("entry");
        return func;
    }

    private static LirBasicBlock entry(LirFunctionDef functionDef) {
        return functionDef.getBasicBlock("entry");
    }

    private static LirSlot varRef(String id) {
        return new LirSlot(id);
    }

    private static String testScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "CallMethodNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var builtin_value = str(target.call("call_builtin_substr", "abcdef", 2, 3))
                    if builtin_value == "cde":
                        print("builtin call_method check passed.")
                    else:
                        push_error("builtin call_method check failed.")
                
                    var probe = Node.new()
                    probe.add_child(Node.new())
                    var child_count = int(target.call("call_engine_get_child_count", probe))
                    if child_count == 1:
                        print("engine call_method check passed.")
                    else:
                        push_error("engine call_method check failed.")
                
                    var holder: Node = Node.new()
                    var child: Node = Node.new()
                    var exact_count = int(target.call("call_engine_add_child_exact", holder, child))
                    if exact_count == 1:
                        print("engine exact object-parameter call_method check passed.")
                    else:
                        push_error("engine exact object-parameter call_method check failed.")
                
                    var internal_holder: Node = Node.new()
                    var internal_child: Node = Node.new()
                    var internal_count = int(target.call("call_engine_add_child_exact_full_args", internal_holder, internal_child))
                    if internal_count == 1:
                        print("engine exact explicit add_child full-args call_method check passed.")
                    else:
                        push_error("engine exact explicit add_child full-args call_method check failed.")
                
                    var mesh: ArrayMesh = ArrayMesh.new()
                    var arrays := []
                    arrays.resize(Mesh.ARRAY_MAX)
                    arrays[Mesh.ARRAY_VERTEX] = PackedVector3Array([
                        Vector3(0, 0, 0),
                        Vector3(1, 0, 0),
                        Vector3(0, 1, 0),
                    ])
                    var surface_count = int(target.call("call_array_mesh_add_surface", mesh, Mesh.PRIMITIVE_TRIANGLES, arrays))
                    if surface_count == 1:
                        print("engine bitfield helper call_method check passed.")
                    else:
                        push_error("engine bitfield helper call_method check failed.")
                
                    var variant_int = int(target.call("call_variant_to_int"))
                    if variant_int == 42:
                        print("variant dynamic call_method check passed.")
                    else:
                        push_error("variant dynamic call_method check failed.")
                """;
    }

    private static String resourceLoaderTestScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "ResourceLoaderLoadNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    # The engine's own `load` global is the oracle: both sides share
                    # ResourceLoader.load semantics, including the null-on-failure contract
                    # (ResourceLoader prints its own error for the missing path).
                    var load_ok = true
                    for path in ["res://icon.svg", "res://main.tscn"]:
                        var expected = load(path) != null
                        if bool(target.call("probe_load", path)) != expected:
                            push_error("load check failed for path: " + path)
                            load_ok = false
                    if bool(target.call("probe_load", "res://does_not_exist.png")):
                        push_error("load missing-path check failed.")
                        load_ok = false
                    if load_ok:
                        print("resource loader load checks passed.")
                
                    target.call("probe_load_discard", "res://icon.svg")
                    print("resource loader discard check passed.")
                """;
    }

    private static String varargTestScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "CallMethodVarargNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var probe = Node.new()
                    var ok = bool(target.call("call_engine_vararg_has_method", probe))
                    if ok:
                        print("engine vararg call_method check passed.")
                    else:
                        push_error("engine vararg call_method check failed.")
                
                    var group_child = Node.new()
                    var group_count = int(target.call("call_engine_vararg_group_flags_internal_add_child", group_child))
                    if group_count == 1:
                        print("engine vararg call_group_flags check passed.")
                    else:
                        push_error("engine vararg call_group_flags check failed.")
                
                    var discard_count = int(target.call("call_engine_vararg_discard_set_name", probe))
                    if discard_count == 0 and probe.name == &"Tagged":
                        print("engine vararg discard call_method check passed.")
                    else:
                        push_error("engine vararg discard call_method check failed.")
                
                    probe.add_child(Node.new())
                    var error_count = int(target.call("call_engine_vararg_missing_method_and_continue", probe))
                    if error_count == 1:
                        print("engine vararg error-path check passed.")
                    else:
                        push_error("engine vararg error-path check failed.")
                    probe.free()
                """;
    }

    private static String gdccCrossCallTestScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "GdccCrossCallNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var peer = GDPeerWorker.new()
                    var result = int(target.call("call_peer_echo", peer, 77))
                    if result == 77:
                        print("gdcc cross-class call_method check passed.")
                    else:
                        push_error("gdcc cross-class call_method check failed.")
                """;
    }

    private static String gdccParentDynamicTestScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "GdccParentDynamicNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var child = GDChildDynamicWorker.new()
                    var result = int(target.call("call_child_only_from_base", child, 93))
                    if result == 93:
                        print("gdcc parent-typed dynamic call_method check passed.")
                    else:
                        push_error("gdcc parent-typed dynamic call_method check failed.")
                """;
    }

    private static String gdccEngineOwnerBridgeTestScript() {
        return """
                extends Node
                
                const TARGET_NODE_NAME = "GdccEngineOwnerBridgeNode"
                
                func _ready() -> void:
                    var target = get_parent().get_node_or_null(TARGET_NODE_NAME)
                    if target == null:
                        push_error("Target node missing.")
                        return
                
                    var count = int(target.call("call_self_get_child_count"))
                    if count == 0:
                        print("gdcc receiver engine owner call_method check passed.")
                    else:
                        push_error("gdcc receiver engine owner call_method check failed.")
                """;
    }
}
