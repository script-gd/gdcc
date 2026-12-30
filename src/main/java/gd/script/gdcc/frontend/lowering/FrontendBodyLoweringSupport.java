package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraph;
import gd.script.gdcc.frontend.lowering.cfg.FrontendMatchBindSlot;
import gd.script.gdcc.frontend.lowering.cfg.item.*;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.CastItem;
import gd.script.gdcc.frontend.lowering.cfg.item.OpaqueExprValueItem;
import gd.script.gdcc.frontend.lowering.cfg.item.TypeTestItem;
import gd.script.gdcc.frontend.lowering.pass.body.FrontendBodyLoweringSession;
import gd.script.gdcc.frontend.sema.FrontendAnalysisData;
import gd.script.gdcc.frontend.sema.FrontendAstSideTable;
import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.frontend.sema.FrontendExpressionType;
import gd.script.gdcc.frontend.sema.FrontendExpressionTypeStatus;
import gd.script.gdcc.frontend.sema.FrontendMemberResolutionStatus;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendExpressionSemanticSupport;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendSubscriptSemanticSupport;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.type.GdccCoroStateType;
import gd.script.gdcc.util.StringUtil;
import dev.superice.gdparser.frontend.ast.AttributeCallStep;
import dev.superice.gdparser.frontend.ast.AttributePropertyStep;
import dev.superice.gdparser.frontend.ast.AttributeSubscriptStep;
import dev.superice.gdparser.frontend.ast.CallExpression;
import dev.superice.gdparser.frontend.ast.Expression;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.PatternBindingExpression;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.SequencedMap;

public final class FrontendBodyLoweringSupport {
    private FrontendBodyLoweringSupport() {
    }

    public static @NotNull String cfgTempSlotId(@NotNull String valueId) {
        return "cfg_tmp_" + StringUtil.requireNonBlank(valueId, "valueId");
    }

    public static @NotNull String mergeSlotId(@NotNull String valueId) {
        return "cfg_merge_" + StringUtil.requireNonBlank(valueId, "valueId");
    }

    /// Coroutine-call state slots use the `__coro_state_` prefix so the fire-and-forget detach
    /// destruct satisfies the INTERNAL-provenance naming rule (`__`-prefixed compiler internals).
    public static @NotNull String coroStateSlotId(@NotNull String valueId) {
        return "__coro_state_" + StringUtil.requireNonBlank(valueId, "valueId");
    }

    public static @NotNull String sourceLocalSlotId(@NotNull VariableDeclaration declaration) {
        Objects.requireNonNull(declaration, "declaration must not be null");
        return StringUtil.requireNonBlank(declaration.name(), "declaration.name()");
    }

    public static @NotNull String conditionVariantSlotId(@NotNull String valueId) {
        return "cfg_cond_variant_" + StringUtil.requireNonBlank(valueId, "valueId");
    }

    public static @NotNull String conditionBoolSlotId(@NotNull String valueId) {
        return "cfg_cond_bool_" + StringUtil.requireNonBlank(valueId, "valueId");
    }

