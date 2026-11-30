package gd.script.gdcc.frontend.sema.analyzer;

import dev.superice.gdparser.frontend.ast.ArrayExpression;
import dev.superice.gdparser.frontend.ast.BreakStatement;
import dev.superice.gdparser.frontend.ast.CallExpression;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.GetNodeExpression;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import dev.superice.gdparser.frontend.ast.LiteralExpression;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.Parameter;
import dev.superice.gdparser.frontend.ast.ReturnStatement;
import dev.superice.gdparser.frontend.ast.SelfExpression;
import dev.superice.gdparser.frontend.ast.SourceFile;
import dev.superice.gdparser.frontend.gdscript.DiagnosticCodes;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.DiagnosticSnapshot;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.FrontendParseRecovery;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.sema.FrontendAnalysisData;
import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.frontend.sema.FrontendCallResolutionStatus;
import gd.script.gdcc.frontend.sema.FrontendExpressionTypeStatus;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeLookupStatus;
import gd.script.gdcc.type.GdIntType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/// Anchors the parameter-default metadata owner sweep and the `PARAMETER_DEFAULT` visible-value
/// island: accepted forms publish full facts plus `defaultValueFunc` metadata, rejected forms
/// produce exactly one anchored diagnostic and reclaim the metadata, and the reclaimed state is
/// what body arity checks observe.
class FrontendParameterDefaultMetadataOwnerTest {
    private static final @NotNull String ORDER_CATEGORY = "sema.invalid_parameter_default_order";
    private static final @NotNull String UNSUPPORTED_DEFAULT_CATEGORY =
            "sema.unsupported_parameter_default_expression";

    @Test
    void literalDefaultPublishesFactsAndMetadata() throws Exception {
        var input = analyze("literal_default.gd", """
                class_name LiteralDefault
                extends RefCounted
                
                func ping(count, limit = 5):
                    return limit
                """);

        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        var ping = findFunction(input.unit().ast(), "ping");
        var defaultRoot = ping.parameters().getLast().defaultValue();
        // The default expression publishes into the same AST-identity side tables as body facts.
        var rootType = input.analysisData().expressionTypes().get(defaultRoot);
        assertNotNull(rootType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, rootType.status());
        assertEquals("int", Objects.requireNonNull(rootType.publishedType()).getTypeName());
        assertEquals("_default_ping$limit", requireParameterDef(input, "LiteralDefault", "ping", "limit")
                .getDefaultValueFunc());
    }

    @Test
    void builtinConstructorAndStaticCallDefaultsAreAccepted() throws Exception {
        var input = analyze("builtin_and_static_default.gd", """
                class_name BuiltinAndStaticDefault
                extends RefCounted
                
                static func make_default() -> int:
                    return 1
                
                func ping(offset = Vector2(1, 2), seed = make_default()):
                    return seed
                """);

        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        var ping = findFunction(input.unit().ast(), "ping");
        var constructorDefault = ping.parameters().getFirst().defaultValue();
        var constructorType = input.analysisData().expressionTypes().get(constructorDefault);
        assertNotNull(constructorType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, constructorType.status());
        assertEquals("Vector2", Objects.requireNonNull(constructorType.publishedType()).getTypeName());

        var callDefault = findNode(
                ping.parameters().get(1).defaultValue(),
                CallExpression.class,
                _ -> true
        );
        var resolvedCall = input.analysisData().resolvedCalls().get(callDefault);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals("make_default", resolvedCall.callableName());

        assertEquals("_default_ping$offset", requireParameterDef(input, "BuiltinAndStaticDefault", "ping", "offset")
                .getDefaultValueFunc());
        assertEquals("_default_ping$seed", requireParameterDef(input, "BuiltinAndStaticDefault", "ping", "seed")
                .getDefaultValueFunc());
    }

    @Test
    void crossDefaultCallReadsPlaceholderMetadata() throws Exception {
        var input = analyze("cross_default_call.gd", """
                class_name CrossDefaultCall
                extends RefCounted
                
                func f(a = 1):
                    return a
                
                func g(x = f()):
                    return x
                """);

        // `f()` omits the only parameter: the call resolves because f's placeholder metadata is
        // already written when g's island runs (phase 2 completes module-wide first).
        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        assertEquals("_default_f$a", requireParameterDef(input, "CrossDefaultCall", "f", "a")
                .getDefaultValueFunc());
        assertEquals("_default_g$x", requireParameterDef(input, "CrossDefaultCall", "g", "x")
                .getDefaultValueFunc());
        var g = findFunction(input.unit().ast(), "g");
        var call = findNode(g.parameters().getLast().defaultValue(), CallExpression.class, _ -> true);
        var resolvedCall = input.analysisData().resolvedCalls().get(call);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
    }

