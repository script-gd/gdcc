package gd.script.gdcc.frontend.lowering.pass.body;

import gd.script.gdcc.frontend.lowering.FrontendPropertyAccess;
import gd.script.gdcc.frontend.lowering.FrontendWritableTypeWritebackSupport;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.util.StringUtil;
import dev.superice.gdparser.frontend.ast.Node;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Shared frontend-only lowering support for writable access routes.
///
/// This class is the single body-lowering core for "mutate some inner writable place, then maybe
/// write the updated carrier back into outer owners". The same mechanical workflow is needed by:
/// - assignment targets
/// - compound-assignment read/modify/write routes
/// - mutating call receivers that need post-call writeback
///
/// The support deliberately consumes only a frozen `FrontendWritableAccessChain`. It does not own:
/// - semantic analysis
/// - AST child evaluation
/// - CFG item publication
/// - call/assignment legality decisions
///
/// Once a caller constructs the chain, this support must treat it as the only truth source and stay
/// out of AST replay. Assignment and call lowering share one walk, gating each `Variant` carrier
/// at runtime while resolving known carrier types inline.
final class FrontendWritableRouteSupport {
    private FrontendWritableRouteSupport() {
    }

    private static FrontendWritableTypeWritebackSupport.@NotNull WritebackRouteProvenance provenanceOfCommitStep(
            @NotNull FrontendWritableCommitStep step,
            @NotNull ReverseCommitRouteOrigin origin
    ) {
        var engineProperty = origin == ReverseCommitRouteOrigin.ASSIGNMENT
                ? FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.GENERIC
                : FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.ENGINE_PROPERTY_CALL;
        return switch (step) {
            case DirectSlotCommitStep _ -> FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.DIRECT_SLOT;
            case StaticPropertyCommitStep _ -> FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.STATIC_PROPERTY;
            case InstancePropertyCommitStep property -> property.engineProperty()
                    ? engineProperty : FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.SCRIPT_PROPERTY;
            case DynamicPropertyCommitStep property -> property.enginePackedType() != null
                    ? engineProperty : FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.DYNAMIC_PROPERTY;
            case SubscriptCommitStep _ ->
                    FrontendWritableTypeWritebackSupport.WritebackRouteProvenance.CONTAINER_ELEMENT;
        };
    }

    /// A named load uses a Variant slot even for a statically known engine Packed array.
    /// Only that specific property layer must preserve the getter's detached copy on assignment.
    private static @NotNull GdType carrierType(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull FrontendWritableCommitStep step,
            @NotNull String slot
    ) {
        if (step instanceof DynamicPropertyCommitStep property && property.enginePackedType() != null) {
            return property.enginePackedType();
        }
        return session.requireFunctionVariableType(slot);
    }

    static @NotNull String materializeLeafRead(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull String purpose
    ) {
        Objects.requireNonNull(session, "session must not be null");
        Objects.requireNonNull(block, "block must not be null");
        var actualChain = Objects.requireNonNull(chain, "chain must not be null");
        var actualPurpose = StringUtil.requireNonBlank(purpose, "purpose");
        return materializeLeafReadInto(
                session,
                block,
                actualChain,
                session.allocateWritableRouteTemp(actualPurpose + "_leaf", actualChain.leaf().valueType())
        );
    }

    static @NotNull String materializeLeafReadInto(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull String resultSlotId
    ) {
        Objects.requireNonNull(session, "session must not be null");
        Objects.requireNonNull(block, "block must not be null");
        var actualChain = Objects.requireNonNull(chain, "chain must not be null");
        var actualResultSlotId = StringUtil.requireNonBlank(resultSlotId, "resultSlotId");
        return switch (actualChain.leaf()) {
            case DirectSlotLeaf leaf -> leaf.slotId();
            case InstancePropertyLeaf leaf -> {
                session.emitAssertObjectLiveIfNeeded(block, leaf.receiverSlotId());
                block.appendNonTerminatorInstruction(LoadPropertyInsn.lir(
                        actualResultSlotId,
                        leaf.propertyName(),
                        leaf.receiverSlotId(),
                        leaf.access().readMode()
                ));
                yield actualResultSlotId;
            }
            case DynamicPropertyLeaf leaf -> {
                var scratch = materializeVariantNamedMemberReceiver(
                        session,
                        block,
                        leaf.receiverSlotId(),
                        leaf.receiverType(),
                        leaf.propertyName(),
                        "dynamic_leaf_read"
                );
                block.appendNonTerminatorInstruction(VariantGetNamedInsn.lir(
                        actualResultSlotId,
                        scratch.receiverVariantSlotId(),
                        scratch.nameSlotId()
                ));
                yield actualResultSlotId;
            }
            case StaticPropertyLeaf leaf -> {
                block.appendNonTerminatorInstruction(LoadStaticInsn.lir(
                        actualResultSlotId,
                        leaf.receiverTypeName(),
                        leaf.propertyName(),
                        leaf.access().readMode()
                ));
                yield actualResultSlotId;
            }
            case SubscriptLeaf leaf -> {
                materializeSubscriptLeafReadInto(session, block, actualChain, leaf, actualResultSlotId);
                yield actualResultSlotId;
            }
        };
    }