    /// Materializes Godot-compatible truthiness normalization for one condition-shaped value and
    /// returns the id of the bool slot holding the normalized result.
    ///
    /// This is the single truthiness normalization point shared by branch lowering and `assert`
    /// lowering:
    /// - `bool` sources are consumed in place: the value's own backing slot id is returned
    ///   directly and no conversion instruction is emitted
    /// - `Variant` sources unpack once into `cfg_cond_bool_<valueId>`
    /// - every other stable source type first packs into `cfg_cond_variant_<valueId>` and then
    ///   unpacks into `cfg_cond_bool_<valueId>`
    ///
    /// The source slot is resolved through the published value materialization
    /// (`session.slotIdForValue`): branch conditions are TEMP_SLOT by the condition-context
    /// contract, while assert conditions may additionally be merge-backed (`a and b`, ternary
    /// arms) and must be read from their real `cfg_merge_*` slot. Alias-backed inputs resolve
    /// through the same path if they ever reach a condition position.
    ///
    /// The helper resolves and verifies the source slot, declares the conversion destination
    /// slots, and appends conversion instructions; it never sets a terminator. Callers own the
    /// consuming instruction (`GoIfInsn` for branches, `AssertInsn` for asserts). Compiler-only
    /// types still fail fast here because they must never reach any runtime condition surface.
    public static @NotNull String materializeTruthinessToBool(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull String valueId,
            @NotNull GdType type
    ) {
        var sourceSlotId = session.slotIdForValue(valueId);
        session.ensureVariable(sourceSlotId, type);
        switch (type) {
            case GdBoolType _ -> {
                return sourceSlotId;
            }
            case GdVariantType _ -> {
                var boolSlotId = conditionBoolSlotId(valueId);
                session.ensureVariable(boolSlotId, GdBoolType.BOOL);
                block.appendNonTerminatorInstruction(UnpackVariantInsn.lir(boolSlotId, sourceSlotId));
                return boolSlotId;
            }
            case GdCompilerType compilerOnlyType -> throw new IllegalStateException(
                    "compiler-only type leaked into frontend condition normalization: "
                            + compilerOnlyType.getTypeName()
            );
            default -> {
            }
        }
        var variantSlotId = conditionVariantSlotId(valueId);
        var boolSlotId = conditionBoolSlotId(valueId);
        session.ensureVariable(variantSlotId, GdVariantType.VARIANT);
        session.ensureVariable(boolSlotId, GdBoolType.BOOL);
        block.appendNonTerminatorInstruction(PackVariantInsn.lir(variantSlotId, sourceSlotId));
        block.appendNonTerminatorInstruction(UnpackVariantInsn.lir(boolSlotId, variantSlotId));
        return boolSlotId;
    }

    public enum CfgValueMaterializationKind {
        TEMP_SLOT,
        MERGE_SLOT,
        SOURCE_SLOT_ALIAS,
        /// `compiler::GdccCoroState`-typed result slot of a coroutine call: standalone slot like
        /// `TEMP_SLOT`, but named `__coro_state_<valueId>` so the statement-position detach
        /// destruct passes the INTERNAL-provenance naming rule.
        CORO_STATE_SLOT
    }

    /// Published runtime facts for one frontend CFG value id.
    ///
    /// Most produced value ids still lower into one temp-backed slot, but merge results and
    /// direct-slot aliases intentionally do not share that default shape.
    public record CfgValueMaterialization(
            @NotNull GdType type,
            @NotNull CfgValueMaterializationKind kind,
            @Nullable Node aliasSourceAnchorOrNull
    ) {
        public CfgValueMaterialization {
            Objects.requireNonNull(type, "type must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
            if (kind == CfgValueMaterializationKind.SOURCE_SLOT_ALIAS && aliasSourceAnchorOrNull == null) {
                throw new IllegalArgumentException("SOURCE_SLOT_ALIAS materialization requires aliasSourceAnchorOrNull");
            }
            if (kind != CfgValueMaterializationKind.SOURCE_SLOT_ALIAS && aliasSourceAnchorOrNull != null) {
                throw new IllegalArgumentException(
                        kind + " materialization must not carry aliasSourceAnchorOrNull"
                );
            }
        }
    }

    public static @NotNull GdType requireSourceLocalSlotType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull VariableDeclaration declaration
    ) {
        Objects.requireNonNull(analysisData, "analysisData must not be null");
        Objects.requireNonNull(declaration, "declaration must not be null");
        var slotType = analysisData.slotTypes().get(declaration);
        if (slotType == null) {
            throw new IllegalStateException(
                    "Missing published slot type for local variable '" + declaration.name() + "'"
            );
        }
        return slotType;
    }

    /// Collects runtime materialization facts for all frontend CFG value ids.
    ///
    /// This pass intentionally consumes the graph in published node/item order. Graph publication
    /// therefore must already have enforced the branch-result merge rule that every `MergeValueItem`
    /// normally sources a value produced earlier in the same sequence node; the sole
    /// cross-sequence exception is merge-of-merge (a source who's every global producer is itself a
    /// `MergeValueItem`). This collector does not try to recover from other cross-sequence
    /// dependencies, and it now anchors merge slots by the shared expression type rather than one
    /// local source value.
    public static @NotNull SequencedMap<String, CfgValueMaterialization> collectCfgValueMaterializations(
            @NotNull FrontendCfgGraph graph,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry
    ) {
        return collectCfgValueMaterializations(
                graph,
                analysisData,
                classRegistry,
                new FrontendAstSideTable<>()
        );
    }

