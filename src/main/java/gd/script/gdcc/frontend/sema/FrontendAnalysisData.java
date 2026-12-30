package gd.script.gdcc.frontend.sema;

import dev.superice.gdparser.frontend.ast.AwaitExpression;
import dev.superice.gdparser.frontend.ast.ForStatement;
import dev.superice.gdparser.frontend.ast.LambdaExpression;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.PatternBindingExpression;
import dev.superice.gdparser.frontend.ast.PropertyAccessor;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import gd.script.gdcc.exception.FrontendAnalysisPatchException;
import gd.script.gdcc.frontend.constant.Evaluation;
import gd.script.gdcc.frontend.diagnostic.DiagnosticSnapshot;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.parse.FrontendParseRecovery;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.scope.FrontendRejectedClassConstant;
import gd.script.gdcc.frontend.sema.patch.FrontendConstTypeUpdate;
import gd.script.gdcc.frontend.sema.patch.FrontendLocalSlotTypeUpdate;
import gd.script.gdcc.frontend.sema.patch.FrontendOwnerPatch;
import gd.script.gdcc.frontend.sema.patch.FrontendPublishedFactTypeGuard;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.scope.Scope;
import gd.script.gdcc.scope.ScopeValue;
import gd.script.gdcc.scope.ScopeValueKind;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.util.FreezableIdentityMap;
import gd.script.gdcc.util.IdentityHashSet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Unified frontend analysis data container shared across semantic phases.
///
/// The object is created early with a complete set of mutable side tables, then later phases
/// update each published field through explicit `updateXxx(...)` methods once those results
/// exist. This keeps downstream helpers passing one semantic data object instead of threading
/// individual side tables through every call while still making each mutation site obvious.
public final class FrontendAnalysisData {
    private @Nullable FrontendModuleSkeleton moduleSkeleton;
    private @Nullable DiagnosticSnapshot diagnostics;
    private @Nullable List<FrontendSourceUnit> sourceUnits;
    private final FrontendAstSideTable<List<FrontendParseRecovery>> parseRecoveriesByOwner = new FrontendAstSideTable<>();
    private final Map<FrontendParseRecovery, FrontendDiagnostic> claimedParseRecoveries = new IdentityHashMap<>();
    private final Map<FrontendParseRecovery, FrontendDiagnostic> claimedParseRecoveriesView =
            Collections.unmodifiableMap(claimedParseRecoveries);
    private final FrontendAstSideTable<FrontendPropagatedFailureOrigin> propagatedFailureOrigins =
            new FrontendAstSideTable<>();
    private final @NotNull FrontendAstSideTable<List<FrontendGdAnnotation>> annotationsByAst;
    /// Skeleton/header phases mark roots here when later semantic traversal must skip the whole
    /// subtree. Scope analysis then withholds `scopesByAst()` publication for those roots and their
    /// descendants so downstream analyzers can reuse the existing skipped-subtree contract.
    private final @NotNull FrontendAstSideTable<Boolean> skippedSubtreeRoots;
    private final @NotNull FrontendAstSideTable<Scope> scopesByAst;
    private final @NotNull FrontendAstSideTable<FrontendBinding> symbolBindings;
    /// Published expression-typing facts consumed by compile-check, lowering, and debug tooling.
    /// The key space is intentionally wider than `Expression`: publishers may anchor facts on
    /// `Expression`, `AttributePropertyStep`, `AttributeCallStep`, or `AttributeSubscriptStep`.
    /// Consumers must not assume `entrySet()` is expression-only.
    private final @NotNull FrontendAstSideTable<FrontendExpressionType> expressionTypes;
    private final @NotNull FrontendAstSideTable<FrontendResolvedMember> resolvedMembers;
    private final @NotNull FrontendAstSideTable<FrontendResolvedCall> resolvedCalls;
    private final @NotNull FrontendAstSideTable<GdType> slotTypes;
    /// Published for-in iteration plans keyed by the owning `ForStatement`. Consumed by type-check,
    /// compile gate and CFG builder as the single route/element-type truth; never carries lowering
    /// protocol or compiler-only types.
    private final @NotNull FrontendAstSideTable<FrontendForIterationPlan> forIterationPlans;
    /// Published match plans keyed by the owning `MatchStatement`. Consumed by type-check,
    /// compile gate and CFG builder as the single route/binding truth; never carries lowering
    /// protocol or compiler-only types.
    private final @NotNull FrontendAstSideTable<FrontendMatchPlan> matchPlans;
    /// Published type-test RHS targets keyed by the owning `TypeTestExpression`.
    /// Carries either a resolved `GdType` or an unresolved object class name for runtime checking.
    private final @NotNull FrontendAstSideTable<FrontendTypeTestTarget> typeTestTargets;
    /// Published container-literal construction plans keyed by `ArrayExpression` / `DictionaryExpression`.
    /// Freezes element boundary decisions and duplicate-key issues for type-check / CFG / lowering.
    private final @NotNull FrontendAstSideTable<FrontendContainerLiteralPlan> containerLiteralPlans;
    /// Published lambda identity/capture plans keyed by `LambdaExpression`. Inventory never
    /// publishes placeholder plans; the first entry is the complete `LAMBDA_RESOLUTION` payload.
    private final @NotNull FrontendAstSideTable<FrontendLambdaPlan> lambdaPlans;
    /// Lambda identity facts (source ordinal + normalized call-site context) keyed by
    /// `LambdaExpression`. Published by `FrontendLambdaIdentityAnalyzer` ahead of suite resolution;
    /// consumed by `FrontendSuiteResolver.fillAndPublishLambdaPlan`, which fails fast on a missing
    /// entry rather than defaulting an empty context (that would silently void the context gate).
    private final @NotNull FrontendAstSideTable<FrontendLambdaIdentity> lambdaIdentities;
    /// Monotonic identity set of GDCC callables proven to be coroutines, i.e. directly containing a
    /// real await (signal/dynamic route) or awaiting a call to another coroutine. Keyed by the
    /// callable's skeleton `LirFunctionDef` — not by AST node — because every downstream consumer
    /// (await coroutine fixed-point, compile-gate position checks, lowering skeleton pass) only ever
    /// holds the `FunctionDef` from a resolved call or the lowering shell. Entries are added during
    /// `EXPR_TYPE` (signal/dynamic awaits) and by the post-suite await coroutine fixed-point pass
    /// (await-of-coroutine-call). The set is only read after suite resolution completes, so the
    /// per-owner export-batch discipline does not apply to it.
    private final @NotNull Set<LirFunctionDef> coroutineFunctions;
    /// Monotonic identity set of lambda owners (`LambdaExpression`) whose bodies directly contain
    /// a real await or await a call to another coroutine.
    /// Keyed by AST identity because the synthetic `_lambda_<n>` shell does not exist during sema;
    /// the lowering function-preparation pass bridges each marked owner to its freshly synthesized
    /// shell (`setCoroutine(true)` + `markCoroutineFunction(shell)` — both are required: the former
    /// is the LIR/backend fact, the latter is the lowering membership source).
    private final @NotNull Set<LambdaExpression> coroutineLambdaOwners;
    /// Transient working list of await expressions whose operand is an exact call: `EXPR_TYPE`
    /// publishes a provisional callee-return result, but later owners can still determine that the
    /// callee is a coroutine. The post-suite fixed point consumes and clears these entries, refines
    /// non-coroutine Signal-call results, preserves Variant dynamic results, and marks only other
    /// hard returns as redundant. Never itself a published fact for lowering.
    private final @NotNull List<FrontendAwaitCallPending> awaitCallPendings;
    /// Declaration provenance index keyed by declaration MODEL object identity (`ClassDef`,
    /// `LirPropertyDef`, `LirFunctionDef`, signal and enum constant/group models). Written only by
    /// the class skeleton when it creates each model from its source declaration; consumed by
    /// snapshot query services to normalize `declarationSite()` model objects back to source
    /// positions. Identity-keyed like the AST side tables, but not Node-keyed, so it uses the
    /// same freezable identity map.
    private final @NotNull FreezableIdentityMap<Object, FrontendDeclarationOrigin> declarationOrigins =
            new FreezableIdentityMap<>();
    private final FrontendAstSideTable<FrontendPropertyAccessorBinding> propertyAccessors = new FrontendAstSideTable<>();
    private final FrontendAstSideTable<LirFunctionDef> ordinaryParentsOfAccessors = new FrontendAstSideTable<>();
    private final FrontendAstSideTable<List<FrontendPropertyAccessorBinding>> accessorsByCallable =
            new FrontendAstSideTable<>();
    /// Compile-time evaluation facts keyed by the `const` declaration AST node. Written by the
    /// class const/enum joint pre-pass (and later by the local-const owner); carries both
    /// `Resolved` payloads and `Rejected` records so downstream owners can tell an invalid
    /// constant from a never-evaluated one without re-running the evaluator.
    private final @NotNull FrontendAstSideTable<Evaluation> constantFacts;
    /// Failed class-`const` recovery mask keyed by owner canonical class name, then by member
    /// name. Produced once by the class skeleton before scope analysis starts and consumed
    /// read-only afterwards (`ClassScope` value lookups and qualified chain reduction), so the
    /// map is replaced as a whole instead of being incrementally mutable.
    private @NotNull Map<String, Map<String, FrontendRejectedClassConstant>> rejectedClassConstants = Map.of();
    /// Set once the owning analysis generation is published inside a snapshot. Volatile because snapshots
    /// are read concurrently off-latch.
    private volatile boolean frozen;

