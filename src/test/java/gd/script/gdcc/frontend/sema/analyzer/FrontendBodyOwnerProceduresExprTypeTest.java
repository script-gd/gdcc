package gd.script.gdcc.frontend.sema.analyzer;

import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

import org.jetbrains.annotations.NotNull;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import dev.superice.gdparser.frontend.ast.*;
import gd.script.gdcc.frontend.constant.Evaluation;
import gd.script.gdcc.frontend.constant.GdConstantValue;
import gd.script.gdcc.frontend.diagnostic.*;
import gd.script.gdcc.frontend.parse.*;
import gd.script.gdcc.frontend.scope.BlockScope;
import gd.script.gdcc.frontend.sema.*;
import gd.script.gdcc.gdextension.*;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.*;

@SuppressWarnings("DataFlowIssue")
class FrontendBodyOwnerProceduresExprTypeTest {
    @Test
    void integerOverflowFailuresKeepOnlyTheirLiteralAnchorsInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("overflow_anchors.gd", """
                    extends Node
                    var items: Array[int] = [0]

                    func take(_value: int) -> void:
                        pass

                    func probe() -> void:
                        var bare = 9223372036854775808
                        var signed = +9223372036854775808
                        self.take(+9223372036854775808)
                        take(+9223372036854775808)
                        (9223372036854775808).member = 1
                        items[+9223372036854775808] = 1
                        self.items[+9223372036854775808] = 1
                        items[0] = +9223372036854775808
                        const BAD = +9223372036854775808
                    """, compileMode);
            var probe = findFunction(analyzed.ast(), "probe");
            var data = analyzed.analysisData();
            var literalAnchors = findNodes(probe, LiteralExpression.class,
                    literal -> literal.sourceText().equals("9223372036854775808"));
            assertEquals(9, literalAnchors.size());
            assertOnlyExpressionErrors(data, literalAnchors);
            for (var anchor : literalAnchors) {
                assertFailedFrom(data, anchor, anchor);
            }
            for (var statement : probe.body().statements()) {
                var root = statement instanceof ExpressionStatement expressionStatement
                        ? expressionStatement.expression()
                        : assertInstanceOf(VariableDeclaration.class, statement).value();
                var anchor = findNode(root, LiteralExpression.class,
                        literal -> literal.sourceText().equals("9223372036854775808"));
                assertFailedFrom(data, anchor, root);
            }
            var step = findNode(probe, AttributeCallStep.class, call -> call.name().equals("take"));
            var argument = assertInstanceOf(UnaryExpression.class, step.arguments().getFirst());
            assertFailedFrom(data, argument.operand(), step);
            var call = data.resolvedCalls().get(step);
            assertEquals(FrontendCallResolutionStatus.FAILED, call.status());
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, call.callKind());

            var indexWrite = findNode(probe, AssignmentExpression.class, assignment ->
                    assignment.left() instanceof SubscriptExpression left
                            && left.arguments().getFirst() instanceof UnaryExpression);
            var left = assertInstanceOf(SubscriptExpression.class, indexWrite.left());
            var index = assertInstanceOf(UnaryExpression.class, left.arguments().getFirst());
            assertNull(data.expressionTypes().get(left), "A subscript write target is not typed as a read");
            assertSame(index.operand(), data.propagatedFailureOrigins().get(left).primaryAnchor());
        }
    }

    @Test
    void overflowingChainReceiversKeepTheLiteralAsTheOnlyOwnerInBothModes() throws Exception {
        var fileName = "overflow_chain_receivers.gd";
        var sourcePath = FrontendDiagnostic.sourcePathText(Path.of("tmp", fileName));
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture(fileName, """
                    extends Node
                    func probe():
                        var bare = (9223372036854775808).foo
                        var signed = (+9223372036854775808).foo
                        var chained = (0x8000000000000000).missing_method().tail
                        (9223372036854775808).foo = missing_identifier
                    """, compileMode);
            var data = analyzed.analysisData();
            var probe = findFunction(analyzed.ast(), "probe");
            var statements = probe.body().statements();
            var bare = assertInstanceOf(AttributeExpression.class, findVariable(statements, "bare").value());
            var signed = assertInstanceOf(AttributeExpression.class, findVariable(statements, "signed").value());
            var chained = assertInstanceOf(AttributeExpression.class, findVariable(statements, "chained").value());
            var assignment = findNode(probe, AssignmentExpression.class, _ -> true);
            var target = assertInstanceOf(AttributeExpression.class, assignment.left());
            var signedBase = assertInstanceOf(UnaryExpression.class, signed.base());
            var anchors = List.of(
                    assertInstanceOf(LiteralExpression.class, bare.base()),
                    assertInstanceOf(LiteralExpression.class, signedBase.operand()),
                    assertInstanceOf(LiteralExpression.class, chained.base()),
                    assertInstanceOf(LiteralExpression.class, target.base())
            );
            var reads = List.of(bare, signed, chained);
            for (var i = 0; i < reads.size(); i++) {
                var read = reads.get(i);
                var anchor = anchors.get(i);
                assertFailedFrom(data, anchor, read, read.base());
                for (var step : read.steps()) {
                    assertFailedFrom(data, anchor, step);
                }
            }
            assertInstanceOf(AttributeCallStep.class, chained.steps().getFirst());
            assertInstanceOf(AttributePropertyStep.class, chained.steps().getLast());
            assertFailedFrom(data, anchors.getLast(), assignment, target.steps().getFirst());

            var control = analyzeIntegerFixture(fileName, """
                    extends Node
                    func probe():
                        var target: int = 0
                        target = missing_identifier
                    """, compileMode);
            var controlAssignment = findNode(control.ast(), AssignmentExpression.class, _ -> true);
            var controlMissing = assertInstanceOf(IdentifierExpression.class, controlAssignment.right());
            var controlRange = FrontendRange.fromAstRange(controlMissing.range());
            // Only the RHS token diagnostics are independent of the assignment target.
            var controlRhsErrors = errorDiagnostics(control.analysisData()).stream()
                    .filter(error -> controlRange.equals(error.range()))
                    .toList();
            assertEquals(2, controlRhsErrors.size(), controlRhsErrors::toString);
            assertEquals(Set.of(
                    FrontendDiagnostic.error("sema.binding",
                            "Unable to resolve value binding 'missing_identifier'", sourcePath, controlRange),
                    FrontendDiagnostic.error("sema.expression_resolution",
                            "Identifier 'missing_identifier' does not resolve to a typed value", sourcePath, controlRange)
            ), Set.copyOf(controlRhsErrors));

            var missing = assertInstanceOf(IdentifierExpression.class, assignment.right());
            var missingRange = FrontendRange.fromAstRange(missing.range());
            var expectedErrors = new HashSet<FrontendDiagnostic>();
            for (var anchor : anchors) {
                assertTrue(expectedErrors.add(FrontendDiagnostic.error("sema.expression_resolution",
                        "Integer literal '" + anchor.sourceText() + "' is malformed or overflows 64-bit signed int",
                        sourcePath, FrontendRange.fromAstRange(anchor.range()))));
            }
            for (var error : controlRhsErrors) {
                expectedErrors.add(new FrontendDiagnostic(
                        error.severity(), error.category(), error.message(), error.sourcePath(), missingRange));
            }
            var errors = errorDiagnostics(data);
            assertEquals(anchors.size() + controlRhsErrors.size(), errors.size(), errors::toString);
            assertEquals(expectedErrors, Set.copyOf(errors));
        }
    }

    @Test
    void minimumSignedIntegerPublishesDirectOperandAndConstFactsInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("minimum_literal.gd", """
                    extends Node

                    func take(_value: int) -> void:
                        pass

                    func probe() -> void:
                        const MINIMUM = -9223372036854775808
                        self.take(-0x8000000000000000)
                        self.take(MINIMUM)

                    func minimum() -> int:
                        return (-9223372036854775808)
                    """, compileMode);
            var data = analyzed.analysisData();
            assertFalse(data.diagnostics().hasErrors(), data.diagnostics().asList()::toString);
            var probe = findFunction(analyzed.ast(), "probe");
            var minimum = findNode(probe, VariableDeclaration.class, decl -> decl.name().equals("MINIMUM"));
            var folded = assertInstanceOf(Evaluation.Resolved.class, data.constantFacts().get(minimum));
            assertEquals(new GdConstantValue.IntValue(Long.MIN_VALUE), folded.value());
            var signedLiterals = findNodes(probe, UnaryExpression.class, _ -> true);
            assertEquals(2, signedLiterals.size());
            for (var unary : signedLiterals) {
                var magnitude = assertInstanceOf(LiteralExpression.class, unary.operand());
                assertSame(GdIntType.INT, data.expressionTypes().get(unary).publishedType());
                assertSame(GdIntType.INT, data.expressionTypes().get(magnitude).publishedType());
                assertNull(data.propagatedFailureOrigins().get(magnitude));
            }
            var takeSteps = findNodes(probe, AttributeCallStep.class, step -> step.name().equals("take"));
            assertEquals(2, takeSteps.size());
            for (var step : takeSteps) {
                assertEquals(FrontendCallResolutionStatus.RESOLVED, data.resolvedCalls().get(step).status());
            }
            var returned = findNode(findFunction(analyzed.ast(), "minimum"), ReturnStatement.class, _ -> true);
            var unary = assertInstanceOf(UnaryExpression.class, returned.value());
            assertEquals(FrontendExpressionType.resolved(GdIntType.INT), data.expressionTypes().get(unary));
            assertEquals(FrontendExpressionType.resolved(GdIntType.INT), data.expressionTypes().get(unary.operand()));
        }
    }

    @Test
    void minimumSignedIntegerReceiverKeepsTheIndependentMissingMemberErrorInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("minimum_literal_receiver.gd", """
                    extends Node
                    func probe():
                        var value = (-9223372036854775808).missing_member
                    """, compileMode);
            var data = analyzed.analysisData();
            var chain = findNode(analyzed.ast(), AttributeExpression.class, _ -> true);
            var unary = assertInstanceOf(UnaryExpression.class, chain.base());
            var step = assertInstanceOf(AttributePropertyStep.class, chain.steps().getFirst());
            assertEquals(FrontendExpressionType.resolved(GdIntType.INT), data.expressionTypes().get(unary));
            assertEquals(FrontendExpressionType.resolved(GdIntType.INT), data.expressionTypes().get(unary.operand()));
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(chain).status());
            assertNull(data.propagatedFailureOrigins().get(unary.operand()));
            var errors = errorDiagnostics(data);
            assertErrorAt(errors, "sema.member_resolution", step);
            assertTrue(errors.stream().noneMatch(error -> error.message().contains("overflows")
                    || FrontendRange.fromAstRange(unary.operand().range()).equals(error.range())), errors::toString);
        }
    }

    @Test
    void singleAndTripleQuotedPrefixedLiteralsHaveTheirDeclaredTypesInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("prefixed_literal_types.gd", """
                    extends Node
                    func probe():
                        var single_name = &'name'
                        var single_path = ^'Node/Child'
                        var triple_name = &"\""b"\""
                        var triple_path = ^"\""a"\""
                    """, compileMode);
            var data = analyzed.analysisData();
            assertFalse(data.diagnostics().hasErrors(), data.diagnostics().asList()::toString);
            var literals = findNodes(findFunction(analyzed.ast(), "probe"), LiteralExpression.class, _ -> true);
            assertEquals(List.of("&'name'", "^'Node/Child'", "&\"\"\"b\"\"\"", "^\"\"\"a\"\"\""),
                    literals.stream().map(LiteralExpression::sourceText).toList());
            var expected = List.of(GdStringNameType.STRING_NAME, GdNodePathType.NODE_PATH,
                    GdStringNameType.STRING_NAME, GdNodePathType.NODE_PATH);
            for (var i = 0; i < literals.size(); i++) {
                assertEquals(FrontendExpressionType.resolved(expected.get(i)), data.expressionTypes().get(literals.get(i)));
            }
        }
    }

    @Test
    void assignmentFailureSelectsLeftDependencyAndStillReportsTheRightFailure() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("assignment_selected_operands.gd", """
                    extends Node
                    func probe() -> void:
                        var items: Array[int] = [0]
                        var n: int = 0
                        items[+9223372036854775808] = +9223372036854775808
                        n = +9223372036854775808
                    """, compileMode);
            var assignments = findNodes(analyzed.ast(), AssignmentExpression.class, _ -> true);
            assertEquals(2, assignments.size());
            var both = assignments.getFirst();
            var left = assertInstanceOf(SubscriptExpression.class, both.left());
            var index = assertInstanceOf(UnaryExpression.class, left.arguments().getFirst());
            var right = assertInstanceOf(UnaryExpression.class, both.right());
            var rightOnly = assignments.getLast();
            assertInstanceOf(IdentifierExpression.class, rightOnly.left());
            var rightOnlyValue = assertInstanceOf(UnaryExpression.class, rightOnly.right());
            assertNotSame(index.operand(), right.operand());

            var data = analyzed.analysisData();
            assertNull(data.expressionTypes().get(left), "A subscript write target is not typed as a read");
            assertSame(index.operand(), data.propagatedFailureOrigins().get(left).primaryAnchor());
            assertFailedFrom(data, index.operand(), both);
            assertFailedFrom(data, right.operand(), right);
            assertFailedFrom(data, rightOnlyValue.operand(), rightOnly, rightOnlyValue);
            assertOnlyExpressionErrors(data, List.of(index.operand(), right.operand(), rightOnlyValue.operand()));
        }
    }

    @Test
    void frozenSubscriptWriteKeepsItsOwnErrorAndTheIndependentIndexErrorInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("frozen_subscript_target.gd", """
                    extends Node
                    func probe():
                        const FROZEN = "immutable"
                        FROZEN[+9223372036854775808] = "new"
                    """, compileMode);
            var data = analyzed.analysisData();
            var assignment = findNode(analyzed.ast(), AssignmentExpression.class, _ -> true);
            var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
            var index = assertInstanceOf(UnaryExpression.class, left.arguments().getFirst());
            var type = data.expressionTypes().get(assignment);
            assertEquals(FrontendExpressionTypeStatus.FAILED, type.status());
            assertEquals("Constant 'FROZEN' is frozen and cannot be assigned through a member or element write",
                    type.detailReason());
            assertNull(data.propagatedFailureOrigins().get(left));
            assertNull(data.propagatedFailureOrigins().get(assignment));
            assertFailedFrom(data, index.operand(), index);
            assertOnlyExpressionErrors(data, List.of(assignment, index.operand()));
        }
    }

    @Test
    void nestedCallArgumentsAndPropertyIndexesKeepTheirSelectedOverflowInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("selected_chain_arguments.gd", """
                    extends Node
                    var items: Array[Vector2] = [Vector2.ZERO]

                    func number(value: int) -> int:
                        return value
                    func take(_first: int, _second: int) -> Vector2:
                        return Vector2.ZERO
                    func probe():
                        var called = self.take(self.number(+9223372036854775808), +9223372036854775809).x
                        var indexed = self.items[self.number(+9223372036854775808)].x
                    """, compileMode);
            var data = analyzed.analysisData();
            var statements = findFunction(analyzed.ast(), "probe").body().statements();
            var called = assertInstanceOf(AttributeExpression.class, findVariable(statements, "called").value());
            var indexed = assertInstanceOf(AttributeExpression.class, findVariable(statements, "indexed").value());
            var take = assertInstanceOf(AttributeCallStep.class, called.steps().getFirst());
            var lookup = assertInstanceOf(AttributeSubscriptStep.class, indexed.steps().getFirst());
            var second = assertInstanceOf(UnaryExpression.class, take.arguments().getLast());
            assertFailedFrom(data, second.operand(), second);
            var expectedAnchors = new ArrayList<Expression>();
            expectedAnchors.add(second.operand());
            for (var chain : List.of(called, indexed)) {
                var firstStep = chain.steps().getFirst();
                var arguments = firstStep instanceof AttributeCallStep call
                        ? call.arguments() : assertInstanceOf(AttributeSubscriptStep.class, firstStep).arguments();
                var nested = assertInstanceOf(AttributeExpression.class, arguments.getFirst());
                var number = assertInstanceOf(AttributeCallStep.class, nested.steps().getFirst());
                var unary = assertInstanceOf(UnaryExpression.class, number.arguments().getFirst());
                var literal = assertInstanceOf(LiteralExpression.class, unary.operand());
                var tail = assertInstanceOf(AttributePropertyStep.class, chain.steps().getLast());
                assertFailedFrom(data, literal, unary, number, nested, firstStep, tail, chain);
                var failedCall = data.resolvedCalls().get(number);
                assertEquals(FrontendCallResolutionStatus.FAILED, failedCall.status());
                assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, failedCall.callKind());
                expectedAnchors.add(literal);
            }
            assertEquals("items", lookup.name());
            assertEquals(FrontendCallResolutionStatus.FAILED, data.resolvedCalls().get(take).status());
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, data.resolvedCalls().get(take).callKind());
            assertOnlyExpressionErrors(data, expectedAnchors);
        }
    }

    @Test
    void memberCallDoesNotBorrowLaterOverflowWhenItsFirstFailureHasNoOriginInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("unanchored_first_chain_argument.gd", """
                    extends Node
                    func take(_first: int, _second: int):
                        pass
                    func probe():
                        self.take(1 + "x", +9223372036854775808)
                    """, compileMode);
            var data = analyzed.analysisData();
            var chain = findNode(analyzed.ast(), AttributeExpression.class, _ -> true);
            var call = assertInstanceOf(AttributeCallStep.class, chain.steps().getFirst());
            var first = assertInstanceOf(BinaryExpression.class, call.arguments().getFirst());
            var later = assertInstanceOf(UnaryExpression.class, call.arguments().getLast());
            for (var node : List.of(first, call, chain)) {
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(node).status());
                assertNull(data.propagatedFailureOrigins().get(node));
            }
            assertEquals(FrontendCallResolutionStatus.FAILED, data.resolvedCalls().get(call).status());
            assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, data.resolvedCalls().get(call).callKind());
            assertFailedFrom(data, later.operand(), later);
            var errors = errorDiagnostics(data);
            assertErrorAt(errors, "sema.expression_resolution", first);
            assertErrorAt(errors, "sema.expression_resolution", later.operand());
            assertErrorAt(errors, "sema.call_resolution", call);
        }
    }

    @Test
    void subscriptWriteKeepsSelectedBaseErrorAndIndependentOperandErrorsInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("subscript_selected_base_error.gd", """
                    extends Node
                    var items: Array[int] = [0]

                    func probe() -> void:
                        (1 + "x")[0] = 1
                        (1 + "x")[0] = 1 + "y"
                        (1 + "x")[+9223372036854775808] = 1
                        items[0] = 1
                    """, compileMode);
            var data = analyzed.analysisData();
            var probe = findFunction(analyzed.ast(), "probe");
            var assignments = findNodes(probe, AssignmentExpression.class, _ -> true);
            assertEquals(4, assignments.size());
            var expectedAnchors = new ArrayList<Expression>();
            for (var assignment : assignments.subList(0, 3)) {
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                var base = assertInstanceOf(BinaryExpression.class, left.base());
                expectedAnchors.add(base);
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(base).status());
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(assignment).status());
                assertNull(data.expressionTypes().get(left));
                assertSame(base, data.propagatedFailureOrigins().get(left).primaryAnchor());
                assertSame(base, data.propagatedFailureOrigins().get(assignment).primaryAnchor());
            }
            var independentRight = assertInstanceOf(BinaryExpression.class, assignments.get(1).right());
            expectedAnchors.add(independentRight);
            var index = findNode(assignments.get(2).left(), UnaryExpression.class, _ -> true);
            expectedAnchors.add(index.operand());
            assertSame(index.operand(), data.propagatedFailureOrigins().get(index).primaryAnchor());
            var healthy = assignments.getLast();
            assertSame(GdVoidType.VOID, data.expressionTypes().get(healthy).publishedType());
            assertNull(data.propagatedFailureOrigins().get(healthy));

            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertEquals(expectedAnchors.size(), errors.size(), errors::toString);
            for (var anchor : expectedAnchors) {
                assertEquals(1, errors.stream().filter(diagnostic ->
                        diagnostic.category().equals("sema.expression_resolution")
                                && FrontendRange.fromAstRange(anchor.range()).equals(diagnostic.range())
                ).count(), errors::toString);
            }
        }
    }

    @Test
    void subscriptWriteKeepsActualFailureOwnerThroughNestedValueReceiversInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("subscript_nested_receiver_error.gd", """
                    extends Node

                    func probe() -> void:
                        ((1 + "x") + 2)[0] = 1
                        (-(1 + "x"))[0] = 1 + "y"
                        ([1 + "x"])[+9223372036854775808] = 1
                        ((1 + "x") if true else [1])[0] = 1
                        ((1 + "x") as Array[int])[0] = 1
                        ((1 + "x")[0])[0] = 1
                        ({"key": -(1 + "x")})[0] = 1
                        (await (1 + "x"))[0] = 1
                    """, compileMode);
            var data = analyzed.analysisData();
            var probe = findFunction(analyzed.ast(), "probe");
            var assignments = findNodes(probe, AssignmentExpression.class, _ -> true);
            var receiverKinds = List.of(
                    BinaryExpression.class, UnaryExpression.class, ArrayExpression.class,
                    ConditionalExpression.class, CastExpression.class, SubscriptExpression.class,
                    DictionaryExpression.class, AwaitExpression.class
            );
            assertEquals(receiverKinds.size(), assignments.size());
            var expectedAnchors = new ArrayList<Expression>();
            for (var i = 0; i < assignments.size(); i++) {
                var assignment = assignments.get(i);
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                var receiver = assertInstanceOf(receiverKinds.get(i), left.base());
                var anchor = findNode(receiver, BinaryExpression.class, binary ->
                        binary.left() instanceof LiteralExpression && binary.right() instanceof LiteralExpression);
                expectedAnchors.add(anchor);
                for (var expression : List.of(anchor, receiver, assignment)) {
                    var type = data.expressionTypes().get(expression);
                    assertNotNull(type);
                    assertEquals(FrontendExpressionTypeStatus.FAILED, type.status());
                    assertNull(type.publishedType());
                }
                assertNull(data.expressionTypes().get(left));
                for (var expression : List.of(anchor, receiver, left, assignment)) {
                    var origin = data.propagatedFailureOrigins().get(expression);
                    assertNotNull(origin, () -> "Missing origin at " + expression.range());
                    assertSame(anchor, origin.primaryAnchor());
                    assertNull(origin.originRecovery());
                }
            }
            var independentRight = assertInstanceOf(BinaryExpression.class, assignments.get(1).right());
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(independentRight).status());
            assertNull(data.propagatedFailureOrigins().get(independentRight));
            expectedAnchors.add(independentRight);
            var independentIndex = findNode(assignments.get(2).left(), UnaryExpression.class, _ -> true);
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(independentIndex).status());
            assertSame(independentIndex.operand(), data.propagatedFailureOrigins().get(independentIndex).primaryAnchor());
            expectedAnchors.add(independentIndex.operand());

            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertEquals(expectedAnchors.size(), errors.size(), errors::toString);
            for (var anchor : expectedAnchors) {
                assertEquals(1, errors.stream().filter(diagnostic ->
                        diagnostic.category().equals("sema.expression_resolution")
                                && FrontendRange.fromAstRange(anchor.range()).equals(diagnostic.range())
                ).count(), errors::toString);
            }
        }
    }

    @Test
    void subscriptWriteReportsOwnedGetNodeAndPreloadFailuresInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            for (var receiverText : List.of("$Child", "-$Child", "preload(1)")) {
                var analyzed = analyzeIntegerFixture("subscript_owned_value_leaf.gd", """
                        extends RefCounted
                        func probe():
                            (%s)[0] = 1
                        """.formatted(receiverText), compileMode);
                var data = analyzed.analysisData();
                var assignment = findNode(analyzed.ast(), AssignmentExpression.class, _ -> true);
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                var receiver = left.base();
                var anchor = switch (receiverText) {
                    case "$Child" -> assertInstanceOf(GetNodeExpression.class, receiver);
                    case "-$Child" -> assertInstanceOf(
                            GetNodeExpression.class, assertInstanceOf(UnaryExpression.class, receiver).operand()
                    );
                    default -> assertInstanceOf(PreloadExpression.class, receiver);
                };
                for (var expression : List.of(anchor, receiver, assignment)) {
                    var type = data.expressionTypes().get(expression);
                    assertNotNull(type);
                    assertEquals(FrontendExpressionTypeStatus.FAILED, type.status());
                    assertNull(type.publishedType());
                }
                assertNull(data.expressionTypes().get(left));
                for (var expression : List.of(anchor, receiver, left, assignment)) {
                    var origin = data.propagatedFailureOrigins().get(expression);
                    assertNotNull(origin, () -> "Missing origin at " + expression.range());
                    assertSame(anchor, origin.primaryAnchor());
                    assertNull(origin.originRecovery());
                }
                var errors = data.diagnostics().asList().stream()
                        .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                        .toList();
                assertEquals(1, errors.size(), errors::toString);
                var error = errors.getFirst();
                assertEquals("sema.expression_resolution", error.category());
                assertEquals(FrontendRange.fromAstRange(anchor.range()), error.range());
                assertTrue(error.message().contains(anchor instanceof GetNodeExpression
                        ? "inherits from Node"
                        : "path must be a string literal"), error::message);
            }
        }
    }

    @Test
    void subscriptWriteKeepsResolvedGetNodeValuesAndTheirOwnAssignmentOutcomeInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("subscript_resolved_get_node.gd", """
                    extends Node
                    func probe():
                        ($Child)[0] = 1
                        var nodes: Array[Node] = [null]
                        nodes[0] = $Child
                    """, compileMode);
            var data = analyzed.analysisData();
            var assignments = findNodes(analyzed.ast(), AssignmentExpression.class, _ -> true);
            assertEquals(2, assignments.size());
            var rejected = assignments.getFirst();
            var left = assertInstanceOf(SubscriptExpression.class, rejected.left());
            var receiver = assertInstanceOf(GetNodeExpression.class, left.base());
            var accepted = assignments.getLast();
            var rightValue = assertInstanceOf(GetNodeExpression.class, accepted.right());
            for (var getNode : List.of(receiver, rightValue)) {
                var type = data.expressionTypes().get(getNode);
                assertEquals(FrontendExpressionTypeStatus.RESOLVED, type.status());
                assertEquals("Node", type.publishedType().getTypeName());
                assertNull(data.propagatedFailureOrigins().get(getNode));
            }
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(rejected).status());
            assertNull(data.expressionTypes().get(left));
            assertNull(data.propagatedFailureOrigins().get(left));
            assertNull(data.propagatedFailureOrigins().get(rejected));
            assertSame(GdVoidType.VOID, data.expressionTypes().get(accepted).publishedType());
            assertNull(data.propagatedFailureOrigins().get(accepted));

            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertEquals(1, errors.size(), errors::toString);
            var error = errors.getFirst();
            assertEquals("sema.expression_resolution", error.category());
            assertEquals(FrontendRange.fromAstRange(rejected.range()), error.range());
            assertTrue(error.message().contains("Receiver type 'Node' does not support subscript assignment target"),
                    error::message);
        }
    }

    @Test
    void preloadKeepsItsSelectedPathFailureInReadAndWritePositionsInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("preload_selected_path.gd", """
                    extends RefCounted
                    func probe():
                        var preloaded = preload(9223372036854775808)
                        (preload(9223372036854775808))[0] = 1
                        (preload(1))[0] = 1
                        var healthy: Resource = preload("res://example.gd")
                    """, compileMode);
            var data = analyzed.analysisData();
            var preloads = findNodes(analyzed.ast(), PreloadExpression.class, _ -> true);
            var assignments = findNodes(analyzed.ast(), AssignmentExpression.class, _ -> true);
            assertEquals(4, preloads.size());
            assertEquals(2, assignments.size());
            var expectedAnchors = new ArrayList<Expression>();
            for (var preload : preloads.subList(0, 2)) {
                var path = assertInstanceOf(LiteralExpression.class, preload.path());
                expectedAnchors.add(path);
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(path).status());
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(preload).status());
                assertNull(data.expressionTypes().get(preload).publishedType());
                assertSame(path, data.propagatedFailureOrigins().get(preload).primaryAnchor());
                assertNull(data.propagatedFailureOrigins().get(preload).originRecovery());
            }
            var badShape = preloads.get(2);
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(badShape).status());
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, data.expressionTypes().get(badShape.path()).status());
            assertSame(badShape, data.propagatedFailureOrigins().get(badShape).primaryAnchor());
            expectedAnchors.add(badShape);
            for (var i = 0; i < assignments.size(); i++) {
                var assignment = assignments.get(i);
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                assertSame(preloads.get(i + 1), left.base());
                assertNull(data.expressionTypes().get(left));
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(assignment).status());
                assertSame(expectedAnchors.get(i + 1), data.propagatedFailureOrigins().get(left).primaryAnchor());
                assertSame(expectedAnchors.get(i + 1), data.propagatedFailureOrigins().get(assignment).primaryAnchor());
            }
            var healthy = preloads.getLast();
            assertEquals("Resource", data.expressionTypes().get(healthy).publishedType().getTypeName());
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, data.expressionTypes().get(healthy).status());
            assertNull(data.propagatedFailureOrigins().get(healthy));
            assertOnlyExpressionErrors(data, expectedAnchors);
        }
    }

    @Test
    void subscriptWriteCallRetryKeepsTheSelectedOriginalArgumentInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("subscript_call_retry.gd", """
                    extends RefCounted
                    func values(x: Variant) -> Array[int]:
                        return [0]
                    func probe():
                        (range($Child))[0] = 1
                        (range($Child, 9223372036854775808))[+9223372036854775809] = 1 + "y"
                        (Array($Child))[0] = 1
                        (super($Child))[0] = 1
                        (values($Child))[0] = 1
                        (range(3))[0] = 1
                        (values(0))[0] = 1
                    """, compileMode);
            var data = analyzed.analysisData();
            var assignments = findNodes(findFunction(analyzed.ast(), "probe"), AssignmentExpression.class, _ -> true);
            assertEquals(7, assignments.size());
            var expectedAnchors = new ArrayList<Expression>();
            for (var assignment : assignments.subList(0, 5)) {
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                var call = assertInstanceOf(CallExpression.class, left.base());
                var anchor = assertInstanceOf(GetNodeExpression.class, call.arguments().getFirst());
                expectedAnchors.add(anchor);
                for (var expression : List.of(anchor, call, assignment)) {
                    assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(expression).status());
                    assertNull(data.expressionTypes().get(expression).publishedType());
                }
                assertNull(data.expressionTypes().get(left));
                assertNull(data.resolvedCalls().get(call));
                for (var expression : List.of(anchor, call, left, assignment)) {
                    var origin = data.propagatedFailureOrigins().get(expression);
                    assertNotNull(origin, () -> "Missing origin at " + expression.range());
                    assertSame(anchor, origin.primaryAnchor());
                    assertNull(origin.originRecovery());
                }
            }
            var mixed = assignments.get(1);
            var mixedTarget = assertInstanceOf(SubscriptExpression.class, mixed.left());
            var mixedCall = assertInstanceOf(CallExpression.class, mixedTarget.base());
            var laterArgument = assertInstanceOf(LiteralExpression.class, mixedCall.arguments().getLast());
            var index = assertInstanceOf(UnaryExpression.class, mixedTarget.arguments().getFirst());
            var rhs = assertInstanceOf(BinaryExpression.class, mixed.right());
            assertSame(laterArgument, data.propagatedFailureOrigins().get(laterArgument).primaryAnchor());
            assertSame(index.operand(), data.propagatedFailureOrigins().get(index).primaryAnchor());
            assertNull(data.propagatedFailureOrigins().get(rhs));
            expectedAnchors.addAll(List.of(laterArgument, index.operand(), rhs));
            for (var assignment : assignments.subList(5, 7)) {
                var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
                var call = assertInstanceOf(CallExpression.class, left.base());
                assertEquals(FrontendExpressionTypeStatus.RESOLVED, data.expressionTypes().get(call).status());
                assertEquals(FrontendCallResolutionStatus.RESOLVED, data.resolvedCalls().get(call).status());
                assertSame(GdVoidType.VOID, data.expressionTypes().get(assignment).publishedType());
                assertNull(data.propagatedFailureOrigins().get(call));
                assertNull(data.propagatedFailureOrigins().get(assignment));
            }
            assertOnlyExpressionErrors(data, expectedAnchors);
        }
    }

    @Test
    void subscriptWriteCallRetryDoesNotBorrowALaterArgumentsFailureInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("subscript_call_retry_unanchored.gd", """
                    extends RefCounted
                    func probe():
                        (range(missing, 9223372036854775808))[0] = 1
                    """, compileMode);
            var data = analyzed.analysisData();
            var assignment = findNode(analyzed.ast(), AssignmentExpression.class, _ -> true);
            var left = assertInstanceOf(SubscriptExpression.class, assignment.left());
            var call = assertInstanceOf(CallExpression.class, left.base());
            var first = assertInstanceOf(IdentifierExpression.class, call.arguments().getFirst());
            var later = assertInstanceOf(LiteralExpression.class, call.arguments().getLast());
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(call).status());
            assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(assignment).status());
            for (var expression : List.of(first, call, left, assignment)) {
                assertNull(data.propagatedFailureOrigins().get(expression));
            }
            assertSame(later, data.propagatedFailureOrigins().get(later).primaryAnchor());
            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertTrue(errors.stream().anyMatch(error -> error.category().equals("sema.binding")
                    && error.range().equals(FrontendRange.fromAstRange(first.range()))), errors::toString);
            assertEquals(1, errors.stream().filter(error -> error.category().equals("sema.expression_resolution")
                    && error.range().equals(FrontendRange.fromAstRange(later.range()))).count(), errors::toString);
        }
    }

    private static void assertOnlyExpressionErrors(
            @NotNull FrontendAnalysisData data, @NotNull List<? extends Expression> expectedAnchors
    ) {
        var errors = errorDiagnostics(data);
        assertEquals(expectedAnchors.size(), errors.size(), errors::toString);
        for (var anchor : expectedAnchors) {
            assertErrorAt(errors, "sema.expression_resolution", anchor);
        }
    }

    private static @NotNull List<FrontendDiagnostic> errorDiagnostics(@NotNull FrontendAnalysisData data) {
        return data.diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                .toList();
    }

    private static void assertErrorAt(
            @NotNull List<FrontendDiagnostic> errors, @NotNull String category, @NotNull Node anchor
    ) {
        var range = FrontendRange.fromAstRange(anchor.range());
        assertEquals(1, errors.stream().filter(error -> error.category().equals(category)
                && range.equals(error.range())).count(), errors::toString);
    }

    private static void assertFailedFrom(
            @NotNull FrontendAnalysisData data, @NotNull Node anchor, @NotNull Node... dependents
    ) {
        for (var dependent : dependents) {
            var type = data.expressionTypes().get(dependent);
            assertNotNull(type, () -> "Missing expression type at " + dependent.range());
            assertEquals(FrontendExpressionTypeStatus.FAILED, type.status());
            var origin = data.propagatedFailureOrigins().get(dependent);
            assertNotNull(origin, () -> "Missing propagated failure origin at " + dependent.range());
            assertSame(anchor, origin.primaryAnchor());
            assertNull(origin.originRecovery());
        }
    }

    @Test
    void castAndTypeTestPassSelectedValueOriginToChainBeforeItsReportsInBothModes() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("cast_and_is_operand_origins.gd", """
                    extends Node
                    func take(_value):
                        pass
                    func probe() -> void:
                        self.take(9223372036854775808 is int)
                        self.take(9223372036854775808 as int)
                    """, compileMode);
            var data = analyzed.analysisData();
            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertEquals(2, errors.size(), errors::toString);
            var statements = findFunction(analyzed.ast(), "probe").body().statements();
            assertEquals(2, statements.size());
            for (var statement : statements) {
                var chain = assertInstanceOf(AttributeExpression.class,
                        assertInstanceOf(ExpressionStatement.class, statement).expression());
                var step = assertInstanceOf(AttributeCallStep.class, chain.steps().getFirst());
                var wrapper = step.arguments().getFirst();
                var literal = wrapper instanceof TypeTestExpression typeTest
                        ? typeTest.value() : assertInstanceOf(CastExpression.class, wrapper).value();
                assertInstanceOf(LiteralExpression.class, literal);
                for (var dependent : List.of(wrapper, step, chain)) {
                    assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(dependent).status());
                    assertSame(literal, data.propagatedFailureOrigins().get(dependent).primaryAnchor());
                }
                assertEquals(FrontendCallResolutionStatus.FAILED, data.resolvedCalls().get(step).status());
                assertEquals(FrontendCallResolutionKind.INSTANCE_METHOD, data.resolvedCalls().get(step).callKind());
                assertNull(data.typeTestTargets().get(wrapper));
                assertEquals(1, errors.stream().filter(diagnostic ->
                        diagnostic.category().equals("sema.expression_resolution")
                                && FrontendRange.fromAstRange(literal.range()).equals(diagnostic.range())
                ).count(), errors::toString);
            }
        }
    }

    @Test
    void castAndTypeTestKeepUnsupportedDeclaredTargetsAsRootOwnedFailures() throws Exception {
        for (var compileMode : List.of(false, true)) {
            var analyzed = analyzeIntegerFixture("cast_and_is_target_origins.gd", """
                    extends Node
                    func probe() -> void:
                        var bad_cast = 9223372036854775808 as Array[FutureEnemy]
                        var bad_test = 1 is Array[FutureEnemy]
                    """, compileMode);
            var data = analyzed.analysisData();
            var probe = findFunction(analyzed.ast(), "probe");
            var cast = findNode(probe, CastExpression.class, _ -> true);
            var typeTest = findNode(probe, TypeTestExpression.class, _ -> true);
            assertNull(data.expressionTypes().get(cast.value()), "An invalid cast target is rejected before its operand");
            assertSame(GdIntType.INT, data.expressionTypes().get(typeTest.value()).publishedType());
            var errors = data.diagnostics().asList().stream()
                    .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                    .toList();
            assertEquals(2, errors.size(), errors::toString);
            for (var root : List.of(cast, typeTest)) {
                assertEquals(FrontendExpressionTypeStatus.FAILED, data.expressionTypes().get(root).status());
                assertNull(data.propagatedFailureOrigins().get(root));
                assertEquals(1, errors.stream().filter(diagnostic ->
                        diagnostic.category().equals("sema.expression_resolution")
                                && FrontendRange.fromAstRange(root.range()).equals(diagnostic.range())
                                && diagnostic.message().contains("Array[FutureEnemy]")
                ).count(), errors::toString);
            }
        }
    }

    @Test
    void analyzePublishesResolvedAtomicAndChainExpressionTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_resolved.gd",
                """
                        class_name ExprTypeResolved
                        extends Node
                        
                        var payload: int = 1
                        
                        class Worker:
                            static func build(seed) -> String:
                                return ""
                        
                        func ping(seed):
                            1
                            self
                            seed
                            self.payload
                            Worker.build(seed)
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var literalStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var selfStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var seedStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2));
        var payloadStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3));
        var buildStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(4));

        var literal = assertInstanceOf(LiteralExpression.class, literalStatement.expression());
        var selfExpression = assertInstanceOf(SelfExpression.class, selfStatement.expression());
        var seedIdentifier = assertInstanceOf(IdentifierExpression.class, seedStatement.expression());
        var payloadExpression = assertInstanceOf(AttributeExpression.class, payloadStatement.expression());
        var buildExpression = assertInstanceOf(AttributeExpression.class, buildStatement.expression());

        var literalType = analyzed.analysisData().expressionTypes().get(literal);
        assertNotNull(literalType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, literalType.status());
        assertEquals("int", literalType.publishedType().getTypeName());

        var selfType = analyzed.analysisData().expressionTypes().get(selfExpression);
        assertNotNull(selfType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, selfType.status());
        assertEquals("ExprTypeResolved", selfType.publishedType().getTypeName());

        var seedType = analyzed.analysisData().expressionTypes().get(seedIdentifier);
        assertNotNull(seedType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, seedType.status());
        assertEquals("Variant", seedType.publishedType().getTypeName());

        var payloadType = analyzed.analysisData().expressionTypes().get(payloadExpression);
        assertNotNull(payloadType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, payloadType.status());
        assertEquals("int", payloadType.publishedType().getTypeName());

        var buildType = analyzed.analysisData().expressionTypes().get(buildExpression);
        assertNotNull(buildType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, buildType.status());
        assertEquals("String", buildType.publishedType().getTypeName());
    }

    @Test
    void analyzePublishesUnknownBindingForUnresolvedBareIdentifierWhileSiblingFactsSurvive() throws Exception {
        var analyzed = analyze(
                "expr_type_unknown_bare_identifier.gd",
                """
                        class_name UnknownBareIdentifier
                        extends RefCounted
                        
                        func ping() -> int:
                            var ok_value: int = OK
                            return TYPE_WHATEVER
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var unknownIdentifier = findNode(
                pingFunction,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("TYPE_WHATEVER")
        );
        var okIdentifier = findNode(
                pingFunction,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("OK")
        );

        var unknownBinding = analyzed.analysisData().symbolBindings().get(unknownIdentifier);
        assertNotNull(unknownBinding);
        assertEquals(FrontendBindingKind.UNKNOWN, unknownBinding.kind());

        var okBinding = analyzed.analysisData().symbolBindings().get(okIdentifier);
        assertNotNull(okBinding);
        assertEquals(FrontendBindingKind.CONSTANT, okBinding.kind());
        var okType = analyzed.analysisData().expressionTypes().get(okIdentifier);
        assertNotNull(okType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, okType.status());
        assertSame(GdIntType.INT, okType.publishedType());

        var bindingErrors = diagnosticsByCategory(analyzed, "sema.binding");
        assertEquals(1, bindingErrors.size());
        assertTrue(bindingErrors.getFirst().message().contains("Unable to resolve value binding 'TYPE_WHATEVER'"));
    }

    @Test
    void analyzePublishesBareGlobalConstantExpressionTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_bare_global_constants.gd",
                """
                        class_name BareGlobalConstants
                        extends RefCounted
                        
                        func ping() -> float:
                            return PI
                        
                        func pong() -> int:
                            return TYPE_NIL
                        """
        );

        var piIdentifier = findNode(analyzed.ast(), IdentifierExpression.class, identifier -> identifier.name().equals("PI"));
        var piType = analyzed.analysisData().expressionTypes().get(piIdentifier);
        assertNotNull(piType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, piType.status());
        assertSame(GdFloatType.FLOAT, piType.publishedType());

        var typeNilIdentifier = findNode(analyzed.ast(), IdentifierExpression.class, identifier -> identifier.name().equals("TYPE_NIL"));
        var typeNilType = analyzed.analysisData().expressionTypes().get(typeNilIdentifier);
        assertNotNull(typeNilType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, typeNilType.status());
        assertSame(GdIntType.INT, typeNilType.publishedType());
    }

    @Test
    void analyzePublishesMappedTopLevelStaticRouteTypesViaCallerSideRemap() throws Exception {
        var analyzed = analyze(
                "expr_type_mapped_static_route.gd",
                """
                        class_name MappedWorker
                        extends RefCounted
                        
                        static func build(seed) -> String:
                            return ""
                        
                        func ping(seed):
                            MappedWorker.build(seed)
                        """,
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                Map.of("MappedWorker", "RuntimeWorker")
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var buildStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var buildExpression = assertInstanceOf(AttributeExpression.class, buildStatement.expression());
        var buildType = analyzed.analysisData().expressionTypes().get(buildExpression);

        assertNotNull(buildType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, buildType.status());
        assertEquals("String", buildType.publishedType().getTypeName());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsSingletonResolvedValueForLaterLocalAndInitializerSelfReferenceTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_singleton_resolved_value_stability.gd",
                """
                        class_name ExprTypeSingletonResolvedValueStability
                        extends RefCounted
                        
                        func ping():
                            Engine
                            Engine.get_frames_drawn()
                            var Engine: String = Engine
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareEngineStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var framesStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var engineDeclaration = findVariable(pingFunction.body().statements(), "Engine");
        var bareEngine = assertInstanceOf(IdentifierExpression.class, bareEngineStatement.expression());
        var framesExpression = assertInstanceOf(AttributeExpression.class, framesStatement.expression());
        var initializerEngine = assertInstanceOf(IdentifierExpression.class, engineDeclaration.value());

        var bareEngineBinding = analyzed.analysisData().symbolBindings().get(bareEngine);
        var initializerEngineBinding = analyzed.analysisData().symbolBindings().get(initializerEngine);
        assertAll(
                () -> assertNotNull(bareEngineBinding),
                () -> assertEquals(FrontendBindingKind.SINGLETON, bareEngineBinding.kind()),
                () -> assertNotNull(bareEngineBinding.resolvedValue()),
                () -> assertEquals("Engine", bareEngineBinding.resolvedValue().type().getTypeName()),
                () -> assertNotNull(initializerEngineBinding),
                () -> assertEquals(FrontendBindingKind.SINGLETON, initializerEngineBinding.kind()),
                () -> assertNotNull(initializerEngineBinding.resolvedValue()),
                () -> assertEquals("Engine", initializerEngineBinding.resolvedValue().type().getTypeName())
        );

        var bareEngineType = analyzed.analysisData().expressionTypes().get(bareEngine);
        var framesType = analyzed.analysisData().expressionTypes().get(framesExpression);
        var initializerEngineType = analyzed.analysisData().expressionTypes().get(initializerEngine);
        assertAll(
                () -> assertNotNull(bareEngineType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, bareEngineType.status()),
                () -> assertEquals("Engine", bareEngineType.publishedType().getTypeName()),
                () -> assertNotNull(framesType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, framesType.status()),
                () -> assertEquals("int", framesType.publishedType().getTypeName()),
                () -> assertNotNull(initializerEngineType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, initializerEngineType.status()),
                () -> assertEquals("Engine", initializerEngineType.publishedType().getTypeName())
        );
    }

    @Test
    void analyzePublishesSupportedPropertyInitializerExpressionTypesWithoutOpeningClassConstInitializers() throws Exception {
        var analyzed = analyze(
                "expr_type_property_initializers.gd",
                """
                        class_name ExprTypePropertyInitializers
                        extends RefCounted
                        
                        var payload: int = 1
                        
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

        var payloadDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("payload")
        );
        var readyValueDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("ready_value")
        );
        var aliasDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("Alias")
        );
        var readyInitializer = assertInstanceOf(AttributeExpression.class, readyValueDeclaration.value());
        var workerHead = findNode(readyInitializer, IdentifierExpression.class, identifier -> identifier.name().equals("Worker"));

        var payloadInitializerType = analyzed.analysisData().expressionTypes().get(payloadDeclaration.value());
        assertNotNull(payloadInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, payloadInitializerType.status());
        assertEquals("int", payloadInitializerType.publishedType().getTypeName());

        var readyValueType = analyzed.analysisData().expressionTypes().get(readyInitializer);
        assertNotNull(readyValueType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, readyValueType.status());
        assertEquals("int", readyValueType.publishedType().getTypeName());

        assertNull(analyzed.analysisData().expressionTypes().get(workerHead));
        assertNull(analyzed.analysisData().expressionTypes().get(aliasDeclaration.value()));
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePropagatesBlockedPropertyInitializerHeadsWithoutExprOwnedDuplicateErrors() throws Exception {
        var analyzed = analyze(
                "expr_type_blocked_property_initializer.gd",
                """
                        class_name ExprTypeBlockedPropertyInitializer
                        extends RefCounted
                        
                        signal changed
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        var blocked_value := payload
                        var blocked_signal := changed
                        var blocked_call := read()
                        static var blocked_chain := self.read()
                        """
        );

        var blockedValueDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedCallDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedChainDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_chain")
        );
        var blockedValueIdentifier = assertInstanceOf(IdentifierExpression.class, blockedValueDeclaration.value());
        var blockedSignalIdentifier = assertInstanceOf(IdentifierExpression.class, blockedSignalDeclaration.value());
        var blockedCall = assertInstanceOf(CallExpression.class, blockedCallDeclaration.value());
        var blockedChain = assertInstanceOf(AttributeExpression.class, blockedChainDeclaration.value());

        var blockedValueType = analyzed.analysisData().expressionTypes().get(blockedValueIdentifier);
        assertNotNull(blockedValueType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedValueType.status());
        assertTrue(blockedValueType.detailReason().contains("payload"));

        var blockedSignalType = analyzed.analysisData().expressionTypes().get(blockedSignalIdentifier);
        assertNotNull(blockedSignalType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedSignalType.status());
        assertTrue(blockedSignalType.detailReason().contains("changed"));

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedCallType.status());
        assertTrue(blockedCallType.detailReason().contains("read"));

        var blockedChainType = analyzed.analysisData().expressionTypes().get(blockedChain);
        assertNotNull(blockedChainType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedChainType.status());
        assertNotNull(blockedChainType.detailReason());
        assertTrue(blockedChainType.detailReason().contains("self"));

        assertFalse(diagnosticsByCategory(analyzed, "sema.unsupported_binding_subtree").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.binding").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePropagatesUnsupportedSameClassTypeMetaPropertyInitializerRoutesWithoutExprOwnedDuplicateErrors()
            throws Exception {
        var analyzed = analyze(
                "expr_type_same_class_type_meta_property_initializer.gd",
                """
                        class_name ExprTypeSameClassTypeMetaPropertyInitializer
                        extends RefCounted
                        
                        signal changed
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        static var blocked_value := ExprTypeSameClassTypeMetaPropertyInitializer.payload
                        static var blocked_signal := ExprTypeSameClassTypeMetaPropertyInitializer.changed
                        static var blocked_call := ExprTypeSameClassTypeMetaPropertyInitializer.read()
                        """
        );

        var blockedValueDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedCallDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedValue = assertInstanceOf(AttributeExpression.class, blockedValueDeclaration.value());
        var blockedSignal = assertInstanceOf(AttributeExpression.class, blockedSignalDeclaration.value());
        var blockedCall = assertInstanceOf(AttributeExpression.class, blockedCallDeclaration.value());

        var blockedValueType = analyzed.analysisData().expressionTypes().get(blockedValue);
        assertNotNull(blockedValueType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedValueType.status());
        assertTrue(blockedValueType.detailReason().contains("ExprTypeSameClassTypeMetaPropertyInitializer.payload"));

        var blockedSignalType = analyzed.analysisData().expressionTypes().get(blockedSignal);
        assertNotNull(blockedSignalType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedSignalType.status());
        assertTrue(blockedSignalType.detailReason().contains("ExprTypeSameClassTypeMetaPropertyInitializer.changed"));

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedCallType.status());
        assertTrue(blockedCallType.detailReason().contains("ExprTypeSameClassTypeMetaPropertyInitializer.read"));

        assertEquals(3, diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePropagatesUnsupportedInheritedTypeMetaPropertyInitializerRoutesWithoutExprOwnedDuplicateErrors()
            throws Exception {
        var analyzed = analyze(
                "expr_type_inherited_type_meta_property_initializer.gd",
                """
                        class_name ExprTypeInheritedTypeMetaPropertyInitializer
                        extends PropertyInitializerBase
                        
                        static var blocked_value := PropertyInitializerBase.payload
                        static var blocked_signal := PropertyInitializerBase.changed
                        static var blocked_call := PropertyInitializerBase.read()
                        static var allowed_helper := PropertyInitializerBase.helper()
                        """,
                FrontendAnalyzerTestRegistrySupport.registryWithInheritedPropertyInitializerBase()
        );

        var blockedValueDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedCallDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var allowedHelperDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("allowed_helper")
        );
        var blockedValue = assertInstanceOf(AttributeExpression.class, blockedValueDeclaration.value());
        var blockedSignal = assertInstanceOf(AttributeExpression.class, blockedSignalDeclaration.value());
        var blockedCall = assertInstanceOf(AttributeExpression.class, blockedCallDeclaration.value());
        var allowedHelper = assertInstanceOf(AttributeExpression.class, allowedHelperDeclaration.value());

        var blockedValueType = analyzed.analysisData().expressionTypes().get(blockedValue);
        assertNotNull(blockedValueType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedValueType.status());
        assertTrue(blockedValueType.detailReason().contains("PropertyInitializerBase.payload"));

        var blockedSignalType = analyzed.analysisData().expressionTypes().get(blockedSignal);
        assertNotNull(blockedSignalType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedSignalType.status());
        assertTrue(blockedSignalType.detailReason().contains("PropertyInitializerBase.changed"));

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedCallType.status());
        assertTrue(blockedCallType.detailReason().contains("PropertyInitializerBase.read"));

        var allowedHelperType = analyzed.analysisData().expressionTypes().get(allowedHelper);
        assertNotNull(allowedHelperType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, allowedHelperType.status());
        assertEquals("int", allowedHelperType.publishedType().getTypeName());

        assertEquals(3, diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePropagatesUnsupportedSameClassSuffixPropertyInitializerRoutesWithoutExprOwnedDuplicateErrors()
            throws Exception {
        var analyzed = analyze(
                "expr_type_same_class_suffix_property_initializer.gd",
                """
                        class_name ExprTypeSameClassSuffixPropertyInitializer
                        extends RefCounted
                        
                        signal changed
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        static func build() -> ExprTypeSameClassSuffixPropertyInitializer:
                            return null
                        
                        var blocked_value := build().payload
                        var blocked_call := build().read()
                        var blocked_signal := build().changed
                        """
        );

        var blockedValueDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedCallDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var blockedValue = assertInstanceOf(AttributeExpression.class, blockedValueDeclaration.value());
        var blockedCall = assertInstanceOf(AttributeExpression.class, blockedCallDeclaration.value());
        var blockedSignal = assertInstanceOf(AttributeExpression.class, blockedSignalDeclaration.value());

        var blockedValueType = analyzed.analysisData().expressionTypes().get(blockedValue);
        assertNotNull(blockedValueType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedValueType.status());
        assertTrue(blockedValueType.detailReason().contains("payload"));

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedCallType.status());
        assertTrue(blockedCallType.detailReason().contains("read"));

        var blockedSignalType = analyzed.analysisData().expressionTypes().get(blockedSignal);
        assertNotNull(blockedSignalType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedSignalType.status());
        assertTrue(blockedSignalType.detailReason().contains("changed"));

        assertEquals(3, diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePropagatesUnsupportedInheritedSuffixPropertyInitializerRoutesWithoutExprOwnedDuplicateErrors()
            throws Exception {
        var analyzed = analyze(
                "expr_type_inherited_suffix_property_initializer.gd",
                """
                        class_name ExprTypeInheritedSuffixPropertyInitializer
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
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_value")
        );
        var blockedCallDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_call")
        );
        var blockedSignalDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("blocked_signal")
        );
        var allowedHelperDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                declaration -> declaration.name().equals("allowed_helper")
        );
        var blockedValue = assertInstanceOf(AttributeExpression.class, blockedValueDeclaration.value());
        var blockedCall = assertInstanceOf(AttributeExpression.class, blockedCallDeclaration.value());
        var blockedSignal = assertInstanceOf(AttributeExpression.class, blockedSignalDeclaration.value());
        var allowedHelper = assertInstanceOf(AttributeExpression.class, allowedHelperDeclaration.value());

        var blockedValueType = analyzed.analysisData().expressionTypes().get(blockedValue);
        assertNotNull(blockedValueType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedValueType.status());
        assertTrue(blockedValueType.detailReason().contains("payload"));

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedCallType.status());
        assertTrue(blockedCallType.detailReason().contains("read"));

        var blockedSignalType = analyzed.analysisData().expressionTypes().get(blockedSignal);
        assertNotNull(blockedSignalType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, blockedSignalType.status());
        assertTrue(blockedSignalType.detailReason().contains("changed"));

        var allowedHelperType = analyzed.analysisData().expressionTypes().get(allowedHelper);
        assertNotNull(allowedHelperType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, allowedHelperType.status());
        assertEquals("int", allowedHelperType.publishedType().getTypeName());

        assertEquals(3, diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePublishesArgumentAndFinalTypeForResolvedStaticRouteChain() throws Exception {
        var analyzed = analyze(
                "expr_type_static_route_chain.gd",
                """
                        class_name ExprTypeStaticRouteChain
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

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var chainStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var chainExpression = assertInstanceOf(AttributeExpression.class, chainStatement.expression());
        var workerHead = findNode(chainExpression, IdentifierExpression.class, identifier -> identifier.name().equals("Worker"));
        var seedIdentifier = findNode(
                chainExpression,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("seed")
        );

        assertNull(analyzed.analysisData().expressionTypes().get(workerHead));

        var seedType = analyzed.analysisData().expressionTypes().get(seedIdentifier);
        assertNotNull(seedType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, seedType.status());
        assertEquals(GdVariantType.VARIANT, seedType.publishedType());

        var chainType = analyzed.analysisData().expressionTypes().get(chainExpression);
        assertNotNull(chainType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, chainType.status());
        assertEquals("int", chainType.publishedType().getTypeName());
    }

    @Test
    void analyzeDistinguishesExactVariantFromDynamicVariantDegradation() throws Exception {
        var analyzed = analyze(
                "expr_type_dynamic.gd",
                """
                        class_name DynamicRoute
                        extends RefCounted
                        
                        func ping(worker):
                            worker
                            worker.ping().length
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var variantStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var dynamicStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));

        var workerIdentifier = assertInstanceOf(IdentifierExpression.class, variantStatement.expression());
        var dynamicExpression = assertInstanceOf(AttributeExpression.class, dynamicStatement.expression());

        var exactVariantType = analyzed.analysisData().expressionTypes().get(workerIdentifier);
        assertNotNull(exactVariantType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, exactVariantType.status());
        assertEquals(GdVariantType.VARIANT, exactVariantType.publishedType());

        var dynamicType = analyzed.analysisData().expressionTypes().get(dynamicExpression);
        assertNotNull(dynamicType);
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicType.status());
        assertEquals(GdVariantType.VARIANT, dynamicType.publishedType());
        assertNotNull(dynamicType.detailReason());
    }

    @Test
    void analyzePublishesDynamicMemberAccessAsVariantForVariantReceiver() throws Exception {
        var analyzed = analyze(
                "expr_type_dynamic_member_variant_receiver.gd",
                """
                        class_name ExprTypeDynamicMemberVariantReceiver
                        extends RefCounted
                        
                        func read_path(dynamic_host):
                            dynamic_host.marker
                        """
        );

        var readPathFunction = findFunction(analyzed.ast(), "read_path");
        var statement = assertInstanceOf(ExpressionStatement.class, readPathFunction.body().statements().getFirst());
        var expression = assertInstanceOf(AttributeExpression.class, statement.expression());
        var markerStep = assertInstanceOf(AttributePropertyStep.class, expression.steps().getFirst());

        var member = analyzed.analysisData().resolvedMembers().get(markerStep);
        assertNotNull(member);
        var stepType = analyzed.analysisData().expressionTypes().get(markerStep);
        assertNotNull(stepType);
        var expressionType = analyzed.analysisData().expressionTypes().get(expression);
        assertNotNull(expressionType);

        assertEquals(FrontendMemberResolutionStatus.DYNAMIC, member.status());
        assertEquals(FrontendReceiverKind.INSTANCE, member.receiverKind());
        assertEquals(GdVariantType.VARIANT, member.receiverType());
        assertNull(member.resultType());
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, stepType.status());
        assertEquals(GdVariantType.VARIANT, stepType.publishedType());
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, expressionType.status());
        assertEquals(GdVariantType.VARIANT, expressionType.publishedType());
    }

    @Test
    void analyzeUsesDynamicArgumentVariantToKeepOuterCallResolvable() throws Exception {
        var analyzed = analyze(
                "expr_type_dynamic_arg.gd",
                """
                        class_name DynamicArgumentRoute
                        extends RefCounted
                        
                        func consume(value) -> int:
                            return 1
                        
                        func ping(worker):
                            self.consume(worker.ping())
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var consumeStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var consumeExpression = assertInstanceOf(AttributeExpression.class, consumeStatement.expression());
        var innerDynamic = findNode(
                consumeExpression,
                AttributeExpression.class,
                candidate -> candidate != consumeExpression
        );

        var innerType = analyzed.analysisData().expressionTypes().get(innerDynamic);
        assertNotNull(innerType);
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, innerType.status());
        assertEquals(GdVariantType.VARIANT, innerType.publishedType());

        var outerType = analyzed.analysisData().expressionTypes().get(consumeExpression);
        assertNotNull(outerType);
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                outerType.status(),
                outerType.detailReason()
        );
        assertEquals("int", outerType.publishedType().getTypeName());
    }

    @Test
    void analyzeKeepsStaticRouteTypeMetaHeadsOutOfOrdinaryExpressionTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_static_route_heads.gd",
                """
                        class_name ExprTypeStaticRouteHeads
                        extends Node
                        
                        class Worker:
                            static func build(seed) -> String:
                                return ""
                        
                        func ping(seed):
                            Worker.build(seed)
                            Worker.new()
                            Vector3.BACK
                            Node.NOTIFICATION_ENTER_TREE
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var staticCallStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var constructorStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var builtinLoadStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2));
        var engineLoadStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3));

        var staticCall = assertInstanceOf(AttributeExpression.class, staticCallStatement.expression());
        var constructorCall = assertInstanceOf(AttributeExpression.class, constructorStatement.expression());
        var builtinLoad = assertInstanceOf(AttributeExpression.class, builtinLoadStatement.expression());
        var engineLoad = assertInstanceOf(AttributeExpression.class, engineLoadStatement.expression());

        var staticCallHead = findNode(staticCall, IdentifierExpression.class, identifier -> identifier.name().equals("Worker"));
        var constructorHead = findNode(constructorCall, IdentifierExpression.class, identifier -> identifier.name().equals("Worker"));
        var builtinLoadHead = findNode(builtinLoad, IdentifierExpression.class, identifier -> identifier.name().equals("Vector3"));
        var engineLoadHead = findNode(engineLoad, IdentifierExpression.class, identifier -> identifier.name().equals("Node"));

        assertNull(analyzed.analysisData().expressionTypes().get(staticCallHead));
        assertNull(analyzed.analysisData().expressionTypes().get(constructorHead));
        assertNull(analyzed.analysisData().expressionTypes().get(builtinLoadHead));
        assertNull(analyzed.analysisData().expressionTypes().get(engineLoadHead));

        var staticCallType = analyzed.analysisData().expressionTypes().get(staticCall);
        assertNotNull(staticCallType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, staticCallType.status());
        assertEquals("String", staticCallType.publishedType().getTypeName());

        var constructorType = analyzed.analysisData().expressionTypes().get(constructorCall);
        assertNotNull(constructorType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, constructorType.status());
        assertEquals("ExprTypeStaticRouteHeads__sub__Worker", constructorType.publishedType().getTypeName());

        var builtinLoadType = analyzed.analysisData().expressionTypes().get(builtinLoad);
        assertNotNull(builtinLoadType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, builtinLoadType.status());
        assertEquals("Vector3", builtinLoadType.publishedType().getTypeName());

        var engineLoadType = analyzed.analysisData().expressionTypes().get(engineLoad);
        assertNotNull(engineLoadType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, engineLoadType.status());
        assertEquals("int", engineLoadType.publishedType().getTypeName());
    }

    @Test
    void analyzePublishesBuiltinInstancePropertyTypesAndKeepsMissingMemberAsFailure() throws Exception {
        var analyzed = analyze(
                "expr_type_builtin_instance_properties.gd",
                """
                        class_name ExprTypeBuiltinInstanceProperties
                        extends RefCounted
                        
                        func ping(vector: Vector3):
                            vector.x
                            Color(1.0, 0.5, 0.25, 1.0).r
                            Basis.IDENTITY.x
                            vector.missing
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var vectorStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var colorStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var basisStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2));
        var missingStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3));

        var vectorExpression = assertInstanceOf(AttributeExpression.class, vectorStatement.expression());
        var colorExpression = assertInstanceOf(AttributeExpression.class, colorStatement.expression());
        var basisExpression = assertInstanceOf(AttributeExpression.class, basisStatement.expression());
        var missingExpression = assertInstanceOf(AttributeExpression.class, missingStatement.expression());

        var vectorType = analyzed.analysisData().expressionTypes().get(vectorExpression);
        assertNotNull(vectorType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, vectorType.status());
        assertNotNull(vectorType.publishedType());
        assertEquals("float", vectorType.publishedType().getTypeName());

        var colorType = analyzed.analysisData().expressionTypes().get(colorExpression);
        assertNotNull(colorType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, colorType.status());
        assertNotNull(colorType.publishedType());
        assertEquals("float", colorType.publishedType().getTypeName());

        var basisType = analyzed.analysisData().expressionTypes().get(basisExpression);
        assertNotNull(basisType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, basisType.status());
        assertNotNull(basisType.publishedType());
        assertEquals("Vector3", basisType.publishedType().getTypeName());

        var missingType = analyzed.analysisData().expressionTypes().get(missingExpression);
        assertNotNull(missingType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, missingType.status());
        assertTrue(missingType.detailReason().contains("missing"));
        assertTrue(missingType.detailReason().contains("Vector3"));

        assertFalse(diagnosticsByCategory(analyzed, "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").isEmpty());
    }

    @Test
    void analyzePublishesBuiltinMemberPropertyAssignmentTypesAndKeepsFailuresStrict() throws Exception {
        var analyzed = analyze(
                "expr_type_builtin_member_property_assignment.gd",
                """
                        class_name ExprTypeBuiltinMemberPropertyAssignment
                        extends RefCounted
                        
                        func ping(vector: Vector3, color: Color):
                            vector.x = 1.0
                            color.a = 0.5
                            vector.x = ""
                            vector.missing = 1.0
                        """
        );

        var assignments = findNodes(findFunction(analyzed.ast(), "ping"), AssignmentExpression.class, _ -> true);
        for (var successIndex : List.of(0, 1)) {
            var assignmentType = analyzed.analysisData().expressionTypes().get(assignments.get(successIndex));
            assertNotNull(assignmentType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, assignmentType.status());
            assertEquals(GdVoidType.VOID, assignmentType.publishedType());
        }

        var typeMismatch = analyzed.analysisData().expressionTypes().get(assignments.get(2));
        assertNotNull(typeMismatch);
        assertEquals(FrontendExpressionTypeStatus.FAILED, typeMismatch.status());
        assertTrue(typeMismatch.detailReason().contains("not assignable"));
        assertTrue(typeMismatch.detailReason().contains("float"));

        var missingMember = analyzed.analysisData().expressionTypes().get(assignments.get(3));
        assertNotNull(missingMember);
        assertEquals(FrontendExpressionTypeStatus.FAILED, missingMember.status());
        assertTrue(missingMember.detailReason().contains("missing"));
        assertTrue(missingMember.detailReason().contains("Vector3"));

        assertFalse(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertFalse(diagnosticsByCategory(analyzed, "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
    }

    @Test
    void analyzePublishesCallableTypesForBareCallableValuesAndMethodReferences() throws Exception {
        var analyzed = analyze(
                "expr_type_callable_values.gd",
                """
                        class_name ExprTypeCallableValues
                        extends RefCounted
                        
                        class Worker:
                            static func build() -> int:
                                return 1
                        
                        func helper() -> int:
                            return 1
                        
                        func ping():
                            helper
                            self.helper
                            Worker.build
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareHelper = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var instanceMethodReference = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var staticMethodReference = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );
        var staticHead = findNode(
                staticMethodReference,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("Worker")
        );

        var bareHelperType = analyzed.analysisData().expressionTypes().get(bareHelper);
        assertNotNull(bareHelperType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, bareHelperType.status());
        assertInstanceOf(GdCallableType.class, bareHelperType.publishedType());

        var instanceMethodReferenceType = analyzed.analysisData().expressionTypes().get(instanceMethodReference);
        assertNotNull(instanceMethodReferenceType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, instanceMethodReferenceType.status());
        assertInstanceOf(GdCallableType.class, instanceMethodReferenceType.publishedType());

        var staticMethodReferenceType = analyzed.analysisData().expressionTypes().get(staticMethodReference);
        assertNotNull(staticMethodReferenceType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, staticMethodReferenceType.status());
        assertInstanceOf(GdCallableType.class, staticMethodReferenceType.publishedType());
        assertNull(analyzed.analysisData().expressionTypes().get(staticHead));

        var discardedDiagnostics = diagnosticsByCategory(analyzed, "sema.discarded_expression");
        assertEquals(3, discardedDiagnostics.size());
    }

    /// Bare / receiver / inherited-engine signal reads must publish RESOLVED(GdSignalType).
    @Test
    void analyzePublishesGdSignalTypeForBareAndReceiverSignalValueReads() throws Exception {
        var analyzed = analyze(
                "expr_type_signal_value_reads.gd",
                """
                        class_name ExprTypeSignalValueReads
                        extends Node
                        
                        signal pinged
                        
                        func ping(other: ExprTypeSignalValueReads):
                            pinged
                            self.pinged
                            other.pinged
                            other.ready
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareSignal = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var selfSignal = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var otherSignal = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );
        var engineSignal = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3)).expression()
        );

        var bareType = analyzed.analysisData().expressionTypes().get(bareSignal);
        var selfType = analyzed.analysisData().expressionTypes().get(selfSignal);
        var otherType = analyzed.analysisData().expressionTypes().get(otherSignal);
        var engineType = analyzed.analysisData().expressionTypes().get(engineSignal);
        var otherMember = analyzed.analysisData().resolvedMembers().get(
                assertInstanceOf(AttributePropertyStep.class, otherSignal.steps().getFirst())
        );
        var engineMember = analyzed.analysisData().resolvedMembers().get(
                assertInstanceOf(AttributePropertyStep.class, engineSignal.steps().getFirst())
        );

        assertAll(
                () -> assertNotNull(bareType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, bareType.status()),
                () -> assertInstanceOf(GdSignalType.class, bareType.publishedType()),
                () -> assertNotNull(selfType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, selfType.status()),
                () -> assertInstanceOf(GdSignalType.class, selfType.publishedType()),
                () -> assertNotNull(otherType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, otherType.status()),
                () -> assertInstanceOf(GdSignalType.class, otherType.publishedType()),
                () -> assertNotNull(engineType),
                () -> assertEquals(FrontendExpressionTypeStatus.RESOLVED, engineType.status()),
                () -> assertInstanceOf(GdSignalType.class, engineType.publishedType()),
                () -> assertNotNull(otherMember),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, otherMember.status()),
                () -> assertEquals(FrontendBindingKind.SIGNAL, otherMember.bindingKind()),
                () -> assertNotNull(engineMember),
                () -> assertEquals(FrontendMemberResolutionStatus.RESOLVED, engineMember.status()),
                () -> assertEquals(FrontendBindingKind.SIGNAL, engineMember.bindingKind()),
                () -> assertEquals("ready", engineMember.memberName())
        );
    }

    @Test
    void analyzeResolvesCallableBindAndSubscriptRoutesAndRejectsDirectCallableInvocationVariants() throws Exception {
        var analyzed = analyze(
                "expr_type_callable_bind_routes.gd",
                """
                        class_name ExprTypeCallableBindRoutes
                        extends RefCounted
                        
                        class Worker:
                            static func build(value: int) -> int:
                                return value
                        
                        func helper(value: int) -> int:
                            return value
                        
                        func consume(cb: Callable) -> Callable:
                            return cb
                        
                        func ping(items: Array[Callable], dict: Dictionary[String, Callable]):
                            helper.bind(1)
                            self.helper.bind(1)
                            Worker.build.bind(1)
                            items[0].bind(1)
                            dict["cb"].call()
                            consume(items[0])
                            helper.bind(1)()
                            self.helper.bind(1)()
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        var bareBind = assertInstanceOf(AttributeExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(0)).expression());
        var selfBind = assertInstanceOf(AttributeExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(1)).expression());
        var staticBind = assertInstanceOf(AttributeExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(2)).expression());
        var subscriptBind = assertInstanceOf(AttributeExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(3)).expression());
        var callableCall = assertInstanceOf(AttributeExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(4)).expression());
        var consumeCall = assertInstanceOf(CallExpression.class, assertInstanceOf(ExpressionStatement.class, statements.get(5)).expression());

        for (var callableExpression : List.of(bareBind, selfBind, staticBind, subscriptBind, consumeCall)) {
            var expressionType = analyzed.analysisData().expressionTypes().get(callableExpression);
            assertNotNull(expressionType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, expressionType.status());
            assertInstanceOf(GdCallableType.class, expressionType.publishedType());
        }

        var callableCallType = analyzed.analysisData().expressionTypes().get(callableCall);
        assertNotNull(callableCallType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, callableCallType.status());
        assertEquals(GdVariantType.VARIANT, callableCallType.publishedType());

        assertInvalidDirectCallIsSkipped(analyzed, assertInstanceOf(ExpressionStatement.class, statements.get(6)));
        assertInvalidDirectCallIsSkipped(analyzed, assertInstanceOf(ExpressionStatement.class, statements.get(7)));
        var errors = analyzed.analysisData().diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                .toList();
        assertEquals(2, errors.size(), errors::toString);
        assertTrue(errors.stream().allMatch(error -> error.category().equals("parse.call.invalid_callee")));
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
    }

    @Test
    void analyzeWarnsForDiscardedNonVoidBareCallButNotVoidCall() throws Exception {
        var analyzed = analyze(
                "expr_type_discarded_calls.gd",
                """
                        class_name ExprTypeDiscardedCalls
                        extends RefCounted
                        
                        func helper() -> int:
                            return 1
                        
                        func noop() -> void:
                            pass
                        
                        func ping():
                            helper()
                            noop()
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var helperCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var noopCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );

        var helperCallType = analyzed.analysisData().expressionTypes().get(helperCall);
        assertNotNull(helperCallType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, helperCallType.status());
        assertEquals("int", helperCallType.publishedType().getTypeName());

        var noopCallType = analyzed.analysisData().expressionTypes().get(noopCall);
        assertNotNull(noopCallType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, noopCallType.status());
        assertEquals("void", noopCallType.publishedType().getTypeName());

        var discardedDiagnostics = diagnosticsByCategory(analyzed, "sema.discarded_expression");
        assertEquals(1, discardedDiagnostics.size());
        assertTrue(discardedDiagnostics.getFirst().message().contains("int"));
    }

    @Test
    void analyzeResolvesUtilityCallWithoutReturnMetadataAsVoid() throws Exception {
        var analyzed = analyze(
                "expr_type_void_utility_call.gd",
                """
                        class_name ExprTypeVoidUtilityCall
                        extends RefCounted
                        
                        func ping(value):
                            print(value)
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var printCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );

        var printCallType = analyzed.analysisData().expressionTypes().get(printCall);
        assertNotNull(printCallType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, printCallType.status());
        assertEquals(GdVoidType.VOID, printCallType.publishedType());

        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePreservesBareTypeMetaMisuseAsFailedWithoutDuplicateExprError() throws Exception {
        var analyzed = analyze(
                "expr_type_type_meta_misuse.gd",
                """
                        class_name ExprTypeTypeMetaMisuse
                        extends RefCounted
                        
                        class Worker:
                            static func build() -> int:
                                return 1
                        
                        func consume(value) -> void:
                            pass
                        
                        func ping():
                            Worker
                            consume(Worker)
                            var bad := Worker
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareWorker = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var consumeCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var badDeclaration = findVariable(pingFunction.body().statements(), "bad");
        var workerArguments = findNodes(
                consumeCall,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("Worker")
        );

        var bareWorkerType = analyzed.analysisData().expressionTypes().get(bareWorker);
        assertNotNull(bareWorkerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, bareWorkerType.status());

        assertEquals(1, workerArguments.size());
        var argumentWorkerType = analyzed.analysisData().expressionTypes().get(workerArguments.getFirst());
        assertNotNull(argumentWorkerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, argumentWorkerType.status());

        var badInitializerType = analyzed.analysisData().expressionTypes().get(badDeclaration.value());
        assertNotNull(badInitializerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, badInitializerType.status());

        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("bad").type());

        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesConditionalExpressionTypesWithoutDeferredDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_semantics.gd",
                """
                        class_name ExprTypeConditionalSemantics
                        extends RefCounted
                        
                        func ping(flag):
                            var cond_value = 1 if flag else 2
                            [1, 2]
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        var conditionalRoot = findVariable(statements, "cond_value").value();
        var arrayRoot = assertInstanceOf(
                ExpressionStatement.class,
                statements.get(1)
        ).expression();

        var conditionalType = analyzed.analysisData().expressionTypes().get(conditionalRoot);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, conditionalType.status());
        assertEquals("int", conditionalType.publishedType().getTypeName());

        // Array literals publish RESOLVED(Array); the conditional is no longer deferred.
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(arrayRoot).status()
        );
        assertEquals("Array", analyzed.analysisData().expressionTypes().get(arrayRoot).publishedType().getTypeName());
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(arrayRoot));

        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
    }

    @Test
    void analyzePublishesNestedConditionalExpressionMergedTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_nested_conditional.gd",
                """
                        class_name ExprTypeNestedConditional
                        extends RefCounted
                        
                        func ping(c1, c2):
                            var nested = 1 if c1 else 2.5 if c2 else 3
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var outer = assertInstanceOf(
                ConditionalExpression.class,
                findVariable(pingFunction.body().statements(), "nested").value()
        );
        // Right-associative: the inner ternary is the outer false arm.
        var inner = assertInstanceOf(ConditionalExpression.class, outer.right());

        var innerType = analyzed.analysisData().expressionTypes().get(inner);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, innerType.status());
        assertEquals("float", innerType.publishedType().getTypeName());

        var outerType = analyzed.analysisData().expressionTypes().get(outer);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, outerType.status());
        assertEquals("float", outerType.publishedType().getTypeName());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
    }

    @Test
    void analyzeReportsConditionalRootAndArmDiagnosticsSeparately() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_diagnosis.gd",
                """
                        class_name ExprTypeConditionalDiagnosis
                        extends RefCounted
                        
                        func void_func() -> void:
                            pass
                        
                        func ping(flag):
                            var failed_arm = missing_identifier if flag else 1
                            var void_arm = void_func() if flag else 1
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        var failedConditional = findVariable(statements, "failed_arm").value();
        var voidConditional = findVariable(statements, "void_arm").value();

        // The failed arm propagates FAILED to the conditional root (binary-style re-ownership).
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                analyzed.analysisData().expressionTypes().get(failedConditional).status()
        );
        // The void arm is RESOLVED(void); only the conditional root is UNSUPPORTED.
        assertEquals(
                FrontendExpressionTypeStatus.UNSUPPORTED,
                analyzed.analysisData().expressionTypes().get(voidConditional).status()
        );

        // The unbound identifier arm itself is FAILED.
        var missingArm = assertInstanceOf(ConditionalExpression.class, failedConditional).left();
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                analyzed.analysisData().expressionTypes().get(missingArm).status()
        );

        // One diagnostic at the unbound identifier arm plus one re-emitted at the conditional root,
        // anchored at their exact ranges.
        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(2, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic ->
                FrontendRange.fromAstRange(missingArm.range()).equals(diagnostic.range())
        ));
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic ->
                FrontendRange.fromAstRange(failedConditional.range()).equals(diagnostic.range())
        ));

        // The void arm itself is RESOLVED(void) with no diagnostic of its own.
        var voidArm = assertInstanceOf(ConditionalExpression.class, voidConditional).left();
        var voidArmType = analyzed.analysisData().expressionTypes().get(voidArm);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, voidArmType.status());
        assertInstanceOf(GdVoidType.class, voidArmType.publishedType());

        // The root owns a single unsupported route, anchored at the void conditional root.
        var unsupportedDiagnostics = diagnosticsByCategory(analyzed, "sema.unsupported_expression_route");
        assertEquals(1, unsupportedDiagnostics.size());
        assertEquals(
                FrontendRange.fromAstRange(voidConditional.range()),
                unsupportedDiagnostics.getFirst().range()
        );
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
    }

    @Test
    void analyzeReportsFailedConditionAtConditionalRoot() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_failed_condition.gd",
                """
                        class_name ExprTypeConditionalFailedCondition
                        extends RefCounted
                        
                        func ping():
                            var x = 1 if missing_condition else 2
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var conditional = findVariable(pingFunction.body().statements(), "x").value();
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                analyzed.analysisData().expressionTypes().get(conditional).status()
        );

        // One diagnostic at the unbound condition plus one re-emitted at the conditional root.
        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(2, expressionDiagnostics.size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
    }

    @Test
    void analyzePublishesContextualContainerArmTypesThroughExpectedType() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_contextual.gd",
                """
                        class_name ExprTypeConditionalContextual
                        extends RefCounted
                        
                        func ping(c):
                            var x: Array[int] = [1] if c else [2]
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var conditional = assertInstanceOf(
                ConditionalExpression.class,
                findVariable(pingFunction.body().statements(), "x").value()
        );

        // Both arms receive Array[int] as expected type, so the merge stays Array[int].
        var conditionalType = analyzed.analysisData().expressionTypes().get(conditional);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, conditionalType.status());
        var mergedArray = assertInstanceOf(GdArrayType.class, conditionalType.publishedType());
        assertEquals("int", mergedArray.getValueType().getTypeName());

        // Both container-literal arms publish a contextual plan.
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(conditional.left()));
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(conditional.right()));
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzePassesExpectedTypeThroughNestedConditionalContainerArms() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_nested_contextual.gd",
                """
                        class_name ExprTypeConditionalNestedContextual
                        extends RefCounted
                        
                        func ping(c1, c2):
                            var x: Array[int] = [1] if c1 else [2] if c2 else [3]
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var outer = assertInstanceOf(
                ConditionalExpression.class,
                findVariable(pingFunction.body().statements(), "x").value()
        );
        // Right-associative: the inner ternary is the outer false arm.
        var inner = assertInstanceOf(ConditionalExpression.class, outer.right());

        // Both nesting levels keep the contextual Array[int] merge.
        var outerType = analyzed.analysisData().expressionTypes().get(outer);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, outerType.status());
        assertEquals("int", assertInstanceOf(GdArrayType.class, outerType.publishedType()).getValueType().getTypeName());
        var innerType = analyzed.analysisData().expressionTypes().get(inner);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, innerType.status());
        assertEquals("int", assertInstanceOf(GdArrayType.class, innerType.publishedType()).getValueType().getTypeName());

        // All three container-literal arms publish a contextual plan.
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(outer.left()));
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(inner.left()));
        assertNotNull(analyzed.analysisData().containerLiteralPlans().get(inner.right()));
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsLaterStatementsTypingAfterFailedConditionalArm() throws Exception {
        var analyzed = analyze(
                "expr_type_conditional_negative.gd",
                """
                        class_name ExprTypeConditionalNegative
                        extends RefCounted
                        
                        func ping(c):
                            var x = missing if c else 1
                            var y = 1
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();

        // Error category is anchored on the failed arm / conditional root.
        assertFalse(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertEquals(
                FrontendExpressionTypeStatus.FAILED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "x").value()).status()
        );

        // The bad subtree is skipped: the following legal statement still publishes its type.
        var yType = analyzed.analysisData().expressionTypes().get(findVariable(statements, "y").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, yType.status());
        assertEquals("int", yType.publishedType().getTypeName());
    }

    @Test
    void analyzePublishesUnaryExpressionTypesWithoutDeferredDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_unary_semantics.gd",
                """
                        class_name ExprTypeUnarySemantics
                        extends RefCounted
                        
                        func ping(items: Array[int], dynamic_value, typed_variant: Variant):
                            var neg: int = -1
                            var pos: int = +1
                            var bit: int = ~1
                            var logic_true: bool = !true
                            var logic_array: bool = not items
                            var dynamic_result := -dynamic_value
                            var dynamic_variant_result := not typed_variant
                            var invalid: int = ~"hello"
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "neg").value()).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "pos").value()).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "bit").value()).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "logic_true").value()).status()
        );
        var typedArrayNot = analyzed.analysisData().expressionTypes().get(findVariable(statements, "logic_array").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, typedArrayNot.status());
        assertEquals("bool", typedArrayNot.publishedType().getTypeName());

        var dynamicResult = analyzed.analysisData().expressionTypes().get(findVariable(statements, "dynamic_result").value());
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicResult.status());
        assertEquals(GdVariantType.VARIANT, dynamicResult.publishedType());

        var dynamicVariantResult = analyzed.analysisData().expressionTypes().get(
                findVariable(statements, "dynamic_variant_result").value()
        );
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicVariantResult.status());
        assertEquals(GdVariantType.VARIANT, dynamicVariantResult.publishedType());

        var invalidResult = analyzed.analysisData().expressionTypes().get(findVariable(statements, "invalid").value());
        assertEquals(FrontendExpressionTypeStatus.FAILED, invalidResult.status());

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(1, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.getFirst().message().contains(
                "Unary operator '~' is not defined for operand type 'String'"
        ));
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesBinaryExpressionTypesWithoutDeferredDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_binary_semantics.gd",
                """
                        class_name ExprTypeBinarySemantics
                        extends RefCounted
                        
                        func ping(
                            ints_a: Array[int],
                            ints_b: Array[int],
                            names: Array[String],
                            raw_array: Array,
                            dynamic_value,
                            typed_variant: Variant
                        ):
                            var add: int = 1 + 2
                            var compare: bool = 1 == 2
                            var membership: bool = 1 in ints_a
                            var dynamic_sum := dynamic_value + 1
                            var dynamic_variant_sum := typed_variant + 1
                            var logic_and: bool = dynamic_value and 0
                            var logic_or: bool = typed_variant or 0
                            var preserved := ints_a + ints_b
                            var widened := ints_a + names
                            var raw_widened := ints_a + raw_array
                            var mixed_int_float := 1 + 1.0
                            var mixed_float_int := 1.0 + 1
                            var invalid: int = "hello" & 1
                            var not_in_membership = 1 not in ints_a
                        """
        );

        var statements = findFunction(analyzed.ast(), "ping").body().statements();
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "add").value()).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "compare").value()).status()
        );
        assertEquals(
                FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(findVariable(statements, "membership").value()).status()
        );

        var dynamicSum = analyzed.analysisData().expressionTypes().get(findVariable(statements, "dynamic_sum").value());
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicSum.status());
        assertEquals(GdVariantType.VARIANT, dynamicSum.publishedType());

        var dynamicVariantSum = analyzed.analysisData().expressionTypes().get(
                findVariable(statements, "dynamic_variant_sum").value()
        );
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicVariantSum.status());
        assertEquals(GdVariantType.VARIANT, dynamicVariantSum.publishedType());

        var logicAnd = analyzed.analysisData().expressionTypes().get(findVariable(statements, "logic_and").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, logicAnd.status());
        assertEquals("bool", logicAnd.publishedType().getTypeName());

        var logicOr = analyzed.analysisData().expressionTypes().get(findVariable(statements, "logic_or").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, logicOr.status());
        assertEquals("bool", logicOr.publishedType().getTypeName());

        var preserved = analyzed.analysisData().expressionTypes().get(findVariable(statements, "preserved").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, preserved.status());
        assertEquals("Array[int]", preserved.publishedType().getTypeName());

        var widened = analyzed.analysisData().expressionTypes().get(findVariable(statements, "widened").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, widened.status());
        assertEquals("Array", widened.publishedType().getTypeName());

        var rawWidened = analyzed.analysisData().expressionTypes().get(findVariable(statements, "raw_widened").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, rawWidened.status());
        assertEquals("Array", rawWidened.publishedType().getTypeName());

        var mixedIntFloat = analyzed.analysisData().expressionTypes().get(
                findVariable(statements, "mixed_int_float").value()
        );
        assertEquals(FrontendExpressionTypeStatus.FAILED, mixedIntFloat.status());

        var mixedFloatInt = analyzed.analysisData().expressionTypes().get(
                findVariable(statements, "mixed_float_int").value()
        );
        assertEquals(FrontendExpressionTypeStatus.FAILED, mixedFloatInt.status());

        var invalid = analyzed.analysisData().expressionTypes().get(findVariable(statements, "invalid").value());
        assertEquals(FrontendExpressionTypeStatus.FAILED, invalid.status());

        // `not in` now resolves through the composite rule `not (lhs in rhs)` and publishes bool.
        var notInMembership = analyzed.analysisData().expressionTypes().get(
                findVariable(statements, "not_in_membership").value()
        );
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, notInMembership.status());
        assertEquals("bool", notInMembership.publishedType().getTypeName());

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(3, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains(
                "Binary operator '+' is not defined for operand types 'int' and 'float'"
        )));
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains(
                "Binary operator '+' is not defined for operand types 'float' and 'int'"
        )));
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains(
                "Binary operator '&' is not defined for operand types 'String' and 'int'"
        )));

        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());

        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesStringFormatTypesAndRecoversFromUnsupportedRightOperand() throws Exception {
        var analyzed = analyze(
                "expr_type_string_format_recovery.gd",
                """
                        class_name ExprTypeStringFormatRecovery
                        extends RefCounted
                        
                        class Point:
                            var x: int = 0
                        
                        func ping(typed_variant: Variant):
                            var ok: String = "value=%s" % "a"
                            var bad = "value=%s" % Point.new()
                            var after: String = "value=%d" % 1
                            var variant_ok: String = "value=%s" % typed_variant
                        """
        );

        var statements = findFunction(analyzed.ast(), "ping").body().statements();

        // Happy path: exact metadata right operands publish String.
        var ok = analyzed.analysisData().expressionTypes().get(findVariable(statements, "ok").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, ok.status());
        assertEquals("String", ok.publishedType().getTypeName());

        // Negative: a script-class right operand is fail-closed; only the bad subtree fails.
        var bad = analyzed.analysisData().expressionTypes().get(findVariable(statements, "bad").value());
        assertEquals(FrontendExpressionTypeStatus.FAILED, bad.status());

        // The module keeps working after the bad subtree: later legal expressions stay resolved.
        var after = analyzed.analysisData().expressionTypes().get(findVariable(statements, "after").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, after.status());
        assertEquals("String", after.publishedType().getTypeName());

        // A runtime-open (Variant) right operand keeps static String precision.
        var variantOk = analyzed.analysisData().expressionTypes().get(findVariable(statements, "variant_ok").value());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, variantOk.status());
        assertEquals("String", variantOk.publishedType().getTypeName());

        // Exactly one root-owned sema.expression_resolution for the bad subtree; the script-class
        // type name rendering is intentionally not frozen beyond the `Point` marker.
        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(1, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.getFirst().message().contains(
                "Binary operator '%' is not defined for operand types 'String' and '"
        ));
        assertTrue(expressionDiagnostics.getFirst().message().contains("Point"));

        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesResolvedVoidForStatementAssignmentsWithoutDiscardedWarnings() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_success.gd",
                """
                        class_name ExprTypeAssignmentSuccess
                        extends RefCounted
                        
                        var hp: int = 0
                        
                        class Holder:
                            var values: Array[int]
                        
                        func ping(values: Array[int], holder: Holder):
                            hp = 1
                            self.hp = 2
                            values[0] = 3
                            holder.values[0] = 4
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var assignments = List.of(
                assertInstanceOf(
                        AssignmentExpression.class,
                        assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(0)).expression()
                ),
                assertInstanceOf(
                        AssignmentExpression.class,
                        assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
                ),
                assertInstanceOf(
                        AssignmentExpression.class,
                        assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
                ),
                assertInstanceOf(
                        AssignmentExpression.class,
                        assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3)).expression()
                )
        );

        for (var assignment : assignments) {
            var assignmentType = analyzed.analysisData().expressionTypes().get(assignment);
            assertNotNull(assignmentType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, assignmentType.status());
            assertEquals(GdVoidType.VOID, assignmentType.publishedType());
        }

        var explicitSelfAssignment = assertInstanceOf(AttributeExpression.class, assignments.get(1).left());
        var explicitSelf = assertInstanceOf(SelfExpression.class, explicitSelfAssignment.base());
        var explicitSelfType = analyzed.analysisData().expressionTypes().get(explicitSelf);
        assertNotNull(explicitSelfType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, explicitSelfType.status());
        assertEquals("ExprTypeAssignmentSuccess", explicitSelfType.publishedType().getTypeName());
        assertEquals(
                1,
                analyzed.analysisData().expressionTypes().entrySet().stream()
                        .filter(entry -> entry.getKey() instanceof SelfExpression)
                        .count()
        );

        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesAssignmentTargetPrefixFactsWithoutDuplicateDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_self_prefix_narrow.gd",
                """
                        class_name ExprTypeAssignmentSelfPrefixNarrow
                        extends RefCounted
                        
                        var hp: int = 0
                        var payloads: Array[int]
                        
                        class Holder:
                            var hp: int = 0
                        
                        func ping(holder: Holder, delta: int, index: int):
                            hp = delta
                            holder.hp = delta
                            self.hp = delta
                            self.hp += delta
                            self.payloads[index] = delta
                        """
        );

        var assignments = findNodes(findFunction(analyzed.ast(), "ping"), AssignmentExpression.class, _ -> true);
        assertEquals(5, assignments.size());
        for (var assignment : assignments) {
            var assignmentType = analyzed.analysisData().expressionTypes().get(assignment);
            assertNotNull(assignmentType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, assignmentType.status());
            assertEquals(GdVoidType.VOID, assignmentType.publishedType());
        }

        var bareIdentifierTarget = assertInstanceOf(IdentifierExpression.class, assignments.getFirst().left());
        var holderTarget = assertInstanceOf(AttributeExpression.class, assignments.get(1).left());
        var directSelfTarget = assertInstanceOf(AttributeExpression.class, assignments.get(2).left());
        var compoundSelfTarget = assertInstanceOf(AttributeExpression.class, assignments.get(3).left());
        var attributeSubscriptSelfTarget = assertInstanceOf(AttributeExpression.class, assignments.get(4).left());

        assertNull(analyzed.analysisData().expressionTypes().get(bareIdentifierTarget));
        assertNotNull(analyzed.analysisData().expressionTypes().get(holderTarget.base()));
        assertNotNull(analyzed.analysisData().expressionTypes().get(
                assertInstanceOf(SelfExpression.class, directSelfTarget.base())
        ));
        assertNotNull(analyzed.analysisData().expressionTypes().get(
                assertInstanceOf(SelfExpression.class, compoundSelfTarget.base())
        ));
        assertNotNull(analyzed.analysisData().expressionTypes().get(
                assertInstanceOf(SelfExpression.class, attributeSubscriptSelfTarget.base())
        ));

        var indexTargetArgument = findNode(
                attributeSubscriptSelfTarget,
                IdentifierExpression.class,
                identifier -> identifier.name().equals("index")
        );
        var indexTargetArgumentType = analyzed.analysisData().expressionTypes().get(indexTargetArgument);
        assertNotNull(indexTargetArgumentType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, indexTargetArgumentType.status());

        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesBlockedExplicitSelfAssignmentTargetPrefixInStaticContext() throws Exception {
        var analyzed = analyze(
                "expr_type_static_self_assignment_target.gd",
                """
                        class_name ExprTypeStaticSelfAssignmentTarget
                        extends RefCounted
                        
                        var hp: int = 0
                        
                        static func ping_static():
                            self.hp = 1
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping_static");
        var assignment = findNode(pingFunction, AssignmentExpression.class, _ -> true);
        var target = assertInstanceOf(AttributeExpression.class, assignment.left());
        var explicitSelf = assertInstanceOf(SelfExpression.class, target.base());
        var explicitSelfType = analyzed.analysisData().expressionTypes().get(explicitSelf);
        assertNotNull(explicitSelfType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, explicitSelfType.status());
        assertTrue(explicitSelfType.detailReason().contains("static context"));

        var assignmentType = analyzed.analysisData().expressionTypes().get(assignment);
        assertNotNull(assignmentType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, assignmentType.status());
        assertTrue(assignmentType.detailReason().contains("static context"));

        var bindingDiagnostics = diagnosticsByCategory(analyzed, "sema.binding");
        assertEquals(1, bindingDiagnostics.size());
        assertTrue(bindingDiagnostics.getFirst().message().contains("static context"));
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
    }

    @Test
    void analyzeKeepsExplicitSelfPropertyInitializerBoundaryUnchanged() throws Exception {
        var analyzed = analyze(
                "expr_type_property_initializer_self_boundary.gd",
                """
                        class_name ExprTypePropertyInitializerSelfBoundary
                        extends RefCounted
                        
                        var hp: int = 0
                        var blocked := self.hp
                        """
        );

        var blockedDeclaration = findVariable(
                assertInstanceOf(SourceFile.class, analyzed.ast()).statements(),
                "blocked"
        );
        var blockedExpression = assertInstanceOf(AttributeExpression.class, blockedDeclaration.value());
        var explicitSelf = assertInstanceOf(SelfExpression.class, blockedExpression.base());
        var explicitSelfType = analyzed.analysisData().expressionTypes().get(explicitSelf);
        assertNotNull(explicitSelfType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, explicitSelfType.status());
        assertTrue(explicitSelfType.detailReason().contains("Property initializer"));

        var blockedExpressionType = analyzed.analysisData().expressionTypes().get(blockedExpression);
        assertNotNull(blockedExpressionType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedExpressionType.status());
        assertTrue(blockedExpressionType.detailReason().contains("Property initializer"));

        var boundaryDiagnostics = diagnosticsByCategory(analyzed, "sema.unsupported_binding_subtree");
        assertEquals(1, boundaryDiagnostics.size());
        assertTrue(boundaryDiagnostics.getFirst().message().contains("Property initializer"));
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
    }

    @Test
    void analyzeResolvesOnreadyGetNodeHeadsAndExplicitReceiverSuffixes() throws Exception {
        var analyzed = analyze(
                "expr_type_onready_suffix_boundary.gd",
                """
                        class_name ExprTypeOnreadySuffixBoundary
                        extends Node
                        
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        static func build() -> ExprTypeOnreadySuffixBoundary:
                            return null
                        
                        @onready var child_name: StringName = $Child.name
                        @onready var unique_name: StringName = %Unique.get_name()
                        @onready var get_name_callable: Callable = $Child.get_name
                        @onready var renamed_signal: Signal = $Child.renamed
                        @onready var self_name: StringName = $".".get_name()
                        @onready var parent_name: StringName = $Child.get_parent().get_name()
                        @onready var helper_result := build().payload
                        @onready var cast_name: StringName = ($Child as Node).name
                        @onready var conditional_name: StringName = $Child.name if true else %Unique.get_name()
                        @onready var mixed := [$Child, payload]
                        """
        );

        // Every get-node head publishes RESOLVED(Node); because the enclosing island is an
        // eligible @onready initializer, each explicit receiver suffix then types through the
        // ordinary resolved-member route instead of sealing at the owner boundary.
        var getNodeExpressions = findNodes(analyzed.ast(), GetNodeExpression.class, ignored -> true);
        assertEquals(10, getNodeExpressions.size());
        for (var getNodeExpression : getNodeExpressions) {
            var published = analyzed.analysisData().expressionTypes().get(getNodeExpression);
            assertNotNull(published);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, published.status());
            assertEquals("Node", published.publishedType().getTypeName());
        }

        for (var entry : Map.of(
                "child_name", "StringName",
                "unique_name", "StringName",
                "get_name_callable", "Callable",
                "renamed_signal", "Signal",
                "self_name", "StringName",
                "parent_name", "StringName",
                "helper_result", "int",
                "cast_name", "StringName",
                "conditional_name", "StringName"
        ).entrySet()) {
            var declaration = findNode(
                    analyzed.ast(),
                    VariableDeclaration.class,
                    candidate -> candidate.name().equals(entry.getKey())
            );
            var chainType = analyzed.analysisData().expressionTypes().get(declaration.value());
            assertNotNull(chainType, entry.getKey());
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, chainType.status(), entry.getKey());
            assertEquals(entry.getValue(), chainType.publishedType().getTypeName(), entry.getKey());
        }

        // The ready-time marker does not exempt sibling subtrees: the bare instance property
        // element inside the container keeps its own binding boundary. Like every bare-member
        // boundary this seal is silent — BLOCKED at fact level without a subtree diagnostic,
        // which is reserved for `self`/`super` roots.
        var mixedDeclaration = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                candidate -> candidate.name().equals("mixed")
        );
        var payloadElement = findNode(
                mixedDeclaration.value(),
                IdentifierExpression.class,
                identifier -> identifier.name().equals("payload")
        );
        var payloadType = analyzed.analysisData().expressionTypes().get(payloadElement);
        assertNotNull(payloadType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, payloadType.status());
        assertTrue(payloadType.detailReason().contains("payload"));
        var mixedType = analyzed.analysisData().expressionTypes().get(mixedDeclaration.value());
        assertNotNull(mixedType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, mixedType.status());

        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_binding_subtree").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.binding").isEmpty());
        assertFalse(analyzed.analysisData().diagnostics().hasErrors());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.member_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.call_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
    }

    @Test
    void analyzeKeepsDirectSelfBoundariesInsideOnreadyPropertyInitializer() throws Exception {
        var analyzed = analyze(
                "expr_type_onready_direct_self_boundary.gd",
                """
                        class_name ExprTypeOnreadyDirectSelfBoundary
                        extends Node
                        
                        var payload: int = 1
                        
                        func read() -> int:
                            return 1
                        
                        @onready var via_self := self.payload
                        @onready var via_super := super.get_name()
                        @onready var bare_field := payload
                        @onready var bare_call := read()
                        @onready var bare_method_ref: Callable = get_name
                        @onready var bare_signal: Signal = renamed
                        @onready var wrapped_self := (self as Node).name
                        @onready var conditional_self := self if true else $Child
                        @onready var conditional_suffix_self := (self if true else $Child).name
                        @onready var arg_self := $Child.is_ancestor_of(self)
                        @onready var arg_bare := $Child.set_name(name)
                        """
        );

        // Ready-time initializers open only the get-node leaf: `self`, `super`, and implicit-self
        // bare members stay sealed by the same binding/head boundaries as any other initializer,
        // in every syntactic position (chain head, cast operand, conditional arm, call argument).
        // Releasing the suffix owner boundary does not reopen them: a blocked `self` arm keeps
        // the conditional head blocked, and a blocked `self`/bare-member argument keeps the
        // enclosing call blocked before the suffix boundary is even consulted.
        for (var name : List.of(
                "via_self", "via_super", "bare_field", "bare_call", "bare_method_ref",
                "bare_signal", "wrapped_self", "conditional_self", "conditional_suffix_self",
                "arg_self", "arg_bare"
        )) {
            var declaration = findNode(
                    analyzed.ast(),
                    VariableDeclaration.class,
                    candidate -> candidate.name().equals(name)
            );
            var rootType = analyzed.analysisData().expressionTypes().get(declaration.value());
            assertNotNull(rootType, name);
            assertEquals(FrontendExpressionTypeStatus.BLOCKED, rootType.status(), name);
        }

        // `self`/`super` uses seal through the subtree boundary (6 roots contain them). The
        // implicit-self bare members — including the bare method reference `get_name` and the
        // bare signal `renamed` — hit the same boundary through their blocked binding, which
        // stays silent at diagnostic level like every bare-member boundary, so neither they
        // nor the `name` argument in `arg_bare` add a diagnostic.
        var bareFieldRoot = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                candidate -> candidate.name().equals("bare_field")
        ).value();
        var bareCallRoot = findNode(
                analyzed.ast(),
                VariableDeclaration.class,
                candidate -> candidate.name().equals("bare_call")
        ).value();
        assertTrue(analyzed.analysisData().expressionTypes().get(bareFieldRoot).detailReason().contains("payload"));
        assertTrue(analyzed.analysisData().expressionTypes().get(bareCallRoot).detailReason().contains("read"));

        var bindingDiagnostics = diagnosticsByCategory(analyzed, "sema.unsupported_binding_subtree");
        assertEquals(6, bindingDiagnostics.size());
        assertTrue(bindingDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("'self'")));
        assertTrue(bindingDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("'super'")));
        assertTrue(diagnosticsByCategory(analyzed, "sema.binding").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_chain_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(analyzed.analysisData().diagnostics().hasErrors());
    }

    @Test
    void analyzeRejectsIllegalTargetsAndAssignabilityFailures() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_failures.gd",
                """
                        class_name ExprTypeAssignmentFailures
                        extends RefCounted
                        
                        signal pinged
                        
                        class Worker:
                            static func build() -> int:
                                return 1
                        
                        func helper() -> int:
                            return 1
                        
                        func ping(values: Array[int]):
                            pinged = 1
                            self.pinged = 1
                            Worker = 1
                            helper = 1
                            values[0] = ""
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareSignalAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(0)).expression()
        );
        var signalAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var typeMetaAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );
        var callableAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3)).expression()
        );
        var assignabilityFailure = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(4)).expression()
        );

        var bareSignalAssignmentType = analyzed.analysisData().expressionTypes().get(bareSignalAssignment);
        assertNotNull(bareSignalAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, bareSignalAssignmentType.status());
        assertEquals("Signal 'pinged' is read-only and cannot be assigned", bareSignalAssignmentType.detailReason());
        assertInstanceOf(IdentifierExpression.class, bareSignalAssignment.left());

        var signalAssignmentType = analyzed.analysisData().expressionTypes().get(signalAssignment);
        assertNotNull(signalAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, signalAssignmentType.status());
        assertTrue(signalAssignmentType.detailReason().contains("Signal"));

        var typeMetaAssignmentType = analyzed.analysisData().expressionTypes().get(typeMetaAssignment);
        assertNotNull(typeMetaAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, typeMetaAssignmentType.status());
        assertTrue(typeMetaAssignmentType.detailReason().contains("Type-meta"));

        var callableAssignmentType = analyzed.analysisData().expressionTypes().get(callableAssignment);
        assertNotNull(callableAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, callableAssignmentType.status());
        assertTrue(callableAssignmentType.detailReason().contains("cannot be assigned"));

        var assignabilityFailureType = analyzed.analysisData().expressionTypes().get(assignabilityFailure);
        assertNotNull(assignabilityFailureType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, assignabilityFailureType.status());
        assertTrue(assignabilityFailureType.detailReason().contains("not assignable"));

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(5, expressionDiagnostics.size());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzeRejectsReadonlyPropertyWritesThroughBareAndAttributeRoutes() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_readonly_property.gd",
                """
                        class_name ExprTypeAssignmentReadonlyProperty
                        extends ReadonlyBase
                        
                        func ping():
                            locked = 1
                            self.locked = 1
                        """,
                registryWithReadonlyEngineBase()
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bareAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(0)).expression()
        );
        var attributeAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );

        var bareAssignmentType = analyzed.analysisData().expressionTypes().get(bareAssignment);
        assertNotNull(bareAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, bareAssignmentType.status());
        assertEquals("Property 'locked' is not writable", bareAssignmentType.detailReason());

        var attributeAssignmentType = analyzed.analysisData().expressionTypes().get(attributeAssignment);
        assertNotNull(attributeAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, attributeAssignmentType.status());
        assertEquals("Property 'locked' is not writable", attributeAssignmentType.detailReason());

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(2, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.stream().allMatch(diagnostic -> diagnostic.message().contains("not writable")));
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzeAcceptsVariantAndDynamicAssignmentTargetsButKeepsImplicitConversionsStrict() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_variant_dynamic.gd",
                """
                        class_name ExprTypeAssignmentVariantDynamic
                        extends RefCounted
                        
                        var field
                        
                        func ping(dynamic_value):
                            var payload
                            var ratio: float = 0.0
                            var count: int = 0
                            payload = 1
                            field = 2
                            self.field = 3
                            dynamic_value[0] = 4
                            ratio = 1
                            count = 1.0
                        """
        );

        var assignments = findNodes(findFunction(analyzed.ast(), "ping"), AssignmentExpression.class, _ -> true);
        for (var successIndex : List.of(0, 1, 2, 3, 4)) {
            var assignmentType = analyzed.analysisData().expressionTypes().get(assignments.get(successIndex));
            assertNotNull(assignmentType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, assignmentType.status());
            assertEquals(GdVoidType.VOID, assignmentType.publishedType());
        }

        var strictImplicitConversionFailure = analyzed.analysisData().expressionTypes().get(assignments.get(5));
        assertNotNull(strictImplicitConversionFailure);
        assertEquals(FrontendExpressionTypeStatus.FAILED, strictImplicitConversionFailure.status());
        assertTrue(strictImplicitConversionFailure.detailReason().contains("not assignable"));
        assertTrue(strictImplicitConversionFailure.detailReason().contains("int"));

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(1, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.getFirst().message().contains("not assignable"));
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesResolvedVoidForSupportedCompoundAssignmentStatementsWithoutDiscardedWarnings()
            throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_compound.gd",
                """
                        class_name ExprTypeAssignmentCompound
                        extends RefCounted
                        
                        var hp: int = 0
                        var payload
                        
                        func ping():
                            hp += 1
                            payload += 1
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var assignments = findNodes(pingFunction, AssignmentExpression.class, _ -> true);
        for (var compoundAssignment : assignments) {
            var compoundAssignmentType = analyzed.analysisData().expressionTypes().get(compoundAssignment);
            assertNotNull(compoundAssignmentType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, compoundAssignmentType.status());
            assertEquals(GdVoidType.VOID, compoundAssignmentType.publishedType());
        }

        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzeReportsExpressionResolutionForCompoundAssignmentWritebackMismatch() throws Exception {
        var analyzed = analyze(
                "expr_type_assignment_compound_writeback_mismatch.gd",
                """
                        class_name ExprTypeAssignmentCompoundWritebackMismatch
                        extends RefCounted
                        
                        func ping(values: Array[int], raw_array: Array):
                            values += raw_array
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var compoundAssignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );

        var compoundAssignmentType = analyzed.analysisData().expressionTypes().get(compoundAssignment);
        assertNotNull(compoundAssignmentType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, compoundAssignmentType.status());
        assertTrue(compoundAssignmentType.detailReason().contains("not assignable"));
        assertTrue(compoundAssignmentType.detailReason().contains("Array[int]"));

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(1, expressionDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, expressionDiagnostics.getFirst().severity());
        assertTrue(expressionDiagnostics.getFirst().message().contains("not assignable"));
        assertTrue(diagnosticsByCategory(analyzed, "sema.unsupported_expression_route").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzePublishesAttributeStepTypesForCallPropertyAndSubscriptChains() throws Exception {
        var analyzed = analyze(
                "expr_type_attribute_step_publication.gd",
                """
                        class_name ExprTypeAttributeStepPublication
                        extends RefCounted
                        
                        var payloads: Dictionary[int, ExprTypeAttributeStepPublication]
                        var text: String
                        var value: int
                        
                        func fetch(seed: int) -> ExprTypeAttributeStepPublication:
                            return self
                        
                        func ping(seed: int, dynamic_host):
                            self.fetch(seed).value
                            self.payloads[seed].value
                            dynamic_host.payloads[seed]
                            self.payloads["bad"]
                            self.text[0]
                        """,
                registryWithKeyedStringBuiltin()
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        var callChain = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(0)).expression()
        );
        var resolvedSubscriptChain = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(1)).expression()
        );
        var dynamicSubscriptChain = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(2)).expression()
        );
        var failedSubscriptChain = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(3)).expression()
        );
        var unsupportedSubscriptChain = assertInstanceOf(
                AttributeExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(4)).expression()
        );

        var fetchStep = assertInstanceOf(AttributeCallStep.class, callChain.steps().getFirst());
        var fetchedValueStep = assertInstanceOf(AttributePropertyStep.class, callChain.steps().get(1));
        var resolvedSubscriptStep = assertInstanceOf(AttributeSubscriptStep.class, resolvedSubscriptChain.steps().getFirst());
        var resolvedValueStep = assertInstanceOf(AttributePropertyStep.class, resolvedSubscriptChain.steps().get(1));
        var dynamicSubscriptStep = assertInstanceOf(AttributeSubscriptStep.class, dynamicSubscriptChain.steps().getFirst());
        var failedSubscriptStep = assertInstanceOf(AttributeSubscriptStep.class, failedSubscriptChain.steps().getFirst());
        var unsupportedSubscriptStep = assertInstanceOf(
                AttributeSubscriptStep.class,
                unsupportedSubscriptChain.steps().getFirst()
        );

        var fetchStepType = analyzed.analysisData().expressionTypes().get(fetchStep);
        assertNotNull(fetchStepType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, fetchStepType.status());
        assertEquals("ExprTypeAttributeStepPublication", fetchStepType.publishedType().getTypeName());

        var fetchedValueStepType = analyzed.analysisData().expressionTypes().get(fetchedValueStep);
        assertNotNull(fetchedValueStepType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, fetchedValueStepType.status());
        assertEquals("int", fetchedValueStepType.publishedType().getTypeName());

        var resolvedSubscriptStepType = analyzed.analysisData().expressionTypes().get(resolvedSubscriptStep);
        assertNotNull(resolvedSubscriptStepType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, resolvedSubscriptStepType.status());
        assertEquals("ExprTypeAttributeStepPublication", resolvedSubscriptStepType.publishedType().getTypeName());

        var resolvedValueStepType = analyzed.analysisData().expressionTypes().get(resolvedValueStep);
        assertNotNull(resolvedValueStepType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, resolvedValueStepType.status());
        assertEquals("int", resolvedValueStepType.publishedType().getTypeName());

        var dynamicSubscriptStepType = analyzed.analysisData().expressionTypes().get(dynamicSubscriptStep);
        assertNotNull(dynamicSubscriptStepType);
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicSubscriptStepType.status());
        assertEquals(GdVariantType.VARIANT, dynamicSubscriptStepType.publishedType());

        var failedSubscriptStepType = analyzed.analysisData().expressionTypes().get(failedSubscriptStep);
        assertNotNull(failedSubscriptStepType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, failedSubscriptStepType.status());
        assertTrue(failedSubscriptStepType.detailReason().contains("not frontend-boundary compatible"));

        var unsupportedSubscriptStepType = analyzed.analysisData().expressionTypes().get(unsupportedSubscriptStep);
        assertNotNull(unsupportedSubscriptStepType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, unsupportedSubscriptStepType.status());
        assertTrue(unsupportedSubscriptStepType.detailReason().contains("keyed access metadata"));
    }

    @Test
    void analyzePublishesTypedSubscriptRoutesAndExprOwnedDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_subscript_routes.gd",
                """
                        class_name ExprTypeSubscriptRoutes
                        extends RefCounted
                        
                        func ping(
                                items: Array[int],
                                lookup: Dictionary[String, int],
                                packed: PackedInt32Array,
                                text: String,
                                value: int,
                                dynamic_value
                        ):
                            items[0]
                            lookup["hp"]
                            packed[0]
                            dynamic_value[0]
                            items["bad"]
                            value[0]
                            text[0]
                        """,
                registryWithKeyedStringBuiltin()
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statements = pingFunction.body().statements();
        var itemsSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(0)).expression()
        );
        var lookupSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(1)).expression()
        );
        var packedSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(2)).expression()
        );
        var dynamicSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(3)).expression()
        );
        var badKeySubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(4)).expression()
        );
        var badReceiverSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(5)).expression()
        );
        var unsupportedKeyedSubscript = assertInstanceOf(
                SubscriptExpression.class,
                assertInstanceOf(ExpressionStatement.class, statements.get(6)).expression()
        );

        var itemsType = analyzed.analysisData().expressionTypes().get(itemsSubscript);
        assertNotNull(itemsType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, itemsType.status());
        assertEquals("int", itemsType.publishedType().getTypeName());

        var lookupType = analyzed.analysisData().expressionTypes().get(lookupSubscript);
        assertNotNull(lookupType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, lookupType.status());
        assertEquals("int", lookupType.publishedType().getTypeName());

        var packedType = analyzed.analysisData().expressionTypes().get(packedSubscript);
        assertNotNull(packedType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, packedType.status());
        assertEquals("int", packedType.publishedType().getTypeName());

        var dynamicType = analyzed.analysisData().expressionTypes().get(dynamicSubscript);
        assertNotNull(dynamicType);
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicType.status());
        assertEquals(GdVariantType.VARIANT, dynamicType.publishedType());

        var badKeyType = analyzed.analysisData().expressionTypes().get(badKeySubscript);
        assertNotNull(badKeyType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, badKeyType.status());
        assertTrue(badKeyType.detailReason().contains("not frontend-boundary compatible"));

        var badReceiverType = analyzed.analysisData().expressionTypes().get(badReceiverSubscript);
        assertNotNull(badReceiverType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, badReceiverType.status());
        assertTrue(badReceiverType.detailReason().contains("does not support"));

        var unsupportedKeyedType = analyzed.analysisData().expressionTypes().get(unsupportedKeyedSubscript);
        assertNotNull(unsupportedKeyedType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, unsupportedKeyedType.status());
        assertTrue(unsupportedKeyedType.detailReason().contains("keyed access metadata"));

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(2, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic ->
                diagnostic.message().contains("not frontend-boundary compatible")
        ));
        assertTrue(expressionDiagnostics.stream().anyMatch(diagnostic -> diagnostic.message().contains("does not support")));

        var unsupportedDiagnostics = diagnosticsByCategory(analyzed, "sema.unsupported_expression_route");
        assertEquals(1, unsupportedDiagnostics.size());
        assertEquals(FrontendDiagnosticSeverity.ERROR, unsupportedDiagnostics.getFirst().severity());
        assertTrue(unsupportedDiagnostics.getFirst().message().contains("keyed access metadata"));

        assertTrue(diagnosticsByCategory(analyzed, "sema.deferred_expression_resolution").isEmpty());
        assertEquals(3, diagnosticsByCategory(analyzed, "sema.discarded_expression").size());
    }

    @Test
    void analyzeReportsExprOwnedErrorAndUnsupportedDiagnostics() throws Exception {
        var analyzed = analyze(
                "expr_type_expr_owned_errors.gd",
                """
                        class_name ExprTypeExprOwnedErrors
                        extends RefCounted
                        
                        func helper() -> int:
                            return 1
                        
                        func make_cb() -> Callable:
                            return helper
                        
                        func takes_text(value: String) -> int:
                            return 1
                        
                        func ping():
                            takes_text(1)
                            self.make_cb()()
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var mismatchedBareCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var invalidDirectCall = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));

        var mismatchedBareCallType = analyzed.analysisData().expressionTypes().get(mismatchedBareCall);
        assertNotNull(mismatchedBareCallType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, mismatchedBareCallType.status());

        var mismatchedCall = analyzed.analysisData().resolvedCalls().get(mismatchedBareCall);
        assertNotNull(mismatchedCall);
        assertEquals(FrontendCallResolutionStatus.FAILED, mismatchedCall.status());
        assertInvalidDirectCallIsSkipped(analyzed, invalidDirectCall);

        var expressionDiagnostics = diagnosticsByCategory(analyzed, "sema.expression_resolution");
        assertEquals(1, expressionDiagnostics.size());
        assertTrue(expressionDiagnostics.getFirst().message().contains("No applicable overload"));
        assertEquals(FrontendRange.fromAstRange(mismatchedBareCall.range()), expressionDiagnostics.getFirst().range());

        var errors = analyzed.analysisData().diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.severity() == FrontendDiagnosticSeverity.ERROR)
                .toList();
        assertEquals(2, errors.size(), errors::toString);
    }

    @Test
    void handBuiltCallsPreserveValueRequiredAssignmentAndDirectCallableRejections() throws Exception {
        var parserDiagnostics = new DiagnosticManager();
        var parsed = new GdScriptParserService().parseUnit(Path.of("tmp", "semantic_call_boundaries.gd"), """
                extends RefCounted

                func helper() -> int:
                    return 1
                func make_cb() -> Callable:
                    return helper
                func consume(value: int) -> int:
                    return value
                func ping(dynamic_value):
                    self.consume(dynamic_value[0], 1)
                    self.make_cb()
                """, parserDiagnostics);
        assertTrue(parserDiagnostics.isEmpty(), parserDiagnostics.snapshot().asList()::toString);
        var ast = parsed.ast();
        var ping = findFunction(ast, "ping");
        var consumeStatement = assertInstanceOf(ExpressionStatement.class, ping.body().statements().getFirst());
        var originalChain = assertInstanceOf(AttributeExpression.class, consumeStatement.expression());
        var originalStep = assertInstanceOf(AttributeCallStep.class, originalChain.steps().getFirst());
        var left = assertInstanceOf(SubscriptExpression.class, originalStep.arguments().getFirst());
        var right = originalStep.arguments().getLast();
        var assignment = new AssignmentExpression("=", left, right, new Range(
                left.range().startByte(), right.range().endByte(), left.range().startPoint(), right.range().endPoint()
        ));
        var consumeStep = new AttributeCallStep(originalStep.name(), List.of(assignment), originalStep.range());
        var chain = new AttributeExpression(originalChain.base(), List.of(consumeStep), originalChain.range());
        var callableStatement = assertInstanceOf(ExpressionStatement.class, ping.body().statements().getLast());
        var callable = assertInstanceOf(AttributeExpression.class, callableStatement.expression());
        var directCall = new CallExpression(callable, List.of(), callableStatement.range());
        var nestedAssignmentStatement = new ExpressionStatement(chain, consumeStatement.range());
        var directCallStatement = new ExpressionStatement(directCall, callableStatement.range());
        var manualBody = new Block(List.of(nestedAssignmentStatement, directCallStatement), ping.body().range());
        var manualPing = new FunctionDeclaration(
                ping.name(), ping.parameters(), ping.returnType(), ping.isStatic(), manualBody, ping.range()
        );
        var sourceStatements = new ArrayList<>(ast.statements());
        assertSame(ping, sourceStatements.getLast());
        sourceStatements.set(sourceStatements.size() - 1, manualPing);
        var unit = new FrontendSourceUnit(parsed.path(), parsed.source(), new SourceFile(sourceStatements, ast.range()));
        assertTrue(unit.parseRecoveries().isEmpty());

        for (var compileMode : List.of(false, true)) {
            var diagnostics = new DiagnosticManager();
            var module = new FrontendModule("test_module", List.of(unit));
            var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
            var analyzer = new FrontendSemanticAnalyzer();
            var data = compileMode
                    ? analyzer.analyzeForCompile(module, registry, diagnostics)
                    : analyzer.analyze(module, registry, diagnostics);
            assertFalse(data.skippedSubtreeRoots().containsKey(nestedAssignmentStatement));
            assertFalse(data.skippedSubtreeRoots().containsKey(directCallStatement));
            var assignmentType = data.expressionTypes().get(assignment);
            assertNotNull(assignmentType);
            assertEquals(FrontendExpressionTypeStatus.FAILED, assignmentType.status());
            assertTrue(assignmentType.detailReason().contains("Assignment expressions do not produce an ordinary value"));
            assertEquals(FrontendCallResolutionStatus.FAILED, data.resolvedCalls().get(consumeStep).status());
            var assignmentRange = FrontendRange.fromAstRange(assignment.range());
            var reported = diagnostics.snapshot().asList();
            assertEquals(1, reported.stream().filter(diagnostic ->
                    diagnostic.severity() == FrontendDiagnosticSeverity.ERROR
                            && diagnostic.category().equals("sema.expression_resolution")
                            && assignmentRange.equals(diagnostic.range())
                            && diagnostic.message().contains("Assignment expressions do not produce an ordinary value")
            ).count());

            var callableType = data.expressionTypes().get(callable);
            assertNotNull(callableType);
            assertEquals(FrontendExpressionTypeStatus.RESOLVED, callableType.status());
            assertInstanceOf(GdCallableType.class, callableType.publishedType());
            var directCallType = data.expressionTypes().get(directCall);
            assertNotNull(directCallType);
            assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, directCallType.status());
            assertTrue(directCallType.detailReason().contains("Direct invocation of callable values"));
            var unsupported = reported.stream().filter(diagnostic ->
                    diagnostic.category().equals("sema.unsupported_expression_route")
            ).toList();
            assertEquals(1, unsupported.size(), unsupported::toString);
            assertEquals(FrontendDiagnosticSeverity.ERROR, unsupported.getFirst().severity());
            assertEquals(FrontendRange.fromAstRange(directCall.range()), unsupported.getFirst().range());
            assertTrue(unsupported.getFirst().message().contains("Direct invocation of callable values"));
        }
    }

    private static void assertInvalidDirectCallIsSkipped(
            @NotNull AnalyzedScript analyzed, @NotNull ExpressionStatement statement
    ) {
        var call = assertInstanceOf(CallExpression.class, statement.expression());
        var callee = assertInstanceOf(AttributeExpression.class, call.callee());
        var data = analyzed.analysisData();
        assertTrue(data.skippedSubtreeRoots().containsKey(statement));
        assertNull(data.expressionTypes().get(call));
        assertNull(data.resolvedCalls().get(call));
        assertNull(data.expressionTypes().get(callee));
        var innerCall = assertInstanceOf(AttributeCallStep.class, callee.steps().getLast());
        assertNull(data.expressionTypes().get(innerCall));
        assertNull(data.resolvedCalls().get(innerCall));
        var recoveries = data.parseRecoveriesByOwner().get(statement);
        assertNotNull(recoveries);
        assertEquals(1, recoveries.size());
        var recovery = recoveries.getFirst();
        assertSame(statement, recovery.owner());
        assertEquals("expression", recovery.facet());
        assertEquals("parse.call.invalid_callee", recovery.code());
        var calleeRange = FrontendRange.fromAstRange(callee.range());
        assertEquals(calleeRange, recovery.range());
        assertEquals(1, diagnosticsByCategory(analyzed, "parse.call.invalid_callee").stream().filter(diagnostic ->
                diagnostic.severity() == FrontendDiagnosticSeverity.ERROR && calleeRange.equals(diagnostic.range())
        ).count());
    }

    @Test
    void analyzePreservesFailedHeadFailureAcrossNestedArgumentDependency() throws Exception {
        var analyzed = analyze(
                "expr_type_failed_head_arg.gd",
                """
                        class_name ExprTypeFailedHeadArgument
                        extends RefCounted
                        
                        func consume(value) -> int:
                            return 1
                        
                        func ping():
                            self.consume(missing.payload)
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var consumeStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var consumeExpression = assertInstanceOf(AttributeExpression.class, consumeStatement.expression());
        var failedInner = findNode(
                consumeExpression,
                AttributeExpression.class,
                candidate -> candidate != consumeExpression
        );

        var innerType = analyzed.analysisData().expressionTypes().get(failedInner);
        assertNotNull(innerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, innerType.status());
        assertTrue(innerType.detailReason().contains("chain head"));

        var outerType = analyzed.analysisData().expressionTypes().get(consumeExpression);
        assertNotNull(outerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, outerType.status());
        assertTrue(outerType.detailReason().contains("chain head"));

        assertEquals(
                1,
                analyzed.analysisData().diagnostics().asList().stream()
                        .filter(diagnostic -> diagnostic.category().equals("sema.member_resolution"))
                        .count()
        );
        assertEquals(
                1,
                analyzed.analysisData().diagnostics().asList().stream()
                        .filter(diagnostic -> diagnostic.category().equals("sema.call_resolution"))
                        .count()
        );
    }

    @Test
    void analyzePreservesBlockedStatusAcrossNestedArgumentDependency() throws Exception {
        var analyzed = analyze(
                "expr_type_blocked_arg.gd",
                """
                        class_name BlockedArgumentRoute
                        extends RefCounted
                        
                        class Target:
                            func consume(value) -> int:
                                return 1
                        
                        var payload: int = 1
                        
                        static func ping(target: Target):
                            self.payload
                            target.consume(self.payload)
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var blockedReadStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var blockedCallStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));

        var blockedRead = assertInstanceOf(AttributeExpression.class, blockedReadStatement.expression());
        var blockedCall = assertInstanceOf(AttributeExpression.class, blockedCallStatement.expression());

        var blockedReadType = analyzed.analysisData().expressionTypes().get(blockedRead);
        assertNotNull(blockedReadType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedReadType.status());
        assertEquals("int", blockedReadType.publishedType().getTypeName());

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedCallType.status());
        assertNull(blockedCallType.publishedType());
        assertNotNull(blockedCallType.detailReason());
    }

    @Test
    void analyzePublishesBlockedBareCallWithResolvedReturnType() throws Exception {
        var analyzed = analyze(
                "expr_type_blocked_bare_call.gd",
                """
                        class_name ExprTypeBlockedBareCall
                        extends RefCounted
                        
                        func helper(value: int) -> int:
                            return value
                        
                        static func ping_static(value: int):
                            helper(value)
                        """
        );

        var pingStaticFunction = findFunction(analyzed.ast(), "ping_static");
        var blockedCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingStaticFunction.body().statements().getFirst()).expression()
        );

        var blockedCallType = analyzed.analysisData().expressionTypes().get(blockedCall);
        assertNotNull(blockedCallType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedCallType.status());
        assertNotNull(blockedCallType.publishedType());
        assertEquals("int", blockedCallType.publishedType().getTypeName());
        assertTrue(blockedCallType.detailReason().contains("not accessible"));
        assertTrue(diagnosticsByCategory(analyzed, "sema.discarded_expression").isEmpty());
    }

    @Test
    void analyzeKeepsFailedInitializerProvenanceWithoutBackfillingInferredLocal() throws Exception {
        var analyzed = analyze(
                "expr_type_failed_initializer.gd",
                """
                        class_name ExprTypeFailedInitializer
                        extends RefCounted
                        
                        func ping():
                            var broken := missing.payload
                            broken
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var brokenDeclaration = findVariable(pingFunction.body().statements(), "broken");
        var brokenUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );

        var initializerType = analyzed.analysisData().expressionTypes().get(brokenDeclaration.value());
        assertNotNull(initializerType);
        assertEquals(FrontendExpressionTypeStatus.FAILED, initializerType.status());
        assertTrue(initializerType.detailReason().contains("chain head"));
        assertSame(
                initializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        brokenUse,
                        brokenDeclaration,
                        FrontendExpressionTypeStatus.FAILED
                )
        );

        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("broken").type());

        var brokenUseType = analyzed.analysisData().expressionTypes().get(brokenUse);
        assertNotNull(brokenUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, brokenUseType.status());
        assertEquals(GdVariantType.VARIANT, brokenUseType.publishedType());

        assertEquals(
                1,
                analyzed.analysisData().diagnostics().asList().stream()
                        .filter(diagnostic -> diagnostic.category().equals("sema.member_resolution"))
                        .count()
        );
    }

    @Test
    void analyzeBackfillsInferredLocalsFromResolvedAndDynamicInitializerTypes() throws Exception {
        var analyzed = analyze(
                "expr_type_inferred_backfill.gd",
                """
                        class_name ExprTypeInferredBackfill
                        extends RefCounted
                        
                        func ping(worker):
                            var resolved := 1
                            var dynamic_value := worker.ping().length
                            resolved
                            dynamic_value
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var resolvedDeclaration = findVariable(pingFunction.body().statements(), "resolved");
        var dynamicDeclaration = findVariable(pingFunction.body().statements(), "dynamic_value");
        var resolvedUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );
        var dynamicUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3)).expression()
        );

        var resolvedInitializerType = analyzed.analysisData().expressionTypes().get(resolvedDeclaration.value());
        assertNotNull(resolvedInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, resolvedInitializerType.status());
        assertEquals("int", resolvedInitializerType.publishedType().getTypeName());

        var dynamicInitializerType = analyzed.analysisData().expressionTypes().get(dynamicDeclaration.value());
        assertNotNull(dynamicInitializerType);
        assertEquals(FrontendExpressionTypeStatus.DYNAMIC, dynamicInitializerType.status());
        assertEquals(GdVariantType.VARIANT, dynamicInitializerType.publishedType());
        assertSame(
                resolvedInitializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        resolvedUse,
                        resolvedDeclaration,
                        FrontendExpressionTypeStatus.RESOLVED
                )
        );
        assertSame(
                dynamicInitializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        dynamicUse,
                        dynamicDeclaration,
                        FrontendExpressionTypeStatus.DYNAMIC
                )
        );

        assertEquals("int", bodyScope.resolveValue("resolved").type().getTypeName());
        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("dynamic_value").type());

        var resolvedUseType = analyzed.analysisData().expressionTypes().get(resolvedUse);
        assertNotNull(resolvedUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, resolvedUseType.status());
        assertEquals("int", resolvedUseType.publishedType().getTypeName());

        var dynamicUseType = analyzed.analysisData().expressionTypes().get(dynamicUse);
        assertNotNull(dynamicUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, dynamicUseType.status());
        assertEquals(GdVariantType.VARIANT, dynamicUseType.publishedType());
    }

    @Test
    void analyzeBackfillGuardDoesNotRefreshVariantLocalResolvedValuePayload() throws Exception {
        var input = prepareInputBeforeExpressionTyping(
                "expr_type_backfill_guard_does_not_refresh_binding_resolved_value.gd",
                """
                        class_name ExprTypeBackfillGuardDoesNotRefreshBindingResolvedValue
                        extends RefCounted
                        
                        func ping():
                            var value := 1
                            value
                        """,
                false
        );
        var pingFunction = findFunction(input.unit().ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, input.analysisData().scopesByAst().get(pingFunction.body()));
        var valueDeclaration = findVariable(pingFunction.body().statements(), "value");
        var valueUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var staleResolvedValue = input.analysisData().symbolBindings().get(valueUse).resolvedValue();
        assertNotNull(staleResolvedValue);
        assertEquals(GdVariantType.VARIANT, staleResolvedValue.type());

        FrontendBodyOwnerProcedures.checkInferredLocalTypeConsistency(
                valueDeclaration,
                bodyScope,
                FrontendExpressionType.resolved(GdIntType.INT)
        );

        var guardedBinding = input.analysisData().symbolBindings().get(valueUse);
        assertAll(
                () -> assertNotNull(guardedBinding),
                () -> assertNotNull(guardedBinding.resolvedValue()),
                () -> assertSame(valueDeclaration, guardedBinding.resolvedValue().declaration()),
                () -> assertSame(staleResolvedValue, guardedBinding.resolvedValue()),
                () -> assertEquals(GdVariantType.VARIANT, guardedBinding.resolvedValue().type()),
                () -> assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("value").type())
        );
    }

    @Test
    void analyzeLeavesPreStabilizedInferredLocalSlotTypesUntouched() throws Exception {
        var analyzed = analyze(
                "expr_type_pre_stabilized_backfill.gd",
                """
                        class_name ExprTypePreStabilizedBackfill
                        extends RefCounted
                        
                        class Point:
                            var marker: int = -1
                        
                        func make_point() -> Point:
                            return Point.new()
                        
                        func ping():
                            var point := make_point()
                            point
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var pointDeclaration = findVariable(pingFunction.body().statements(), "point");
        var pointUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );

        var pointSlot = bodyScope.resolveValue("point");
        assertNotNull(pointSlot);
        assertTrue(pointSlot.type().getTypeName().endsWith("Point"));
        var initializerType = analyzed.analysisData().expressionTypes().get(pointDeclaration.value());
        assertNotNull(initializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, initializerType.status());
        assertEquals(pointSlot.type().getTypeName(), initializerType.publishedType().getTypeName());
        var pointUseType = analyzed.analysisData().expressionTypes().get(pointUse);
        assertNotNull(pointUseType);
        assertEquals(pointSlot.type().getTypeName(), pointUseType.publishedType().getTypeName());
    }

    @Test
    void analyzeRejectsConflictingBackfillForPreStabilizedInferredLocalSlot() throws Exception {
        var input = prepareInputBeforeExpressionTyping(
                "expr_type_conflicting_pre_stabilized_backfill.gd",
                """
                        class_name ExprTypeConflictingPreStabilizedBackfill
                        extends RefCounted
                        
                        func ping():
                            var value := 1
                            value
                        """
        );
        var pingFunction = findFunction(input.unit().ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, input.analysisData().scopesByAst().get(pingFunction.body()));
        var valueDeclaration = findVariable(pingFunction.body().statements(), "value");
        bodyScope.resetLocalType("value", valueDeclaration, GdVoidType.VOID);

        var failure = assertThrows(
                IllegalStateException.class,
                () -> FrontendBodyOwnerProcedures.checkInferredLocalTypeConsistency(
                        valueDeclaration,
                        bodyScope,
                        FrontendExpressionType.resolved(GdIntType.INT)
                )
        );

        assertTrue(failure.getMessage().contains("Inferred local slot type changed after stabilization"));
        assertTrue(failure.getMessage().contains("value"));
    }

    @Test
    void analyzeFailsFastWhenResolvedCompilerOnlyExpressionFactWouldBePublished() throws Exception {
        var input = prepareInputBeforeExpressionTyping(
                "expr_type_compiler_only_expression_fact.gd",
                """
                        class_name ExprTypeCompilerOnlyExpressionFact
                        extends RefCounted
                        
                        func ping():
                            var value := 1
                            value
                        """,
                false
        );
        var pingFunction = findFunction(input.unit().ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, input.analysisData().scopesByAst().get(pingFunction.body()));
        var valueDeclaration = findVariable(pingFunction.body().statements(), "value");

        var failure = assertThrows(
                IllegalStateException.class,
                () -> FrontendBodyOwnerProcedures.checkInferredLocalTypeConsistency(
                        valueDeclaration,
                        bodyScope,
                        FrontendExpressionType.resolved(GdccForRangeIterType.FOR_RANGE_ITER)
                )
        );

        assertTrue(failure.getMessage().contains("compiler-only type leaked into frontend local consistency guard"));
    }

    @Test
    void analyzeLeavesInferredLocalsAsVariantWhenInitializerCannotPublishStableType() throws Exception {
        var analyzed = analyze(
                "expr_type_inferred_no_backfill.gd",
                """
                        class_name ExprTypeInferredNoBackfill
                        extends RefCounted
                        
                        class Worker:
                            pass
                        
                        var payload: int = 1
                        
                        static func ping():
                            var deferred_value := func(offset: int):
                                return offset
                            var unsupported_value := Worker.VALUE
                            var blocked_value := self.payload
                            deferred_value
                            unsupported_value
                            blocked_value
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var deferredDeclaration = findVariable(pingFunction.body().statements(), "deferred_value");
        var unsupportedDeclaration = findVariable(pingFunction.body().statements(), "unsupported_value");
        var blockedDeclaration = findVariable(pingFunction.body().statements(), "blocked_value");
        var unsupportedHead = findNode(
                Objects.requireNonNull(unsupportedDeclaration.value()),
                IdentifierExpression.class,
                identifier -> identifier.name().equals("Worker")
        );
        var deferredUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(3)).expression()
        );
        var unsupportedUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(4)).expression()
        );
        var blockedUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(5)).expression()
        );

        var deferredInitializerType = analyzed.analysisData().expressionTypes().get(deferredDeclaration.value());
        assertNotNull(deferredInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, deferredInitializerType.status());
        assertEquals("Callable", deferredInitializerType.publishedType().getTypeName());

        var unsupportedInitializerType = analyzed.analysisData().expressionTypes().get(unsupportedDeclaration.value());
        assertNotNull(unsupportedInitializerType);
        assertEquals(FrontendExpressionTypeStatus.UNSUPPORTED, unsupportedInitializerType.status());
        assertNull(analyzed.analysisData().expressionTypes().get(unsupportedHead));

        var blockedInitializerType = analyzed.analysisData().expressionTypes().get(blockedDeclaration.value());
        assertNotNull(blockedInitializerType);
        assertEquals(FrontendExpressionTypeStatus.BLOCKED, blockedInitializerType.status());
        assertEquals("int", blockedInitializerType.publishedType().getTypeName());
        assertSame(
                deferredInitializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        deferredUse,
                        deferredDeclaration,
                        FrontendExpressionTypeStatus.RESOLVED
                )
        );
        assertSame(
                unsupportedInitializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        unsupportedUse,
                        unsupportedDeclaration,
                        FrontendExpressionTypeStatus.UNSUPPORTED
                )
        );
        assertSame(
                blockedInitializerType,
                assertInitializerProvenanceReachableFromLocalUse(
                        analyzed,
                        blockedUse,
                        blockedDeclaration,
                        FrontendExpressionTypeStatus.BLOCKED
                )
        );

        // Silent local stabilization never resolves lambda initializers, so the
        // `:=` slot keeps its inventory Variant even though the lambda itself resolved to
        // `Callable`; refinement may only come from a non-silent write-back, which phase D
        // deliberately does not add.
        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("deferred_value").type());
        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("unsupported_value").type());
        assertEquals(GdVariantType.VARIANT, bodyScope.resolveValue("blocked_value").type());

        var deferredUseType = analyzed.analysisData().expressionTypes().get(deferredUse);
        assertNotNull(deferredUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, deferredUseType.status());
        assertEquals(GdVariantType.VARIANT, deferredUseType.publishedType());

        var unsupportedUseType = analyzed.analysisData().expressionTypes().get(unsupportedUse);
        assertNotNull(unsupportedUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, unsupportedUseType.status());
        assertEquals(GdVariantType.VARIANT, unsupportedUseType.publishedType());

        var blockedUseType = analyzed.analysisData().expressionTypes().get(blockedUse);
        assertNotNull(blockedUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, blockedUseType.status());
        assertEquals(GdVariantType.VARIANT, blockedUseType.publishedType());
    }

    @Test
    void analyzeDoesNotRetypeEarlierLocalWhenDuplicateInferredDeclarationWasRejected() throws Exception {
        var analyzed = analyze(
                "expr_type_duplicate_inferred_local.gd",
                """
                        class_name ExprTypeDuplicateInferredLocal
                        extends RefCounted
                        
                        func ping():
                            var value := 1
                            var value := "oops"
                            value
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var firstDeclaration = assertInstanceOf(VariableDeclaration.class, pingFunction.body().statements().getFirst());
        var duplicateDeclaration = assertInstanceOf(VariableDeclaration.class, pingFunction.body().statements().get(1));
        var valueUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );

        var firstInitializerType = analyzed.analysisData().expressionTypes().get(firstDeclaration.value());
        assertNotNull(firstInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, firstInitializerType.status());
        assertEquals("int", firstInitializerType.publishedType().getTypeName());

        var duplicateInitializerType = analyzed.analysisData().expressionTypes().get(duplicateDeclaration.value());
        assertNotNull(duplicateInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, duplicateInitializerType.status());
        assertEquals("String", duplicateInitializerType.publishedType().getTypeName());

        assertEquals("int", bodyScope.resolveValue("value").type().getTypeName());

        var valueUseType = analyzed.analysisData().expressionTypes().get(valueUse);
        assertNotNull(valueUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, valueUseType.status());
        assertEquals("int", valueUseType.publishedType().getTypeName());

        assertTrue(
                analyzed.analysisData().diagnostics().asList().stream()
                        .anyMatch(diagnostic -> diagnostic.category().equals("sema.variable_binding")
                                && diagnostic.message().contains("Duplicate local variable 'value'"))
        );
    }

    @Test
    void analyzeKeepsOuterLocalTypeWhenConflictingInnerInferredDeclarationWasRejected() throws Exception {
        var analyzed = analyze(
                "expr_type_conflicting_inferred_local.gd",
                """
                        class_name ExprTypeConflictingInferredLocal
                        extends RefCounted
                        
                        func ping():
                            var value := 1
                            if value > 0:
                                var value := 2
                            value
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var bodyScope = assertInstanceOf(BlockScope.class, analyzed.analysisData().scopesByAst().get(pingFunction.body()));
        var outerDeclaration = assertInstanceOf(VariableDeclaration.class, pingFunction.body().statements().getFirst());
        var valueUse = assertInstanceOf(
                IdentifierExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(2)).expression()
        );

        var outerInitializerType = analyzed.analysisData().expressionTypes().get(outerDeclaration.value());
        assertNotNull(outerInitializerType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, outerInitializerType.status());
        assertEquals("int", outerInitializerType.publishedType().getTypeName());

        assertEquals("int", bodyScope.resolveValue("value").type().getTypeName());

        var valueUseType = analyzed.analysisData().expressionTypes().get(valueUse);
        assertNotNull(valueUseType);
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, valueUseType.status());
        assertEquals("int", valueUseType.publishedType().getTypeName());

        assertTrue(
                analyzed.analysisData().diagnostics().asList().stream()
                        .anyMatch(diagnostic -> diagnostic.category().equals("sema.variable_binding")
                                && diagnostic.message().contains("shadows outer local 'value'"))
        );
    }

    @Test
    void analyzePublishesContextualTypedArrayLiteralFromLocalInitializer() throws Exception {
        var analyzed = analyze(
                "expr_type_contextual_array_local.gd",
                """
                        class_name ExprTypeContextualArrayLocal
                        extends RefCounted
                        
                        func ping():
                            var values: Array[int] = [1, 2]
                            var floats: Array[float] = [1, 2]
                            var generic := [1, 2]
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var valuesInit = findVariable(pingFunction.body().statements(), "values").value();
        var floatsInit = findVariable(pingFunction.body().statements(), "floats").value();
        var genericInit = findVariable(pingFunction.body().statements(), "generic").value();

        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(valuesInit).publishedType().getTypeName());
        assertEquals("Array[float]", analyzed.analysisData().expressionTypes().get(floatsInit).publishedType().getTypeName());
        assertEquals("Array", analyzed.analysisData().expressionTypes().get(genericInit).publishedType().getTypeName());

        var valuesPlan = analyzed.analysisData().containerLiteralPlans().get(valuesInit);
        var floatsPlan = analyzed.analysisData().containerLiteralPlans().get(floatsInit);
        assertNotNull(valuesPlan);
        assertNotNull(floatsPlan);
        assertEquals(
                gd.script.gdcc.frontend.sema.analyzer.support.FrontendVariantBoundaryCompatibility.Decision.ALLOW_DIRECT,
                valuesPlan.operands().getFirst().decision()
        );
        assertEquals(
                gd.script.gdcc.frontend.sema.analyzer.support.FrontendVariantBoundaryCompatibility.Decision.ALLOW_WITH_INTRINSIC_CAST,
                floatsPlan.operands().getFirst().decision()
        );
    }

    @Test
    void analyzePublishesContextualTypedArrayLiteralFromReturnAndAssignment() throws Exception {
        var analyzed = analyze(
                "expr_type_contextual_array_return_assign.gd",
                """
                        class_name ExprTypeContextualArrayReturnAssign
                        extends RefCounted
                        
                        func make() -> Array[int]:
                            return [1, 2]
                        
                        func ping():
                            var values: Array[float]
                            values = [1, 2]
                        """
        );

        var makeFunction = findFunction(analyzed.ast(), "make");
        var returnStmt = assertInstanceOf(
                ReturnStatement.class,
                makeFunction.body().statements().getFirst()
        );
        var returnPlan = analyzed.analysisData().containerLiteralPlans().get(returnStmt.value());
        assertNotNull(returnPlan);
        assertEquals("Array[int]", returnPlan.resultType().getTypeName());

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var assignment = assertInstanceOf(
                AssignmentExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        var assignPlan = analyzed.analysisData().containerLiteralPlans().get(assignment.right());
        assertNotNull(assignPlan);
        assertEquals("Array[float]", assignPlan.resultType().getTypeName());
        assertEquals(
                gd.script.gdcc.frontend.sema.analyzer.support.FrontendVariantBoundaryCompatibility.Decision.ALLOW_WITH_INTRINSIC_CAST,
                assignPlan.operands().getFirst().decision()
        );
    }

    @Test
    void analyzePublishesContextualTypedArrayLiteralFromCastTarget() throws Exception {
        var analyzed = analyze(
                "expr_type_contextual_array_cast.gd",
                """
                        class_name ExprTypeContextualArrayCast
                        extends RefCounted
                        
                        func ping():
                            var values := [1, 2] as Array[int]
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var cast = assertInstanceOf(
                CastExpression.class,
                findVariable(pingFunction.body().statements(), "values").value()
        );
        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(cast).publishedType().getTypeName());
        var plan = analyzed.analysisData().containerLiteralPlans().get(cast.value());
        assertNotNull(plan);
        assertEquals("Array[int]", plan.resultType().getTypeName());
    }

    @Test
    void analyzePublishesContextualTypedArrayLiteralFromExactCallArgument() throws Exception {
        var analyzed = analyze(
                "expr_type_contextual_array_call_arg.gd",
                """
                        class_name ExprTypeContextualArrayCallArg
                        extends RefCounted
                        
                        func take(values: Array[int]) -> void:
                            pass
                        
                        func ping():
                            take([1, 2])
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var call = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var literal = call.arguments().getFirst();
        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(literal).publishedType().getTypeName());
        var plan = analyzed.analysisData().containerLiteralPlans().get(literal);
        assertNotNull(plan);
        assertEquals("Array[int]", plan.resultType().getTypeName());
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(call);
        assertNotNull(resolvedCall);
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
    }

    @Test
    void analyzeSelectsBareOverloadByContainerLiteralElementBoundary() throws Exception {
        var analyzed = analyze(
                "expr_type_container_literal_overload.gd",
                """
                        class_name ExprTypeContainerLiteralOverload
                        extends RefCounted
                        
                        func take(values: Array[int]) -> int:
                            return 1
                        
                        func take(values: Array[String]) -> int:
                            return 2
                        
                        func ping():
                            take([1])
                            take(["x"])
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var firstCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var secondCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );

        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(firstCall.arguments().getFirst())
                .publishedType().getTypeName());
        assertEquals("Array[String]", analyzed.analysisData().expressionTypes().get(secondCall.arguments().getFirst())
                .publishedType().getTypeName());
        assertEquals("Array[int]", analyzed.analysisData().resolvedCalls().get(firstCall).argumentTypes().getFirst()
                .getTypeName());
        assertEquals("Array[String]", analyzed.analysisData().resolvedCalls().get(secondCall).argumentTypes().getFirst()
                .getTypeName());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(firstCall).status());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(secondCall).status());
    }

    @Test
    void analyzeKeepsVarargBareCallApplicableWithExtraArguments() throws Exception {
        var analyzed = analyze(
                "expr_type_vararg_print_still_works.gd",
                """
                        class_name ExprTypeVarargPrintStillWorks
                        extends RefCounted
                        
                        func ping():
                            print(1, 2)
                            print([1], 2)
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var firstCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst()).expression()
        );
        var secondCall = assertInstanceOf(
                CallExpression.class,
                assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1)).expression()
        );
        assertEquals(FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(firstCall).status());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED,
                analyzed.analysisData().expressionTypes().get(secondCall).status());
        // print(...) has no fixed parameters, so the literal gets no typed context and stays generic Array.
        assertEquals("Array", analyzed.analysisData().expressionTypes().get(secondCall.arguments().getFirst())
                .publishedType().getTypeName());
    }

    @Test
    void analyzePublishesThreeWayConsistentContextualLiteralForChainCallArgument() throws Exception {
        var analyzed = analyze(
                "expr_type_chain_container_literal_three_way.gd",
                """
                        class_name ExprTypeChainContainerLiteralThreeWay
                        extends RefCounted
                        
                        func take(values: Array[int]) -> void:
                            pass
                        
                        func ping():
                            self.take([1, 2])
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var callStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var literal = callStep.arguments().getFirst();

        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(literal).publishedType().getTypeName());
        var plan = analyzed.analysisData().containerLiteralPlans().get(literal);
        assertNotNull(plan);
        assertEquals("Array[int]", plan.resultType().getTypeName());
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(callStep);
        assertNotNull(resolvedCall);
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
        assertEquals(FrontendExpressionTypeStatus.RESOLVED, analyzed.analysisData().expressionTypes().get(statement.expression()).status());
    }

    @Test
    void analyzeSelectsChainOverloadAndKeepsThreeWayConsistency() throws Exception {
        var analyzed = analyze(
                "expr_type_chain_container_literal_overload.gd",
                """
                        class_name ExprTypeChainContainerLiteralOverload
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

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var firstStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var secondStatement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().get(1));
        var firstStep = findNode(firstStatement, AttributeCallStep.class, step -> step.name().equals("take"));
        var secondStep = findNode(secondStatement, AttributeCallStep.class, step -> step.name().equals("take"));

        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(firstStep.arguments().getFirst())
                .publishedType().getTypeName());
        assertEquals("Array[String]", analyzed.analysisData().expressionTypes().get(secondStep.arguments().getFirst())
                .publishedType().getTypeName());
        assertEquals("Array[int]", analyzed.analysisData().resolvedCalls().get(firstStep).argumentTypes().getFirst()
                .getTypeName());
        assertEquals("Array[String]", analyzed.analysisData().resolvedCalls().get(secondStep).argumentTypes().getFirst()
                .getTypeName());
        assertEquals("Array[int]", analyzed.analysisData().containerLiteralPlans().get(firstStep.arguments().getFirst())
                .resultType().getTypeName());
        assertEquals("Array[String]", analyzed.analysisData().containerLiteralPlans().get(secondStep.arguments().getFirst())
                .resultType().getTypeName());
    }

    @Test
    void analyzeKeepsIncompatibleChainContainerLiteralCallFailedWithoutDeclarationOrderPick() throws Exception {
        var analyzed = analyze(
                "expr_type_chain_container_literal_reject.gd",
                """
                        class_name ExprTypeChainContainerLiteralReject
                        extends RefCounted
                        
                        func take(values: Array[String]) -> int:
                            return 1
                        
                        func ping():
                            self.take([1])
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var takeStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(takeStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.FAILED, resolvedCall.status());
        // CHAIN_BINDING does not finalize the literal plan; generic snapshot stays until no exact boundary.
        assertEquals("Array", resolvedCall.argumentTypes().getFirst().getTypeName());
    }

    @Test
    void analyzePublishesThreeWayConsistentEmptyArrayLiteralForChainCallArgument() throws Exception {
        var analyzed = analyze(
                "expr_type_chain_empty_container_literal.gd",
                """
                        class_name ExprTypeChainEmptyContainerLiteral
                        extends RefCounted
                        
                        func take(values: Array[int]) -> void:
                            pass
                        
                        func ping():
                            self.take([])
                        """
        );

        var pingFunction = findFunction(analyzed.ast(), "ping");
        var statement = assertInstanceOf(ExpressionStatement.class, pingFunction.body().statements().getFirst());
        var callStep = findNode(statement, AttributeCallStep.class, step -> step.name().equals("take"));
        var literal = callStep.arguments().getFirst();

        assertEquals("Array[int]", analyzed.analysisData().expressionTypes().get(literal).publishedType().getTypeName());
        var plan = analyzed.analysisData().containerLiteralPlans().get(literal);
        assertNotNull(plan);
        assertEquals("Array[int]", plan.resultType().getTypeName());
        var resolvedCall = analyzed.analysisData().resolvedCalls().get(callStep);
        assertNotNull(resolvedCall);
        assertEquals(FrontendCallResolutionStatus.RESOLVED, resolvedCall.status());
        assertEquals("Array[int]", resolvedCall.argumentTypes().getFirst().getTypeName());
    }

    private static @NotNull AnalyzedScript analyzeIntegerFixture(
            @NotNull String fileName,
            @NotNull String source,
            boolean compileMode
    ) throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", fileName), source, diagnostics);
        assertTrue(diagnostics.isEmpty(), diagnostics.snapshot().asList()::toString);
        var module = new FrontendModule("test_module", List.of(unit));
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var analyzer = new FrontendSemanticAnalyzer();
        var data = compileMode
                ? analyzer.analyzeForCompile(module, registry, diagnostics)
                : analyzer.analyze(module, registry, diagnostics);
        return new AnalyzedScript(unit.ast(), data);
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
        var analysisData = analyzeWithFrontendPipeline(unit, registry, diagnostics, topLevelCanonicalNameMap);
        return new AnalyzedScript(unit.ast(), analysisData);
    }

    private static @NotNull FrontendAnalysisData analyzeWithFrontendPipeline(
            @NotNull FrontendSourceUnit unit,
            @NotNull ClassRegistry classRegistry,
            @NotNull DiagnosticManager diagnostics,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        return new FrontendSemanticAnalyzer().analyze(
                new FrontendModule("test_module", List.of(unit), topLevelCanonicalNameMap),
                classRegistry,
                diagnostics
        );
    }

    @SuppressWarnings("SameParameterValue")
    private static @NotNull PreparedExpressionInput prepareInputBeforeExpressionTyping(
            @NotNull String fileName,
            @NotNull String source
    ) throws Exception {
        return prepareInputBeforeExpressionTyping(fileName, source, true);
    }

    private static @NotNull PreparedExpressionInput prepareInputBeforeExpressionTyping(
            @NotNull String fileName,
            @NotNull String source,
            boolean runLocalTypeStabilization
    ) throws Exception {
        var diagnostics = new DiagnosticManager();
        var parserService = new GdScriptParserService();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, diagnostics);
        var classRegistry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var analysisData = FrontendAnalysisData.bootstrap();
        var moduleSkeleton = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                classRegistry,
                diagnostics,
                analysisData
        );
        analysisData.updateModuleSkeleton(moduleSkeleton);
        analysisData.updateDiagnostics(diagnostics.snapshot());
        new FrontendScopeAnalyzer().analyze(classRegistry, analysisData, diagnostics);
        analysisData.updateDiagnostics(diagnostics.snapshot());
        new FrontendVariableAnalyzer().analyze(analysisData, diagnostics);
        analysisData.updateDiagnostics(diagnostics.snapshot());
        var initialOwners = runLocalTypeStabilization
                ? Set.of(
                FrontendSemanticStage.TOP_BINDING,
                FrontendSemanticStage.LOCAL_TYPE_STABILIZATION,
                FrontendSemanticStage.CHAIN_BINDING
        )
                : Set.of(FrontendSemanticStage.TOP_BINDING, FrontendSemanticStage.CHAIN_BINDING);
        FrontendSuiteResolverStageTestSupport.resolveOwners(
                classRegistry,
                analysisData,
                diagnostics,
                initialOwners
        );
        return new PreparedExpressionInput(unit, classRegistry, analysisData, diagnostics);
    }

    private static @NotNull ClassRegistry registryWithKeyedStringBuiltin() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var patchedBuiltins = api.builtinClasses().stream()
                .map(FrontendBodyOwnerProceduresExprTypeTest::withKeyedStringBuiltin)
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

    private static @NotNull ClassRegistry registryWithReadonlyEngineBase() throws Exception {
        var api = ExtensionApiLoader.loadDefault();
        var classes = new ArrayList<>(api.classes());
        classes.add(new ExtensionGdClass(
                "ReadonlyBase",
                false,
                true,
                "RefCounted",
                "core",
                List.of(),
                List.of(),
                List.of(),
                List.of(new ExtensionGdClass.PropertyInfo("locked", "int", true, false, "0", "get_locked", "set_locked", null)),
                List.of()
        ));
        return new ClassRegistry(new ExtensionAPI(
                api.header(),
                api.builtinClassSizes(),
                api.builtinClassMemberOffsets(),
                api.globalEnums(),
                api.utilityFunctions(),
                api.builtinClasses(),
                List.copyOf(classes),
                api.singletons(),
                api.nativeStructures()
        ));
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

    private static @NotNull VariableDeclaration findVariable(@NotNull List<?> statements, @NotNull String name) {
        return statements.stream()
                .filter(VariableDeclaration.class::isInstance)
                .map(VariableDeclaration.class::cast)
                .filter(variable -> variable.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Variable not found: " + name));
    }

    private static @NotNull FrontendExpressionType assertInitializerProvenanceReachableFromLocalUse(
            @NotNull AnalyzedScript analyzed,
            @NotNull IdentifierExpression localUse,
            @NotNull VariableDeclaration expectedDeclaration,
            @NotNull FrontendExpressionTypeStatus expectedInitializerStatus
    ) {
        var localBinding = analyzed.analysisData().symbolBindings().get(localUse);
        assertNotNull(localBinding);
        assertEquals(FrontendBindingKind.LOCAL_VAR, localBinding.kind());
        var declarationSite = assertInstanceOf(VariableDeclaration.class, localBinding.declarationSite());
        assertSame(expectedDeclaration, declarationSite);
        var initializer = declarationSite.value();
        assertNotNull(initializer);
        var initializerType = analyzed.analysisData().expressionTypes().get(initializer);
        assertNotNull(initializerType);
        assertEquals(expectedInitializerStatus, initializerType.status());
        return initializerType;
    }

    private static @NotNull List<FrontendDiagnostic> diagnosticsByCategory(
            @NotNull AnalyzedScript analyzed,
            @NotNull String category
    ) {
        return analyzed.analysisData().diagnostics().asList().stream()
                .filter(diagnostic -> diagnostic.category().equals(category))
                .toList();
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

    private record AnalyzedScript(
            @NotNull Node ast,
            @NotNull FrontendAnalysisData analysisData
    ) {
    }

    private record PreparedExpressionInput(
            @NotNull FrontendSourceUnit unit,
            @NotNull ClassRegistry classRegistry,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnosticManager
    ) {
    }
}