    /// `matchBindSlots` supplies the (possibly Variant-unified) declared type for alias reads of
    /// match binds: same-name binds of distinct sections share one function variable, so a read
    /// must observe the shared storage type rather than the per-declaration published type.
    public static @NotNull SequencedMap<String, CfgValueMaterialization> collectCfgValueMaterializations(
            @NotNull FrontendCfgGraph graph,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry,
            @NotNull FrontendAstSideTable<FrontendMatchBindSlot> matchBindSlots
    ) {
        Objects.requireNonNull(graph, "graph must not be null");
        Objects.requireNonNull(analysisData, "analysisData must not be null");
        Objects.requireNonNull(classRegistry, "classRegistry must not be null");
        Objects.requireNonNull(matchBindSlots, "matchBindSlots must not be null");
        var materializations = new LinkedHashMap<String, CfgValueMaterialization>();
        for (var nodeId : graph.nodeIds()) {
            switch (graph.requireNode(nodeId)) {
                case FrontendCfgGraph.SequenceNode(_, var items, _) -> {
                    for (var item : items) {
                        if (item instanceof ValueOpItem valueOpItem) {
                            collectProducedValueMaterialization(
                                    materializations,
                                    valueOpItem,
                                    analysisData,
                                    classRegistry,
                                    matchBindSlots
                            );
                        }
                    }
                }
                case FrontendCfgGraph.BranchNode _, FrontendCfgGraph.StopNode _ -> {
                }
            }
        }
        return materializations;
    }

    /// Convenience projection for callers that only need the published runtime type.
    public static @NotNull SequencedMap<String, GdType> collectCfgValueSlotTypes(
            @NotNull FrontendCfgGraph graph,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry
    ) {
        return collectCfgValueSlotTypes(graph, analysisData, classRegistry, new FrontendAstSideTable<>());
    }

    /// Convenience projection for callers that only need the published runtime type.
    public static @NotNull SequencedMap<String, GdType> collectCfgValueSlotTypes(
            @NotNull FrontendCfgGraph graph,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry,
            @NotNull FrontendAstSideTable<FrontendMatchBindSlot> matchBindSlots
    ) {
        var valueTypes = new LinkedHashMap<String, GdType>();
        for (var entry : collectCfgValueMaterializations(graph, analysisData, classRegistry, matchBindSlots).entrySet()) {
            valueTypes.put(entry.getKey(), entry.getValue().type());
        }
        return valueTypes;
    }

    private static void collectProducedValueMaterialization(
            @NotNull SequencedMap<String, CfgValueMaterialization> materializations,
            @NotNull ValueOpItem item,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry,
            @NotNull FrontendAstSideTable<FrontendMatchBindSlot> matchBindSlots
    ) {
        var resultValueId = item.resultValueIdOrNull();
        if (resultValueId == null) {
            return;
        }
        var materialization = requireProducedValueMaterialization(
                item,
                analysisData,
                classRegistry,
                materializations,
                matchBindSlots
        );
        var previous = materializations.putIfAbsent(resultValueId, materialization);
        if (previous != null && !previous.equals(materialization)) {
            throw new IllegalStateException(
                    "Conflicting published materializations for value id '"
                            + resultValueId
                            + "': "
                            + previous
                            + " vs "
                            + materialization
            );
        }
    }