    private FrontendAnalysisData(
            @NotNull FrontendAstSideTable<List<FrontendGdAnnotation>> annotationsByAst,
            @NotNull FrontendAstSideTable<Boolean> skippedSubtreeRoots,
            @NotNull FrontendAstSideTable<Scope> scopesByAst,
            @NotNull FrontendAstSideTable<FrontendBinding> symbolBindings,
            @NotNull FrontendAstSideTable<FrontendExpressionType> expressionTypes,
            @NotNull FrontendAstSideTable<FrontendResolvedMember> resolvedMembers,
            @NotNull FrontendAstSideTable<FrontendResolvedCall> resolvedCalls,
            @NotNull FrontendAstSideTable<GdType> slotTypes,
            @NotNull FrontendAstSideTable<FrontendForIterationPlan> forIterationPlans,
            @NotNull FrontendAstSideTable<FrontendMatchPlan> matchPlans,
            @NotNull FrontendAstSideTable<FrontendTypeTestTarget> typeTestTargets,
            @NotNull FrontendAstSideTable<FrontendContainerLiteralPlan> containerLiteralPlans,
            @NotNull FrontendAstSideTable<FrontendLambdaPlan> lambdaPlans,
            @NotNull FrontendAstSideTable<FrontendLambdaIdentity> lambdaIdentities,
            @NotNull Set<LirFunctionDef> coroutineFunctions,
            @NotNull Set<LambdaExpression> coroutineLambdaOwners,
            @NotNull List<FrontendAwaitCallPending> awaitCallPendings,
            @NotNull FrontendAstSideTable<Evaluation> constantFacts
    ) {
        this.annotationsByAst = Objects.requireNonNull(annotationsByAst, "annotationsByAst must not be null");
        this.skippedSubtreeRoots = Objects.requireNonNull(
                skippedSubtreeRoots,
                "skippedSubtreeRoots must not be null"
        );
        this.scopesByAst = Objects.requireNonNull(scopesByAst, "scopesByAst must not be null");
        this.symbolBindings = Objects.requireNonNull(symbolBindings, "symbolBindings must not be null");
        this.expressionTypes = Objects.requireNonNull(expressionTypes, "expressionTypes must not be null");
        this.resolvedMembers = Objects.requireNonNull(resolvedMembers, "resolvedMembers must not be null");
        this.resolvedCalls = Objects.requireNonNull(resolvedCalls, "resolvedCalls must not be null");
        this.slotTypes = Objects.requireNonNull(
                slotTypes,
                "slotTypes must not be null"
        );
        this.forIterationPlans = Objects.requireNonNull(
                forIterationPlans,
                "forIterationPlans must not be null"
        );
        this.matchPlans = Objects.requireNonNull(matchPlans, "matchPlans must not be null");
        this.typeTestTargets = Objects.requireNonNull(typeTestTargets, "typeTestTargets must not be null");
        this.containerLiteralPlans = Objects.requireNonNull(
                containerLiteralPlans,
                "containerLiteralPlans must not be null"
        );
        this.lambdaPlans = Objects.requireNonNull(lambdaPlans, "lambdaPlans must not be null");
        this.lambdaIdentities = Objects.requireNonNull(lambdaIdentities, "lambdaIdentities must not be null");
        this.coroutineFunctions = Objects.requireNonNull(coroutineFunctions, "coroutineFunctions must not be null");
        this.coroutineLambdaOwners = Objects.requireNonNull(
                coroutineLambdaOwners,
                "coroutineLambdaOwners must not be null"
        );
        this.awaitCallPendings = Objects.requireNonNull(awaitCallPendings, "awaitCallPendings must not be null");
        this.constantFacts = Objects.requireNonNull(constantFacts, "constantFacts must not be null");
    }

    /// Creates an empty analysis data carrier with the full side-table topology already present.
    public static @NotNull FrontendAnalysisData bootstrap() {
        return new FrontendAnalysisData(
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new FrontendAstSideTable<>(),
                new IdentityHashSet<>(),
                new IdentityHashSet<>(),
                new ArrayList<>(),
                new FrontendAstSideTable<>()
        );
    }

    public void updateModuleSkeleton(@NotNull FrontendModuleSkeleton moduleSkeleton) {
        checkWritable();
        this.moduleSkeleton = Objects.requireNonNull(moduleSkeleton, "moduleSkeleton must not be null");
    }

    public void updateDiagnostics(@NotNull DiagnosticSnapshot diagnostics) {
        checkWritable();
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics must not be null");
    }

    public void updateSourceUnits(@NotNull List<FrontendSourceUnit> sourceUnits) {
        checkWritable();
        this.sourceUnits = List.copyOf(Objects.requireNonNull(sourceUnits, "sourceUnits must not be null"));
    }