    /// Writes one already-materialized value into the leaf described by `chain`.
    ///
    /// The returned slot id is the carrier that now contains the mutated leaf owner and therefore
    /// must be used for any following reverse-commit steps.
    static @NotNull String writeLeaf(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull String writtenValueSlotId
    ) {
        Objects.requireNonNull(session, "session must not be null");
        Objects.requireNonNull(block, "block must not be null");
        var actualChain = Objects.requireNonNull(chain, "chain must not be null");
        var actualWrittenValueSlotId = StringUtil.requireNonBlank(writtenValueSlotId, "writtenValueSlotId");
        return switch (actualChain.leaf()) {
            case DirectSlotLeaf leaf -> {
                block.appendNonTerminatorInstruction(AssignInsn.lir(leaf.slotId(), actualWrittenValueSlotId));
                yield leaf.slotId();
            }
            case InstancePropertyLeaf leaf -> {
                session.emitAssertObjectLiveIfNeeded(block, leaf.receiverSlotId());
                block.appendNonTerminatorInstruction(StorePropertyInsn.lir(
                        leaf.propertyName(),
                        leaf.receiverSlotId(),
                        actualWrittenValueSlotId,
                        leaf.access().writeMode()
                ));
                yield leaf.receiverSlotId();
            }
            case DynamicPropertyLeaf leaf -> {
                var scratch = materializeVariantNamedMemberReceiver(
                        session,
                        block,
                        leaf.receiverSlotId(),
                        leaf.receiverType(),
                        leaf.propertyName(),
                        "dynamic_leaf_write"
                );
                block.appendNonTerminatorInstruction(VariantSetNamedInsn.lir(
                        scratch.receiverVariantSlotId(),
                        scratch.nameSlotId(),
                        actualWrittenValueSlotId
                ));
                yield leaf.receiverSlotId();
            }
            case StaticPropertyLeaf leaf -> {
                block.appendNonTerminatorInstruction(StoreStaticInsn.lir(
                        leaf.receiverTypeName(),
                        leaf.propertyName(),
                        actualWrittenValueSlotId,
                        leaf.access().writeMode()
                ));
                yield actualWrittenValueSlotId;
            }
            case SubscriptLeaf leaf -> writeSubscriptLeaf(session, block, actualChain, leaf, actualWrittenValueSlotId);
        };
    }

