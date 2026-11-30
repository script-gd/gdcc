package gd.script.gdcc.frontend.sema.analyzer;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

import org.jetbrains.annotations.NotNull;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import dev.superice.gdparser.frontend.ast.*;
import dev.superice.gdparser.frontend.gdscript.DiagnosticCodes;
import gd.script.gdcc.frontend.diagnostic.*;
import gd.script.gdcc.frontend.parse.*;
import gd.script.gdcc.frontend.sema.*;
import gd.script.gdcc.gdextension.*;
import gd.script.gdcc.scope.*;
import gd.script.gdcc.type.*;

class FrontendBodyOwnerProceduresChainBindingTest {
    @Test
    void functionTailMissingMemberKeepsTypedVectorReceiverWithoutDiagnosticEcho() throws Exception {
        var analyzed = analyze("missing_vector_member.gd", """
                extends RefCounted

                func probe(v: Vector2):
                    var ready = v.x
                    var dropped = v.

                func after():
                    pass
                """);
        var unit = analyzed.unit();
        var data = analyzed.analysisData();
        var body = findFunction(unit.ast(), "probe").body();
        var ready = assertInstanceOf(VariableDeclaration.class, body.statements().getFirst());
        var dropped = assertInstanceOf(VariableDeclaration.class, body.statements().getLast());
        var healthy = assertInstanceOf(AttributeExpression.class, ready.value());
        var partial = assertInstanceOf(AttributeExpression.class, dropped.value());
        var receiver = assertInstanceOf(IdentifierExpression.class, partial.base());
        var missing = assertInstanceOf(MissingAttributeStep.class, partial.steps().getLast());

        assertFalse(data.skippedSubtreeRoots().containsKey(dropped));
        var baseType = data.expressionTypes().get(receiver);
        assertNotNull(baseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, baseType.status());
        assertEquals(GdFloatVectorType.VECTOR2, baseType.publishedType());
        for (var expression : List.of(partial, missing)) {
            var type = data.expressionTypes().get(expression);
            assertNotNull(type);
            assertEquals(FrontendExpressionTypeStatus.FAILED, type.status());
        }
        var healthyMember = data.resolvedMembers().get(healthy.steps().getLast());
        assertNotNull(healthyMember);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, healthyMember.status());

