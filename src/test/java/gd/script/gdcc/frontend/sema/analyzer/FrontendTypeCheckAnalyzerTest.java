package gd.script.gdcc.frontend.sema.analyzer;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.superice.gdparser.frontend.ast.*;
import dev.superice.gdparser.frontend.gdscript.DiagnosticCodes;
import gd.script.gdcc.frontend.constant.Evaluation;
import gd.script.gdcc.frontend.constant.GdConstantValue;
import gd.script.gdcc.frontend.diagnostic.*;
import gd.script.gdcc.frontend.parse.*;
import gd.script.gdcc.frontend.sema.*;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.*;
import gd.script.gdcc.type.*;

class FrontendTypeCheckAnalyzerTest {
    @Test
    void checksInitializerReturnsWithAndWithoutLiveParserCoverage() throws Exception {
        var sourcePath = Path.of("tmp", "initializer_returns.gd");
        var parseManager = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(sourcePath, """
                class_name InitializerReturns
                extends RefCounted
                
                func _init():
                    var callback = func() -> int:
                        return 4
                    return 1
                
                static func _static_init():
                    return 2
                
                func rejects_void_value() -> void:
                    return 3
                
                func accepts_weak_value():
                    return 5
                """, parseManager);
        var constructor = findNode(unit.ast(), ConstructorDeclaration.class, _ -> true);
        var constructorReturn = assertInstanceOf(ReturnStatement.class, constructor.body().statements().getLast());
        var staticInitializer = findFunction(unit.ast(), "_static_init");
        assertNull(staticInitializer.returnType());
        var staticReturn = assertInstanceOf(ReturnStatement.class, staticInitializer.body().statements().getFirst());
        var ordinaryReturn = assertInstanceOf(
                ReturnStatement.class, findFunction(unit.ast(), "rejects_void_value").body().statements().getFirst()
        );
        var original = parseManager.snapshot().asList();
        assertEquals(2, original.size());
        assertEquals(2, unit.parseRecoveries().size());
        for (var i = 0; i < original.size(); i++) {
            var diagnostic = original.get(i);
            var recovery = unit.parseRecoveries().get(i);
            assertEquals(DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN, diagnostic.category());
            assertEquals("Constructor cannot return a value.", diagnostic.message());
            assertEquals("statement.control", recovery.facet());
            assertSame(i == 0 ? constructorReturn : staticReturn, recovery.owner());
        }

        var withParser = new FrontendSemanticAnalyzer().analyze(
                FrontendModule.singleUnit("test_module", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), parseManager
        );
        var ordinaryError = withParser.diagnostics().getLast();
        assertEquals("sema.type_check", ordinaryError.category());
        assertEquals(FrontendRange.fromAstRange(ordinaryReturn.range()), ordinaryError.range());
        assertEquals(List.of(original.getFirst(), original.getLast(), ordinaryError), withParser.diagnostics().asList());
        assertEquals(original.getFirst(), withParser.claimedParseRecoveries().get(unit.parseRecoveries().getFirst()));
        assertEquals(original.getLast(), withParser.claimedParseRecoveries().get(unit.parseRecoveries().getLast()));

        var freshRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var withFreshManager = new FrontendSemanticAnalyzer().analyze(
                FrontendModule.singleUnit("test_module", unit),
                freshRegistry, new DiagnosticManager()
        );
        var fallback = withFreshManager.diagnostics().asList();
        assertEquals(3, fallback.size());
        assertTrue(fallback.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && diagnostic.category().equals("sema.type_check")
                        && diagnostic.message().contains("does not accept 'return expr'")
        ));
        assertEquals(FrontendRange.fromAstRange(constructorReturn.range()), fallback.getFirst().range());
        assertEquals(FrontendRange.fromAstRange(staticReturn.range()), fallback.get(1).range());
        assertEquals(ordinaryError, fallback.getLast());
        assertEquals(fallback.getFirst(), withFreshManager.claimedParseRecoveries().get(unit.parseRecoveries().getFirst()));
        assertEquals(fallback.get(1), withFreshManager.claimedParseRecoveries().get(unit.parseRecoveries().getLast()));

        var recheck = new DiagnosticManager();
        recheck.reportAll(fallback.subList(0, 2));
        new FrontendTypeCheckAnalyzer().analyze(freshRegistry, withFreshManager, recheck);
        assertEquals(fallback, recheck.snapshot().asList());
        assertEquals(fallback.getFirst(), withFreshManager.claimedParseRecoveries().get(unit.parseRecoveries().getFirst()));
        assertEquals(fallback.get(1), withFreshManager.claimedParseRecoveries().get(unit.parseRecoveries().getLast()));