    /// Walks reverse-commit steps from inner to outer owner, inserting runtime gate branches when
    /// the current carrier is statically `Variant`.
    ///
    /// - statically known shared/reference carriers still use
    ///   `FrontendWritableTypeWritebackSupport.requiresReverseCommitForCarrierType(...)` as the fast
    ///   path and skip the current layer without emitting any runtime branch
    /// - statically known value-semantic carriers still apply inline in the current block
    /// - only `Variant` carriers ask the caller to emit a runtime bool condition
    ///
    /// Origin matters only on a known engine Packed property. An element commit and
    /// its owner property are independent decisions, even on a single source subscript.
    ///
    /// The returned block is the continuation block that outer lowering should keep appending to.
    /// It may be the original `block` when no runtime branch was needed, or the last synthetic
    /// post-gate block when one or more per-layer `GoIfInsn` regions were materialized.
    static @NotNull LirBasicBlock reverseCommitWithRuntimeGate(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull String writtenBackValueSlotId,
            @NotNull ReverseCommitRuntimeGateEmitter runtimeGateEmitter,
            @NotNull ReverseCommitRouteOrigin routeOrigin
    ) {
        Objects.requireNonNull(session, "session must not be null");
        var currentBlock = Objects.requireNonNull(block, "block must not be null");
        var actualChain = Objects.requireNonNull(chain, "chain must not be null");
        var currentCarrierSlotId = StringUtil.requireNonBlank(writtenBackValueSlotId, "writtenBackValueSlotId");
        var actualRuntimeGateEmitter = Objects.requireNonNull(
                runtimeGateEmitter,
                "runtimeGateEmitter must not be null"
        );
        Objects.requireNonNull(routeOrigin, "routeOrigin must not be null");
        var reverseCommitSteps = actualChain.reverseCommitSteps();
        for (var index = reverseCommitSteps.size() - 1; index >= 0; index--) {
            var step = reverseCommitSteps.get(index);
            var terminalStep = index == 0;
            var currentCarrierType = carrierType(session, step, currentCarrierSlotId);
            if (!requiresRuntimeWritebackGate(currentCarrierType)) {
                var provenance = provenanceOfCommitStep(step, routeOrigin);
                if (!FrontendWritableTypeWritebackSupport.requiresReverseCommitForCarrierType(currentCarrierType, provenance)) {
                    currentCarrierSlotId = nextOuterCarrierSlotId(step, currentCarrierSlotId, terminalStep);
                    continue;
                }
                var appliedStep = prepareAssignmentCommit(
                        session, currentBlock, reverseCommitSteps, index, currentCarrierSlotId, routeOrigin
                );
                currentCarrierSlotId = appendReverseCommitStep(
                        session, currentBlock, actualChain, appliedStep, currentCarrierSlotId, terminalStep
                );
                continue;
            }
            var gateConditionSlotId = StringUtil.requireNonBlank(
                    actualRuntimeGateEmitter.emitShouldApplyCondition(
                            session,
                            currentBlock,
                            step,
                            currentCarrierSlotId
                    ),
                    "gateConditionSlotId"
            );
            var applyBlock = session.createWritableRouteBlock("reverse_commit_apply");
            var skipBlock = session.createWritableRouteBlock("reverse_commit_skip");
            var continueBlock = session.createWritableRouteBlock("reverse_commit_continue");
            currentBlock.setTerminator(GoIfInsn.lir(gateConditionSlotId, applyBlock.id(), skipBlock.id()));
            var nextCarrierSlotId = nextOuterCarrierSlotId(step, currentCarrierSlotId, terminalStep);
            var appliedStep = prepareAssignmentCommit(
                    session, applyBlock, reverseCommitSteps, index, currentCarrierSlotId, routeOrigin
            );
            var appliedCarrierSlotId = appendReverseCommitStep(
                    session,
                    applyBlock,
                    actualChain,
                    appliedStep,
                    currentCarrierSlotId,
                    terminalStep
            );
            if (appliedStep != step) {
                // Only the applying arm refreshed the field. Promote the frozen owner on
                // the skipped arm so the outer gate still sees a defined carrier.
                skipBlock.appendNonTerminatorInstruction(AssignInsn.lir(appliedCarrierSlotId, nextCarrierSlotId));
                nextCarrierSlotId = appliedCarrierSlotId;
            } else if (!appliedCarrierSlotId.equals(nextCarrierSlotId)) {
                throw new IllegalStateException(
                        "Runtime-gated reverse commit requires applied and skipped carrier promotion to agree, but step "
                                + step.getClass().getSimpleName()
                                + " produced '"
                                + appliedCarrierSlotId
                                + "' vs '"
                                + nextCarrierSlotId
                                + "'"
                );
            }
            applyBlock.setTerminator(GotoInsn.lir(continueBlock.id()));
            skipBlock.setTerminator(GotoInsn.lir(continueBlock.id()));
            currentBlock = continueBlock;
            currentCarrierSlotId = nextCarrierSlotId;
        }
        return currentBlock;
    }

    private static void materializeSubscriptLeafReadInto(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull SubscriptLeaf leaf,
            @NotNull String resultSlotId
    ) {
        var key = materializeSubscriptKey(session, block, chain, leaf.keySlotId(), leaf.keyType(),
                leaf.receiverType(), "subscript_read_key");
        FrontendSubscriptInsnSupport.appendLoad(block, resultSlotId, leaf.baseSlotId(), key.slotId(), key.accessKind());
    }

    private static @NotNull String writeSubscriptLeaf(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull SubscriptLeaf leaf,
            @NotNull String writtenValueSlotId
    ) {
        var key = materializeSubscriptKey(session, block, chain, leaf.keySlotId(), leaf.keyType(),
                leaf.receiverType(), "subscript_write_key");
        FrontendSubscriptInsnSupport.appendStore(block, leaf.baseSlotId(), key.slotId(), writtenValueSlotId, key.accessKind());
        return leaf.baseSlotId();
    }

    /// For t.origin.x += rhs(), origin is a snapshot. Only a live assignment root uses the
    /// current t as its destination; a setter must receive the original t with origin updated.
    /// Refresh only on the applying path, without re-evaluating intermediate values or keys.
    private static @NotNull FrontendWritableCommitStep prepareAssignmentCommit(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull List<FrontendWritableCommitStep> steps,
            int index,
            @NotNull String carrier,
            @NotNull ReverseCommitRouteOrigin origin
    ) {
        var step = steps.get(index);
        if (origin != ReverseCommitRouteOrigin.ASSIGNMENT || index != 1
                || !(steps.getFirst() instanceof InstancePropertyCommitStep field) || !field.access().liveAssignmentRoot()) {
            return step;
        }
        var owner = nextOuterCarrierSlotId(step, carrier, false);
        var live = session.allocateWritableRouteTemp("live_field", session.requireFunctionVariableType(owner));
        block.appendNonTerminatorInstruction(LoadPropertyInsn.lir(
                live, field.propertyName(), field.receiverSlotId(), field.access().readMode()));
        return switch (step) {
            case InstancePropertyCommitStep property -> new InstancePropertyCommitStep(
                    live, property.propertyName(), property.engineProperty(), property.access());
            case DynamicPropertyCommitStep property -> new DynamicPropertyCommitStep(
                    live, property.receiverType(), property.propertyName(), property.enginePackedType());
            case SubscriptCommitStep subscript -> new SubscriptCommitStep(
                    live, subscript.receiverType(), subscript.keySlotId(), subscript.keyType());
            default -> throw new IllegalStateException("A bare field can only own a property or a subscript");
        };
    }

