package gd.script.gdcc.frontend.lowering.cfg;

import gd.script.gdcc.frontend.constant.Evaluation;
import gd.script.gdcc.frontend.constant.GdConstantValue;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.ConstantValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.GetVariantTypeItem;
import gd.script.gdcc.frontend.lowering.cfg.item.IntConstantItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchBindItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchContainerMaterializeItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchElementFetchItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchEqualItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchHasKeyItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MatchLengthCheckItem;
import gd.script.gdcc.frontend.lowering.cfg.item.SequenceItem;
import gd.script.gdcc.frontend.lowering.cfg.item.ValueOpItem;
import gd.script.gdcc.frontend.lowering.cfg.region.FrontendMatchRegion;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.sema.FrontendMatchPatternRoute;
import gd.script.gdcc.frontend.sema.analyzer.FrontendSemanticAnalyzer;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdVariantType;
import dev.superice.gdparser.frontend.ast.ArrayExpression;
import dev.superice.gdparser.frontend.ast.BinaryExpression;
import dev.superice.gdparser.frontend.ast.DictEntry;
import dev.superice.gdparser.frontend.ast.DictionaryExpression;
import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.MatchStatement;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.PatternBindingExpression;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Focused tests for `match` frontend CFG construction: the first four routes plus ARRAY /
/// DICTIONARY destructuring chains (typeof gate, materialize, length gate, fetch + recursion).
class FrontendCfgGraphBuilderMatchTest {
    @Test
    void buildsLiteralAndWildcardRegionWithSharedSubject() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_literal_wildcard.gd",
                """
                        class_name CfgMatchLiteralWildcard
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                1:
                                    return 10
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));

        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                () -> assertEquals(region.headerEntryId(), region.entryId()),
                () -> assertEquals(2, region.sections().size()),
                () -> assertNotEquals(region.sections().getFirst().testEntryId(), region.sections().getLast().testEntryId()),
                () -> assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(region.headerEntryId())),
                () -> assertInstanceOf(FrontendCfgGraph.StopNode.class, graph.requireNode(region.mergeId()))
        );
        var merge = (FrontendCfgGraph.StopNode) graph.requireNode(region.mergeId());
        assertEquals(FrontendCfgGraph.StopKind.TERMINAL_MERGE, merge.kind());
    }

    @Test
    void publishesTopLevelBindSlotAndBodyHeadItem() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_bind.gd",
                """
                        class_name CfgMatchBind
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                var bound:
                                    return bound
                        """
        );

        var matchStatement = findMatch(analyzed);
        var bind = findBind(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var slot = Objects.requireNonNull(build.matchBindSlots().get(bind));
        var bodySequence = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                build.graph().requireNode(region.sections().getFirst().bodyEntryId())
        );
        var bindItem = firstMatchBind(bodySequence.items());

        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                () -> assertSame(bind, slot.declaration()),
                () -> assertEquals("bound", slot.bindSlotId()),
                () -> assertEquals(GdIntType.INT.getTypeName(), slot.exposedType().getTypeName()),
                () -> assertSame(bind, bindItem.declaration()),
                () -> assertEquals("bound", bindItem.bindSlotId())
        );
    }

    @Test
    void foldsIncompatibleLiteralWithoutEvaluatingPatternOperand() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_fold_false.gd",
                """
                        class_name CfgMatchFoldFalse
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                "a":
                                    return 1
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var firstTest = region.sections().getFirst().testEntryId();
        var firstBody = region.sections().getFirst().bodyEntryId();
        // Incompatible constant literal folds to the next miss; the body is still published.
        assertEquals(region.sections().getLast().testEntryId(), firstTest);
        assertNotEquals(firstBody, firstTest);
        assertEquals(0, countItems(build.graph(), MatchEqualItem.class));
    }

    @Test
    void evaluatesRuntimeExpressionEvenWhenTypesAreIncompatible() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_runtime_side_effect.gd",
                """
                        class_name CfgMatchRuntimeSideEffect
                        extends RefCounted
                        
                        func side() -> String:
                            return "x"
                        
                        func ping(value: int) -> int:
                            match value:
                                side():
                                    return 1
                                _:
                                    return 0
                        """
        );

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        assertFalse(analyzed.diagnostics().hasErrors(), analyzed.diagnostics().snapshot().asList()::toString);
        assertTrue(countItems(build.graph(), CallItem.class) >= 1);
        assertTrue(countItems(build.graph(), gd.script.gdcc.frontend.lowering.cfg.item.BoolConstantItem.class) >= 1);
        var headerItems = sequenceItems(build.graph(), regionHeader(build, findMatch(analyzed)));
        assertEquals(0, headerItems.stream().filter(CallItem.class::isInstance).count());
    }

    @Test
    void evaluatesSecondOrPatternOnlyOnFirstMiss() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_or_runtime.gd",
                """
                        class_name CfgMatchOrRuntime
                        extends RefCounted
                        
                        func side() -> int:
                            return 7
                        
                        func ping(value: int) -> int:
                            match value:
                                1, side():
                                    return 1
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var graph = build.graph();
        var firstSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(region.sections().getFirst().testEntryId()));
        var firstBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(firstSequence.nextId()));
        assertEquals(0, firstSequence.items().stream().filter(CallItem.class::isInstance).count());
        assertEquals(0, sequenceItems(graph, region.headerEntryId()).stream().filter(CallItem.class::isInstance).count());
        assertTrue(reachableContains(graph, firstBranch.falseTargetId(), CallItem.class));
        assertFalse(reachableContains(graph, firstBranch.trueTargetId(), CallItem.class));
    }

    @Test
    void splitsStringFamilyTypeGateWithoutBinaryOr() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_string_name.gd",
                """
                        class_name CfgMatchStringName
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                "hello":
                                    return 1
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var graph = build.graph();
        assertTrue(countItems(graph, GetVariantTypeItem.class) >= 1);
        assertTrue(countItems(graph, IntConstantItem.class) >= 2);
        var firstSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(region.sections().getFirst().testEntryId()));
        var firstBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(firstSequence.nextId()));
        assertNotEquals(region.sections().getFirst().bodyEntryId(), firstBranch.falseTargetId());
        assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(firstBranch.falseTargetId()));
    }

    @Test
    void chainsMultiPatternOrLazily() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_or.gd",
                """
                        class_name CfgMatchOr
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                1, 2:
                                    return 1
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var firstTest = region.sections().getFirst().testEntryId();
        var firstSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, build.graph().requireNode(firstTest));
        var firstBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, build.graph().requireNode(firstSequence.nextId()));
        assertEquals(region.sections().getFirst().bodyEntryId(), firstBranch.trueTargetId());
        assertNotEquals(region.sections().getLast().testEntryId(), firstBranch.falseTargetId());
    }

    @Test
    void keepsCatchAllWithGuardOnTheMissChain() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_guard.gd",
                """
                        class_name CfgMatchGuard
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                var bound when bound > 0:
                                    return bound
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var bindSequence = assertInstanceOf(
                FrontendCfgGraph.SequenceNode.class,
                build.graph().requireNode(region.sections().getFirst().bodyEntryId())
        );
        assertInstanceOf(MatchBindItem.class, bindSequence.items().getFirst());
        var next = build.graph().requireNode(bindSequence.nextId());
        if (next instanceof FrontendCfgGraph.SequenceNode condition) {
            next = build.graph().requireNode(condition.nextId());
        }
        var guard = assertInstanceOf(FrontendCfgGraph.BranchNode.class, next);
        assertEquals(region.sections().getLast().testEntryId(), guard.falseTargetId());
        assertNotEquals(guard.trueTargetId(), guard.falseTargetId());
    }

    @Test
    void buildsArrayDestructureWithTypeLengthAndElementGates() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_array.gd",
                """
                        class_name CfgMatchArray
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                [1, var x]:
                                    return x
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var nestedBind = findNestedArrayBind(analyzed);
        var slot = Objects.requireNonNull(build.matchBindSlots().get(nestedBind));
        var bindItem = findMatchBindItem(graph, nestedBind);
        var fetchResultIds = collectMatchElementFetchResultIds(graph);

        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                () -> assertEquals(1, countItems(graph, MatchContainerMaterializeItem.class)),
                () -> assertEquals(1, countItems(graph, MatchLengthCheckItem.class)),
                () -> assertEquals(2, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(2, countItems(graph, GetVariantTypeItem.class)),
                () -> assertEquals("x", slot.bindSlotId()),
                () -> assertEquals(
                        gd.script.gdcc.type.GdVariantType.VARIANT.getTypeName(),
                        slot.exposedType().getTypeName()
                ),
                // The nested bind commits the fetched element temp, not the whole subject.
                () -> assertTrue(fetchResultIds.contains(bindItem.subjectValueId())),
                () -> assertNotEquals(region.sections().getFirst().testEntryId(), region.sections().getLast().testEntryId())
        );
        var lengthCheck = findItem(graph, MatchLengthCheckItem.class);
        assertAll(
                () -> assertEquals(2, lengthCheck.expectedCount()),
                () -> assertFalse(lengthCheck.openEnded())
        );
        // The shared subject type temp is produced once in the header; the section test entry is
        // the typeof gate comparing it against the ARRAY ordinal.
        var headerItems = sequenceItems(graph, region.headerEntryId());
        var testEntryItems = sequenceItems(graph, region.sections().getFirst().testEntryId());
        assertAll(
                () -> assertEquals(1, headerItems.stream().filter(GetVariantTypeItem.class::isInstance).count()),
                () -> assertEquals(1, testEntryItems.stream().filter(IntConstantItem.class::isInstance).count()),
                () -> assertEquals(1, testEntryItems.stream().filter(MatchEqualItem.class::isInstance).count()),
                () -> assertEquals(0, testEntryItems.stream().filter(GetVariantTypeItem.class::isInstance).count())
        );
    }

    @Test
    void openEndedArrayPatternUsesLowerBoundLengthGate() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_array_rest.gd",
                """
                        class_name CfgMatchArrayRest
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                [1, ..]:
                                    return 1
                                _:
                                    return 0
                        """
        );

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var lengthCheck = findItem(build.graph(), MatchLengthCheckItem.class);
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                // The trailing `..` is not counted: one real element, lower-bound comparison.
                () -> assertEquals(1, lengthCheck.expectedCount()),
                () -> assertTrue(lengthCheck.openEnded())
        );
    }

    @Test
    void foldsArrayPatternWithIncompatibleStaticSubjectWithoutCommittingNestedBindItem() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_array_fold.gd",
                """
                        class_name CfgMatchArrayFold
                        extends RefCounted
                        
                        func ping(value: int) -> int:
                            match value:
                                [1, var x]:
                                    return x
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        // An int subject can never be an Array: the pattern folds to the miss edge, so no
        // destructure items are emitted and the nested bind commits no item. Its slot is still
        // published up front (Godot creates bind locals before pattern compilation) so the
        // still-built but unreachable body can read it.
        var nestedBind = findNestedArrayBind(analyzed);
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                () -> assertEquals(
                        region.sections().getLast().testEntryId(),
                        region.sections().getFirst().testEntryId()
                ),
                () -> assertEquals(0, countItems(graph, MatchContainerMaterializeItem.class)),
                () -> assertEquals(0, countItems(graph, MatchLengthCheckItem.class)),
                () -> assertEquals(0, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(0, countItems(graph, MatchBindItem.class)),
                () -> assertNotNull(build.matchBindSlots().get(nestedBind)),
                () -> assertTrue(build.foldedMatchBindDeclarations().contains(nestedBind))
        );
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void buildsClosedDictionaryPatternWithKeyOnlyGateBeforeBind(boolean seedFacts) throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_key_only_and_bind.gd",
                """
                        class_name CfgMatchKeyOnlyAndBind
                        extends RefCounted
                        
                        func ping(value: Dictionary) -> int:
                            match value:
                                {"a", "b": var y}:
                                    return 1
                                _:
                                    return 0
                        """
        );
        var match = findMatch(analyzed);
        var pattern = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var keyOnly = pattern.entries().getFirst();
        var binding = pattern.entries().getLast();
        assertNull(keyOnly.value());
        var firstValue = new GdConstantValue.StringValue(seedFacts ? "published-first" : "a");
        var secondValue = new GdConstantValue.StringValue(seedFacts ? "published-second" : "b");
        var keyFacts = analyzed.analysisData().constantFacts();
        if (seedFacts) {
            // Isolate CFG consumption from semantic key evaluation.
            keyFacts.put(keyOnly.key(), new Evaluation.Resolved(firstValue));
            keyFacts.put(binding.key(), new Evaluation.Resolved(secondValue));
        } else {
            assertFalse(analyzed.diagnostics().hasErrors(), () -> analyzed.diagnostics().snapshot().toString());
            assertEquals(new Evaluation.Resolved(firstValue), keyFacts.get(keyOnly.key()));
            assertEquals(new Evaluation.Resolved(secondValue), keyFacts.get(binding.key()));
        }

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, build.regions().get(match));
        var firstGate = requireDictionaryKeyGate(graph, keyOnly, firstValue);
        var secondGate = requireDictionaryKeyGate(graph, binding, secondValue);
        var firstBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(firstGate.nextId()));
        var secondBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(secondGate.nextId()));
        var secondHas = assertInstanceOf(MatchHasKeyItem.class, secondGate.items().getLast());
        var fetchSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(secondBranch.trueTargetId()));
        var fetch = assertInstanceOf(MatchElementFetchItem.class, fetchSequence.items().getFirst());
        var bindSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(fetchSequence.nextId()));
        var bind = assertInstanceOf(MatchBindItem.class, bindSequence.items().getFirst());
        var miss = region.sections().getLast().testEntryId();
        var length = findItem(graph, MatchLengthCheckItem.class);
        assertAll(
                () -> assertEquals(2, length.expectedCount()),
                () -> assertFalse(length.openEnded()),
                () -> assertEquals(secondGate.id(), firstBranch.trueTargetId()),
                () -> assertEquals(miss, firstBranch.falseTargetId()),
                () -> assertEquals(miss, secondBranch.falseTargetId()),
                () -> assertEquals(1, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(secondHas.keyValueId(), fetch.keyValueId()),
                () -> assertEquals(secondHas.dictionaryValueId(), fetch.containerValueId()),
                () -> assertEquals(fetch.resultValueId(), bind.subjectValueId()),
                () -> assertEquals("y", bind.bindSlotId()),
                () -> assertEquals(region.sections().getFirst().bodyEntryId(), bindSequence.nextId())
        );
    }

    @Test
    void buildsOpenDictionaryPatternFromFoldedKeyWithoutLoweringKeyAst() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_folded_key_only.gd",
                """
                        class_name CfgMatchFoldedKeyOnly
                        extends RefCounted
                        
                        func ping(value: Dictionary) -> int:
                            match value:
                                {1 + 2, ..}:
                                    return 1
                                _:
                                    return 0
                        """
        );
        var match = findMatch(analyzed);
        var pattern = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var entry = pattern.entries().getFirst();
        var key = assertInstanceOf(BinaryExpression.class, entry.key());
        var value = new GdConstantValue.IntValue(3);
        analyzed.analysisData().constantFacts().put(key, new Evaluation.Resolved(value));

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, build.regions().get(match));
        var gate = requireDictionaryKeyGate(graph, entry, value);
        var branch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(gate.nextId()));
        var length = findItem(graph, MatchLengthCheckItem.class);
        var unexpectedKeyItems = graph.nodeIds().stream()
                .flatMap(nodeId -> sequenceItems(graph, nodeId).stream())
                .filter(ValueOpItem.class::isInstance)
                .filter(item -> item != gate.items().getFirst() && item != gate.items().getLast())
                .filter(item -> item.anchor() == key || item.anchor() == key.left() || item.anchor() == key.right())
                .toList();
        assertAll(
                () -> assertEquals(1, length.expectedCount()),
                () -> assertTrue(length.openEnded()),
                () -> assertEquals(region.sections().getFirst().bodyEntryId(), branch.trueTargetId()),
                () -> assertEquals(region.sections().getLast().testEntryId(), branch.falseTargetId()),
                () -> assertEquals(0, countItems(graph, MatchElementFetchItem.class)),
                () -> assertTrue(unexpectedKeyItems.isEmpty(), () -> "Folded key or operands were lowered: " + unexpectedKeyItems)
        );
    }

    @Test
    void rejectsMissingOrRejectedFactEvenForLiteralDictionaryPatternKey() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_missing_key_fact.gd",
                """
                        class_name CfgMatchMissingKeyFact
                        extends RefCounted
                        
                        func ping(value: Dictionary) -> int:
                            match value:
                                {"a": _}:
                                    return 1
                                _:
                                    return 0
                        """
        );
        var pattern = assertInstanceOf(
                DictionaryExpression.class, findMatch(analyzed).sections().getFirst().patterns().getFirst()
        );
        var key = pattern.entries().getFirst().key();
        var facts = analyzed.analysisData().constantFacts();
        facts.remove(key);
        var block = analyzed.function().body();
        var missing = assertThrows(
                IllegalStateException.class, () -> new FrontendCfgGraphBuilder().buildExecutableBody(block, analyzed.analysisData())
        );
        facts.put(key, new Evaluation.Rejected("not a constant", key));
        var rejected = assertThrows(
                IllegalStateException.class, () -> new FrontendCfgGraphBuilder().buildExecutableBody(block, analyzed.analysisData())
        );
        assertAll(
                () -> assertEquals("dictionary pattern key is not a published constant at " + key.range(), missing.getMessage()),
                () -> assertEquals(missing.getMessage(), rejected.getMessage())
        );
    }

    @Test
    void buildsSourceDictionaryPatternWithKeyOnlyAndKeyedFetches() throws Exception {
        var analyzed = analyzeFunction("cfg_match_source_dictionary.gd", """
                class_name CfgMatchSourceDictionary
                extends RefCounted
                func ping(value) -> int:
                    match value:
                        {1 + 2, "k": 1, "j": var v, ..}:
                            return v
                        _:
                            return 0
                """);
        var match = findMatch(analyzed);
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var entries = dictionary.entries();
        assertEquals(3, entries.size());
        var keyOnly = entries.getFirst();
        var literalEntry = entries.get(1);
        var bindingEntry = entries.getLast();
        var foldedKey = assertInstanceOf(BinaryExpression.class, keyOnly.key());
        assertNull(keyOnly.value());
        var declaration = assertInstanceOf(PatternBindingExpression.class, bindingEntry.value());
        var foldedValue = new GdConstantValue.IntValue(3);
        var literalKey = new GdConstantValue.StringValue("k");
        var bindingKey = new GdConstantValue.StringValue("j");
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors(), () -> analyzed.diagnostics().snapshot().toString()),
                () -> assertEquals(new Evaluation.Resolved(foldedValue), analyzed.analysisData().constantFacts().get(foldedKey)),
                () -> assertEquals(new Evaluation.Resolved(literalKey), analyzed.analysisData().constantFacts().get(literalEntry.key())),
                () -> assertEquals(new Evaluation.Resolved(bindingKey), analyzed.analysisData().constantFacts().get(bindingEntry.key()))
        );

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, build.regions().get(match));
        var keyOnlyGate = requireDictionaryKeyGate(graph, keyOnly, foldedValue);
        var literalGate = requireDictionaryKeyGate(graph, literalEntry, literalKey);
        var bindingGate = requireDictionaryKeyGate(graph, bindingEntry, bindingKey);
        var keyOnlyBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(keyOnlyGate.nextId()));
        var literalBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(literalGate.nextId()));
        var bindingBranch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(bindingGate.nextId()));
        var literalFetch = requireDictionaryFetchOnHit(graph, literalGate, literalBranch);
        var bindingFetch = requireDictionaryFetchOnHit(graph, bindingGate, bindingBranch);
        var bind = findMatchBindItem(graph, declaration);
        var slot = Objects.requireNonNull(build.matchBindSlots().get(declaration));
        var length = findItem(graph, MatchLengthCheckItem.class);
        var miss = region.sections().getLast().testEntryId();
        var runtimeKeyItems = graph.nodeIds().stream()
                .flatMap(nodeId -> sequenceItems(graph, nodeId).stream())
                .filter(ValueOpItem.class::isInstance)
                .filter(item -> item != keyOnlyGate.items().getFirst() && item != keyOnlyGate.items().getLast())
                .filter(item -> item.anchor() == foldedKey || item.anchor() == foldedKey.left() || item.anchor() == foldedKey.right())
                .toList();
        assertAll(
                () -> assertEquals(1, countItems(graph, MatchContainerMaterializeItem.class)),
                () -> assertEquals(3, countItems(graph, MatchHasKeyItem.class)),
                () -> assertEquals(2, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(1, countItems(graph, MatchBindItem.class)),
                () -> assertEquals(3, length.expectedCount()),
                () -> assertTrue(length.openEnded()),
                () -> assertEquals(literalGate.id(), keyOnlyBranch.trueTargetId()),
                () -> assertEquals(miss, keyOnlyBranch.falseTargetId()),
                () -> assertEquals(miss, literalBranch.falseTargetId()),
                () -> assertEquals(miss, bindingBranch.falseTargetId()),
                () -> assertSame(literalEntry.value(), literalFetch.anchor()),
                () -> assertSame(declaration, bindingFetch.anchor()),
                () -> assertEquals(bindingFetch.resultValueId(), bind.subjectValueId()),
                () -> assertEquals("v", bind.bindSlotId()),
                () -> assertEquals(GdVariantType.VARIANT, slot.exposedType()),
                () -> assertTrue(runtimeKeyItems.isEmpty(), () -> "Folded key or operands were lowered: " + runtimeKeyItems)
        );
    }

    @Test
    void buildsSourceOpenDictionaryWithAllFoldedKeyKinds() throws Exception {
        var analyzed = analyzeFunction("cfg_match_source_folded_keys.gd", """
                class_name CfgMatchSourceFoldedKeys
                extends RefCounted
                func ping(value: Dictionary) -> int:
                    match value:
                        {1 + 2, null: _, &"ok": _, ^'Node/Child': _, Side.SIDE_LEFT + 1: _,
                         Vector2.AXIS_X + 2: _, (&"a" if true else &"b"): _, -9223372036854775808: _, ..}:
                            return 1
                        _:
                            return 0
                """);
        assertFalse(analyzed.diagnostics().hasErrors(), () -> analyzed.diagnostics().snapshot().toString());
        var match = findMatch(analyzed);
        var pattern = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var expected = List.of(
                new GdConstantValue.IntValue(3),
                new GdConstantValue.NullValue(),
                new GdConstantValue.StringNameValue("ok"),
                new GdConstantValue.NodePathValue("Node/Child"),
                new GdConstantValue.IntValue(1),
                new GdConstantValue.IntValue(2),
                new GdConstantValue.StringNameValue("a"),
                new GdConstantValue.IntValue(Long.MIN_VALUE)
        );
        assertEquals(expected.size(), pattern.entries().size());
        assertNull(pattern.entries().getFirst().value());

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(match)));
        var miss = region.sections().getLast().testEntryId();
        var next = region.sections().getFirst().bodyEntryId();
        var keyNodes = Collections.newSetFromMap(new IdentityHashMap<Node, Boolean>());
        var pending = new ArrayDeque<Node>();
        for (var i = expected.size() - 1; i >= 0; i--) {
            var entry = pattern.entries().get(i);
            var value = expected.get(i);
            assertEquals(new Evaluation.Resolved(value), analyzed.analysisData().constantFacts().get(entry.key()));
            var gate = requireDictionaryKeyGate(graph, entry, value);
            var branch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(gate.nextId()));
            assertEquals(next, branch.trueTargetId());
            assertEquals(miss, branch.falseTargetId());
            next = gate.id();
            pending.add(entry.key());
        }
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            if (keyNodes.add(node)) {
                pending.addAll(node.getChildren());
            }
        }
        var length = findItem(graph, MatchLengthCheckItem.class);
        assertEquals(expected.size(), length.expectedCount());
        assertTrue(length.openEnded());
        assertEquals(expected.size(), countItems(graph, MatchHasKeyItem.class));
        assertEquals(0, countItems(graph, MatchElementFetchItem.class));
        var runtimeKeyItems = graph.nodeIds().stream()
                .flatMap(nodeId -> sequenceItems(graph, nodeId).stream())
                .filter(ValueOpItem.class::isInstance)
                .filter(item -> keyNodes.contains(item.anchor())
                        && !(item instanceof ConstantValueItem || item instanceof MatchHasKeyItem))
                .toList();
        assertTrue(runtimeKeyItems.isEmpty(), () -> "Folded key AST was lowered at runtime: " + runtimeKeyItems);
    }

    @Test
    void buildsSourceWildcardDictionaryPatternWithoutFetching() throws Exception {
        var analyzed = analyzeFunction("cfg_match_source_wildcard.gd", """
                class_name CfgMatchSourceWildcard
                extends RefCounted
                func ping(value) -> int:
                    match value:
                        {"k": _}:
                            return 1
                        _:
                            return 0
                """);
        var match = findMatch(analyzed);
        var dictionary = assertInstanceOf(DictionaryExpression.class, match.sections().getFirst().patterns().getFirst());
        var entry = dictionary.entries().getFirst();
        var wildcard = assertInstanceOf(IdentifierExpression.class, entry.value());
        assertEquals("_", wildcard.name());
        var key = new GdConstantValue.StringValue("k");
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors(), () -> analyzed.diagnostics().snapshot().toString()),
                () -> assertEquals(new Evaluation.Resolved(key), analyzed.analysisData().constantFacts().get(entry.key()))
        );

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, build.regions().get(match));
        var gate = requireDictionaryKeyGate(graph, entry, key);
        var branch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(gate.nextId()));
        var length = findItem(graph, MatchLengthCheckItem.class);
        assertAll(
                () -> assertEquals(1, length.expectedCount()),
                () -> assertFalse(length.openEnded()),
                () -> assertEquals(1, countItems(graph, MatchHasKeyItem.class)),
                () -> assertEquals(0, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(region.sections().getFirst().bodyEntryId(), branch.trueTargetId()),
                () -> assertEquals(region.sections().getLast().testEntryId(), branch.falseTargetId())
        );
    }

    @Test
    void buildsSourceNestedDictionaryPatternWithArrayAndDictionaryGates() throws Exception {
        var analyzed = analyzeFunction("cfg_match_source_nested.gd", """
                class_name CfgMatchSourceNested
                extends RefCounted
                func ping(value) -> int:
                    match value:
                        [{"k": var x}]:
                            return x
                        _:
                            return 0
                """);
        var match = findMatch(analyzed);
        var array = assertInstanceOf(ArrayExpression.class, match.sections().getFirst().patterns().getFirst());
        var dictionary = assertInstanceOf(DictionaryExpression.class, array.elements().getFirst());
        var entry = dictionary.entries().getFirst();
        var declaration = assertInstanceOf(PatternBindingExpression.class, entry.value());
        var key = new GdConstantValue.StringValue("k");
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors(), () -> analyzed.diagnostics().snapshot().toString()),
                () -> assertEquals(new Evaluation.Resolved(key), analyzed.analysisData().constantFacts().get(entry.key()))
        );

        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, build.regions().get(match));
        var items = graph.nodeIds().stream().flatMap(nodeId -> sequenceItems(graph, nodeId).stream()).toList();
        var materializations = items.stream()
                .filter(MatchContainerMaterializeItem.class::isInstance)
                .map(MatchContainerMaterializeItem.class::cast)
                .toList();
        var arrayContainer = materializations.stream().filter(item -> item.anchor() == array).findFirst().orElseThrow();
        var dictContainer = materializations.stream().filter(item -> item.anchor() == dictionary).findFirst().orElseThrow();
        var lengthChecks = items.stream().filter(MatchLengthCheckItem.class::isInstance).map(MatchLengthCheckItem.class::cast).toList();
        var arrayLength = lengthChecks.stream().filter(item -> item.anchor() == array).findFirst().orElseThrow();
        var dictLength = lengthChecks.stream().filter(item -> item.anchor() == dictionary).findFirst().orElseThrow();
        var arrayFetch = items.stream().filter(MatchElementFetchItem.class::isInstance).map(MatchElementFetchItem.class::cast)
                .filter(item -> item.anchor() == dictionary).findFirst().orElseThrow();
        var gate = requireDictionaryKeyGate(graph, entry, key);
        var branch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(gate.nextId()));
        var dictFetch = requireDictionaryFetchOnHit(graph, gate, branch);
        var bind = findMatchBindItem(graph, declaration);
        assertAll(
                () -> assertEquals(2, materializations.size()),
                () -> assertEquals(2, lengthChecks.size()),
                () -> assertEquals(1, countItems(graph, MatchHasKeyItem.class)),
                () -> assertEquals(2, countItems(graph, MatchElementFetchItem.class)),
                () -> assertEquals(1, countItems(graph, MatchBindItem.class)),
                () -> assertEquals(FrontendMatchPatternRoute.ARRAY, arrayContainer.containerRoute()),
                () -> assertEquals(FrontendMatchPatternRoute.DICTIONARY, dictContainer.containerRoute()),
                () -> assertEquals(1, arrayLength.expectedCount()),
                () -> assertEquals(1, dictLength.expectedCount()),
                () -> assertFalse(arrayLength.openEnded()),
                () -> assertFalse(dictLength.openEnded()),
                () -> assertEquals(arrayContainer.resultValueId(), arrayLength.containerValueId()),
                () -> assertEquals(dictContainer.resultValueId(), dictLength.containerValueId()),
                () -> assertEquals(arrayContainer.resultValueId(), arrayFetch.containerValueId()),
                () -> assertEquals(arrayFetch.resultValueId(), dictContainer.sourceValueId()),
                () -> assertEquals(dictContainer.resultValueId(), dictFetch.containerValueId()),
                () -> assertEquals(dictFetch.resultValueId(), bind.subjectValueId()),
                () -> assertEquals(region.sections().getLast().testEntryId(), branch.falseTargetId())
        );
    }

    @Test
    void nestedBindCommitsInsideTestFragmentBeforeGuard() throws Exception {
        var analyzed = analyzeFunction(
                "cfg_match_nested_bind_guard.gd",
                """
                        class_name CfgMatchNestedBindGuard
                        extends RefCounted
                        
                        func ping(value) -> int:
                            match value:
                                [var x] when x > 0:
                                    return x
                                _:
                                    return 0
                        """
        );

        var matchStatement = findMatch(analyzed);
        var build = new FrontendCfgGraphBuilder().buildExecutableBody(analyzed.function().body(), analyzed.analysisData());
        var graph = build.graph();
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        var nestedBind = findNestedArrayBind(analyzed);
        var bindItem = findMatchBindItem(graph, nestedBind);
        // The nested bind lives in the test fragment: the body-entry sequence is the raw body
        // (no MatchBindItem), yet the bind item is reachable from the section test entry and the
        // guard runs behind it.
        var bodyEntryItems = sequenceItems(graph, region.sections().getFirst().bodyEntryId());
        assertAll(
                () -> assertFalse(analyzed.diagnostics().hasErrors()),
                () -> assertEquals(0, bodyEntryItems.stream().filter(MatchBindItem.class::isInstance).count()),
                () -> assertTrue(reachableContains(graph, region.sections().getFirst().testEntryId(), MatchBindItem.class)),
                () -> assertTrue(collectMatchElementFetchResultIds(graph).contains(bindItem.subjectValueId()))
        );
    }

    private static @NotNull PatternBindingExpression findNestedArrayBind(@NotNull AnalyzedFunction analyzed) {
        var match = findMatch(analyzed);
        var array = assertInstanceOf(ArrayExpression.class, match.sections().getFirst().patterns().getFirst());
        return array.elements().stream()
                .filter(PatternBindingExpression.class::isInstance)
                .map(PatternBindingExpression.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing nested array bind"));
    }

    private static @NotNull MatchBindItem findMatchBindItem(
            @NotNull FrontendCfgGraph graph,
            @NotNull PatternBindingExpression declaration
    ) {
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof MatchBindItem bindItem && bindItem.declaration() == declaration) {
                    return bindItem;
                }
            }
        }
        throw new AssertionError("Missing MatchBindItem for nested bind '" + declaration.name() + "'");
    }

    private static @NotNull java.util.Set<String> collectMatchElementFetchResultIds(@NotNull FrontendCfgGraph graph) {
        var resultIds = new java.util.HashSet<String>();
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (item instanceof MatchElementFetchItem fetchItem) {
                    resultIds.add(fetchItem.resultValueId());
                }
            }
        }
        return resultIds;
    }

    private static FrontendCfgGraph.@NotNull SequenceNode requireDictionaryKeyGate(
            @NotNull FrontendCfgGraph graph,
            @NotNull DictEntry entry,
            @NotNull GdConstantValue expected
    ) {
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode sequence)) {
                continue;
            }
            if (!sequence.items().isEmpty()
                    && sequence.items().getLast() instanceof MatchHasKeyItem has
                    && has.anchor() == entry.key()) {
                assertEquals(2, sequence.items().size());
                var constant = assertInstanceOf(ConstantValueItem.class, sequence.items().getFirst());
                var branch = assertInstanceOf(FrontendCfgGraph.BranchNode.class, graph.requireNode(sequence.nextId()));
                assertAll(
                        () -> assertSame(entry.key(), constant.anchor()),
                        () -> assertEquals(expected, constant.value()),
                        () -> assertEquals(constant.resultValueId(), has.keyValueId()),
                        () -> assertEquals(has.resultValueId(), branch.conditionValueId())
                );
                return sequence;
            }
        }
        throw new AssertionError("Missing has(key) gate for " + entry.key().range());
    }

    /// The hit edge fetches from the same dictionary and key that the existence gate tested.
    private static @NotNull MatchElementFetchItem requireDictionaryFetchOnHit(
            @NotNull FrontendCfgGraph graph,
            FrontendCfgGraph.@NotNull SequenceNode gate,
            FrontendCfgGraph.@NotNull BranchNode branch
    ) {
        var has = assertInstanceOf(MatchHasKeyItem.class, gate.items().getLast());
        var fetchSequence = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode(branch.trueTargetId()));
        var fetch = assertInstanceOf(MatchElementFetchItem.class, fetchSequence.items().getFirst());
        assertEquals(has.dictionaryValueId(), fetch.containerValueId());
        assertEquals(has.keyValueId(), fetch.keyValueId());
        return fetch;
    }

    private static <T> @NotNull T findItem(@NotNull FrontendCfgGraph graph, @NotNull Class<T> itemType) {
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (itemType.isInstance(item)) {
                    return itemType.cast(item);
                }
            }
        }
        throw new AssertionError("Missing item of type " + itemType.getSimpleName());
    }

    private static @NotNull String regionHeader(
            @NotNull FrontendCfgGraphBuilder.ExecutableBodyBuild build,
            @NotNull MatchStatement matchStatement
    ) {
        var region = assertInstanceOf(FrontendMatchRegion.class, Objects.requireNonNull(build.regions().get(matchStatement)));
        return region.headerEntryId();
    }

    private static @NotNull List<SequenceItem> sequenceItems(
            @NotNull FrontendCfgGraph graph,
            @NotNull String nodeId
    ) {
        if (graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _)) {
            return items;
        }
        return List.of();
    }

    private static boolean reachableContains(
            @NotNull FrontendCfgGraph graph,
            @NotNull String startId,
            @NotNull Class<?> itemType
    ) {
        var seen = new java.util.HashSet<String>();
        var queue = new java.util.ArrayDeque<String>();
        queue.add(startId);
        while (!queue.isEmpty()) {
            var nodeId = queue.removeFirst();
            if (!seen.add(nodeId)) {
                continue;
            }
            switch (graph.requireNode(nodeId)) {
                case FrontendCfgGraph.SequenceNode(_, var items, var nextId) -> {
                    for (var item : items) {
                        if (itemType.isInstance(item)) {
                            return true;
                        }
                    }
                    queue.add(nextId);
                }
                case FrontendCfgGraph.BranchNode(_, _, _, var trueTargetId, var falseTargetId) -> {
                    queue.add(trueTargetId);
                    queue.add(falseTargetId);
                }
                case FrontendCfgGraph.StopNode _ -> {
                }
            }
        }
        return false;
    }

    private static @NotNull MatchStatement findMatch(@NotNull AnalyzedFunction analyzed) {
        return analyzed.function().body().statements().stream()
                .filter(MatchStatement.class::isInstance)
                .map(MatchStatement.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing match statement"));
    }

    private static @NotNull PatternBindingExpression findBind(@NotNull AnalyzedFunction analyzed) {
        var match = findMatch(analyzed);
        return (PatternBindingExpression) match.sections().getFirst().patterns().getFirst();
    }

    private static @NotNull MatchBindItem firstMatchBind(@NotNull List<?> items) {
        for (var item : items) {
            if (item instanceof MatchBindItem bindItem) {
                return bindItem;
            }
        }
        throw new AssertionError("Missing MatchBindItem");
    }

    private static int countItems(@NotNull FrontendCfgGraph graph, @NotNull Class<?> itemType) {
        var count = 0;
        for (var nodeId : graph.nodeIds()) {
            if (!(graph.requireNode(nodeId) instanceof FrontendCfgGraph.SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (itemType.isInstance(item)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static @NotNull AnalyzedFunction analyzeFunction(
            @NotNull String fileName,
            @NotNull String source
    ) throws Exception {
        var parserService = new GdScriptParserService();
        var parseDiagnostics = new DiagnosticManager();
        var unit = parserService.parseUnit(Path.of("tmp", fileName), source, parseDiagnostics);
        assertTrue(parseDiagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + parseDiagnostics.snapshot());
        var module = new FrontendModule(
                "test_module",
                List.of(unit),
                Map.of(classNameOf(source), "Runtime" + classNameOf(source))
        );
        var diagnostics = new DiagnosticManager();
        var analysisData = new FrontendSemanticAnalyzer().analyzeForCompile(
                module,
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                diagnostics
        );
        var function = module.units().getFirst().ast().statements().stream()
                .filter(FunctionDeclaration.class::isInstance)
                .map(FunctionDeclaration.class::cast)
                .filter(candidate -> candidate.name().equals("ping"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing function declaration ping"));
        return new AnalyzedFunction(analysisData, diagnostics, function);
    }

    private static @NotNull String classNameOf(@NotNull String source) {
        for (var line : source.split("\n")) {
            var trimmed = line.trim();
            if (trimmed.startsWith("class_name ")) {
                return trimmed.substring("class_name ".length()).trim();
            }
        }
        throw new AssertionError("Missing class_name in source");
    }

    private record AnalyzedFunction(
            @NotNull gd.script.gdcc.frontend.sema.FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnostics,
            @NotNull FunctionDeclaration function
    ) {
    }
}