    public void claimParseRecovery(
            @NotNull FrontendParseRecovery recovery,
            @NotNull FrontendDiagnostic coveringDiagnostic
    ) {
        checkWritable();
        claimedParseRecoveries.put(
                Objects.requireNonNull(recovery, "recovery must not be null"),
                Objects.requireNonNull(coveringDiagnostic, "coveringDiagnostic must not be null")
        );
    }

    public void recordPropagatedFailureOrigin(
            @NotNull Node node,
            @NotNull Node primaryAnchor,
            @Nullable FrontendParseRecovery originRecovery
    ) {
        checkWritable();
        propagatedFailureOrigins.put(node, new FrontendPropagatedFailureOrigin(primaryAnchor, originRecovery));
    }

    /// Permanently closes every mutation channel of this carrier (all side tables, the provenance
    /// index, and every `update*`/`applyPatch`/`mark*`/pending-list method). Invoked when the
    /// generation is published inside a `ModuleAnalysisSnapshot`; afterwards any mutation attempt
    /// throws `IllegalStateException` so a leaked writer fails loudly instead of corrupting
    /// concurrent snapshot readers. Idempotent.
    public void freeze() {
        frozen = true;
        parseRecoveriesByOwner.freeze();
        propagatedFailureOrigins.freeze();
        annotationsByAst.freeze();
        skippedSubtreeRoots.freeze();
        scopesByAst.freeze();
        symbolBindings.freeze();
        expressionTypes.freeze();
        resolvedMembers.freeze();
        resolvedCalls.freeze();
        slotTypes.freeze();
        forIterationPlans.freeze();
        matchPlans.freeze();
        typeTestTargets.freeze();
        containerLiteralPlans.freeze();
        lambdaPlans.freeze();
        lambdaIdentities.freeze();
        declarationOrigins.freeze();
        propertyAccessors.freeze();
        ordinaryParentsOfAccessors.freeze();
        accessorsByCallable.freeze();
        constantFacts.freeze();
    }

    public boolean isFrozen() {
        return frozen;
    }

    private void checkWritable() {
        if (frozen) {
            throw new IllegalStateException(
                    "This analysis data belongs to a published snapshot generation and is frozen"
            );
        }
    }

    public void updateAnnotationsByAst(@NotNull FrontendAstSideTable<List<FrontendGdAnnotation>> annotationsByAst) {
        checkWritable();
        replaceSideTableContents(this.annotationsByAst, annotationsByAst, "annotationsByAst");
    }

    public void updateScopesByAst(@NotNull FrontendAstSideTable<Scope> scopesByAst) {
        checkWritable();
        replaceSideTableContents(this.scopesByAst, scopesByAst, "scopesByAst");
    }