    /// Emits one reverse-commit step and returns the next outer owner carrier.
    ///
    /// Multi-step routes such as `self.items[i].x += 1` require this explicit carrier threading:
    /// - writing `x` yields the mutated `element`
    /// - committing `items[i]` yields the mutated `items`
    /// - committing `self.items` then observes that updated `items` carrier
    ///
    /// Reusing the original leaf carrier for every step would silently corrupt outer writeback.
    /// Skipping one step also does not terminate the walk: Godot emits one `JUMP_IF_SHARED` region per
    /// layer, so a skipped inner writeback still promotes the carrier to the next outer owner.
    private static @NotNull String appendReverseCommitStep(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull FrontendWritableCommitStep step,
            @NotNull String writtenBackValueSlotId,
            boolean terminalStep
    ) {
        return switch (step) {
            case DirectSlotCommitStep slotStep -> {
                // The direct slot owns no outer owner, so the writeback is always terminal:
                // `$local = mutated_temp` shares the already-detached value-semantic buffer
                // (refcount churn only) and reference carriers are filtered out by the gate.
                block.appendNonTerminatorInstruction(AssignInsn.lir(slotStep.slotId(), writtenBackValueSlotId));
                yield nextOuterCarrierSlotId(slotStep, writtenBackValueSlotId, terminalStep);
            }
            case InstancePropertyCommitStep propertyStep -> {
                session.emitAssertObjectLiveIfNeeded(block, propertyStep.receiverSlotId());
                block.appendNonTerminatorInstruction(StorePropertyInsn.lir(
                        propertyStep.propertyName(),
                        propertyStep.receiverSlotId(),
                        writtenBackValueSlotId,
                        propertyStep.access().writeMode()
                ));
                yield nextOuterCarrierSlotId(propertyStep, writtenBackValueSlotId, terminalStep);
            }
            case DynamicPropertyCommitStep propertyStep -> {
                var scratch = materializeVariantNamedMemberReceiver(
                        session,
                        block,
                        propertyStep.receiverSlotId(),
                        propertyStep.receiverType(),
                        propertyStep.propertyName(),
                        "dynamic_reverse_commit"
                );
                block.appendNonTerminatorInstruction(VariantSetNamedInsn.lir(
                        scratch.receiverVariantSlotId(),
                        scratch.nameSlotId(),
                        writtenBackValueSlotId
                ));
                yield nextOuterCarrierSlotId(propertyStep, writtenBackValueSlotId, terminalStep);
            }
            case StaticPropertyCommitStep propertyStep -> {
                if (!terminalStep) {
                    throw new IllegalStateException(
                            "StaticPropertyCommitStep must be terminal in reverse commit, but outer steps still remain"
                    );
                }
                block.appendNonTerminatorInstruction(StoreStaticInsn.lir(
                        propertyStep.receiverTypeName(),
                        propertyStep.propertyName(),
                        writtenBackValueSlotId,
                        propertyStep.access().writeMode()
                ));
                yield writtenBackValueSlotId;
            }
            case SubscriptCommitStep subscript -> {
                var key = materializeSubscriptKey(session, block, chain, subscript.keySlotId(),
                        subscript.keyType(), subscript.receiverType(), "subscript_commit_key");
                FrontendSubscriptInsnSupport.appendStore(
                        block, subscript.baseSlotId(), key.slotId(), writtenBackValueSlotId, key.accessKind()
                );
                yield subscript.baseSlotId();
            }
        };
    }

    /// Reuses one materialized key/index slot across leaf read/write and reverse commit for the same
    /// frozen subscript route. This keeps `base[key].mutate()` from casting or unpacking `key` twice.
    ///
    /// `materializedSubscriptKeys` lives on the access chain, so it can only reuse keys materialized
    /// inside the same leaf/writeback lowering operation. Standalone subscript reads still materialize
    /// independently, which is important because they do not share a reverse-commit chain.
    private static @NotNull MaterializedSubscriptKey materializeSubscriptKey(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull FrontendWritableAccessChain chain,
            @NotNull String sourceKeySlotId,
            @NotNull GdType sourceKeyType,
            @NotNull GdType receiverType,
            @NotNull String boundaryUse
    ) {
        var cacheKey = new SubscriptMaterializationKey(
                sourceKeySlotId,
                sourceKeyType,
                receiverType
        );
        var cached = chain.materializedSubscriptKeys().get(cacheKey);
        if (cached != null) {
            return cached;
        }
        var materialized = session.materializeSubscriptKey(
                block,
                sourceKeySlotId,
                sourceKeyType,
                receiverType,
                boundaryUse
        );
        chain.materializedSubscriptKeys().put(cacheKey, materialized);
        return materialized;
    }