    private static @NotNull CfgValueMaterialization requireProducedValueMaterialization(
            @NotNull ValueOpItem item,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry,
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations,
            @NotNull FrontendAstSideTable<FrontendMatchBindSlot> matchBindSlots
    ) {
        var materialization = switch (item) {
            case BoolConstantItem _ -> new CfgValueMaterialization(
                    GdBoolType.BOOL,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case IntConstantItem _, GetVariantTypeItem _ -> new CfgValueMaterialization(
                    GdIntType.INT,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case ConstantValueItem constant -> new CfgValueMaterialization(
                    constant.value().type(),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case MatchEqualItem _, VariantIsNilItem _ -> new CfgValueMaterialization(
                    GdBoolType.BOOL,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case MatchBindItem _ -> throw new IllegalStateException("MatchBindItem must not publish a result value id");
            case MatchContainerMaterializeItem containerMaterializeItem -> new CfgValueMaterialization(
                    requireMatchContainerMaterializeType(containerMaterializeItem, resolvedMaterializations),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case MatchLengthCheckItem _, MatchHasKeyItem _ -> new CfgValueMaterialization(
                    GdBoolType.BOOL,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case MatchElementFetchItem _ -> new CfgValueMaterialization(
                    GdVariantType.VARIANT,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case MergeValueItem mergeValueItem -> new CfgValueMaterialization(
                    requireMergeAnchorType(analysisData, mergeValueItem),
                    CfgValueMaterializationKind.MERGE_SLOT,
                    null
            );
            case DirectSlotAliasValueItem aliasValueItem -> new CfgValueMaterialization(
                    requireObservableValueType(analysisData, aliasValueItem.expression(), matchBindSlots),
                    CfgValueMaterializationKind.SOURCE_SLOT_ALIAS,
                    aliasValueItem.expression()
            );
            case OpaqueExprValueItem opaqueExprValueItem -> new CfgValueMaterialization(
                    requireObservableValueType(analysisData, opaqueExprValueItem.expression(), matchBindSlots),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case CompoundAssignmentBinaryOpItem compoundAssignmentItem -> new CfgValueMaterialization(
                    requireCompoundAssignmentResultType(compoundAssignmentItem, classRegistry, resolvedMaterializations),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case CallItem callItem -> requireCallItemMaterialization(analysisData, callItem);
            case MemberLoadItem memberLoadItem -> new CfgValueMaterialization(
                    requireMemberResultType(analysisData, memberLoadItem.anchor()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case SignalLoadItem signalLoadItem -> new CfgValueMaterialization(
                    requireMemberResultType(analysisData, signalLoadItem.anchor()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case CallableLoadItem callableLoadItem -> new CfgValueMaterialization(
                    requireMemberResultType(analysisData, callableLoadItem.anchor()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case StandaloneCallableLoadItem standaloneCallableLoadItem -> new CfgValueMaterialization(
                    requireMemberResultType(analysisData, standaloneCallableLoadItem.anchor()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case LambdaConstructItem lambdaConstructItem -> new CfgValueMaterialization(
                    requireExpressionType(analysisData, lambdaConstructItem.lambdaAnchor()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case SubscriptLoadItem subscriptLoadItem -> new CfgValueMaterialization(
                    requireSubscriptResultType(analysisData, classRegistry, subscriptLoadItem, resolvedMaterializations),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case CastItem castItem -> new CfgValueMaterialization(
                    requireExpressionType(analysisData, castItem.expression()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case AwaitItem awaitItem -> new CfgValueMaterialization(
                    requireExpressionType(analysisData, awaitItem.expression()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case ContainerLiteralItem containerLiteralItem -> new CfgValueMaterialization(
                    requireExpressionType(analysisData, containerLiteralItem.expression()),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case TypeTestItem _ -> new CfgValueMaterialization(
                    GdBoolType.BOOL,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case AssignmentItem assignmentItem -> new CfgValueMaterialization(
                    requireAssignmentResultType(analysisData, assignmentItem),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case LocalDeclarationItem _ ->
                    throw new IllegalStateException("LocalDeclarationItem must not publish a result value id");
            case ForLoopShouldContinueItem _ -> new CfgValueMaterialization(
                    GdBoolType.BOOL,
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case ForLoopGetItem forLoopGetItem -> new CfgValueMaterialization(
                    forLoopGetItem.getOperation().resultType(),
                    CfgValueMaterializationKind.TEMP_SLOT,
                    null
            );
            case ForLoopInitItem _ ->
                    throw new IllegalStateException("ForLoopInitItem must not publish a result value id");
            case ForLoopNextItem _ ->
                    throw new IllegalStateException("ForLoopNextItem must not publish a result value id");
        };
        if ((materialization.kind() == CfgValueMaterializationKind.TEMP_SLOT
                || materialization.kind() == CfgValueMaterializationKind.MERGE_SLOT)
                && materialization.type() instanceof GdVoidType) {
            throw new IllegalStateException(
                    "Frontend CFG value '"
                            + Objects.requireNonNull(item.resultValueIdOrNull(), "void materialization requires a result value id")
                            + "' must not materialize as standalone "
                            + materialization.kind()
                            + " with void type for "
                            + describeProducedValue(item)
                            + "; statement-position RESOLVED(void) calls must omit resultValueIdOrNull(), and value-required void calls should have been rejected before body lowering"
            );
        }
        return materialization;
    }

    /// Merge slots are typed by the outward-facing expression's published fact, not by one
    /// concrete arm's source type. That keeps `and/or` and conditional merges stable across
    /// multi-producer aliasing: all `MergeValueItem` instances that share one `resultValueId`
    /// necessarily share the same `mergeAnchor`, so materializations that were previously forced
    /// through `putIfAbsent` conflict checks become structurally contradiction-free.
    private static @NotNull GdType requireMergeAnchorType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull MergeValueItem mergeValueItem
    ) {
        var anchor = Objects.requireNonNull(mergeValueItem.mergeAnchor(), "mergeAnchor must not be null");
        if (!(anchor instanceof Expression expression)) {
            throw new IllegalStateException(
                    "MergeValueItem anchor must be a lowering expression with a published type, but was "
                            + anchor.getClass().getSimpleName()
            );
        }
        return requireLoweringReadyExpressionType(
                analysisData,
                expression,
                "MergeValueItem anchor '" + expression.getClass().getSimpleName() + "'"
        );
    }

    /// Result type of one destructuring container materialization.
    ///
    /// An operand that already carries a static container type of the pattern's own kind keeps it
    /// (typed containers keep their element/value parameters); a Variant operand unpacks into the
    /// untyped `Array` / `Dictionary` surface. Anything else is a protocol breach: the CFG builder
    /// statically folds container patterns whose subject family can never match.
    private static @NotNull GdType requireMatchContainerMaterializeType(
            @NotNull MatchContainerMaterializeItem item,
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations
    ) {
        var sourceMaterialization = resolvedMaterializations.get(item.sourceValueId());
        if (sourceMaterialization == null) {
            throw new IllegalStateException(
                    "MatchContainerMaterializeItem source '" + item.sourceValueId() + "' has no resolved materialization"
            );
        }
        var sourceType = sourceMaterialization.type();
        return switch (item.containerRoute()) {
            case ARRAY -> sourceType instanceof GdArrayType
                    ? sourceType
                    : new GdArrayType(GdVariantType.VARIANT);
            case DICTIONARY -> sourceType instanceof GdDictionaryType
                    ? sourceType
                    : new GdDictionaryType(GdVariantType.VARIANT, GdVariantType.VARIANT);
            default -> throw new IllegalStateException(
                    "MatchContainerMaterializeItem route must be ARRAY or DICTIONARY, but got " + item.containerRoute()
            );
        };
    }

    private static @NotNull GdType requireExpressionType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Expression expression
    ) {
        return requireLoweringReadyExpressionType(
                analysisData,
                Objects.requireNonNull(expression, "expression must not be null"),
                expression.getClass().getSimpleName()
        );
    }

    private static @NotNull String describeProducedValue(@NotNull ValueOpItem item) {
        return switch (item) {
            case CallItem callItem -> "call '" + callItem.callableName() + "'";
            default -> item.getClass().getSimpleName() + " anchored at " + item.anchor().getClass().getSimpleName();
        };
    }

    /// Coroutine calls carry the OWNED state object reference, not the declared return value: the
    /// await consumer (or the statement-position detach destruct) unwraps it. The compiler-only
    /// slot type is also what routes the backend call generator to the coroutine-start thunk ABI,
    /// so it applies even when the callee's declared return type is void.
    private static @NotNull CfgValueMaterialization requireCallItemMaterialization(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull CallItem callItem
    ) {
        if (analysisData.isPublishedCoroutineCall(callItem.anchor())) {
            return new CfgValueMaterialization(
                    GdccCoroStateType.CORO_STATE,
                    CfgValueMaterializationKind.CORO_STATE_SLOT,
                    null
            );
        }
        return new CfgValueMaterialization(
                requireCallReturnType(analysisData, callItem.anchor()),
                CfgValueMaterializationKind.TEMP_SLOT,
                null
        );
    }

    private static @NotNull GdType requireCallReturnType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Node callAnchor
    ) {
        var anchor = Objects.requireNonNull(callAnchor, "callAnchor must not be null");
        return requireLoweringReadyExpressionType(
                analysisData,
                anchor,
                describeCallAnchor(anchor)
        );
    }

    private static @NotNull GdType requireMemberResultType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Node memberAnchor
    ) {
        var anchor = Objects.requireNonNull(memberAnchor, "memberAnchor must not be null");
        // A subscript-step anchor publishes its *element* type in `expressionTypes()` while the
        // container member fact on the same anchor carries the *container* type. A MemberLoadItem
        // anchored there (the type-meta static-container head form `Worker.values[i]`) materializes
        // the container, so the member fact is the only correct type source.
        if (anchor instanceof AttributeSubscriptStep) {
            var containerMember = analysisData.resolvedMembers().get(anchor);
            if (FrontendSubscriptAccessSupport.usesVariantNamedContainer(containerMember)) {
                return GdVariantType.VARIANT;
            }
            if (containerMember.resultType() == null) {
                throw new IllegalStateException(
                        "Missing published container member result type for " + describeMemberAnchor(anchor)
                );
            }
            return containerMember.resultType();
        }
        var publishedExpressionType = analysisData.expressionTypes().get(anchor);
        if (publishedExpressionType != null) {
            return requireLoweringReadyExpressionType(
                    analysisData,
                    anchor,
                    describeMemberAnchor(anchor)
            );
        }

        var publishedMember = analysisData.resolvedMembers().get(anchor);
        if (publishedMember != null && publishedMember.status() == FrontendMemberResolutionStatus.DYNAMIC) {
            throw new IllegalStateException(
                    "Missing published expression type for DYNAMIC member '"
                            + publishedMember.memberName()
                            + "'; dynamic member value type must come from expressionTypes() before body lowering"
            );
        }
        // RESOLVED member anchors can still arrive without a step-scoped `expressionTypes()` fact.
        // In that publication shape, `resolvedMembers().resultType()` remains the exact type source
        // for ordinary member materialization. Only `DYNAMIC` members are forbidden from using it.
        if (publishedMember == null || publishedMember.resultType() == null) {
            throw new IllegalStateException(
                    "Missing published member result type for " + describeMemberAnchor(anchor)
            );
        }
        return publishedMember.resultType();
    }

    private static @NotNull String describeMemberAnchor(@NotNull Node memberAnchor) {
        return switch (memberAnchor) {
            case AttributePropertyStep step -> "AttributePropertyStep '" + step.name() + "'";
            default -> memberAnchor.getClass().getSimpleName();
        };
    }

    private static @NotNull GdType requireSubscriptResultType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull ClassRegistry classRegistry,
            @NotNull SubscriptLoadItem subscriptLoadItem,
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations
    ) {
        if (subscriptLoadItem.anchor() instanceof Expression expression) {
            if (analysisData.expressionTypes().get(expression) == null) {
                return requireCompoundAssignmentSubscriptResultType(
                        classRegistry,
                        subscriptLoadItem,
                        resolvedMaterializations
                );
            }
            return requireExpressionType(analysisData, expression);
        }
        if (subscriptLoadItem.anchor() instanceof AttributeSubscriptStep attributeSubscriptStep) {
            if (analysisData.expressionTypes().get(attributeSubscriptStep) == null) {
                return requireCompoundAssignmentSubscriptResultType(
                        classRegistry,
                        subscriptLoadItem,
                        resolvedMaterializations
                );
            }
            return requireLoweringReadyExpressionType(
                    analysisData,
                    attributeSubscriptStep,
                    "AttributeSubscriptStep '" + attributeSubscriptStep.name() + "[...]'"
            );
        }
        throw new IllegalStateException(
                "Unsupported subscript anchor: " + subscriptLoadItem.anchor().getClass().getSimpleName()
        );
    }

    /// Resolves the observable type of one slot-backed value (alias reads and opaque identifier
    /// leaves alike). A read of a match bind must observe the shared function variable's type from
    /// the bind-slot registry: same-name binds of distinct sections are Variant-unified at CFG
    /// build time, so the per-use published type may be narrower than the actual storage and
    /// trusting it would emit boundary conversions against a Variant slot.
    private static @NotNull GdType requireObservableValueType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Expression expression,
            @NotNull FrontendAstSideTable<FrontendMatchBindSlot> matchBindSlots
    ) {
        if (!matchBindSlots.isEmpty() && expression instanceof IdentifierExpression) {
            var binding = analysisData.symbolBindings().get(expression);
            if (binding != null && binding.declarationSite() instanceof PatternBindingExpression bindDeclaration) {
                var bindSlot = matchBindSlots.get(bindDeclaration);
                if (bindSlot != null) {
                    return bindSlot.exposedType();
                }
            }
        }
        return requireOpaqueValueType(analysisData, expression);
    }

    /// Assignment-target prefixes may materialize identifier/self leaves through the opaque route
    /// before ordinary expression publication exists. Reuse published slot types for those trusted
    /// binding-backed leaves instead of forcing them through the generic expression table.
    private static @NotNull GdType requireOpaqueValueType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Expression expression
    ) {
        var publishedType = analysisData.expressionTypes().get(expression);
        if (publishedType != null) {
            return requireLoweringReadyExpressionType(
                    analysisData,
                    expression,
                    expression.getClass().getSimpleName()
            );
        }
        var binding = analysisData.symbolBindings().get(expression);
        if (binding != null && binding.declarationSite() instanceof Node declarationNode) {
            var slotType = analysisData.slotTypes().get(declarationNode);
            if (slotType != null) {
                return slotType;
            }
        }
        if (binding != null && binding.kind() == FrontendBindingKind.PROPERTY
                && binding.declarationSite() instanceof PropertyDef propertyDef) {
            return propertyDef.getType();
        }
        return requireExpressionType(analysisData, expression);
    }

    /// Lowering may be invoked from tests, incremental tooling, or other non-compile-gated flows. When
    /// a published expression fact exists but is still FAILED/UNSUPPORTED/etc, surface that exact status
    /// and reason instead of collapsing it into an unhelpful “missing type” failure.
    private static @NotNull GdType requireLoweringReadyExpressionType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull Node anchor,
            @NotNull String anchorDescription
    ) {
        var publishedType = analysisData.expressionTypes().get(Objects.requireNonNull(anchor, "anchor must not be null"));
        if (publishedType == null) {
            throw new IllegalStateException(
                    "Missing published expression type for "
                            + StringUtil.requireNonBlank(anchorDescription, "anchorDescription")
            );
        }
        if (publishedType.publishedType() != null) {
            return publishedType.publishedType();
        }
        var detailReason = publishedType.detailReason();
        var detailSuffix = detailReason == null || detailReason.isBlank() ? "" : ": " + detailReason;
        throw new IllegalStateException(
                StringUtil.requireNonBlank(anchorDescription, "anchorDescription")
                        + " is not lowering-ready because its published expression type is "
                        + publishedType.status()
                        + detailSuffix
                        + ". FrontendCompileCheckAnalyzer should have blocked this before body lowering."
        );
    }

    private static @NotNull GdType requireAssignmentResultType(
            @NotNull FrontendAnalysisData analysisData,
            @NotNull AssignmentItem assignmentItem
    ) {
        if (assignmentItem.resultValueIdOrNull() == null) {
            throw new IllegalStateException("AssignmentItem must not request a result type without a result value id");
        }
        return requireExpressionType(analysisData, assignmentItem.assignment());
    }

    /// Call result runtime types are published through `expressionTypes()`, not re-derived from
    /// `resolvedCalls()`. This matters especially for `DYNAMIC` routes, whose runtime type contract
    /// is the published `Variant` expression type even though the resolved-call fact carries no exact
    /// signature return metadata.
    private static @NotNull String describeCallAnchor(@NotNull Node callAnchor) {
        return switch (callAnchor) {
            case AttributeCallStep step -> "AttributeCallStep '" + step.name() + "()'";
            case CallExpression _ -> "CallExpression";
            default -> callAnchor.getClass().getSimpleName();
        };
    }

    private static @NotNull GdType requireResolvedValueType(
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations,
            @NotNull String valueId
    ) {
        var resolvedMaterialization = resolvedMaterializations.get(StringUtil.requireNonBlank(valueId, "valueId"));
        if (resolvedMaterialization == null) {
            throw new IllegalStateException(
                    "Missing previously resolved value type for '"
                            + valueId
                            + "'. FrontendCfgGraph publication should have rejected any merge item that depends "
                            + "on a not-yet-published source value."
            );
        }
        return resolvedMaterialization.type();
    }

    /// Compound-assignment result slots must carry the real binary-operation result type instead of
    /// blindly reusing the final store target type.
    ///
    /// This keeps `Variant`-to-concrete boundaries anchored at the later assignment store contract:
    /// if `count += value` produces a dynamic `Variant` result, the binary temp stays `Variant` and
    /// the eventual unpack still happens at the ordinary assignment boundary rather than being
    /// accidentally pulled forward into `BinaryOpInsn`.
    private static @NotNull GdType requireCompoundAssignmentResultType(
            @NotNull CompoundAssignmentBinaryOpItem compoundAssignmentItem,
            @NotNull ClassRegistry classRegistry,
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations
    ) {
        var currentTargetType = requireCompoundOperandValueType(
                resolvedMaterializations,
                compoundAssignmentItem.currentTargetValueId(),
                "current target"
        );
        var rhsType = requireCompoundOperandValueType(
                resolvedMaterializations,
                compoundAssignmentItem.rhsValueId(),
                "rhs"
        );
        var binaryResultType = FrontendExpressionSemanticSupport.resolveBinaryOperatorResultType(
                classRegistry,
                compoundAssignmentItem.binaryOperatorLexeme(),
                FrontendExpressionType.resolved(currentTargetType),
                FrontendExpressionType.resolved(rhsType)
        );
        if (binaryResultType.status() == FrontendExpressionTypeStatus.RESOLVED
                || binaryResultType.status() == FrontendExpressionTypeStatus.DYNAMIC) {
            return Objects.requireNonNull(
                    binaryResultType.publishedType(),
                    "successful compound assignment result type must publish a runtime type"
            );
        }
        var detailSuffix = binaryResultType.detailReason() == null || binaryResultType.detailReason().isBlank()
                ? ""
                : ": " + binaryResultType.detailReason();
        throw new IllegalStateException(
                "Compound assignment body-lowering contract published unsupported binary operator or non-lowering-ready "
                        + "result status '"
                        + binaryResultType.status()
                        + "' for operator '"
                        + compoundAssignmentItem.binaryOperatorLexeme()
                        + "'"
                        + detailSuffix
        );
    }

    private static @NotNull GdType requireCompoundOperandValueType(
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations,
            @NotNull String valueId,
            @NotNull String role
    ) {
        var resolvedMaterialization = resolvedMaterializations.get(StringUtil.requireNonBlank(valueId, "valueId"));
        if (resolvedMaterialization != null) {
            return resolvedMaterialization.type();
        }
        throw new IllegalStateException(
                "Compound assignment body-lowering contract is missing the published "
                        + StringUtil.requireNonBlank(role, "role")
                        + " value type for '"
                        + valueId
                        + "'"
        );
    }

    /// Subscript reads that originate from compound-assignment targets are allowed to bypass the
    /// ordinary `expressionTypes()` publication table, mirroring the CFG-builder contract that
    /// assignment targets need only the frozen receiver/key operand types and must not require a
    /// second ordinary-value publication route.
    private static @NotNull GdType requireCompoundAssignmentSubscriptResultType(
            @NotNull ClassRegistry classRegistry,
            @NotNull SubscriptLoadItem subscriptLoadItem,
            @NotNull SequencedMap<String, CfgValueMaterialization> resolvedMaterializations
    ) {
        var receiverType = requireResolvedValueType(resolvedMaterializations, subscriptLoadItem.baseValueId());
        var argumentTypes = subscriptLoadItem.argumentValueIds().stream()
                .map(valueId -> requireResolvedValueType(resolvedMaterializations, valueId))
                .toList();
        var resolvedType = new FrontendSubscriptSemanticSupport(classRegistry).resolveSubscriptType(
                receiverType,
                argumentTypes,
                "compound-assignment current-target subscript read"
        );
        if (resolvedType.status() == FrontendExpressionTypeStatus.RESOLVED
                || resolvedType.status() == FrontendExpressionTypeStatus.DYNAMIC) {
            return Objects.requireNonNull(
                    resolvedType.publishedType(),
                    "successful compound-assignment subscript read must publish a runtime type"
            );
        }
        throw new IllegalStateException(
                "Compound assignment body-lowering contract published non-lowering-ready subscript result status '"
                        + resolvedType.status()
                        + "'"
        );
    }
}