    @Test
    void instanceMethodDefaultsMayUseSelfAndInstanceMembers() throws Exception {
        var input = analyze("instance_self_default.gd", """
                class_name InstanceSelfDefault
                extends Node
                
                var hp: int = 10
                
                func read_hp() -> int:
                    return hp
                
                func ping(copy = self.hp, receiver = self, computed = read_hp()):
                    return copy
                """);

        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        var ping = findFunction(input.unit().ast(), "ping");
        // `self` binds normally inside an instance method's default island.
        var selfUseSite = findNode(
                ping.parameters().get(1).defaultValue(),
                SelfExpression.class,
                _ -> true
        );
        var selfBinding = input.analysisData().symbolBindings().get(selfUseSite);
        assertNotNull(selfBinding);
        assertEquals(FrontendBindingKind.SELF, selfBinding.kind());
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(input.analysisData().expressionTypes().get(ping.parameters().get(1).defaultValue()))
                        .status()
        );
        var memberCall = findNode(
                ping.parameters().get(2).defaultValue(),
                CallExpression.class,
                _ -> true
        );
        assertEquals(
                FrontendCallResolutionStatus.RESOLVED,
                Objects.requireNonNull(input.analysisData().resolvedCalls().get(memberCall)).status()
        );
        assertEquals("_default_ping$copy", requireParameterDef(input, "InstanceSelfDefault", "ping", "copy")
                .getDefaultValueFunc());
        assertEquals("_default_ping$receiver", requireParameterDef(input, "InstanceSelfDefault", "ping", "receiver")
                .getDefaultValueFunc());
        assertEquals("_default_ping$computed", requireParameterDef(input, "InstanceSelfDefault", "ping", "computed")
                .getDefaultValueFunc());
    }

    @Test
    void typedContainerDefaultReceivesParameterSlotAsExpectedType() throws Exception {
        var input = analyze("typed_container_default.gd", """
                class_name TypedContainerDefault
                extends RefCounted
                
                func ping(values: Array[int] = [1, 2]):
                    return values
                """);

        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        var ping = findFunction(input.unit().ast(), "ping");
        var arrayLiteral = assertInstanceOf(ArrayExpression.class, ping.parameters().getLast().defaultValue());
        // The parameter slot type must reach the island as expected type, otherwise the literal
        // would degenerate to `Array[Variant]`.
        var plan = input.analysisData().containerLiteralPlans().get(arrayLiteral);
        assertNotNull(plan);
        assertEquals("Array[int]", plan.resultType().getTypeName());
        var rootType = input.analysisData().expressionTypes().get(arrayLiteral);
        assertNotNull(rootType);
        assertEquals("Array[int]", Objects.requireNonNull(rootType.publishedType()).getTypeName());
        assertEquals("_default_ping$values", requireParameterDef(input, "TypedContainerDefault", "ping", "values")
                .getDefaultValueFunc());
    }

    @Test
    void staticFunctionLiteralDefaultIsAccepted() throws Exception {
        var input = analyze("static_literal_default.gd", """
                class_name StaticLiteralDefault
                extends RefCounted
                
                static func ping(count = 5):
                    return count
                """);

        assertTrue(input.diagnostics().snapshot().isEmpty(), input.diagnostics().snapshot()::toString);
        // Static functions always synthesize under the `_default_s_` prefix.
        assertEquals("_default_s_ping$count", requireParameterDef(input, "StaticLiteralDefault", "ping", "count")
                .getDefaultValueFunc());
    }

    @Test
    void parameterReferenceDefaultStopsAtLayerAndIsRejected() throws Exception {
        var input = analyze("parameter_reference_default.gd", """
                class_name ParameterReferenceDefault
                extends RefCounted
                
                static var shadowed = 1
                
                func ping(shadowed, alias = shadowed):
                    return alias
                """);

        var ping = findFunction(input.unit().ast(), "ping");
        var defaultRoot = ping.parameters().getLast().defaultValue();
        // Exactly one owner diagnostic anchored at the default root; the resolver must not fall
        // through to the outer static property shadowed by the parameter.
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(1, ownerDiagnostics.size(), ownerDiagnostics::toString);
        assertEquals(FrontendRange.fromAstRange(defaultRoot.range()), ownerDiagnostics.getFirst().range());
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.binding").isEmpty());

        var useSite = findNode(defaultRoot, IdentifierExpression.class, id -> id.name().equals("shadowed"));
        var binding = input.analysisData().symbolBindings().get(useSite);
        assertNotNull(binding);
        assertEquals(FrontendBindingKind.PARAMETER, binding.kind());
        assertEquals(ScopeLookupStatus.FOUND_BLOCKED, binding.valueAccessStatus());
        assertSame(ping.parameters().getFirst(), binding.declarationSite());
        assertNull(requireParameterDef(input, "ParameterReferenceDefault", "ping", "alias").getDefaultValueFunc());
    }

    @Test
    void localReferenceDefaultIsRejected() throws Exception {
        var input = analyze("local_reference_default.gd", """
                class_name LocalReferenceDefault
                extends RefCounted
                
                func ping(alias = body_local):
                    var body_local = 1
                    return alias
                """);

        var ping = findFunction(input.unit().ast(), "ping");
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(1, ownerDiagnostics.size(), ownerDiagnostics::toString);
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.binding").isEmpty());

        var defaultRoot = ping.parameters().getLast().defaultValue();
        var useSite = findNode(defaultRoot, IdentifierExpression.class, id -> id.name().equals("body_local"));
        var binding = input.analysisData().symbolBindings().get(useSite);
        assertNotNull(binding);
        assertEquals(FrontendBindingKind.LOCAL_VAR, binding.kind());
        assertEquals(ScopeLookupStatus.FOUND_BLOCKED, binding.valueAccessStatus());
        assertNull(requireParameterDef(input, "LocalReferenceDefault", "ping", "alias").getDefaultValueFunc());
    }

    @Test
    void awaitDefaultIsRejected() throws Exception {
        var input = analyze("await_default.gd", """
                class_name AwaitDefault
                extends Node
                
                signal done()
                
                func ping(value = await done):
                    return value
                """);

        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(1, ownerDiagnostics.size(), ownerDiagnostics::toString);
        // The await boundary stays silent inside the island (no unsupported-expression/route
        // diagnostic, no coroutine classification).
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.unsupported_expression_route").isEmpty());
        assertTrue(input.analysisData().coroutineFunctions().isEmpty());
        assertTrue(input.analysisData().coroutineLambdaOwners().isEmpty());
        assertNull(requireParameterDef(input, "AwaitDefault", "ping", "value").getDefaultValueFunc());
    }

    @Test
    void getNodeDefaultIsRejected() throws Exception {
        var input = analyze("get_node_default.gd", """
                class_name GetNodeDefault
                extends Node
                
                func ping(child = $Camera3D, unique = %Unique):
                    return child
                """);

        var ping = findFunction(input.unit().ast(), "ping");
        // Both shorthand forms stay fail-closed inside the parameter-default island: the owner
        // emits one diagnostic per offending parameter and the leaf stays silently BLOCKED.
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(2, ownerDiagnostics.size(), ownerDiagnostics::toString);
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.deferred_expression_resolution").isEmpty());
        for (var parameter : ping.parameters()) {
            var getNode = findNode(
                    parameter.defaultValue(),
                    GetNodeExpression.class,
                    _ -> true
            );
            var getNodeType = input.analysisData().expressionTypes().get(getNode);
            assertNotNull(getNodeType);
            assertEquals(FrontendExpressionTypeStatus.BLOCKED, getNodeType.status());
            assertNull(requireParameterDef(input, "GetNodeDefault", "ping", parameter.name()).getDefaultValueFunc());
        }
    }

    @Test
    void staticMethodSelfMemberDefaultIsRejected() throws Exception {
        var input = analyze("static_self_default.gd", """
                class_name StaticSelfDefault
                extends RefCounted
                
                var hp: int = 10
                
                static func ping(copy = self.hp):
                    return copy
                """);

        var ping = findFunction(input.unit().ast(), "ping");
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(1, ownerDiagnostics.size(), input.diagnostics().snapshot()::toString);
        // Neither `bindSelf` nor the chain route may pre-emit inside the island.
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.binding").isEmpty());
        var defaultRoot = ping.parameters().getLast().defaultValue();
        var rootType = input.analysisData().expressionTypes().get(defaultRoot);
        assertNotNull(rootType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, rootType.status());
        assertNull(requireParameterDef(input, "StaticSelfDefault", "ping", "copy").getDefaultValueFunc());
    }

    @Test
    void mandatoryParameterAfterOptionalIsRejected() throws Exception {
        assertOrderRecovery("mandatory_after_optional.gd", """
                class_name MandatoryAfterOptional
                extends RefCounted
                
                func ping(a = 1, b):
                    return b
                """, "MandatoryAfterOptional", "b", DiagnosticCodes.SIGNATURE_MANDATORY_AFTER_OPTIONAL);
    }

    @Test
    void variadicParameterCannotHaveDefault() throws Exception {
        assertOrderRecovery("variadic_default.gd", """
                class_name VariadicDefault
                extends RefCounted
                
                func ping(a = 1, ...rest = [2]):
                    pass
                """, "VariadicDefault", "rest", DiagnosticCodes.SIGNATURE_REST_WITH_DEFAULT);
    }

    private static void assertOrderRecovery(
            String fileName, String source, String className, String parameterName, String parserCode
    ) throws Exception {
        var original = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", fileName), source, original);
        var function = findFunction(unit.ast(), "ping");
        var offender = function.parameters().getLast();
        var recovery = unit.parseRecoveries().getFirst();
        assertEquals(1, unit.parseRecoveries().size());
        assertSame(function, recovery.owner());
        assertEquals("function.signature", recovery.facet());
        assertEquals(parserCode, recovery.code());
        var parserErrors = original.snapshot().asList();
        assertEquals(1, parserErrors.size());
        assertTrue(recovery.range().startByte() >= offender.range().startByte());
        assertTrue(recovery.range().endByte() <= offender.range().endByte());
        for (var active : List.of(original, new DiagnosticManager())) {
            var input = analyzeUnit(unit, active);
            var errors = active.snapshot().asList();
            assertEquals(1, errors.size());
            if (active == original) {
                assertEquals(parserErrors, errors);
            } else {
                assertEquals(ORDER_CATEGORY, errors.getFirst().category());
                assertEquals(FrontendRange.fromAstRange(offender.range()), errors.getFirst().range());
            }
            assertEquals(errors.getFirst(), input.analysisData().claimedParseRecoveries().get(recovery));
            assertEquals(FrontendDiagnosticSeverity.ERROR, errors.getFirst().severity());
            var compiled = requireFunctionDef(input, className, "ping");
            assertNull(compiled.getParameter(parameterName).getDefaultValueFunc());
            assertEquals("_default_ping$a", compiled.getParameter("a").getDefaultValueFunc());
            assertTrue(input.analysisData().scopesByAst().containsKey(function.body()));
        }
        var manual = manualOrderViolation(offender.variadic());
        var input = analyzeUnit(manual, new DiagnosticManager());
        var errors = input.diagnostics().snapshot().asList();
        assertEquals(1, errors.size());
        assertEquals(ORDER_CATEGORY, errors.getFirst().category());
        var manualFunction = findFunction(manual.ast(), "ping");
        assertEquals(FrontendRange.fromAstRange(manualFunction.parameters().getLast().range()), errors.getFirst().range());
        assertNull(requireParameterDef(input, "ManualOrder", "ping", parameterName).getDefaultValueFunc());
    }

    @Test
    void wrongCodeAndOutOfParameterRangeRecoveryDoNotSuppressManualOrderError() throws Exception {
        var manual = manualOrderViolation(false);
        var function = findFunction(manual.ast(), "ping");
        var firstRange = FrontendRange.fromAstRange(function.parameters().getFirst().range());
        var lastRange = FrontendRange.fromAstRange(function.parameters().getLast().range());
        var recoveries = List.of(
                new FrontendParseRecovery(DiagnosticCodes.SIGNATURE_REST_WITH_DEFAULT, FrontendDiagnosticSeverity.ERROR,
                        "unrelated rest diagnostic", lastRange, function, "function.signature"),
                new FrontendParseRecovery(DiagnosticCodes.SIGNATURE_MANDATORY_AFTER_OPTIONAL, FrontendDiagnosticSeverity.ERROR,
                        "outside this parameter", firstRange, function, "function.signature")
        );
        var unit = new FrontendSourceUnit(manual.path(), manual.source(), manual.ast(), false, recoveries);
        var manager = new DiagnosticManager();
        var parserErrors = recoveries.stream().map(r ->
                FrontendDiagnostic.error(r.code(), r.message(), FrontendDiagnostic.sourcePathText(unit.path()), r.range())).toList();
        manager.reportAll(parserErrors);
        var input = analyzeUnit(unit, manager);
        var errors = manager.snapshot().asList();
        assertEquals(3, errors.size());
        assertEquals(parserErrors, errors.subList(0, 2));
        assertEquals(ORDER_CATEGORY, errors.getLast().category());
        assertEquals(lastRange, errors.getLast().range());
        assertTrue(input.analysisData().claimedParseRecoveries().isEmpty());
        assertNull(requireParameterDef(input, "ManualOrder", "ping", "b").getDefaultValueFunc());
    }

    @Test
    void bareSuperDefaultReclaimsMetadataWithoutEchoInEitherManager() throws Exception {
        var original = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "super_default.gd"), """
                class_name SuperDefault
                extends Node
                func ping(x = super):
                    return x
                """, original);
        var parameter = findFunction(unit.ast(), "ping").parameters().getFirst();
        var parsed = original.snapshot().asList();
        assertEquals(1, parsed.size());
        assertEquals(DiagnosticCodes.SUPER_MISSING_ACCESS, parsed.getFirst().category());
        assertSame(parameter, unit.parseRecoveries().getFirst().owner());
        for (var manager : List.of(original, new DiagnosticManager())) {
            var input = analyzeUnit(unit, manager);
            assertNull(requireParameterDef(input, "SuperDefault", "ping", "x").getDefaultValueFunc());
            var errors = manager.snapshot().asList();
            assertEquals(1, errors.size());
            if (manager == original) {
                assertEquals(parsed, errors);
            } else {
                assertEquals("sema.expression_resolution", errors.getFirst().category());
                assertEquals(FrontendRange.fromAstRange(parameter.defaultValue().range()), errors.getFirst().range());
            }
        }
    }

    @Test
    void illegalBreakInDefaultLambdaKeepsOnlyParserErrorAndReclaimsMetadata() throws Exception {
        var parserDiagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "broken_default_lambda.gd"), """
                class_name BrokenDefaultLambda
                extends RefCounted
                func ping(cb = func(): break, kept = 1):
                    return kept
                func healthy() -> int:
                    return 2
                """, parserDiagnostics);
        var function = findFunction(unit.ast(), "ping");
        var lambda = assertInstanceOf(LambdaExpression.class, function.parameters().getFirst().defaultValue());
        var jump = assertInstanceOf(BreakStatement.class, lambda.body().statements().getFirst());
        var keptDefault = function.parameters().getLast().defaultValue();
        var healthy = findFunction(unit.ast(), "healthy");
        var returned = assertInstanceOf(ReturnStatement.class, healthy.body().statements().getFirst());
        assertEquals(1, unit.parseRecoveries().size());
        var recovery = unit.parseRecoveries().getFirst();
        var range = FrontendRange.fromAstRange(jump.range());
        var expected = FrontendDiagnostic.error(
                DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN, "Cannot use \"break\" outside of a loop.",
                "tmp/broken_default_lambda.gd", range
        );
        assertEquals(73, range.startByte());
        assertEquals(78, range.endByte());
        assertEquals(List.of(expected), parserDiagnostics.snapshot().asList());
        assertSame(jump, recovery.owner());
        assertEquals("statement.control", recovery.facet());
        assertEquals(expected.category(), recovery.code());
        assertEquals(range, recovery.range());

        for (var compileMode : List.of(false, true)) {
            for (var active : List.of(parserDiagnostics, new DiagnosticManager())) {
                var input = analyzeUnit(unit, active, compileMode);
                var data = input.analysisData();
                assertEquals(List.of(expected), active.snapshot().asList(), "compile mode: " + compileMode);
                assertEquals(List.of(expected), data.diagnostics().asList());
                var claims = data.claimedParseRecoveries();
                if (active == parserDiagnostics) {
                    assertEquals(1, claims.size());
                    assertEquals(expected, claims.get(recovery));
                } else {
                    assertTrue(claims.isEmpty());
                }
                assertNull(requireParameterDef(input, "BrokenDefaultLambda", "ping", "cb").getDefaultValueFunc());
                assertEquals("_default_ping$kept",
                        requireParameterDef(input, "BrokenDefaultLambda", "ping", "kept").getDefaultValueFunc());
                assertEquals(GdIntType.INT, data.expressionTypes().get(keptDefault).publishedType());
                assertTrue(data.scopesByAst().containsKey(function.body()));
                assertTrue(data.scopesByAst().containsKey(healthy.body()));
                assertEquals(GdIntType.INT, data.expressionTypes().get(returned.value()).publishedType());
                assertFalse(data.skippedSubtreeRoots().containsKey(function));
                assertFalse(data.skippedSubtreeRoots().containsKey(lambda));
                assertFalse(data.expressionTypes().containsKey(lambda));
                assertTrue(data.lambdaPlans().isEmpty());
                assertTrue(data.lambdaIdentities().isEmpty());
            }
        }
    }

    @Test
    void damagedDefaultLambdaDoesNotHideSiblingDefaultErrorOrExecutableLambdaLoop() throws Exception {
        var parserDiagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "independent_default_error.gd"), """
                class_name IndependentDefaultError
                extends RefCounted
                func ping(cb = func(): break, failed = missing_default):
                    pass
                func healthy():
                    var cb = func():
                        while true:
                            break
                """, parserDiagnostics);
        var function = findFunction(unit.ast(), "ping");
        var failed = function.parameters().getLast().defaultValue();
        var failedRange = FrontendRange.fromAstRange(failed.range());
        var healthy = findFunction(unit.ast(), "healthy");
        var executable = findNode(healthy.body(), LambdaExpression.class, _ -> true);
        var loopBreak = findNode(executable.body(), BreakStatement.class, _ -> true);
        assertEquals(1, parserDiagnostics.snapshot().asList().size());
        var parserError = parserDiagnostics.snapshot().getFirst();
        assertEquals(DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN, parserError.category());
        assertTrue(parserError.range().endByte() <= failedRange.startByte());

        var input = analyzeUnit(unit, new DiagnosticManager(), true);
        var diagnostics = input.analysisData().diagnostics().asList();
        var independentError = FrontendDiagnostic.error(
                "sema.binding", "Unable to resolve value binding 'missing_default'", parserError.sourcePath(), failedRange
        );
        assertEquals(1, diagnostics.stream().filter(parserError::equals).count());
        assertEquals(1, diagnostics.stream().filter(independentError::equals).count());
        assertTrue(diagnostics.stream().allMatch(diagnostic ->
                parserError.equals(diagnostic) || failedRange.equals(diagnostic.range())), diagnostics::toString);
        assertNull(requireParameterDef(input, "IndependentDefaultError", "ping", "failed").getDefaultValueFunc());
        var data = input.analysisData();
        assertEquals(1, data.lambdaPlans().size());
        assertNotNull(data.lambdaPlans().get(executable));
        assertEquals(0, data.lambdaIdentities().get(executable).ordinal());
        assertFalse(data.skippedSubtreeRoots().containsKey(loopBreak));
    }

    @Test
    void missingDefaultExpressionReclaimsOnlyItsOwnMetadata() throws Exception {
        var original = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "empty_default_slot.gd"), """
                class_name EmptyDefaultSlot
                func ping(kept = 1, broken = ):
                    return kept
                """, original);
        var function = findFunction(unit.ast(), "ping");
        var broken = function.parameters().getLast().defaultValue();
        var expected = original.snapshot().asList();
        assertEquals(1, expected.size());
        assertEquals("parse.missing_expression.parameter_default", expected.getFirst().category());
        for (var active : List.of(original, new DiagnosticManager())) {
            var input = analyzeUnit(unit, active);
            var def = requireFunctionDef(input, "EmptyDefaultSlot", "ping");
            assertEquals("_default_ping$kept", def.getParameter("kept").getDefaultValueFunc());
            assertNull(def.getParameter("broken").getDefaultValueFunc());
            assertTrue(input.analysisData().skippedSubtreeRoots().containsKey(broken));
            assertTrue(input.analysisData().scopesByAst().containsKey(function.body()));
            assertEquals(expected, active.snapshot().asList());
        }
    }

    private static FrontendSourceUnit manualOrderViolation(boolean variadic) {
        var diagnostics = new DiagnosticManager();
        var source = "class_name ManualOrder\nfunc ping(a = 1, " + (variadic ? "...rest" : "b = 2") + "):\n    pass\n";
        var healthy = new GdScriptParserService().parseUnit(Path.of("tmp", "manual_order.gd"), source, diagnostics);
        assertTrue(diagnostics.isEmpty());
        var function = findFunction(healthy.ast(), "ping");
        var parameter = function.parameters().getLast();
        var manual = new Parameter(parameter.name(), parameter.type(),
                variadic ? new LiteralExpression("int", "2", parameter.range()) : null, variadic, parameter.range());
        var invalid = new FunctionDeclaration(function.name(), List.of(function.parameters().getFirst(), manual),
                function.returnType(), function.isStatic(), function.body(), function.range());
        var statements = healthy.ast().statements().stream().map(s -> s == function ? invalid : s).toList();
        return new FrontendSourceUnit(healthy.path(), healthy.source(), new SourceFile(statements, healthy.ast().range()));
    }

    @Test
    void omittedArgumentCallsPassArityWhenDefaultsAccepted() throws Exception {
        var input = analyze("omitted_argument_calls.gd", """
                class_name OmittedArgumentCalls
                extends RefCounted
                
                func ping(a, b = 5, c = "s"):
                    return b
                
                func caller():
                    ping(1)
                    ping(1, 2)
                    ping(1, 2, "x")
                """);

        assertFalse(input.diagnostics().snapshot().hasErrors(), input.diagnostics().snapshot()::toString);
        var caller = findFunction(input.unit().ast(), "caller");
        var calls = new ArrayList<CallExpression>();
        collectMatchingNodes(caller.body(), CallExpression.class, _ -> true, calls);
        assertEquals(3, calls.size());
        for (var call : calls) {
            var resolvedCall = input.analysisData().resolvedCalls().get(call);
            assertNotNull(resolvedCall);
            assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        }
    }

    @Test
    void missingRequiredArgumentStillReportsTooFew() throws Exception {
        var input = analyze("missing_required_argument.gd", """
                class_name MissingRequiredArgument
                extends RefCounted
                
                func ping(a, b = 5):
                    return b
                
                func caller():
                    ping()
                """);

        // Defaults are accepted and kept; omitting past the required prefix stays an error.
        assertTrue(input.diagnostics().snapshot().asList().stream().anyMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && diagnostic.message().contains("missing required parameter #1 ('a')")
        ), input.diagnostics().snapshot()::toString);
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
        assertEquals("_default_ping$b", requireParameterDef(input, "MissingRequiredArgument", "ping", "b")
                .getDefaultValueFunc());
    }

    @Test
    void sweepSkipsInitAndKeepsExistingRejectionPath() throws Exception {
        var input = analyze("init_default_skipped.gd", """
                class_name InitDefaultSkipped
                extends RefCounted
                
                func _init(seed = 1):
                    pass
                """);

        // The sweep never touches `_init`: no owner diagnostics, no metadata. The existing
        // fail-closed paths (parameterized `_init` type-check rejection + binding/chain subtree
        // diagnostics) keep reporting.
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), ORDER_CATEGORY).isEmpty());
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
        assertFalse(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.type_check").isEmpty());
        assertFalse(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.unsupported_binding_subtree").isEmpty());
        assertNull(requireParameterDef(input, "InitDefaultSkipped", "_init", "seed").getDefaultValueFunc());
    }

    @Test
    void lambdaParameterDefaultStaysFailClosed() throws Exception {
        var input = analyze("lambda_default_stays_closed.gd", """
                class_name LambdaDefaultStaysClosed
                extends RefCounted
                
                func ping():
                    var cb = func(item = 1):
                        return item
                """);

        // The variable analyzer keeps its lambda diagnostic; the sweep never sees lambda
        // parameters, so neither owner category may fire.
        assertEquals(
                1,
                diagnosticsByCategory(input.diagnostics().snapshot(), "sema.unsupported_parameter_default_value").size()
        );
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), ORDER_CATEGORY).isEmpty());
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
    }

    @Test
    void reclaimedDefaultMakesOmittingCallReportTooFewRegardlessOfSourceOrder() throws Exception {
        var input = analyze("reclaimed_default_too_few.gd", """
                class_name ReclaimedDefaultTooFew
                extends RefCounted
                
                func caller():
                    ping(1)
                
                func ping(a, b = a):
                    return b
                """);

        // The call site precedes the callee in source order, but the sweep finalizes metadata
        // before any body resolves: `b` is reclaimed to required, so `ping(1)` reports too-few.
        assertEquals(
                1,
                diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).size()
        );
        assertTrue(input.diagnostics().snapshot().asList().stream().anyMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && diagnostic.message().contains("missing required parameter #2 ('b')")
        ), input.diagnostics().snapshot()::toString);
        assertNull(requireParameterDef(input, "ReclaimedDefaultTooFew", "ping", "b").getDefaultValueFunc());
    }

    @Test
    void crossDefaultReclaimCornerKeepsCallerFactsWithoutRetroactiveInvalidation() throws Exception {
        var input = analyze("cross_default_reclaim_corner.gd", """
                class_name CrossDefaultReclaimCorner
                extends RefCounted
                
                func user(x = bad(1)):
                    return x
                
                func bad(a, b = a):
                    return b
                """);

        // `user` runs its island while `bad`'s placeholder is still published, so its omitting
        // call resolves and its own metadata stays; `bad` is then rejected and reclaimed. The
        // resolved call fact is not retroactively invalidated — the module fails closed through
        // `bad`'s diagnostic.
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(1, ownerDiagnostics.size(), ownerDiagnostics::toString);
        assertEquals("_default_user$x", requireParameterDef(input, "CrossDefaultReclaimCorner", "user", "x")
                .getDefaultValueFunc());
        assertNull(requireParameterDef(input, "CrossDefaultReclaimCorner", "bad", "b").getDefaultValueFunc());
        var user = findFunction(input.unit().ast(), "user");
        var call = findNode(user.parameters().getLast().defaultValue(), CallExpression.class, _ -> true);
        assertEquals(
                FrontendCallResolutionStatus.RESOLVED,
                Objects.requireNonNull(input.analysisData().resolvedCalls().get(call)).status()
        );
        assertTrue(input.diagnostics().snapshot().hasErrors());
    }

    @Test
    void incompatibleDefaultTypeKeepsMetadataAndReportsTypeCheck() throws Exception {
        var input = analyze("incompatible_default_type.gd", """
                class_name IncompatibleDefaultType
                extends RefCounted
                
                func ping(count: int = "x"):
                    return count
                """);

        var ping = findFunction(input.unit().ast(), "ping");
        var defaultRoot = ping.parameters().getLast().defaultValue();
        // Exactly one assignment-compatibility diagnostic anchored at the default expression; the
        // metadata is kept (arity still allows omission) and the owner stays silent.
        var typeCheckDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), "sema.type_check");
        assertEquals(1, typeCheckDiagnostics.size(), typeCheckDiagnostics::toString);
        assertEquals(FrontendRange.fromAstRange(defaultRoot.range()), typeCheckDiagnostics.getFirst().range());
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("String"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("int"));
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
        assertEquals("_default_ping$count", requireParameterDef(input, "IncompatibleDefaultType", "ping", "count")
                .getDefaultValueFunc());
    }

    @Test
    void sameNameStaticInstancePairDefaultsAreRejected() throws Exception {
        var input = analyze("static_instance_collision.gd", """
                class_name StaticInstanceCollision
                extends RefCounted
                
                static func ping(count = 1):
                    return count
                
                func ping(count = 2):
                    return count
                """);

        // Godot GDScript forbids same-name functions in one class; gdcc keeps parameter defaults
        // fail-closed under any same-name sibling. Each defaulted parameter earns exactly one
        // diagnostic anchored at its default root, and neither function receives metadata.
        var pingFunctions = findFunctions(input.unit().ast(), "ping");
        assertEquals(2, pingFunctions.size());
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(2, ownerDiagnostics.size(), input.diagnostics().snapshot()::toString);
        for (var ping : pingFunctions) {
            var defaultRoot = ping.parameters().getLast().defaultValue();
            assertNotNull(defaultRoot);
            assertTrue(ownerDiagnostics.stream().anyMatch(diagnostic ->
                            diagnostic.range().equals(FrontendRange.fromAstRange(defaultRoot.range()))),
                    ownerDiagnostics::toString);
        }
        var classDef = requireClassDef(input, "StaticInstanceCollision");
        for (var function : classDef.getFunctions()) {
            if (function.getName().equals("ping")) {
                assertNull(function.getParameter("count").getDefaultValueFunc());
            }
        }
    }

    @Test
    void sameStaticnessOverloadsWithDefaultsAreRejected() throws Exception {
        var input = analyze("same_staticness_overload.gd", """
                class_name SameStaticnessOverload
                extends RefCounted
                
                func ping(value = 1):
                    return value
                
                func ping(a, value = 2):
                    return value
                """);

        // Same-staticness overloads are also fail-closed even though the lowering triple
        // (name, static, arity) could tell them apart: without rejection both would synthesize
        // `_default_ping$value`.
        assertRejectedDefaultsWithoutIsland(input, "SameStaticnessOverload", "ping", 2);
    }

    @Test
    void sameArityOverloadsWithDifferentParameterNamesAreRejected() throws Exception {
        var input = analyze("same_arity_overload.gd", """
                class_name SameArityOverload
                extends RefCounted
                
                func ping(a = 1):
                    return a
                
                func ping(b = 2):
                    return b
                """);

        // The original ambiguity crash path: identical (name, static, arity) makes the skeleton
        // match pick a sibling whose parameter names drift. The fail-closed sibling check runs
        // before any parameter access, so both functions are rejected without an exception.
        assertRejectedDefaultsWithoutIsland(input, "SameArityOverload", "ping", 2);
    }

    @Test
    void sameNameSiblingWithoutDefaultStillRejectsDefaultedFunction() throws Exception {
        var input = analyze("one_sided_default_pair.gd", """
                class_name OneSidedDefaultPair
                extends RefCounted
                
                static func ping(a):
                    return a
                
                func ping(count = 2):
                    return count
                """);

        // The conflict is name-only: the sibling carries no default, yet the defaulted function
        // is still rejected so the synthetic-name contract never depends on sibling content.
        assertRejectedDefaultsWithoutIsland(input, "OneSidedDefaultPair", "ping", 1);
    }

    /// Asserts the same-name fail-closed contract for every `ping` overload: exactly
    /// `expectedDiagnosticCount` diagnostics anchored at the respective default roots, no metadata
    /// on any defaulted parameter, and no published expression facts (the island never ran).
    private static void assertRejectedDefaultsWithoutIsland(
            @NotNull AnalyzedInput input,
            @NotNull String className,
            @NotNull String functionName,
            int expectedDiagnosticCount
    ) {
        var ownerDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY);
        assertEquals(expectedDiagnosticCount, ownerDiagnostics.size(), input.diagnostics().snapshot()::toString);
        var defaultedRoots = new ArrayList<Node>();
        for (var function : findFunctions(input.unit().ast(), functionName)) {
            for (var parameter : function.parameters()) {
                if (parameter.defaultValue() != null) {
                    defaultedRoots.add(parameter.defaultValue());
                }
            }
        }
        assertEquals(expectedDiagnosticCount, defaultedRoots.size());
        for (var defaultRoot : defaultedRoots) {
            assertTrue(ownerDiagnostics.stream().anyMatch(diagnostic ->
                            diagnostic.range().equals(FrontendRange.fromAstRange(defaultRoot.range()))),
                    ownerDiagnostics::toString);
            assertNull(input.analysisData().expressionTypes().get(defaultRoot));
        }
        var classDef = requireClassDef(input, className);
        for (var function : classDef.getFunctions()) {
            if (!function.getName().equals(functionName)) {
                continue;
            }
            for (var index = 0; index < function.getParameterCount(); index++) {
                assertNull(function.getParameter(index).getDefaultValueFunc());
            }
        }
    }

    @Test
    void failedMemberAccessRetainsResolutionDiagnosticAndReclaims() throws Exception {
        var input = analyze("failed_member_default.gd", """
                class_name FailedMemberDefault
                extends RefCounted
                
                func ping(copy = self.missing_member):
                    return copy
                """);

        // FAILED traces keep reporting inside the island: the genuine resolution failure is the
        // single diagnostic, the owner stays silent, and the metadata is reclaimed because the
        // root is FAILED rather than RESOLVED/DYNAMIC.
        var memberDiagnostics = diagnosticsByCategory(input.diagnostics().snapshot(), "sema.member_resolution");
        assertEquals(1, memberDiagnostics.size(), input.diagnostics().snapshot()::toString);
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), "sema.binding").isEmpty());

        var ping = findFunction(input.unit().ast(), "ping");
        var defaultRoot = ping.parameters().getLast().defaultValue();
        var rootType = input.analysisData().expressionTypes().get(defaultRoot);
        assertNotNull(rootType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, rootType.status());
        assertNull(requireParameterDef(input, "FailedMemberDefault", "ping", "copy").getDefaultValueFunc());
    }

    @Test
    void unrecordedLambdaDefaultWithMatchStaysFailClosedAndReclaims() throws Exception {
        var input = analyze("lambda_match_default.gd", """
                class_name LambdaMatchDefault
                extends Node
                
                func ping(cb = func():
                    var value = 1
                    match value:
                        1:
                            return 1
                ):
                    return cb
                """);

        // The unrecorded lambda keeps the existing fail-closed diagnostic anchored at the lambda
        // (the default root); the nested match is never scanned, the owner adds nothing, and the
        // metadata is reclaimed.
        var unsupportedSubtreeDiagnostics = diagnosticsByCategory(
                input.diagnostics().snapshot(),
                "sema.unsupported_binding_subtree"
        );
        assertEquals(1, unsupportedSubtreeDiagnostics.size(), input.diagnostics().snapshot()::toString);
        assertTrue(diagnosticsByCategory(input.diagnostics().snapshot(), UNSUPPORTED_DEFAULT_CATEGORY).isEmpty());
        assertNull(requireParameterDef(input, "LambdaMatchDefault", "ping", "cb").getDefaultValueFunc());
    }

    private static @NotNull AnalyzedInput analyze(
            @NotNull String fileName,
            @NotNull String source
    ) throws Exception {
        var parserService = new GdScriptParserService();
        var diagnostics = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        return analyzeUnit(unit, diagnostics);
    }

    private static @NotNull AnalyzedInput analyzeUnit(
            @NotNull FrontendSourceUnit unit, @NotNull DiagnosticManager diagnostics
    ) throws Exception {
        return analyzeUnit(unit, diagnostics, false);
    }

    private static @NotNull AnalyzedInput analyzeUnit(
            @NotNull FrontendSourceUnit unit, @NotNull DiagnosticManager diagnostics, boolean compileMode
    ) throws Exception {
        var analyzer = new FrontendSemanticAnalyzer();
        var module = FrontendModule.singleUnit("test_module", unit);
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var analysisData = compileMode ? analyzer.analyzeForCompile(module, registry, diagnostics)
                : analyzer.analyze(module, registry, diagnostics);
        return new AnalyzedInput(unit, analysisData, diagnostics);
    }

    private static @NotNull LirClassDef requireClassDef(
            @NotNull AnalyzedInput input,
            @NotNull String className
    ) {
        return input.analysisData().moduleSkeleton().allClassDefs().stream()
                .filter(classDef -> classDef.getName().equals(className))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Class not found: " + className));
    }

    private static @NotNull LirFunctionDef requireFunctionDef(
            @NotNull AnalyzedInput input,
            @NotNull String className,
            @NotNull String functionName
    ) {
        return requireClassDef(input, className).getFunctions().stream()
                .filter(function -> function.getName().equals(functionName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Function not found: " + functionName));
    }

    private static @NotNull LirParameterDef requireParameterDef(
            @NotNull AnalyzedInput input,
            @NotNull String className,
            @NotNull String functionName,
            @NotNull String parameterName
    ) {
        var parameterDef = requireFunctionDef(input, className, functionName).getParameter(parameterName);
        if (parameterDef == null) {
            throw new AssertionError("Parameter not found: " + parameterName);
        }
        return parameterDef;
    }

    private static @NotNull List<FrontendDiagnostic> diagnosticsByCategory(
            @NotNull DiagnosticSnapshot diagnostics,
            @NotNull String category
    ) {
        return diagnostics.asList().stream()
                .filter(diagnostic -> diagnostic.category().equals(category))
                .toList();
    }

    private static @NotNull FunctionDeclaration findFunction(
            @NotNull SourceFile sourceFile,
            @NotNull String name
    ) {
        return findNode(
                sourceFile,
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals(name)
        );
    }

    private static @NotNull List<FunctionDeclaration> findFunctions(
            @NotNull SourceFile sourceFile,
            @NotNull String name
    ) {
        var matches = new ArrayList<FunctionDeclaration>();
        collectMatchingNodes(
                sourceFile,
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals(name),
                matches
        );
        return matches;
    }

    private static <T extends Node> @NotNull T findNode(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate
    ) {
        var matches = new ArrayList<T>();
        collectMatchingNodes(root, nodeType, predicate, matches);
        return matches.stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("Node not found: " + nodeType.getSimpleName()));
    }

    private static <T extends Node> void collectMatchingNodes(
            @NotNull Node node,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate,
            @NotNull List<T> matches
    ) {
        Objects.requireNonNull(node, "node must not be null");
        if (nodeType.isInstance(node)) {
            var candidate = nodeType.cast(node);
            if (predicate.test(candidate)) {
                matches.add(candidate);
            }
        }
        for (var child : node.getChildren()) {
            collectMatchingNodes(child, nodeType, predicate, matches);
        }
    }

    private record AnalyzedInput(
            @NotNull FrontendSourceUnit unit,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnostics
    ) {
    }
}