    /// Computes the carrier visible to the next outer reverse-commit layer.
    ///
    /// This helper is shared by both the applied and skipped-step paths so gate semantics stay
    /// isomorphic to Godot: `JUMP_IF_SHARED` skips only the current layer's writeback block, but the
    /// compiler still promotes `assigned = info.base` before continuing with outer layers.
    private static @NotNull String nextOuterCarrierSlotId(
            @NotNull FrontendWritableCommitStep step,
            @NotNull String writtenBackValueSlotId,
            boolean terminalStep
    ) {
        return switch (step) {
            case DirectSlotCommitStep slotStep -> slotStep.slotId();
            case InstancePropertyCommitStep propertyStep -> propertyStep.receiverSlotId();
            case DynamicPropertyCommitStep propertyStep -> propertyStep.receiverSlotId();
            case StaticPropertyCommitStep _ -> {
                if (!terminalStep) {
                    throw new IllegalStateException(
                            "StaticPropertyCommitStep must be terminal in reverse commit, but outer steps still remain"
                    );
                }
                yield writtenBackValueSlotId;
            }
            case SubscriptCommitStep subscript -> subscript.baseSlotId();
        };
    }

    /// Materializes the receiver side of a Variant named member route.
    ///
    /// This is shared by true `DYNAMIC member` property routes and by attribute-subscript named-base
    /// routes such as `receiver.member[key]`. The latter still needs the same Object-to-Variant pack
    /// before `VariantGetNamedInsn` / `VariantSetNamedInsn`; the subscript's effective receiver only
    /// becomes `Variant` after this named base has been read.
    private static @NotNull VariantNamedMemberScratch materializeVariantNamedMemberReceiver(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull LirBasicBlock block,
            @NotNull String receiverSlotId,
            @NotNull GdType receiverType,
            @NotNull String memberName,
            @NotNull String purpose
    ) {
        if (!(receiverType instanceof GdVariantType) && !(receiverType instanceof GdObjectType)) {
            throw new IllegalStateException(
                    "Variant named member route requires Variant or Object-family receiver, but got "
                            + receiverType.getTypeName()
            );
        }
        var receiverVariantSlotId = session.materializeFrontendBoundaryValue(
                block,
                StringUtil.requireNonBlank(receiverSlotId, "receiverSlotId"),
                receiverType,
                GdVariantType.VARIANT,
                purpose + "_receiver"
        );
        var nameSlotId = session.allocateWritableRouteTemp(purpose + "_name", GdStringNameType.STRING_NAME);
        block.appendNonTerminatorInstruction(LiteralStringNameInsn.lir(
                nameSlotId,
                StringUtil.requireNonBlank(memberName, "memberName")
        ));
        return new VariantNamedMemberScratch(receiverVariantSlotId, nameSlotId);
    }

    /// The dynamic gate path only needs runtime branching for carriers whose writeback requirement
    /// cannot be decided from the static family alone.
    ///
    /// At the moment that means `Variant` and only `Variant`: shared/reference families are skipped
    /// by `FrontendWritableTypeWritebackSupport.requiresReverseCommitForCarrierType(...)`, while
    /// concrete value-semantic families apply inline with no extra branch. The runtime helper is
    /// therefore a narrow completion of the static rule rather than a second, unrelated writeback
    /// policy.
    private static boolean requiresRuntimeWritebackGate(@NotNull GdType currentCarrierType) {
        return Objects.requireNonNull(currentCarrierType, "currentCarrierType must not be null") instanceof GdVariantType;
    }

    /// A known engine Packed property retains its detached copy only for assignments.
    enum ReverseCommitRouteOrigin {
        MUTATING_CALL,
        ASSIGNMENT
    }

    @FunctionalInterface
    interface ReverseCommitRuntimeGateEmitter {
        /// Emits one bool condition into `block` for a runtime-open carrier and returns the slot id
        /// consumed by the per-layer `GoIfInsn`.
        ///
        /// The emitter is intentionally narrow:
        /// - it answers only the runtime-open branch (`Variant` today)
        /// - it does not own carrier threading or reverse-commit structure
        /// - it must not reopen AST or re-decide whether outer layers exist
        ///
        /// This keeps the shared support as the owner of the writeback walk while leaving the
        /// actual bool materialization open to future helper calls such as
        /// `gdcc_variant_requires_writeback(...)`.
        @NotNull String emitShouldApplyCondition(
                @NotNull FrontendBodyLoweringSession session,
                @NotNull LirBasicBlock block,
                @NotNull FrontendWritableCommitStep step,
                @NotNull String currentCarrierSlotId
        );
    }