        var withoutRecoveries = new FrontendSourceUnit(sourcePath, unit.source(), unit.ast());
        var withHandBuiltFacts = new FrontendSemanticAnalyzer().analyze(
                FrontendModule.singleUnit("test_module", withoutRecoveries),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), new DiagnosticManager()
        );
        assertEquals(fallback, withHandBuiltFacts.diagnostics().asList());
        assertTrue(withHandBuiltFacts.claimedParseRecoveries().isEmpty());
    }

    @Test
    void initializerReturnKeepsLiveSemanticClaimAcrossTypeCheckAndCompileManagers() throws Exception {
        var parserDiagnostics = new DiagnosticManager();
        var input = prepareInitializerReturnClaimInput(parserDiagnostics);
        var analysisData = input.analysisData();
        var managerA = input.diagnosticManager();
        var semantic = managerA.snapshot().getFirst();
        var parser = parserDiagnostics.snapshot().getFirst();
        var recovery = input.unit().parseRecoveries().getFirst();
        assertEquals(List.of(semantic), managerA.snapshot().asList());
        assertEquals("sema.type_check", semantic.category());
        assertEquals(semantic, analysisData.claimedParseRecoveries().get(recovery));
        assertEquals(DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN, parser.category());

        var managerB = new DiagnosticManager();
        managerB.reportAll(List.of(parser, semantic));
        new FrontendTypeCheckAnalyzer().analyze(input.classRegistry(), analysisData, managerB);
        assertEquals(List.of(parser, semantic), managerB.snapshot().asList());
        assertEquals(semantic, analysisData.claimedParseRecoveries().get(recovery));

        new FrontendCompileCheckAnalyzer().analyze(analysisData, managerA);
        assertEquals(List.of(semantic), managerA.snapshot().asList());
    }

    @Test
    void initializerReturnReplacesInactiveSemanticClaimWithLiveParserError() throws Exception {
        var parserDiagnostics = new DiagnosticManager();
        var input = prepareInitializerReturnClaimInput(parserDiagnostics);
        var recovery = input.unit().parseRecoveries().getFirst();
        var semantic = input.diagnosticManager().snapshot().getFirst();
        assertEquals("sema.type_check", semantic.category());
        assertEquals(semantic, input.analysisData().claimedParseRecoveries().get(recovery));

        var parser = parserDiagnostics.snapshot().getFirst();
        var warning = FrontendDiagnostic.warning(
                semantic.category(), semantic.message(), semantic.sourcePath(), semantic.range()
        );
        var newManager = new DiagnosticManager();
        newManager.reportAll(List.of(parser, warning));
        new FrontendTypeCheckAnalyzer().analyze(input.classRegistry(), input.analysisData(), newManager);

        assertEquals(List.of(parser, warning), newManager.snapshot().asList());
        assertEquals(parser, input.analysisData().claimedParseRecoveries().get(recovery));
    }

    @Test
    void initializerReturnsKeepDistinctRangesWithMixedDiagnosticCoverage() throws Exception {
        var path = Path.of("tmp", "initializer_claim_ranges.gd");
        var parserManager = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(path, """
                class_name InitializerClaimRanges
                extends RefCounted
                
                func _init():
                    if true:
                        return 1
                    return 2
                
                static func _static_init():
                    if true:
                        return 3
                    return
                """, parserManager);
        var sourcePath = FrontendDiagnostic.sourcePathText(path);
        var parserCategory = DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN;
        var parserMessage = "Constructor cannot return a value.";
        var parsedErrors = List.of(
                FrontendDiagnostic.error(parserCategory, parserMessage, sourcePath,
                        new FrontendRange(89, 95, new FrontendPoint(6, 9), new FrontendPoint(6, 15))),
                FrontendDiagnostic.error(parserCategory, parserMessage, sourcePath,
                        new FrontendRange(102, 108, new FrontendPoint(7, 5), new FrontendPoint(7, 11))),
                FrontendDiagnostic.error(parserCategory, parserMessage, sourcePath,
                        new FrontendRange(161, 167, new FrontendPoint(11, 9), new FrontendPoint(11, 15)))
        );
        assertEquals(parsedErrors, parserManager.snapshot().asList());
        assertEquals(parsedErrors.size(), unit.parseRecoveries().size());

        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var fresh = new DiagnosticManager();
        var data = new FrontendSemanticAnalyzer().analyze(
                FrontendModule.singleUnit("test_module", unit), classRegistry, fresh
        );
        var noValueReturn = "Callable on class 'InitializerClaimRanges' returns 'void' and does not accept 'return expr'";
        var semanticErrors = List.of(
                FrontendDiagnostic.error("sema.type_check", noValueReturn, sourcePath,
                        new FrontendRange(89, 97, new FrontendPoint(6, 9), new FrontendPoint(6, 17))),
                FrontendDiagnostic.error("sema.type_check", noValueReturn, sourcePath,
                        new FrontendRange(102, 110, new FrontendPoint(7, 5), new FrontendPoint(7, 13))),
                FrontendDiagnostic.error("sema.type_check",
                        "Callable on class 'InitializerClaimRanges' is an initializer and does not accept 'return expr'",
                        sourcePath, new FrontendRange(161, 169, new FrontendPoint(11, 9), new FrontendPoint(11, 17)))
        );
        assertEquals(semanticErrors, fresh.snapshot().asList());

        var mixed = new DiagnosticManager();
        mixed.reportAll(List.of(parsedErrors.getFirst(), semanticErrors.get(1)));
        new FrontendTypeCheckAnalyzer().analyze(classRegistry, data, mixed);

        var expected = List.of(parsedErrors.getFirst(), semanticErrors.get(1), semanticErrors.getLast());
        assertEquals(expected, mixed.snapshot().asList());
        for (var i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i), data.claimedParseRecoveries().get(unit.parseRecoveries().get(i)));
        }
    }

    private static PreparedTypeCheckInput prepareInitializerReturnClaimInput(DiagnosticManager parserDiagnostics)
            throws Exception {
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "initializer_claim.gd"), """
                class_name InitializerClaim
                extends RefCounted
                
                func _init():
                    return 1
                """, parserDiagnostics);
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var manager = new DiagnosticManager();
        var data = new FrontendSemanticAnalyzer().analyze(
                FrontendModule.singleUnit("test_module", unit), classRegistry, manager
        );
        assertEquals(1, parserDiagnostics.snapshot().size());
        assertEquals(1, unit.parseRecoveries().size());
        return new PreparedTypeCheckInput(unit, data, manager, classRegistry);
    }

    @Test
    void checksStableDictionaryKeysUsingOnlyResolvedConstantFacts() throws Exception {
        var input = prepareTypeCheckInput("dictionary_key_facts.gd", """
                class_name DictionaryKeyFacts
                extends RefCounted
                
                func probe(value) -> int:
                    match value:
                        {1 + 2, "rejected": _, "unstable": _}:
                            return 0
                        {"skipped"}:
                            return "wrong"
                        {"missing"}:
                            return 0
                    return 0
                """);
        var data = input.analysisData();
        var probe = findFunction(input.unit().ast(), "probe");
        var match = assertInstanceOf(MatchStatement.class, probe.body().statements().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var folded = dictionary.entries().getFirst().key();
        var rejected = dictionary.entries().get(1).key();
        var unstable = dictionary.entries().getLast().key();
        var missing = assertInstanceOf(DictionaryExpression.class, match.sections().getLast().patterns().getFirst())
                .entries().getFirst().key();
        data.constantFacts().put(folded, new Evaluation.Resolved(new GdConstantValue.IntValue(3)));
        data.constantFacts().put(rejected, new Evaluation.Rejected("rejected dictionary key", rejected));
        data.expressionTypes().put(unstable, FrontendExpressionType.failed("upstream diagnostic"));
        data.skippedSubtreeRoots().put(match.sections().get(1), true);

        new FrontendTypeCheckAnalyzer().analyze(input.classRegistry(), data, input.diagnosticManager());

        var path = FrontendDiagnostic.sourcePathText(input.unit().path());
        var message = "Expression in dictionary pattern key must be a constant.";
        assertEquals(List.of(
                FrontendDiagnostic.error("sema.type_check", message, path, FrontendRange.fromAstRange(rejected.range())),
                FrontendDiagnostic.error("sema.type_check", message, path, FrontendRange.fromAstRange(missing.range()))
        ), diagnosticsByCategory(input.diagnosticManager().snapshot(), "sema.type_check"));
    }

    @Test
    void analyzeRejectsMissingModuleSkeletonBoundary() throws Exception {
        var analyzer = new FrontendTypeCheckAnalyzer();
        var analysisData = FrontendAnalysisData.bootstrap();
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> analyzer.analyze(classRegistry, analysisData, new DiagnosticManager())
        );

        assertTrue(thrown.getMessage().contains("moduleSkeleton"));
    }

    @Test
    void analyzeRejectsMissingDiagnosticsBoundary() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_diagnostics.gd", """
                class_name MissingTypeCheckDiagnostics
                extends Node
                
                func ping() -> int:
                    return 1
                """);
        var analyzer = new FrontendTypeCheckAnalyzer();
        var analysisData = FrontendAnalysisData.bootstrap();
        analysisData.updateModuleSkeleton(preparedInput.analysisData().moduleSkeleton());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> analyzer.analyze(preparedInput.classRegistry(), analysisData, preparedInput.diagnosticManager())
        );

        assertTrue(thrown.getMessage().contains("diagnostics"));
    }

    @Test
    void analyzeRejectsMissingPublishedSourceScope() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_scope.gd", """
                class_name MissingTypeCheckScope
                extends Node
                
                func ping() -> int:
                    return 1
                """);
        var analyzer = new FrontendTypeCheckAnalyzer();
        preparedInput.analysisData().scopesByAst().remove(preparedInput.unit().ast());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> analyzer.analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(thrown.getMessage().contains(preparedInput.unit().path().toString()));
    }

    @Test
    void analyzeRejectsMissingPublishedLocalInitializerExpressionType() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_local_initializer_type.gd", """
                class_name MissingTypeCheckLocalInitializerType
                extends RefCounted
                
                func ping():
                    var local: int = 1
                """);
        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var localDeclaration = findVariable(pingFunction.body().statements(), "local");
        preparedInput.analysisData().expressionTypes().remove(localDeclaration.value());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(thrown.getMessage().contains("Local initializer for 'local'"));
        assertTrue(thrown.getMessage().contains("expression type has not been published"));
    }

    @Test
    void analyzeRejectsMissingPublishedPropertyInitializerExpressionType() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_property_initializer_type.gd", """
                class_name MissingTypeCheckPropertyInitializerType
                extends RefCounted
                
                var field: int = 1
                """);
        var fieldDeclaration = findVariable(preparedInput.unit().ast(), "field");
        preparedInput.analysisData().expressionTypes().remove(fieldDeclaration.value());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(thrown.getMessage().contains("Property initializer for 'field'"));
        assertTrue(thrown.getMessage().contains("expression type has not been published"));
    }

    @Test
    void analyzeRejectsMissingPublishedReturnExpressionType() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_return_value_type.gd", """
                class_name MissingTypeCheckReturnValueType
                extends RefCounted
                
                func ping() -> int:
                    return 1
                """);
        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var returnStatement = findNode(
                pingFunction,
                ReturnStatement.class,
                _ -> true
        );
        preparedInput.analysisData().expressionTypes().remove(returnStatement.value());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(thrown.getMessage().contains("Return value for Callable on class 'MissingTypeCheckReturnValueType'"));
        assertTrue(thrown.getMessage().contains("expression type has not been published"));
    }

    @Test
    void analyzeRejectsMissingPublishedConditionExpressionType() throws Exception {
        var preparedInput = prepareTypeCheckInput("missing_type_check_condition_type.gd", """
                class_name MissingTypeCheckConditionType
                extends RefCounted
                
                func ping():
                    if true:
                        pass
                """);
        var ifStatement = findNode(
                preparedInput.unit().ast(),
                IfStatement.class,
                _ -> true
        );
        preparedInput.analysisData().expressionTypes().remove(ifStatement.condition());

        var thrown = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(thrown.getMessage().contains("IfStatement condition"));
        assertTrue(thrown.getMessage().contains("expression type has not been published"));
    }

    @Test
    void analyzeWalksTypedRootsWithExpectedContextWithoutMutatingPublishedFacts() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_context_probe.gd", """
                class_name TypeCheckContextProbe
                extends RefCounted
                
                var instance_field: int = 1
                static var static_field: int = 2
                
                class Inner:
                    static var inner_field: int = 3
                
                func _init():
                    return
                
                static func read(flag) -> int:
                    var local: int = 1
                    assert(flag, "still typed as a regular expression")
                    if flag:
                        return local
                    while flag:
                        return 2
                    return 3
                """);
        var analyzer = new RecordingTypeCheckAnalyzer();
        var symbolBindings = preparedInput.analysisData().symbolBindings();
        var resolvedMembers = preparedInput.analysisData().resolvedMembers();
        var resolvedCalls = preparedInput.analysisData().resolvedCalls();
        var expressionTypes = preparedInput.analysisData().expressionTypes();
        var symbolBindingCount = symbolBindings.size();
        var resolvedMemberCount = resolvedMembers.size();
        var resolvedCallCount = resolvedCalls.size();
        var expressionTypeCount = expressionTypes.size();
        var diagnosticsBefore = preparedInput.diagnosticManager().snapshot();

        analyzer.analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertSame(symbolBindings, preparedInput.analysisData().symbolBindings());
        assertSame(resolvedMembers, preparedInput.analysisData().resolvedMembers());
        assertSame(resolvedCalls, preparedInput.analysisData().resolvedCalls());
        assertSame(expressionTypes, preparedInput.analysisData().expressionTypes());
        assertEquals(symbolBindingCount, preparedInput.analysisData().symbolBindings().size());
        assertEquals(resolvedMemberCount, preparedInput.analysisData().resolvedMembers().size());
        assertEquals(resolvedCallCount, preparedInput.analysisData().resolvedCalls().size());
        assertEquals(expressionTypeCount, preparedInput.analysisData().expressionTypes().size());
        assertEquals(diagnosticsBefore, preparedInput.diagnosticManager().snapshot());

        assertEquals(11, analyzer.events().size());

        assertEvent(
                analyzer.events().getFirst(),
                "property",
                "instance_field",
                "TypeCheckContextProbe",
                null,
                ResolveRestriction.instanceContext(),
                false,
                0,
                "instance_field"
        );
        assertEvent(
                analyzer.events().get(1),
                "property",
                "static_field",
                "TypeCheckContextProbe",
                null,
                ResolveRestriction.staticContext(),
                true,
                0,
                "static_field"
        );
        assertEvent(
                analyzer.events().get(2),
                "property",
                "inner_field",
                "TypeCheckContextProbe__sub__Inner",
                null,
                ResolveRestriction.staticContext(),
                true,
                0,
                "inner_field"
        );
        assertEvent(
                analyzer.events().get(3),
                "return",
                "bare",
                "TypeCheckContextProbe",
                "void",
                ResolveRestriction.instanceContext(),
                false,
                1,
                null
        );
        assertEvent(
                analyzer.events().get(4),
                "local",
                "local",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                1,
                null
        );
        assertEvent(
                analyzer.events().get(5),
                "condition",
                "AssertStatement",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                1,
                null
        );
        assertEvent(
                analyzer.events().get(6),
                "condition",
                "IfStatement",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                1,
                null
        );
        assertEvent(
                analyzer.events().get(7),
                "return",
                "valued",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                2,
                null
        );
        assertEvent(
                analyzer.events().get(8),
                "condition",
                "WhileStatement",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                1,
                null
        );
        assertEvent(
                analyzer.events().get(9),
                "return",
                "valued",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                2,
                null
        );
        assertEvent(
                analyzer.events().get(10),
                "return",
                "valued",
                "TypeCheckContextProbe",
                "int",
                ResolveRestriction.staticContext(),
                true,
                1,
                null
        );
    }

    @Test
    void analyzeReportsParameterizedGdccConstructorDeclarationAsSemanticError() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_parameterized_gdcc_constructor.gd", """
                class_name TypeCheckParameterizedCtor
                extends RefCounted
                
                class Worker:
                    func _init(value: int):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );

        assertEquals(1, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("supports only zero parameters"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("Worker._init(...)"));
        assertEquals(
                FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_parameterized_gdcc_constructor.gd")),
                typeCheckDiagnostics.getFirst().sourcePath()
        );
        assertNotNull(typeCheckDiagnostics.getFirst().range());
    }

    @Test
    void analyzeDoesNotReportZeroArgGdccConstructorDeclaration() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_zero_arg_gdcc_constructor.gd", """
                class_name TypeCheckZeroArgCtor
                extends RefCounted
                
                class Worker:
                    func _init():
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        ).isEmpty());
    }

    @Test
    void analyzeChecksOnlyExplicitOrdinaryLocalDeclaredSlotsAndSkipsUnstableInitializerFacts() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_local_compatibility.gd", """
                class_name TypeCheckLocalCompatibility
                extends RefCounted
                
                class Worker:
                    pass
                
                var payload: int = 1
                
                static func ping(worker):
                    var accepts_variant: Variant = 1
                    var exact_variant_source: int = accepts_variant
                    var accepted_float: float = 1
                    var strict_int: int = 1.0
                    var dynamic_variant: Variant = worker.ping().length
                    var dynamic_int: int = worker.ping().length
                    var inferred := 1
                    var skipped_blocked: int = self.payload
                    var skipped_deferred: int = 1 + 2
                    var skipped_failed: int = Worker
                    var skipped_unsupported: int = Worker.VALUE
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "exact_variant_source", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "accepted_float", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.DYNAMIC,
                requireInitializerType(pingFunction.body().statements(), "dynamic_variant", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.DYNAMIC,
                requireInitializerType(pingFunction.body().statements(), "dynamic_int", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.BLOCKED,
                requireInitializerType(pingFunction.body().statements(), "skipped_blocked", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "skipped_deferred", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                requireInitializerType(pingFunction.body().statements(), "skipped_failed", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.UNSUPPORTED,
                requireInitializerType(pingFunction.body().statements(), "skipped_unsupported", preparedInput).status()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size());
        var typeCheckDiagnostic = typeCheckDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, typeCheckDiagnostic.severity());
        assertTrue(typeCheckDiagnostic.message().contains("strict_int"));
        assertTrue(typeCheckDiagnostic.message().contains("float"));
        assertTrue(typeCheckDiagnostic.message().contains("int"));
        assertEquals(
                FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_local_compatibility.gd")),
                typeCheckDiagnostic.sourcePath()
        );
        assertNotNull(typeCheckDiagnostic.range());

        assertTrue(diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_hint"
        ).isEmpty());
    }

    @Test
    void analyzeChecksLambdaInitializersAgainstDeclaredSlots() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_assignment.gd", """
                class_name TypeCheckLambdaAssignment
                extends RefCounted
                
                func ping():
                    var cb: Callable = func(): pass
                    var bad: int = func(): pass
                    var inferred := func(): pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var callableInitializer = requireInitializerType(pingFunction.body().statements(), "cb", preparedInput);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, callableInitializer.status());
        assertEquals("Callable", callableInitializer.publishedType().getTypeName());
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "bad", preparedInput).status()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        // The `Callable` slot accepts the lambda through the ordinary boundary and the `:=` slot
        // packs into Variant, so only the `: int` slot reports the existing mismatch diagnostic.
        assertEquals(1, typeCheckDiagnostics.size());
        var mismatch = typeCheckDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, mismatch.severity());
        assertTrue(mismatch.message().contains("bad"));
        assertTrue(mismatch.message().contains("Callable"));
        assertTrue(mismatch.message().contains("int"));
    }

    @Test
    void analyzeWalksRecordedLambdaBodiesWithInheritedCallableContext() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_body_walk.gd", """
                class_name TypeCheckLambdaBodyWalk
                extends RefCounted
                
                func ping():
                    var cb := func():
                        var bad_local: int = "text"
                        var nested := func():
                            var inner_bad: int = 1.5
                            return inner_bad
                        return nested
                    assert(true, func():
                        var assert_bad: int = "msg"
                        return "")
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        // Both the outer and the nested lambda body are walked as independent callable islands,
        // including the lambda carried by the assert-message position. The lambda root itself is
        // `Callable`, which violates the current String-assignable assert-message contract and reports
        // its own diagnostic on top of the three lambda-body mismatches.
        assertEquals(4, typeCheckDiagnostics.size(), typeCheckDiagnostics::toString);
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("bad_local") && diagnostic.message().contains("String")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("inner_bad") && diagnostic.message().contains("float")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("assert_bad") && diagnostic.message().contains("String")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Assert message type 'Callable' is not assignable to 'String'")
        ));
    }

    @Test
    void analyzeChecksLambdaReturnAgainstPublishedDeclaredReturnType() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_return_slot.gd", """
                class_name TypeCheckLambdaReturnSlot
                extends RefCounted
                
                func ping():
                    var cb := func() -> int:
                        return "text"
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        // The lambda return slot is the plan-published declared type, so a mismatching
        // return value gets the ordinary return diagnostic instead of a Variant pass-through.
        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size(), typeCheckDiagnostics::toString);
        assertTrue(typeCheckDiagnostics.getFirst().message()
                .contains("Return value type 'String' is not assignable to callable return slot type 'int'"));
    }

    @Test
    void checksStructuralReturnsForIfLoopsAndAssert() throws Exception {
        assertMissingReturns("""
                class_name StructuralReturns
                extends RefCounted

                func missing_else(n: int) -> int:
                    if n > 0:
                        return 1

                func missing_elif(n: int) -> int:
                    if n > 0:
                        return 1
                    elif n == 0:
                        pass
                    else:
                        return -1

                func complete(n: int) -> int:
                    if n > 0:
                        return 1
                    elif n == 0:
                        return 0
                    else:
                        return -1
                    pass

                func while_only() -> int:
                    while true:
                        return 1

                func for_only() -> int:
                    for i in range(1):
                        return i

                func assert_only() -> int:
                    assert(false)

                func fallback(n: int) -> int:
                    if n > 0:
                        return 1
                    return 0
                """, List.of("missing_else", "missing_elif", "while_only", "for_only", "assert_only"));
    }

    @Test
    void checksEveryMatchBodyAndRequiresAnUnguardedTopLevelCatchAll() throws Exception {
        assertMissingReturns("""
                class_name MatchReturns
                extends RefCounted

                func guarded(n: int) -> int:
                    match n:
                        _ when n > 0:
                            return 1

                func nested(n: Array) -> int:
                    match n:
                        [var item]:
                            return item

                func incomplete(n: int) -> int:
                    match n:
                        0:
                            pass
                        _:
                            return 2

                func dead_tail(n: int) -> int:
                    match n:
                        _:
                            return 1
                        0:
                            pass

                func bound(n: int) -> int:
                    match n:
                        var v:
                            return v

                func all_paths(n: int) -> int:
                    match n:
                        var v when v > 0:
                            return v
                        0, _:
                            return 2
                        3:
                            return 3
                """, List.of("guarded", "nested", "incomplete", "dead_tail"));
    }

    @Test
    void checksVirtualAndSuspendingFunctionsButNotInitializersOrVariant() throws Exception {
        assertMissingReturns("""
                class_name CallableReturns
                extends Control

                signal tick

                func _init():
                    pass

                static func _static_init() -> void:
                    pass

                func _has_point(point: Vector2) -> bool:
                    pass

                func suspended() -> int:
                    var resumed = await tick

                func suspended_ok() -> int:
                    var resumed = await tick
                    return 1

                func dynamic() -> Variant:
                    var cb := func() -> Variant:
                        pass

                func untyped():
                    pass
                """, List.of("_has_point", "suspended"));
    }

    @Test
    void isolatesMissingReturnAndBareReturnDiagnosticsAcrossCallableBoundaries() throws Exception {
        var input = prepareTypeCheckInput("return_boundaries.gd", """
                class_name ReturnBoundaries
                extends RefCounted

                func outer() -> int:
                    var cb := func(flag: bool) -> int:
                        if flag:
                            return

                func valid_outer() -> int:
                    var cb := func() -> int:
                        pass
                    return 1

                func bare(flag: bool) -> int:
                    if flag:
                        return
                """);
        new FrontendTypeCheckAnalyzer().analyze(input.classRegistry(), input.analysisData(), input.diagnosticManager());
        var root = input.unit().ast();
        var outer = findFunction(root, "outer");
        var lambda = findNode(findFunction(root, "valid_outer"), LambdaExpression.class, _ -> true);
        var diagnostics = input.diagnosticManager().snapshot().asList();
        assertEquals(4, diagnostics.size(), diagnostics::toString);
        var missing = diagnostics.stream().filter(d -> d.message().equals("Not all code paths return a value."))
                .map(FrontendDiagnostic::range).toList();
        assertEquals(List.of(FrontendRange.fromAstRange(outer.range()), FrontendRange.fromAstRange(lambda.range())), missing);
        assertEquals(2, diagnostics.stream().filter(d -> d.message().contains("Bare 'return'")).count());
    }

    @Test
    void avoidsMissingReturnForDamagedBodiesButStillChecksHealthySiblings() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "damaged_return.gd"), """
                class_name DamagedReturn
                extends RefCounted

                func broken() -> int:
                    var n = 1 +

                func sibling() -> int:
                    pass
                """, diagnostics);
        assertTrue(diagnostics.hasErrors());
        var data = new FrontendSemanticAnalyzer().analyzeForCompile(FrontendModule.singleUnit("test_module", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        var errors = diagnosticsByCategory(data.diagnostics(), "sema.type_check");
        assertEquals(1, errors.size(), errors::toString);
        assertEquals(FrontendRange.fromAstRange(findFunction(unit.ast(), "sibling").range()), errors.getFirst().range());
    }

    @Test
    void missingAccessorBodyKeepsSetterAndHealthyGetterDiagnostics() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "empty_getter.gd"), """
                class_name EmptyGetter
                extends RefCounted
                var x: int:
                    get:
                    set(v):
                        x = v
                var y: int:
                    get: pass
                """, diagnostics);
        var parserErrors = diagnostics.snapshot().asList();
        assertEquals(1, parserErrors.size(), parserErrors::toString);
        var data = new FrontendSemanticAnalyzer().analyze(FrontendModule.singleUnit("test", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        var x = findVariable(unit.ast(), "x");
        var getter = assertInstanceOf(PropertyBlockAccessor.class, x.accessors().getFirst());
        var setter = assertInstanceOf(PropertyBlockAccessor.class, x.accessors().getLast());
        assertNotNull(data.scopesByAst().get(getter.body()));
        assertNotNull(data.scopesByAst().get(setter.body()));
        assertEquals(GdIntType.INT, data.slotTypes().get(setter.parameter()));
        var healthy = findVariable(unit.ast(), "y").accessors().getFirst();
        var missing = FrontendDiagnostic.error("sema.type_check", "Not all code paths return a value.",
                FrontendDiagnostic.sourcePathText(unit.path()), FrontendRange.fromAstRange(healthy.range()));
        assertEquals(List.of(parserErrors.getFirst(), missing), data.diagnostics().asList());
    }

    @Test
    void missingFunctionAndBranchSuitesDoNotProduceExtraReturnErrors() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "missing_suites.gd"), """
                class_name MissingSuites
                extends RefCounted
                func absent() -> int:
                func broken(flag: bool) -> int:
                    if flag:
                        return 1
                    else:
                func healthy(flag: bool) -> int:
                    if flag:
                        return 1
                    else:
                        pass
                """, diagnostics);
        var expected = new ArrayList<>(diagnostics.snapshot().asList());
        assertEquals(2, expected.size(), expected::toString);
        var data = new FrontendSemanticAnalyzer().analyzeForCompile(FrontendModule.singleUnit("test", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        expected.add(FrontendDiagnostic.error("sema.type_check", "Not all code paths return a value.",
                FrontendDiagnostic.sourcePathText(unit.path()),
                FrontendRange.fromAstRange(findFunction(unit.ast(), "healthy").range())));
        assertEquals(expected, data.diagnostics().asList());
    }

    @Test
    void checksTypeErrorsAfterAnUnguardedMatchCatchAll() throws Exception {
        var input = prepareTypeCheckInput("dead_return_type.gd", """
                class_name DeadReturnType
                extends RefCounted

                func ping(n: int) -> int:
                    match n:
                        _:
                            return 1
                        0:
                            return "wrong"
                """);
        new FrontendTypeCheckAnalyzer().analyze(input.classRegistry(), input.analysisData(), input.diagnosticManager());
        var diagnostics = input.diagnosticManager().snapshot().asList();
        assertEquals(1, diagnostics.size(), diagnostics::toString);
        assertEquals("sema.type_check", diagnostics.getFirst().category());
        assertTrue(diagnostics.getFirst().message().contains("Return value type 'String'"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            int            | var result = self.x                  | getter
            Array[int]     | var result = self.x.size()           | getter
            Array[int]     | self.x.append(2)                     | getter
            Array[int]     | var result = self.x[0]               | getter
            Array[int]     | self.x[self.x.size() - 1] = 1        | getter
            int            | self.x += self.x                     | getter
            Array          | self.x.front().y = 1                 | getter
            int            | self.x = v                           | setter
            int            | self.x += 1                          | setter
            """)
    void rejectsExplicitSelfOnlyAtTheOffendingAccessorPrefix(String type, String statement, String direction)
            throws Exception {
        var body = direction.equals("getter") ? "get:\n        " + statement + "\n        return x"
                : "set(v):\n        " + statement;
        var source = "class_name AccessorReads\nextends RefCounted\nvar x: " + type + ":\n    " + body;
        var data = analyzeAccessorSource(source);
        var diagnostics = data.diagnostics().asList();
        assertEquals(1, diagnostics.size(), diagnostics::toString);
        var error = diagnostics.getFirst();
        assertEquals("sema.type_check", error.category(), diagnostics::toString);
        assertEquals(FrontendDiagnosticSeverity.ERROR, error.severity());
        assertEquals("Must use 'x' instead of 'self.x' in " + direction + ".", error.message());
        assertEquals(source.lastIndexOf("self.x"), error.range().startByte());
        assertEquals(source.lastIndexOf("self.x") + "self.x".length(), error.range().endByte());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            int            | x += 1                      | x = v
            int            | self.x = 1                  | var old = self.x
            int            | self.x += 1                 | x += 2
            Array[int]     | self.x[0] += 1              | self.x[0] = 1
            Array[int]     | self.x[0] = 1               | self.x[0] += 1
            Vector2        | self.x.y = 2.0              | self.x.y += 2.0
            Vector2        | self.x.y += 2.0             | self.x.y = 2.0
            Array[int]     | x.append(1)                 | self.x.append(2)
            Array[int]     | var result = x[0]           | x[0] = v[0]
            Array[int]     | var result = x.size()       | var old = x[0]
            int            | var result = get("x")       | set("x", v)
            """)
    void allowsOppositeDirectionsAndNestedAssignmentTargets(String type, String getter, String setter)
            throws Exception {
        var data = analyzeAccessorSource("""
                class_name AllowedAccess
                extends RefCounted
                var x: %s:
                    get:
                        %s
                        return x
                    set(v):
                        %s
                """.formatted(type, getter, setter));
        assertEquals(List.of(), data.diagnostics().asList());
    }

    @Test
    void explicitSelfSubscriptRetainsOnlyTheKnownObjectLimitation() throws Exception {
        var data = analyzeAccessorSource("""
                class_name IndexedAccessor
                extends RefCounted
                var x: int:
                    get:
                        var old = self["x"]
                        return x
                    set(v):
                        self["x"] = v
                """);
        var errors = data.diagnostics().asList();
        assertEquals(2, errors.size(), errors::toString);
        assertTrue(errors.stream().allMatch(error -> error.category().equals("sema.expression_resolution")
                && error.message().contains("does not support subscript")), errors::toString);
    }

    @Test
    void aliasesOtherReceiversHelpersAndLambdasDoNotInheritTheSelfRule() throws Exception {
        var data = analyzeAccessorSource("""
                class_name AccessorReceivers
                extends RefCounted
                var other: AccessorReceivers
                var x: int:
                    get:
                        var me = self
                        var d: Variant = self
                        var old = d["x"]
                        var fn := func() -> int:
                            return self.x + x
                        return other.x + me.x + helper()
                    set(v):
                        var me = self
                        var d: Variant = self
                        d["x"] = v
                        var fn := func():
                            self.x = v
                            x = v
                        other.x = v
                        me.x = v
                func helper() -> int:
                    return self.x + x
                static var count: int:
                    get:
                        return AccessorReceivers.count
                    set(v):
                        AccessorReceivers.count = v
                """);
        assertEquals(List.of(), data.diagnostics().asList());
    }

    @Test
    void diagnosesSharedNamedAccessorsAndDerivedImplementationsPerProperty() throws Exception {
        var source = """
                class_name NamedAccessors
                extends RefCounted
                class Base:
                    var x: int: get = read_value, set = write_value
                    var y: int: get = read_value, set = write_value
                    func read_value() -> int:
                        return self.x + self.y
                    func write_value(v: int) -> void:
                        self.x = v
                class Derived extends Base:
                    func read_value() -> int:
                        return self.y
                    func write_value(v: int) -> void:
                        self.y += v
                """;
        var data = analyzeAccessorSource(source);
        var errors = data.diagnostics().asList();
        assertEquals(5, errors.size(), errors::toString);
        assertTrue(errors.stream().allMatch(error -> error.category().equals("sema.type_check")));
        assertEquals(List.of("getter", "getter", "setter", "getter", "setter"),
                errors.stream().map(error -> error.message().contains("in getter.") ? "getter" : "setter").toList());
        assertEquals(List.of("self.x", "self.y", "self.x", "self.y", "self.y"),
                errors.stream().map(error -> source.substring(error.range().startByte(), error.range().endByte())).toList());
    }

    @Test
    void checksAccessorReturnAndLocalTypesSeparatelyFromThePropertyInitializer() throws Exception {
        var data = analyzeAccessorSource("""
                class_name AccessorTypes
                extends RefCounted
                var x: int = "not an int":
                    get:
                        return "not an int"
                    set(incoming):
                        var local: String = incoming
                        return incoming
                var y: int:
                    get:
                        return
                """);
        var errors = data.diagnostics().asList();
        assertEquals(5, errors.size(), errors::toString);
        assertTrue(errors.stream().allMatch(error -> error.category().equals("sema.type_check")), errors::toString);
        assertTrue(errors.getFirst().message().contains("Property 'x'"), errors::toString);
        assertTrue(errors.get(1).message().contains("Return value type 'String'"), errors::toString);
        assertTrue(errors.get(2).message().contains("'local'"), errors::toString);
        assertTrue(errors.get(3).message().contains("returns 'void'"), errors::toString);
        assertTrue(errors.get(4).message().contains("Bare 'return'"), errors::toString);
    }

    @Test
    void staticAccessorsReportUnavailableSelfWithoutTheInstanceDirectionError() throws Exception {
        var data = analyzeAccessorSource("""
                class_name StaticAccessors
                extends RefCounted
                static var x: int:
                    get:
                        return self.x
                    set(v):
                        self.x = v
                static var y: int: get = read_y, set = put
                static func read_y() -> int: return self.y
                static func put(v: int) -> void: self.y += v
                """);
        var errors = data.diagnostics().asList().stream()
                .filter(d -> d.severity() == FrontendDiagnosticSeverity.ERROR).toList();
        assertEquals(4, diagnosticsByCategory(data.diagnostics(), "sema.binding").size(), errors::toString);
        assertTrue(errors.stream().allMatch(d -> d.message().contains("Keyword 'self' is not available in static context")),
                errors::toString);
        assertEquals(List.of(), diagnosticsByCategory(data.diagnostics(), "sema.type_check"));
    }

    @Test
    void staticAndOnreadyInitializersAndAccessorsKeepSeparateReceiverContexts() throws Exception {
        var source = """
                class_name AccessorContexts
                extends Node
                @onready var child: Node = $Child:
                    get:
                        return self
                    set(incoming):
                        child = $Child
                static var count: int = 1:
                    get:
                        var invalid = self
                        return count
                    set(incoming):
                        var invalid = $StaticNode
                        count = incoming
                var sibling: Node = null:
                    get:
                        return $Sibling
                    set(incoming):
                        sibling = self
                """;
        var errors = analyzeAccessorSource(source).diagnostics().asList();
        assertEquals(2, errors.size(), errors::toString);
        assertEquals("sema.binding", errors.getFirst().category());
        assertTrue(errors.getFirst().message().contains("Keyword 'self' is not available in static context"));
        assertEquals(source.indexOf("self", source.indexOf("static var")), errors.getFirst().range().startByte());
        assertEquals("sema.expression_resolution", errors.getLast().category());
        assertTrue(errors.getLast().message().contains("Get-node expression cannot be used in a static function"));
        assertEquals(source.indexOf("$StaticNode"), errors.getLast().range().startByte());
    }

    @Test
    void checksMissingReturnsOnlyForTypedGettersAndExplicitVariantAccessors() throws Exception {
        var data = analyzeAccessorSource("""
                class_name AccessorReturns
                extends RefCounted
                var i: int:
                    get:
                        pass
                var v: Variant:
                    get:
                        if true:
                            return
                var complete: Variant:
                    get:
                        return
                var weak:
                    get:
                        pass
                var initialized = 1:
                    get:
                        pass
                var named: Variant: get = read_value, set = write_value
                func read_value() -> Variant:
                    pass
                func write_value(value: Variant) -> Variant:
                    pass
                var implicit: int: get = implicit_read, set = implicit_write
                func implicit_read():
                    pass
                func implicit_write(value: int):
                    pass
                func ordinary() -> Variant:
                    var cb := func() -> Variant:
                        pass
                """);
        var root = data.sourceUnits().getFirst().ast();
        var expected = List.of(findVariable(root, "i").accessors().getFirst(), findVariable(root, "v").accessors().getFirst(),
                findFunction(root, "read_value"), findFunction(root, "write_value"));
        assertCallableErrors(data, expected, "Not all code paths return a value.");
    }

    @Test
    void checksVariantAndSuspensionOncePerActualImplementationAfterTheFixedPoint() throws Exception {
        var data = analyzeAccessorSource("""
                class_name AccessorSuspension
                extends RefCounted
                class Base:
                    signal tick
                    var x: Variant: get = read_value, set = put
                    var y: Variant: get = read_value, set = put
                    func read_value() -> Variant:
                        return await delayed()
                    func delayed() -> int:
                        return await later()
                    func later() -> int:
                        var ignored = await tick
                        return 1
                    func put(v: Variant) -> Variant:
                        return v
                class Child extends Base:
                    func read_value() -> Variant:
                        pass
                    func put(v: Variant) -> Variant:
                        var ignored = await tick
                        return v
                """);
        var root = data.sourceUnits().getFirst().ast();
        var base = findNode(root, ClassDeclaration.class, c -> c.name().equals("Base"));
        var child = findNode(root, ClassDeclaration.class, c -> c.name().equals("Child"));
        var diagnostics = data.diagnostics().asList();
        assertEquals(3, diagnostics.size(), diagnostics::toString);
        assertEquals(List.of("Property accessors cannot suspend.", "Not all code paths return a value.",
                "Property accessors cannot suspend."), diagnostics.stream().map(FrontendDiagnostic::message).toList());
        assertEquals(Stream.of(findFunction(base, "read_value"), findFunction(child, "read_value"), findFunction(child, "put"))
                        .map(node -> FrontendRange.fromAstRange(node.range())).toList(),
                diagnostics.stream().map(FrontendDiagnostic::range).toList());
        assertTrue(diagnostics.stream().allMatch(error -> error.category().equals("sema.type_check")));
    }

    @Test
    void distinguishesSuspensionFromRedundantAwaitAndAsyncLambdaConstruction() throws Exception {
        var data = analyzeAccessorSource("""
                class_name InlineSuspension
                extends RefCounted
                signal tick
                var x: int:
                    get:
                        var callback := func() -> int:
                            var resumed = await tick
                            return x
                        return x
                    set(v):
                        var resumed = await tick
                        x = v
                static var y: int:
                    set(v):
                        y = await abs(v)
                static var z: int:
                    set(v):
                        z = await absi(v)
                """);
        var root = data.sourceUnits().getFirst().ast();
        assertEquals(1, data.coroutineLambdaOwners().size());
        assertEquals(1, diagnosticsByCategory(data.diagnostics(), "sema.redundant_await").size());
        assertCallableErrors(data, List.of(findVariable(root, "x").accessors().getLast(),
                findVariable(root, "y").accessors().getFirst()), "Property accessors cannot suspend.");
    }

    private static FrontendAnalysisData analyzeAccessorSource(String source) throws Exception {
        var manager = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "accessor_body.gd"), source, manager);
        assertTrue(manager.isEmpty(), manager.snapshot()::toString);
        return new FrontendSemanticAnalyzer().analyze(FrontendModule.singleUnit("test_module", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), manager);
    }

    private static void assertCallableErrors(FrontendAnalysisData data, List<? extends Node> owners, String message) {
        var expected = owners.stream().map(node -> FrontendDiagnostic.error("sema.type_check", message,
                FrontendDiagnostic.sourcePathText(data.sourceUnits().getFirst().path()),
                FrontendRange.fromAstRange(node.range()))).toList();
        assertEquals(expected, data.diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR).toList());
    }

    private static void assertMissingReturns(String source, List<String> names) throws Exception {
        var diagnostics = new DiagnosticManager();
        var path = Path.of("tmp", "return_paths.gd");
        var unit = new GdScriptParserService().parseUnit(path, source, diagnostics);
        assertTrue(diagnostics.isEmpty(), diagnostics.snapshot()::toString);
        var data = new FrontendSemanticAnalyzer().analyzeForCompile(FrontendModule.singleUnit("test_module", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics);
        var expected = names.stream().map(name -> FrontendDiagnostic.error(
                "sema.type_check", "Not all code paths return a value.", FrontendDiagnostic.sourcePathText(path),
                FrontendRange.fromAstRange(findFunction(unit.ast(), name).range())
        )).toList();
        assertEquals(expected, data.diagnostics().asList());
    }

    @Test
    void analyzeRejectsBareReturnInLambdaWithDeclaredReturnType() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_bare_return.gd", """
                class_name TypeCheckLambdaBareReturn
                extends RefCounted
                
                func ping():
                    var cb := func() -> int:
                        return
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size(), typeCheckDiagnostics::toString);
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("Bare 'return' is only allowed"));
    }

    @Test
    void analyzeAcceptsLambdaReturnMatchingDeclaredReturnType() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_return_ok.gd", """
                class_name TypeCheckLambdaReturnOk
                extends RefCounted
                
                func ping():
                    var cb := func() -> int:
                        return 1
                    var plain := func():
                        return
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        ).isEmpty());
    }

    @Test
    void analyzeKeepsUnrecordedPropertyInitializerLambdaBodiesOutsideTypeCheckSurface() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_unwalked.gd", """
                class_name TypeCheckLambdaUnwalked
                extends RefCounted
                
                var prop = func():
                    var hidden_bad: int = "text"
                
                func ping():
                    pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        // Property-initializer lambdas stay unrecorded, so their bodies have no published facts
        // and type-check must not descend into them. Match-section lambdas are now recorded.
        assertTrue(diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        ).isEmpty());
    }

    @Test
    void analyzeWalksRecordedMatchSectionLambdaBodies() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_lambda_in_match.gd", """
                class_name TypeCheckLambdaInMatch
                extends RefCounted
                
                func ping(choice):
                    match choice:
                        0:
                            var in_match = func():
                                var match_bad: int = "text"
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertEquals(1, diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        ).size());
    }

    @Test
    void analyzeReportsHardInvalidCastInMatchSubjectAndExpressionPattern() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_match_cast.gd", """
                class_name TypeCheckMatchCast
                extends RefCounted
                
                func ping(value: int, other: int):
                    match value as Node:
                        1:
                            pass
                    match other:
                        other as Node:
                            pass
                        2:
                            var later := other
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(2, diagnostics.size(), diagnostics::toString);
        assertTrue(diagnostics.stream().allMatch(diagnostic -> diagnostic.message().contains("Invalid cast")));
        var later = findNode(
                findFunction(preparedInput.unit().ast(), "ping"),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("later")
        );
        assertNotNull(preparedInput.analysisData().slotTypes().get(later));
    }

    @Test
    void analyzeChecksPropertyInitializersAgainstPublishedSkeletonSlotsAndWarnsForMissingExplicitTypes()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_property_compatibility.gd", """
                class_name TypeCheckPropertyCompatibility
                extends RefCounted
                
                class Worker:
                    static func make():
                        return "value"
                
                    static func make_count():
                        return 1
                
                var accepts_variant: Variant = 1
                var accepts_variant_source: int = Worker.make_count()
                var wrong_type: int = "x"
                var inferred_int := 1
                var missing_type = 1
                var inferred_dynamic := Worker.make().length
                var skipped_blocked := self.payload
                var skipped_deferred: int = 1 + 2
                var skipped_failed: int = Worker
                var skipped_failed_hint = Worker
                var skipped_deferred_hint := 1 + 2
                var skipped_unsupported: int = Worker.VALUE
                static var blocked_field: int = self.payload
                var payload: int = 1
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "accepts_variant_source", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.BLOCKED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_blocked", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_deferred", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_failed", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_failed_hint", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_deferred_hint", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.UNSUPPORTED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_unsupported", preparedInput).status()
        );

        var diagnostics = preparedInput.diagnosticManager().snapshot();
        var typeCheckDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_check");
        assertEquals(1, typeCheckDiagnostics.size());
        var typeCheckDiagnostic = typeCheckDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, typeCheckDiagnostic.severity());
        assertTrue(typeCheckDiagnostic.message().contains("wrong_type"));
        assertTrue(typeCheckDiagnostic.message().contains("String"));
        assertTrue(typeCheckDiagnostic.message().contains("int"));
        assertEquals(
                FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_property_compatibility.gd")),
                typeCheckDiagnostic.sourcePath()
        );
        assertNotNull(typeCheckDiagnostic.range());

        var typeHintDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_hint");
        assertEquals(4, typeHintDiagnostics.size());
        assertTrue(typeHintDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.WARNING
                        && Objects.equals(
                        FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_property_compatibility.gd")),
                        diagnostic.sourcePath()
                )
                        && diagnostic.range() != null
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("inferred_int")
                        && diagnostic.message().contains("':='")
                        && diagnostic.message().contains(": int")
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("missing_type")
                        && diagnostic.message().contains("no explicit type")
                        && diagnostic.message().contains(": int")
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("inferred_dynamic")
                        && diagnostic.message().contains("':='")
                        && diagnostic.message().contains(": Variant")
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("skipped_deferred_hint")
                        && diagnostic.message().contains("':='")
                        && diagnostic.message().contains(": int")
        ));

        var topLevelClass = preparedInput.analysisData().moduleSkeleton().sourceClassRelations().getFirst().classDef();
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "inferred_int").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "missing_type").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "inferred_dynamic").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "skipped_blocked").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "skipped_failed_hint").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "skipped_deferred_hint").getType());
    }

    @Test
    void analyzeChecksOnreadyGetNodeInitializerAgainstDeclaredSlotType() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_onready_get_node.gd", """
                class_name TypeCheckOnreadyGetNode
                extends Node
                
                @onready var child: Node = $Child
                @onready var holder: Object = $Child
                @onready var camera: Camera3D = $Camera
                @onready var camera_cast: Camera3D = $Camera as Camera3D
                @onready var inferred = $Child
                @onready var inferred_typed := $Child
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        for (var name : List.of("child", "holder", "camera", "camera_cast", "inferred", "inferred_typed")) {
            assertEquals(
                    FrontendExpressionTypeStatus.RESOLVED,
                    requireInitializerType(preparedInput.unit().ast(), name, preparedInput).status(),
                    name
            );
        }

        var diagnostics = preparedInput.diagnosticManager().snapshot();
        // The stable `Node` fact now reaches slot compatibility: an `Object` slot accepts it
        // as an ordinary upcast, assigning it to a `Camera3D` slot is an ordinary type error
        // with no path-based downcast, while the explicit `as Camera3D` form stays clean.
        var typeCheckDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_check");
        assertEquals(1, typeCheckDiagnostics.size());
        var typeCheckDiagnostic = typeCheckDiagnostics.getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, typeCheckDiagnostic.severity());
        assertTrue(typeCheckDiagnostic.message().contains("camera"));
        assertTrue(typeCheckDiagnostic.message().contains("Node"));
        assertTrue(typeCheckDiagnostic.message().contains("Camera3D"));

        var typeHintDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_hint");
        assertEquals(2, typeHintDiagnostics.size());
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("'inferred'") && diagnostic.message().contains(": Node")
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("'inferred_typed'") && diagnostic.message().contains(": Node")
        ));

        var topLevelClass = preparedInput.analysisData().moduleSkeleton().sourceClassRelations().getFirst().classDef();
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "inferred").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "inferred_typed").getType());
    }

    /// Static `:=` follows the instance-property contract exactly: no inference, `Variant`
    /// metadata, and a `sema.type_hint` warning asking for an explicit type. An explicitly typed
    /// static property produces no hint.
    @Test
    void analyzeWarnsForStaticPropertyInferredTypeHintsWithoutRewritingMetadata() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_static_property_hint.gd", """
                class_name TypeCheckStaticPropertyHint
                extends RefCounted
                
                static var inferred_static := 1
                static var missing_static = 2
                static var typed_static: int = 3
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = preparedInput.diagnosticManager().snapshot();
        var typeHintDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_hint");
        assertEquals(2, typeHintDiagnostics.size());
        assertTrue(typeHintDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.WARNING && diagnostic.range() != null
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("inferred_static")
                        && diagnostic.message().contains("':='")
                        && diagnostic.message().contains(": int")
        ));
        assertTrue(typeHintDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("missing_static")
                        && diagnostic.message().contains("no explicit type")
                        && diagnostic.message().contains(": int")
        ));
        assertTrue(typeHintDiagnostics.stream().noneMatch(diagnostic ->
                diagnostic.message().contains("typed_static")
        ));

        var topLevelClass = preparedInput.analysisData().moduleSkeleton().sourceClassRelations().getFirst().classDef();
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "inferred_static").getType());
        assertEquals(GdVariantType.VARIANT, findPropertyDef(topLevelClass, "missing_static").getType());
        assertTrue(findPropertyDef(topLevelClass, "inferred_static").isStatic());
        assertTrue(findPropertyDef(topLevelClass, "missing_static").isStatic());
    }

    @Test
    void analyzeAcceptsOnlySameDimensionVectoriToVectorInitializerBoundaries() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_vector_initializer_compatibility.gd", """
                class_name TypeCheckVectorInitializerCompatibility
                extends RefCounted
                
                var accepted_property: Vector3 = Vector3i(1, 2, 3)
                var rejected_property_reverse: Vector3i = Vector3(1.0, 2.0, 3.0)
                var rejected_property_dimension: Vector2 = Vector3i(1, 2, 3)
                
                func ping() -> void:
                    var accepted_local: Vector3 = Vector3i(4, 5, 6)
                    var rejected_local_reverse: Vector3i = Vector3(4.0, 5.0, 6.0)
                    var rejected_local_dimension: Vector2 = Vector3i(4, 5, 6)
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "accepted_property", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "accepted_local", preparedInput).status()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(4, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && Objects.equals(
                        FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_vector_initializer_compatibility.gd")),
                        diagnostic.sourcePath()
                )
                        && diagnostic.range() != null
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_property_reverse")
                        && diagnostic.message().contains("Vector3")
                        && diagnostic.message().contains("Vector3i")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_property_dimension")
                        && diagnostic.message().contains("Vector3i")
                        && diagnostic.message().contains("Vector2")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_local_reverse")
                        && diagnostic.message().contains("Vector3")
                        && diagnostic.message().contains("Vector3i")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_local_dimension")
                        && diagnostic.message().contains("Vector3i")
                        && diagnostic.message().contains("Vector2")
        ));
    }

    @Test
    void analyzeAcceptsStringFamilyBoundariesAtOrdinaryTypeCheckSlots() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_string_family_boundaries.gd", """
                class_name TypeCheckStringFamilyBoundaries
                extends RefCounted
                
                var accepted_property_name: StringName = ""
                var accepted_property_text: String = &"property_text"
                var rejected_property: int = &"not_an_int"
                
                func ping(text: String, name: StringName) -> void:
                    var accepted_local_name: StringName = text
                    var accepted_local_text: String = name
                    var rejected_local: int = text
                    name = text
                    text = name
                
                func return_name(text: String) -> StringName:
                    return text
                
                func return_text(name: StringName) -> String:
                    return name
                
                func reject_return(text: String) -> int:
                    return text
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "accepted_property_name", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "accepted_property_text", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "accepted_local_name", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(pingFunction.body().statements(), "accepted_local_text", preparedInput).status()
        );
        var assignments = findNodes(pingFunction, AssignmentExpression.class, _ -> true);
        for (var assignment : assignments) {
            assertEquals(
                    FrontendExpressionTypeStatus.RESOLVED,
                    Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(assignment)).status()
            );
        }

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(3, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && Objects.equals(
                        FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_string_family_boundaries.gd")),
                        diagnostic.sourcePath()
                )
                        && diagnostic.range() != null
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_property")
                        && diagnostic.message().contains("StringName")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("rejected_local")
                        && diagnostic.message().contains("String")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'String'")
                        && diagnostic.message().contains("int")
        ));
    }

    @Test
    void analyzeSkipsInheritedPropertyInitializerBoundaryDiagnosticsOwnedByUpstreamPhases()
            throws Exception {
        var preparedInput = prepareTypeCheckInput(
                "type_check_inherited_property_initializer_boundary.gd",
                """
                        class_name TypeCheckInheritedPropertyInitializerBoundary
                        extends PropertyInitializerBase
                        
                        var skipped_blocked: int = payload
                        static var skipped_unsupported: int = PropertyInitializerBase.read()
                        static var allowed_helper: int = PropertyInitializerBase.helper()
                        """,
                FrontendAnalyzerTestRegistrySupport.registryWithInheritedPropertyInitializerBase()
        );

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertEquals(
                FrontendExpressionTypeStatus.BLOCKED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_blocked", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.UNSUPPORTED,
                requireInitializerType(preparedInput.unit().ast(), "skipped_unsupported", preparedInput).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                requireInitializerType(preparedInput.unit().ast(), "allowed_helper", preparedInput).status()
        );
        assertEquals(
                "int",
                Objects.requireNonNull(
                                requireInitializerType(preparedInput.unit().ast(), "allowed_helper", preparedInput)
                                        .publishedType()
                        )
                        .getTypeName()
        );
        assertTrue(diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        ).isEmpty());
    }

    @Test
    void analyzeChecksReturnCompatibilityAgainstPublishedCallableSlotsAndSkipsUnstableReturnValues()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_return_compatibility.gd", """
                class_name TypeCheckReturnCompatibility
                extends RefCounted
                
                class Worker:
                    pass
                
                func accepts_variant_expr() -> Variant:
                    return 1
                
                func accepts_variant_bare() -> Variant:
                    return
                
                func accepts_weak_bare():
                    return
                
                func accepts_exact_variant_source(value: Variant) -> int:
                    return value
                
                func accepts_dynamic_variant_source(worker) -> int:
                    return worker.ping().length
                
                func accepts_primitive_float_boundary() -> float:
                    return 1
                
                func rejects_bare() -> int:
                    return
                
                func rejects_object_bare() -> Object:
                    return
                
                func rejects_type() -> int:
                    return "x"
                
                func rejects_primitive_narrowing() -> int:
                    return 1.0
                
                func skips_failed() -> int:
                    return Worker
                
                func skips_deferred() -> int:
                    return 1 + 2
                
                func rejects_void_value() -> void:
                    return 1
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = preparedInput.diagnosticManager().snapshot();
        var typeCheckDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_check");
        assertEquals(5, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && Objects.equals(
                        FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_return_compatibility.gd")),
                        diagnostic.sourcePath()
                )
                        && diagnostic.range() != null
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Bare 'return'")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Bare 'return'")
                        && diagnostic.message().contains("Object")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'String'")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'float'")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("returns 'void'")
                        && diagnostic.message().contains("return expr")
        ));
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "accepts_exact_variant_source"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.DYNAMIC,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "accepts_dynamic_variant_source"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "accepts_primitive_float_boundary"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );

        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "skips_failed"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "skips_deferred"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );
    }

    @Test
    void analyzeAcceptsOnlySameDimensionVectoriToVectorReturnBoundaries() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_vector_return_compatibility.gd", """
                class_name TypeCheckVectorReturnCompatibility
                extends RefCounted
                
                func accepts_vector_widening(value: Vector3i) -> Vector3:
                    return value
                
                func rejects_reverse(value: Vector3) -> Vector3i:
                    return value
                
                func rejects_wrong_dimension(value: Vector2i) -> Vector3:
                    return value
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(
                                findNode(findFunction(preparedInput.unit().ast(), "accepts_vector_widening"),
                                        ReturnStatement.class,
                                        _ -> true).value()
                        )
                ).status()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(2, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                        && Objects.equals(
                        FrontendDiagnostic.sourcePathText(Path.of("tmp", "type_check_vector_return_compatibility.gd")),
                        diagnostic.sourcePath()
                )
                        && diagnostic.range() != null
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'Vector3'")
                        && diagnostic.message().contains("Vector3i")
        ));
        assertTrue(typeCheckDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'Vector2i'")
                        && diagnostic.message().contains("Vector3")
        ));
    }

    @Test
    void analyzeAcceptsNullAtObjectInitializerAndReturnBoundariesButKeepsNilToScalarRejected()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_null_object_boundaries.gd", """
                class_name TypeCheckNullObjectBoundaries
                extends RefCounted
                
                var accepted_obj: Object = null
                var rejected_int: int = null
                
                func ping() -> void:
                    var local_obj: Object = null
                    var local_i: int = null
                
                func ret_obj() -> Object:
                    return null
                
                func ret_int() -> int:
                    return null
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(3, diagnostics.size());
        assertTrue(diagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Property 'rejected_int'")
                        && diagnostic.message().contains("Nil")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(diagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Local variable 'local_i'")
                        && diagnostic.message().contains("Nil")
                        && diagnostic.message().contains("int")
        ));
        assertTrue(diagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("Return value type 'Nil'")
                        && diagnostic.message().contains("int")
        ));
    }

    @Test
    void analyzeReportsTypeMismatchWhenVoidUtilityFeedsTypedInitializerInsteadOfCrashing()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_void_utility_initializer.gd", """
                class_name TypeCheckVoidUtilityInitializer
                extends RefCounted
                
                func ping(value):
                    var strict_value: int = print(value)
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var strictValueType = requireInitializerType(
                pingFunction.body().statements(),
                "strict_value",
                preparedInput
        );
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, strictValueType.status());
        assertEquals(GdVoidType.VOID, strictValueType.publishedType());

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("strict_value"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("void"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("int"));
    }

    @Test
    void analyzeReportsTypeMismatchWhenVoidSignalEmitFeedsTypedInitializer()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_void_signal_emit_initializer.gd", """
                class_name TypeCheckVoidSignalEmitInitializer
                extends Node
                
                func ping(sig: Signal):
                    var unused: int = sig.emit()
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var unusedType = requireInitializerType(
                pingFunction.body().statements(),
                "unused",
                preparedInput
        );
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, unusedType.status());
        assertEquals(GdVoidType.VOID, unusedType.publishedType());

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("unused"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("void"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("int"));
    }

    @Test
    void analyzeRequiresStableConditionFactsButDoesNotEnforceStrictBoolConditionSlots()
            throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_condition_contract.gd", """
                class_name TypeCheckConditionContract
                extends RefCounted
                
                class Worker:
                    pass
                
                func ping(payload):
                    assert(payload, "variant condition remains source-valid")
                    if 1:
                        pass
                    elif payload:
                        pass
                    while payload:
                        pass
                    if 1 + 2:
                        pass
                    if payload and 1:
                        pass
                    if payload or 0:
                        pass
                    if !true:
                        pass
                    if not payload:
                        pass
                    if Worker:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = preparedInput.diagnosticManager().snapshot();
        var typeCheckDiagnostics = diagnosticsByCategory(diagnostics, "sema.type_check");
        assertTrue(typeCheckDiagnostics.isEmpty());

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var ifStatements = findNodes(
                pingFunction,
                IfStatement.class,
                _ -> true
        );
        var whileStatement = findNode(
                pingFunction,
                WhileStatement.class,
                _ -> true
        );
        var firstIf = ifStatements.getFirst();
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(firstIf.condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(
                        preparedInput.analysisData().expressionTypes().get(firstIf.elifClauses().getFirst().condition())
                ).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(whileStatement.condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(1).condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(2).condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(3).condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(4).condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.DYNAMIC,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(5).condition())).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                Objects.requireNonNull(preparedInput.analysisData().expressionTypes().get(ifStatements.get(6).condition())).status()
        );
    }

    @Test
    void analyzeFailsFastWhenConditionFactLeaksCompilerOnlyType() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_compiler_only_condition.gd", """
                class_name TypeCheckCompilerOnlyCondition
                extends RefCounted
                
                func ping():
                    if 1:
                        pass
                """);
        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var ifStatement = findNode(
                pingFunction,
                IfStatement.class,
                _ -> true
        );
        preparedInput.analysisData().expressionTypes().put(
                ifStatement.condition(),
                FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
        );

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend condition fact"));
    }

    @Test
    void analyzeFailsFastWhenForIterationPlanIsNotPublished() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_missing_iteration_plan.gd", """
                class_name ForMissingIterationPlan
                extends RefCounted
                
                func ping():
                    for i in range(3):
                        pass
                """);
        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var forStatement = findNode(pingFunction, ForStatement.class, _ -> true);
        preparedInput.analysisData().forIterationPlans().remove(forStatement);

        var failure = assertThrows(
                IllegalStateException.class,
                () -> new FrontendTypeCheckAnalyzer().analyze(
                        preparedInput.classRegistry(),
                        preparedInput.analysisData(),
                        preparedInput.diagnosticManager()
                )
        );

        assertTrue(failure.getMessage().contains("for-in iteration plan has not been published"));
    }

    @Test
    void analyzeReportsRangeArityDiagnosticsForEmptyAndOverflowingRange() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_range_arity.gd", """
                class_name ForRangeArity
                extends RefCounted
                
                func ping():
                    for i in range():
                        pass
                    for j in range(1, 2, 3, 4):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(2, diagnostics.size());
        assertTrue(diagnostics.getFirst().message().contains("range(...) expects between 1 and 3 arguments but got 0"));
        assertTrue(diagnostics.get(1).message().contains("range(...) expects between 1 and 3 arguments but got 4"));
    }

    @Test
    void analyzeAcceptsValidRangeArityAndZeroStepWithoutDiagnostic() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_range_valid_arity.gd", """
                class_name ForRangeValidArity
                extends RefCounted
                
                func ping():
                    for a in range(3):
                        pass
                    for b in range(1, 3):
                        pass
                    for c in range(2, 8, 2):
                        pass
                    for d in range(1, 2, 0):
                        pass
                    for e in range(8, 2, -2):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());
    }

    @Test
    void analyzeAcceptsDynamicIntegerRangeBoundaries() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_range_dynamic_bounds.gd", """
                class_name ForRangeDynamicBounds
                extends RefCounted
                
                func ping():
                    var start: int = 1
                    var end: int = 5
                    var step: int = 2
                    for a in range(start, end):
                        pass
                    for b in range(1, end):
                        pass
                    for c in range(start, end, step):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());
    }

    @Test
    void analyzeReportsRangeArgumentThatCannotEnterIntSlotAtArgumentPosition() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_range_bad_argument.gd", """
                class_name ForRangeBadArgument
                extends RefCounted
                
                func ping():
                    var end: String = "x"
                    var step: String = "y"
                    for a in range("literal"):
                        pass
                    for b in range(1, end):
                        pass
                    for c in range(1, 5, step):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(3, diagnostics.size());
        assertTrue(diagnostics.getFirst().message().contains("range(...) argument #1 type 'String' is not assignable to 'int'"));
        assertTrue(diagnostics.get(1).message().contains("range(...) argument #2 type 'String' is not assignable to 'int'"));
        assertTrue(diagnostics.get(2).message().contains("range(...) argument #3 type 'String' is not assignable to 'int'"));
    }

    @Test
    void analyzeDoesNotReportUnsupportedForGenericVariantRoute() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_generic_route.gd", """
                class_name ForGenericRoute
                extends RefCounted
                
                func ping(values):
                    for item in values:
                        pass
                    for f in 2.2:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var forStatements = findNodes(pingFunction, ForStatement.class, _ -> true);
        assertEquals(2, forStatements.size());
        var firstPlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.getFirst())
        );
        var secondPlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.get(1))
        );
        assertEquals(FrontendForIterationRoute.GENERIC_VARIANT, firstPlan.route());
        assertEquals(FrontendForIterationRoute.FLOAT_SHORTHAND, secondPlan.route());
        assertSame(GdVariantType.VARIANT, firstPlan.exposedIteratorType());
        assertEquals("float", secondPlan.semanticElementType().getTypeName());
        assertEquals("float", secondPlan.exposedIteratorType().getTypeName());
    }

    @Test
    void analyzeAcceptsCompatibleExplicitIteratorTypeUsingSemanticElementType() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_iterator_compatible.gd", """
                class_name ForIteratorCompatible
                extends RefCounted
                
                func ping():
                    for i: float in range(3):
                        pass
                    for j: int in range(3):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var forStatements = findNodes(pingFunction, ForStatement.class, _ -> true);
        var floatPlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.getFirst())
        );
        assertEquals("float", floatPlan.exposedIteratorType().getTypeName());
        assertEquals("int", floatPlan.semanticElementType().getTypeName());
        var intPlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.get(1))
        );
        assertEquals("int", intPlan.exposedIteratorType().getTypeName());
    }

    @Test
    void analyzeRejectsExplicitIteratorTypeThatCannotReceiveElement() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_iterator_incompatible.gd", """
                class_name ForIteratorIncompatible
                extends RefCounted
                
                func ping():
                    for i: String in range(3):
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.getFirst().message()
                .contains("for-in iterator declared type 'String' cannot receive iterated element type 'int'"));
    }

    @Test
    void analyzeReportsNonIterableHardTypesAtTypeCheckBoundary() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_non_iterable_hard_types.gd", """
                class_name ForNonIterableHardTypes
                extends RefCounted
                
                func ping(callable: Callable, signal_value: Signal, rid: RID, string_name: StringName,
                        node_path: NodePath, vector4: Vector4, rect2: Rect2):
                    for item in true:
                        pass
                    for item in callable:
                        pass
                    for item in signal_value:
                        pass
                    for item in rid:
                        pass
                    for item in string_name:
                        pass
                    for item in node_path:
                        pass
                    for item in vector4:
                        pass
                    for item in rect2:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(8, diagnostics.size());
        for (var typeName : List.of("bool", "Callable", "Signal", "RID", "StringName", "NodePath", "Vector4", "Rect2")) {
            assertTrue(diagnostics.stream().anyMatch(diagnostic -> diagnostic.message()
                    .equals("Unable to iterate on value of type \"" + typeName + "\"")));
        }
    }

    @Test
    void analyzeKeepsVariantAndUnresolvedIterableDiagnosticsWithTheirUpstreamOwners() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_dynamic_or_unresolved.gd", """
                class_name ForDynamicOrUnresolved
                extends RefCounted
                
                func ping(values: Variant):
                    for value in values:
                        pass
                    for missing_value in missing_iterable:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());
        assertTrue(preparedInput.diagnosticManager().snapshot().asList().stream()
                .anyMatch(diagnostic -> diagnostic.message().contains("missing_iterable")));
    }

    @Test
    void analyzeStillTraversesBodyAfterNonIterableDiagnostic() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_non_iterable_body.gd", """
                class_name ForNonIterableBody
                extends RefCounted
                
                func ping():
                    for item in true:
                        var invalid: int = "bad"
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(2, diagnostics.size());
        assertTrue(diagnostics.stream().anyMatch(diagnostic -> diagnostic.message()
                .equals("Unable to iterate on value of type \"bool\"")));
        assertTrue(diagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("Local variable 'invalid'")));
    }

    @Test
    void analyzeExplicitIteratorTypeUsesTypedContainerSemanticElement() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_typed_container_iterator.gd", """
                class_name ForTypedContainerIterator
                extends RefCounted
                
                func ping(values: Array[int]):
                    for item: String in values:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.getFirst().message()
                .contains("for-in iterator declared type 'String' cannot receive iterated element type 'int'"));
    }

    @Test
    void analyzeRejectsExplicitIteratorTypeAgainstStringSemanticElement() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_string_iterator_type.gd", """
                class_name ForStringIteratorType
                extends RefCounted
                
                func ping():
                    for item: float in "abc":
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.getFirst().message()
                .contains("for-in iterator declared type 'float' cannot receive iterated element type 'String'"));
    }

    @Test
    void analyzeNonIterableExplicitIteratorDoesNotAddFallbackConversionDiagnostic() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_non_iterable_explicit_iterator.gd", """
                class_name ForNonIterableExplicitIterator
                extends RefCounted
                
                func ping():
                    for item: String in true:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertEquals("Unable to iterate on value of type \"bool\"", diagnostics.getFirst().message());
    }

    @Test
    void analyzeExplicitVariantIteratorKeepsVariantSlotAcrossRoutes() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_explicit_variant_iterator.gd", """
                class_name ForExplicitVariantIterator
                extends RefCounted
                
                func ping(values: Variant):
                    var limit := 3
                    for range_item: Variant in range(3):
                        pass
                    for shorthand_item: Variant in limit:
                        pass
                    for dynamic_item: Variant in values:
                        pass
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());
        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var forStatements = findNodes(pingFunction, ForStatement.class, _ -> true);
        assertEquals(3, forStatements.size());
        for (var forStatement : forStatements) {
            var plan = Objects.requireNonNull(preparedInput.analysisData().forIterationPlans().get(forStatement));
            assertSame(GdVariantType.VARIANT, plan.exposedIteratorType());
            assertSame(GdVariantType.VARIANT, preparedInput.analysisData().slotTypes().get(forStatement));
        }
    }

    @Test
    void analyzeTypeChecksForBodyOrdinaryLocalInitializer() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_body_local_initializer.gd", """
                class_name ForBodyLocalInitializer
                extends RefCounted
                
                func ping(values):
                    for item in values:
                        var value: int = "invalid"
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.getFirst().message().contains("Local variable 'value'"));
        assertTrue(diagnostics.getFirst().message().contains("not assignable to declared slot type 'int'"));
    }

    @Test
    void analyzeConsumesStringFormatTypedFactsAcrossInitializerConditionAndReturn() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_string_format.gd", """
                class_name TypeCheckStringFormat
                extends RefCounted
                
                func render(value: Variant) -> String:
                    var text: String = "value=%s" % value
                    if "%s" % value:
                        return text
                    return "%d" % 1
                
                func reject(value: Variant) -> void:
                    var wrong: int = "%s" % value
                """);

        // The `%` initializer publishes a resolved String fact that downstream consumers use.
        var renderFunction = findFunction(preparedInput.unit().ast(), "render");
        var textInit = requireInitializerType(renderFunction.body().statements(), "text", preparedInput);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, textInit.status());
        assertEquals("String", textInit.publishedType().getTypeName());

        // The condition root is the `%` expression itself, so type-check consumes its String fact.
        var condition = findNodes(renderFunction, IfStatement.class, _ -> true).getFirst().condition();
        var conditionFact = preparedInput.analysisData().expressionTypes().get(condition);
        assertNotNull(conditionFact);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, conditionFact.status());
        assertEquals("String", conditionFact.publishedType().getTypeName());

        // Initializer/condition/return consumption of the String result raises no findings in the
        // legal function; assigning the String result to an int slot is rejected exactly once.
        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var typeCheckDiagnostics = diagnosticsByCategory(
                preparedInput.diagnosticManager().snapshot(),
                "sema.type_check"
        );
        assertEquals(1, typeCheckDiagnostics.size());
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("Local variable 'wrong'"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("not assignable to declared slot type 'int'"));
        assertTrue(typeCheckDiagnostics.getFirst().message().contains("String"));
    }

    @Test
    void analyzeTypeChecksNestedForBodiesWithoutMaskingInnerErrors() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_nested_body.gd", """
                class_name ForNestedBody
                extends RefCounted
                
                func ping(values):
                    for i in values:
                        var outer_bad: int = "outer"
                        for j in values:
                            var inner_bad: int = "inner"
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(2, diagnostics.size());
        assertTrue(diagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("outer_bad")));
        assertTrue(diagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("inner_bad")));
    }

    @Test
    void analyzeTypeChecksForBodyReturnStatement() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_body_return.gd", """
                class_name ForBodyReturn
                extends RefCounted
                
                func ping() -> int:
                    for i in range(3):
                        return "not int"
                    return 0
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var diagnostics = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check");
        assertEquals(1, diagnostics.size());
        assertTrue(diagnostics.getFirst().message().contains("Return value type"));
    }

    @Test
    void analyzeRangeAndIntShorthandRoutesRefineIteratorToInt() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_route_refinement.gd", """
                class_name ForRouteRefinement
                extends RefCounted
                
                func ping():
                    var limit := 3
                    for i in range(3):
                        var x := i + 1
                    for k in limit:
                        var y := k + 1
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        assertTrue(diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.type_check").isEmpty());

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var forStatements = findNodes(pingFunction, ForStatement.class, _ -> true);
        assertEquals(2, forStatements.size());
        var rangePlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.getFirst())
        );
        var shorthandPlan = Objects.requireNonNull(
                preparedInput.analysisData().forIterationPlans().get(forStatements.get(1))
        );
        assertEquals(FrontendForIterationRoute.RANGE_CALL, rangePlan.route());
        assertEquals(FrontendForIterationRoute.INT_SHORTHAND, shorthandPlan.route());
        assertSame(GdIntType.INT, preparedInput.analysisData().slotTypes().get(forStatements.getFirst()));
        assertSame(GdIntType.INT, preparedInput.analysisData().slotTypes().get(forStatements.get(1)));
    }

    @Test
    void analyzeKeepsUpstreamAssignmentAndCallBoundaryDiagnosticsInBareRangeForBody() throws Exception {
        var preparedInput = prepareTypeCheckInput("for_body_upstream_boundary.gd", """
                class_name ForBodyUpstreamBoundary
                extends RefCounted
                
                func ping():
                    for i in range(3):
                        undeclared_target = 1
                        some_undefined_callable()
                """);

        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                preparedInput.diagnosticManager()
        );

        var bindingErrors = diagnosticsByCategory(preparedInput.diagnosticManager().snapshot(), "sema.binding");
        assertTrue(
                bindingErrors.stream().anyMatch(diagnostic -> diagnostic.message().contains("undeclared_target")),
                "upstream assignment boundary diagnostic expected in bare-range for body"
        );
        assertTrue(
                bindingErrors.stream().anyMatch(diagnostic -> diagnostic.message().contains("some_undefined_callable")),
                "upstream call boundary diagnostic expected in bare-range for body"
        );
    }

    private static void assertEvent(
            @NotNull ProbeEvent event,
            @NotNull String expectedKind,
            @NotNull String expectedName,
            @NotNull String expectedCurrentClassName,
            @Nullable String expectedReturnTypeName,
            @NotNull ResolveRestriction expectedRestriction,
            boolean expectedStaticContext,
            int expectedDepth,
            @Nullable String expectedPropertyInitializerName
    ) {
        assertEquals(expectedKind, event.kind());
        assertEquals(expectedName, event.name());
        assertEquals(expectedCurrentClassName, event.currentClassName());
        assertEquals(expectedReturnTypeName, event.currentReturnTypeName());
        assertEquals(expectedRestriction, event.restriction());
        assertEquals(expectedStaticContext, event.staticContext());
        assertEquals(expectedDepth, event.executableBodyDepth());
        assertEquals(expectedPropertyInitializerName, event.propertyInitializerName());
    }

    @Test
    void analyzeReportsContainerLiteralElementRejectAndDuplicateKeyFromPlan() throws Exception {
        var preparedInput = prepareTypeCheckInput("type_check_container_literal_plan.gd", """
                class_name TypeCheckContainerLiteralPlan
                extends RefCounted
                
                func ping():
                    var bad: Array[String] = [1]
                    var badValue: Dictionary[String, String] = {"x": 1234}
                    var dup: Dictionary = {"x": 1, "x": 2}
                    var ok: Array[int] = [1, 2]
                """);

        // Shared semantic already ran inside prepareTypeCheckInput; re-run only type-check for isolation.
        var typeCheckOnly = new DiagnosticManager();
        new FrontendTypeCheckAnalyzer().analyze(
                preparedInput.classRegistry(),
                preparedInput.analysisData(),
                typeCheckOnly
        );

        var typeCheckDiagnostics = diagnosticsByCategory(typeCheckOnly.snapshot(), "sema.type_check");
        assertEquals(
                1,
                typeCheckDiagnostics.stream()
                        .filter(d -> d.message().contains("Cannot have an element of type")
                                && d.message().contains("int")
                                && d.message().contains("Array[String]"))
                        .count()
        );
        assertEquals(
                1,
                typeCheckDiagnostics.stream()
                        .filter(d -> d.message().contains("was already used in this dictionary"))
                        .count()
        );
        assertTrue(typeCheckDiagnostics.stream().noneMatch(d -> d.message().contains("ok")));

        var pingFunction = findFunction(preparedInput.unit().ast(), "ping");
        var badValueInit = assertInstanceOf(
                DictionaryExpression.class, findVariable(pingFunction.body().statements(), "badValue").value()
        );
        assertNotNull(badValueInit);
        var rejectedValue = assertInstanceOf(LiteralExpression.class, badValueInit.entries().getFirst().value());
        var valueErrors = typeCheckDiagnostics.stream()
                .filter(d -> d.message().contains("Cannot have a value of type \"int\" in a dictionary"))
                .toList();
        assertEquals(1, valueErrors.size());
        assertEquals(FrontendRange.fromAstRange(rejectedValue.range()), valueErrors.getFirst().range());

        var badInit = findVariable(pingFunction.body().statements(), "bad").value();
        var badPlan = preparedInput.analysisData().containerLiteralPlans().get(badInit);
        assertNotNull(badPlan);
        assertEquals("Array[String]", badPlan.resultType().getTypeName());
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                preparedInput.analysisData().expressionTypes().get(badInit).status()
        );
    }

    private static @NotNull PreparedTypeCheckInput prepareTypeCheckInput(
            @NotNull String fileName,
            @NotNull String source
    ) throws Exception {
        return prepareTypeCheckInput(fileName, source, new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static @NotNull PreparedTypeCheckInput prepareTypeCheckInput(
            @NotNull String fileName,
            @NotNull String source,
            @NotNull ClassRegistry classRegistry
    ) {
        var parserService = new GdScriptParserService();
        var diagnosticManager = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, diagnosticManager);
        assertTrue(diagnosticManager.isEmpty(), () -> "Unexpected parse diagnostics: " + diagnosticManager.snapshot());

        var analysisData = FrontendAnalysisData.bootstrap();
        var moduleSkeleton = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                classRegistry,
                diagnosticManager,
                analysisData
        );
        analysisData.updateModuleSkeleton(moduleSkeleton);
        analysisData.updateDiagnostics(diagnosticManager.snapshot());
        new FrontendScopeAnalyzer().analyze(classRegistry, analysisData, diagnosticManager);
        analysisData.updateDiagnostics(diagnosticManager.snapshot());
        new FrontendVariableAnalyzer().analyze(analysisData, diagnosticManager);
        analysisData.updateDiagnostics(diagnosticManager.snapshot());
        FrontendSuiteResolverStageTestSupport.resolveAllOwners(classRegistry, analysisData, diagnosticManager);
        return new PreparedTypeCheckInput(unit, analysisData, diagnosticManager, classRegistry);
    }

    private static @NotNull List<FrontendDiagnostic> diagnosticsByCategory(
            @NotNull DiagnosticSnapshot diagnostics,
            @NotNull String category
    ) {
        return diagnostics.asList().stream()
                .filter(diagnostic -> diagnostic.category().equals(category))
                .toList();
    }

    private static @NotNull FrontendExpressionType requireInitializerType(
            @NotNull List<Statement> statements,
            @NotNull String variableName,
            @NotNull PreparedTypeCheckInput preparedInput
    ) {
        return requireInitializerType(findVariable(statements, variableName), preparedInput);
    }

    private static @NotNull FrontendExpressionType requireInitializerType(
            @NotNull Node root,
            @NotNull String variableName,
            @NotNull PreparedTypeCheckInput preparedInput
    ) {
        return requireInitializerType(findVariable(root, variableName), preparedInput);
    }

    private static @NotNull FrontendExpressionType requireInitializerType(
            @NotNull VariableDeclaration variableDeclaration,
            @NotNull PreparedTypeCheckInput preparedInput
    ) {
        var initializer = Objects.requireNonNull(variableDeclaration.value(), "initializer must not be null");
        var publishedType = preparedInput.analysisData().expressionTypes().get(initializer);
        return Objects.requireNonNull(
                publishedType,
                () -> "Initializer type not published for variable '" + variableDeclaration.name() + "'"
        );
    }

    private static @NotNull FunctionDeclaration findFunction(@NotNull Node root, @NotNull String functionName) {
        return findNode(root, FunctionDeclaration.class, function -> function.name().equals(functionName));
    }

    private static @NotNull VariableDeclaration findVariable(
            @NotNull List<Statement> statements,
            @NotNull String variableName
    ) {
        return statements.stream()
                .filter(VariableDeclaration.class::isInstance)
                .map(VariableDeclaration.class::cast)
                .filter(variable -> variable.name().equals(variableName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Variable not found: " + variableName));
    }

    private static @NotNull VariableDeclaration findVariable(@NotNull Node root, @NotNull String variableName) {
        return findNode(root, VariableDeclaration.class, variable -> variable.name().equals(variableName));
    }

    private static <T extends Node> @NotNull T findNode(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate
    ) {
        if (nodeType.isInstance(root)) {
            var candidate = nodeType.cast(root);
            if (predicate.test(candidate)) {
                return candidate;
            }
        }
        for (var child : root.getChildren()) {
            try {
                return findNode(child, nodeType, predicate);
            } catch (AssertionError _) {
                // Continue searching remaining subtrees.
            }
        }
        throw new AssertionError("Node not found: " + nodeType.getSimpleName());
    }

    private static <T extends Node> @NotNull List<T> findNodes(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate
    ) {
        var matches = new ArrayList<T>();
        collectNodes(root, nodeType, predicate, matches);
        if (matches.isEmpty()) {
            throw new AssertionError("Node not found: " + nodeType.getSimpleName());
        }
        return List.copyOf(matches);
    }

    private static <T extends Node> void collectNodes(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate,
            @NotNull List<T> matches
    ) {
        if (nodeType.isInstance(root)) {
            var candidate = nodeType.cast(root);
            if (predicate.test(candidate)) {
                matches.add(candidate);
            }
        }
        for (var child : root.getChildren()) {
            collectNodes(child, nodeType, predicate, matches);
        }
    }

    private static @NotNull PropertyDef findPropertyDef(
            @NotNull ClassDef classDef,
            @NotNull String propertyName
    ) {
        return classDef.getProperties().stream()
                .filter(property -> property.getName().equals(propertyName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Property not found: " + propertyName));
    }

    private record PreparedTypeCheckInput(
            @NotNull FrontendSourceUnit unit,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnosticManager,
            @NotNull ClassRegistry classRegistry
    ) {
    }

    private record ProbeEvent(
            @NotNull String kind,
            @NotNull String name,
            @Nullable String currentClassName,
            @Nullable String currentReturnTypeName,
            @NotNull ResolveRestriction restriction,
            boolean staticContext,
            int executableBodyDepth,
            @Nullable String propertyInitializerName
    ) {
        private ProbeEvent {
            Objects.requireNonNull(kind, "kind must not be null");
            Objects.requireNonNull(name, "name must not be null");
            Objects.requireNonNull(restriction, "restriction must not be null");
        }
    }

    private static final class RecordingTypeCheckAnalyzer extends FrontendTypeCheckAnalyzer {
        private final List<ProbeEvent> events = new ArrayList<>();

        @Override
        protected void visitOrdinaryLocalInitializer(
                @NotNull TypeCheckAccess access,
                @NotNull VariableDeclaration variableDeclaration
        ) {
            events.add(toEvent("local", variableDeclaration.name(), access));
        }

        @Override
        protected void visitPropertyInitializer(
                @NotNull TypeCheckAccess access,
                @NotNull VariableDeclaration variableDeclaration
        ) {
            events.add(toEvent("property", variableDeclaration.name(), access));
        }

        @Override
        protected void visitReturnStatement(
                @NotNull TypeCheckAccess access,
                @NotNull ReturnStatement returnStatement
        ) {
            events.add(toEvent("return", returnStatement.value() == null ? "bare" : "valued", access));
        }

        @Override
        protected void visitConditionExpression(
                @NotNull TypeCheckAccess access,
                @NotNull Expression condition,
                @NotNull Node owner
        ) {
            events.add(toEvent("condition", owner.getClass().getSimpleName(), access));
        }

        private @NotNull ProbeEvent toEvent(
                @NotNull String kind,
                @NotNull String name,
                @NotNull TypeCheckAccess access
        ) {
            var context = access.context();
            var propertyInitializerContext = context.currentPropertyInitializerContext();
            return new ProbeEvent(
                    kind,
                    name,
                    context.currentClass() != null ? context.currentClass().getName() : null,
                    context.currentCallableReturnSlot() != null ? context.currentCallableReturnSlot().getTypeName() : null,
                    context.currentRestriction(),
                    context.currentStaticContext(),
                    context.executableBodyDepth(),
                    propertyInitializerContext != null ? propertyInitializerContext.declaration().name() : null
            );
        }

        private @NotNull List<ProbeEvent> events() {
            return List.copyOf(events);
        }
    }
}
