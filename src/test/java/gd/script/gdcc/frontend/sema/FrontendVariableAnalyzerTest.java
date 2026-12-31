package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.DiagnosticSnapshot;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.scope.BlockScope;
import gd.script.gdcc.frontend.scope.CallableScope;
import gd.script.gdcc.frontend.scope.ClassScope;
import gd.script.gdcc.frontend.sema.analyzer.FrontendScopeAnalyzer;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSemanticAnalyzer;
import gd.script.gdcc.frontend.sema.analyzer.FrontendVariableAnalyzer;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.ScopeValueKind;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdVariantType;
import dev.superice.gdparser.frontend.ast.Block;
import dev.superice.gdparser.frontend.ast.ClassDeclaration;
import dev.superice.gdparser.frontend.ast.ConstructorDeclaration;
import dev.superice.gdparser.frontend.ast.ForStatement;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.IfStatement;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import dev.superice.gdparser.frontend.ast.MatchStatement;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.Parameter;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import dev.superice.gdparser.frontend.ast.ReturnStatement;
import dev.superice.gdparser.frontend.ast.SourceFile;
import dev.superice.gdparser.frontend.ast.Statement;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import dev.superice.gdparser.frontend.ast.WhileStatement;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendVariableAnalyzerTest {
    @Test
    void analyzeSkipsUnpublishedMatchSectionWithoutLosingSiblingInventory() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "inventory_marked_match_section.gd"), """
                func run():
                    match 1:
                        var rejected:
                            pass
                        var kept:
                            var copy = kept
                """, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        var function = assertInstanceOf(FunctionDeclaration.class, unit.ast().statements().getLast());
        var match = assertInstanceOf(MatchStatement.class, function.body().statements().getFirst());
        var rejected = match.sections().getFirst();
        var kept = match.sections().getLast();
        var input = publishedPhaseInput(unit, diagnostics, List.of(rejected));

        new FrontendVariableAnalyzer().analyze(input.analysisData(), diagnostics);

        assertTrue(diagnostics.isEmpty(), () -> "Unexpected diagnostics: " + diagnostics.snapshot());
        assertNull(input.analysisData().scopesByAst().get(rejected));
        assertNull(input.analysisData().scopesByAst().get(rejected.body()));
        var keptScope = assertInstanceOf(BlockScope.class, input.analysisData().scopesByAst().get(kept));
        assertSame(kept.patterns().getFirst(), keptScope.resolveValueHere("kept").declaration());
        assertSame(kept.body().statements().getFirst(), keptScope.resolveValueHere("copy").declaration());
    }

    @Test
    void analyzeDoesNotCaptureSelfFromParserDamagedBranch() throws Exception {
        var source = """
                extends Node
                func run():
                    var callback = func():
                        if %s:
                            return self
                        return null
                """;
        for (var condition : List.of("", "true")) {
            var diagnostics = new DiagnosticManager();
            var unit = new GdScriptParserService().parseUnit(
                    Path.of("tmp", "inventory_capture_from_branch.gd"), source.formatted(condition), diagnostics
            );
            var analysis = new FrontendSemanticAnalyzer().analyze(
                    new FrontendModule("test_module", List.of(unit)), newRegistry(), diagnostics
            );
            var function = assertInstanceOf(FunctionDeclaration.class, unit.ast().statements().getLast());
            var declaration = assertInstanceOf(VariableDeclaration.class, function.body().statements().getFirst());
            var lambda = assertInstanceOf(LambdaExpression.class, declaration.value());
            var branch = assertInstanceOf(IfStatement.class, lambda.body().statements().getFirst());
            var damaged = condition.isEmpty();
            assertEquals(damaged, analysis.skippedSubtreeRoots().containsKey(branch));
            assertEquals(damaged ? List.of("parse.missing_expression.if_condition") : List.of(),
                    diagnostics.snapshot().asList().stream().map(FrontendDiagnostic::category).toList());
            assertEquals(damaged ? List.of() : List.of("self"), analysis.lambdaPlans().get(lambda).capturePlan()
                    .captures().stream().map(LambdaCaptureEntry::name).toList());
        }
    }

    @Test
    void analyzeResolvesDamagedLambdaParameterTypeWithOneActiveError() throws Exception {
        var parseDiagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "inventory_lambda_parameter_type.gd"), """
                func run():
                    var callback = func(damaged: Array[Array[int]], kept: int):
                        return kept
                """, parseDiagnostics);
        var function = assertInstanceOf(FunctionDeclaration.class, unit.ast().statements().getLast());
        var declaration = assertInstanceOf(VariableDeclaration.class, function.body().statements().getFirst());
        var lambda = assertInstanceOf(LambdaExpression.class, declaration.value());
        var damaged = lambda.parameters().getFirst();
        assertNotNull(damaged.type());
        assertEquals(1, unit.parseRecoveries().size());
        assertSame(damaged, unit.parseRecoveries().getFirst().owner());
        assertEquals("parameter.type", unit.parseRecoveries().getFirst().facet());

        for (var diagnostics : List.of(parseDiagnostics, new DiagnosticManager())) {
            var analysis = new FrontendSemanticAnalyzer().analyze(
                    new FrontendModule("test_module", List.of(unit)), newRegistry(), diagnostics
            );
            var scope = assertInstanceOf(CallableScope.class, analysis.scopesByAst().get(lambda));
            assertEquals(GdVariantType.VARIANT, scope.resolveValueHere("damaged").type());
            assertEquals(GdIntType.INT, scope.resolveValueHere("kept").type());
            assertTrue(analysis.lambdaPlans().containsKey(lambda));
            var reports = diagnostics.snapshot().asList();
            assertEquals(1, reports.size(), reports::toString);
            assertEquals(FrontendDiagnosticSeverity.ERROR, reports.getFirst().severity());
            assertEquals(diagnostics == parseDiagnostics ? "parse.syntax.unexpected_token" : "sema.type_resolution",
                    reports.getFirst().category());
        }
    }

    @Test
    void analyzeRejectsAnalysisDataWithoutPublishedModuleSkeletonBoundary() {
        var analyzer = new FrontendVariableAnalyzer();
        var diagnostics = new DiagnosticManager();

        assertThrows(
                IllegalStateException.class,
                () -> analyzer.analyze(FrontendAnalysisData.bootstrap(), diagnostics)
        );
    }

    @Test
    void analyzeRejectsAnalysisDataWithoutPublishedPreVariableDiagnosticsBoundary() {
        var analyzer = new FrontendVariableAnalyzer();
        var analysisData = FrontendAnalysisData.bootstrap();
        var diagnostics = new DiagnosticManager();
        analysisData.updateModuleSkeleton(new FrontendModuleSkeleton("test_module", List.of(), Map.of(), diagnostics.snapshot()));

        assertThrows(IllegalStateException.class, () -> analyzer.analyze(analysisData, diagnostics));
    }

    @Test
    void analyzeRejectsAcceptedSourcesBeforeScopePhasePublishesTopLevelScopes() throws Exception {
        var parserService = new GdScriptParserService();
        var diagnostics = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", "missing_scope_boundary.gd"), """
                class_name MissingScopeBoundary
                extends Node

                func ping(value):
                    pass
                """, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());

        var analysisData = FrontendAnalysisData.bootstrap();
        var moduleSkeleton = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                newRegistry(),
                diagnostics,
                analysisData
        );
        analysisData.updateModuleSkeleton(moduleSkeleton);
        analysisData.updateDiagnostics(diagnostics.snapshot());

        var error = assertThrows(
                IllegalStateException.class,
                () -> new FrontendVariableAnalyzer().analyze(analysisData, diagnostics)
        );
        assertTrue(error.getMessage().contains("Scope graph has not been published"));
        assertTrue(error.getMessage().contains(unit.path().toString()));
    }

    @Test
    void analyzeBindsParametersAndSupportedLocalsAcrossSupportedBlocks() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_supported_locals.gd", """
                class_name VariablePhaseBoundary
                extends Node

                func ping(value: int, alias):
                    var local := value
                    if value > 0:
                        var positive: int = value
                    elif value == 0:
                        var zero := value
                    else:
                        var negative := alias
                    while value > 1:
                        var loop_local := value
                        break
                    return alias

                func _init(seed: int, mirror):
                    var ctor_local := seed
                    pass
                """);
        var analysisData = phaseInput.analysisData();
        var sourceFile = phaseInput.unit().ast();
        var scopesByAst = analysisData.scopesByAst();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var constructor = findStatement(sourceFile.statements(), ConstructorDeclaration.class, _ -> true);
        var pingScope = assertInstanceOf(CallableScope.class, scopesByAst.get(pingFunction));
        var pingBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(pingFunction.body()));
        var constructorScope = assertInstanceOf(CallableScope.class, scopesByAst.get(constructor));
        var constructorBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(constructor.body()));
        var localDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("local")
        );
        var ifStatement = findStatement(pingFunction.body().statements(), IfStatement.class, _ -> true);
        var positiveDeclaration = findStatement(
                ifStatement.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("positive")
        );
        var zeroDeclaration = findStatement(
                ifStatement.elifClauses().getFirst().body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("zero")
        );
        var negativeDeclaration = findStatement(
                assertInstanceOf(Block.class, ifStatement.elseBody()).statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("negative")
        );
        var whileStatement = findStatement(pingFunction.body().statements(), WhileStatement.class, _ -> true);
        var loopLocalDeclaration = findStatement(
                whileStatement.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("loop_local")
        );
        var ctorLocalDeclaration = findStatement(
                constructor.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("ctor_local")
        );

        new FrontendVariableAnalyzer().analyze(analysisData, phaseInput.diagnostics());

        var valueBinding = pingScope.resolveValue("value");
        assertNotNull(valueBinding);
        assertEquals(GdIntType.INT, valueBinding.type());
        assertEquals(ScopeValueKind.PARAMETER, valueBinding.kind());
        assertSame(pingFunction.parameters().getFirst(), valueBinding.declaration());

        var aliasBinding = pingScope.resolveValue("alias");
        assertNotNull(aliasBinding);
        assertEquals(GdVariantType.VARIANT, aliasBinding.type());
        assertEquals(ScopeValueKind.PARAMETER, aliasBinding.kind());
        assertSame(pingFunction.parameters().getLast(), aliasBinding.declaration());

        var localBinding = pingBodyScope.resolveValue("local");
        assertNotNull(localBinding);
        assertEquals(GdVariantType.VARIANT, localBinding.type());
        assertEquals(ScopeValueKind.LOCAL, localBinding.kind());
        assertSame(localDeclaration, localBinding.declaration());

        var ifBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(ifStatement.body()));
        var positiveBinding = ifBodyScope.resolveValue("positive");
        assertNotNull(positiveBinding);
        assertEquals(GdIntType.INT, positiveBinding.type());
        assertSame(positiveDeclaration, positiveBinding.declaration());

        var elifBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(ifStatement.elifClauses().getFirst().body()));
        var zeroBinding = elifBodyScope.resolveValue("zero");
        assertNotNull(zeroBinding);
        assertEquals(GdVariantType.VARIANT, zeroBinding.type());
        assertSame(zeroDeclaration, zeroBinding.declaration());

        var elseBody = assertInstanceOf(Block.class, ifStatement.elseBody());
        var elseBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(elseBody));
        var negativeBinding = elseBodyScope.resolveValue("negative");
        assertNotNull(negativeBinding);
        assertEquals(GdVariantType.VARIANT, negativeBinding.type());
        assertSame(negativeDeclaration, negativeBinding.declaration());

        var whileBodyScope = assertInstanceOf(BlockScope.class, scopesByAst.get(whileStatement.body()));
        var loopLocalBinding = whileBodyScope.resolveValue("loop_local");
        assertNotNull(loopLocalBinding);
        assertEquals(GdVariantType.VARIANT, loopLocalBinding.type());
        assertSame(loopLocalDeclaration, loopLocalBinding.declaration());

        var seedBinding = constructorScope.resolveValue("seed");
        assertNotNull(seedBinding);
        assertEquals(GdIntType.INT, seedBinding.type());
        assertEquals(ScopeValueKind.PARAMETER, seedBinding.kind());

        var mirrorBinding = constructorScope.resolveValue("mirror");
        assertNotNull(mirrorBinding);
        assertEquals(GdVariantType.VARIANT, mirrorBinding.type());
        assertEquals(ScopeValueKind.PARAMETER, mirrorBinding.kind());

        var ctorLocalBinding = constructorBodyScope.resolveValue("ctor_local");
        assertNotNull(ctorLocalBinding);
        assertEquals(GdVariantType.VARIANT, ctorLocalBinding.type());
        assertEquals(ScopeValueKind.LOCAL, ctorLocalBinding.kind());
        assertSame(ctorLocalDeclaration, ctorLocalBinding.declaration());

        assertSame(scopesByAst, analysisData.scopesByAst());
        assertSame(pingScope, analysisData.scopesByAst().get(pingFunction));
        assertSame(pingBodyScope, analysisData.scopesByAst().get(pingFunction.body()));
        assertSame(pingBodyScope, analysisData.scopesByAst().get(localDeclaration));
        assertTrue(analysisData.symbolBindings().isEmpty());
        assertTrue(analysisData.expressionTypes().isEmpty());
        assertTrue(analysisData.resolvedMembers().isEmpty());
        assertTrue(analysisData.resolvedCalls().isEmpty());
        assertTrue(phaseInput.diagnostics().isEmpty());
        assertEquals(phaseInput.diagnostics().snapshot(), analysisData.diagnostics());
    }

    @Test
    void analyzeAcceptsSourceFunctionDefaultValuesAndStillBindsParameters() throws Exception {
        var phaseInput = publishedPhaseInput("phase3_parameter_default.gd", """
                class_name ParameterDefaultWarning
                extends Node
                
                func ping(value, alias = value):
                    pass
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Source-function parameter defaults are no longer fail-closed at inventory time: the
        // parameter-default metadata owner analyzes the default expression during the suite
        // phase, so this analyzer only registers the parameter bindings.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        var valueBinding = pingScope.resolveValue("value");
        assertNotNull(valueBinding);
        assertEquals(GdVariantType.VARIANT, valueBinding.type());
        var aliasBinding = pingScope.resolveValue("alias");
        assertNotNull(aliasBinding);
        assertEquals(GdVariantType.VARIANT, aliasBinding.type());
    }

    @Test
    void analyzeKeepsLambdaParameterDefaultValuesFailClosed() throws Exception {
        var phaseInput = publishedPhaseInput("phase3_lambda_parameter_default.gd", """
                class_name LambdaParameterDefaultFailClosed
                extends Node
                
                func ping():
                    var cb = func(item = 1):
                        pass
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Lambda parameter defaults stay fail-closed: exactly one diagnostic anchored at the
        // default expression, and the lambda parameter itself is still registered.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        assertEquals(1, newDiagnostics.size());
        var error = newDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.unsupported_parameter_default_value", error.category());
        assertTrue(error.message().contains("not supported"));
        assertEquals(FrontendDiagnostic.sourcePathText(phaseInput.unit().path()), error.sourcePath());
        assertEquals(
                FrontendRange.fromAstRange(cbLambda.parameters().getFirst().defaultValue().range()),
                error.range()
        );

        var itemBinding = lambdaScope.resolveValue("item");
        assertNotNull(itemBinding);
        assertEquals(GdVariantType.VARIANT, itemBinding.type());
    }

    @Test
    void analyzeBindsLambdaParametersLocalsAndCapturesOuterValues() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_inventory.gd", """
                class_name LambdaVariableBound
                extends Node
                
                func ping(seed: int):
                    var builder := func(item: int):
                        var lambda_local := item
                        return lambda_local + seed
                    return seed
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var builderDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("builder")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var builderLambda = assertInstanceOf(LambdaExpression.class, builderDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(builderLambda));
        var lambdaBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(builderLambda.body()));
        var lambdaLocalDeclaration = findStatement(
                builderLambda.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("lambda_local")
        );
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Lambda inventory is fully bound, so no boundary diagnostic may fire.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        var itemBinding = lambdaScope.resolveValue("item");
        assertNotNull(itemBinding);
        assertEquals(ScopeValueKind.PARAMETER, itemBinding.kind());
        assertEquals(GdIntType.INT, itemBinding.type());
        assertSame(builderLambda.parameters().getFirst(), itemBinding.declaration());

        var lambdaLocalBinding = lambdaBodyScope.resolveValue("lambda_local");
        assertNotNull(lambdaLocalBinding);
        assertEquals(ScopeValueKind.LOCAL, lambdaLocalBinding.kind());
        assertSame(lambdaLocalDeclaration, lambdaLocalBinding.declaration());

        // Inventory registers the capture name with a Variant placeholder type; the declaration-site
        // type replaces the placeholder during nested suite resolution in a later phase.
        var seedCapture = lambdaScope.resolveValueHere("seed");
        assertNotNull(seedCapture);
        assertEquals(ScopeValueKind.CAPTURE, seedCapture.kind());
        assertEquals(GdVariantType.VARIANT, seedCapture.type());
        assertSame(pingFunction.parameters().getFirst(), seedCapture.declaration());

        assertNotNull(pingBodyScope.resolveValue("builder"));
        // Placeholder captures live only on the scope; inventory must not publish a plan.
        assertTrue(phaseInput.analysisData().lambdaPlans().isEmpty());
    }

    @Test
    void analyzeBindsForAndMatchInventoryAlongsideBlockLocalConst() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_deferred_boundaries.gd", """
                class_name DeferredBoundaries
                extends Node
                
                func ping(value: int):
                    var plain_local := value
                    for item: int in [value, value + 1]:
                        var from_for := item
                    match value:
                        var bound when bound > 0:
                            var from_match := bound
                        0:
                            pass
                    const answer = 42
                    return plain_local
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var plainLocal = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("plain_local")
        );
        var forStatement = findStatement(pingFunction.body().statements(), ForStatement.class, _ -> true);
        var forBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(forStatement.body()));
        var fromFor = findStatement(
                forStatement.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("from_for")
        );
        var matchStatement = findStatement(pingFunction.body().statements(), MatchStatement.class, _ -> true);
        var firstSectionScope = assertInstanceOf(
                BlockScope.class,
                phaseInput.analysisData().scopesByAst().get(matchStatement.sections().getFirst())
        );
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var answerConst = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("answer")
        );

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);

        // The const binds silently as a read-only CONSTANT slot; evaluation stays with the
        // CONST_RESOLUTION owner, not the inventory pass.
        assertEquals(0, newDiagnostics.size(), () -> "Unexpected diagnostics: " + newDiagnostics);
        var plainLocalBinding = pingBodyScope.resolveValueHere("plain_local");
        assertNotNull(plainLocalBinding);
        assertEquals(GdVariantType.VARIANT, plainLocalBinding.type());
        assertEquals(ScopeValueKind.LOCAL, plainLocalBinding.kind());
        assertSame(plainLocal, plainLocalBinding.declaration());
        var iteratorBinding = forBodyScope.resolveValueHere("item");
        assertNotNull(iteratorBinding);
        assertEquals(GdIntType.INT, iteratorBinding.type());
        assertSame(forStatement, iteratorBinding.declaration());
        var fromForBinding = forBodyScope.resolveValueHere("from_for");
        assertNotNull(fromForBinding);
        assertEquals(GdVariantType.VARIANT, fromForBinding.type());
        assertSame(fromFor, fromForBinding.declaration());
        var boundBinding = firstSectionScope.resolveValueHere("bound");
        assertNotNull(boundBinding);
        assertEquals(GdVariantType.VARIANT, boundBinding.type());
        assertEquals(ScopeValueKind.LOCAL, boundBinding.kind());
        var fromMatch = findStatement(
                matchStatement.sections().getFirst().body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("from_match")
        );
        var fromMatchBinding = firstSectionScope.resolveValueHere("from_match");
        assertNotNull(fromMatchBinding);
        assertEquals(GdVariantType.VARIANT, fromMatchBinding.type());
        assertSame(fromMatch, fromMatchBinding.declaration());
        var answerBinding = pingBodyScope.resolveValueHere("answer");
        assertNotNull(answerBinding);
        assertEquals(ScopeValueKind.CONSTANT, answerBinding.kind());
        assertEquals(GdVariantType.VARIANT, answerBinding.type());
        assertSame(answerConst, answerBinding.declaration());
        assertTrue(answerBinding.constant());
        assertFalse(answerBinding.writable());
    }

    @Test
    void analyzeBindsLambdaInsideReturnExpression() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_return_expression.gd", """
                class_name LambdaReturnExpression
                extends Node
                
                func ping(seed: int):
                    return func():
                        return seed
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var returnStatement = assertInstanceOf(ReturnStatement.class, pingFunction.body().statements().getFirst());
        var returnedLambda = assertInstanceOf(LambdaExpression.class, returnStatement.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(returnedLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Lambdas nested in arbitrary expressions are reached through the boundary reporter and
        // must be bound exactly like statement-initializers, without any boundary diagnostic.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        var seedCapture = lambdaScope.resolveValueHere("seed");
        assertNotNull(seedCapture);
        assertEquals(ScopeValueKind.CAPTURE, seedCapture.kind());
        assertSame(pingFunction.parameters().getFirst(), seedCapture.declaration());
    }

    @Test
    void analyzeTransfersNestedLambdaCapturesThroughIntermediateLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_nested_capture.gd", """
                class_name NestedLambdaCapture
                extends Node
                
                func ping(seed: int):
                    var outer := func():
                        var mid := func():
                            return seed
                        return mid
                    return outer
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var outerDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("outer")
        );
        var outerLambda = assertInstanceOf(LambdaExpression.class, outerDeclaration.value());
        var midDeclaration = findStatement(
                outerLambda.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("mid")
        );
        var midLambda = assertInstanceOf(LambdaExpression.class, midDeclaration.value());
        var outerLambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(outerLambda));
        var midLambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(midLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        // The innermost lambda captures the outer parameter directly.
        var midCapture = midLambdaScope.resolveValueHere("seed");
        assertNotNull(midCapture);
        assertEquals(ScopeValueKind.CAPTURE, midCapture.kind());
        assertSame(pingFunction.parameters().getFirst(), midCapture.declaration());

        // The intermediate lambda must re-export the same capture (nested transfer,
        // rule 9): same name, same source declaration identity.
        var outerCapture = outerLambdaScope.resolveValueHere("seed");
        assertNotNull(outerCapture);
        assertEquals(ScopeValueKind.CAPTURE, outerCapture.kind());
        assertEquals(GdVariantType.VARIANT, outerCapture.type());
        assertSame(pingFunction.parameters().getFirst(), outerCapture.declaration());
    }

    private static Stream<Arguments> lambdaNameConflicts() {
        var enclosing = Map.of(
                "parameter", "func probe(seed: int):\n%s",
                "outer local", "func probe():\n    var seed := 1\n%s",
                "outer constant", "func probe():\n    const seed = 1\n%s",
                "outer loop iterator", "func probe():\n    for seed in [1]:\n%s",
                "outer pattern binding", "func probe():\n    match 1:\n        var seed:\n%s"
        );
        var inner = Map.of(
                "Local variable", "var seed := 2\nprint(seed)",
                "Local constant", "const seed = 2\nprint(seed)",
                "Loop iterator", "for seed in [2]:\n    print(seed)",
                "Pattern binding", "match 2:\n    var seed:\n        print(seed)"
        );
        var cases = Stream.<Arguments>builder();
        enclosing.forEach((outerKind, function) -> {
            var depth = switch (outerKind) {
                case "outer loop iterator" -> 8;
                case "outer pattern binding" -> 12;
                default -> 4;
            };
            inner.forEach((innerKind, declaration) -> {
                for (var body : List.of(declaration, "if true:\n" + declaration.indent(4))) {
                    var lambda = "var cb := func():\n" + body.indent(4);
                    cases.add(Arguments.of(outerKind, innerKind, function.formatted(lambda.indent(depth))));
                }
            });
        });
        return cases.build();
    }

    @ParameterizedTest
    @MethodSource("lambdaNameConflicts")
    void rejectsLambdaLocalWithVisibleOuterName(String outerKind, String innerKind, String source) throws Exception {
        var error = requireLambdaNameConflict(analyzeLambdaNames(source));
        assertTrue(error.message().contains(innerKind + " 'seed'"), error::message);
        assertTrue(error.message().contains("shadows " + outerKind + " 'seed'"), error::message);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "func probe(seed: int):\n    var outer := func():\n        var mid := func():\n            var inner := func(): var seed = 2",
            "func probe():\n    var seed = 1\n    var outer := func():\n        var inner := func(): var seed = 2",
            "func probe():\n    var outer := func(seed: int):\n        var inner := func(): var seed = 2",
            "func probe():\n    var outer := func():\n        var seed = 1\n        var inner := func(): var seed = 2",
            "func probe(seed: int):\n    var cb := func(seed: int): var seed = 2",
            "func probe(seed: int):\n    var cb := func():\n        var seed: String = \"ok\"\n        print(seed.length())",
            "func probe(seed: int):\n    var cb := func():\n        match [1]:\n            [var seed]:\n                print(seed)",
            "func probe(seed: int):\n    seed += 1\n    var cb := func():\n        if true:\n            var seed = 2\n        return seed"
    })
    void rejectsNestedLambdaConflictsWithoutFollowUpErrors(String source) throws Exception {
        requireLambdaNameConflict(analyzeLambdaNames(source));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "func probe(seed: int):\n    return func():\n        var cb := func(): return seed\n        var seed := 1\n        return cb",
            "func probe(seed: int):\n    return func():\n        var cb := func(): return seed\n        const seed = 1\n        return cb",
            "func probe():\n    var seed := 2\n    return func():\n        var cb := func(): return seed\n        var seed := 1",
            "func probe():\n    return func(seed: int):\n        var cb := func(): return seed\n        var seed := 1",
            "func probe(seed: int):\n    return func():\n        var seed := func(): return seed\n        return seed",
            "func probe(seed: int):\n    return func():\n        if true:\n            var cb := func(): return seed\n            var seed := 1",
            "func probe(seed: int):\n    return func():\n        var cb := func():\n            return func(): return seed\n        var seed := 1",
            "func probe():\n    return func(seed: int):\n        var cb := func():\n            return func(): return seed\n        var seed := 1",
            "func probe(seed: int):\n    return func(seed: int):\n        var cb := func(): return seed\n        var seed := 1",
            "func probe():\n    for seed in [2]:\n        var mid := func():\n            var cb := func(): return seed\n            var seed := 1",
            "func probe():\n    match 2:\n        var seed:\n            var mid := func():\n                var cb := func(): return seed\n                var seed := 1"
    })
    void rejectsLaterLambdaDeclarationWithoutLosingEarlierCapture(String source) throws Exception {
        var analysis = analyzeLambdaNames(source);
        requireLambdaNameConflict(analysis);
        var function = assertInstanceOf(FunctionDeclaration.class, analysis.sourceUnits().getFirst().ast().statements().getLast());
        var first = function.body().statements().getFirst();
        Node expected = switch (first) {
            case VariableDeclaration local -> local;
            case ForStatement loop -> loop;
            case MatchStatement match -> match.sections().getFirst().patterns().getFirst();
            case ReturnStatement ret -> {
                var outer = assertInstanceOf(LambdaExpression.class, ret.value());
                yield outer.parameters().isEmpty() ? function.parameters().getFirst() : outer.parameters().getFirst();
            }
            default -> throw new AssertionError(first);
        };
        var captures = analysis.lambdaPlans().values().stream().flatMap(plan -> plan.captures().stream())
                .filter(capture -> capture.name().equals("seed")).toList();
        assertFalse(captures.isEmpty());
        for (var capture : captures) {
            assertSame(expected, capture.sourceDeclaration());
        }
    }

    @Test
    void capturesEitherSideOfRejectedDeclarationKeepDistinctSources() throws Exception {
        var analysis = analyzeLambdaNames("""
                func probe(seed: int):
                    var outer := func():
                        var before := func(): return seed
                        var seed: String = "ok"
                        var after := func(): return seed.length()
                        return [before, after]
                """);
        requireLambdaNameConflict(analysis);
        var function = assertInstanceOf(FunctionDeclaration.class, analysis.sourceUnits().getFirst().ast().statements().getLast());
        var outer = requireLambdaInitializer(function.body().statements().getFirst());
        var statements = outer.body().statements();
        var before = requireLambdaInitializer(statements.getFirst());
        var seed = assertInstanceOf(VariableDeclaration.class, statements.get(1));
        var after = requireLambdaInitializer(statements.get(2));
        var parameter = function.parameters().getFirst();
        assertSame(parameter, requireCaptures(analysis, outer).getFirst().sourceDeclaration());
        var early = requireCaptures(analysis, before).getFirst();
        assertEquals(ScopeValueKind.CAPTURE, early.sourceKind());
        assertSame(parameter, early.sourceDeclaration());
        var late = requireCaptures(analysis, after).getFirst();
        assertEquals(ScopeValueKind.LOCAL, late.sourceKind());
        assertSame(seed, late.sourceDeclaration());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void childBlockCaptureDoesNotForceOuterLambdaToCaptureParameter(boolean readsParameter) throws Exception {
        var analysis = analyzeLambdaNames("""
                func probe(seed: int):
                    var outer := func():
                        if true:
                            var seed: String = "ok"
                            var inner := func(): return seed
                """ + (readsParameter ? "        return seed" : ""));
        requireLambdaNameConflict(analysis);
        var function = assertInstanceOf(FunctionDeclaration.class, analysis.sourceUnits().getFirst().ast().statements().getLast());
        var outer = requireLambdaInitializer(function.body().statements().getFirst());
        var branch = assertInstanceOf(IfStatement.class, outer.body().statements().getFirst());
        var local = assertInstanceOf(VariableDeclaration.class, branch.body().statements().getFirst());
        var inner = requireLambdaInitializer(branch.body().statements().getLast());
        var outerCaptures = requireCaptures(analysis, outer);
        assertEquals(readsParameter ? 1 : 0, outerCaptures.size());
        if (readsParameter) {
            assertSame(function.parameters().getFirst(), outerCaptures.getFirst().sourceDeclaration());
        }
        var innerCaptures = requireCaptures(analysis, inner);
        assertEquals(1, innerCaptures.size());
        assertEquals(ScopeValueKind.LOCAL, innerCaptures.getFirst().sourceKind());
        assertSame(local, innerCaptures.getFirst().sourceDeclaration());
    }

    private static @NotNull LambdaExpression requireLambdaInitializer(@NotNull Statement statement) {
        var declaration = assertInstanceOf(VariableDeclaration.class, statement);
        return assertInstanceOf(LambdaExpression.class, declaration.value());
    }

    private static @NotNull List<LambdaCaptureEntry> requireCaptures(
            @NotNull FrontendAnalysisData analysis,
            @NotNull LambdaExpression lambda
    ) {
        var plan = analysis.lambdaPlans().get(lambda);
        assertNotNull(plan);
        return plan.captures();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "func probe(seed: int):\n    var cb := func(seed: int): return seed",
            "func probe():\n    var seed = 1\n    var cb := func(seed: int): return seed",
            "func probe():\n    const seed = 1\n    var cb := func(seed: int): return seed",
            "func probe():\n    for seed in [1]:\n        var cb := func(seed: int): return seed",
            "func probe():\n    match 1:\n        var seed:\n            var cb := func(seed: int): return seed",
            "func probe():\n    var seed := func(): var seed = 1",
            "func probe():\n    var cb := func(): var seed = 1\n    var seed = 2",
            "func probe():\n    var cb := func(): var seed = 1\n    const seed = 2",
            "func probe():\n    if true:\n        var seed = 1\n    var cb := func(): var seed = 2",
            "func probe():\n    var first := func(): var seed = 1\n    var second := func(): var seed = 2",
            "func probe():\n    var outer := func():\n        var inner := func(): var seed = 1\n        var seed = 2",
            "func probe():\n    for seed in [func(): var seed = 1]:\n        print(seed)",
            "var seed: int = 1\nfunc probe():\n    var cb := func(): var seed = 2",
            "const seed = 1\nfunc probe():\n    var cb := func(): var seed = 2",
            "signal seed\nfunc probe():\n    var cb := func(): var seed = 2",
            "func seed(): pass\nfunc probe():\n    var cb := func(): var seed = 2",
            "func probe():\n    var cb := func(): var abs = 2",
            "func probe():\n    var cb := func(): var PI = 2"
    })
    void acceptsNamesOutsideLambdaLocalConflictDomain(String source) throws Exception {
        var diagnostics = analyzeLambdaNames(source).diagnostics();
        assertTrue(diagnostics.isEmpty(), diagnostics::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "func probe(seed: int, cb: Callable = func(): var seed = 1): pass",
            "func probe(cb: Callable = func(): var seed = 1, seed: int = 2): pass",
            "var seed: int = 2\nvar cb: Callable = func(): var seed = 1"
    })
    void keepsUnsupportedLambdaInitializersOutsideLocalBinding(String source) throws Exception {
        var diagnostics = analyzeLambdaNames(source).diagnostics();
        assertTrue(diagnostics.asList().stream().anyMatch(d -> d.category().equals("sema.unsupported_binding_subtree")),
                diagnostics::toString);
        assertFalse(diagnostics.asList().stream().anyMatch(d -> d.category().equals("sema.variable_binding")),
                diagnostics::toString);
    }

    @Test
    void keepsRejectedMatchBindingLocalToItsLambdaSection() throws Exception {
        var input = publishedPhaseInput("lambda_match_recovery.gd", """
                class_name LambdaMatchRecovery
                extends RefCounted

                func probe(seed: int):
                    var cb := func():
                        match 1:
                            var seed when seed > 0:
                                print(seed)
                """);
        var function = assertInstanceOf(FunctionDeclaration.class, input.unit().ast().statements().getLast());
        var local = assertInstanceOf(VariableDeclaration.class, function.body().statements().getFirst());
        var lambda = assertInstanceOf(LambdaExpression.class, local.value());
        var match = assertInstanceOf(MatchStatement.class, lambda.body().statements().getFirst());
        var section = match.sections().getFirst();
        var scopes = input.analysisData().scopesByAst();

        new FrontendVariableAnalyzer().analyze(input.analysisData(), input.diagnostics());

        var diagnostics = input.diagnostics().snapshot();
        assertEquals(1, diagnostics.size(), diagnostics::toString);
        assertEquals("sema.variable_binding", diagnostics.getFirst().category());
        var sectionScope = assertInstanceOf(BlockScope.class, scopes.get(section));
        assertNotNull(sectionScope);
        var bind = sectionScope.resolveValueHere("seed");
        assertNotNull(bind);
        assertSame(section.patterns().getFirst(), bind.declaration());
        var lambdaScope = assertInstanceOf(CallableScope.class, scopes.get(lambda));
        assertNotNull(lambdaScope);
        assertNull(lambdaScope.resolveValueHere("seed"));
    }

    private static @NotNull FrontendDiagnostic requireLambdaNameConflict(@NotNull FrontendAnalysisData analysis) {
        var diagnostics = analysis.diagnostics();
        assertEquals(1, diagnostics.size(), diagnostics::toString);
        var error = diagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category(), error::message);
        assertTrue(error.message().contains("'seed'"), error::message);
        assertNotNull(error.range());
        return error;
    }

    private static @NotNull FrontendAnalysisData analyzeLambdaNames(@NotNull String source) throws Exception {
        var unit = parseHealthySourceUnit("lambda_names.gd", "class_name LambdaNames\nextends RefCounted\n" + source + "\n");
        return new FrontendSemanticAnalyzer().analyzeForCompile(
                FrontendModule.singleUnit("test", unit), newRegistry(), new DiagnosticManager());
    }

    @Test
    void rejectsLambdaLocalShadowingOuterLocalAndKeepsRecoveryBinding() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_local_shadow.gd", """
                class_name LambdaLocalShadow
                extends Node
                
                func ping():
                    var x = 1
                    var cb := func():
                        var x = 2
                        return x
                    return x
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var outerXDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("x")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var innerXDeclaration = findStatement(
                cbLambda.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("x")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var lambdaBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda.body()));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var errors = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        assertEquals(1, errors.size(), errors::toString);
        assertEquals("sema.variable_binding", errors.getFirst().category());
        assertEquals(FrontendRange.fromAstRange(innerXDeclaration.range()), errors.getFirst().range());
        assertTrue(errors.getFirst().message().contains(formatRange(outerXDeclaration)));
        assertNull(lambdaScope.resolveValueHere("x"));
        var innerXBinding = lambdaBodyScope.resolveValueHere("x");
        assertNotNull(innerXBinding);
        assertEquals(ScopeValueKind.LOCAL, innerXBinding.kind());
        assertSame(innerXDeclaration, innerXBinding.declaration());
        var outerXBinding = pingBodyScope.resolveValueHere("x");
        assertNotNull(outerXBinding);
        assertSame(outerXDeclaration, outerXBinding.declaration());
    }

    @Test
    void stopsCaptureTransferAtIntermediateLambdaParameter() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_transfer_shadow.gd", """
                class_name LambdaTransferShadow
                extends Node
                
                func ping(seed: int):
                    var outer := func(seed: int):
                        var mid := func():
                            return seed
                        return mid
                    return outer
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var outerDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("outer")
        );
        var outerLambda = assertInstanceOf(LambdaExpression.class, outerDeclaration.value());
        var middleSeedDeclaration = outerLambda.parameters().getFirst();
        var midDeclaration = findStatement(
                outerLambda.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("mid")
        );
        var midLambda = assertInstanceOf(LambdaExpression.class, midDeclaration.value());
        var outerLambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(outerLambda));
        var midLambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(midLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        var midCapture = midLambdaScope.resolveValueHere("seed");
        assertNotNull(midCapture);
        assertEquals(ScopeValueKind.CAPTURE, midCapture.kind());
        assertSame(middleSeedDeclaration, midCapture.declaration());

        assertNotNull(outerLambdaScope);
        var ownSeed = outerLambdaScope.resolveValueHere("seed");
        assertNotNull(ownSeed);
        assertEquals(ScopeValueKind.PARAMETER, ownSeed.kind());
        assertSame(middleSeedDeclaration, ownSeed.declaration());
    }

    @Test
    void analyzeBindsMatchInsideLambdaBodyWhileBlockLocalConstBinds() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_deferred_boundaries.gd", """
                class_name LambdaDeferredBoundaries
                extends Node
                
                func ping(seed: int):
                    var cb := func(item: int):
                        match item:
                            1:
                                pass
                        const k = seed
                        return item
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var matchStatement = findStatement(cbLambda.body().statements(), MatchStatement.class, _ -> true);
        var constDeclaration = findStatement(
                cbLambda.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("k")
        );
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var lambdaBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda.body()));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Match inventory is published inside lambda bodies; the block-local `const` binds as a
        // read-only CONSTANT slot without an inventory diagnostic.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        assertEquals(0, newDiagnostics.size(), () -> "Unexpected diagnostics: " + newDiagnostics);
        var matchSectionScope = assertInstanceOf(
                BlockScope.class,
                phaseInput.analysisData().scopesByAst().get(matchStatement.sections().getFirst())
        );
        assertNotNull(matchSectionScope);

        // Supported lambda inventory is still bound around the deferred fragments.
        var itemBinding = lambdaScope.resolveValue("item");
        assertNotNull(itemBinding);
        assertEquals(ScopeValueKind.PARAMETER, itemBinding.kind());

        // A const initializer may only name frozen constants, never captures — `seed` inside the
        // initializer must not leak into the capture surface, while `k` binds as the lambda
        // body's own CONSTANT slot.
        assertNull(lambdaScope.resolveValueHere("seed"));
        assertNull(lambdaScope.resolveValueHere("k"));
        var constBinding = lambdaBodyScope.resolveValueHere("k");
        assertNotNull(constBinding);
        assertEquals(ScopeValueKind.CONSTANT, constBinding.kind());
        assertSame(constDeclaration, constBinding.declaration());
        assertTrue(constBinding.constant());
        assertFalse(constBinding.writable());
    }

    @Test
    void analyzeLeavesPropertyInitializerLambdaUnbound() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_property_initializer_lambda.gd", """
                class_name PropertyInitializerLambda
                extends Node
                
                var cb = func(item):
                    return item
                
                func ping(seed: int):
                    return seed
                """);
        var propertyDeclaration = findStatement(
                phaseInput.unit().ast().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var propertyLambda = assertInstanceOf(LambdaExpression.class, propertyDeclaration.value());
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // The variable analyzer only inventories supported callable bodies. A property-initializer
        // lambda is outside that reach: no inventory diagnostic (the property-initializer boundary
        // diagnostic belongs to the binding/chain phases) and no binding may appear on its scope.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        var lambdaScope = assertInstanceOf(
                CallableScope.class,
                phaseInput.analysisData().scopesByAst().get(propertyLambda)
        );
        assertNull(lambdaScope.resolveValueHere("item"));
        assertTrue(phaseInput.analysisData().lambdaPlans().isEmpty());
    }

    @Test
    void analyzeCapturesSelfForExplicitSelfUseInsideLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_self_capture.gd", """
                class_name LambdaSelfCapture
                extends Node
                
                var hp: int = 0
                
                func ping():
                    var cb := func():
                        return self.hp
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        // An explicit `self` use captures the enclosing instance under the name `self`,
        // sourced at the enclosing callable. The scope binding keeps the inventory Variant
        // placeholder like every capture; the enclosing class object type is filled with all
        // declaration-site capture types during nested suite resolution.
        var selfCapture = lambdaScope.resolveValueHere("self");
        assertNotNull(selfCapture);
        assertEquals(ScopeValueKind.CAPTURE, selfCapture.kind());
        assertEquals(GdVariantType.VARIANT, selfCapture.type());
        assertSame(pingFunction, selfCapture.declaration());
        assertTrue(phaseInput.analysisData().lambdaPlans().isEmpty());
    }

    @Test
    void analyzeCapturesSelfForImplicitInstanceMemberUseInsideLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_implicit_self.gd", """
                class_name LambdaImplicitSelf
                extends Node
                
                var hp: int = 0
                
                func ping():
                    var cb := func():
                        return hp
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        // A bare instance-property read needs the instance receiver: `hp` itself is not
        // capturable (class member), so the lambda captures `self` instead.
        assertNull(lambdaScope.resolveValueHere("hp"));
        var selfCapture = lambdaScope.resolveValueHere("self");
        assertNotNull(selfCapture);
        assertEquals(ScopeValueKind.CAPTURE, selfCapture.kind());
        assertSame(pingFunction, selfCapture.declaration());
    }

    @Test
    void analyzeDoesNotCaptureSelfInsideStaticFunction() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_static_self.gd", """
                class_name LambdaStaticSelf
                extends Node
                
                var hp: int = 0
                
                static func ping():
                    var cb := func():
                        return self.hp
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // A static enclosing callable never synthesizes a `self` capture; the restriction
        // diagnostic for the illegal `self` use stays with the body-typing phases.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        assertNull(lambdaScope.resolveValueHere("self"));
    }

    @Test
    void analyzeCapturesSelfForGetNodeExpressionInsideLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_get_node_capture.gd", """
                class_name LambdaGetNodeCapture
                extends Node
                
                func ping():
                    var cb := func():
                        return $Camera3D
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());

        // Get-node desugars to `self.get_node(path)`, so it captures the enclosing instance
        // under the name `self` exactly like an explicit `self` expression.
        var selfCapture = lambdaScope.resolveValueHere("self");
        assertNotNull(selfCapture);
        assertEquals(ScopeValueKind.CAPTURE, selfCapture.kind());
        assertEquals(GdVariantType.VARIANT, selfCapture.type());
        assertSame(pingFunction, selfCapture.declaration());
        assertTrue(phaseInput.analysisData().lambdaPlans().isEmpty());
    }

    @Test
    void analyzeDoesNotCaptureSelfForGetNodeInsideStaticFunctionLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_get_node_static.gd", """
                class_name LambdaGetNodeStatic
                extends Node
                
                static func ping():
                    var cb := func():
                        return $Camera3D
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // A static enclosing callable never synthesizes a `self` capture even for get-node; the
        // source diagnostic stays with the body-typing phases (same split as explicit `self`).
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        assertNull(lambdaScope.resolveValueHere("self"));
    }

    @Test
    void analyzeDoesNotCaptureSelfForUtilityFunctionCallInsideLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_utility_call.gd", """
                class_name LambdaUtilityCall
                extends Node
                
                func ping():
                    var cb := func():
                        print("hi")
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Global utility functions resolve without a receiver; they must not synthesize `self`.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        assertNull(lambdaScope.resolveValueHere("self"));
        assertNull(lambdaScope.resolveValueHere("print"));
    }

    @Test
    void analyzeDoesNotCaptureSelfForStaticMembersInsideLambda() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_lambda_static_members.gd", """
                class_name LambdaStaticMembers
                extends Node
                
                static var counter: int = 0
                
                static func helper() -> int:
                    return 1
                
                func ping():
                    var cb := func():
                        counter += helper()
                        return counter
                    return cb
                """);
        var pingFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var cbDeclaration = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("cb")
        );
        var cbLambda = assertInstanceOf(LambdaExpression.class, cbDeclaration.value());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        // Static property reads and static method calls need no instance receiver, so no
        // `self` capture may appear even though the names belong to the enclosing class.
        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        assertEquals(0, newDiagnostics(diagnosticsBefore, diagnosticsAfter).size());
        assertNull(lambdaScope.resolveValueHere("self"));
        assertNull(lambdaScope.resolveValueHere("counter"));
        assertNull(lambdaScope.resolveValueHere("helper"));
    }

    @Test
    void analyzeReportsCaptureConflictForSelfNamedParameterWithoutThrowing() throws Exception {
        var parsed = parseHealthySourceUnit("phase4_lambda_self_param_conflict.gd", """
                class_name LambdaSelfParamConflict
                extends Node
                
                var hp: int = 0
                
                func ping():
                    var cb := func(other):
                        return self.hp
                    return cb
                """);
        var parsedFunction = assertInstanceOf(FunctionDeclaration.class, parsed.ast().statements().getLast());
        var parsedDeclaration = assertInstanceOf(VariableDeclaration.class, parsedFunction.body().statements().getFirst());
        var parsedLambda = assertInstanceOf(LambdaExpression.class, parsedDeclaration.value());
        // Source parsing drops the invalid parameter. Seed it in the AST to exercise the binder's guard.
        var selfParameter = renamedParameter(parsedLambda.parameters().getFirst(), "self");
        var cbLambda = new LambdaExpression(parsedLambda.name(), List.of(selfParameter), parsedLambda.returnType(),
                parsedLambda.body(), parsedLambda.range());
        var statements = new ArrayList<>(parsedFunction.body().statements());
        statements.set(0, new VariableDeclaration(
                parsedDeclaration.kind(), parsedDeclaration.name(), parsedDeclaration.type(), cbLambda,
                parsedDeclaration.isStatic(), parsedDeclaration.sourceNodeType(), parsedDeclaration.range(),
                parsedDeclaration.recoveryAnnotations()
        ));
        var pingFunction = new FunctionDeclaration(
                parsedFunction.name(), parsedFunction.parameters(), parsedFunction.returnType(), parsedFunction.isStatic(),
                new Block(statements, parsedFunction.body().range()), parsedFunction.range()
        );
        var unit = withLastFunction(parsed, pingFunction);
        assertTrue(unit.parseRecoveries().isEmpty());
        var phaseInput = publishedPhaseInput(unit, new DiagnosticManager(), List.of());
        var lambdaScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(cbLambda));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        assertEquals(1, newDiagnostics.size());
        var error = newDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("Capture 'self' conflicts with existing parameter 'self'"));
        assertEquals(FrontendRange.fromAstRange(cbLambda.range()), error.range());

        // The parameter binding wins; no capture may overwrite it.
        var selfBinding = lambdaScope.resolveValueHere("self");
        assertNotNull(selfBinding);
        assertEquals(ScopeValueKind.PARAMETER, selfBinding.kind());
        assertSame(selfParameter, selfBinding.declaration());
    }

    @Test
    void analyzeSourceSelfParameterKeepsOneParserErrorAndAUsableReceiverCapture() throws Exception {
        var source = """
                extends Node
                var hp: int = 0
                func ping():
                    var cb := func(%s):
                        return self.hp
                    return cb
                """;
        for (var name : List.of("self", "other")) {
            var parseDiagnostics = new DiagnosticManager();
            var unit = new GdScriptParserService().parseUnit(
                    Path.of("tmp", "lambda_self_parameter_source.gd"), source.formatted(name), parseDiagnostics
            );
            var rejected = name.equals("self");
            var expected = parseDiagnostics.snapshot().asList();
            assertEquals(rejected ? List.of("parse.declaration.missing_name") : List.of(),
                    expected.stream().map(FrontendDiagnostic::category).toList());
            var function = assertInstanceOf(FunctionDeclaration.class, unit.ast().statements().getLast());
            var declaration = assertInstanceOf(VariableDeclaration.class, function.body().statements().getFirst());
            var lambda = assertInstanceOf(LambdaExpression.class, declaration.value());
            assertEquals(rejected ? List.of() : List.of("other"), lambda.parameters().stream().map(Parameter::name).toList());
            for (var diagnostics : List.of(parseDiagnostics, new DiagnosticManager())) {
                var analysis = new FrontendSemanticAnalyzer().analyze(
                        new FrontendModule("test_module", List.of(unit)), newRegistry(), diagnostics
                );
                assertEquals(expected, diagnostics.snapshot().asList());
                var scope = assertInstanceOf(CallableScope.class, analysis.scopesByAst().get(lambda));
                var self = scope.resolveValueHere("self");
                assertEquals(ScopeValueKind.CAPTURE, self.kind());
                assertSame(function, self.declaration());
                assertEquals(List.of("self"), analysis.lambdaPlans().get(lambda).capturePlan().captures()
                        .stream().map(LambdaCaptureEntry::name).toList());
                if (!rejected) {
                    var other = scope.resolveValueHere("other");
                    assertEquals(ScopeValueKind.PARAMETER, other.kind());
                    assertSame(lambda.parameters().getFirst(), other.declaration());
                }
            }
        }
    }

    @Test
    void analyzeReportsIteratorConflictsAndKeepsIteratorRecoveryBinding() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_for_iterator_conflicts.gd", """
                class_name ForIteratorConflicts
                extends Node

                func parameter_conflict(item, values):
                    for item in values:
                        pass

                func outer_conflict(values):
                    var item := 0
                    for item in values:
                        pass

                func body_conflict(values):
                    for item in values:
                        var item := 0
                """);
        var parameterFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("parameter_conflict")
        );
        var outerFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("outer_conflict")
        );
        var bodyFunction = findStatement(
                phaseInput.unit().ast().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("body_conflict")
        );
        var parameterFor = findStatement(parameterFunction.body().statements(), ForStatement.class, _ -> true);
        var outerFor = findStatement(outerFunction.body().statements(), ForStatement.class, _ -> true);
        var bodyFor = findStatement(bodyFunction.body().statements(), ForStatement.class, _ -> true);
        var duplicateBodyLocal = findStatement(
                bodyFor.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("item")
        );
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var newDiagnostics = newDiagnostics(diagnosticsBefore, phaseInput.diagnostics().snapshot());
        assertEquals(3, newDiagnostics.size());
        assertTrue(findDiagnostic(newDiagnostics, FrontendRange.fromAstRange(parameterFor.range()))
                .message().contains("shadows parameter"));
        assertTrue(findDiagnostic(newDiagnostics, FrontendRange.fromAstRange(outerFor.range()))
                .message().contains("shadows outer local"));
        assertTrue(findDiagnostic(newDiagnostics, FrontendRange.fromAstRange(duplicateBodyLocal.range()))
                .message().contains("Duplicate local variable"));
        for (var forStatement : List.of(parameterFor, outerFor, bodyFor)) {
            var bodyScope = assertInstanceOf(
                    BlockScope.class,
                    phaseInput.analysisData().scopesByAst().get(forStatement.body())
            );
            var iteratorBinding = bodyScope.resolveValueHere("item");
            assertNotNull(iteratorBinding);
            assertSame(forStatement, iteratorBinding.declaration());
        }
    }

    @Test
    void analyzeLeavesClassPropertiesAtClassScopeWithoutBindingErrors() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_class_property_boundary.gd", """
                class_name ClassPropertyBoundary
                extends Node
                
                var hp: int = 1
                const MAX_HP = 99
                
                func ping():
                    var local := hp
                """);
        var sourceFile = phaseInput.unit().ast();
        var sourceScope = assertInstanceOf(ClassScope.class, phaseInput.analysisData().scopesByAst().get(sourceFile));
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        assertEquals(diagnosticsBefore, phaseInput.diagnostics().snapshot());
        assertNotNull(sourceScope.resolveValue("hp"));
        assertNotNull(pingBodyScope.resolveValueHere("local"));
    }

    @Test
    void analyzeWarnsAndFallsBackForUnknownParameterTypes() throws Exception {
        var phaseInput = publishedPhaseInput("phase3_unknown_parameter_type.gd", """
                class_name UnknownParameterType
                extends Node
                
                func ping(value: MissingType):
                    pass
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var warning = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.WARNING, warning.severity());
        assertEquals("sema.type_resolution", warning.category());
        assertTrue(warning.message().contains("MissingType"));
        assertEquals(FrontendDiagnostic.sourcePathText(phaseInput.unit().path()), warning.sourcePath());
        assertEquals(
                FrontendRange.fromAstRange(pingFunction.parameters().getFirst().type().range()),
                warning.range()
        );
        var valueBinding = pingScope.resolveValue("value");
        assertNotNull(valueBinding);
        assertEquals(GdVariantType.VARIANT, valueBinding.type());
    }

    @Test
    void analyzeWarnsAndFallsBackForUnknownLocalTypes() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_unknown_local_type.gd", """
                class_name UnknownLocalType
                extends Node
                
                func ping():
                    var missing: MissingType = null
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var missingLocal = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("missing")
        );
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var warning = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.WARNING, warning.severity());
        assertEquals("sema.type_resolution", warning.category());
        assertTrue(warning.message().contains("MissingType"));
        assertEquals(FrontendDiagnostic.sourcePathText(phaseInput.unit().path()), warning.sourcePath());
        assertEquals(
                FrontendRange.fromAstRange(missingLocal.type().range()),
                warning.range()
        );
        var localBinding = pingBodyScope.resolveValueHere("missing");
        assertNotNull(localBinding);
        assertEquals(GdVariantType.VARIANT, localBinding.type());
        assertEquals(ScopeValueKind.LOCAL, localBinding.kind());
        assertSame(missingLocal, localBinding.declaration());
    }

    @Test
    void analyzeReportsDuplicateParametersWithoutOverwritingFirstBinding() throws Exception {
        var parsed = parseHealthySourceUnit("phase3_duplicate_parameter.gd", """
                class_name DuplicateParameterBinding
                extends Node
                
                func ping(value: int, other):
                    pass
                """);
        var function = assertInstanceOf(FunctionDeclaration.class, parsed.ast().statements().getLast());
        var duplicate = renamedParameter(function.parameters().getLast(), "value");
        var pingFunction = new FunctionDeclaration(
                function.name(), List.of(function.parameters().getFirst(), duplicate), function.returnType(),
                function.isStatic(), function.body(), function.range()
        );
        var unit = withLastFunction(parsed, pingFunction);
        assertTrue(unit.parseRecoveries().isEmpty());
        var phaseInput = publishedPhaseInput(unit, new DiagnosticManager(), List.of());
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();
        var binding = pingScope.resolveValue("value");
        assertNotNull(binding);

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("Duplicate parameter 'value'"));
        assertEquals(FrontendRange.fromAstRange(duplicate.range()), error.range());
        assertEquals(GdIntType.INT, binding.type());
        assertSame(pingFunction.parameters().getFirst(), binding.declaration());
    }

    @Test
    void analyzeSourceDuplicateParameterKeepsOneParserErrorAndResolvesTheFirstDeclaration() throws Exception {
        var source = """
                func ping(value: int, %s):
                    return value
                """;
        for (var name : List.of("value", "other")) {
            var parseDiagnostics = new DiagnosticManager();
            var unit = new GdScriptParserService().parseUnit(
                    Path.of("tmp", "duplicate_parameter_source.gd"), source.formatted(name), parseDiagnostics
            );
            var rejected = name.equals("value");
            var expected = parseDiagnostics.snapshot().asList();
            assertEquals(rejected ? List.of("parse.signature.duplicate_parameter") : List.of(),
                    expected.stream().map(FrontendDiagnostic::category).toList());
            var function = assertInstanceOf(FunctionDeclaration.class, unit.ast().statements().getLast());
            assertEquals(rejected ? List.of("value") : List.of("value", "other"),
                    function.parameters().stream().map(Parameter::name).toList());
            var returnValue = assertInstanceOf(ReturnStatement.class, function.body().statements().getFirst()).value();
            for (var diagnostics : List.of(parseDiagnostics, new DiagnosticManager())) {
                var analysis = new FrontendSemanticAnalyzer().analyze(
                        new FrontendModule("test_module", List.of(unit)), newRegistry(), diagnostics
                );
                assertEquals(expected, diagnostics.snapshot().asList());
                var scope = assertInstanceOf(CallableScope.class, analysis.scopesByAst().get(function));
                var first = scope.resolveValueHere("value");
                assertEquals(GdIntType.INT, first.type());
                assertSame(function.parameters().getFirst(), first.declaration());
                assertSame(first, analysis.symbolBindings().get(returnValue).resolvedValue());
                if (!rejected) {
                    assertSame(function.parameters().getLast(), scope.resolveValueHere("other").declaration());
                }
            }
        }
    }

    @Test
    void analyzeReportsDuplicateLocalsWithoutOverwritingFirstBinding() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_duplicate_local.gd", """
                class_name DuplicateLocalBinding
                extends Node
                
                func ping():
                    var value: int = 1
                    var value := 2
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var firstLocal = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("value")
        );
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();
        var binding = pingBodyScope.resolveValueHere("value");
        assertNotNull(binding);

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("Duplicate local variable 'value'"));
        assertTrue(error.message().contains("function 'ping'"));
        assertTrue(error.message().contains(phaseInput.unit().path().toString()));
        assertTrue(error.message().contains(formatRange(assertInstanceOf(
                VariableDeclaration.class,
                pingFunction.body().statements().get(1)
        ))));
        assertTrue(error.message().contains(formatRange(firstLocal)));
        assertEquals(GdIntType.INT, binding.type());
        assertEquals(ScopeValueKind.LOCAL, binding.kind());
        assertSame(firstLocal, binding.declaration());
    }

    @Test
    void analyzeSkipsParameterWithoutScopeRecord() throws Exception {
        var phaseInput = publishedPhaseInput("phase3_missing_parameter_scope.gd", """
                class_name MissingParameterScope
                extends Node
                
                func ping(value: int, alias: int):
                    pass
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var aliasParameter = pingFunction.parameters().getLast();
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        phaseInput.analysisData().scopesByAst().remove(aliasParameter);
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        assertEquals(diagnosticsBefore, phaseInput.diagnostics().snapshot());
        assertNotNull(pingScope.resolveValue("value"));
        assertNull(pingScope.resolveValue("alias"));
    }

    @Test
    void analyzeSkipsLocalWithoutScopeRecord() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_missing_local_scope.gd", """
                class_name MissingLocalScope
                extends Node
                
                func ping():
                    var value := 1
                    var alias := 2
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var aliasLocal = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("alias")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        phaseInput.analysisData().scopesByAst().remove(aliasLocal);
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        assertEquals(diagnosticsBefore, phaseInput.diagnostics().snapshot());
        assertNotNull(pingBodyScope.resolveValueHere("value"));
        assertNull(pingBodyScope.resolveValueHere("alias"));
    }

    @Test
    void analyzeReportsCallableScopeMismatchAndContinuesOtherParameters() throws Exception {
        var phaseInput = publishedPhaseInput("phase3_parameter_scope_mismatch.gd", """
                class_name ParameterScopeMismatch
                extends Node
                
                func ping(value: int, alias: int):
                    pass
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var aliasParameter = pingFunction.parameters().getLast();
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        var bodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        phaseInput.analysisData().scopesByAst().put(aliasParameter, Objects.requireNonNull(bodyScope));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("expected CallableScope"));
        assertTrue(error.message().contains("BlockScope"));
        assertNotNull(pingScope.resolveValue("value"));
        assertNull(pingScope.resolveValue("alias"));
    }

    @Test
    void analyzeReportsBlockScopeMismatchAndContinuesOtherLocals() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_local_scope_mismatch.gd", """
                class_name LocalScopeMismatch
                extends Node
                
                func ping():
                    var value := 1
                    var alias := 2
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var aliasLocal = findStatement(
                pingFunction.body().statements(),
                VariableDeclaration.class,
                variableDeclaration -> variableDeclaration.name().equals("alias")
        );
        var pingScope = assertInstanceOf(CallableScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction));
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        phaseInput.analysisData().scopesByAst().put(aliasLocal, Objects.requireNonNull(pingScope));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("expected BlockScope"));
        assertTrue(error.message().contains("CallableScope"));
        assertNotNull(pingBodyScope.resolveValueHere("value"));
        assertNull(pingBodyScope.resolveValueHere("alias"));
    }

    @Test
    void analyzeReportsLocalShadowingParameterAndSkipsBinding() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_local_shadows_parameter.gd", """
                class_name LocalShadowsParameter
                extends Node
                
                func ping(value: int):
                    if value > 0:
                        var value := 1
                    return value
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var ifStatement = findStatement(pingFunction.body().statements(), IfStatement.class, _ -> true);
        var ifBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(ifStatement.body()));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("shadows parameter 'value'"));
        assertTrue(error.message().contains("if-body of function 'ping'"));
        assertTrue(error.message().contains(phaseInput.unit().path().toString()));
        assertTrue(error.message().contains(formatRange(
                assertInstanceOf(VariableDeclaration.class, ifStatement.body().statements().getFirst())
        )));
        assertTrue(error.message().contains(formatRange(pingFunction.parameters().getFirst())));
        assertNull(ifBodyScope.resolveValueHere("value"));
    }

    @Test
    void analyzeReportsLocalShadowingOuterLocalAndSkipsBinding() throws Exception {
        var phaseInput = publishedPhaseInput("phase4_local_shadows_outer_local.gd", """
                class_name LocalShadowsOuterLocal
                extends Node
                
                func ping():
                    var value := 1
                    if value > 0:
                        var value := 2
                    return value
                """);
        var sourceFile = phaseInput.unit().ast();
        var pingFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("ping")
        );
        var pingBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(pingFunction.body()));
        var ifStatement = findStatement(pingFunction.body().statements(), IfStatement.class, _ -> true);
        var ifBodyScope = assertInstanceOf(BlockScope.class, phaseInput.analysisData().scopesByAst().get(ifStatement.body()));
        var diagnosticsBefore = phaseInput.diagnostics().snapshot();

        new FrontendVariableAnalyzer().analyze(phaseInput.analysisData(), phaseInput.diagnostics());

        var diagnosticsAfter = phaseInput.diagnostics().snapshot();
        var newDiagnostics = newDiagnostics(diagnosticsBefore, diagnosticsAfter);
        var error = newDiagnostics.getFirst();

        assertEquals(1, newDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("sema.variable_binding", error.category());
        assertTrue(error.message().contains("shadows outer local 'value'"));
        assertTrue(error.message().contains("if-body of function 'ping'"));
        assertTrue(error.message().contains(phaseInput.unit().path().toString()));
        assertTrue(error.message().contains(formatRange(
                assertInstanceOf(VariableDeclaration.class, ifStatement.body().statements().getFirst())
        )));
        assertTrue(error.message().contains(formatRange(assertInstanceOf(
                VariableDeclaration.class,
                pingFunction.body().statements().getFirst()
        ))));
        assertNotNull(pingBodyScope.resolveValueHere("value"));
        assertNull(ifBodyScope.resolveValueHere("value"));
    }

    @Test
    void analyzeSkipsBadInnerClassSubtreeButKeepsSiblingCallableAlive() throws Exception {
        var parserService = new GdScriptParserService();
        var diagnostics = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", "phase3_skipped_inner_class.gd"), """
                class_name SkippedInnerClass
                extends Node
                
                class Broken:
                    func lost(arg: int):
                        pass
                
                func good(value: int):
                    var keep := value
                """, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());

        var analysisData = FrontendAnalysisData.bootstrap();
        var boundaryDiagnostics = diagnostics.snapshot();
        analysisData.updateModuleSkeleton(new FrontendModuleSkeleton(
                "test_module",
                List.of(new FrontendSourceClassRelation(
                        unit,
                        "SkippedInnerClass",
                        "SkippedInnerClass",
                        new FrontendSuperClassRef("Node", "Node"),
                        new LirClassDef("SkippedInnerClass", "Node"),
                        List.of()
                )),
                Map.of(),
                boundaryDiagnostics
        ));
        analysisData.updateDiagnostics(boundaryDiagnostics);
        new FrontendScopeAnalyzer().analyze(newRegistry(), analysisData, diagnostics);
        analysisData.updateDiagnostics(diagnostics.snapshot());

        var sourceFile = unit.ast();
        var brokenClass = findStatement(
                sourceFile.statements(),
                ClassDeclaration.class,
                classDeclaration -> classDeclaration.name().equals("Broken")
        );
        var lostFunction = findStatement(
                brokenClass.body().statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("lost")
        );
        var goodFunction = findStatement(
                sourceFile.statements(),
                FunctionDeclaration.class,
                functionDeclaration -> functionDeclaration.name().equals("good")
        );
        var goodBodyScope = assertInstanceOf(BlockScope.class, analysisData.scopesByAst().get(goodFunction.body()));

        new FrontendVariableAnalyzer().analyze(analysisData, diagnostics);

        assertFalse(analysisData.scopesByAst().containsKey(brokenClass));
        assertFalse(analysisData.scopesByAst().containsKey(lostFunction));
        assertEquals(boundaryDiagnostics, diagnostics.snapshot());
        assertNotNull(goodBodyScope.resolveValueHere("keep"));
    }

    @Test
    void analyzeOnlyExposesManagerAwarePublicEntryPoint() {
        var analyzeMethods = Arrays.stream(FrontendVariableAnalyzer.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> method.getName().equals("analyze"))
                .toList();

        assertEquals(1, analyzeMethods.size());
        assertArrayEquals(
                new Class<?>[]{FrontendAnalysisData.class, DiagnosticManager.class},
                analyzeMethods.getFirst().getParameterTypes()
        );
    }

    @Test
    void bindsInlineSetterParameterWithPropertyTypeAndWithoutLeakingIntoGetter() throws Exception {
        var input = publishedPhaseInput("accessor_inventory.gd", """
                class_name AccessorInventory
                extends RefCounted
                var value: String
                var x: int:
                    set(value):
                        var copy: int = value
                        x = copy
                    get:
                        return x
                """);
        new FrontendVariableAnalyzer().analyze(input.analysisData(), input.diagnostics());
        var x = findStatement(input.unit().ast().statements(), VariableDeclaration.class, v -> v.name().equals("x"));
        var setter = assertInstanceOf(PropertyBlockAccessor.class, x.accessors().getFirst());
        var getter = assertInstanceOf(PropertyBlockAccessor.class, x.accessors().getLast());
        var scopes = input.analysisData().scopesByAst();
        var setterScope = assertInstanceOf(CallableScope.class, scopes.get(setter));
        var value = setterScope.resolveValueHere("value");
        assertNotNull(value);
        assertSame(setter.parameter(), value.declaration());
        assertEquals(GdIntType.INT, value.type());
        assertNotNull(scopes.get(setter.body()).resolveValueHere("copy"));
        assertNull(scopes.get(getter).resolveValueHere("value"));
        assertNull(scopes.get(getter.body()).resolveValueHere("copy"));
        assertTrue(input.diagnostics().isEmpty(), () -> input.diagnostics().snapshot().toString());
    }

    private static @NotNull Parameter renamedParameter(@NotNull Parameter parameter, @NotNull String name) {
        return new Parameter(name, parameter.type(), parameter.defaultValue(), parameter.variadic(), parameter.range());
    }

    private static @NotNull FrontendSourceUnit withLastFunction(
            @NotNull FrontendSourceUnit unit,
            @NotNull FunctionDeclaration function
    ) {
        var statements = new ArrayList<>(unit.ast().statements());
        statements.set(statements.size() - 1, function);
        return new FrontendSourceUnit(unit.path(), unit.source(), new SourceFile(statements, unit.ast().range()));
    }

    private static @NotNull FrontendSourceUnit parseHealthySourceUnit(@NotNull String fileName, @NotNull String source) {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", fileName), source, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        return unit;
    }

    private PhaseInput publishedPhaseInput(@NotNull String fileName, @NotNull String source) throws Exception {
        var parserService = new GdScriptParserService();
        var diagnostics = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, diagnostics);
        assertTrue(diagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnostics.snapshot());
        return publishedPhaseInput(unit, diagnostics, List.of());
    }

    private PhaseInput publishedPhaseInput(
            @NotNull FrontendSourceUnit unit,
            @NotNull DiagnosticManager diagnostics,
            @NotNull List<Node> skippedRoots
    ) throws Exception {
        var registry = newRegistry();
        var analysisData = FrontendAnalysisData.bootstrap();
        var moduleSkeleton = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        analysisData.updateModuleSkeleton(moduleSkeleton);
        analysisData.updateDiagnostics(diagnostics.snapshot());
        for (var root : skippedRoots) {
            analysisData.skippedSubtreeRoots().put(root, true);
        }
        new FrontendScopeAnalyzer().analyze(registry, analysisData, diagnostics);
        analysisData.updateDiagnostics(diagnostics.snapshot());
        return new PhaseInput(unit, analysisData, diagnostics);
    }

    private static @NotNull List<FrontendDiagnostic> newDiagnostics(
            @NotNull DiagnosticSnapshot before,
            @NotNull DiagnosticSnapshot after
    ) {
        return after.asList().subList(before.size(), after.size());
    }

    private static @NotNull FrontendDiagnostic findDiagnostic(
            @NotNull List<FrontendDiagnostic> diagnostics,
            @NotNull FrontendRange range
    ) {
        return diagnostics.stream()
                .filter(diagnostic -> diagnostic.range().equals(range))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Diagnostic not found for range: " + range));
    }

    private static @NotNull String formatRange(@NotNull Node node) {
        var range = FrontendRange.fromAstRange(node.range());
        assertNotNull(range);
        return "%d:%d-%d:%d".formatted(
                range.start().line(),
                range.start().column(),
                range.end().line(),
                range.end().column()
        );
    }

    private <T extends Statement> T findStatement(
            @NotNull List<Statement> statements,
            @NotNull Class<T> statementType,
            @NotNull Predicate<T> predicate
    ) {
        return statements.stream()
                .filter(statementType::isInstance)
                .map(statementType::cast)
                .filter(predicate)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Statement not found: " + statementType.getSimpleName()));
    }

    private static @NotNull ClassRegistry newRegistry() throws Exception {
        return new ClassRegistry(ExtensionApiLoader.loadDefault());
    }

    private record PhaseInput(
            @NotNull FrontendSourceUnit unit,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnostics
    ) {
    }
}