    /// One writable route frozen for body lowering.
    ///
    /// The route intentionally splits into three layers:
    /// - `root`: where this writable chain originates conceptually
    /// - `leaf`: the concrete place that this lowering step reads or mutates directly
    /// - `reverseCommitSteps`: how the mutated leaf value must be written back into outer owners
    ///
    /// This split is the core design choice of the shared support. Assignment targets, subscript
    /// writes, and mutating-receiver calls all need the same workflow:
    /// 1. materialize the current leaf value
    /// 2. mutate that leaf
    /// 3. walk outward and commit the new value back into enclosing owners
    ///
    /// If these three concerns were collapsed into one flat structure, the support would have to
    /// re-derive "what is the real leaf?" and "what still needs writeback?" on every call site.
    /// Keeping them explicit makes the lowering contract mechanical and prevents ad-hoc writeback
    /// patches from growing separately in assignment and call paths.
    record FrontendWritableAccessChain(
            @NotNull Node routeAnchor,
            @NotNull FrontendWritableRoot root,
            @NotNull FrontendWritableLeaf leaf,
            @NotNull List<FrontendWritableCommitStep> reverseCommitSteps,
            @NotNull Map<SubscriptMaterializationKey, MaterializedSubscriptKey> materializedSubscriptKeys
    ) {
        FrontendWritableAccessChain(
                @NotNull Node routeAnchor,
                @NotNull FrontendWritableRoot root,
                @NotNull FrontendWritableLeaf leaf,
                @NotNull List<FrontendWritableCommitStep> reverseCommitSteps
        ) {
            this(routeAnchor, root, leaf, reverseCommitSteps, new HashMap<>());
        }

        FrontendWritableAccessChain {
            Objects.requireNonNull(routeAnchor, "routeAnchor must not be null");
            Objects.requireNonNull(root, "root must not be null");
            Objects.requireNonNull(leaf, "leaf must not be null");
            reverseCommitSteps = List.copyOf(Objects.requireNonNull(
                    reverseCommitSteps,
                    "reverseCommitSteps must not be null"
            ));
            reverseCommitSteps.forEach(step -> Objects.requireNonNull(step, "reverseCommitSteps must not contain null"));
            materializedSubscriptKeys = new HashMap<>(Objects.requireNonNull(
                    materializedSubscriptKeys,
                    "materializedSubscriptKeys must not be null"
            ));
        }
    }

    private record SubscriptMaterializationKey(
            @NotNull String sourceKeySlotId,
            @NotNull GdType sourceKeyType,
            @NotNull GdType receiverType
    ) {
        private SubscriptMaterializationKey {
            sourceKeySlotId = StringUtil.requireNonBlank(sourceKeySlotId, "sourceKeySlotId");
            Objects.requireNonNull(sourceKeyType, "sourceKeyType must not be null");
            Objects.requireNonNull(receiverType, "receiverType must not be null");
        }
    }

    /// Describes the conceptual owner at which a writable route starts.
    ///
    /// `FrontendWritableRoot` is deliberately *not* the same thing as the leaf:
    /// - the root answers "what object/slot/type does this route belong to?"
    /// - the leaf answers "what exact place do we read/write right now?"
    ///
    /// Examples:
    /// - `values[i] = rhs`
    ///   - root: the slot holding `values`
    ///   - leaf: the indexed element `values[i]`
    /// - `self.payloads[i] = rhs`
    ///   - root: the outer receiver/property route rooted at `self`
    ///   - leaf: the indexed element inside `self.payloads`
    ///
    /// The support currently does not use `root` to emit instructions directly. It exists so the
    /// route still carries provenance even when the leaf is several levels away from the original
    /// owner. That provenance becomes important for diagnostics, invariants, and future CFG-payload
    /// publication where lowering must consume a frozen route instead of reconstructing intent.
    record FrontendWritableRoot(
            @NotNull String description,
            @Nullable String slotIdOrNull,
            @NotNull GdType type
    ) {
        FrontendWritableRoot {
            description = StringUtil.requireNonBlank(description, "description");
            if (slotIdOrNull != null) {
                slotIdOrNull = StringUtil.requireNonBlank(slotIdOrNull, "slotIdOrNull");
            }
            Objects.requireNonNull(type, "type must not be null");
        }
    }