        assertEquals(1, unit.parseRecoveries().size());
        var recovery = unit.parseRecoveries().getFirst();
        assertSame(dropped, recovery.owner());
        assertEquals("variable.initializer", recovery.facet());
        assertEquals(DiagnosticCodes.ATTRIBUTE_MISSING_NAME, recovery.code());
        assertEquals(List.of(FrontendDiagnostic.error(recovery.code(), recovery.message(),
                FrontendDiagnostic.sourcePathText(unit.path()), recovery.range())), data.diagnostics().asList());
    }

    @Test
    void attributeCallFailureUsesOnlyItsSelectedArgumentAndKeepsTheCallRoute() throws Exception {
        var analyzed = analyze("chain_selected_arguments.gd", """
                extends Node

                func take(_first: int, _second: int) -> void:
                    pass

                func probe() -> void:
                    self.take(0, +9223372036854775808)
                    self.take(missing_identifier, +99999999999999999999)
                """);
        var data = analyzed.analysisData();
        var probe = findFunction(analyzed.unit().ast(), "probe");
        var calls = findNodes(probe, AttributeCallStep.class, step -> step.name().equals("take"));
        assertEquals(2, calls.size());
        var successBeforeOverflow = calls.getFirst();
        var overflowAfterMissing = calls.getLast();
        for (var step : calls) {
            var call = data.resolvedCalls().get(step);
            assertNotNull(call);
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, call.callKind());
            assertEquals(FrontendCallResolutionStatus.FAILED, call.status());
        }
        var firstOverflow = assertInstanceOf(UnaryExpression.class, successBeforeOverflow.arguments().getLast());
        assertSame(firstOverflow.operand(), data.propagatedFailureOrigins().get(successBeforeOverflow).primaryAnchor());
        assertNull(data.propagatedFailureOrigins().get(overflowAfterMissing));
        var secondOverflow = assertInstanceOf(UnaryExpression.class, overflowAfterMissing.arguments().getLast());
        var callErrors = diagnosticsByCategory(data, "sema.call_resolution");
        assertEquals(1, callErrors.size(), callErrors::toString);
        assertEquals(FrontendRange.fromAstRange(overflowAfterMissing.range()), callErrors.getFirst().range());
        for (var overflow : List.of(firstOverflow, secondOverflow)) {
            assertTrue(diagnosticsByCategory(data, "sema.expression_resolution").stream().anyMatch(diagnostic ->
                    FrontendRange.fromAstRange(overflow.operand().range()).equals(diagnostic.range())));
        }
    }

    @Test
    void attributeSubscriptMissingPropertyDoesNotTakeTheIndexOrigin() throws Exception {
        var analyzed = analyze("subscript_property_before_index.gd", """
                extends Node
                var items: Array[int] = [0]

                func probe() -> void:
                    self.items[+9223372036854775808]
                    self.missing_items[+99999999999999999999]
                """);
        var data = analyzed.analysisData();
        var probe = findFunction(analyzed.unit().ast(), "probe");
        var steps = findNodes(probe, AttributeSubscriptStep.class, _ -> true);
        assertEquals(2, steps.size());
        var validProperty = steps.getFirst();
        var missingProperty = steps.getLast();
        var validIndex = assertInstanceOf(UnaryExpression.class, validProperty.arguments().getFirst());
        var missingIndex = assertInstanceOf(UnaryExpression.class, missingProperty.arguments().getFirst());
        assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(validProperty).status());
        assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(missingProperty).status());
        assertSame(validIndex.operand(), data.propagatedFailureOrigins().get(validProperty).primaryAnchor());
        assertNull(data.propagatedFailureOrigins().get(missingProperty));
        assertSame(missingIndex.operand(), data.propagatedFailureOrigins().get(missingIndex).primaryAnchor());
    }

    @Test
    void analyzePublishesResolvedMemberAndStaticCallFactsForSupportedRoutes() throws Exception {
        var analyzed = analyze(
                "resolved_routes.gd",
                """
                        class_name ResolvedRoutes
                        extends Node
                        
                        var payload: int = 1
                        
                        class Worker:
                            static func build(seed):
                                return ""
                        
                        func ping(seed):
                            self.payload
                            Worker.build(seed)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var propertyStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var callStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var payloadStep = findNode(propertyStatement, AttributePropertyStep.class, step -> step.name().equals("payload"));
        var buildStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("build"));

        var resolvedPayload = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(resolvedPayload);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedPayload.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedPayload.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedPayload.receiverKind());
        var resolvedPayloadType = resolvedPayload.resultType();
        assertNotNull(resolvedPayloadType);
        assertEquals("int", resolvedPayloadType.getTypeName());

        var resolvedBuild = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedBuild.receiverKind());
        assertEquals(1, analyzed.analysisData().resolvedMembers().size());
        assertEquals(1, analyzed.analysisData().resolvedCalls().size());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsSingletonCallReceiverStableAgainstLaterLocalShadowing() throws Exception {
        var analyzed = analyze(
                "singleton_call_later_local_shadow.gd",
                """
                        class_name SingletonCallLaterLocalShadow
                        extends RefCounted
                        
                        func ping():
                            Engine.get_frames_drawn()
                            var Engine: String = ""
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var engineHead = findNode(pingFunction, IdentifierExpression.class, identifier -> identifier.name().equals("Engine"));
        var framesStep = findNode(pingFunction, AttributeCallStep.class, step -> step.name().equals("get_frames_drawn"));
        var binding = analyzed.analysisData().symbolBindings().get(engineHead);
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(framesStep);

        assertAll(
                () -> assertNotNull(binding),
                () -> assertEquals(FrontendBindingKind.SINGLETON, binding.kind()),
                () -> assertNotNull(binding.resolvedValue()),
                () -> assertEquals("Engine", binding.resolvedValue().type().getTypeName()),
                () -> assertNotNull(resolvedCall),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.INSTANCE, resolvedCall.receiverKind()),
                () -> assertNotNull(resolvedCall.receiverType()),
                () -> assertEquals("Engine", resolvedCall.receiverType().getTypeName()),
                () -> assertNotNull(resolvedCall.returnType()),
                () -> assertEquals("int", resolvedCall.returnType().getTypeName())
        );
    }

    // ------------------------------------------------------------------
    // Dual-role chain-head route bias downstream behavior
    // ------------------------------------------------------------------

    /// `Engine.get_frames_drawn()` must produce an INSTANCE-method resolved call with
    /// SINGLETON head binding, confirming the dual-role bias does not steal instance calls.
    @Test
    void analyzeDualRoleSingletonInstanceCallStaysInstanceRoute() throws Exception {
        var analyzed = analyze(
                "dual_role_singleton_instance_route.gd",
                """
                        class_name DualRoleSingletonInstanceRoute
                        extends RefCounted
                        
                        func ping():
                            Engine.get_frames_drawn()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var engineHead = findNode(pingFunction, IdentifierExpression.class, identifier -> identifier.name().equals("Engine"));
        var framesStep = findNode(pingFunction, AttributeCallStep.class, step -> step.name().equals("get_frames_drawn"));
        var binding = analyzed.analysisData().symbolBindings().get(engineHead);
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(framesStep);

        assertAll(
                () -> assertNotNull(binding),
                () -> assertEquals(FrontendBindingKind.SINGLETON, binding.kind()),
                () -> assertNotNull(resolvedCall),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.INSTANCE, resolvedCall.receiverKind())
        );
    }

    /// `IP.RESOLVER_MAX_QUERIES` must produce a TYPE_META head binding and a resolved static
    /// load member, confirming the dual-role bias routes engine class constants through the
    /// static-load path.
    @Test
    void analyzeDualRoleEngineClassConstantRoutesToTypeMetaStaticLoad() throws Exception {
        var analyzed = analyze(
                "dual_role_engine_constant_route.gd",
                """
                        class_name DualRoleEngineConstantRoute
                        extends RefCounted
                        
                        func ping():
                            IP.RESOLVER_MAX_QUERIES
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var ipHead = findNode(pingFunction, IdentifierExpression.class, identifier -> identifier.name().equals("IP"));
        var constantStep = findNode(pingFunction, AttributePropertyStep.class, step -> step.name().equals("RESOLVER_MAX_QUERIES"));
        var binding = analyzed.analysisData().symbolBindings().get(ipHead);
        var resolvedMember = analyzed.analysisData().resolvedMembers().get(constantStep);

        assertAll(
                () -> assertNotNull(binding),
                () -> assertEquals(FrontendBindingKind.TYPE_META, binding.kind()),
                () -> assertNotNull(resolvedMember),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedMember.status()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedMember.receiverKind())
        );
    }

    /// `ResourceUID.path_to_uid("res://foo.gd")` must produce a TYPE_META head binding and a
    /// resolved static method call, confirming the dual-role bias routes static methods through
    /// the type-meta static-method path.
    @Test
    void analyzeDualRoleStaticMethodRoutesToTypeMetaStaticCall() throws Exception {
        var analyzed = analyze(
                "dual_role_static_method_route.gd",
                """
                        class_name DualRoleStaticMethodRoute
                        extends RefCounted
                        
                        func ping():
                            ResourceUID.path_to_uid("res://foo.gd")
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var uidHead = findNode(pingFunction, IdentifierExpression.class, identifier -> identifier.name().equals("ResourceUID"));
        var callStep = findNode(pingFunction, AttributeCallStep.class, step -> step.name().equals("path_to_uid"));
        var binding = analyzed.analysisData().symbolBindings().get(uidHead);
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(callStep);

        assertAll(
                () -> assertNotNull(binding),
                () -> assertEquals(FrontendBindingKind.TYPE_META, binding.kind()),
                () -> assertNotNull(resolvedCall),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedCall.receiverKind())
        );
    }

    /// `Input.MOUSE_MODE_VISIBLE` must produce a TYPE_META head binding, confirming the
    /// dual-role bias routes class enum values through the static-load path. Full enum-value
    /// member resolution is a downstream chain-reduction concern; here we only assert that the
    /// head binding switches to TYPE_META and does not materialize a singleton receiver.
    @Test
    void analyzeDualRoleClassEnumValueRoutesToTypeMetaStaticLoad() throws Exception {
        var analyzed = analyze(
                "dual_role_class_enum_route.gd",
                """
                        class_name DualRoleClassEnumRoute
                        extends RefCounted
                        
                        func ping():
                            Input.MOUSE_MODE_VISIBLE
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var inputHead = findNode(pingFunction, IdentifierExpression.class, identifier -> identifier.name().equals("Input"));
        var binding = analyzed.analysisData().symbolBindings().get(inputHead);

        assertAll(
                () -> assertNotNull(binding),
                () -> assertEquals(FrontendBindingKind.TYPE_META, binding.kind())
        );
    }

    @Test
    void analyzeAcceptsStableVariantSourcesForInstanceAndStaticCallsAfterZeroArgCustomConstruction() throws Exception {
        var analyzed = analyze(
                "variant_call_routes.gd",
                """
                        class_name VariantCallRoutes
                        extends RefCounted
                        
                        class Worker:
                            func _init():
                                pass
                        
                            static func build_count(value: int):
                                return 1
                        
                            func consume(value: int):
                                return 1
                        
                        func ping(seed):
                            Worker.new().consume(seed.anything())
                            Worker.build_count(seed.anything())
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var instanceStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var staticStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var consumeStep = findNode(instanceStatement, AttributeCallStep.class, step -> step.name().equals("consume"));
        var workerNewStep = findNode(instanceStatement, AttributeCallStep.class, step -> step.name().equals("new"));
        var buildStep = findNode(staticStatement, AttributeCallStep.class, step -> step.name().equals("build_count"));

        var resolvedConsume = analyzed.analysisData().resolvedCalls().get(consumeStep);
        assertNotNull(resolvedConsume);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedConsume.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedConsume.callKind());

        var resolvedWorkerConstructor = analyzed.analysisData().resolvedCalls().get(workerNewStep);
        assertNotNull(resolvedWorkerConstructor);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedWorkerConstructor.status());
        assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedWorkerConstructor.callKind());

        var resolvedBuild = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeResolvesMappedTopLevelStaticCallAcrossSourceUnitsViaCallerSideRemap() throws Exception {
        var diagnostics = new DiagnosticManager();
        var parserService = new GdScriptParserService();
        var workerUnit = parserService.parseUnit(Path.of("tmp", "mapped_worker_chain.gd"), """
                class_name MappedWorker
                extends RefCounted
                
                static func build(seed) -> String:
                    return ""
                """, diagnostics);
        var consumerUnit = parserService.parseUnit(Path.of("tmp", "mapped_consumer_chain.gd"), """
                class_name Consumer
                extends RefCounted
                
                func ping(seed):
                    MappedWorker.build(seed)
                """, diagnostics);
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var analysisData = new FrontendSemanticAnalyzer().analyze(
                new FrontendModule(
                        "test_module",
                        List.of(workerUnit, consumerUnit),
                        Map.of("MappedWorker", "RuntimeWorker")
                ),
                registry,
                diagnostics
        );

        var pingFunction = findFunction(consumerUnit.ast(), "ping");
        var callStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var buildStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("build"));
        var resolvedBuild = analysisData.resolvedCalls().get(buildStep);

        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedBuild.receiverKind());
        assertTrue(diagnosticsByCategory(analysisData, "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzePublishesPropertyInitializerChainFactsWithoutOpeningClassConstInitializers() throws Exception {
        var analyzed = analyze(
                "property_initializer_routes.gd",
                """
                        class_name PropertyInitializerRoutes
                        extends RefCounted
                        
                        class Handle:
                            func read() -> int:
                                return 1
                        
                        class Worker:
                            var handle: Handle
                        
                            static func build() -> Worker:
                                return null
                        
                        var ready_value := Worker.build().handle.read()
                        const Alias = Worker.build()
                        """
        );

        var readyValue = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("ready_value")
        );
        var alias = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("Alias")
        );
        var readyInitializer = assertInstanceOf(AttributeExpression.class, readyValue.value());
        var buildStep = findNode(readyInitializer, AttributeCallStep.class, step -> step.name().equals("build"));
        var handleStep = findNode(readyInitializer, AttributePropertyStep.class, step -> step.name().equals("handle"));
        var readStep = findNode(readyInitializer, AttributeCallStep.class, step -> step.name().equals("read"));
        var aliasBuildStep = findNode(alias.value(), AttributeCallStep.class, step -> step.name().equals("build"));

        var resolvedBuild = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedBuild.receiverKind());

        var resolvedHandle = analyzed.analysisData().resolvedMembers().get(handleStep);
        assertNotNull(resolvedHandle);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedHandle.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedHandle.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedHandle.receiverKind());

        var resolvedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(resolvedRead);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedRead.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedRead.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedRead.receiverKind());

        assertNull(analyzed.analysisData().resolvedCalls().get(aliasBuildStep));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePublishesPropertyInitializerCallFailuresWithoutOpeningWholeClassBody() throws Exception {
        var analyzed = analyze(
                "property_initializer_failed_call.gd",
                """
                        class_name PropertyInitializerFailedCall
                        extends RefCounted
                        
                        class Worker:
                            func read() -> int:
                                return 1
                        
                        static var failed_call := Worker.read()
                        """
        );

        var failedCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("failed_call")
        );
        var readStep = findNode(failedCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("read"));

        var failedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(failedRead);
        assertEquals(FrontendCallResolutionStatus.FAILED, failedRead.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, failedRead.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, failedRead.receiverKind());

        var callDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution");
        assertEquals(1, callDiagnostics.size());
        assertTrue(callDiagnostics.getFirst().message().contains("Static method lookup for 'read'"));
    }

    @Test
    void analyzeResolvesTypedLocalPropertyWritePathAfterStabilizationPhase() throws Exception {
        var analyzed = analyze(
                "typed_local_property_write_path_baseline.gd",
                """
                        class_name TypedLocalPropertyWritePathBaseline
                        extends RefCounted
                        
                        class Point:
                            var next: Point = null
                            var marker: int = -1
                        
                        func make_point() -> Point:
                            return Point.new()
                        
                        func write_path(point: Point) -> void:
                            var tail := make_point()
                            tail.next = point
                        """
        );

        var writePath = findFunction(analyzed.unit().ast(), "write_path");
        var tailDeclaration = findNode(
                writePath.body(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("tail")
        );
        var assignment = assertInstanceOf(
                dev.superice.gdparser.frontend.ast.AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, writePath.body().statements().get(1)).expression()
        );
        var nextStep = findNode(assignment, AttributePropertyStep.class, step -> step.name().equals("next"));

        var initializerType = analyzed.analysisData().expressionTypes().get(tailDeclaration.value());
        assertNotNull(initializerType);
        var resolvedMember = analyzed.analysisData().resolvedMembers().get(nextStep);
        assertNotNull(resolvedMember);

        assertAll(
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, initializerType.status()),
                () -> assertTrue(initializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedMember.status()),
                () -> assertEquals(FrontendReceiverKind.INSTANCE, resolvedMember.receiverKind()),
                () -> assertTrue(resolvedMember.receiverType().getTypeName().endsWith("Point")),
                () -> assertTrue(resolvedMember.resultType().getTypeName().endsWith("Point")),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty())
        );
    }

    @Test
    void analyzeResolvesTypedLocalPropertyReadPathAfterStabilizationPhase() throws Exception {
        var analyzed = analyze(
                "typed_local_property_read_path_baseline.gd",
                """
                        class_name TypedLocalPropertyReadPathBaseline
                        extends RefCounted
                        
                        class Point:
                            var next: Point = null
                            var marker: int = -1
                        
                        func make_point() -> Point:
                            return Point.new()
                        
                        func read_path() -> bool:
                            var point := make_point()
                            return point.marker != -1
                        """
        );

        var readPath = findFunction(analyzed.unit().ast(), "read_path");
        var pointDeclaration = findNode(
                readPath.body(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("point")
        );
        var markerStep = findNode(readPath.body(), AttributePropertyStep.class, step -> step.name().equals("marker"));

        var initializerType = analyzed.analysisData().expressionTypes().get(pointDeclaration.value());
        assertNotNull(initializerType);
        var resolvedMember = analyzed.analysisData().resolvedMembers().get(markerStep);
        assertNotNull(resolvedMember);

        assertAll(
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, initializerType.status()),
                () -> assertTrue(initializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedMember.status()),
                () -> assertTrue(resolvedMember.receiverType().getTypeName().endsWith("Point")),
                () -> assertEquals("int", resolvedMember.resultType().getTypeName()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty())
        );
    }

    @Test
    void analyzeResolvesTypedLocalAliasChainAfterStabilizationPhase() throws Exception {
        var analyzed = analyze(
                "typed_local_alias_chain_baseline.gd",
                """
                        class_name TypedLocalAliasChainBaseline
                        extends RefCounted
                        
                        class Point:
                            var next: Point = null
                            var marker: int = -1
                        
                        func make_point() -> Point:
                            return Point.new()
                        
                        func read_path() -> bool:
                            var a := make_point()
                            var b := a
                            var c := b
                            return c.marker != -1
                        """
        );

        var readPath = findFunction(analyzed.unit().ast(), "read_path");
        var aDeclaration = findNode(readPath.body(), VariableDeclaration.class, declaration -> declaration.name().equals("a"));
        var bDeclaration = findNode(readPath.body(), VariableDeclaration.class, declaration -> declaration.name().equals("b"));
        var cDeclaration = findNode(readPath.body(), VariableDeclaration.class, declaration -> declaration.name().equals("c"));
        var markerStep = findNode(readPath.body(), AttributePropertyStep.class, step -> step.name().equals("marker"));

        var aInitializerType = analyzed.analysisData().expressionTypes().get(aDeclaration.value());
        var bInitializerType = analyzed.analysisData().expressionTypes().get(bDeclaration.value());
        var cInitializerType = analyzed.analysisData().expressionTypes().get(cDeclaration.value());
        assertNotNull(aInitializerType);
        assertNotNull(bInitializerType);
        assertNotNull(cInitializerType);
        var resolvedMember = analyzed.analysisData().resolvedMembers().get(markerStep);
        assertNotNull(resolvedMember);

        // The source-order stabilization pass updates each alias slot before chain binding consumes
        // the next alias or the final member receiver.
        assertAll(
                () -> assertTrue(aInitializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertTrue(bInitializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertTrue(cInitializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedMember.status()),
                () -> assertTrue(resolvedMember.receiverType().getTypeName().endsWith("Point")),
                () -> assertEquals("int", resolvedMember.resultType().getTypeName()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty())
        );
    }

    @Test
    void analyzeResolvesComplexInitializerAliasAfterStabilizationPhase() throws Exception {
        var analyzed = analyze(
                "typed_local_complex_initializer_baseline.gd",
                """
                        class_name TypedLocalComplexInitializerBaseline
                        extends RefCounted
                        
                        class Point:
                            var next: Point = null
                            var marker: int = -1
                        
                        class Box:
                            var next: Point = Point.new()
                        
                        class Factory:
                            func make_point(seed: int) -> Box:
                                return Box.new()
                        
                        func read_path(factory: Factory, seed: int) -> bool:
                            var p := factory.make_point(seed).next
                            var q := p
                            return q.marker != -1
                        """
        );

        var readPath = findFunction(analyzed.unit().ast(), "read_path");
        var pDeclaration = findNode(readPath.body(), VariableDeclaration.class, declaration -> declaration.name().equals("p"));
        var qDeclaration = findNode(readPath.body(), VariableDeclaration.class, declaration -> declaration.name().equals("q"));
        var markerStep = findNode(readPath.body(), AttributePropertyStep.class, step -> step.name().equals("marker"));

        var pInitializerType = analyzed.analysisData().expressionTypes().get(pDeclaration.value());
        var qInitializerType = analyzed.analysisData().expressionTypes().get(qDeclaration.value());
        assertNotNull(pInitializerType);
        assertNotNull(qInitializerType);
        var resolvedMember = analyzed.analysisData().resolvedMembers().get(markerStep);
        assertNotNull(resolvedMember);

        // The complex chain initializer is reduced silently before chain binding, so the alias can
        // publish an exact member fact instead of keeping the old dynamic fallback.
        assertAll(
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, pInitializerType.status()),
                () -> assertTrue(pInitializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertTrue(qInitializerType.publishedType().getTypeName().endsWith("Point")),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedMember.status()),
                () -> assertTrue(resolvedMember.receiverType().getTypeName().endsWith("Point")),
                () -> assertEquals("int", resolvedMember.resultType().getTypeName()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty())
        );
    }

    @Test
    void analyzeKeepsTrueDynamicLocalAliasOpenAfterStabilizationPhase() throws Exception {
        var analyzed = analyze(
                "typed_local_dynamic_fail_closed_pipeline.gd",
                """
                        class_name TypedLocalDynamicFailClosedPipeline
                        extends RefCounted
                        
                        func ping(dynamic_host):
                            var point := dynamic_host.next
                            return point.member
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var pointDeclaration = findNode(
                pingFunction.body(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("point")
        );
        var pointInitializer = pointDeclaration.value();
        assertNotNull(pointInitializer);
        var nextStep = findNode(pointInitializer, AttributePropertyStep.class, step -> step.name().equals("next"));
        var memberStep = findNode(pingFunction.body(), AttributePropertyStep.class, step -> step.name().equals("member"));

        var initializerType = analyzed.analysisData().expressionTypes().get(pointInitializer);
        assertNotNull(initializerType);
        var nextMember = analyzed.analysisData().resolvedMembers().get(nextStep);
        assertNotNull(nextMember);
        var memberMember = analyzed.analysisData().resolvedMembers().get(memberStep);
        assertNotNull(memberMember);

        // True dynamic receivers are runtime-open. Stabilization may preserve the Variant slot, but
        // must not guess an exact receiver type for either the initializer or the later alias read.
        assertAll(
                () -> assertEquals(FrontendExpressionTypeStatus.DYNAMIC, initializerType.status()),
                () -> assertEquals(GdVariantType.VARIANT, initializerType.publishedType()),
                () -> assertEquals(GdVariantType.VARIANT, analyzed.analysisData().slotTypes().get(pointDeclaration)),
                () -> assertEquals(FrontendMemberResolutionStatus.DYNAMIC, nextMember.status()),
                () -> assertEquals(GdVariantType.VARIANT, nextMember.receiverType()),
                () -> assertEquals(FrontendMemberResolutionStatus.DYNAMIC, memberMember.status()),
                () -> assertEquals(GdVariantType.VARIANT, memberMember.receiverType()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty())
        );
    }

    @Test
    void analyzePublishesDynamicCallFactForCallSuffixOnDynamicChain() throws Exception {
        var analyzed = analyze(
                "dynamic_chain_call_suffix.gd",
                """
                        class_name DynamicChainCallSuffix
                        extends RefCounted
                        
                        func ping(dynamic_host):
                            return dynamic_host.next().ready()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var nextStep = findNode(pingFunction.body(), AttributeCallStep.class, step -> step.name().equals("next"));
        var readyStep = findNode(pingFunction.body(), AttributeCallStep.class, step -> step.name().equals("ready"));

        var nextCall = analyzed.analysisData().resolvedCalls().get(nextStep);
        var readyCall = analyzed.analysisData().resolvedCalls().get(readyStep);

        // A call suffix chained on an already-dynamic receiver must publish the same DYNAMIC
        // call fact the property suffix gets: lowering requires a RESOLVED/DYNAMIC call fact
        // for every call step, and a DYNAMIC upstream produces no error that would stop the
        // pipeline earlier (regression: `requireLoweringReadyCall` used to throw here).
        assertAll(
                () -> assertNotNull(nextCall),
                () -> assertEquals(FrontendCallResolutionStatus.DYNAMIC, nextCall.status()),
                () -> assertNotNull(readyCall),
                () -> assertEquals(FrontendCallResolutionStatus.DYNAMIC, readyCall.status()),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty())
        );
    }

    @Test
    void analyzeSuppressesDuplicateChainDiagnosticWhenPropertyInitializerHeadIsSealedUpstream() throws Exception {
        var analyzed = analyze(
                "property_initializer_head_owned_by_top_binding.gd",
                """
                        class_name PropertyInitializerHeadOwnedByTopBinding
                        extends RefCounted
                        
                        var payload: int = 1
                        var copy := self.payload
                        """
        );

        var copyDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("copy")
        );
        var payloadStep = findNode(copyDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));

        assertNull(analyzed.analysisData().resolvedMembers().get(payloadStep));
        assertEquals(1, diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_binding_subtree").size());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_binding_subtree")
                .getFirst()
                .message()
                .contains("self"));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeSealsSameClassTypeMetaValueAndMethodRoutesInPropertyInitializerAsUnsupportedRoute() throws Exception {
        var analyzed = analyze(
                "property_initializer_same_class_type_meta_call.gd",
                """
                        class_name PropertyInitializerSameClassTypeMetaCall
                        extends RefCounted
                        
                        signal changed
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        static var blocked_value := PropertyInitializerSameClassTypeMetaCall.payload
                        static var blocked_signal := PropertyInitializerSameClassTypeMetaCall.changed
                        static var blocked_call := PropertyInitializerSameClassTypeMetaCall.read()
                        """
        );

        var blockedValueDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var payloadStep = findNode(blockedValueDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));
        var changedStep = findNode(blockedSignalDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("changed"));
        var readStep = findNode(blockedCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("read"));

        var unsupportedValue = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(unsupportedValue);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedValue.status());
        assertEquals(FrontendBindingKind.PROPERTY, unsupportedValue.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedValue.receiverKind());

        var unsupportedSignal = analyzed.analysisData().resolvedMembers().get(changedStep);
        assertNotNull(unsupportedSignal);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedSignal.status());
        assertEquals(FrontendBindingKind.SIGNAL, unsupportedSignal.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedSignal.receiverKind());

        var unsupportedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(unsupportedRead);
        assertEquals(FrontendCallResolutionStatus.UNSUPPORTED, unsupportedRead.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, unsupportedRead.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedRead.receiverKind());

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(3, unsupportedDiagnostics.size());
        assertTrue(unsupportedDiagnostics.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
        ));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerSameClassTypeMetaCall.payload")
        ));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerSameClassTypeMetaCall.changed")
        ));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerSameClassTypeMetaCall.read")
        ));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeSealsInheritedTypeMetaValueAndMethodRoutesInPropertyInitializerAsUnsupportedRoute() throws Exception {
        var analyzed = analyze(
                "property_initializer_inherited_type_meta_call.gd",
                """
                        class_name PropertyInitializerInheritedTypeMetaCall
                        extends PropertyInitializerBase
                        
                        static var blocked_value := PropertyInitializerBase.payload
                        static var blocked_signal := PropertyInitializerBase.changed
                        static var blocked_call := PropertyInitializerBase.read()
                        static var allowed_helper := PropertyInitializerBase.helper()
                        """,
                FrontendAnalyzerTestRegistrySupport.registryWithInheritedPropertyInitializerBase()
        );

        var blockedValueDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var allowedHelperDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("allowed_helper")
        );
        var payloadStep = findNode(blockedValueDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));
        var changedStep = findNode(blockedSignalDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("changed"));
        var readStep = findNode(blockedCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("read"));
        var helperStep = findNode(allowedHelperDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("helper"));

        var unsupportedValue = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(unsupportedValue);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedValue.status());
        assertEquals(FrontendBindingKind.PROPERTY, unsupportedValue.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedValue.receiverKind());

        var unsupportedSignal = analyzed.analysisData().resolvedMembers().get(changedStep);
        assertNotNull(unsupportedSignal);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedSignal.status());
        assertEquals(FrontendBindingKind.SIGNAL, unsupportedSignal.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedSignal.receiverKind());

        var unsupportedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(unsupportedRead);
        assertEquals(FrontendCallResolutionStatus.UNSUPPORTED, unsupportedRead.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, unsupportedRead.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedRead.receiverKind());

        var resolvedHelper = analyzed.analysisData().resolvedCalls().get(helperStep);
        assertNotNull(resolvedHelper);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedHelper.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedHelper.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedHelper.receiverKind());

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(3, unsupportedDiagnostics.size());
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerBase.payload")
        ));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerBase.changed")
        ));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("PropertyInitializerBase.read")
        ));
        assertFalse(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("helper")));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeSealsSameClassInstanceSuffixRoutesInPropertyInitializerAsUnsupported() throws Exception {
        var analyzed = analyze(
                "property_initializer_same_class_suffix_routes.gd",
                """
                        class_name PropertyInitializerSameClassSuffixRoutes
                        extends RefCounted
                        
                        signal changed
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        static func build() -> PropertyInitializerSameClassSuffixRoutes:
                            return null
                        
                        var blocked_value := build().payload
                        var blocked_call := build().read()
                        var blocked_signal := build().changed
                        """
        );

        var blockedValueDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var payloadStep = findNode(blockedValueDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));
        var readStep = findNode(blockedCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("read"));
        var changedStep = findNode(blockedSignalDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("changed"));

        var unsupportedValue = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(unsupportedValue);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedValue.status());
        assertEquals(FrontendBindingKind.PROPERTY, unsupportedValue.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedValue.receiverKind());

        var unsupportedSignal = analyzed.analysisData().resolvedMembers().get(changedStep);
        assertNotNull(unsupportedSignal);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedSignal.status());
        assertEquals(FrontendBindingKind.SIGNAL, unsupportedSignal.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedSignal.receiverKind());

        var unsupportedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(unsupportedRead);
        assertEquals(FrontendCallResolutionStatus.UNSUPPORTED, unsupportedRead.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, unsupportedRead.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedRead.receiverKind());

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(3, unsupportedDiagnostics.size());
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("payload")));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("changed")));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("read")));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeSealsInheritedInstanceSuffixRoutesInPropertyInitializerAsUnsupported() throws Exception {
        var analyzed = analyze(
                "property_initializer_inherited_suffix_routes.gd",
                """
                        class_name PropertyInitializerInheritedSuffixRoutes
                        extends PropertyInitializerBase
                        
                        static func build_base() -> PropertyInitializerBase:
                            return null
                        
                        var blocked_value := build_base().payload
                        var blocked_call := build_base().read()
                        var blocked_signal := build_base().changed
                        var allowed_helper := PropertyInitializerBase.helper()
                        """,
                FrontendAnalyzerTestRegistrySupport.registryWithInheritedPropertyInitializerBase()
        );

        var blockedValueDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var allowedHelperDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("allowed_helper")
        );
        var payloadStep = findNode(blockedValueDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));
        var readStep = findNode(blockedCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("read"));
        var changedStep = findNode(blockedSignalDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("changed"));
        var helperStep = findNode(allowedHelperDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("helper"));

        var unsupportedValue = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(unsupportedValue);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedValue.status());
        assertEquals(FrontendBindingKind.PROPERTY, unsupportedValue.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedValue.receiverKind());

        var unsupportedSignal = analyzed.analysisData().resolvedMembers().get(changedStep);
        assertNotNull(unsupportedSignal);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedSignal.status());
        assertEquals(FrontendBindingKind.SIGNAL, unsupportedSignal.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedSignal.receiverKind());

        var unsupportedRead = analyzed.analysisData().resolvedCalls().get(readStep);
        assertNotNull(unsupportedRead);
        assertEquals(FrontendCallResolutionStatus.UNSUPPORTED, unsupportedRead.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, unsupportedRead.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, unsupportedRead.receiverKind());

        var resolvedHelper = analyzed.analysisData().resolvedCalls().get(helperStep);
        assertNotNull(resolvedHelper);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedHelper.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedHelper.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedHelper.receiverKind());

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(3, unsupportedDiagnostics.size());
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("payload")));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("changed")));
        assertTrue(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("read")));
        assertFalse(unsupportedDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("helper")));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeResolvesOnreadySuffixMembersAcrossExplicitReceiverRoutes() throws Exception {
        var analyzed = analyze(
                "property_initializer_onready_suffix_routes.gd",
                """
                        class_name PropertyInitializerOnreadySuffixRoutes
                        extends Node
                        
                        var payload: int = 1
                        
                        static func build() -> PropertyInitializerOnreadySuffixRoutes:
                            return null
                        
                        @onready var child_name: StringName = $Child.name
                        @onready var unique_name: StringName = %Unique.get_name()
                        @onready var get_name_callable: Callable = $Child.get_name
                        @onready var renamed_signal: Signal = $Child.renamed
                        @onready var helper_result := build().payload
                        @onready var ctor_name: StringName = Node.new().name
                        @onready var cast_name: StringName = ($Child as Node).name
                        @onready var conditional_name: StringName = $Child.name if true else %Unique.get_name()
                        @onready var parent_name: StringName = $Child.get_parent().get_name()
                        """
        );

        // Inside an eligible @onready island the get-node leaf resolves to Node and explicit
        // expression receivers release the four suffix routes, even though the member owners
        // (Node.name / get_name / renamed and the declaring class's payload) belong to the
        // current instance hierarchy.
        var getNodeExpressions = findNodes(analyzed.unit().ast(), GetNodeExpression.class, ignored -> true);
        assertEquals(8, getNodeExpressions.size());
        for (var getNodeExpression : getNodeExpressions) {
            var headType = analyzed.analysisData().expressionTypes().get(getNodeExpression);
            assertNotNull(headType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, headType.status());
            assertEquals(new GdObjectType("Node"), headType.publishedType());
        }

        var childNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("child_name")
        );
        var uniqueNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("unique_name")
        );
        var getNameCallableDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("get_name_callable")
        );
        var renamedSignalDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("renamed_signal")
        );
        var helperResultDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("helper_result")
        );
        var castNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("cast_name")
        );
        var ctorNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("ctor_name")
        );
        var conditionalNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("conditional_name")
        );
        var parentNameDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("parent_name")
        );
        var nameStep = findNode(childNameDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("name"));
        var getNameCallStep = findNode(uniqueNameDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("get_name"));
        var getNameReferenceStep = findNode(getNameCallableDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("get_name"));
        var renamedStep = findNode(renamedSignalDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("renamed"));
        var payloadStep = findNode(helperResultDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("payload"));
        var ctorNewStep = findNode(ctorNameDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("new"));
        var ctorNameStep = findNode(ctorNameDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("name"));
        var castNameStep = findNode(castNameDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("name"));
        var conditionalNameStep = findNode(conditionalNameDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("name"));
        var conditionalGetNameCallStep = findNode(conditionalNameDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("get_name"));
        var getParentCallStep = findNode(parentNameDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("get_parent"));
        var parentGetNameCallStep = findNode(parentNameDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("get_name"));

        var resolvedName = analyzed.analysisData().resolvedMembers().get(nameStep);
        assertNotNull(resolvedName);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedName.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedName.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedName.receiverKind());
        assertEquals("StringName", resolvedName.resultType().getTypeName());

        var resolvedRenamed = analyzed.analysisData().resolvedMembers().get(renamedStep);
        assertNotNull(resolvedRenamed);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedRenamed.status());
        assertEquals(FrontendBindingKind.SIGNAL, resolvedRenamed.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedRenamed.receiverKind());
        assertInstanceOf(GdSignalType.class, resolvedRenamed.resultType());

        var resolvedGetNameReference = analyzed.analysisData().resolvedMembers().get(getNameReferenceStep);
        assertNotNull(resolvedGetNameReference);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedGetNameReference.status());
        assertEquals(FrontendBindingKind.METHOD, resolvedGetNameReference.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedGetNameReference.receiverKind());
        assertInstanceOf(GdCallableType.class, resolvedGetNameReference.resultType());

        var resolvedGetNameCall = analyzed.analysisData().resolvedCalls().get(getNameCallStep);
        assertNotNull(resolvedGetNameCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedGetNameCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedGetNameCall.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedGetNameCall.receiverKind());
        assertEquals("StringName", resolvedGetNameCall.returnType().getTypeName());

        // The static helper call result is an explicit expression receiver too: `.payload`
        // resolves although the declaring class itself is the member owner.
        var resolvedPayload = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(resolvedPayload);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedPayload.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedPayload.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedPayload.receiverKind());
        assertEquals("int", resolvedPayload.resultType().getTypeName());

        // A constructed object is likewise an explicit expression receiver: the constructor
        // call resolves first, then `.name` resolves on its Node result.
        var resolvedCtorNew = analyzed.analysisData().resolvedCalls().get(ctorNewStep);
        assertNotNull(resolvedCtorNew);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCtorNew.status());
        assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedCtorNew.callKind());
        var resolvedCtorName = analyzed.analysisData().resolvedMembers().get(ctorNameStep);
        assertNotNull(resolvedCtorName);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedCtorName.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedCtorName.bindingKind());
        assertEquals("StringName", resolvedCtorName.resultType().getTypeName());

        var resolvedCastName = analyzed.analysisData().resolvedMembers().get(castNameStep);
        assertNotNull(resolvedCastName);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedCastName.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedCastName.bindingKind());
        assertEquals("StringName", resolvedCastName.resultType().getTypeName());

        var resolvedConditionalName = analyzed.analysisData().resolvedMembers().get(conditionalNameStep);
        assertNotNull(resolvedConditionalName);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedConditionalName.status());
        var resolvedConditionalGetNameCall = analyzed.analysisData().resolvedCalls().get(conditionalGetNameCallStep);
        assertNotNull(resolvedConditionalGetNameCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedConditionalGetNameCall.status());

        var resolvedGetParentCall = analyzed.analysisData().resolvedCalls().get(getParentCallStep);
        assertNotNull(resolvedGetParentCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedGetParentCall.status());
        assertEquals("Node", resolvedGetParentCall.returnType().getTypeName());
        var resolvedParentGetNameCall = analyzed.analysisData().resolvedCalls().get(parentGetNameCallStep);
        assertNotNull(resolvedParentGetNameCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedParentGetNameCall.status());
        assertEquals("StringName", resolvedParentGetNameCall.returnType().getTypeName());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
    }

    @Test
    void analyzeKeepsSuffixBoundariesSealedInsideIneligibleOnreadyIslands() throws Exception {
        // A static or non-Node `@onready` declaration is not a ready-time island: the suffix
        // owner boundary keeps sealing the same explicit-receiver chain that the eligible
        // island releases, while the annotation usage owner reports the placement error.
        var nonNodeAnalyzed = analyze(
                "property_initializer_onready_suffix_non_node.gd",
                """
                        class_name PropertyInitializerOnreadySuffixNonNode
                        extends RefCounted
                        
                        var payload: int = 1
                        
                        static func build() -> PropertyInitializerOnreadySuffixNonNode:
                            return null
                        
                        @onready var leaked := build().payload
                        """
        );
        var nonNodePayloadStep = findNode(
                nonNodeAnalyzed.unit().ast(),
                AttributePropertyStep.class,
                step -> step.name().equals("payload")
        );
        var nonNodePayload = nonNodeAnalyzed.analysisData().resolvedMembers().get(nonNodePayloadStep);
        assertNotNull(nonNodePayload);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, nonNodePayload.status());
        assertTrue(diagnosticsByCategory(nonNodeAnalyzed.analysisData(), "sema.unsupported_chain_route").stream()
                .anyMatch(diagnostic -> diagnostic.message().contains("payload")));
        assertTrue(diagnosticsByCategory(nonNodeAnalyzed.analysisData(), "sema.annotation_usage").stream()
                .anyMatch(diagnostic -> diagnostic.message().contains("inherits from Node")));

        var staticAnalyzed = analyze(
                "property_initializer_onready_suffix_static.gd",
                """
                        class_name PropertyInitializerOnreadySuffixStatic
                        extends Node
                        
                        var payload: int = 1
                        
                        static func build() -> PropertyInitializerOnreadySuffixStatic:
                            return null
                        
                        @onready static var leaked := build().payload
                        """
        );
        var staticPayloadStep = findNode(
                staticAnalyzed.unit().ast(),
                AttributePropertyStep.class,
                step -> step.name().equals("payload")
        );
        var staticPayload = staticAnalyzed.analysisData().resolvedMembers().get(staticPayloadStep);
        assertNotNull(staticPayload);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, staticPayload.status());
        assertTrue(diagnosticsByCategory(staticAnalyzed.analysisData(), "sema.unsupported_chain_route").stream()
                .anyMatch(diagnostic -> diagnostic.message().contains("payload")));
        assertTrue(diagnosticsByCategory(staticAnalyzed.analysisData(), "sema.annotation_usage").stream()
                .anyMatch(diagnostic -> diagnostic.message().contains("static property 'leaked'")));
    }

    @Test
    void analyzeFailsMissingMembersOnOnreadyExplicitReceiver() throws Exception {
        var analyzed = analyze(
                "property_initializer_onready_missing_member.gd",
                """
                        class_name PropertyInitializerOnreadyMissingMember
                        extends Node
                        
                        @onready var missing_prop = $Child.does_not_exist
                        @onready var missing_call = $Child.missing_method()
                        """
        );

        // Releasing the owner boundary does not waive ordinary resolution: a property miss on
        // the explicit get-node receiver still fails through the member-resolution owner, and
        // a method miss takes the same dynamic fallback as inside bodies — neither is swept
        // under the ready-time release.
        var missingPropDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("missing_prop")
        );
        var missingCallDeclaration = findNode(
                analyzed.unit().ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("missing_call")
        );
        for (var getNodeExpression : findNodes(analyzed.unit().ast(), GetNodeExpression.class, ignored -> true)) {
            var headType = analyzed.analysisData().expressionTypes().get(getNodeExpression);
            assertNotNull(headType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, headType.status());
        }

        var missingStep = findNode(missingPropDeclaration.value(), AttributePropertyStep.class, step -> step.name().equals("does_not_exist"));
        var missingMember = analyzed.analysisData().resolvedMembers().get(missingStep);
        assertNotNull(missingMember);
        assertEquals(FrontendMemberResolutionStatus.FAILED, missingMember.status());
        var memberDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution");
        assertEquals(1, memberDiagnostics.size());
        assertTrue(memberDiagnostics.getFirst().message().contains("does_not_exist"));

        // A missing instance method is not a static failure anywhere: the ordinary resolver
        // falls back to runtime-dynamic dispatch here exactly as it does inside bodies.
        var missingCallStep = findNode(missingCallDeclaration.value(), AttributeCallStep.class, step -> step.name().equals("missing_method"));
        var missingCall = analyzed.analysisData().resolvedCalls().get(missingCallStep);
        assertNotNull(missingCall);
        assertEquals(FrontendCallResolutionStatus.DYNAMIC, missingCall.status());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePublishesEachNonHeadStepForResolvedStaticRouteChain() throws Exception {
        var analyzed = analyze(
                "resolved_static_route_chain.gd",
                """
                        class_name ResolvedStaticRouteChain
                        extends RefCounted
                        
                        class Handle:
                            func start() -> int:
                                return 1
                        
                        class Worker:
                            var handle: Handle = Handle.new()
                        
                            static func build(seed) -> Worker:
                                return Worker.new()
                        
                        func ping(seed):
                            Worker.build(seed).handle.start()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var buildStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("build"));
        var handleStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("handle"));
        var startStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("start"));

        var resolvedBuild = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, resolvedBuild.receiverKind());
        var resolvedBuildType = resolvedBuild.returnType();
        assertNotNull(resolvedBuildType);
        assertEquals("ResolvedStaticRouteChain__sub__Worker", resolvedBuildType.getTypeName());

        var resolvedHandle = analyzed.analysisData().resolvedMembers().get(handleStep);
        assertNotNull(resolvedHandle);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedHandle.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedHandle.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedHandle.receiverKind());
        var resolvedHandleType = resolvedHandle.resultType();
        assertNotNull(resolvedHandleType);
        assertEquals("ResolvedStaticRouteChain__sub__Handle", resolvedHandleType.getTypeName());

        var resolvedStart = analyzed.analysisData().resolvedCalls().get(startStep);
        assertNotNull(resolvedStart);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedStart.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedStart.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedStart.receiverKind());
        var resolvedStartType = resolvedStart.returnType();
        assertNotNull(resolvedStartType);
        assertEquals("int", resolvedStartType.getTypeName());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzePublishesConstructorThenWarnsWhenInstanceSyntaxHitsStaticMethod() throws Exception {
        var analyzed = analyze(
                "instance_static_method.gd",
                """
                        class_name InstanceStaticMethod
                        extends RefCounted
                        
                        class Worker:
                            static func build():
                                return 1
                        
                        func ping():
                            Worker.new().build()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var constructorStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("new"));
        var buildStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("build"));

        var constructorCall = analyzed.analysisData().resolvedCalls().get(constructorStep);
        assertNotNull(constructorCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, constructorCall.status());
        assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, constructorCall.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, constructorCall.receiverKind());

        var resolvedBuild = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedBuild);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBuild.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedBuild.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedBuild.receiverKind());

        var callDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution");
        assertEquals(1, callDiagnostics.size());
        assertTrue(callDiagnostics.getFirst().message().contains("Instance-style syntax resolved to static method"));
    }

    /// `ClassName.staticVar` resolves to a RESOLVED static property route (TYPE_META receiver,
    /// PROPERTY binding, declaration site is the static `PropertyDef`), including through
    /// inheritance where the route must land on the *declaring* owner's property.
    @Test
    void analyzeResolvesStaticPropertyThroughClassNameAccess() throws Exception {
        var analyzed = analyze(
                "static_property_class_access.gd",
                """
                        class_name StaticPropertyClassAccess
                        extends RefCounted
                        
                        class Worker:
                            static var shared: int = 7
                            var instance_field: int = 1
                        
                        class SubWorker extends Worker:
                            pass
                        
                        func ping() -> int:
                            Worker.shared += 1
                            return SubWorker.shared
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var sharedSteps = findNodes(pingFunction, AttributePropertyStep.class, step -> step.name().equals("shared"));
        assertEquals(2, sharedSteps.size());

        PropertyDef declaringProperty = null;
        for (var sharedStep : sharedSteps) {
            var resolved = analyzed.analysisData().resolvedMembers().get(sharedStep);
            assertNotNull(resolved);
            assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolved.status());
            assertEquals(FrontendBindingKind.PROPERTY, resolved.bindingKind());
            assertEquals(FrontendReceiverKind.TYPE_META, resolved.receiverKind());
            assertEquals(ScopeOwnerKind.GDCC, resolved.ownerKind());
            assertNotNull(resolved.resultType());
            assertEquals("int", resolved.resultType().getTypeName());
            var declarationSite = assertInstanceOf(PropertyDef.class, resolved.declarationSite());
            assertTrue(declarationSite.isStatic());
            if (declaringProperty == null) {
                declaringProperty = declarationSite;
            }
        }
        // The subclass access must resolve to the very same declaring static storage.
        assertSame(declaringProperty, assertInstanceOf(
                PropertyDef.class,
                analyzed.analysisData().resolvedMembers().get(sharedSteps.get(1)).declarationSite()
        ));

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.static_access_via_instance").isEmpty());
    }

    /// `ClassName.instanceField` stays fail-closed: the route is published as UNSUPPORTED and no
    /// static-access warning is emitted.
    @Test
    void analyzeKeepsInstancePropertyAccessViaClassNameFailClosed() throws Exception {
        var analyzed = analyze(
                "static_property_class_access_negative.gd",
                """
                        class_name StaticPropertyClassAccessNegative
                        extends RefCounted
                        
                        class Worker:
                            static var shared: int = 7
                            var instance_field: int = 1
                        
                        func ping() -> int:
                            return Worker.instance_field
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var fieldStep = findNode(pingFunction, AttributePropertyStep.class, step -> step.name().equals("instance_field"));

        var resolved = analyzed.analysisData().resolvedMembers().get(fieldStep);
        assertNotNull(resolved);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, resolved.status());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.static_access_via_instance").isEmpty());
    }

    /// Type-meta head attribute-subscripts (`Worker.values[i]`, including via an inherited start
    /// class `SubWorker.values[i]`) publish the RESOLVED static container property on the
    /// `AttributeSubscriptStep` anchor itself: TYPE_META receiver carrying the *start* class type,
    /// the declaring owner's static `PropertyDef` shared across start classes, and the element type
    /// (not the container type) as the published expression type. This is the sema contract the
    /// CFG type-meta subscript head branch consumes.
    @Test
    void analyzePublishesTypeMetaHeadStaticContainerMemberOnSubscriptStep() throws Exception {
        var analyzed = analyze(
                "static_type_meta_container_subscript.gd",
                """
                        class_name StaticTypeMetaContainerSubscript
                        extends RefCounted
                        
                        class Worker:
                            static var values: Array[int] = [1, 2]
                        
                        class SubWorker extends Worker:
                            pass
                        
                        func ping(v: int) -> int:
                            Worker.values[0] += v
                            SubWorker.values[1] = v
                            return Worker.values[2]
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var subscriptSteps = findNodes(pingFunction, AttributeSubscriptStep.class, step -> step.name().equals("values"));
        assertEquals(3, subscriptSteps.size());

        PropertyDef declaringProperty = null;
        var expectedReceiverTypes = List.of(
                "StaticTypeMetaContainerSubscript__sub__Worker",
                "StaticTypeMetaContainerSubscript__sub__SubWorker",
                "StaticTypeMetaContainerSubscript__sub__Worker"
        );
        for (var index = 0; index < subscriptSteps.size(); index++) {
            var subscriptStep = subscriptSteps.get(index);
            var resolved = analyzed.analysisData().resolvedMembers().get(subscriptStep);
            var stepIndex = index;
            assertNotNull(resolved, () -> "subscript step #" + stepIndex + " must publish the container member");
            var startClassName = expectedReceiverTypes.get(index);
            assertAll(
                    () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolved.status()),
                    () -> assertEquals(FrontendBindingKind.PROPERTY, resolved.bindingKind()),
                    () -> assertEquals(FrontendReceiverKind.TYPE_META, resolved.receiverKind()),
                    () -> assertEquals(ScopeOwnerKind.GDCC, resolved.ownerKind()),
                    // The receiver type is the *start* class so lowering can publish
                    // `LoadStaticInsn(startClass, ...)` and let the backend walk the hierarchy.
                    () -> assertEquals(startClassName, resolved.receiverType().getTypeName()),
                    () -> assertEquals("Array[int]", resolved.resultType().getTypeName()),
                    () -> assertTrue(assertInstanceOf(PropertyDef.class, resolved.declarationSite()).isStatic()),
                    // The step's own expression type is the *element* type, not the container type.
                    () -> assertEquals(
                            "int",
                            analyzed.analysisData().expressionTypes().get(subscriptStep).publishedType().getTypeName()
                    )
            );
            if (declaringProperty == null) {
                declaringProperty = assertInstanceOf(PropertyDef.class, resolved.declarationSite());
            }
        }
        // All three accesses (base class twice, subclass once) share the one declaring storage.
        var finalDeclaringProperty = declaringProperty;
        assertTrue(subscriptSteps.stream()
                .allMatch(step -> analyzed.analysisData().resolvedMembers().get(step).declarationSite()
                        == finalDeclaringProperty));

        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.static_access_via_instance").isEmpty());
    }

    /// An instance container property reached through a type-meta head (`Worker.plain[0]`) stays
    /// fail-closed: no container member is re-anchored onto the subscript step and the step's
    /// expression type is not lowering-ready.
    @Test
    void analyzeKeepsInstanceContainerViaTypeMetaHeadSubscriptFailClosed() throws Exception {
        var analyzed = analyze(
                "static_type_meta_container_subscript_negative.gd",
                """
                        class_name StaticTypeMetaContainerSubscriptNegative
                        extends RefCounted
                        
                        class Worker:
                            var plain: Array[int] = []
                        
                        func ping() -> int:
                            return Worker.plain[0]
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var subscriptStep = findNode(pingFunction, AttributeSubscriptStep.class, step -> step.name().equals("plain"));

        assertAll(
                () -> assertNull(analyzed.analysisData().resolvedMembers().get(subscriptStep)),
                () -> assertNotEquals(
                        FrontendExpressionTypeStatus.RESOLVED,
                        analyzed.analysisData().expressionTypes().get(subscriptStep).status()
                )
        );
    }

    /// Instance receivers (`obj.x`, explicit `self.x`) still resolve to the shared static storage
    /// route, but each such step publishes a `sema.static_access_via_instance` warning that does
    /// not block compilation. Plain instance-property access must stay warning-free.
    @Test
    void analyzeWarnsWhenInstanceSyntaxAccessesStaticProperty() throws Exception {
        var analyzed = analyze(
                "static_property_instance_access.gd",
                """
                        class_name StaticPropertyInstanceAccess
                        extends RefCounted
                        
                        class Worker:
                            static var shared: int = 7
                            var instance_field: int = 1
                        
                        static var local_shared: int = 3
                        
                        func ping(worker: Worker) -> int:
                            worker.shared += 1
                            self.local_shared = worker.instance_field
                            return worker.shared
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var sharedSteps = findNodes(pingFunction, AttributePropertyStep.class, step -> step.name().equals("shared"));
        assertEquals(2, sharedSteps.size());
        for (var sharedStep : sharedSteps) {
            var resolved = analyzed.analysisData().resolvedMembers().get(sharedStep);
            assertNotNull(resolved);
            assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolved.status());
            assertEquals(FrontendBindingKind.PROPERTY, resolved.bindingKind());
            // INSTANCE receiver kind preserves the source syntax while the route targets the
            // declaring class's shared static storage.
            assertEquals(FrontendReceiverKind.INSTANCE, resolved.receiverKind());
            var declarationSite = assertInstanceOf(PropertyDef.class, resolved.declarationSite());
            assertTrue(declarationSite.isStatic());
        }
        var localStep = findNode(pingFunction, AttributePropertyStep.class, step -> step.name().equals("local_shared"));
        var localResolved = analyzed.analysisData().resolvedMembers().get(localStep);
        assertNotNull(localResolved);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, localResolved.status());
        assertEquals(FrontendBindingKind.PROPERTY, localResolved.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, localResolved.receiverKind());
        assertTrue(assertInstanceOf(PropertyDef.class, localResolved.declarationSite()).isStatic());

        var warnings = diagnosticsByCategory(analyzed.analysisData(), "sema.static_access_via_instance");
        assertEquals(3, warnings.size());
        assertTrue(warnings.stream().allMatch(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.WARNING && diagnostic.range() != null
        ));
        assertTrue(warnings.stream().filter(diagnostic -> diagnostic.message().contains("'shared'"))
                .allMatch(diagnostic -> diagnostic.message().contains(
                                "The property 'shared' is static but was accessed from an instance"
                        ) && diagnostic.message().contains(
                                "'StaticPropertyInstanceAccess__sub__Worker.shared'"
                        )
                ));
        assertTrue(warnings.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("The property 'local_shared' is static but was accessed from an instance")
                        && diagnostic.message().contains("'StaticPropertyInstanceAccess.local_shared'")
        ));
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());

        // Control: the plain instance-property step resolves without any static-access warning.
        var instanceFieldStep = findNode(
                pingFunction,
                AttributePropertyStep.class,
                step -> step.name().equals("instance_field")
        );
        var resolvedField = analyzed.analysisData().resolvedMembers().get(instanceFieldStep);
        assertNotNull(resolvedField);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedField.status());
        assertFalse(assertInstanceOf(PropertyDef.class, resolvedField.declarationSite()).isStatic());
    }

    /// An attribute-subscript step whose named container is a static property publishes the
    /// RESOLVED static member on the subscript anchor (container provenance for body lowering),
    /// while the step's published expression type stays the subscript element type. Instance
    /// containers publish the same provenance shape (RESOLVED instance member) so typed named-route
    /// lowering can consume the declared container type.
    @Test
    void analyzePublishesStaticContainerMemberOnAttributeSubscriptStep() throws Exception {
        var analyzed = analyze(
                "static_container_subscript_chain.gd",
                """
                        class_name StaticContainerChain
                        extends RefCounted
                        
                        static var values: Array[int] = []
                        var plain: Array[int] = []
                        
                        func ping(other: StaticContainerChain) -> int:
                            var picked = other.values[0]
                            var fallback = other.plain[1]
                            return picked + fallback
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var valuesSubscript = findNode(
                pingFunction,
                AttributeSubscriptStep.class,
                step -> step.name().equals("values")
        );
        var containerMember = analyzed.analysisData().resolvedMembers().get(valuesSubscript);
        assertNotNull(containerMember, "static container subscript must publish the static member fact");
        assertAll(
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, containerMember.status()),
                () -> assertEquals(FrontendBindingKind.PROPERTY, containerMember.bindingKind()),
                () -> assertEquals(FrontendReceiverKind.INSTANCE, containerMember.receiverKind()),
                () -> assertTrue(assertInstanceOf(PropertyDef.class, containerMember.declarationSite()).isStatic()),
                () -> assertEquals("StaticContainerChain", containerMember.receiverType().getTypeName())
        );

        // The subscript step's published expression type is the element type, not the container
        // property type hijacked through the member fact.
        var elementType = analyzed.analysisData().expressionTypes().get(valuesSubscript);
        assertNotNull(elementType);
        assertEquals("int", elementType.publishedType().getTypeName());

        // Instance containers publish the same container provenance shape (RESOLVED instance
        // property member). Typed named-route lowering consumes the declared container type.
        var plainSubscript = findNode(
                pingFunction,
                AttributeSubscriptStep.class,
                step -> step.name().equals("plain")
        );
        var plainContainerMember = analyzed.analysisData().resolvedMembers().get(plainSubscript);
        assertNotNull(plainContainerMember, "instance container subscript must publish the container member fact");
        assertAll(
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, plainContainerMember.status()),
                () -> assertEquals(FrontendBindingKind.PROPERTY, plainContainerMember.bindingKind()),
                () -> assertFalse(assertInstanceOf(PropertyDef.class, plainContainerMember.declarationSite()).isStatic()),
                () -> assertEquals("Array[int]", plainContainerMember.resultType().getTypeName()),
                () -> assertEquals("StaticContainerChain", plainContainerMember.receiverType().getTypeName())
        );
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
    }

    /// Receiver-shape coverage for the same publication: explicitly typed locals, `self` and
    /// call-result receivers must all publish the static container member; an untyped local
    /// inferred through `new()` does as well.
    @Test
    void analyzePublishesStaticContainerMemberAcrossReceiverShapes() throws Exception {
        var analyzed = analyze(
                "static_container_subscript_receiver_shapes.gd",
                """
                        class_name StaticContainerReceiverShapes
                        extends RefCounted
                        
                        static var values: Array[int] = []
                        
                        static func make_worker() -> StaticContainerReceiverShapes:
                            return StaticContainerReceiverShapes.new()
                        
                        func read_via_typed_local() -> int:
                            var worker: StaticContainerReceiverShapes = StaticContainerReceiverShapes.new()
                            return worker.values[0]
                        
                        func write_via_self(v: int) -> void:
                            self.values[1] = v
                        
                        func compound_via_call_receiver(v: int) -> void:
                            make_worker().values[0] += v
                        """
        );

        var subscriptSteps = findNodes(
                analyzed.unit().ast(),
                AttributeSubscriptStep.class,
                step -> step.name().equals("values")
        );
        assertEquals(3, subscriptSteps.size());
        for (var step : subscriptSteps) {
            var member = analyzed.analysisData().resolvedMembers().get(step);
            assertNotNull(member, "missing static container member on subscript step at " + step.range());
            assertEquals(FrontendMemberResolutionStatus.RESOLVED, member.status());
            assertTrue(assertInstanceOf(PropertyDef.class, member.declarationSite()).isStatic());
        }
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
    }

    @Test
    void analyzePublishesBareBuiltinAndObjectNewConstructorsOnSharedCallSurface() throws Exception {
        var analyzed = analyze(
                "constructor_surface_routes.gd",
                """
                        class_name ConstructorSurfaceRoutes
                        extends RefCounted
                        
                        class Worker:
                            func _init():
                                pass
                        
                        func ping():
                            Array()
                            Vector3i(1, 2, 3)
                            Node.new()
                            Worker.new()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var arrayCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("Array")
        );
        var vectorCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("Vector3i")
        );
        var newSteps = findNodes(pingFunction, AttributeCallStep.class, step -> step.name().equals("new"));
        assertEquals(2, newSteps.size());
        var nodeNewStep = newSteps.getFirst();
        var workerNewStep = newSteps.getLast();

        var resolvedArray = analyzed.analysisData().resolvedCalls().get(arrayCall);
        var resolvedVector = analyzed.analysisData().resolvedCalls().get(vectorCall);
        var resolvedNode = analyzed.analysisData().resolvedCalls().get(nodeNewStep);
        var resolvedWorker = analyzed.analysisData().resolvedCalls().get(workerNewStep);

        assertAll(
                () -> assertNotNull(resolvedArray),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedArray.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedArray.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedArray.receiverKind()),
                () -> assertEquals(List.of(), resolvedArray.argumentTypes()),
                () -> assertNotNull(resolvedVector),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedVector.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedVector.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedVector.receiverKind()),
                () -> assertEquals(
                        List.of("int", "int", "int"),
                        resolvedVector.argumentTypes().stream().map(GdType::getTypeName).toList()
                ),
                () -> assertNotNull(resolvedNode),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedNode.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedNode.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedNode.receiverKind()),
                () -> assertEquals(List.of(), resolvedNode.argumentTypes()),
                () -> assertNotNull(resolvedWorker),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedWorker.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedWorker.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedWorker.receiverKind()),
                () -> assertEquals(List.of(), resolvedWorker.argumentTypes())
        );
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsParameterizedGdccConstructorsFailClosed() throws Exception {
        var analyzed = analyze(
                "parameterized_gdcc_constructor_route.gd",
                """
                        class_name ParameterizedGdccConstructorRoute
                        extends RefCounted
                        
                        class Worker:
                            func _init(value: int):
                                pass
                        
                        func ping(seed):
                            Worker.new(seed)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var workerNewStep = findNode(pingFunction, AttributeCallStep.class, step -> step.name().equals("new"));
        var failedCall = analyzed.analysisData().resolvedCalls().get(workerNewStep);

        assertAll(
                () -> assertNotNull(failedCall),
                () -> assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, failedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, failedCall.receiverKind()),
                () -> assertTrue(failedCall.detailReason().contains("does not support arguments"), failedCall.detailReason())
        );
    }

    @Test
    void analyzeTargetsSingleArgVariantBuiltinConstructorsWithoutRelaxingBareObjectRoutes() throws Exception {
        var analyzed = analyze(
                "variant_builtin_constructor_route.gd",
                """
                        class_name VariantBuiltinConstructorRoute
                        extends RefCounted
                        
                        func ping(plain: Array, seed: Variant):
                            int(plain[0])
                            String(plain[0])
                            Array(seed)
                            Dictionary(seed)
                            Node(seed)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var intCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("int")
        );
        var stringCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("String")
        );
        var arrayCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("Array")
        );
        var dictionaryCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("Dictionary")
        );
        var nodeCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("Node")
        );

        var intType = analyzed.analysisData().expressionTypes().get(intCall);
        var stringType = analyzed.analysisData().expressionTypes().get(stringCall);
        var arrayType = analyzed.analysisData().expressionTypes().get(arrayCall);
        var dictionaryType = analyzed.analysisData().expressionTypes().get(dictionaryCall);
        var nodeType = analyzed.analysisData().expressionTypes().get(nodeCall);
        var resolvedInt = analyzed.analysisData().resolvedCalls().get(intCall);
        var resolvedString = analyzed.analysisData().resolvedCalls().get(stringCall);
        var resolvedArray = analyzed.analysisData().resolvedCalls().get(arrayCall);
        var resolvedDictionary = analyzed.analysisData().resolvedCalls().get(dictionaryCall);
        var failedNode = analyzed.analysisData().resolvedCalls().get(nodeCall);
        var unsafeDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsafe_call_argument");

        assertAll(
                () -> {
                    assertNotNull(intType);
                    assertEquals(FrontendExpressionTypeStatus.RESOLVED, intType.status());
                    assertNotNull(resolvedInt);
                    assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedInt.status());
                    assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedInt.callKind());
                    assertEquals(FrontendReceiverKind.TYPE_META, resolvedInt.receiverKind());
                    assertEquals(List.of(GdVariantType.VARIANT), resolvedInt.argumentTypes());
                },
                () -> {
                    assertNotNull(stringType);
                    assertEquals(FrontendExpressionTypeStatus.RESOLVED, stringType.status());
                    assertNotNull(resolvedString);
                    assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedString.status());
                    assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedString.callKind());
                    assertEquals(FrontendReceiverKind.TYPE_META, resolvedString.receiverKind());
                    assertEquals(List.of(GdVariantType.VARIANT), resolvedString.argumentTypes());
                },
                () -> {
                    assertNotNull(arrayType);
                    assertEquals(FrontendExpressionTypeStatus.RESOLVED, arrayType.status());
                    assertNotNull(resolvedArray);
                    assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedArray.status());
                    assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedArray.callKind());
                    assertEquals(FrontendReceiverKind.TYPE_META, resolvedArray.receiverKind());
                    assertEquals(List.of(GdVariantType.VARIANT), resolvedArray.argumentTypes());
                },
                () -> {
                    assertNotNull(dictionaryType);
                    assertEquals(FrontendExpressionTypeStatus.RESOLVED, dictionaryType.status());
                    assertNotNull(resolvedDictionary);
                    assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedDictionary.status());
                    assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedDictionary.callKind());
                    assertEquals(FrontendReceiverKind.TYPE_META, resolvedDictionary.receiverKind());
                    assertEquals(List.of(GdVariantType.VARIANT), resolvedDictionary.argumentTypes());
                },
                () -> {
                    assertNotNull(nodeType);
                    assertEquals(FrontendExpressionTypeStatus.FAILED, nodeType.status());
                    var detailReason = nodeType.detailReason();
                    assertNotNull(detailReason);
                    assertTrue(detailReason.contains("Node.new(...)"));
                    assertNull(failedNode);
                },
                () -> assertEquals(4, unsafeDiagnostics.size()),
                () -> assertEquals(
                        4,
                        unsafeDiagnostics.stream()
                                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.WARNING)
                                .count()
                ),
                () -> assertTrue(unsafeDiagnostics.stream().allMatch(diagnostic -> diagnostic.message().contains("Variant"))),
                () -> assertTrue(unsafeDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("int(...)"))),
                () -> assertTrue(unsafeDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("String(...)"))),
                () -> assertTrue(unsafeDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("Array(...)"))),
                () -> assertTrue(unsafeDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("Dictionary(...)"))),
                () -> assertTrue(unsafeDiagnostics.stream().noneMatch(diagnostic -> diagnostic.message().contains("Node(...)")))
        );
    }

    @Test
    void analyzeKeepsGenericBuiltinConstructorRankingFailClosedForMultiArgumentVariantAmbiguity() throws Exception {
        var analyzed = analyze(
                "ambiguous_multi_arg_builtin_constructor_route.gd",
                """
                        class_name AmbiguousMultiArgBuiltinConstructorRoute
                        extends RefCounted
                        
                        func ping(first: Variant, second: Variant):
                            String(first, second)
                        """,
                registryWithAmbiguousStringPairConstructors()
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var stringCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("String")
        );

        var failedType = analyzed.analysisData().expressionTypes().get(stringCall);
        var failedCall = analyzed.analysisData().resolvedCalls().get(stringCall);

        assertAll(
                () -> assertNotNull(failedType),
                () -> assertEquals(FrontendExpressionTypeStatus.FAILED, failedType.status()),
                () -> {
                    var detailReason = failedType.detailReason();
                    assertNotNull(detailReason);
                    assertTrue(detailReason.contains("Ambiguous constructor overload"));
                },
                () -> assertNotNull(failedCall),
                () -> assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, failedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, failedCall.receiverKind()),
                () -> {
                    var detailReason = failedCall.detailReason();
                    assertNotNull(detailReason);
                    assertTrue(detailReason.contains("Ambiguous constructor overload"));
                }
        );
    }

    @Test
    void analyzePrefersMoreSpecificBareBuiltinConstructorOverVariantFallback() throws Exception {
        var analyzed = analyze(
                "specific_builtin_constructor_route.gd",
                """
                        class_name SpecificBuiltinConstructorRoute
                        extends RefCounted
                        
                        func ping():
                            String("seed")
                        """,
                registryWithSpecificStringConstructors()
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var stringCall = findNode(
                pingFunction,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("String")
        );

        var resolvedType = analyzed.analysisData().expressionTypes().get(stringCall);
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(stringCall);

        assertAll(
                () -> assertNotNull(resolvedType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, resolvedType.status()),
                () -> assertNotNull(resolvedCall),
                () -> assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, resolvedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, resolvedCall.receiverKind()),
                () -> assertInstanceOf(ExtensionBuiltinClass.ConstructorInfo.class, resolvedCall.declarationSite()),
                () -> assertEquals(
                        "String",
                        assertInstanceOf(
                                ExtensionBuiltinClass.ConstructorInfo.class,
                                resolvedCall.declarationSite()
                        ).arguments().getFirst().type()
                ),
                () -> assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsafe_call_argument").isEmpty())
        );
    }

    @Test
    void analyzeKeepsNonInstantiableEngineConstructorFailureReasonPrecise() throws Exception {
        var analyzed = analyze(
                "non_instantiable_engine_constructor_route.gd",
                """
                        class_name NonInstantiableEngineConstructorRoute
                        extends RefCounted
                        
                        func ping():
                            Node.new()
                        """,
                registryWithNonInstantiableNode()
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var nodeNewStep = findNode(
                pingFunction,
                AttributeCallStep.class,
                step -> step.name().equals("new")
        );

        var failedCall = analyzed.analysisData().resolvedCalls().get(nodeNewStep);

        assertAll(
                () -> assertNotNull(failedCall),
                () -> assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status()),
                () -> assertEquals(FrontendCallResolutionKind.CONSTRUCTOR, failedCall.callKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, failedCall.receiverKind()),
                () -> assertTrue(failedCall.detailReason().contains("Node")),
                () -> assertTrue(failedCall.detailReason().contains("is not instantiable"))
        );
    }

    @Test
    void analyzePublishesBinaryArgumentFactsWithoutCascadingSuffixMisses() throws Exception {
        var analyzed = analyze(
                "deferred_suffix.gd",
                """
                        class_name DeferredSuffix
                        extends RefCounted
                        
                        func build(value: int) -> String:
                            return ""
                        
                        func ping():
                            self.build(1 + 2).length
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var buildStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("build"));
        var lengthStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("length"));

        var resolvedCall = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(resolvedCall);
        // The binary argument is finalized during the bounded retry window, so the suffix member is
        // resolved once instead of cascading into a second dynamic or missing-member diagnostic.
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind());
        var resolvedLength = analyzed.analysisData().resolvedMembers().get(lengthStep);
        assertNotNull(resolvedLength);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedLength.status());
        assertEquals(FrontendBindingKind.METHOD, resolvedLength.bindingKind());
        assertEquals(1, analyzed.analysisData().resolvedMembers().size());
        assertEquals(1, analyzed.analysisData().resolvedCalls().size());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeResolvesChainWhenGetNodeArgumentMatchesNodeParameter() throws Exception {
        var analyzed = analyze(
                "get_node_argument_route.gd",
                """
                        class_name GetNodeArgumentRoute
                        extends Node
                        
                        func build(value: Node) -> String:
                            return ""
                        
                        func ping(flag):
                            self.build($Camera3D).length
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var buildStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("build"));
        var lengthStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("length"));
        var getNode = findNode(chainStatement, GetNodeExpression.class, ignored -> true);

        // The get-node argument resolves to Node, so the outer call and the trailing property
        // suffix resolve through the ordinary chain pipeline with no deferred boundary left.
        var getNodeType = analyzed.analysisData().expressionTypes().get(getNode);
        assertNotNull(getNodeType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, getNodeType.status());
        assertEquals(new GdObjectType("Node"), getNodeType.publishedType());

        var buildCall = analyzed.analysisData().resolvedCalls().get(buildStep);
        assertNotNull(buildCall);
        assertEquals(
                FrontendCallResolutionStatus.RESOLVED,
                buildCall.status(),
                String.valueOf(buildCall.detailReason())
        );
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, buildCall.callKind());
        var lengthMember = analyzed.analysisData().resolvedMembers().get(lengthStep);
        assertNotNull(lengthMember);
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeFailsGetNodeArgumentOutsideNodeDerivedClass() throws Exception {
        var analyzed = analyze(
                "get_node_argument_non_node.gd",
                """
                        class_name GetNodeArgumentNonNode
                        extends RefCounted
                        
                        func build(value: int) -> String:
                            return ""
                        
                        func ping(flag):
                            self.build($Camera3D).length
                        """
        );

        // The class does not inherit from Node, so the get-node argument fails with an upstream
        // expression-resolution error anchored on the get-node range. The chain then applies its
        // standard failed-argument stop: the `build` call publishes an argument-unavailable error
        // and the `length` suffix is never speculatively resolved.
        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var getNode = findNode(chainStatement, GetNodeExpression.class, ignored -> true);
        var lengthStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("length"));
        var getNodeType = analyzed.analysisData().expressionTypes().get(getNode);
        assertNotNull(getNodeType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, getNodeType.status());
        var upstreamErrors = diagnosticsByCategory(analyzed.analysisData(), "sema.expression_resolution").stream()
                .filter(diagnostic -> diagnostic.range().equals(FrontendRange.fromAstRange(getNode.range())))
                .toList();
        assertEquals(1, upstreamErrors.size(), () -> analyzed.analysisData().diagnostics().asList().toString());
        assertTrue(upstreamErrors.getFirst().message().startsWith("Get-node expression"));
        var callErrors = diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution");
        assertEquals(1, callErrors.size());
        assertTrue(callErrors.getFirst().message().contains("Argument #1 type is unavailable"));
        assertNull(analyzed.analysisData().resolvedMembers().get(lengthStep));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
    }

    @Test
    void analyzeResolvesGetNodeChainHeadThroughFallbackReceiver() throws Exception {
        var analyzed = analyze(
                "get_node_chain_head.gd",
                """
                        class_name GetNodeChainHead
                        extends Node
                        
                        func ping():
                            $Camera3D.name
                            %Foo.get_name()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var propertyStatement = assertInstanceOf(
                ExpressionStatement.class,
                pingFunction.body().statements().get(0)
        );
        var callStatement = assertInstanceOf(
                ExpressionStatement.class,
                pingFunction.body().statements().get(1)
        );
        var nameStep = findNode(propertyStatement, AttributePropertyStep.class, step -> step.name().equals("name"));
        var getNameStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("get_name"));

        // `$Foo.name` / `%Foo.get_name()`: the chain head falls back to the ordinary expression
        // typing pipeline, so the published RESOLVED(Node) type becomes the receiver state and
        // the suffix steps resolve against the engine Node surface.
        var nameMember = analyzed.analysisData().resolvedMembers().get(nameStep);
        assertNotNull(nameMember);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, nameMember.status());
        var getNameCall = analyzed.analysisData().resolvedCalls().get(getNameStep);
        assertNotNull(getNameCall);
        assertEquals(
                FrontendCallResolutionStatus.RESOLVED,
                getNameCall.status(),
                String.valueOf(getNameCall.detailReason())
        );
        for (var getNode : findNodes(pingFunction, GetNodeExpression.class, ignored -> true)) {
            var getNodeType = analyzed.analysisData().expressionTypes().get(getNode);
            assertNotNull(getNodeType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, getNodeType.status());
            assertEquals(new GdObjectType("Node"), getNodeType.publishedType());
        }
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeUsesDynamicArgumentVariantToKeepOuterCallResolvable() throws Exception {
        var analyzed = analyze(
                "dynamic_argument_route.gd",
                """
                        class_name DynamicArgumentRoute
                        extends RefCounted
                        
                        func consume(value) -> int:
                            return 1
                        
                        func ping(worker):
                            self.consume(worker.ping())
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var callStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var consumeStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("consume"));
        var pingStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("ping"));

        var innerDynamicCall = analyzed.analysisData().resolvedCalls().get(pingStep);
        assertNotNull(innerDynamicCall);
        assertEquals(FrontendCallResolutionStatus.DYNAMIC, innerDynamicCall.status());

        var outerResolvedCall = analyzed.analysisData().resolvedCalls().get(consumeStep);
        assertNotNull(outerResolvedCall);
        assertEquals(
                FrontendCallResolutionStatus.RESOLVED,
                outerResolvedCall.status(),
                String.valueOf(outerResolvedCall.detailReason())
        );
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, outerResolvedCall.callKind());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeUsesTypedPlainSubscriptArgumentsToKeepOuterCallExact() throws Exception {
        var analyzed = analyze(
                "subscript_argument_route.gd",
                """
                        class_name SubscriptArgumentRoute
                        extends RefCounted
                        
                        func consume(value: int) -> int:
                            return value
                        
                        func ping(items: Array[int]):
                            self.consume(items[0])
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var callStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var consumeStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("consume"));

        var resolvedCall = analyzed.analysisData().resolvedCalls().get(consumeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsValueRequiredNestedAssignmentFailClosedForDynamicTargets() throws Exception {
        var analyzed = analyze(
                "dynamic_assignment_argument_route.gd",
                """
                        class_name DynamicAssignmentArgumentRoute
                        extends RefCounted
                        
                        func consume(value: int) -> int:
                            return value
                        
                        func ping(dynamic_value):
                            self.consume(dynamic_value[0] = 1)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var callStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var consumeStep = findNode(callStatement, AttributeCallStep.class, step -> step.name().equals("consume"));
        var assignment = assertInstanceOf(AssignmentExpression.class, consumeStep.arguments().getFirst());
        assertInstanceOf(SubscriptExpression.class, assignment.left());

        var data = analyzed.analysisData();
        assertTrue(data.skippedSubtreeRoots().containsKey(callStatement));
        assertNull(data.resolvedCalls().get(consumeStep));
        assertNull(data.expressionTypes().get(consumeStep));
        assertNull(data.expressionTypes().get(assignment));
        assertNull(data.expressionTypes().get(callStatement.expression()));

        var recoveries = analyzed.unit().parseRecoveries();
        assertEquals(1, recoveries.size());
        var recovery = recoveries.getFirst();
        assertSame(callStatement, recovery.owner());
        assertEquals("expression", recovery.facet());
        assertEquals("parse.assignment.disallowed_in_expression", recovery.code());
        var range = recovery.range();
        assertNotNull(range);
        var operatorOffset = analyzed.unit().source().indexOf(" = 1") + 1;
        assertEquals(operatorOffset, range.startByte());
        assertEquals(operatorOffset + 1, range.endByte());
        var errors = data.diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                .toList();
        assertEquals(1, errors.size(), errors::toString);
        assertEquals(recovery.code(), errors.getFirst().category());
        assertEquals(range, errors.getFirst().range());
        assertTrue(diagnosticsByCategory(data, "sema.deferred_chain_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsExactSuffixAfterAttributeSubscriptStep() throws Exception {
        var analyzed = analyze(
                "attribute_subscript_suffix.gd",
                """
                        class_name AttributeSubscriptSuffix
                        extends RefCounted
                        
                        class Item:
                            var payload: int = 1
                        
                        class Holder:
                            var items: Array[Item] = []
                        
                        func ping(holder: Holder):
                            holder.items[0].payload
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var itemsStep = findNode(chainStatement, AttributeSubscriptStep.class, step -> step.name().equals("items"));
        var payloadStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("payload"));

        var itemsMember = analyzed.analysisData().resolvedMembers().get(itemsStep);
        assertNotNull(itemsMember, "instance container subscript must publish the container member fact");
        assertAll(
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, itemsMember.status()),
                () -> assertEquals(FrontendBindingKind.PROPERTY, itemsMember.bindingKind()),
                () -> assertEquals("Array[AttributeSubscriptSuffix__sub__Item]", itemsMember.resultType().getTypeName())
        );

        var resolvedPayload = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(resolvedPayload);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, resolvedPayload.status());
        assertEquals(FrontendBindingKind.PROPERTY, resolvedPayload.bindingKind());
        var resolvedPayloadType = resolvedPayload.resultType();
        assertNotNull(resolvedPayloadType);
        assertEquals("int", resolvedPayloadType.getTypeName());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzeReportsUnsupportedBoundaryForAttributeSubscriptKeyedBuiltinRoute() throws Exception {
        var analyzed = analyze(
                "attribute_subscript_keyed_unsupported.gd",
                """
                        class_name AttributeSubscriptKeyedUnsupported
                        extends RefCounted
                        
                        class Holder:
                            var text: String = ""
                        
                        func ping(holder: Holder):
                            holder.text[0].length
                        """,
                registryWithKeyedStringBuiltin()
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var lengthStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("length"));

        assertNull(analyzed.analysisData().resolvedMembers().get(lengthStep));

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(1, unsupportedDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, unsupportedDiagnostics.getFirst().severity());
        assertTrue(unsupportedDiagnostics.getFirst().message().contains("keyed access metadata"));
    }

    @Test
    void analyzePublishesMethodReferenceMembersAsCallableValues() throws Exception {
        var analyzed = analyze(
                "method_reference_members.gd",
                """
                        class_name MethodReferenceMembers
                        extends RefCounted
                        
                        class Worker:
                            static func build() -> int:
                                return 1
                        
                        func helper() -> int:
                            return 1
                        
                        func ping():
                            self.helper
                            Worker.build
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var instanceReferenceStep = findNode(
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()),
                AttributePropertyStep.class,
                step -> step.name().equals("helper")
        );
        var staticReferenceStep = findNode(
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)),
                AttributePropertyStep.class,
                step -> step.name().equals("build")
        );

        var instanceReference = analyzed.analysisData().resolvedMembers().get(instanceReferenceStep);
        assertNotNull(instanceReference);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, instanceReference.status());
        assertEquals(FrontendBindingKind.METHOD, instanceReference.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, instanceReference.receiverKind());
        assertInstanceOf(GdCallableType.class, instanceReference.resultType());

        var staticReference = analyzed.analysisData().resolvedMembers().get(staticReferenceStep);
        assertNotNull(staticReference);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, staticReference.status());
        assertEquals(FrontendBindingKind.STATIC_METHOD, staticReference.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, staticReference.receiverKind());
        assertInstanceOf(GdCallableType.class, staticReference.resultType());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzeUsesCallableReceiverForBareFunctionHeadChains() throws Exception {
        var analyzed = analyze(
                "callable_head_chain.gd",
                """
                        class_name CallableHeadChain
                        extends RefCounted
                        
                        func helper() -> int:
                            return 1
                        
                        func ping():
                            helper.call()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var callStep = findNode(
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()),
                AttributeCallStep.class,
                step -> step.name().equals("call")
        );

        var resolvedCall = analyzed.analysisData().resolvedCalls().get(callStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedCall.receiverKind());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeResolvesCallableBindAndCallableHeadVariants() throws Exception {
        var analyzed = analyze(
                "callable_bind_and_head_variants.gd",
                """
                        class_name CallableBindAndHeadVariants
                        extends RefCounted
                        
                        class Worker:
                            static func build(value: int) -> int:
                                return value
                        
                        func helper(value: int) -> int:
                            return value
                        
                        func ping(items: Array[Callable], dict: Dictionary[String, Callable]):
                            helper.bind(1)
                            self.helper.bind(1)
                            Worker.build.bind(1)
                            self.helper.call()
                            Worker.build.call()
                            items[0].bind(1)
                            dict["cb"].call()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statements = pingFunction.body().statements();
        var bareBindStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(0)),
                AttributeCallStep.class,
                step -> step.name().equals("bind")
        );
        var selfBindStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(1)),
                AttributeCallStep.class,
                step -> step.name().equals("bind")
        );
        var staticBindStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(2)),
                AttributeCallStep.class,
                step -> step.name().equals("bind")
        );
        var selfCallStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(3)),
                AttributeCallStep.class,
                step -> step.name().equals("call")
        );
        var staticCallStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(4)),
                AttributeCallStep.class,
                step -> step.name().equals("call")
        );
        var subscriptBindStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(5)),
                AttributeCallStep.class,
                step -> step.name().equals("bind")
        );
        var dictCallStep = findNode(
                assertInstanceOf(ExpressionStatement.class, statements.get(6)),
                AttributeCallStep.class,
                step -> step.name().equals("call")
        );

        for (var bindStep : List.of(bareBindStep, selfBindStep, staticBindStep, subscriptBindStep)) {
            var resolvedBind = analyzed.analysisData().resolvedCalls().get(bindStep);
            assertNotNull(resolvedBind);
            assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBind.status());
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedBind.callKind());
            assertEquals(FrontendReceiverKind.INSTANCE, resolvedBind.receiverKind());
            assertEquals("Callable", resolvedBind.returnType().getTypeName());
        }

        for (var callStep : List.of(selfCallStep, staticCallStep, dictCallStep)) {
            var resolvedCall = analyzed.analysisData().resolvedCalls().get(callStep);
            assertNotNull(resolvedCall);
            assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedCall.callKind());
            assertEquals(FrontendReceiverKind.INSTANCE, resolvedCall.receiverKind());
            assertEquals(GdVariantType.VARIANT, resolvedCall.returnType());
        }

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePropagatesBlockedBareCallArgumentsThroughChainPath() throws Exception {
        var analyzed = analyze(
                "blocked_bare_call_chain_path.gd",
                """
                        class_name BlockedBareCallChainPath
                        extends RefCounted
                        
                        class Target:
                            func consume(value: int) -> int:
                                return value
                        
                        func helper(value: int) -> int:
                            return value
                        
                        static func ping_static(target: Target, value: int):
                            target.consume(helper(value))
                        """
        );

        var pingStaticFunction = findFunction(analyzed.unit().ast(), "ping_static");
        var chainExpression = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingStaticFunction.body().statements().getFirst()).expression()
        );
        var consumeStep = findNode(chainExpression, AttributeCallStep.class, step -> step.name().equals("consume"));
        var blockedBareCall = findNode(
                chainExpression,
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("helper")
        );

        var blockedBareCallType = analyzed.analysisData().expressionTypes().get(blockedBareCall);
        assertNotNull(blockedBareCallType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedBareCallType.status());
        assertNotNull(blockedBareCallType.publishedType());
        assertEquals("int", blockedBareCallType.publishedType().getTypeName());
        var publishedBlockedBareCall = analyzed.analysisData().resolvedCalls().get(blockedBareCall);
        assertNotNull(publishedBlockedBareCall);
        assertEquals(FrontendCallResolutionStatus.BLOCKED, publishedBlockedBareCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, publishedBlockedBareCall.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, publishedBlockedBareCall.receiverKind());
        assertEquals(List.of("int"), publishedBlockedBareCall.argumentTypes().stream().map(GdType::getTypeName).toList());
        assertEquals("int", publishedBlockedBareCall.returnType().getTypeName());

        var outerChainType = analyzed.analysisData().expressionTypes().get(chainExpression);
        assertNotNull(outerChainType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, outerChainType.status());
        assertNull(outerChainType.publishedType());
        assertTrue(outerChainType.detailReason().contains("Argument #1 is blocked"));

        assertNull(analyzed.analysisData().resolvedCalls().get(consumeStep));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzeResolvesBareCallArgumentDependenciesInsideChainCalls() throws Exception {
        var analyzed = analyze(
                "bare_call_chain_argument.gd",
                """
                        class_name BareCallChainArgument
                        extends RefCounted
                        
                        func helper() -> int:
                            return 1
                        
                        func consume(value: int) -> int:
                            return value
                        
                        func ping():
                            self.consume(helper())
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var bareCall = findNode(
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()),
                CallExpression.class,
                candidate -> candidate.callee() instanceof IdentifierExpression identifier
                        && identifier.name().equals("helper")
        );
        var consumeStep = findNode(
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()),
                AttributeCallStep.class,
                step -> step.name().equals("consume")
        );
        var resolvedBareCall = analyzed.analysisData().resolvedCalls().get(bareCall);
        assertNotNull(resolvedBareCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedBareCall.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedBareCall.callKind());
        assertEquals(FrontendReceiverKind.INSTANCE, resolvedBareCall.receiverKind());
        assertEquals(List.of(), resolvedBareCall.argumentTypes());
        assertEquals("int", resolvedBareCall.returnType().getTypeName());

        var resolvedConsume = analyzed.analysisData().resolvedCalls().get(consumeStep);
        assertNotNull(resolvedConsume);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedConsume.status());
        assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, resolvedConsume.callKind());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.deferred_chain_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzePublishesStaticLoadFactsForGlobalEnumBuiltinAndEngineConstants() throws Exception {
        var analyzed = analyze(
                "static_load_routes.gd",
                """
                        class_name StaticLoadRoutes
                        extends Node
                        
                        func ping():
                            Side.SIDE_LEFT
                            Vector3.BACK
                            Node.NOTIFICATION_ENTER_TREE
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var enumStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var builtinStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var engineStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2));

        var enumLoad = analyzed.analysisData().resolvedMembers().get(
                findNode(enumStatement, AttributePropertyStep.class, step -> step.name().equals("SIDE_LEFT"))
        );
        assertNotNull(enumLoad);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, enumLoad.status());
        assertEquals(FrontendBindingKind.CONSTANT, enumLoad.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, enumLoad.receiverKind());
        var enumResultType = enumLoad.resultType();
        assertNotNull(enumResultType);
        assertEquals("int", enumResultType.getTypeName());

        var builtinLoad = analyzed.analysisData().resolvedMembers().get(
                findNode(builtinStatement, AttributePropertyStep.class, step -> step.name().equals("BACK"))
        );
        assertNotNull(builtinLoad);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, builtinLoad.status());
        var builtinResultType = builtinLoad.resultType();
        assertNotNull(builtinResultType);
        assertEquals("Vector3", builtinResultType.getTypeName());

        var engineLoad = analyzed.analysisData().resolvedMembers().get(
                findNode(engineStatement, AttributePropertyStep.class, step -> step.name().equals("NOTIFICATION_ENTER_TREE"))
        );
        assertNotNull(engineLoad);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, engineLoad.status());
        var engineResultType = engineLoad.resultType();
        assertNotNull(engineResultType);
        assertEquals("int", engineResultType.getTypeName());

        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePublishesInheritedEngineStaticLoadFacts() throws Exception {
        var analyzed = analyze(
                "inherited_engine_static_load_routes.gd",
                """
                        class_name InheritedEngineStaticLoadRoutes
                        extends RefCounted
                        
                        func ping():
                            ChildInput.PARENT_LIMIT
                            ChildInput.PARENT_MOUSE_MODE
                        """,
                new ClassRegistry(inheritedEngineStaticFixtureApi())
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var constantStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var enumStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var constantLoad = analyzed.analysisData().resolvedMembers().get(
                findNode(constantStatement, AttributePropertyStep.class, step -> step.name().equals("PARENT_LIMIT"))
        );
        var enumLoad = analyzed.analysisData().resolvedMembers().get(
                findNode(enumStatement, AttributePropertyStep.class, step -> step.name().equals("PARENT_MOUSE_MODE"))
        );

        assertAll(
                () -> assertNotNull(constantLoad),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, constantLoad.status()),
                () -> assertEquals(FrontendBindingKind.CONSTANT, constantLoad.bindingKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, constantLoad.receiverKind()),
                () -> assertNotNull(constantLoad.resultType()),
                () -> assertEquals("int", constantLoad.resultType().getTypeName()),
                () -> assertNotNull(enumLoad),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, enumLoad.status()),
                () -> assertEquals(FrontendBindingKind.CONSTANT, enumLoad.bindingKind()),
                () -> assertEquals(FrontendReceiverKind.TYPE_META, enumLoad.receiverKind()),
                () -> assertNotNull(enumLoad.resultType()),
                () -> assertEquals("int", enumLoad.resultType().getTypeName())
        );
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePublishesBuiltinInstancePropertyFactsAndKeepsMissingMemberAsFailure() throws Exception {
        var analyzed = analyze(
                "builtin_instance_property_routes.gd",
                """
                        class_name BuiltinInstancePropertyRoutes
                        extends RefCounted
                        
                        func ping(vector: Vector3):
                            vector.x
                            Basis.IDENTITY.x
                            vector.missing
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var vectorStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var basisStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var missingStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2));

        var vectorX = analyzed.analysisData().resolvedMembers().get(
                findNode(vectorStatement, AttributePropertyStep.class, step -> step.name().equals("x"))
        );
        assertNotNull(vectorX);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, vectorX.status());
        assertEquals(FrontendBindingKind.PROPERTY, vectorX.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, vectorX.receiverKind());
        assertNotNull(vectorX.resultType());
        assertEquals("float", vectorX.resultType().getTypeName());

        var basisX = analyzed.analysisData().resolvedMembers().get(
                findNode(basisStatement, AttributePropertyStep.class, step -> step.name().equals("x"))
        );
        assertNotNull(basisX);
        assertEquals(FrontendMemberResolutionStatus.RESOLVED, basisX.status());
        assertEquals(FrontendBindingKind.PROPERTY, basisX.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, basisX.receiverKind());
        assertNotNull(basisX.resultType());
        assertEquals("Vector3", basisX.resultType().getTypeName());

        var missingMember = analyzed.analysisData().resolvedMembers().get(
                findNode(missingStatement, AttributePropertyStep.class, step -> step.name().equals("missing"))
        );
        assertNotNull(missingMember);
        assertEquals(FrontendMemberResolutionStatus.FAILED, missingMember.status());
        assertEquals(FrontendBindingKind.UNKNOWN, missingMember.bindingKind());
        assertEquals(FrontendReceiverKind.INSTANCE, missingMember.receiverKind());
        assertTrue(missingMember.detailReason().contains("missing"));
        assertTrue(missingMember.detailReason().contains("Vector3"));

        assertEquals(1, diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").size());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzeFailsTypeMetaCallToInstanceMethod() throws Exception {
        var analyzed = analyze(
                "failed_static_call.gd",
                """
                        class_name FailedStaticCall
                        extends RefCounted
                        
                        class Worker:
                            func speak():
                                return 1
                        
                        func ping():
                            Worker.speak()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var speakStep = findNode(chainStatement, AttributeCallStep.class, step -> step.name().equals("speak"));

        var failedCall = analyzed.analysisData().resolvedCalls().get(speakStep);
        assertNotNull(failedCall);
        assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, failedCall.callKind());
        assertEquals(FrontendReceiverKind.TYPE_META, failedCall.receiverKind());

        var callDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution");
        assertEquals(1, callDiagnostics.size());
        assertTrue(callDiagnostics.getFirst().message().contains("Static method lookup for 'speak'"));
    }

    @Test
    void analyzeSealsUnsupportedGdccStaticLoadAtBoundary() throws Exception {
        var analyzed = analyze(
                "unsupported_static_load.gd",
                """
                        class_name UnsupportedStaticLoad
                        extends RefCounted
                        
                        class Worker:
                            pass
                        
                        func ping():
                            Worker.VALUE
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var valueStep = findNode(chainStatement, AttributePropertyStep.class, step -> step.name().equals("VALUE"));

        var unsupportedMember = analyzed.analysisData().resolvedMembers().get(valueStep);
        assertNotNull(unsupportedMember);
        assertEquals(FrontendMemberResolutionStatus.UNSUPPORTED, unsupportedMember.status());
        assertEquals(FrontendBindingKind.CONSTANT, unsupportedMember.bindingKind());
        assertEquals(FrontendReceiverKind.TYPE_META, unsupportedMember.receiverKind());

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed.analysisData(), "sema.unsupported_chain_route");
        assertEquals(1, unsupportedDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, unsupportedDiagnostics.getFirst().severity());
        assertTrue(unsupportedDiagnostics.getFirst().message().contains("Static load route on GDCC class"));
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").isEmpty());
    }

    @Test
    void analyzePublishesFailedHeadFailureRoutesAndDiagnostics() throws Exception {
        var analyzed = analyze(
                "head_failure_routes.gd",
                """
                        class_name HeadFailureRoutes
                        extends RefCounted
                        
                        func ping():
                            missing.payload
                            missing_call.speak()
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var failedMemberStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var failedCallStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var payloadStep = findNode(failedMemberStatement, AttributePropertyStep.class, step -> step.name().equals("payload"));
        var speakStep = findNode(failedCallStatement, AttributeCallStep.class, step -> step.name().equals("speak"));

        var failedMember = analyzed.analysisData().resolvedMembers().get(payloadStep);
        assertNotNull(failedMember);
        assertEquals(FrontendMemberResolutionStatus.FAILED, failedMember.status());
        assertEquals(FrontendBindingKind.UNKNOWN, failedMember.bindingKind());
        assertEquals(FrontendReceiverKind.UNKNOWN, failedMember.receiverKind());
        assertTrue(failedMember.detailReason().contains("does not resolve to a published value or type-meta receiver"));

        var failedCall = analyzed.analysisData().resolvedCalls().get(speakStep);
        assertNotNull(failedCall);
        assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status());
        assertEquals(FrontendCallResolutionKind.UNKNOWN, failedCall.callKind());
        assertEquals(FrontendReceiverKind.UNKNOWN, failedCall.receiverKind());
        assertTrue(failedCall.detailReason().contains("does not resolve to a published value or type-meta receiver"));

        assertEquals(2, diagnosticsByCategory(analyzed.analysisData(), "sema.binding").size());
        assertEquals(1, diagnosticsByCategory(analyzed.analysisData(), "sema.member_resolution").size());
        assertEquals(1, diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").size());
    }

    @Test
    void analyzeSelectsChainOverloadByContainerLiteralElementBoundary() throws Exception {
        var analyzed = analyze(
                "chain_container_literal_overload.gd",
                """
                        class_name ChainContainerLiteralOverload
                        extends RefCounted
                        
                        func take(values: Array[int]) -> int:
                            return 1
                        
                        func take(values: Array[String]) -> int:
                            return 2
                        
                        func ping():
                            self.take([1])
                            self.take(["x"])
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var firstStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var secondStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var firstStep = findNode(firstStatement, AttributeCallStep.class, step -> step.name().equals("take"));
        var secondStep = findNode(secondStatement, AttributeCallStep.class, step -> step.name().equals("take"));

        var firstCall = analyzed.analysisData().resolvedCalls().get(firstStep);
        var secondCall = analyzed.analysisData().resolvedCalls().get(secondStep);
        assertNotNull(firstCall);
        assertNotNull(secondCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, firstCall.status());
        assertEquals(FrontendCallResolutionStatus.RESOLVED, secondCall.status());
        assertEquals("Array[int]", firstCall.argumentTypes().getFirst().getTypeName());
        assertEquals("Array[String]", secondCall.argumentTypes().getFirst().getTypeName());
        assertNotNull(firstCall.exactCallableBoundary());
        assertEquals("Array[int]", firstCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
        assertNotNull(secondCall.exactCallableBoundary());
        assertEquals("Array[String]", secondCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
        assertTrue(diagnosticsByCategory(analyzed.analysisData(), "sema.call_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsSameRankTypedContainerChainOverloadAmbiguous() throws Exception {
        var analyzed = analyze(
                "chain_container_literal_same_rank_ambiguous.gd",
                """
                        class_name ChainContainerLiteralSameRankAmbiguous
                        extends RefCounted
                        
                        func take(values: Array[int]) -> int:
                            return 1
                        
                        func take(values: Array[String]) -> int:
                            return 2
                        
                        func ping(payload):
                            self.take(payload)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        // Variant payload ranks equally against Array[int] and Array[String]; must not pick by declaration order.
        assertEquals(FrontendCallResolutionStatus.DYNAMIC, resolvedCall.status());
    }

    @Test
    void analyzePublishesContextualArgumentTypesForStaticMethodChainLiteral() throws Exception {
        var analyzed = analyze(
                "static_chain_container_literal.gd",
                """
                        class_name StaticChainContainerLiteral
                        extends RefCounted
                        
                        static func take(values: Array[int]) -> int:
                            return 1
                        
                        static func take(values: Array[String]) -> int:
                            return 2
                        
                        func ping():
                            StaticChainContainerLiteral.take([1])
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals(FrontendCallResolutionKind.STATIC_METHOD, resolvedCall.callKind());
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
        assertNotNull(resolvedCall.exactCallableBoundary());
        assertEquals("Array[int]", resolvedCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
    }

    @Test
    void analyzeAcceptsEmptyContainerLiteralOnTypedChainParameter() throws Exception {
        var analyzed = analyze(
                "chain_empty_container_literal.gd",
                """
                        class_name ChainEmptyContainerLiteral
                        extends RefCounted
                        
                        func take(values: Array[int]) -> int:
                            return 1
                        
                        func ping():
                            self.take([])
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status(), String.valueOf(resolvedCall.detailReason()));
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
    }

    @Test
    void analyzePrefersTypedEmptyLiteralOverVariantWhenSecondArgumentPresent() throws Exception {
        // Empty literal is vacuously best against Array[int]; Variant overload loses under shared
        // literalAggregateRank (same path as bare/ctor). Also exercises multi-arg aggregation.
        var analyzed = analyze(
                "chain_empty_literal_plus_second_arg.gd",
                """
                        class_name ChainEmptyLiteralPlusSecondArg
                        extends RefCounted
                        
                        func take(values: Array[int], flag: int) -> int:
                            return 1
                        
                        func take(values, flag: int) -> int:
                            return 2
                        
                        func ping():
                            self.take([], 1)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status(), String.valueOf(resolvedCall.detailReason()));
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
        assertNotNull(resolvedCall.exactCallableBoundary());
        assertEquals("Array[int]", resolvedCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
    }

    @Test
    void analyzeKeepsStaticSameRankTypedContainerAmbiguousAsFailed() throws Exception {
        var analyzed = analyze(
                "static_chain_container_literal_same_rank.gd",
                """
                        class_name StaticChainContainerLiteralSameRank
                        extends RefCounted
                        
                        static func take(values: Array[int]) -> int:
                            return 1
                        
                        static func take(values: Array[String]) -> int:
                            return 2
                        
                        func ping(payload):
                            StaticChainContainerLiteralSameRank.take(payload)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        // Static/builtin same-rank typed-container overloads stay fail-closed (not DYNAMIC, not
        // declaration-order pick). Exact message text may include either "Ambiguous overload" or
        // the outer method-lookup wrapper.
        assertEquals(FrontendCallResolutionStatus.FAILED, resolvedCall.status());
        assertNotNull(resolvedCall.detailReason());
        assertFalse(resolvedCall.detailReason().isBlank());
    }

    @Test
    void analyzePrefersFewerOmittedDefaultsOnChainWhenLiteralAggregatesTie() throws Exception {
        // After literalAggregateRank ties, chain fallback must match bare: fewer omitted trailing
        // defaults wins — unary take(Array[int]) omits 0 vs binary omits 1 when calling take([1]).
        var analyzed = analyze(
                "chain_literal_omitted_defaults.gd",
                """
                        class_name ChainLiteralOmittedDefaults
                        extends RefCounted
                        
                        func take(values: Array[int]) -> int:
                            return 1
                        
                        func take(values: Array[int], flag: int = 0) -> int:
                            return 2
                        
                        func ping():
                            self.take([1])
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status(), String.valueOf(resolvedCall.detailReason()));
        assertNotNull(resolvedCall.exactCallableBoundary());
        assertEquals(1, resolvedCall.exactCallableBoundary().fixedParameterTypes().size());
        assertEquals("Array[int]", resolvedCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
    }

    @Test
    void analyzeResolvesMixedLiteralAndScalarChainViaSharedAggregateThenFallback() throws Exception {
        // Multi-arg mixed literal/scalar:
        //   take(Array[float], int) vs take(Array[int], float) with take([1], 1)
        // literalAggregateRank ties on (worst, total); step-4 classic matrix fallback then prefers
        // int→int over int→float, selecting Array[float]+int. Chain must use the same aggregate
        // path as bare/ctor (not packed-int min alone).
        var analyzed = analyze(
                "chain_mixed_literal_scalar_aggregate.gd",
                """
                        class_name ChainMixedLiteralScalarAggregate
                        extends RefCounted
                        
                        func take(values: Array[float], flag: int) -> int:
                            return 1
                        
                        func take(values: Array[int], flag: float) -> int:
                            return 2
                        
                        func ping():
                            self.take([1], 1)
                        """
        );

        var pingFunction = findFunction(analyzed.unit().ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status(), String.valueOf(resolvedCall.detailReason()));
        assertEquals("Array[float]", resolvedCall.argumentTypes().getFirst().getTypeName());
        assertNotNull(resolvedCall.exactCallableBoundary());
        assertEquals("Array[float]", resolvedCall.exactCallableBoundary().fixedParameterTypes().getFirst().getTypeName());
        assertEquals("int", resolvedCall.exactCallableBoundary().fixedParameterTypes().get(1).getTypeName());
    }

    private static @NotNull AnalyzedScript analyze(
            @NotNull String fileName,
            @NotNull String source
    ) throws Exception {
        return analyze(fileName, source, new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static @NotNull AnalyzedScript analyze(
            @NotNull String fileName,
            @NotNull String source,
            @NotNull ClassRegistry registry
    ) {
        return analyze(fileName, source, registry, Map.of());
    }

    private static @NotNull AnalyzedScript analyze(
            @NotNull String fileName,
            @NotNull String source,
            @NotNull ClassRegistry registry,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        var diagnostics = new DiagnosticManager();
        var parserService = new GdScriptParserService();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, diagnostics);
        var analysisData = new FrontendSemanticAnalyzer().analyze(
                new FrontendModule("test_module", List.of(unit), topLevelCanonicalNameMap),
                registry,
                diagnostics
        );
        return new AnalyzedScript(unit, analysisData);
    }

    private static @NotNull ClassRegistry registryWithKeyedStringBuiltin() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var patchedBuiltins = api.builtinClasses().stream()
                .map(FrontendBodyOwnerProceduresChainBindingTest::withKeyedStringBuiltin)
                .toList();
        return new ClassRegistry(new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                patchedBuiltins,
                api.classes(),
                api.singletons(),
                api.nativeStructures()
        ));
    }

    private static @NotNull ClassRegistry registryWithAmbiguousStringPairConstructors() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var patchedBuiltins = api.builtinClasses().stream()
                .map(FrontendBodyOwnerProceduresChainBindingTest::withAmbiguousStringPairConstructors)
                .toList();
        return new ClassRegistry(new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                patchedBuiltins,
                api.classes(),
                api.singletons(),
                api.nativeStructures()
        ));
    }

    private static @NotNull ClassRegistry registryWithSpecificStringConstructors() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var patchedBuiltins = api.builtinClasses().stream()
                .map(FrontendBodyOwnerProceduresChainBindingTest::withSpecificStringConstructors)
                .toList();
        return new ClassRegistry(new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                patchedBuiltins,
                api.classes(),
                api.singletons(),
                api.nativeStructures()
        ));
    }

    private static @NotNull ClassRegistry registryWithNonInstantiableNode() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var patchedClasses = api.classes().stream()
                .map(FrontendBodyOwnerProceduresChainBindingTest::withNonInstantiableNode)
                .toList();
        return new ClassRegistry(new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                api.builtinClasses(),
                patchedClasses,
                api.singletons(),
                api.nativeStructures()
        ));
    }

    private static @NotNull ExtensionAPI inheritedEngineStaticFixtureApi() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var parentClass = new ExtensionGdClass(
                "BaseInput",
                false,
                true,
                "Object",
                "core",
                List.of(new ExtensionGdClass.ClassEnum(
                        "MouseMode", false, List.of(new ExtensionEnumValue("PARENT_MOUSE_MODE", 7))
                )),
                List.of(),
                List.of(),
                List.of(),
                List.of(new ExtensionGdClass.ConstantInfo("PARENT_LIMIT", "42"))
        );
        var childClass = new ExtensionGdClass(
                "ChildInput",
                false,
                true,
                "BaseInput",
                "core",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
        var patchedClasses = new ArrayList<>(api.classes());
        patchedClasses.add(parentClass);
        patchedClasses.add(childClass);
        return new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                api.builtinClasses(),
                patchedClasses,
                api.singletons(),
                api.nativeStructures()
        );
    }

    /// Keep one synthetic two-arg ambiguity alive so the single-arg Variant constructor shortcut
    /// stays tightly scoped and does not erase generic constructor-ranking failures.
    private static @NotNull ExtensionBuiltinClass withAmbiguousStringPairConstructors(
            @NotNull ExtensionBuiltinClass builtinClass
    ) {
        if (!builtinClass.name().equals("String")) {
            return builtinClass;
        }
        return new ExtensionBuiltinClass(
                builtinClass.name(),
                builtinClass.isKeyed(),
                builtinClass.operators(),
                builtinClass.methods(),
                builtinClass.enums(),
                List.of(
                        new ExtensionBuiltinClass.ConstructorInfo(
                                "String",
                                0,
                                List.of(
                                        new ExtensionFunctionArgument("first", "int", null, null),
                                        new ExtensionFunctionArgument("second", "String", null, null)
                                )
                        ),
                        new ExtensionBuiltinClass.ConstructorInfo(
                                "String",
                                1,
                                List.of(
                                        new ExtensionFunctionArgument("first", "String", null, null),
                                        new ExtensionFunctionArgument("second", "int", null, null)
                                )
                        )
                ),
                builtinClass.members(),
                builtinClass.constants()
        );
    }

    private static @NotNull ExtensionBuiltinClass withSpecificStringConstructors(@NotNull ExtensionBuiltinClass builtinClass) {
        if (!builtinClass.name().equals("String")) {
            return builtinClass;
        }
        return new ExtensionBuiltinClass(
                builtinClass.name(),
                builtinClass.isKeyed(),
                builtinClass.operators(),
                builtinClass.methods(),
                builtinClass.enums(),
                List.of(
                        new ExtensionBuiltinClass.ConstructorInfo(
                                "String",
                                0,
                                List.of(new ExtensionFunctionArgument("value", "Variant", null, null))
                        ),
                        new ExtensionBuiltinClass.ConstructorInfo(
                                "String",
                                1,
                                List.of(new ExtensionFunctionArgument("value", "String", null, null))
                        )
                ),
                builtinClass.members(),
                builtinClass.constants()
        );
    }

    private static @NotNull ExtensionGdClass withNonInstantiableNode(@NotNull ExtensionGdClass gdClass) {
        if (!gdClass.name().equals("Node")) {
            return gdClass;
        }
        return new ExtensionGdClass(
                gdClass.name(),
                gdClass.isRefcounted(),
                false,
                gdClass.inherits(),
                gdClass.apiType(),
                gdClass.enums(),
                gdClass.methods(),
                gdClass.signals(),
                gdClass.properties(),
                gdClass.constants()
        );
    }

    private static @NotNull ExtensionBuiltinClass withKeyedStringBuiltin(@NotNull ExtensionBuiltinClass builtinClass) {
        if (!builtinClass.name().equals("String")) {
            return builtinClass;
        }
        return new ExtensionBuiltinClass(
                builtinClass.name(),
                true,
                builtinClass.operators(),
                builtinClass.methods(),
                builtinClass.enums(),
                builtinClass.constructors(),
                builtinClass.members(),
                builtinClass.constants()
        );
    }

    private static @NotNull FunctionDeclaration findFunction(@NotNull Node root, @NotNull String name) {
        return findNode(root, FunctionDeclaration.class, function -> function.name().equals(name));
    }

    private static <T extends Node> @NotNull T findNode(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate
    ) {
        return findNodes(root, nodeType, predicate).stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("Node not found: " + nodeType.getSimpleName()));
    }

    private static <T extends Node> @NotNull List<T> findNodes(
            @NotNull Node root,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate
    ) {
        var matches = new ArrayList<T>();
        collectMatchingNodes(root, nodeType, predicate, matches);
        return List.copyOf(matches);
    }

    private static <T extends Node> void collectMatchingNodes(
            @NotNull Node node,
            @NotNull Class<T> nodeType,
            @NotNull Predicate<T> predicate,
            @NotNull List<T> matches
    ) {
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

    private static @NotNull List<FrontendDiagnostic> diagnosticsByCategory(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull String category
    ) {
        return analysisData.diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.category().equals(category))
                .toList();
    }

    private record AnalyzedScript(
            @NotNull FrontendSourceUnit unit,
            @NotNull FrontendAnalysisData analysisData
    ) {
    }
}
