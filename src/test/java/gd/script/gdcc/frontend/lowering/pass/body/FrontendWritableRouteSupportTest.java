package gd.script.gdcc.frontend.lowering.pass.body;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringContext;
import gd.script.gdcc.frontend.lowering.FrontendPropertyAccess;
import gd.script.gdcc.frontend.lowering.FunctionLoweringContext;
import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraph;
import gd.script.gdcc.frontend.lowering.cfg.item.CallItem;
import gd.script.gdcc.frontend.lowering.cfg.item.FrontendWritableRoutePayload;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringAnalysisPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringBuildCfgPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringClassSkeletonPass;
import gd.script.gdcc.frontend.lowering.pass.FrontendLoweringFunctionPreparationPass;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedNumericArrayType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.Point;
import dev.superice.gdparser.frontend.ast.Range;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendWritableRouteSupportTest {
    private static final Range SYNTHETIC_RANGE = new Range(0, 1, new Point(0, 0), new Point(0, 1));
    private static final FrontendWritableRouteSupport.ReverseCommitRuntimeGateEmitter STATIC_ONLY =
            (_, _, _, carrier) -> {
                throw new AssertionError("Unexpected runtime writeback gate for " + carrier);
            };
    private static final FrontendWritableRouteSupport.ReverseCommitRuntimeGateEmitter VARIANT_GATE =
            (session, block, _, carrier) -> FrontendSequenceItemInsnLoweringProcessors.emitVariantRequiresWritebackCondition(
                    session, block, carrier);

    private record Gate(LirBasicBlock apply, LirBasicBlock continuation) {
    }

    private static @NotNull String requireLabel(@NotNull Edge<Lir> edge) {
        return Objects.requireNonNull(LirEdge.labelOf(edge));
    }

    private static @NotNull String requireResultId(@NotNull LirInstruction<Lir> instruction) {
        return Objects.requireNonNull(LirInstructionOps.resultId(instruction));
    }

    private static Gate assertVariantGate(FrontendBodyLoweringSession session, LirBasicBlock block, String carrier) {
        var branch = assertLirType(GoIfInsn.class, block.getTerminator(), insn -> (GoIfInsn<Lir>) insn);
        var condition = onlyInstruction(block.getNonTerminatorInstructions(), CallGlobalInsn.class, insn -> (CallGlobalInsn<Lir>) insn);
        assertEquals("gdcc_variant_requires_writeback", condition.functionName());
        assertEquals(carrier, onlyVariableOperandId(condition.args()));
        assertEquals(LirInstructionOps.resultId(condition), LirSlot.useId(branch.condition()));
        var apply = session.requireBlock(requireLabel(branch.yes()));
        var skip = session.requireBlock(requireLabel(branch.no()));
        assertTrue(skip.getNonTerminatorInstructions().isEmpty());
        var applied = assertLirType(GotoInsn.class, apply.getTerminator(), insn -> (GotoInsn<Lir>) insn);
        var skipped = assertLirType(GotoInsn.class, skip.getTerminator(), insn -> (GotoInsn<Lir>) insn);
        assertEquals(LirEdge.labelOf(applied.target()), LirEdge.labelOf(skipped.target()));
        return new Gate(apply, session.requireBlock(requireLabel(applied.target())));
    }

    @Test
    void materializeLeafReadKeepsDirectSlotRoutesInstructionFree() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("receiver_slot", GdObjectType.OBJECT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("receiver"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "direct receiver root",
                        "receiver_slot",
                        GdObjectType.OBJECT
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf("receiver_slot", GdObjectType.OBJECT),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafRead(session, block, chain, "call_receiver");

        assertAll(
                () -> assertEquals("receiver_slot", slotId),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty())
        );
    }

    @Test
    void materializeLeafReadLoadsPropertyIntoRequestedResultSlot() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("leaf_result", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payload"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("self root", "self", GdObjectType.OBJECT),
                new FrontendWritableRouteSupport.InstancePropertyLeaf("self", "payload", GdIntType.INT),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var instructions = block.getNonTerminatorInstructions();
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.getFirst(), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("leaf_result", slotId),
                () -> assertEquals(1, instructions.size()),
                () -> assertEquals("leaf_result", LirInstructionOps.resultId(loadInsn)),
                () -> assertEquals("payload", loadInsn.propertyName()),
                () -> assertEquals("self", LirSlot.useId(loadInsn.object()))
        );
    }

    @Test
    void instanceLeafUsesDifferentDirectionsForReadingAndWritingTheSameSlot() throws Exception {
        for (var access : List.of(
                new FrontendPropertyAccess(PropertyAccessMode.RAW, PropertyAccessMode.DEFAULT, true, false),
                new FrontendPropertyAccess(PropertyAccessMode.DEFAULT, PropertyAccessMode.RAW, false, false))) {
            var session = prepareSession();
            var block = new LirBasicBlock("entry");
            var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("payload"),
                    new FrontendWritableRouteSupport.FrontendWritableRoot("self root", "self", GdObjectType.OBJECT),
                    new FrontendWritableRouteSupport.InstancePropertyLeaf("self", "payload", GdIntType.INT, access),
                    List.of()
            );
            var slot = FrontendWritableRouteSupport.materializeLeafRead(session, block, chain, "payload");
            FrontendWritableRouteSupport.writeLeaf(session, block, chain, slot);
            assertEquals(List.of(
                    LoadPropertyInsn.lir(slot, "payload", "self", access.readMode()),
                    StorePropertyInsn.lir("payload", "self", slot, access.writeMode())
            ), block.getNonTerminatorInstructions());
        }
    }

    @Test
    void materializeCallReceiverLeafRejectsPayloadBackedCallWithoutDedicatedReceiverSlot() throws Exception {
        var fixture = prepareMutatingCallFixture();
        var block = new LirBasicBlock("entry");
        var invalidCallItem = new CallItem(
                fixture.callItem().anchor(),
                fixture.callItem().callableName(),
                null,
                fixture.callItem().argumentValueIds(),
                fixture.callItem().resultValueId(),
                fixture.callItem().writableRoutePayloadOrNull()
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> fixture.session().materializeCallReceiverLeaf(block, invalidCallItem)
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("receiverValueIdOrNull")),
                () -> assertTrue(exception.getMessage().contains("push_back")),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty())
        );
    }

    @Test
    void namedSubscriptUsesFrozenBaseAndGatesTheOuterVariantIndependently() throws Exception {
        for (var receiver : List.of(GdVariantType.VARIANT, new GdObjectType("MissingWorker"))) {
            var session = prepareSession();
            var block = new LirBasicBlock("entry");
            session.targetFunction().addBasicBlock(block);
            session.ensureVariable("receiver", receiver);
            session.ensureVariable("key", GdIntType.INT);
            session.ensureVariable("rhs", GdVariantType.VARIANT);
            var root = new FrontendWritableRouteSupport.FrontendWritableRoot("named base", "receiver", receiver);
            var property = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("payloads"), root,
                    new FrontendWritableRouteSupport.DynamicPropertyLeaf("receiver", receiver, "payloads", GdVariantType.VARIANT),
                    List.of()
            );
            var base = FrontendWritableRouteSupport.materializeLeafRead(session, block, property, "container");
            var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("payloads"), root,
                    new FrontendWritableRouteSupport.SubscriptLeaf(
                            base, GdVariantType.VARIANT, "key", GdIntType.INT, GdVariantType.VARIANT),
                    List.of(new FrontendWritableRouteSupport.DynamicPropertyCommitStep("receiver", receiver, "payloads", null))
            );
            var carrier = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs");
            var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                    session, block, chain, carrier,
                    VARIANT_GATE,
                    FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
            );
            var branch = assertLirType(GoIfInsn.class, block.getTerminator(), insn -> (GoIfInsn<Lir>) insn);
            var apply = session.requireBlock(requireLabel(branch.yes()));
            var skip = session.requireBlock(requireLabel(branch.no()));
            var reads = block.getNonTerminatorInstructions();
            var writes = apply.getNonTerminatorInstructions();
            var load = onlyInstruction(reads, VariantGetNamedInsn.class, insn -> (VariantGetNamedInsn<Lir>) insn);
            var set = onlyInstruction(reads, VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
            var condition = onlyInstruction(reads, CallGlobalInsn.class, insn -> (CallGlobalInsn<Lir>) insn);
            var writeback = onlyInstruction(writes, VariantSetNamedInsn.class, insn -> (VariantSetNamedInsn<Lir>) insn);
            var readName = onlyInstruction(reads, LiteralStringNameInsn.class, insn -> (LiteralStringNameInsn<Lir>) insn);
            var writeName = onlyInstruction(writes, LiteralStringNameInsn.class, insn -> (LiteralStringNameInsn<Lir>) insn);
            assertEquals("payloads", readName.value());
            assertEquals("payloads", writeName.value());
            assertEquals(LirInstructionOps.resultId(readName), LirSlot.useId(load.name()));
            assertEquals(LirInstructionOps.resultId(writeName), LirSlot.useId(writeback.name()));
            assertEquals(base, LirInstructionOps.resultId(load));
            assertEquals(base, LirSlot.useId(set.variant()));
            assertEquals("key", LirSlot.useId(set.index()));
            assertEquals("rhs", LirSlot.useId(set.value()));
            assertEquals("gdcc_variant_requires_writeback", condition.functionName());
            assertEquals(base, ((LirSlot) condition.args().getFirst()).id());
            assertEquals(LirInstructionOps.resultId(condition), LirSlot.useId(branch.condition()));
            assertEquals(base, LirSlot.useId(writeback.value()));
            assertTrue(writes.stream().noneMatch(VariantGetNamedInsn.class::isInstance));
            assertTrue(skip.getNonTerminatorInstructions().isEmpty());
            assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
            if (receiver instanceof GdObjectType) {
                var readPack = onlyInstruction(reads, PackVariantInsn.class, insn -> (PackVariantInsn<Lir>) insn);
                var writePack = onlyInstruction(writes, PackVariantInsn.class, insn -> (PackVariantInsn<Lir>) insn);
                assertEquals("receiver", LirSlot.useId(readPack.value()));
                assertEquals("receiver", LirSlot.useId(writePack.value()));
                assertEquals(LirInstructionOps.resultId(readPack), LirSlot.useId(load.namedVariant()));
                assertEquals(LirInstructionOps.resultId(writePack), LirSlot.useId(writeback.namedVariant()));
            } else {
                assertEquals("receiver", LirSlot.useId(load.namedVariant()));
                assertEquals("receiver", LirSlot.useId(writeback.namedVariant()));
            }
        }
    }

    @Test
    void subscriptStoreAlwaysWritesTheElementButOnlyCommitsAValueSemanticOwner() throws Exception {
        for (var container : List.of(
                new GdArrayType(GdIntType.INT), GdPackedNumericArrayType.PACKED_INT32_ARRAY, GdStringType.STRING)) {
            var session = prepareSession();
            var block = new LirBasicBlock("entry");
            var element = container instanceof GdStringType ? GdStringType.STRING : GdIntType.INT;
            session.ensureVariable("key", GdIntType.INT);
            session.ensureVariable("value", element);
            var root = new FrontendWritableRouteSupport.FrontendWritableRoot("self", "self", GdObjectType.OBJECT);
            var owner = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("items"), root, new FrontendWritableRouteSupport.InstancePropertyLeaf("self", "items", container), List.of());
            var base = FrontendWritableRouteSupport.materializeLeafRead(session, block, owner, "container");
            var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("items"), root,
                    new FrontendWritableRouteSupport.SubscriptLeaf(base, container, "key", GdIntType.INT, element),
                    List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "items"))
            );
            var carrier = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "value");
            assertSame(block, FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                    session, block, chain, carrier, STATIC_ONLY, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT));
            var instructions = block.getNonTerminatorInstructions();
            assertEquals(1, instructions.stream().filter(LoadPropertyInsn.class::isInstance).count());
            assertEquals(base, LirInstructionOps.resultId(instructions.getFirst()));
            var set = assertLirType(VariantSetIndexedInsn.class, instructions.get(1), insn -> (VariantSetIndexedInsn<Lir>) insn);
            assertEquals(base, LirSlot.useId(set.variant()));
            assertEquals("value", LirSlot.useId(set.value()));
            if (container instanceof GdStringType) {
                var store = assertLirType(StorePropertyInsn.class, instructions.getLast(), insn -> (StorePropertyInsn<Lir>) insn);
                assertEquals("items", store.propertyName());
                assertEquals(base, LirSlot.useId(store.value()));
            } else {
                assertEquals(2, instructions.size());
            }
        }
    }

    @Test
    void nestedElementAndPropertyCommitsUseTheirOwnCarrier() throws Exception {
        for (var container : List.of(new GdArrayType(GdStringType.STRING), GdStringType.STRING)) {
            var session = prepareSession();
            var block = new LirBasicBlock("entry");
            session.ensureVariable("container", container);
            session.ensureVariable("key", GdIntType.INT);
            session.ensureVariable("element", GdStringType.STRING);
            var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                    identifier("items"), new FrontendWritableRouteSupport.FrontendWritableRoot("self", "self", GdObjectType.OBJECT),
                    new FrontendWritableRouteSupport.DirectSlotLeaf("element", GdStringType.STRING),
                    List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "items"),
                            new FrontendWritableRouteSupport.SubscriptCommitStep("container", container, "key", GdIntType.INT))
            );
            assertSame(block, FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                    session, block, chain, "element", STATIC_ONLY, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
            ));
            var instructions = block.getNonTerminatorInstructions();
            var store = assertLirType(VariantSetIndexedInsn.class, instructions.getFirst(), insn -> (VariantSetIndexedInsn<Lir>) insn);
            assertEquals("element", LirSlot.useId(store.value()));
            assertEquals("container", LirSlot.useId(store.variant()));
            assertEquals(container instanceof GdStringType ? 2 : 1, instructions.size());
            if (container instanceof GdStringType) {
                var outer = assertLirType(StorePropertyInsn.class, instructions.getLast(), insn -> (StorePropertyInsn<Lir>) insn);
                assertEquals("container", LirSlot.useId(outer.value()));
            }
        }
    }

    @Test
    void reverseCommitReusesSubscriptKeyMaterializedDuringLeafRead() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("box_slot", new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT));
        session.ensureVariable("key_slot", GdIntType.INT);
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("leaf_result", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("box"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "dictionary receiver",
                        "box_slot",
                        new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT)
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "box_slot",
                        new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT),
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT),
                        "key_slot",
                        GdIntType.INT
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, leafSlotId, VARIANT_GATE, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var gate = assertVariantGate(session, block, leafSlotId);
        assertSame(continuation, gate.continuation());
        assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
        var writes = gate.apply().getNonTerminatorInstructions();
        assertEquals(1, writes.size());

        var instructions = block.getNonTerminatorInstructions();
        var castInsn = assertLirType(CallIntrinsicInsn.class, instructions.getFirst(), typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var getKeyedInsn = assertLirType(VariantGetKeyedInsn.class, instructions.get(1), typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var setKeyedInsn = assertLirType(VariantSetKeyedInsn.class, writes.getFirst(), typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("c_int_to_float", castInsn.intrinsicName()),
                () -> assertEquals("key_slot", onlyVariableOperandId(castInsn.args())),
                () -> assertEquals("leaf_result", leafSlotId),
                () -> assertEquals(LirInstructionOps.resultId(castInsn), LirSlot.useId(getKeyedInsn.key())),
                () -> assertEquals(LirInstructionOps.resultId(castInsn), LirSlot.useId(setKeyedInsn.key())),
                () -> assertEquals("box_slot", LirSlot.useId(getKeyedInsn.keyedVariant())),
                () -> assertEquals("box_slot", LirSlot.useId(setKeyedInsn.keyedVariant())),
                () -> assertEquals("leaf_result", LirSlot.useId(setKeyedInsn.value()))
        );
    }

    @Test
    void reverseCommitReusesStringKeyMaterializedForStringNameDictionaryNamedRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var dictionaryType = new GdDictionaryType(GdStringNameType.STRING_NAME, GdVariantType.VARIANT);
        session.ensureVariable("box_slot", dictionaryType);
        session.ensureVariable("key_slot", GdStringType.STRING);
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("leaf_result", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("box"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "string-name dictionary receiver",
                        "box_slot",
                        dictionaryType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "box_slot",
                        dictionaryType,
                        "key_slot",
                        GdStringType.STRING,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        dictionaryType,
                        "key_slot",
                        GdStringType.STRING
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, leafSlotId, VARIANT_GATE, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var gate = assertVariantGate(session, block, leafSlotId);
        assertSame(continuation, gate.continuation());
        assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
        var writes = gate.apply().getNonTerminatorInstructions();
        assertEquals(1, writes.size());

        var instructions = block.getNonTerminatorInstructions();
        var constructInsn = assertLirType(ConstructBuiltinInsn.class, instructions.getFirst(), typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(1), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, writes.getFirst(), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var constructedKey = session.targetFunction().getVariableById(requireResultId(constructInsn));
        assertNotNull(constructedKey);

        assertAll(
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("key_slot", onlyVariableOperandId(constructInsn.args())),
                () -> assertEquals(GdStringNameType.STRING_NAME, constructedKey.type()),
                () -> assertEquals("leaf_result", leafSlotId),
                () -> assertEquals(LirInstructionOps.resultId(constructInsn), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(constructInsn), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals("box_slot", LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals("box_slot", LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals("leaf_result", LirSlot.useId(setNamedInsn.value())),
                () -> assertFalse(instructions.stream().anyMatch(VariantGetKeyedInsn.class::isInstance)),
                () -> assertFalse(instructions.stream().anyMatch(VariantSetKeyedInsn.class::isInstance))
        );
    }

    @Test
    void reverseCommitReusesStringNameKeyMaterializedForStringDictionaryKeyedRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var dictionaryType = new GdDictionaryType(GdStringType.STRING, GdVariantType.VARIANT);
        session.ensureVariable("box_slot", dictionaryType);
        session.ensureVariable("key_slot", GdStringNameType.STRING_NAME);
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("leaf_result", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("box"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "string dictionary receiver",
                        "box_slot",
                        dictionaryType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "box_slot",
                        dictionaryType,
                        "key_slot",
                        GdStringNameType.STRING_NAME,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        dictionaryType,
                        "key_slot",
                        GdStringNameType.STRING_NAME
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, leafSlotId, VARIANT_GATE, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var gate = assertVariantGate(session, block, leafSlotId);
        assertSame(continuation, gate.continuation());
        assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
        var writes = gate.apply().getNonTerminatorInstructions();
        assertEquals(1, writes.size());

        var instructions = block.getNonTerminatorInstructions();
        var constructInsn = assertLirType(ConstructBuiltinInsn.class, instructions.getFirst(), typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var getKeyedInsn = assertLirType(VariantGetKeyedInsn.class, instructions.get(1), typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var setKeyedInsn = assertLirType(VariantSetKeyedInsn.class, writes.getFirst(), typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);
        var constructedKey = session.targetFunction().getVariableById(requireResultId(constructInsn));
        assertNotNull(constructedKey);

        assertAll(
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("key_slot", onlyVariableOperandId(constructInsn.args())),
                () -> assertEquals(GdStringType.STRING, constructedKey.type()),
                () -> assertEquals("leaf_result", leafSlotId),
                () -> assertEquals(LirInstructionOps.resultId(constructInsn), LirSlot.useId(getKeyedInsn.key())),
                () -> assertEquals(LirInstructionOps.resultId(constructInsn), LirSlot.useId(setKeyedInsn.key())),
                () -> assertEquals("box_slot", LirSlot.useId(getKeyedInsn.keyedVariant())),
                () -> assertEquals("box_slot", LirSlot.useId(setKeyedInsn.keyedVariant())),
                () -> assertEquals("leaf_result", LirSlot.useId(setKeyedInsn.value())),
                () -> assertFalse(instructions.stream().anyMatch(VariantGetNamedInsn.class::isInstance)),
                () -> assertFalse(instructions.stream().anyMatch(VariantSetNamedInsn.class::isInstance))
        );
    }

    @Test
    void reverseCommitGatesThePropertyButNotTheElementStore() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("payload_slot", GdVariantType.VARIANT);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payloads"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "property-backed base",
                        "payload_slot",
                        GdVariantType.VARIANT
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "payload_slot",
                        GdVariantType.VARIANT,
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"))
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, carrierSlotId, VARIANT_GATE, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
        );
        var gate = assertVariantGate(session, block, carrierSlotId);
        assertSame(continuation, gate.continuation());
        assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
        var appliedInstructions = gate.apply().getNonTerminatorInstructions();
        var set = onlyInstruction(block.getNonTerminatorInstructions(), VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
        assertEquals("payload_slot", LirSlot.useId(set.variant()));
        assertEquals("key_slot", LirSlot.useId(set.index()));
        assertEquals("rhs_slot", LirSlot.useId(set.value()));
        var storeInsn = assertLirType(StorePropertyInsn.class, appliedInstructions.getLast(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("payload_slot", carrierSlotId),
                () -> assertEquals(1, appliedInstructions.size()),
                () -> assertEquals("payloads", storeInsn.propertyName()),
                () -> assertEquals("self", LirSlot.useId(storeInsn.object())),
                () -> assertEquals("payload_slot", LirSlot.useId(storeInsn.value()))
        );
    }

    @Test
    void reverseCommitThreadsCarrierAcrossMultipleSteps() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("element_slot", GdVariantType.VARIANT);
        session.ensureVariable("items_slot", GdVariantType.VARIANT);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("x"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("nested owner route", "self", GdObjectType.OBJECT),
                new FrontendWritableRouteSupport.InstancePropertyLeaf("element_slot", "x", GdIntType.INT),
                List.of(
                        new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "items"),
                        new FrontendWritableRouteSupport.SubscriptCommitStep(
                                "items_slot",
                                GdVariantType.VARIANT,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var continuation = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, carrierSlotId, VARIANT_GATE, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
        );
        var inner = assertVariantGate(session, block, "element_slot");
        var outer = assertVariantGate(session, inner.continuation(), "items_slot");
        assertSame(continuation, outer.continuation());
        assertTrue(continuation.getNonTerminatorInstructions().isEmpty());
        assertEquals(2, block.getNonTerminatorInstructions().size());
        assertEquals(1, inner.continuation().getNonTerminatorInstructions().size());
        assertEquals(1, inner.apply().getNonTerminatorInstructions().size());
        assertEquals(1, outer.apply().getNonTerminatorInstructions().size());
        var leafStore = onlyInstruction(block.getNonTerminatorInstructions(), StorePropertyInsn.class, insn -> (StorePropertyInsn<Lir>) insn);
        var indexedStore = onlyInstruction(inner.apply().getNonTerminatorInstructions(), VariantSetIndexedInsn.class, insn -> (VariantSetIndexedInsn<Lir>) insn);
        var outerStore = onlyInstruction(outer.apply().getNonTerminatorInstructions(), StorePropertyInsn.class, insn -> (StorePropertyInsn<Lir>) insn);

        assertAll(
                () -> assertEquals("element_slot", carrierSlotId),
                () -> assertEquals("x", leafStore.propertyName()),
                () -> assertEquals("element_slot", LirSlot.useId(leafStore.object())),
                () -> assertEquals("rhs_slot", LirSlot.useId(leafStore.value())),
                () -> assertEquals("items_slot", LirSlot.useId(indexedStore.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(indexedStore.index())),
                () -> assertEquals("element_slot", LirSlot.useId(indexedStore.value())),
                () -> assertEquals("items", outerStore.propertyName()),
                () -> assertEquals("self", LirSlot.useId(outerStore.object())),
                () -> assertEquals("items_slot", LirSlot.useId(outerStore.value()))
        );
    }

    @Test
    void reverseCommitWithRuntimeGateSkipsPackedScriptPropertyForMutatingCallRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("packed_slot", GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("values"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "packed array route",
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf(
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "values"))
        );

        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "packed_slot",
                STATIC_ONLY,
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var instructions = block.getNonTerminatorInstructions();

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertFalse(block.hasTerminator()),
                () -> assertTrue(instructions.isEmpty())
        );
    }

    @Test
    void reverseCommitWithRuntimeGateSkipsSharedCarrierWithoutCallingEmitter() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("shared_slot", new GdArrayType(GdVariantType.VARIANT));
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("values"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "shared array route",
                        "shared_slot",
                        new GdArrayType(GdVariantType.VARIANT)
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf(
                        "shared_slot",
                        new GdArrayType(GdVariantType.VARIANT)
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "values"))
        );

        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "shared_slot",
                STATIC_ONLY,
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
        );

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty()),
                () -> assertFalse(block.hasTerminator())
        );
    }

    @Test
    void reverseCommitWithRuntimeGateBranchesForVariantCarrierAndContinuesWithPromotedCarrier() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("element_slot", GdVariantType.VARIANT);
        session.ensureVariable("items_slot", GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        session.ensureVariable("key_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("x"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("nested owner route", "self", GdObjectType.OBJECT),
                new FrontendWritableRouteSupport.DirectSlotLeaf("element_slot", GdVariantType.VARIANT),
                List.of(
                        new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "items"),
                        new FrontendWritableRouteSupport.SubscriptCommitStep(
                                "items_slot",
                                GdPackedNumericArrayType.PACKED_INT32_ARRAY,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );
        var blocksBefore = session.targetFunction().getBasicBlockCount();
        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "element_slot",
                VARIANT_GATE,
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var entryInstructions = block.getNonTerminatorInstructions();
        var gateCallInsn = assertLirType(CallGlobalInsn.class, entryInstructions.getFirst(), typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);
        var entryTerminator = assertLirType(GoIfInsn.class, block.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = session.requireBlock(requireLabel(entryTerminator.yes()));
        var skipBlock = session.requireBlock(requireLabel(entryTerminator.no()));
        var continueBlock = session.requireBlock(requireLabel(assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction).target()));
        var applyInstructions = applyBlock.getNonTerminatorInstructions();
        var indexedStoreInsn = assertLirType(VariantSetIndexedInsn.class, applyInstructions.getFirst(), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var skipTerminator = assertLirType(GotoInsn.class, skipBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var outerInstructions = continueBlock.getNonTerminatorInstructions();

        assertAll(
                () -> assertSame(continueBlock, continuationBlock),
                () -> assertEquals(blocksBefore + 3, session.targetFunction().getBasicBlockCount()),
                () -> assertEquals("gdcc_variant_requires_writeback", gateCallInsn.functionName()),
                () -> assertEquals("element_slot", ((LirSlot) gateCallInsn.args().getFirst()).id()),
                () -> assertEquals(LirInstructionOps.resultId(gateCallInsn), LirSlot.useId(entryTerminator.condition())),
                () -> assertEquals(1, applyInstructions.size()),
                () -> assertEquals("items_slot", LirSlot.useId(indexedStoreInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(indexedStoreInsn.index())),
                () -> assertEquals("element_slot", LirSlot.useId(indexedStoreInsn.value())),
                () -> assertEquals(LirEdge.labelOf(assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction).target()), LirEdge.labelOf(skipTerminator.target())),
                () -> assertTrue(outerInstructions.isEmpty())
        );
    }

    /// Runtime-gate walk on a mutating-call route: the packed engine-property layer must skip
    /// inline without ever consulting the runtime emitter (the carrier is statically packed).
    @Test
    void reverseCommitWithRuntimeGateSkipsPackedEnginePropertyForMutatingCallRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("packed_slot", GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("polygon"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "engine receiver root",
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf(
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "polygon", true))
        );

        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "packed_slot",
                STATIC_ONLY,
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty()),
                () -> assertFalse(block.hasTerminator())
        );
    }

    /// Known engine Packed properties retain the detached copy for assignments, not method calls.
    @Test
    void reverseCommitWithRuntimeGateKeepsPackedEnginePropertyForAssignmentRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("packed_slot", GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("polygon"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "engine receiver root",
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf(
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "polygon", true))
        );

        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "packed_slot",
                STATIC_ONLY,
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
        );

        var storeInsn = assertLirType(StorePropertyInsn.class, block.getNonTerminatorInstructions().getFirst(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertEquals("self", LirSlot.useId(storeInsn.object())),
                () -> assertEquals("polygon", storeInsn.propertyName()),
                () -> assertEquals("packed_slot", LirSlot.useId(storeInsn.value()))
        );
    }

    @Test
    void staticContainerElementCommitUsesFrozenDictionaryAndTypedKey() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("element_slot", GdFloatVectorType.VECTOR2);
        session.ensureVariable("key_slot", GdIntType.INT);
        var containerType = new GdDictionaryType(GdFloatType.FLOAT, GdFloatVectorType.VECTOR2);
        session.ensureVariable("frozen", containerType);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("vectors"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("static route", null, GdObjectType.OBJECT),
                new FrontendWritableRouteSupport.DirectSlotLeaf("element_slot", GdFloatVectorType.VECTOR2),
                List.of(new FrontendWritableRouteSupport.StaticPropertyCommitStep("RuntimeWritableRouteHelper", "vectors"),
                        new FrontendWritableRouteSupport.SubscriptCommitStep("frozen", containerType, "key_slot", GdIntType.INT))
        );
        assertSame(block, FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session, block, chain, "element_slot", STATIC_ONLY, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        ));
        var instructions = block.getNonTerminatorInstructions();
        assertEquals(2, instructions.size());
        var cast = assertLirType(CallIntrinsicInsn.class, instructions.getFirst(), insn -> (CallIntrinsicInsn<Lir>) insn);
        var store = assertLirType(VariantSetKeyedInsn.class, instructions.getLast(), insn -> (VariantSetKeyedInsn<Lir>) insn);
        assertEquals("c_int_to_float", cast.intrinsicName());
        assertEquals(LirInstructionOps.resultId(cast), LirSlot.useId(store.key()));
        assertEquals("frozen", LirSlot.useId(store.keyedVariant()));
        assertEquals("element_slot", LirSlot.useId(store.value()));
    }

    @Test
    void reverseCommitFailsFastWhenStaticPropertyCommitIsNotTerminal() throws Exception {
        // Primitive carriers skip the store; Strings must reach the applying path.
        assertNonTerminalStaticCommitRejected(GdIntType.INT);
        assertNonTerminalStaticCommitRejected(GdStringType.STRING);
    }

    private static void assertNonTerminalStaticCommitRejected(GdType carrier) throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("value_slot", carrier);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("value"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("malformed route", "value_slot", carrier),
                new FrontendWritableRouteSupport.DirectSlotLeaf("value_slot", carrier),
                List.of(
                        new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"),
                        new FrontendWritableRouteSupport.StaticPropertyCommitStep("RuntimeWritableRouteHelper", "payload")
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                        session, block, chain, "value_slot", STATIC_ONLY, FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
                )
        );

        assertAll(
                () -> assertTrue(exception.getMessage().contains("StaticPropertyCommitStep")),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty())
        );
    }

    @Test
    void constructorsFailFastForMalformedRoutes() {
        var blankKey = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        " ",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                )
        );
        var blankProperty = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", " ")
        );
        assertAll(
                () -> assertTrue(blankKey.getMessage().contains("keySlotId")),
                () -> assertTrue(blankProperty.getMessage().contains("propertyName"))
        );
    }

    /// Session plus the lowering target function, for tests that also assert materialized
    /// variable slot types (e.g. typed static container scratches).
    private record SessionFixture(@NotNull FrontendBodyLoweringSession session, @NotNull LirFunctionDef function) {
    }

    private static @NotNull FrontendBodyLoweringSession prepareSession() throws Exception {
        return prepareSessionFixture().session();
    }

    private static @NotNull SessionFixture prepareSessionFixture() throws Exception {
        var diagnostics = new DiagnosticManager();
        var module = parseModule(
                List.of(new SourceFixture(
                        "writable_route_helper.gd",
                        """
                                class_name WritableRouteHelper
                                extends RefCounted
                                
                                var payload: int
                                var payloads: Variant
                                
                                func ping(seed: int) -> int:
                                    return seed
                                """
                )),
                Map.of("WritableRouteHelper", "RuntimeWritableRouteHelper")
        );
        var context = new FrontendLoweringContext(
                module,
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                diagnostics
        );
        new FrontendLoweringAnalysisPass().run(context);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected lowering diagnostics: " + diagnostics.snapshot());
        var functionContext = requireContext(context.requireFunctionLoweringContexts());
        return new SessionFixture(
                new FrontendBodyLoweringSession(functionContext, context.classRegistry()),
                functionContext.targetFunction()
        );
    }

    private static @NotNull MutatingCallFixture prepareMutatingCallFixture() throws Exception {
        var diagnostics = new DiagnosticManager();
        var module = parseModule(
                List.of(new SourceFixture(
                        "writable_route_call_helper.gd",
                        """
                                class_name WritableRouteCallHelper
                                extends RefCounted
                                
                                var payloads: PackedInt32Array
                                
                                func mutate(seed: int) -> void:
                                    payloads.push_back(seed)
                                """
                )),
                Map.of("WritableRouteCallHelper", "RuntimeWritableRouteCallHelper")
        );
        var context = new FrontendLoweringContext(
                module,
                new ClassRegistry(ExtensionApiLoader.loadDefault()),
                diagnostics
        );
        new FrontendLoweringAnalysisPass().run(context);
        new FrontendLoweringClassSkeletonPass().run(context);
        new FrontendLoweringFunctionPreparationPass().run(context);
        new FrontendLoweringBuildCfgPass().run(context);
        assertFalse(diagnostics.hasErrors(), () -> "Unexpected lowering diagnostics: " + diagnostics.snapshot());
        var functionContext = context.requireFunctionLoweringContexts().stream()
                .filter(candidate -> candidate.kind() == FunctionLoweringContext.Kind.EXECUTABLE_BODY)
                .filter(candidate -> candidate.owningClass().getName().equals("RuntimeWritableRouteCallHelper"))
                .filter(candidate -> candidate.targetFunction().getName().equals("mutate"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Missing executable body context for RuntimeWritableRouteCallHelper.mutate"
                ));
        var session = new FrontendBodyLoweringSession(functionContext, context.classRegistry());
        var graph = functionContext.requireFrontendCfgGraph();
        var entryNode = assertInstanceOf(FrontendCfgGraph.SequenceNode.class, graph.requireNode("seq_0"));
        var callItem = entryNode.items().stream()
                .filter(CallItem.class::isInstance)
                .map(CallItem.class::cast)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing published mutating call item"));
        assertInstanceOf(FrontendWritableRoutePayload.class, callItem.writableRoutePayloadOrNull());
        return new MutatingCallFixture(session, callItem);
    }

    private static @NotNull FrontendModule parseModule(
            @NotNull List<SourceFixture> fixtures,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        var parserService = new GdScriptParserService();
        var parseDiagnostics = new DiagnosticManager();
        var units = fixtures.stream()
                .map(fixture -> parserService.parseUnit(Path.of("tmp", fixture.fileName()), fixture.source(), parseDiagnostics))
                .toList();
        assertTrue(parseDiagnostics.isEmpty(), () -> "Unexpected parse diagnostics: " + parseDiagnostics.snapshot());
        return new FrontendModule("test_module", units, topLevelCanonicalNameMap);
    }

    private static @NotNull FunctionLoweringContext requireContext(@NotNull List<FunctionLoweringContext> contexts) {
        return contexts.stream()
                .filter(context -> context.kind() == FunctionLoweringContext.Kind.EXECUTABLE_BODY)
                .filter(context -> context.owningClass().getName().equals("RuntimeWritableRouteHelper"))
                .filter(context -> context.targetFunction().getName().equals("ping"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing executable body context for RuntimeWritableRouteHelper.ping"));
    }

    private static @NotNull IdentifierExpression identifier(String name) {
        return new IdentifierExpression(name, SYNTHETIC_RANGE);
    }

    private static @NotNull String onlyVariableOperandId(@NotNull List<Operand<Lir>> operands) {
        assertEquals(1, operands.size(), "Expected exactly one variable operand");
        return assertInstanceOf(LirSlot.class, operands.getFirst()).id();
    }

    private record SourceFixture(
            @NotNull String fileName,
            @NotNull String source
    ) {
    }

    private record MutatingCallFixture(
            @NotNull FrontendBodyLoweringSession session,
            @NotNull CallItem callItem
    ) {
    }

    private static <T extends LirInstruction<Lir>> T onlyInstruction(
            List<LirInstruction<Lir>> instructions, Class<?> type, Function<LirInstruction<Lir>, T> narrow
    ) {
        var matches = instructions.stream().filter(type::isInstance).toList();
        assertEquals(1, matches.size(), () -> "Expected exactly one " + type.getSimpleName());
        return narrow.apply(matches.getFirst());
    }

    private static <T extends LirInstruction<Lir>> T assertLirType(
            Class<?> type, LirInstruction<Lir> instruction, Function<LirInstruction<Lir>, T> narrow
    ) {
        assertInstanceOf(type, instruction);
        return narrow.apply(instruction);
    }
}