    /// The concrete writable/readable place that this lowering step touches directly.
    ///
    /// `FrontendWritableLeaf` is the pivot between "read current value" and "commit new value":
    /// - `materializeLeafRead*` looks only at the leaf to load the current value
    /// - `writeLeaf` looks only at the leaf to perform the direct mutation/store
    ///
    /// Reverse commit intentionally does *not* inspect the leaf again. Once the leaf write returns a
    /// mutated carrier slot, the remaining work is described only by `FrontendWritableCommitStep`.
    ///
    /// This separation prevents a common source of drift: if the support had to infer reverse
    /// writeback from the leaf shape, then attribute-subscript and future mutating-call cases would
    /// gradually accumulate special-case logic in multiple places.
    sealed interface FrontendWritableLeaf permits
            DirectSlotLeaf,
            InstancePropertyLeaf,
            DynamicPropertyLeaf,
            StaticPropertyLeaf,
            SubscriptLeaf {
        @NotNull GdType valueType();
    }

    /// A leaf that is already a stable slot.
    ///
    /// No extra read materialization is needed here: the current leaf value already lives in
    /// `slotId`, and writing the leaf is just `AssignInsn(slotId, newValue)`.
    record DirectSlotLeaf(
            @NotNull String slotId,
            @NotNull GdType valueType
    ) implements FrontendWritableLeaf {
        DirectSlotLeaf {
            slotId = StringUtil.requireNonBlank(slotId, "slotId");
            Objects.requireNonNull(valueType, "valueType must not be null");
        }
    }

    /// A leaf addressed as `receiver.property`.
    ///
    /// The leaf read is `LoadPropertyInsn`, the leaf write is `StorePropertyInsn`, and the mutated
    /// carrier after a write is the receiver slot because the receiver remains the owner that may
    /// still need outer reverse-commit steps.
    record InstancePropertyLeaf(
            @NotNull String receiverSlotId,
            @NotNull String propertyName,
            @NotNull GdType valueType,
            @NotNull FrontendPropertyAccess access
    ) implements FrontendWritableLeaf {
        InstancePropertyLeaf {
            receiverSlotId = StringUtil.requireNonBlank(receiverSlotId, "receiverSlotId");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
            Objects.requireNonNull(valueType, "valueType must not be null");
            Objects.requireNonNull(access, "access must not be null");
        }

        InstancePropertyLeaf(@NotNull String receiverSlotId, @NotNull String propertyName, @NotNull GdType valueType) {
            this(receiverSlotId, propertyName, valueType, FrontendPropertyAccess.DEFAULT);
        }
    }

    /// Runtime-open property leaf selected from `FrontendResolvedMember.status() == DYNAMIC`.
    ///
    /// The receiver is stored with its original static type so write/read lowering can pack object
    /// family receivers into a temporary `Variant` only after the dynamic route fact is frozen.
    record DynamicPropertyLeaf(
            @NotNull String receiverSlotId,
            @NotNull GdType receiverType,
            @NotNull String propertyName,
            @NotNull GdType valueType
    ) implements FrontendWritableLeaf {
        DynamicPropertyLeaf {
            receiverSlotId = StringUtil.requireNonBlank(receiverSlotId, "receiverSlotId");
            Objects.requireNonNull(receiverType, "receiverType must not be null");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
            Objects.requireNonNull(valueType, "valueType must not be null");
        }
    }

    /// A static property leaf, including bare names and access through an instance.
    ///
    /// Static property writes have no enclosing runtime owner slot to carry forward, so `writeLeaf`
    /// returns the written value slot itself. This is different from instance/property/subscript
    /// leaves where the mutated owner container must be preserved for later reverse commit.
    record StaticPropertyLeaf(
            @NotNull String receiverTypeName,
            @NotNull String propertyName,
            @NotNull GdType valueType,
            @NotNull FrontendPropertyAccess access
    ) implements FrontendWritableLeaf {
        StaticPropertyLeaf {
            receiverTypeName = StringUtil.requireNonBlank(receiverTypeName, "receiverTypeName");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
            Objects.requireNonNull(valueType, "valueType must not be null");
            Objects.requireNonNull(access, "access must not be null");
        }
    }

    /// The container was already read before the key or RHS could change its owner.
    /// Writing the element never implies that the container itself needs storing.
    record SubscriptLeaf(
            @NotNull String baseSlotId,
            @NotNull GdType receiverType,
            @NotNull String keySlotId,
            @NotNull GdType keyType,
            @NotNull GdType valueType
    ) implements FrontendWritableLeaf {
        SubscriptLeaf {
            baseSlotId = StringUtil.requireNonBlank(baseSlotId, "baseSlotId");
            Objects.requireNonNull(receiverType, "receiverType must not be null");
            keySlotId = StringUtil.requireNonBlank(keySlotId, "keySlotId");
            Objects.requireNonNull(keyType, "keyType must not be null");
            Objects.requireNonNull(valueType, "valueType must not be null");
        }
    }