    public void updateSymbolBindings(@NotNull FrontendAstSideTable<FrontendBinding> symbolBindings) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkSymbolBindings(symbolBindings);
        replaceSideTableContents(this.symbolBindings, symbolBindings, "symbolBindings");
    }

    /// Replaces the published expression-fact snapshot in place while preserving the stable table
    /// reference. Callers may publish both expression-root facts and attribute-step facts here.
    public void updateExpressionTypes(@NotNull FrontendAstSideTable<FrontendExpressionType> expressionTypes) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkExpressionTypes(expressionTypes);
        replaceSideTableContents(this.expressionTypes, expressionTypes, "expressionTypes");
    }

    public void updateResolvedMembers(@NotNull FrontendAstSideTable<FrontendResolvedMember> resolvedMembers) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkResolvedMembers(resolvedMembers);
        replaceSideTableContents(this.resolvedMembers, resolvedMembers, "resolvedMembers");
    }

    public void updateResolvedCalls(@NotNull FrontendAstSideTable<FrontendResolvedCall> resolvedCalls) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkResolvedCalls(resolvedCalls);
        replaceSideTableContents(this.resolvedCalls, resolvedCalls, "resolvedCalls");
    }

    public void updateSlotTypes(@NotNull FrontendAstSideTable<GdType> slotTypes) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkSlotTypes(slotTypes);
        replaceSideTableContents(
                this.slotTypes,
                slotTypes,
                "slotTypes"
        );
    }

    public void updateForIterationPlans(@NotNull FrontendAstSideTable<FrontendForIterationPlan> forIterationPlans) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkForIterationPlans(forIterationPlans);
        replaceSideTableContents(this.forIterationPlans, forIterationPlans, "forIterationPlans");
    }

    public void updateMatchPlans(@NotNull FrontendAstSideTable<FrontendMatchPlan> matchPlans) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkMatchPlans(matchPlans);
        replaceSideTableContents(this.matchPlans, matchPlans, "matchPlans");
    }

    public void updateTypeTestTargets(@NotNull FrontendAstSideTable<FrontendTypeTestTarget> typeTestTargets) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkTypeTestTargets(typeTestTargets);
        replaceSideTableContents(this.typeTestTargets, typeTestTargets, "typeTestTargets");
    }

    public void updateContainerLiteralPlans(
            @NotNull FrontendAstSideTable<FrontendContainerLiteralPlan> containerLiteralPlans
    ) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkContainerLiteralPlans(containerLiteralPlans);
        replaceSideTableContents(this.containerLiteralPlans, containerLiteralPlans, "containerLiteralPlans");
    }

    public void updateLambdaPlans(@NotNull FrontendAstSideTable<FrontendLambdaPlan> lambdaPlans) {
        checkWritable();
        FrontendPublishedFactTypeGuard.checkLambdaPlans(lambdaPlans);
        replaceSideTableContents(this.lambdaPlans, lambdaPlans, "lambdaPlans");
    }

    public void updateLambdaIdentities(
            @NotNull FrontendAstSideTable<FrontendLambdaIdentity> lambdaIdentities
    ) {
        checkWritable();
        replaceSideTableContents(this.lambdaIdentities, lambdaIdentities, "lambdaIdentities");
    }

    /// Applies one single-owner patch without replacing any stable side-table reference.
    ///
    /// Conflict checks and local-slot validation are scoped to this patch. Repeated calls, including
    /// calls from `FrontendPatchTransaction`, do not form an atomic unit and do not roll back earlier patches.
    public void applyPatch(@NotNull FrontendOwnerPatch patch) {
        checkWritable();
        var checkedPatch = Objects.requireNonNull(patch, "patch must not be null");
        FrontendPublishedFactTypeGuard.checkOwnerPatch(checkedPatch);
        applyPatchFields(
                checkedPatch.stage(),
                checkedPatch.symbolBindings(),
                checkedPatch.resolvedMembers(),
                checkedPatch.resolvedCalls(),
                checkedPatch.expressionTypes(),
                checkedPatch.slotTypes(),
                checkedPatch.forIterationPlans(),
                checkedPatch.matchPlans(),
                checkedPatch.typeTestTargets(),
                checkedPatch.containerLiteralPlans(),
                checkedPatch.lambdaPlans(),
                checkedPatch.localSlotTypeUpdates(),
                checkedPatch.constantFacts(),
                checkedPatch.constantTypeUpdates()
        );
    }

    private void applyPatchFields(
            @NotNull FrontendSemanticStage stage,
            @NotNull FrontendAstSideTable<FrontendBinding> patchSymbolBindings,
            @NotNull FrontendAstSideTable<FrontendResolvedMember> patchResolvedMembers,
            @NotNull FrontendAstSideTable<FrontendResolvedCall> patchResolvedCalls,
            @NotNull FrontendAstSideTable<FrontendExpressionType> patchExpressionTypes,
            @NotNull FrontendAstSideTable<GdType> patchSlotTypes,
            @NotNull FrontendAstSideTable<FrontendForIterationPlan> patchForIterationPlans,
            @NotNull FrontendAstSideTable<FrontendMatchPlan> patchMatchPlans,
            @NotNull FrontendAstSideTable<FrontendTypeTestTarget> patchTypeTestTargets,
            @NotNull FrontendAstSideTable<FrontendContainerLiteralPlan> patchContainerLiteralPlans,
            @NotNull FrontendAstSideTable<FrontendLambdaPlan> patchLambdaPlans,
            @NotNull List<FrontendLocalSlotTypeUpdate> localSlotTypeUpdates,
            @NotNull FrontendAstSideTable<Evaluation> patchConstantFacts,
            @NotNull List<FrontendConstTypeUpdate> constantTypeUpdates
    ) {
        var validatedLocalSlotUpdates = validateLocalSlotTypeUpdates(stage, localSlotTypeUpdates);
        var validatedConstUpdates = validateConstTypeUpdates(stage, constantTypeUpdates);
        checkPatchConflicts(symbolBindings, patchSymbolBindings, "symbolBindings", FrontendAnalysisData::sameBinding);
        checkPatchConflicts(
                resolvedMembers,
                patchResolvedMembers,
                "resolvedMembers",
                FrontendAnalysisData::sameResolvedMember
        );
        checkPatchConflicts(
                resolvedCalls,
                patchResolvedCalls,
                "resolvedCalls",
                FrontendAnalysisData::sameResolvedCall
        );
        checkPatchConflicts(
                expressionTypes,
                patchExpressionTypes,
                "expressionTypes",
                FrontendAnalysisData::sameExpressionType
        );
        checkPatchConflicts(slotTypes, patchSlotTypes, "slotTypes", FrontendAnalysisData::sameType);
        checkPatchConflicts(
                forIterationPlans,
                patchForIterationPlans,
                "forIterationPlans",
                FrontendForIterationPlan::samePlan
        );
        checkPatchConflicts(
                matchPlans,
                patchMatchPlans,
                "matchPlans",
                FrontendMatchPlan::samePlan
        );
        checkPatchConflicts(
                typeTestTargets,
                patchTypeTestTargets,
                "typeTestTargets",
                FrontendTypeTestTarget::sameTarget
        );
        checkPatchConflicts(
                containerLiteralPlans,
                patchContainerLiteralPlans,
                "containerLiteralPlans",
                FrontendContainerLiteralPlan::samePlan
        );
        checkPatchConflicts(
                lambdaPlans,
                patchLambdaPlans,
                "lambdaPlans",
                FrontendLambdaPlan::samePlan
        );
        checkPatchConflicts(
                constantFacts,
                patchConstantFacts,
                "constantFacts",
                FrontendAnalysisData::sameEvaluation
        );

        mergeSideTable(symbolBindings, patchSymbolBindings);
        mergeSideTable(resolvedMembers, patchResolvedMembers);
        mergeSideTable(resolvedCalls, patchResolvedCalls);
        mergeSideTable(expressionTypes, patchExpressionTypes);
        mergeSideTable(slotTypes, patchSlotTypes);
        mergeSideTable(forIterationPlans, patchForIterationPlans);
        mergeSideTable(matchPlans, patchMatchPlans);
        mergeSideTable(typeTestTargets, patchTypeTestTargets);
        mergeSideTable(containerLiteralPlans, patchContainerLiteralPlans);
        mergeSideTable(lambdaPlans, patchLambdaPlans);
        mergeSideTable(constantFacts, patchConstantFacts);
        for (var validatedUpdate : validatedLocalSlotUpdates) {
            applyLocalSlotTypeUpdate(validatedUpdate);
        }
        for (var validatedUpdate : validatedConstUpdates) {
            applyConstTypeUpdate(validatedUpdate);
        }
    }

    public @NotNull FrontendModuleSkeleton moduleSkeleton() {
        return requirePublished(moduleSkeleton, "moduleSkeleton");
    }

    public @NotNull DiagnosticSnapshot diagnostics() {
        return requirePublished(diagnostics, "diagnostics");
    }

    /// Allows diagnostic restoration before the shared pipeline publishes its first snapshot.
    public @Nullable DiagnosticSnapshot diagnosticsOrNull() {
        return diagnostics;
    }

    public @NotNull List<FrontendSourceUnit> sourceUnits() {
        return requirePublished(sourceUnits, "sourceUnits");
    }

    /// Uses the full source list, including files without skeletons. Hand-built analyses
    /// that did not publish a source list can still use their skeleton relations.
    public @NotNull List<FrontendSourceUnit> effectiveSourceUnits() {
        return sourceUnits != null
                ? sourceUnits
                : moduleSkeleton().sourceClassRelations().stream().map(FrontendSourceClassRelation::unit).toList();
    }

    /// Identity-keyed same-generation parser recoveries. Publishers must put immutable lists.
    public @NotNull FrontendAstSideTable<List<FrontendParseRecovery>> parseRecoveriesByOwner() {
        return parseRecoveriesByOwner;
    }

    /// A read-only identity map of recorded claims, which may not be active in a new manager.
    public @NotNull Map<FrontendParseRecovery, FrontendDiagnostic> claimedParseRecoveries() {
        return claimedParseRecoveriesView;
    }

    public @NotNull FrontendAstSideTable<FrontendPropagatedFailureOrigin> propagatedFailureOrigins() {
        return propagatedFailureOrigins;
    }

    public @NotNull FrontendAstSideTable<List<FrontendGdAnnotation>> annotationsByAst() {
        return annotationsByAst;
    }

    public @NotNull FrontendAstSideTable<Boolean> skippedSubtreeRoots() {
        return skippedSubtreeRoots;
    }

    public @NotNull FrontendAstSideTable<Scope> scopesByAst() {
        return scopesByAst;
    }

    public @NotNull FrontendAstSideTable<FrontendBinding> symbolBindings() {
        return symbolBindings;
    }

    /// Returns the stable published expression-fact table.
    /// Key space note: this table is not `Expression`-only; attribute property/call/subscript steps
    /// are also valid keys when their published facts need a more precise downstream anchor.
    public @NotNull FrontendAstSideTable<FrontendExpressionType> expressionTypes() {
        return expressionTypes;
    }

    public @NotNull FrontendAstSideTable<FrontendResolvedMember> resolvedMembers() {
        return resolvedMembers;
    }

    public @NotNull FrontendAstSideTable<FrontendResolvedCall> resolvedCalls() {
        return resolvedCalls;
    }

    public @NotNull FrontendAstSideTable<GdType> slotTypes() {
        return slotTypes;
    }

    public @NotNull FrontendAstSideTable<FrontendForIterationPlan> forIterationPlans() {
        return forIterationPlans;
    }

    public @NotNull FrontendAstSideTable<FrontendMatchPlan> matchPlans() {
        return matchPlans;
    }

    public @NotNull FrontendAstSideTable<FrontendTypeTestTarget> typeTestTargets() {
        return typeTestTargets;
    }

    public @NotNull FrontendAstSideTable<FrontendContainerLiteralPlan> containerLiteralPlans() {
        return containerLiteralPlans;
    }

    public @NotNull FrontendAstSideTable<FrontendLambdaPlan> lambdaPlans() {
        return lambdaPlans;
    }

    public @NotNull FrontendAstSideTable<FrontendLambdaIdentity> lambdaIdentities() {
        return lambdaIdentities;
    }

    /// Returns the skeleton-owned declaration provenance index (model object identity → source
    /// declaration position). Model objects without an entry have no source position. Frozen
    /// together with the owning generation — every mutation channel closes on `freeze()`.
    public @NotNull Map<Object, FrontendDeclarationOrigin> declarationOrigins() {
        return declarationOrigins;
    }

    /// The declared end, never a derived override. Inline shells live here rather than in the
    /// class method namespace, where source expressions and completions would see them.
    public @Nullable FrontendPropertyAccessorBinding propertyAccessor(@NotNull PropertyAccessor accessor) {
        return propertyAccessors.get(accessor);
    }

    /// All properties implemented by the given source callable, including inherited bindings.
    public @NotNull List<FrontendPropertyAccessorBinding> accessorsFor(@NotNull Node callableOwner) {
        var bindings = accessorsByCallable.get(callableOwner);
        return bindings == null ? List.of() : Collections.unmodifiableList(bindings);
    }

    /// The nearest overridden instance method, only when this override first serves as an accessor.
    public @Nullable LirFunctionDef ordinaryParentOfAccessor(@NotNull Node callableOwner) {
        return ordinaryParentsOfAccessors.get(callableOwner);
    }

    void recordOrdinaryParentOfAccessor(@NotNull Node callableOwner, @NotNull LirFunctionDef parent) {
        checkWritable();
        ordinaryParentsOfAccessors.put(callableOwner, parent);
    }

    void recordPropertyAccessor(@NotNull FrontendPropertyAccessorBinding binding) {
        propertyAccessors.put(binding.accessor(), binding);
        recordAccessorImplementation(binding);
    }

    void recordAccessorImplementation(@NotNull FrontendPropertyAccessorBinding binding) {
        checkWritable();
        var owner = declarationOrigins.get(binding.function()).declarationNode();
        accessorsByCallable.computeIfAbsent(owner, _ -> new ArrayList<>()).add(binding);
    }

    /// Compile-time evaluation facts keyed by `const` declaration AST identity.
    public @NotNull FrontendAstSideTable<Evaluation> constantFacts() {
        return constantFacts;
    }

    /// Read-only view of the failed class-`const` mask (owner canonical name → member name →
    /// rejection record). Empty before the skeleton publishes it.
    public @NotNull Map<String, Map<String, FrontendRejectedClassConstant>> rejectedClassConstants() {
        return rejectedClassConstants;
    }

    /// Replaces the whole failed class-`const` mask with the skeleton's collected generation
    /// data. Called exactly once per analysis generation, right after member filling ends and
    /// before scope analysis starts; the deep unmodifiable copy keeps later readers independent
    /// of the builder's working collections.
    public void publishRejectedClassConstants(
            @NotNull Map<String, Map<String, FrontendRejectedClassConstant>> collected
    ) {
        checkWritable();
        Objects.requireNonNull(collected, "collected must not be null");
        var snapshot = new LinkedHashMap<String, Map<String, FrontendRejectedClassConstant>>(collected.size());
        collected.forEach((ownerName, byName) -> snapshot.put(
                ownerName,
                Collections.unmodifiableMap(new LinkedHashMap<>(byName))
        ));
        rejectedClassConstants = Collections.unmodifiableMap(snapshot);
    }

    /// Read-only view of the coroutine callable set; mutation goes through `markCoroutineFunction`.
    public @NotNull Set<LirFunctionDef> coroutineFunctions() {
        return Collections.unmodifiableSet(coroutineFunctions);
    }

    /// Marks a callable as a coroutine. Idempotent and monotonic; returns true when the marking was
    /// newly added so the await fixed-point pass can detect progress.
    public boolean markCoroutineFunction(@NotNull LirFunctionDef functionDef) {
        checkWritable();
        return coroutineFunctions.add(Objects.requireNonNull(functionDef, "functionDef must not be null"));
    }

    /// Read-only view of the lambda coroutine owner set; mutation goes through
    /// `markCoroutineLambdaOwner` / `markCoroutineOwner`. Consumed by the lowering
    /// function-preparation pass when it synthesizes each lambda shell.
    public @NotNull Set<LambdaExpression> coroutineLambdaOwners() {
        return Collections.unmodifiableSet(coroutineLambdaOwners);
    }

    /// Marks a lambda owner as a coroutine by AST identity. Idempotent and monotonic; returns
    /// true when the marking was newly added so the await fixed-point pass can detect progress.
    public boolean markCoroutineLambdaOwner(@NotNull LambdaExpression lambdaExpression) {
        checkWritable();
        return coroutineLambdaOwners.add(
                Objects.requireNonNull(lambdaExpression, "lambdaExpression must not be null")
        );
    }

    /// Marks an await's enclosing callable owner as a coroutine, dispatching on the owner shape:
    /// named/constructor skeletons join `coroutineFunctions` directly; lambda owners join
    /// `coroutineLambdaOwners` and are bridged to their shell during lowering preparation.
    public boolean markCoroutineOwner(@NotNull FrontendAwaitCoroutineOwner owner) {
        return switch (Objects.requireNonNull(owner, "owner must not be null")) {
            case FrontendAwaitCoroutineOwner.NamedFunction(var function) -> markCoroutineFunction(function);
            case FrontendAwaitCoroutineOwner.Lambda(var lambda) -> markCoroutineLambdaOwner(lambda);
        };
    }

    /// Refines an exact-call await after the post-suite coroutine fixed point. This is required for
    /// a non-coroutine callee returning `Signal`: before the fixed point the result provisionally
    /// has the callee return type, while afterwards it becomes the signal's resume-value type.
    public void refineResolvedAwaitExpressionType(
            @NotNull AwaitExpression awaitExpression,
            @NotNull GdType refinedType
    ) {
        checkWritable();
        var checkedAwait = Objects.requireNonNull(awaitExpression, "awaitExpression must not be null");
        var checkedType = Objects.requireNonNull(refinedType, "refinedType must not be null");
        var current = expressionTypes.get(checkedAwait);
        if (current == null || current.status() != FrontendExpressionTypeStatus.RESOLVED) {
            throw new IllegalStateException(
                    "Await result refinement requires an existing RESOLVED expression fact"
            );
        }
        expressionTypes.put(checkedAwait, FrontendExpressionType.resolved(checkedType));
    }

    /// Working list consumed by the post-suite await coroutine pass; not a stable fact. Mutation
    /// goes through `addAwaitCallPending` / `drainAwaitCallPendings` only.
    public @NotNull List<FrontendAwaitCallPending> awaitCallPendings() {
        return Collections.unmodifiableList(awaitCallPendings);
    }

    /// Returns a snapshot of all recorded await-call pendings and clears the working list; used by
    /// the post-suite fixed-point pass as the single consumer.
    public @NotNull List<FrontendAwaitCallPending> drainAwaitCallPendings() {
        checkWritable();
        var drained = List.copyOf(awaitCallPendings);
        awaitCallPendings.clear();
        return drained;
    }

    public void addAwaitCallPending(@NotNull FrontendAwaitCallPending pending) {
        checkWritable();
        awaitCallPendings.add(Objects.requireNonNull(pending, "pending must not be null"));
    }

    /// Whether the published exact call at `callAnchor` targets a callable already marked as a
    /// coroutine. Pure read over two frozen tables (`resolvedCalls` + `coroutineFunctions`);
    /// non-exact routes and non-`LirFunctionDef` declaration sites can never be GDCC coroutines.
    public boolean isPublishedCoroutineCall(@NotNull Node callAnchor) {
        var publishedCall = resolvedCalls().get(Objects.requireNonNull(callAnchor, "callAnchor must not be null"));
        return publishedCall != null
                && publishedCall.status() == FrontendCallResolutionStatus.RESOLVED
                && publishedCall.declarationSite() instanceof LirFunctionDef calleeFunction
                && coroutineFunctions.contains(calleeFunction);
    }

    /// Refreshes published local bindings after a verified local-slot rewrite.
    ///
    /// This helper intentionally updates only the `resolvedValue` payload. The binding kind, source
    /// name, and declaration identity stay frozen from top binding so downstream phases keep seeing
    /// the same lexical choice while observing the narrowed slot type.
    public void refreshPublishedLocalBindingPayloads(
            @NotNull FrontendLocalSlotTypeUpdate slotTypeUpdate,
            @NotNull ScopeValue updatedValue
    ) {
        checkWritable();
        var checkedUpdate = Objects.requireNonNull(slotTypeUpdate, "slotTypeUpdate must not be null");
        refreshPublishedBindingPayloads(
                checkedUpdate.name(),
                checkedUpdate.declaration(),
                checkedUpdate.type(),
                updatedValue
        );
    }

    /// Shared binding-payload refresh behind the local-slot and constant export paths: every
    /// already-published binding whose `resolvedValue` still points at `declaration` is swapped to
    /// `updatedValue` in place, so use sites never see a type that disagrees with the rewritten
    /// scope slot.
    private void refreshPublishedBindingPayloads(
            @NotNull String name,
            @NotNull Object declaration,
            @NotNull GdType expectedType,
            @NotNull ScopeValue updatedValue
    ) {
        checkWritable();
        var checkedUpdatedValue = Objects.requireNonNull(updatedValue, "updatedValue must not be null");
        if (checkedUpdatedValue.declaration() != declaration) {
            throw patchFailure(
                    "slot refresh resolved a different declaration for '" + name + "'"
            );
        }
        if (!sameType(checkedUpdatedValue.type(), expectedType)) {
            throw patchFailure(
                    "slot refresh resolved an unexpected type for '"
                            + name
                            + "': expected "
                            + expectedType.getTypeName()
                            + ", got "
                            + checkedUpdatedValue.type().getTypeName()
            );
        }
        checkNoCompilerOnlyLeak(
                checkedUpdatedValue.type(),
                "symbolBindings slot payload refresh for '" + name + "'"
        );
        for (var entry : symbolBindings.entrySet()) {
            var binding = entry.getValue();
            var resolvedValue = binding.resolvedValue();
            if (resolvedValue == null || resolvedValue.declaration() != declaration) {
                continue;
            }
            entry.setValue(binding.withResolvedValue(checkedUpdatedValue));
        }
    }

    private <T> @NotNull T requirePublished(@Nullable T value, @NotNull String fieldName) {
        if (value == null) {
            throw new IllegalStateException(fieldName + " has not been published yet");
        }
        return value;
    }

    private @NotNull List<ValidatedLocalSlotTypeUpdate> validateLocalSlotTypeUpdates(
            @NotNull FrontendSemanticStage stage,
            @NotNull List<FrontendLocalSlotTypeUpdate> localSlotTypeUpdates
    ) {
        if (localSlotTypeUpdates.isEmpty()) {
            return List.of();
        }
        // Three disjoint slot-update owners share the Variant->exact rewrite rules:
        // LOCAL_TYPE_STABILIZATION for ordinary `var :=` (VariableDeclaration identity),
        // FOR_ITERATION_RESOLUTION for the for-in iterator (owning ForStatement identity),
        // and MATCH_PATTERN_RESOLUTION for match binds (PatternBindingExpression identity).
        // Every other stage is rejected.
        if (stage != FrontendSemanticStage.LOCAL_TYPE_STABILIZATION
                && stage != FrontendSemanticStage.FOR_ITERATION_RESOLUTION
                && stage != FrontendSemanticStage.MATCH_PATTERN_RESOLUTION) {
            throw patchFailure(
                    "Only LOCAL_TYPE_STABILIZATION, FOR_ITERATION_RESOLUTION, or MATCH_PATTERN_RESOLUTION "
                            + "patches may publish local slot type updates, but got "
                            + stage
            );
        }
        var validatedUpdates = new ArrayList<ValidatedLocalSlotTypeUpdate>(localSlotTypeUpdates.size());
        for (var update : localSlotTypeUpdates) {
            checkSlotUpdateDeclarationDomain(stage, update);
            validatedUpdates.add(validateLocalSlotTypeUpdate(update, validatedUpdates));
        }
        return List.copyOf(validatedUpdates);
    }

    /// Enforces the two disjoint declaration-identity domains at the data boundary: ordinary local
    /// stabilization may only target `VariableDeclaration`, while for-iteration resolution may only
    /// target the owning `ForStatement` iterator. This keeps the two slot-update owners mutually
    /// exclusive even if a future producer misroutes an update.
    private static void checkSlotUpdateDeclarationDomain(
            @NotNull FrontendSemanticStage stage,
            @NotNull FrontendLocalSlotTypeUpdate update
    ) {
        var declaration = update.declaration();
        if (stage == FrontendSemanticStage.FOR_ITERATION_RESOLUTION && !(declaration instanceof ForStatement)) {
            throw patchFailure(
                    "FOR_ITERATION_RESOLUTION slot update must target a ForStatement iterator, but got "
                            + declaration.getClass().getSimpleName()
            );
        }
        if (stage == FrontendSemanticStage.LOCAL_TYPE_STABILIZATION && !(declaration instanceof VariableDeclaration)) {
            throw patchFailure(
                    "LOCAL_TYPE_STABILIZATION slot update must target a VariableDeclaration, but got "
                            + declaration.getClass().getSimpleName()
            );
        }
        if (stage == FrontendSemanticStage.MATCH_PATTERN_RESOLUTION
                && !(declaration instanceof PatternBindingExpression)) {
            throw patchFailure(
                    "MATCH_PATTERN_RESOLUTION slot update must target a PatternBindingExpression, but got "
                            + declaration.getClass().getSimpleName()
            );
        }
    }

    private @NotNull ValidatedLocalSlotTypeUpdate validateLocalSlotTypeUpdate(
            @NotNull FrontendLocalSlotTypeUpdate update,
            @NotNull List<ValidatedLocalSlotTypeUpdate> validatedUpdates
    ) {
        checkNoVoidLocalSlotType(update.type(), update.name());
        checkNoCompilerOnlyLeak(update.type(), "local slot update for '" + update.name() + "'");
        var existingValue = lookupPendingLocalSlotValue(update, validatedUpdates);
        if (existingValue == null) {
            existingValue = requireCurrentLocalSlotValue(update);
        }
        if (existingValue.declaration() != update.declaration()) {
            throw patchFailure(
                    "local slot update targeted a different declaration for '" + update.name() + "'"
            );
        }
        if (sameType(existingValue.type(), update.type())) {
            return new ValidatedLocalSlotTypeUpdate(update, null);
        }
        if (!(existingValue.type() instanceof GdVariantType)) {
            throw patchFailure(
                    "local slot update changed exact type for '"
                            + update.name()
                            + "' from "
                            + existingValue.type().getTypeName()
                            + " to "
                            + update.type().getTypeName()
            );
        }
        return new ValidatedLocalSlotTypeUpdate(
                update,
                new ScopeValue(
                        existingValue.name(),
                        update.type(),
                        existingValue.kind(),
                        existingValue.declaration(),
                        existingValue.constant(),
                        existingValue.writable(),
                        existingValue.staticMember()
                )
        );
    }

    private @Nullable ScopeValue lookupPendingLocalSlotValue(
            @NotNull FrontendLocalSlotTypeUpdate target,
            @NotNull List<ValidatedLocalSlotTypeUpdate> validatedUpdates
    ) {
        for (var i = validatedUpdates.size() - 1; i >= 0; i--) {
            var validatedUpdate = validatedUpdates.get(i);
            var update = validatedUpdate.update();
            if (update.scope() != target.scope()
                    || !update.name().equals(target.name())
                    || update.declaration() != target.declaration()) {
                continue;
            }
            return validatedUpdate.refreshedValue() != null
                    ? validatedUpdate.refreshedValue()
                    : requireCurrentLocalSlotValue(update);
        }
        return null;
    }

    private @NotNull ScopeValue requireCurrentLocalSlotValue(@NotNull FrontendLocalSlotTypeUpdate update) {
        var currentValue = update.scope().resolveValueHere(update.name());
        if (currentValue == null) {
            throw patchFailure("local slot update targeted a missing binding for '" + update.name() + "'");
        }
        if (currentValue.kind() != ScopeValueKind.LOCAL) {
            throw patchFailure("local slot update targeted a non-local binding for '" + update.name() + "'");
        }
        return currentValue;
    }

    private void applyLocalSlotTypeUpdate(@NotNull ValidatedLocalSlotTypeUpdate validatedUpdate) {
        var refreshedValue = validatedUpdate.refreshedValue();
        if (refreshedValue == null) {
            return;
        }
        var update = validatedUpdate.update();
        update.scope().resetLocalType(update.name(), update.declaration(), update.type());
        refreshPublishedLocalBindingPayloads(update, refreshedValue);
    }

    private @NotNull List<ValidatedConstTypeUpdate> validateConstTypeUpdates(
            @NotNull FrontendSemanticStage stage,
            @NotNull List<FrontendConstTypeUpdate> constantTypeUpdates
    ) {
        if (constantTypeUpdates.isEmpty()) {
            return List.of();
        }
        // Constant slot rewrites are owned exclusively by CONST_RESOLUTION and may only target a
        // `VariableDeclaration` identity — the same declaration domain the inventory indexes.
        if (stage != FrontendSemanticStage.CONST_RESOLUTION) {
            throw patchFailure(
                    "Only CONST_RESOLUTION patches may publish constant type updates, but got " + stage
            );
        }
        var validatedUpdates = new ArrayList<ValidatedConstTypeUpdate>(constantTypeUpdates.size());
        for (var update : constantTypeUpdates) {
            if (!(update.declaration() instanceof VariableDeclaration)) {
                throw patchFailure(
                        "CONST_RESOLUTION type update must target a VariableDeclaration, but got "
                                + update.declaration().getClass().getSimpleName()
                );
            }
            validatedUpdates.add(validateConstTypeUpdate(update, validatedUpdates));
        }
        return List.copyOf(validatedUpdates);
    }

    private @NotNull ValidatedConstTypeUpdate validateConstTypeUpdate(
            @NotNull FrontendConstTypeUpdate update,
            @NotNull List<ValidatedConstTypeUpdate> validatedUpdates
    ) {
        checkNoVoidLocalSlotType(update.type(), update.name());
        checkNoCompilerOnlyLeak(update.type(), "constant type update for '" + update.name() + "'");
        var existingValue = lookupPendingConstValue(update, validatedUpdates);
        if (existingValue == null) {
            existingValue = requireCurrentConstValue(update);
        }
        if (existingValue.declaration() != update.declaration()) {
            throw patchFailure(
                    "constant type update targeted a different declaration for '" + update.name() + "'"
            );
        }
        if (sameType(existingValue.type(), update.type())) {
            return new ValidatedConstTypeUpdate(update, null);
        }
        if (!(existingValue.type() instanceof GdVariantType)) {
            throw patchFailure(
                    "constant type update changed exact type for '"
                            + update.name()
                            + "' from "
                            + existingValue.type().getTypeName()
                            + " to "
                            + update.type().getTypeName()
            );
        }
        return new ValidatedConstTypeUpdate(
                update,
                new ScopeValue(
                        existingValue.name(),
                        update.type(),
                        existingValue.kind(),
                        existingValue.declaration(),
                        existingValue.constant(),
                        existingValue.writable(),
                        existingValue.staticMember()
                )
        );
    }

    private @Nullable ScopeValue lookupPendingConstValue(
            @NotNull FrontendConstTypeUpdate target,
            @NotNull List<ValidatedConstTypeUpdate> validatedUpdates
    ) {
        for (var i = validatedUpdates.size() - 1; i >= 0; i--) {
            var validatedUpdate = validatedUpdates.get(i);
            var update = validatedUpdate.update();
            if (update.scope() != target.scope()
                    || !update.name().equals(target.name())
                    || update.declaration() != target.declaration()) {
                continue;
            }
            return validatedUpdate.refreshedValue() != null
                    ? validatedUpdate.refreshedValue()
                    : requireCurrentConstValue(update);
        }
        return null;
    }

    private @NotNull ScopeValue requireCurrentConstValue(@NotNull FrontendConstTypeUpdate update) {
        var currentValue = update.scope().resolveValueHere(update.name());
        if (currentValue == null) {
            throw patchFailure("constant type update targeted a missing binding for '" + update.name() + "'");
        }
        if (currentValue.kind() != ScopeValueKind.CONSTANT) {
            throw patchFailure("constant type update targeted a non-constant binding for '" + update.name() + "'");
        }
        return currentValue;
    }

    /// The single export-time entry that mutates a constant slot: scope rewrite first, then the
    /// same binding-payload refresh local slots use, so already-published use-site bindings keep
    /// observing one consistent resolved value.
    private void applyConstTypeUpdate(@NotNull ValidatedConstTypeUpdate validatedUpdate) {
        var refreshedValue = validatedUpdate.refreshedValue();
        if (refreshedValue == null) {
            return;
        }
        var update = validatedUpdate.update();
        update.scope().resetConstantType(update.name(), update.declaration(), update.type());
        refreshPublishedBindingPayloads(
                update.name(),
                update.declaration(),
                update.type(),
                refreshedValue
        );
    }

    private <V> void checkPatchConflicts(
            @NotNull FrontendAstSideTable<V> stableTable,
            @NotNull FrontendAstSideTable<V> patchTable,
            @NotNull String fieldName,
            @NotNull SameValueChecker<V> sameValueChecker
    ) {
        for (var entry : patchTable.entrySet()) {
            var existingValue = stableTable.get(entry.getKey());
            if (existingValue == null || sameValueChecker.sameValue(existingValue, entry.getValue())) {
                continue;
            }
            throw patchFailure(
                    fieldName
                            + " patch conflicted on "
                            + describeNode(entry.getKey())
            );
        }
    }

    private static <V> void mergeSideTable(
            @NotNull FrontendAstSideTable<V> stableTable,
            @NotNull FrontendAstSideTable<V> patchTable
    ) {
        for (var entry : patchTable.entrySet()) {
            if (!stableTable.containsKey(entry.getKey())) {
                stableTable.put(entry.getKey(), entry.getValue());
            }
        }
    }

    static void checkNoCompilerOnlyLeak(@Nullable GdType type, @NotNull String fieldName) {
        FrontendPublishedFactTypeGuard.checkNoCompilerOnlyLeak(type, fieldName);
    }

    static void checkNoVoidLocalSlotType(@NotNull GdType type, @NotNull String localName) {
        if (type instanceof GdVoidType) {
            throw patchFailure("local slot update for '" + localName + "' must not publish void");
        }
    }

    static boolean sameBinding(@NotNull FrontendBinding first, @NotNull FrontendBinding second) {
        return first.kind() == second.kind()
                && first.symbolName().equals(second.symbolName())
                && first.declarationSite() == second.declarationSite()
                && first.valueAccessStatus() == second.valueAccessStatus()
                && sameScopeValue(first.resolvedValue(), second.resolvedValue());
    }

    static boolean sameResolvedMember(
            @NotNull FrontendResolvedMember first,
            @NotNull FrontendResolvedMember second
    ) {
        return first.bindingKind() == second.bindingKind()
                && first.status() == second.status()
                && first.receiverKind() == second.receiverKind()
                && first.ownerKind() == second.ownerKind()
                && first.declarationSite() == second.declarationSite()
                && first.memberName().equals(second.memberName())
                && sameType(first.receiverType(), second.receiverType())
                && sameType(first.resultType(), second.resultType())
                && Objects.equals(first.detailReason(), second.detailReason());
    }

    static boolean sameResolvedCall(@NotNull FrontendResolvedCall first, @NotNull FrontendResolvedCall second) {
        return first.callKind() == second.callKind()
                && first.status() == second.status()
                && first.receiverKind() == second.receiverKind()
                && first.ownerKind() == second.ownerKind()
                && first.declarationSite() == second.declarationSite()
                && first.callableName().equals(second.callableName())
                && sameType(first.receiverType(), second.receiverType())
                && sameType(first.returnType(), second.returnType())
                && sameTypeList(first.argumentTypes(), second.argumentTypes())
                && sameExactCallableBoundary(first.exactCallableBoundary(), second.exactCallableBoundary())
                && Objects.equals(first.detailReason(), second.detailReason());
    }

    static boolean sameExactCallableBoundary(
            @Nullable FrontendResolvedCall.ExactCallableBoundary first,
            @Nullable FrontendResolvedCall.ExactCallableBoundary second
    ) {
        if (first == null || second == null) {
            return first == second;
        }
        return first.isVararg() == second.isVararg()
                && sameTypeList(first.fixedParameterTypes(), second.fixedParameterTypes());
    }

    static boolean sameExpressionType(
            @NotNull FrontendExpressionType first,
            @NotNull FrontendExpressionType second
    ) {
        return first.status() == second.status()
                && sameType(first.publishedType(), second.publishedType())
                && Objects.equals(first.detailReason(), second.detailReason());
    }

    /// Two constant facts are "the same" only when the whole outcome is equal — `Resolved` values
    /// compare by record equality (frozen payload + type), `Rejected` rows by reason and offending
    /// node identity. A re-published identical fact merges quietly; any divergence is a patch
    /// conflict because two owners must never disagree about one declaration's frozen value.
    static boolean sameEvaluation(@NotNull Evaluation first, @NotNull Evaluation second) {
        return first.equals(second);
    }

    static boolean sameScopeValue(@Nullable ScopeValue first, @Nullable ScopeValue second) {
        if (first == null || second == null) {
            return first == second;
        }
        return first.kind() == second.kind()
                && first.constant() == second.constant()
                && first.writable() == second.writable()
                && first.staticMember() == second.staticMember()
                && first.declaration() == second.declaration()
                && first.name().equals(second.name())
                && sameType(first.type(), second.type());
    }

    static boolean sameTypeList(@NotNull List<GdType> first, @NotNull List<GdType> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (var i = 0; i < first.size(); i++) {
            if (!sameType(first.get(i), second.get(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean sameType(@Nullable GdType first, @Nullable GdType second) {
        if (first == null || second == null) {
            return first == second;
        }
        return first == second
                || (first.getClass() == second.getClass() && first.getTypeName().equals(second.getTypeName()));
    }

    static @NotNull String describeNode(@NotNull Node node) {
        return node.getClass().getSimpleName();
    }

    static @NotNull FrontendAnalysisPatchException patchFailure(@NotNull String message) {
        return new FrontendAnalysisPatchException(message);
    }

    private static <V> void replaceSideTableContents(
            @NotNull FrontendAstSideTable<V> target,
            @NotNull FrontendAstSideTable<? extends V> source,
            @NotNull String fieldName
    ) {
        Objects.requireNonNull(target, "target must not be null");
        Objects.requireNonNull(fieldName, "fieldName must not be null");
        if (target == Objects.requireNonNull(source, fieldName + " must not be null")) {
            return;
        }
        target.clear();
        target.putAll(source);
    }

    @FunctionalInterface
    private interface SameValueChecker<V> {
        boolean sameValue(@NotNull V first, @NotNull V second);
    }

    /// Origin of a propagated failure, for reporting once at the primary anchor.
    ///
    /// @param primaryAnchor  AST node that owns the failure rather than inheriting it
    /// @param originRecovery parser recovery causing the failure, if any
    public record FrontendPropagatedFailureOrigin(
            @NotNull Node primaryAnchor,
            @Nullable FrontendParseRecovery originRecovery
    ) {
        public FrontendPropagatedFailureOrigin {
            Objects.requireNonNull(primaryAnchor, "primaryAnchor must not be null");
        }
    }

    private record ValidatedLocalSlotTypeUpdate(
            @NotNull FrontendLocalSlotTypeUpdate update,
            @Nullable ScopeValue refreshedValue
    ) {
        private ValidatedLocalSlotTypeUpdate {
            Objects.requireNonNull(update, "update must not be null");
        }
    }

    private record ValidatedConstTypeUpdate(
            @NotNull FrontendConstTypeUpdate update,
            @Nullable ScopeValue refreshedValue
    ) {
        private ValidatedConstTypeUpdate {
            Objects.requireNonNull(update, "update must not be null");
        }
    }
}
