package gd.script.gdcc.frontend.lowering.cfg;

import gd.script.gdcc.frontend.lowering.cfg.item.AssignmentItem;
import gd.script.gdcc.frontend.lowering.cfg.item.AwaitItem;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.DirectSlotAliasValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.FrontendWritableRoutePayload;
import gd.script.gdcc.frontend.lowering.cfg.item.MemberLoadItem;
import gd.script.gdcc.frontend.lowering.cfg.item.MergeValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.OpaqueExprValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.SequenceItem;
import gd.script.gdcc.frontend.lowering.cfg.item.ValueOpItem;
import gd.script.gdcc.util.StringUtil;
import dev.superice.gdparser.frontend.ast.Expression;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Immutable frontend-only CFG graph published after source control-flow has been materialized.
///
/// This graph intentionally stays independent from LIR basic blocks:
/// - node ids are frontend-local stable names
/// - `BranchNode` keeps the source condition fragment root and value id without forcing bool
///   normalization
/// - `SequenceNode` carries linear source evaluation items instead of already-lowered instructions
///
/// The graph is expected to be self-contained when it is published into a
/// `FunctionLoweringContext`, so the constructor validates entry/successor references eagerly.
public record FrontendCfgGraph(
        @NotNull String entryNodeId,
        @NotNull Map<String, NodeDef> nodes
) {
    public FrontendCfgGraph {
        entryNodeId = validateNodeId(entryNodeId, "entryNodeId");
        nodes = copyNodes(nodes);
        validateEntryNode(nodes, entryNodeId);
        validateSuccessorTargets(nodes);
        validateMergeSourceContracts(nodes);
        validateValueProducerContracts(nodes);
        validateDirectSlotAliasContracts(nodes);
        validateWritableRouteContracts(entryNodeId, nodes);
    }

    public boolean hasNode(@NotNull String nodeId) {
        return nodes.containsKey(validateNodeId(nodeId, "nodeId"));
    }

    public @Nullable NodeDef nodeOrNull(@NotNull String nodeId) {
        return nodes.get(validateNodeId(nodeId, "nodeId"));
    }

    public @NotNull NodeDef requireNode(@NotNull String nodeId) {
        var node = nodeOrNull(nodeId);
        if (node == null) {
            throw new IllegalStateException("Frontend CFG node has not been published: " + nodeId);
        }
        return node;
    }

    public @NotNull List<String> nodeIds() {
        return List.copyOf(nodes.keySet());
    }

    /// One frontend CFG node.
    public sealed interface NodeDef permits SequenceNode, BranchNode, StopNode {
        @NotNull String id();
    }

    /// Sequence node for straight-line execution.
    ///
    /// `nextId` always names the lexical continuation node after all items in this sequence have
    /// executed.
    public record SequenceNode(
            @NotNull String id,
            @NotNull List<SequenceItem> items,
            @NotNull String nextId
    ) implements NodeDef {
        public SequenceNode {
            id = validateNodeId(id, "id");
            items = List.copyOf(Objects.requireNonNull(items, "items must not be null"));
            nextId = validateNodeId(nextId, "nextId");
        }
    }

    /// Branch node for one source-level condition split.
    ///
    /// `conditionRoot` is the immediate tested condition fragment for this split: it must be the
    /// AST expression root whose evaluation directly published `conditionValueId`.
    /// This aligns the branch with the producer subtree, not with a uniquely recoverable producer
    /// item found by scanning the whole condition region.
    /// That means it may differ from the outer source-level condition root of the owning `if` /
    /// `elif` / `while` region:
    /// - plain `if flag` branches keep `flag`
    /// - `if not helper(seed)` keeps `helper(seed)`, because the builder flips branch targets
    ///   instead of materializing a separate `not ...` value
    /// - short-circuit `if a and b` keeps `a` on the first branch and `b` on the second
    ///
    /// `conditionValueId` is the fragment-local value already computed by the reachable condition
    /// region before this branch. Short-circuit lowering must keep each branch on its own
    /// fragment-local value id instead of reusing any outward-facing merged result slot from a
    /// branch-result merge expression. It may still be a non-bool source value; truthiness
    /// normalization is deferred to frontend CFG -> LIR lowering.
    public record BranchNode(
            @NotNull String id,
            @NotNull Expression conditionRoot,
            @NotNull String conditionValueId,
            @NotNull String trueTargetId,
            @NotNull String falseTargetId
    ) implements NodeDef {
        public BranchNode {
            id = validateNodeId(id, "id");
            Objects.requireNonNull(conditionRoot, "conditionRoot must not be null");
            conditionValueId = validateValueId(conditionValueId, "conditionValueId");
            trueTargetId = validateNodeId(trueTargetId, "trueTargetId");
            falseTargetId = validateNodeId(falseTargetId, "falseTargetId");
        }
    }

    /// Terminal node that closes one frontend control-flow path.
    ///
    /// `RETURN` models a real callable exit and may optionally carry a return value id.
    /// `TERMINAL_MERGE` is a synthetic anchor used only to represent "this structured construct fully
    /// terminates" inside the frontend graph; it must never pretend to be a real source `return`,
    /// an executable entry node, or an executable edge target.
    public record StopNode(
            @NotNull String id,
            @NotNull StopKind kind,
            @Nullable String returnValueIdOrNull
    ) implements NodeDef {
        public StopNode {
            id = validateNodeId(id, "id");
            Objects.requireNonNull(kind, "kind must not be null");
            returnValueIdOrNull = validateOptionalValueId(returnValueIdOrNull, "returnValueIdOrNull");
            if (kind == StopKind.TERMINAL_MERGE && returnValueIdOrNull != null) {
                throw new IllegalArgumentException("Terminal-merge stop node must not carry a return value id");
            }
        }
    }

    public enum StopKind {
        RETURN,
        TERMINAL_MERGE
    }

    private static @NotNull Map<String, NodeDef> copyNodes(@NotNull Map<String, NodeDef> nodes) {
        Objects.requireNonNull(nodes, "nodes must not be null");
        var copiedNodes = new LinkedHashMap<String, NodeDef>(nodes.size());
        for (var entry : nodes.entrySet()) {
            var nodeId = validateNodeId(entry.getKey(), "nodeId");
            var node = Objects.requireNonNull(entry.getValue(), "node must not be null");
            if (!node.id().equals(nodeId)) {
                throw new IllegalArgumentException(
                        "Frontend CFG node id mismatch: key '" + nodeId + "' does not match node.id '" + node.id() + "'"
                );
            }
            copiedNodes.put(nodeId, node);
        }
        return Collections.unmodifiableMap(copiedNodes);
    }

    private static void validateEntryNode(@NotNull Map<String, NodeDef> nodes, @NotNull String entryNodeId) {
        var entryNode = nodes.get(entryNodeId);
        if (entryNode == null) {
            throw new IllegalArgumentException("Frontend CFG entry node does not exist: " + entryNodeId);
        }
        if (entryNode instanceof StopNode stopNode && stopNode.kind() == StopKind.TERMINAL_MERGE) {
            throw new IllegalArgumentException(
                    "Frontend CFG entry node must not be a synthetic terminal-merge stop: " + entryNodeId
            );
        }
    }

    private static void validateSuccessorTargets(@NotNull Map<String, NodeDef> nodes) {
        for (var node : nodes.values()) {
            switch (node) {
                case SequenceNode(_, _, var nextId) -> validateTargetNode(nodes, node.id(), "nextId", nextId);
                case BranchNode(_, _, _, var trueTargetId, var falseTargetId) -> {
                    validateTargetNode(nodes, node.id(), "trueTargetId", trueTargetId);
                    validateTargetNode(nodes, node.id(), "falseTargetId", falseTargetId);
                }
                case StopNode _ -> {
                }
            }
        }
    }

    /// Frontend value ids are mostly single-definition, but branch-result merge slots are not:
    /// short-circuit lowering and later conditional-value lowering may write the same outward-facing
    /// result id along multiple mutually-exclusive paths.
    ///
    /// That exception is deliberately narrow. If a value id has more than one producer, every producer
    /// must be a `MergeValueItem`; mixed definitions such as `OpaqueExprValueItem + MergeValueItem` or
    /// `CallItem + MergeValueItem` are rejected at graph publication time.
    /// Merge-source locality is enforced separately by `validateMergeSourceContracts`
    /// (same-sequence producer, plus the narrow merge-of-merge exception).
    ///
    /// Any consumer that collects producers by value id must therefore handle multiple reaching
    /// producers instead of assuming a unique reverse lookup.
    private static void validateValueProducerContracts(@NotNull Map<String, NodeDef> nodes) {
        var producersByValueId = new LinkedHashMap<String, List<ValueProducerOccurrence>>();
        for (var node : nodes.values()) {
            if (!(node instanceof SequenceNode(var nodeId, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (!(item instanceof ValueOpItem valueOpItem)) {
                    continue;
                }
                var resultValueId = valueOpItem.resultValueIdOrNull();
                if (resultValueId == null) {
                    continue;
                }
                producersByValueId.computeIfAbsent(resultValueId, _ -> new ArrayList<>())
                        .add(new ValueProducerOccurrence(nodeId, valueOpItem));
            }
        }
        for (var entry : producersByValueId.entrySet()) {
            var producers = entry.getValue();
            if (producers.size() <= 1) {
                continue;
            }
            if (producers.stream().allMatch(producer -> producer.item() instanceof MergeValueItem)) {
                continue;
            }
            throw new IllegalArgumentException(
                    "Frontend CFG value id '" + entry.getKey()
                            + "' has multiple producers, but only merge-result slots may do that: "
                            + describeProducers(producers)
            );
        }
    }

    /// Merge-slot writes are normally valid only when the branch-local source value has already
    /// been produced earlier in the same sequence node. That keeps short-circuit shapes explicit
    /// and prevents type collection from depending on cross-sequence traversal order.
    ///
    /// As a narrow exception, merge-of-merge is allowed: when the source value id has at least
    /// one producer anywhere in the graph and every such producer is itself a `MergeValueItem`
    /// (e.g. an inner conditional or a value-context `and/or` arm), the outer merge may source
    /// that shared slot even though it was not published locally. Any other cross-sequence source
    /// (opaque, call, const, ...) remains illegal, and a source with no producer anywhere still
    /// fail-fasts. The implementation must build a graph-wide producer index before deciding,
    /// and must not rely on an empty-stream `allMatch` vacuum (which would treat a dangling source
    /// as trivially merge-only).
    private static void validateMergeSourceContracts(@NotNull Map<String, NodeDef> nodes) {
        var producersByValueId = new LinkedHashMap<String, List<ValueOpItem>>();
        for (var node : nodes.values()) {
            if (!(node instanceof SequenceNode(_, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (!(item instanceof ValueOpItem valueOpItem)) {
                    continue;
                }
                var resultValueId = valueOpItem.resultValueIdOrNull();
                if (resultValueId == null) {
                    continue;
                }
                producersByValueId
                        .computeIfAbsent(resultValueId, _ -> new ArrayList<>())
                        .add(valueOpItem);
            }
        }
        for (var node : nodes.values()) {
            if (!(node instanceof SequenceNode(var nodeId, var items, _))) {
                continue;
            }
            var locallyPublishedValueIds = new ArrayList<String>();
            for (var item : items) {
                if (item instanceof MergeValueItem mergeValueItem) {
                    var sourceValueId = mergeValueItem.sourceValueId();
                    var locallyProduced = locallyPublishedValueIds.contains(sourceValueId);
                    var globallyProducedAsMergeOnly = false;
                    var globalProducers = producersByValueId.get(sourceValueId);
                    if (globalProducers != null && !globalProducers.isEmpty()) {
                        globallyProducedAsMergeOnly =
                                globalProducers.stream().allMatch(producer -> producer instanceof MergeValueItem);
                    }
                    if (!locallyProduced && !globallyProducedAsMergeOnly) {
                        throw new IllegalArgumentException(
                                "Frontend CFG merge item in sequence '"
                                        + nodeId
                                        + "' must source a value produced earlier in the same sequence, but '"
                                        + sourceValueId
                                        + "' has no prior local producer"
                        );
                    }
                }
                if (item instanceof ValueOpItem valueOpItem && valueOpItem.resultValueIdOrNull() != null) {
                    locallyPublishedValueIds.add(valueOpItem.resultValueIdOrNull());
                }
            }
        }
    }

    private static void validateDirectSlotAliasContracts(@NotNull Map<String, NodeDef> nodes) {
        for (var node : nodes.values()) {
            if (!(node instanceof SequenceNode(var nodeId, var items, _))) {
                continue;
            }
            for (var item : items) {
                if (!(item instanceof DirectSlotAliasValueItem aliasValueItem)) {
                    continue;
                }
                if (!(aliasValueItem.expression() instanceof Expression)) {
                    throw new IllegalArgumentException(
                            "Frontend CFG direct-slot alias in sequence '"
                                    + nodeId
                                    + "' must anchor a lowering expression"
                    );
                }
                if (!aliasValueItem.operandValueIds().isEmpty()) {
                    throw new IllegalArgumentException(
                            "Frontend CFG direct-slot alias in sequence '"
                                    + nodeId
                                    + "' must not carry operandValueIds"
                    );
                }
                if (aliasValueItem.resultValueId().isBlank()) {
                    throw new IllegalArgumentException(
                            "Frontend CFG direct-slot alias in sequence '"
                                    + nodeId
                                    + "' must publish one non-blank result value id"
                    );
                }
            }
        }
    }

    /// Route values outlive their original sequence when an index or RHS branches. Ordinary
    /// values have one function-local slot; a merge slot is written once by each alternative.
    /// Publication order in the node map is not execution order.
    private static void validateWritableRouteContracts(@NotNull String entryId, @NotNull Map<String, NodeDef> nodes) {
        Map<String, List<String>> predecessors = null;
        for (var node : nodes.values()) {
            if (!(node instanceof SequenceNode(var nodeId, var items, _))) {
                continue;
            }
            var localValues = new HashSet<String>();
            for (var index = 0; index < items.size(); index++) {
                var item = items.get(index);
                var payload = extractWritableRoutePayload(item);
                if (payload != null) {
                    validateCallWritableReceiverContract(item, nodeId);
                    var staticReceiver = staticReceiverValueIdOrNull(item, payload, nodeId);
                    var inputs = staticReceiver == null ? payload.referencedValueIds() : List.of(staticReceiver);
                    for (var valueId : inputs) {
                        // Local availability alone doesn't prove that a static call loaded the right property.
                        if (staticReceiver == null && localValues.contains(valueId)) {
                            continue;
                        }
                        if (predecessors == null) {
                            predecessors = collectPredecessors(nodes);
                        }
                        if (!hasFrozenValueOnEveryPath(nodes, predecessors, entryId, nodeId, index, valueId,
                                staticReceiver == null ? null : payload.leaf())) {
                            throw new IllegalArgumentException(
                                    "Frontend CFG writable route in sequence '" + nodeId
                                            + "' needs a frozen value id '" + valueId + "' on every incoming path"
                                            + (staticReceiver == null ? "" : " from static property '" + payload.leaf().memberNameOrNull() + "'")
                            );
                        }
                    }
                    validateDirectSlotCommitStepContract(item, payload, nodeId);
                    localValues.removeAll(inputs);
                }
                if (item instanceof CallItem call) {
                    localValues.remove(call.receiverValueIdOrNull());
                } else if (item instanceof AwaitItem await) {
                    // Await can transfer ownership and clear its input slot.
                    localValues.remove(await.operandValueIdOrNull());
                }
                if (item instanceof ValueOpItem value && value.resultValueIdOrNull() != null
                        && !(value instanceof MergeValueItem) && !(value instanceof DirectSlotAliasValueItem)) {
                    localValues.add(value.resultValueIdOrNull());
                }
            }
        }
    }

    private static @NotNull Map<String, List<String>> collectPredecessors(@NotNull Map<String, NodeDef> nodes) {
        var predecessors = new HashMap<String, List<String>>();
        for (var node : nodes.values()) {
            switch (node) {
                case SequenceNode(var id, _, var next) -> predecessors.computeIfAbsent(next, _ -> new ArrayList<>()).add(id);
                case BranchNode(var id, _, _, var yes, var no) -> {
                    predecessors.computeIfAbsent(yes, _ -> new ArrayList<>()).add(id);
                    predecessors.computeIfAbsent(no, _ -> new ArrayList<>()).add(id);
                }
                case StopNode _ -> {
                }
            }
        }
        return predecessors;
    }

    /// Walk backwards to the first definition on each path. A path reaching the entry without
    /// one cannot borrow a value from a loop back-edge. A receiver mutation is a write even
    /// though it has no CFG result id, and a source-slot alias never constitutes a snapshot.
    private static boolean hasFrozenValueOnEveryPath(
            @NotNull Map<String, NodeDef> nodes,
            @NotNull Map<String, List<String>> predecessors,
            @NotNull String entryId,
            @NotNull String useId,
            int useIndex,
            @NotNull String valueId,
            FrontendWritableRoutePayload.@Nullable LeafDescriptor staticReceiver
    ) {
        // A back-edge must inspect the entire predecessor, even when that predecessor is
        // the use node itself. Merge copies change which slot must be available upstream.
        record Probe(String node, int before, String slot) {
        }
        var pending = new ArrayDeque<Probe>();
        var visited = new HashSet<Probe>();
        pending.add(new Probe(useId, useIndex, valueId));
        var found = false;
        while (!pending.isEmpty()) {
            var probe = pending.removeFirst();
            if (!visited.add(probe)) {
                continue;
            }
            var id = probe.node();
            var slot = probe.slot();
            var defined = false;
            if (nodes.get(id) instanceof SequenceNode(_, var items, _)) {
                for (var i = probe.before() - 1; i >= 0; i--) {
                    var item = items.get(i);
                    if (item instanceof ValueOpItem producer && slot.equals(producer.resultValueIdOrNull())) {
                        if (producer instanceof DirectSlotAliasValueItem) {
                            return false;
                        }
                        if (producer instanceof MergeValueItem merge) {
                            pending.add(new Probe(id, i, merge.sourceValueId()));
                        } else {
                            if (staticReceiver != null && !loadsStaticProperty(producer, staticReceiver)) {
                                return false;
                            }
                            found = true;
                        }
                        defined = true;
                        break;
                    }
                    var route = extractWritableRoutePayload(item);
                    if (item instanceof CallItem call && slot.equals(call.receiverValueIdOrNull())
                            || item instanceof AwaitItem await && slot.equals(await.operandValueIdOrNull())
                            || route != null && route.referencedValueIds().contains(slot)) {
                        return false;
                    }
                }
            }
            if (!defined) {
                if (id.equals(entryId) || !predecessors.containsKey(id)) {
                    return false;
                }
                for (var previous : predecessors.get(id)) {
                    var end = nodes.get(previous) instanceof SequenceNode sequence ? sequence.items().size() : 0;
                    pending.add(new Probe(previous, end, slot));
                }
            }
        }
        return found;
    }

    private static boolean loadsStaticProperty(
            @NotNull ValueOpItem producer,
            FrontendWritableRoutePayload.@NotNull LeafDescriptor leaf
    ) {
        if (producer.anchor() != leaf.anchor()) {
            return false;
        }
        return switch (producer) {
            case MemberLoadItem load -> load.baseValueIdOrNull() == null && load.memberName().equals(leaf.memberNameOrNull());
            case OpaqueExprValueItem load -> load.expression() instanceof IdentifierExpression identifier
                    && identifier.name().equals(leaf.memberNameOrNull()) && load.operandValueIds().isEmpty();
            default -> false;
        };
    }

    private static void validateCallWritableReceiverContract(@NotNull SequenceItem item, @NotNull String nodeId) {
        if (!(item instanceof CallItem callItem) || callItem.writableRoutePayloadOrNull() == null) {
            return;
        }
        if (callItem.receiverValueIdOrNull() == null) {
            throw new IllegalArgumentException(
                    "Frontend CFG writable call in sequence '"
                            + nodeId
                            + "' must publish dedicated receiverValueIdOrNull together with writableRoutePayload"
            );
        }
    }

    /// A static property has no container operand. A call still needs the loaded receiver even
    /// when the carrier is shared and there is no terminal store. An assignment needs no load.
    private static @Nullable String staticReceiverValueIdOrNull(
            @NotNull SequenceItem item,
            @NotNull FrontendWritableRoutePayload payload,
            @NotNull String nodeId
    ) {
        if (payload.root().kind() != FrontendWritableRoutePayload.RootKind.STATIC_CONTEXT) {
            return null;
        }
        if (payload.leaf().kind() == FrontendWritableRoutePayload.LeafKind.PROPERTY
                && payload.leaf().containerValueIdOrNull() == null) {
            if (payload.reverseCommitSteps().isEmpty()) {
                return item instanceof CallItem call ? call.receiverValueIdOrNull() : null;
            }
            var step = payload.reverseCommitSteps().getFirst();
            if (item instanceof CallItem call && payload.reverseCommitSteps().size() == 1
                    && step.kind() == FrontendWritableRoutePayload.StepKind.PROPERTY
                    && step.containerValueIdOrNull() == null && step.anchor() == payload.leaf().anchor()
                    && Objects.equals(step.memberNameOrNull(), payload.leaf().memberNameOrNull())) {
                return call.receiverValueIdOrNull();
            }
            throw new IllegalArgumentException(
                    "Frontend CFG writable route in sequence '"
                            + nodeId
                            + "' must keep a static property leaf terminal once rooted at STATIC_CONTEXT"
            );
        }
        for (var index = 1; index < payload.reverseCommitSteps().size(); index++) {
            var step = payload.reverseCommitSteps().get(index);
            if (step.kind() == FrontendWritableRoutePayload.StepKind.PROPERTY
                    && step.containerValueIdOrNull() == null) {
                throw new IllegalArgumentException(
                        "Frontend CFG writable route in sequence '"
                                + nodeId
                                + "' contains a non-terminal static property commit step"
                );
            }
        }
        return null;
    }

    /// A `DIRECT_SLOT` commit step only exists for mutating calls whose bare direct-slot receiver
    /// stayed on the ordinary temp snapshot surface (alias publication rejected). It is therefore
    /// legal only on `CallItem` payloads rooted at `DIRECT_SLOT` with a `DIRECT_SLOT` leaf, and it
    /// must stay the outermost (terminal) step because a direct slot owns no outer owner chain.
    private static void validateDirectSlotCommitStepContract(
            @NotNull SequenceItem item,
            @NotNull FrontendWritableRoutePayload payload,
            @NotNull String nodeId
    ) {
        for (var index = 0; index < payload.reverseCommitSteps().size(); index++) {
            var step = payload.reverseCommitSteps().get(index);
            if (step.kind() != FrontendWritableRoutePayload.StepKind.DIRECT_SLOT) {
                continue;
            }
            if (!(item instanceof CallItem)) {
                throw new IllegalArgumentException(
                        "Frontend CFG writable route in sequence '"
                                + nodeId
                                + "' must only carry a DIRECT_SLOT commit step on call payloads"
                );
            }
            if (payload.root().kind() != FrontendWritableRoutePayload.RootKind.DIRECT_SLOT
                    || payload.leaf().kind() != FrontendWritableRoutePayload.LeafKind.DIRECT_SLOT) {
                throw new IllegalArgumentException(
                        "Frontend CFG writable route in sequence '"
                                + nodeId
                                + "' must root a DIRECT_SLOT commit step at a DIRECT_SLOT root/leaf pair"
                );
            }
            if (index != 0) {
                throw new IllegalArgumentException(
                        "Frontend CFG writable route in sequence '"
                                + nodeId
                                + "' must keep a DIRECT_SLOT commit step terminal (outermost)"
                );
            }
        }
    }

    private static @Nullable FrontendWritableRoutePayload extractWritableRoutePayload(@NotNull SequenceItem item) {
        return switch (item) {
            case AssignmentItem assignmentItem -> assignmentItem.writableRoutePayload();
            case CallItem callItem -> callItem.writableRoutePayloadOrNull();
            default -> null;
        };
    }

    private static void validateTargetNode(
            @NotNull Map<String, NodeDef> nodes,
            @NotNull String sourceNodeId,
            @NotNull String edgeName,
            @NotNull String targetNodeId
    ) {
        var targetNode = nodes.get(targetNodeId);
        if (targetNode == null) {
            throw new IllegalArgumentException(
                    "Frontend CFG node '" + sourceNodeId + "' references missing " + edgeName + " '" + targetNodeId + "'"
            );
        }
        if (targetNode instanceof StopNode stopNode && stopNode.kind() == StopKind.TERMINAL_MERGE) {
            throw new IllegalArgumentException(
                    "Frontend CFG node '"
                            + sourceNodeId
                            + "' must not target synthetic terminal-merge stop '"
                            + targetNodeId
                            + "' via "
                            + edgeName
            );
        }
    }

    /// Shared identifier validator for node ids published anywhere inside the frontend CFG surface.
    ///
    /// Subpackages such as `cfg.item` and `cfg.region` reuse this helper so the graph and its
    /// auxiliary overlays all enforce one identical identifier contract.
    public static @NotNull String validateNodeId(@Nullable String id, @NotNull String fieldName) {
        Objects.requireNonNull(fieldName, "fieldName must not be null");
        return StringUtil.requireNonBlank(id, fieldName);
    }

    /// Shared validator for frontend-local value ids.
    ///
    /// Value ids currently follow the same non-null / non-blank rule as node ids, but exposing a
    /// dedicated helper keeps the call sites semantically explicit and leaves room for later value-id
    /// specific validation without changing every consumer.
    public static @NotNull String validateValueId(@Nullable String id, @NotNull String fieldName) {
        return validateNodeId(id, fieldName);
    }

    private static @Nullable String validateOptionalValueId(@Nullable String id, @NotNull String fieldName) {
        return id == null ? null : validateValueId(id, fieldName);
    }

    private static @NotNull String describeProducers(@NotNull List<ValueProducerOccurrence> producers) {
        var parts = new ArrayList<String>(producers.size());
        for (var producer : producers) {
            parts.add(producer.nodeId() + ":" + producer.item().getClass().getSimpleName());
        }
        return String.join(", ", parts);
    }

    private record ValueProducerOccurrence(
            @NotNull String nodeId,
            @NotNull ValueOpItem item
    ) {
    }
}