    /// An outward writeback step after the leaf mutation. For example, in `self.points[i].x = x`
    /// a Vector2 must be stored back into the Array, but that shared Array must not be stored
    /// back into the property. Each step promotes the owner even if its own store was skipped.
    sealed interface FrontendWritableCommitStep permits
            DirectSlotCommitStep,
            InstancePropertyCommitStep,
            DynamicPropertyCommitStep,
            StaticPropertyCommitStep,
            SubscriptCommitStep {
    }

    /// Writes the mutated carrier back into the slot that stores the route root. This is the
    /// terminal step for mutating calls whose bare direct-slot receiver stayed on the ordinary
    /// temp snapshot surface: the call mutated one `cfg_tmp_*` copy, so the mutated value must be
    /// assigned back into the source slot once the call returns. Alias-published receivers never
    /// carry this step because they already mutate the source slot in place.
    record DirectSlotCommitStep(
            @NotNull String slotId
    ) implements FrontendWritableCommitStep {
        DirectSlotCommitStep {
            slotId = StringUtil.requireNonBlank(slotId, "slotId");
        }
    }

    /// Writes the mutated carrier back into `receiver.property`.
    ///
    /// The engine getter may return a detached Packed copy that only assignments persist.
    record InstancePropertyCommitStep(
            @NotNull String receiverSlotId,
            @NotNull String propertyName,
            boolean engineProperty,
            @NotNull FrontendPropertyAccess access
    ) implements FrontendWritableCommitStep {
        InstancePropertyCommitStep {
            receiverSlotId = StringUtil.requireNonBlank(receiverSlotId, "receiverSlotId");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
            Objects.requireNonNull(access, "access must not be null");
        }

        InstancePropertyCommitStep(@NotNull String receiverSlotId, @NotNull String propertyName, boolean engineProperty) {
            this(receiverSlotId, propertyName, engineProperty, FrontendPropertyAccess.DEFAULT);
        }

        /// Convenience form for a script-owned property.
        InstancePropertyCommitStep(@NotNull String receiverSlotId, @NotNull String propertyName) {
            this(receiverSlotId, propertyName, false);
        }
    }

    /// Writes a mutated carrier back into a runtime-open `receiver.property` owner.
    ///
    /// Unlike `InstancePropertyCommitStep`, this never emits `StorePropertyInsn`; it always uses
    /// Variant named set after materializing the receiver carrier to `Variant`.
    record DynamicPropertyCommitStep(
            @NotNull String receiverSlotId,
            @NotNull GdType receiverType,
            @NotNull String propertyName,
            @Nullable GdPackedArrayType enginePackedType
    ) implements FrontendWritableCommitStep {
        DynamicPropertyCommitStep {
            receiverSlotId = StringUtil.requireNonBlank(receiverSlotId, "receiverSlotId");
            Objects.requireNonNull(receiverType, "receiverType must not be null");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
        }
    }

    /// Writes the mutated carrier back into `TypeName.property`.
    /// This is a terminal reverse-commit step because there is no outer runtime owner slot to return.
    record StaticPropertyCommitStep(
            @NotNull String receiverTypeName,
            @NotNull String propertyName,
            @NotNull FrontendPropertyAccess access
    ) implements FrontendWritableCommitStep {
        StaticPropertyCommitStep {
            receiverTypeName = StringUtil.requireNonBlank(receiverTypeName, "receiverTypeName");
            propertyName = StringUtil.requireNonBlank(propertyName, "propertyName");
            Objects.requireNonNull(access, "access must not be null");
        }

        StaticPropertyCommitStep(@NotNull String receiverTypeName, @NotNull String propertyName) {
            this(receiverTypeName, propertyName, FrontendPropertyAccess.DEFAULT);
        }
    }

    /// One element update on a frozen base. Any enclosing property is a separate commit.
    record SubscriptCommitStep(
            @NotNull String baseSlotId,
            @NotNull GdType receiverType,
            @NotNull String keySlotId,
            @NotNull GdType keyType
    ) implements FrontendWritableCommitStep {
        SubscriptCommitStep {
            baseSlotId = StringUtil.requireNonBlank(baseSlotId, "baseSlotId");
            Objects.requireNonNull(receiverType, "receiverType must not be null");
            keySlotId = StringUtil.requireNonBlank(keySlotId, "keySlotId");
            Objects.requireNonNull(keyType, "keyType must not be null");
        }
    }

    private record VariantNamedMemberScratch(
            @NotNull String receiverVariantSlotId,
            @NotNull String nameSlotId
    ) {
        private VariantNamedMemberScratch {
            receiverVariantSlotId = StringUtil.requireNonBlank(receiverVariantSlotId, "receiverVariantSlotId");
            nameSlotId = StringUtil.requireNonBlank(nameSlotId, "nameSlotId");
        }
    }
}
