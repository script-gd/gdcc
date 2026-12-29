package gd.script.gdcc.frontend.lowering.pass.body;

import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.lowering.FrontendLoweringContext;
import gd.script.gdcc.frontend.lowering.FunctionLoweringContext;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringAnalysisPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBuildCfgPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringClassSkeletonPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringFunctionPreparationPass;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirCaptureDef;
import gd.script.gdcc.scope.CaptureDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdIntType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendParameterStoragePlanTest {
    @Test
    void collectsAssignmentAndMutationRoots() throws Exception {
        var functions = buildGraphs("""
                func assign(n: int, count: int, text: String, other: int) -> void:
                    n = other
                    count += 1
                    n = count
                    text = text

                func fields(v: Vector2, t: Transform2D, indexed: Variant, key: int) -> void:
                    v.x = 1.0
                    t.origin.x += 1.0
                    indexed[key] = 9

                func nested(point: Variant, indexed: Variant, key: int, receiver: Variant) -> void:
                    point.origin.x = 1.0
                    indexed[key].x = 2.0
                    receiver.values.append(key)

                func helper(seed: int) -> int:
                    return seed

                func calls(direct: Variant, snapshot: Variant, seed: int) -> void:
                    direct.append(seed)
                    snapshot.append(helper(seed))

                func subscribe(sig: Signal, callback: Callable) -> int:
                    return sig.connect(callback)

                func unsubscribe(sig: Signal, callback: Callable) -> void:
                    sig.disconnect(callback)
                """);

        assertWrites(named(functions, "assign"), "n", "count", "text");
        assertWrites(named(functions, "fields"), "v", "t", "indexed");
        assertWrites(named(functions, "nested"), "point", "indexed", "receiver");
        assertWrites(named(functions, "calls"), "direct", "snapshot");
        assertWrites(named(functions, "subscribe"), "sig");
        assertWrites(named(functions, "unsubscribe"), "sig");
    }

    @Test
    void sharedCarriersNeedStorageOnlyWhenRebound() throws Exception {
        var functions = buildGraphs("""
                func mutate(a: Array[Vector2], d: Dictionary, r: Resource, p: PackedInt32Array) -> void:
                    a[0].x = 1.0
                    d["k"] = 1
                    r.resource_name = "renamed"
                    p[0] = 9
                    p.append(10)

                func replace(a: Array[Vector2], d: Dictionary, r: Resource, p: PackedInt32Array) -> void:
                    a = []
                    d = {}
                    r = null
                    p = PackedInt32Array()
                """);

        assertWrites(named(functions, "mutate"));
        assertWrites(named(functions, "replace"), "a", "d", "r", "p");
    }

    @Test
    void selectsStorageByRootTypeForDynamicMemberCalls() throws Exception {
        var functions = buildGraphs("""
                var payloads: Variant

                func typed_root(box: ParameterStorage, seed: int) -> void:
                    box.payloads.push_back(seed)

                func dynamic_root(box: Variant, seed: int) -> void:
                    box.payloads.push_back(seed)
                """);

        assertWrites(named(functions, "typed_root"));
        assertWrites(named(functions, "dynamic_root"), "box");
    }

    @Test
    void isolatesCallablesAndReadOnlyPaths() throws Exception {
        var functions = buildGraphs("""
                func forward(value: Vector2) -> float:
                    value.x = 4.0
                    return value.x

                func read(v: Vector2, a: Array) -> float:
                    var count: int = a.size()
                    var length: float = v.length()
                    return forward(v)

                func nested_read(a: Array[Vector2], v: Vector2) -> float:
                    var point: Vector2 = v
                    point.x = a[0].x
                    return point.x

                func dynamic_size(a) -> int:
                    return a.size()

                func outer(n: int, captured: int) -> Callable:
                    return func(n: int) -> int:
                        n += 1
                        captured += 1
                        return n + captured
                """);

        assertWrites(named(functions, "forward"), "value");
        assertWrites(named(functions, "read"));
        assertWrites(named(functions, "nested_read"));
        assertWrites(named(functions, "dynamic_size"), "a");
        // The capture retains the outer Parameter declaration, but the write belongs to its own slot.
        assertWrites(named(functions, "outer"));
        assertWrites(lambda(functions), "n");
    }

    @Test
    void includesConditionalLoopAndMatchWritesWithoutMarkingTheirInputs() throws Exception {
        var functions = buildGraphs("""
                func conditional(n: int, skip: bool) -> int:
                    if skip:
                        return n
                    n += 1
                    return n

                static func count(n: int, total: int, matched: int, condition: bool, choice: int) -> int:
                    if condition:
                        n += 1
                    for i in range(2):
                        total += i
                    match choice:
                        var bound:
                            matched = bound
                    return total + matched + n
                """);

        assertWrites(named(functions, "conditional"), "n");
        assertWrites(named(functions, "count"), "n", "total", "matched");
    }

    @Test
    void skipsParametersAlreadyStoredInCoroutineFrames() throws Exception {
        var functions = buildGraphs("""
                signal tick

                func suspended(n: int) -> int:
                    n += 1
                    await tick
                    n += 1
                    return n

                func suspended_callback() -> Callable:
                    return func(n: int) -> int:
                        n += 1
                        await tick
                        return n

                func immediate(n: int) -> int:
                    n += 1
                    return n

                func passthrough(n: int) -> int:
                    n = await immediate(n)
                    return n
                """);

        assertWrites(named(functions, "suspended"));
        assertWrites(lambda(functions));
        assertWrites(named(functions, "immediate"), "n");
        assertWrites(named(functions, "passthrough"), "n");
    }

    @Test
    void rejectsLoopAndMatchBindingsThatShadowParametersBeforeLowering() throws Exception {
        for (var source : List.of(
                """
                        func invalid(n: int) -> void:
                            for n in range(2):
                                pass
                        """,
                """
                        func invalid(n: int) -> void:
                            match 1:
                                var n:
                                    pass
                        """
        )) {
            var context = analyze(source);
            var diagnostics = context.diagnosticManager().snapshot();
            assertTrue(context.isStopRequested(), source);
            assertTrue(diagnostics.asList().stream().anyMatch(diagnostic ->
                    diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                            && diagnostic.category().equals("sema.variable_binding")
                            && diagnostic.message().contains("shadows parameter 'n'")), diagnostics::toString);
        }
    }

    @Test
    void reservesNamesAcrossNestedScopes() throws Exception {
        var source = """
                func outer(seed: int, delta: int) -> Callable:
                    var cfg_param_0: int = 3
                    for cfg_param_1 in range(2):
                        delta += cfg_param_1
                    match cfg_param_0:
                        var cfg_param_2:
                            seed += cfg_param_2
                    return func(cfg_param_3: int) -> int:
                        var cfg_param_4: int = cfg_param_3
                        return seed + delta + cfg_param_4

                func other(seed: int, cfg_param_5: int) -> int:
                    seed += cfg_param_5
                    return seed
                """;
        var functions = buildGraphs(source);
        var outer = named(functions, "outer");
        var other = named(functions, "other");
        var plan = FrontendParameterStoragePlan.plan(functions);
        assertEquals(List.of("seed", "delta"), List.copyOf(plan.parameterSlots(outer).keySet()));
        assertEquals(Set.of("seed"), plan.parameterSlots(other).keySet());

        var reserved = new HashSet<>(Set.of("cfg_param_0", "cfg_param_1", "cfg_param_2", "cfg_param_3", "cfg_param_4", "cfg_param_5"));
        for (var function : functions) {
            reserved.addAll(function.targetFunction().getVariables().keySet());
            for (var slot : function.forIteratorStateSlots().values()) {
                reserved.add(slot.slotId());
                reserved.add(slot.nextTempSlotId());
            }
        }
        for (var function : functions) {
            for (var copy : plan.parameterSlots(function).values()) {
                assertTrue(reserved.add(copy), () -> "Copy collides with another slot: " + copy);
            }
        }

        var repeated = buildGraphs(source);
        var second = FrontendParameterStoragePlan.plan(repeated);
        assertEquals(plan.parameterSlots(outer), second.parameterSlots(named(repeated, "outer")));
        assertEquals(plan.parameterSlots(other), second.parameterSlots(named(repeated, "other")));
        plan.applyCaptureSlots();
        var nested = lambda(functions);
        assertEquals(plan.parameterSlots(outer), plan.captureSlots(nested));
        assertEquals(List.copyOf(plan.parameterSlots(outer).values()), captureNames(nested));
    }

    @Test
    void mapsCapturedParameterByDeclaration() throws Exception {
        var functions = buildGraphs("""
                func make(seed: int) -> Array:
                    var label: String = "outer"
                    seed += 1
                    var direct: Callable = func() -> Array:
                        return [label, self, seed]
                    var middle: Callable = func() -> Callable:
                        return func() -> int:
                            return seed
                    var writer: Callable = func() -> Callable:
                        seed += 1
                        return func() -> int:
                            return seed
                    var sibling: Callable = func() -> int:
                        return seed
                    var shadow: Callable = func(seed: int) -> Callable:
                        seed += 1
                        return func() -> int:
                            return seed
                    return [direct, middle, writer, sibling, shadow]
                """);
        var lambdas = lambdaContexts(functions);
        var direct = lambdas.getFirst();
        var shadow = lambdas.get(lambdas.size() - 2);
        var shell = direct.targetFunction();
        var metadata = shell.getLambdaMeta();
        var originalTypes = shell.getCaptureList().stream().map(CaptureDef::getType).toList();
        var plan = FrontendParameterStoragePlan.plan(functions);
        var outerId = plan.parameterSlots(named(functions, "make")).get("seed");
        var shadowId = plan.parameterSlots(shadow).get("seed");
        assertNotEquals(outerId, shadowId);
        assertEquals(List.of("self", "label", "seed"), captureNames(direct));

        plan.applyCaptureSlots();

        assertEquals(List.of("self", "label", outerId), captureNames(direct));
        assertEquals(originalTypes, shell.getCaptureList().stream().map(CaptureDef::getType).toList());
        assertEquals(metadata, shell.getLambdaMeta());
        var shadowParameter = shadow.targetFunction().getParameter(0);
        assertNotNull(shadowParameter);
        assertEquals("seed", shadowParameter.name());
        assertTrue(plan.captureSlots(shadow).isEmpty());
        // Both a forwarding-only lambda and one that writes its capture use their own writable slot.
        for (var captured : lambdas.subList(0, lambdas.indexOf(shadow))) {
            assertEquals(Map.of("seed", outerId), plan.captureSlots(captured));
            var target = captured.targetFunction();
            assertNull(target.getVariableById("seed"));
            var variable = target.getVariableById(outerId);
            var capture = target.getCapture(outerId);
            assertNotNull(variable);
            assertNotNull(capture);
            assertEquals(GdIntType.INT, variable.type());
            assertFalse(variable.ref());
            assertEquals(GdIntType.INT, capture.type());
            assertSame(target, capture.definedInFunction());
        }
        assertEquals(List.of(shadowId), captureNames(lambdas.getLast()));
    }

    @Test
    void remapsCapturesAcrossCoroutineBoundariesWithoutCopyingFrameParameters() throws Exception {
        var functions = buildGraphs("""
                signal tick

                func ordinary(seed: int) -> Callable:
                    seed += 1
                    return func(n: int) -> int:
                        n += 1
                        await tick
                        return seed + n

                func suspended(seed: int) -> Callable:
                    seed += 1
                    await tick
                    return func() -> int:
                        return seed
                """);
        var lambdas = lambdaContexts(functions);
        var suspendedLambda = lambdas.getFirst();
        var ordinaryLambda = lambdas.getLast();
        var untouched = ordinaryLambda.targetFunction().getCapture("seed");
        var plan = FrontendParameterStoragePlan.plan(functions);
        plan.applyCaptureSlots();

        var outerId = plan.parameterSlots(named(functions, "ordinary")).get("seed");
        assertTrue(plan.parameterSlots(suspendedLambda).isEmpty());
        assertEquals(Map.of("seed", outerId), plan.captureSlots(suspendedLambda));
        assertEquals(List.of("self", outerId), captureNames(suspendedLambda));
        assertTrue(plan.parameterSlots(named(functions, "suspended")).isEmpty());
        assertTrue(plan.captureSlots(ordinaryLambda).isEmpty());
        assertSame(untouched, ordinaryLambda.targetFunction().getCapture("seed"));
    }

    @Test
    void leavesReadOnlyFunctionsAndCapturesUntouched() throws Exception {
        var functions = buildGraphs("""
                func read(seed: int) -> Callable:
                    return func() -> int:
                        return seed
                """);
        var outer = named(functions, "read");
        var nested = lambda(functions);
        var parameter = outer.targetFunction().getVariableById("seed");
        var capture = nested.targetFunction().getCapture("seed");
        var plan = FrontendParameterStoragePlan.plan(functions);
        plan.applyCaptureSlots();

        assertTrue(plan.parameterSlots(outer).isEmpty());
        assertTrue(plan.captureSlots(nested).isEmpty());
        assertSame(parameter, outer.targetFunction().getVariableById("seed"));
        assertSame(capture, nested.targetFunction().getCapture("seed"));
    }

    @Test
    void rejectsDriftedCaptureListsBeforeChangingAnyShell() throws Exception {
        for (var names : List.of(List.of("offset", "seed"), List.of("seed"), List.of("seed", "offset", "extra"))) {
            var functions = buildGraphs("""
                    func make(seed: int, offset: int) -> Array:
                        seed += 1
                        var first: Callable = func() -> int:
                            return seed
                        var second: Callable = func() -> int:
                            return seed + offset
                        return [first, second]
                    """);
            var lambdas = lambdaContexts(functions);
            var first = lambdas.getFirst().targetFunction();
            var second = lambdas.getLast().targetFunction();
            var plan = FrontendParameterStoragePlan.plan(functions);
            var original = first.getCapture("seed");
            second.clearCaptures();
            for (var name : names) {
                second.addCapture(new LirCaptureDef(name, GdIntType.INT, second));
            }
            var variables = Map.copyOf(second.getVariables());
            var failure = assertThrows(IllegalStateException.class, plan::applyCaptureSlots);
            assertTrue(failure.getMessage().contains(second.getName()), failure::getMessage);
            assertSame(original, first.getCapture("seed"));
            assertEquals(names, captureNames(lambdas.getLast()));
            assertEquals(variables, second.getVariables());
        }
    }

    @Test
    void rejectsNonLambdaBeforeChangingAnyShell() throws Exception {
        var functions = buildGraphs("""
                func make(seed: int) -> Array:
                    seed += 1
                    var first: Callable = func() -> int:
                        return seed
                    var second: Callable = func() -> int:
                        return seed + 1
                    return [first, second]
                """);
        var lambdas = lambdaContexts(functions);
        var first = lambdas.getFirst().targetFunction();
        var second = lambdas.getLast().targetFunction();
        var plan = FrontendParameterStoragePlan.plan(functions);
        second.setLambda(false);
        var firstCaptures = first.getCaptureList();
        var secondCaptures = second.getCaptureList();
        var firstVariables = Map.copyOf(first.getVariables());
        var secondVariables = Map.copyOf(second.getVariables());

        assertThrows(IllegalStateException.class, plan::applyCaptureSlots);
        assertAll(
                () -> assertEquals(firstCaptures, first.getCaptureList()),
                () -> assertEquals(secondCaptures, second.getCaptureList()),
                () -> assertEquals(firstVariables, first.getVariables()),
                () -> assertEquals(secondVariables, second.getVariables())
        );
    }

    @Test
    void refusesToRenameCapturesInAnAlreadyMaterializedBody() throws Exception {
        var functions = buildGraphs("""
                func make(seed: int) -> Callable:
                    seed += 1
                    return func() -> int:
                        return seed
                """);
        var shell = lambda(functions).targetFunction();
        var capture = shell.getCapture("seed");
        var plan = FrontendParameterStoragePlan.plan(functions);
        shell.addBasicBlock(new LirBasicBlock("entry"));
        assertThrows(IllegalStateException.class, plan::applyCaptureSlots);
        assertSame(capture, shell.getCapture("seed"));
    }

    private static @NotNull List<String> captureNames(@NotNull FunctionLoweringContext context) {
        return context.targetFunction().getCaptureList().stream().map(CaptureDef::getName).toList();
    }

    private static @NotNull List<FunctionLoweringContext> lambdaContexts(@NotNull List<FunctionLoweringContext> functions) {
        return functions.stream().filter(f -> f.sourceOwner() instanceof LambdaExpression).toList();
    }

    private static void assertWrites(@NotNull FunctionLoweringContext context, String... names) {
        var parameters = switch (context.sourceOwner()) {
            case FunctionDeclaration function -> function.parameters();
            case LambdaExpression lambda -> lambda.parameters();
            default -> throw new AssertionError(context.sourceOwner());
        };
        var actual = FrontendParameterStoragePlan.collectWritableParameters(context);
        assertEquals(names.length, actual.size(), () -> context.targetFunction().getName() + ": " + actual);
        for (var name : names) {
            var expected = parameters.stream().filter(parameter -> parameter.name().equals(name)).findFirst().orElseThrow();
            assertTrue(actual.stream().anyMatch(parameter -> parameter == expected), () -> "Missing declaration " + name);
        }
    }

    private static @NotNull FunctionLoweringContext named(
            @NotNull List<FunctionLoweringContext> functions, @NotNull String name
    ) {
        return functions.stream().filter(f -> f.targetFunction().getName().equals(name)).findFirst().orElseThrow();
    }

    private static @NotNull FunctionLoweringContext lambda(@NotNull List<FunctionLoweringContext> functions) {
        return lambdaContexts(functions).getFirst();
    }

    private static @NotNull List<FunctionLoweringContext> buildGraphs(@NotNull String source) throws Exception {
        var context = analyze(source);
        assertFalse(context.isStopRequested(), () -> context.diagnosticManager().snapshot().toString());
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        assertFalse(context.diagnosticManager().hasErrors(), () -> context.diagnosticManager().snapshot().toString());
        return context.requireFunctionLoweringContexts();
    }

    private static @NotNull FrontendLoweringContext analyze(@NotNull String source) throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(
                Path.of("tmp", "parameter_storage.gd"),
                "class_name ParameterStorage\nextends Node\n\n" + source,
                diagnostics
        );
        assertTrue(diagnostics.isEmpty(), () -> diagnostics.snapshot().toString());
        var context = new FrontendLoweringContext(
                new FrontendModule("test_module", List.of(unit), Map.of()),
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                diagnostics
        );
        new FrontendLoweringAnalysisPass().run(context);
        return context;
    }
}
