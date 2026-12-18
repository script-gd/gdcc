package gd.script.gdcc.frontend.lowering.pass.body;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.lowering.FrontendLoweringContext;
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
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.type.GdBoolType;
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
import gd.script.gdcc.type.GdVariantType;
import dev.superice.gdparser.frontend.ast.IdentifierExpression;
import dev.superice.gdparser.frontend.ast.Point;
import dev.superice.gdparser.frontend.ast.Range;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendWritableRouteSupportTest {
    private static final Range SYNTHETIC_RANGE = new Range(0, 1, new Point(0, 0), new Point(0, 1));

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
    void materializeLeafReadPacksObjectReceiverBeforeNamedSubscriptRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var objectType = new GdObjectType("MissingWorker");
        session.ensureVariable("receiver_slot", objectType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("leaf_result", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payloads"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        objectType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        objectType,
                        "payloads",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var instructions = block.getNonTerminatorInstructions();
        var packInsn = assertLirType(PackVariantInsn.class, instructions.get(0), typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(1), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(2), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var getIndexedInsn = assertLirType(VariantGetIndexedInsn.class, instructions.get(3), typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("leaf_result", slotId),
                () -> assertEquals(4, instructions.size()),
                () -> assertEquals("receiver_slot", LirSlot.useId(packInsn.value())),
                () -> assertEquals("payloads", nameInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals("leaf_result", LirInstructionOps.resultId(getIndexedInsn)),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(getIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(getIndexedInsn.index()))
        );
    }

    @Test
    void readLeafLoadsTypedInstanceContainerThroughPropertyRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("leaf_result", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("items"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        receiverType
                ),
                // Resolved non-static GDCC instance container: the named base is the receiver's
                // own property storage, so the leaf loads it through LoadPropertyInsn and
                // subscripts it with the published container type — no Variant pack/named route.
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        receiverType,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdIntType.INT,
                        new GdArrayType(GdIntType.INT),
                        null,
                        true
                ),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var instructions = block.getNonTerminatorInstructions();
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(0), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var getIndexedInsn = assertLirType(VariantGetIndexedInsn.class, instructions.get(1), typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("leaf_result", slotId),
                () -> assertEquals(2, instructions.size()),
                () -> assertEquals("items", loadInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(loadInsn.object())),
                () -> assertEquals("leaf_result", LirInstructionOps.resultId(getIndexedInsn)),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(getIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(getIndexedInsn.index()))
        );
    }

    @Test
    void readLeafKeepsVariantNamedRouteWhenTypedInstanceFlagIsAbsent() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var objectType = new GdObjectType("MissingWorker");
        session.ensureVariable("receiver_slot", objectType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("leaf_result", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("items"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        objectType
                ),
                // A declared container type without the typed-instance flag (engine-owned or
                // otherwise non-GDCC storage) must still lower through the Variant named route.
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        objectType,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT,
                        new GdArrayType(GdIntType.INT),
                        null
                ),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var instructions = block.getNonTerminatorInstructions();
        var packInsn = assertLirType(PackVariantInsn.class, instructions.get(0), typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(1), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(2), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var getIndexedInsn = assertLirType(VariantGetIndexedInsn.class, instructions.get(3), typedInstruction -> (VariantGetIndexedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("leaf_result", slotId),
                () -> assertEquals(4, instructions.size()),
                () -> assertEquals("receiver_slot", LirSlot.useId(packInsn.value())),
                () -> assertEquals("items", nameInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals("leaf_result", LirInstructionOps.resultId(getIndexedInsn)),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(getIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(getIndexedInsn.index()))
        );
    }

    @Test
    void writeLeafKeepsVariantNamedRouteWhenTypedInstanceFlagIsAbsent() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var objectType = new GdObjectType("MissingWorker");
        session.ensureVariable("receiver_slot", objectType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("items"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        objectType
                ),
                // Same fail-closed contract as the read path: a declared container type without
                // the typed-instance flag keeps the full Variant named write route.
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        objectType,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdIntType.INT,
                        new GdArrayType(GdIntType.INT),
                        null
                ),
                List.of()
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var instructions = block.getNonTerminatorInstructions();
        var packInsn = assertLirType(PackVariantInsn.class, instructions.get(0), typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(1), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(2), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(3), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, instructions.get(4), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("receiver_slot", carrierSlotId),
                () -> assertEquals(5, instructions.size()),
                () -> assertEquals("receiver_slot", LirSlot.useId(packInsn.value())),
                () -> assertEquals("items", nameInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("rhs_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setNamedInsn.value())),
                () -> assertTrue(instructions.stream().noneMatch(instruction -> instruction instanceof LoadPropertyInsn<Lir>
                        || instruction instanceof StorePropertyInsn<Lir>))
        );
    }

    @Test
    void writeLeafWritesBackTypedInstanceContainerReferenceCarrierThroughPropertyRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("items"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        receiverType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        receiverType,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdIntType.INT,
                        new GdArrayType(GdIntType.INT),
                        null,
                        true
                ),
                List.of()
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var instructions = block.getNonTerminatorInstructions();
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(0), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(1), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var storeInsn = assertLirType(StorePropertyInsn.class, instructions.get(2), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        // The typed route always writes the whole container back through StorePropertyInsn, even
        // for reference carriers: it must not assume in-place mutation visibility through the
        // property, so the contract stays correct when GDCC properties gain custom accessors.
        assertAll(
                () -> assertEquals("receiver_slot", carrierSlotId),
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("items", loadInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(loadInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("rhs_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals("items", storeInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(storeInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(storeInsn.value())),
                () -> assertTrue(instructions.stream().noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                        || instruction instanceof VariantSetNamedInsn<Lir>))
        );
    }

    @Test
    void writeLeafWritesBackValueSemanticTypedInstanceContainer() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdStringType.STRING);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("label"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        receiverType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        receiverType,
                        "label",
                        "key_slot",
                        GdIntType.INT,
                        GdStringType.STRING,
                        GdStringType.STRING,
                        null,
                        true
                ),
                List.of()
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var instructions = block.getNonTerminatorInstructions();
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(0), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(1), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var storeInsn = assertLirType(StorePropertyInsn.class, instructions.get(2), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        // String is value-semantic: the writeback is mandatory regardless of the carrier family,
        // and the typed route always writes the whole container back through StorePropertyInsn.
        assertAll(
                () -> assertEquals("receiver_slot", carrierSlotId),
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("label", loadInsn.propertyName()),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("rhs_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals("label", storeInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(storeInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(storeInsn.value()))
        );
    }

    @Test
    void readLeafMaterializesTypedInstanceContainerKeyAgainstContainerType() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        var containerType = new GdDictionaryType(GdFloatType.FLOAT, GdIntType.INT);
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("leaf_result", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("table"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        receiverType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        receiverType,
                        "table",
                        "key_slot",
                        GdIntType.INT,
                        GdIntType.INT,
                        containerType,
                        null,
                        true
                ),
                List.of()
        );

        var slotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        var instructions = block.getNonTerminatorInstructions();
        var castInsn = assertLirType(CallIntrinsicInsn.class, instructions.get(0), typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(1), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var getKeyedInsn = assertLirType(VariantGetKeyedInsn.class, instructions.get(2), typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);

        // The int key converts to the dictionary's float key type and the access family is KEYED,
        // exactly like a plain subscript on the same typed container.
        assertAll(
                () -> assertEquals("leaf_result", slotId),
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("c_int_to_float", castInsn.intrinsicName()),
                () -> assertEquals("key_slot", onlyVariableOperandId(castInsn.args())),
                () -> assertEquals("table", loadInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(loadInsn.object())),
                () -> assertEquals("leaf_result", LirInstructionOps.resultId(getKeyedInsn)),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(getKeyedInsn.keyedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(castInsn), LirSlot.useId(getKeyedInsn.key()))
        );
    }

    @Test
    void reverseCommitAppliesTypedInstanceContainerSubscriptThroughPropertyRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        session.ensureVariable("element_slot", receiverType);
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("value"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "named-base subscript owner",
                        "receiver_slot",
                        receiverType
                ),
                new FrontendWritableRouteSupport.InstancePropertyLeaf(
                        "element_slot",
                        "value",
                        GdIntType.INT
                ),
                List.of(new FrontendWritableRouteSupport.InstanceContainerSubscriptCommitStep(
                        "receiver_slot",
                        "items",
                        new GdArrayType(GdIntType.INT),
                        "key_slot",
                        GdIntType.INT
                ))
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );
        var instructions = block.getNonTerminatorInstructions();
        var leafStore = assertLirType(StorePropertyInsn.class, instructions.get(0), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(1), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(2), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var commitStoreInsn = assertLirType(StorePropertyInsn.class, instructions.get(3), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        // The mutated element commits back into the typed container reloaded through
        // LoadPropertyInsn, and the whole container always writes back through StorePropertyInsn
        // (no carrier-family elision); the carrier promotes to the receiver slot for any further
        // outer steps.
        assertAll(
                () -> assertEquals("element_slot", carrierSlotId),
                () -> assertEquals(4, instructions.size()),
                () -> assertEquals("value", leafStore.propertyName()),
                () -> assertEquals("element_slot", LirSlot.useId(leafStore.object())),
                () -> assertEquals("rhs_slot", LirSlot.useId(leafStore.value())),
                () -> assertEquals("items", loadInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(loadInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("element_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals("items", commitStoreInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(commitStoreInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(commitStoreInsn.value())),
                () -> assertTrue(instructions.stream().noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                        || instruction instanceof VariantSetNamedInsn<Lir>)),
                () -> assertEquals(2, instructions.stream().filter(StorePropertyInsn.class::isInstance).count())
        );
    }

    @Test
    void reverseCommitWritesBackValueSemanticTypedInstanceContainer() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var receiverType = new GdObjectType("RefCounted");
        session.ensureVariable("receiver_slot", receiverType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("carrier_slot", GdStringType.STRING);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("label"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "named-base subscript owner",
                        "receiver_slot",
                        receiverType
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf("carrier_slot", GdStringType.STRING),
                List.of(new FrontendWritableRouteSupport.InstanceContainerSubscriptCommitStep(
                        "receiver_slot",
                        "label",
                        GdStringType.STRING,
                        "key_slot",
                        GdIntType.INT
                ))
        );

        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                "carrier_slot",
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );
        var instructions = block.getNonTerminatorInstructions();
        var loadInsn = assertLirType(LoadPropertyInsn.class, instructions.get(0), typedInstruction -> (LoadPropertyInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(1), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var storeInsn = assertLirType(StorePropertyInsn.class, instructions.get(2), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        // The typed route writes the whole container back through StorePropertyInsn for every
        // carrier family; reverse commit reloads the container and applies the indexed store first.
        assertAll(
                () -> assertEquals(3, instructions.size()),
                () -> assertEquals("label", loadInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(loadInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("carrier_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals("label", storeInsn.propertyName()),
                () -> assertEquals("receiver_slot", LirSlot.useId(storeInsn.object())),
                () -> assertEquals(LirInstructionOps.resultId(loadInsn), LirSlot.useId(storeInsn.value()))
        );
    }

    @Test
    void writeLeafCommitsNamedSubscriptThroughSharedNamedBaseRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("receiver_slot", GdVariantType.VARIANT);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payloads"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        GdVariantType.VARIANT
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        "payloads",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of()
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var instructions = block.getNonTerminatorInstructions();
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(0), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(1), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(2), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, instructions.get(3), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("receiver_slot", carrierSlotId),
                () -> assertEquals(4, instructions.size()),
                () -> assertEquals("payloads", nameInsn.value()),
                () -> assertEquals("receiver_slot", LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("rhs_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals("receiver_slot", LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setNamedInsn.value()))
        );
    }

    @Test
    void writeLeafPacksObjectReceiverBeforeNamedSubscriptRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var objectType = new GdObjectType("MissingWorker");
        session.ensureVariable("receiver_slot", objectType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payloads"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "attribute-subscript receiver",
                        "receiver_slot",
                        objectType
                ),
                new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        objectType,
                        "payloads",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of()
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var instructions = block.getNonTerminatorInstructions();
        var packInsn = assertLirType(PackVariantInsn.class, instructions.get(0), typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(1), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(2), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(3), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, instructions.get(4), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("receiver_slot", carrierSlotId),
                () -> assertEquals(5, instructions.size()),
                () -> assertEquals("receiver_slot", LirSlot.useId(packInsn.value())),
                () -> assertEquals("payloads", nameInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("rhs_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setNamedInsn.value()))
        );
    }

    @Test
    void reverseCommitPacksObjectReceiverBeforeNamedSubscriptRoute() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        var objectType = new GdObjectType("MissingWorker");
        session.ensureVariable("element_slot", GdVariantType.VARIANT);
        session.ensureVariable("receiver_slot", objectType);
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("value"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "named-base subscript owner",
                        "receiver_slot",
                        objectType
                ),
                new FrontendWritableRouteSupport.InstancePropertyLeaf(
                        "element_slot",
                        "value",
                        GdIntType.INT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "receiver_slot",
                        objectType,
                        "payloads",
                        "key_slot",
                        GdIntType.INT
                ))
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );
        var instructions = block.getNonTerminatorInstructions();
        var leafStore = assertLirType(StorePropertyInsn.class, instructions.get(0), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        var packInsn = assertLirType(PackVariantInsn.class, instructions.get(1), typedInstruction -> (PackVariantInsn<Lir>) typedInstruction);
        var nameInsn = assertLirType(LiteralStringNameInsn.class, instructions.get(2), typedInstruction -> (LiteralStringNameInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(3), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setIndexedInsn = assertLirType(VariantSetIndexedInsn.class, instructions.get(4), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, instructions.get(5), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("element_slot", carrierSlotId),
                () -> assertEquals(6, instructions.size()),
                () -> assertEquals("value", leafStore.propertyName()),
                () -> assertEquals("element_slot", LirSlot.useId(leafStore.object())),
                () -> assertEquals("rhs_slot", LirSlot.useId(leafStore.value())),
                () -> assertEquals("receiver_slot", LirSlot.useId(packInsn.value())),
                () -> assertEquals("payloads", nameInsn.value()),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(getNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(getNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setIndexedInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(setIndexedInsn.index())),
                () -> assertEquals("element_slot", LirSlot.useId(setIndexedInsn.value())),
                () -> assertEquals(LirInstructionOps.resultId(packInsn), LirSlot.useId(setNamedInsn.namedVariant())),
                () -> assertEquals(LirInstructionOps.resultId(nameInsn), LirSlot.useId(setNamedInsn.name())),
                () -> assertEquals(LirInstructionOps.resultId(getNamedInsn), LirSlot.useId(setNamedInsn.value()))
        );
    }

    @Test
    void reverseCommitReusesSubscriptKeyMaterializedDuringLeafRead() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("box_slot", new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT));
        session.ensureVariable("key_slot", GdIntType.INT);
        session.ensureVariable("rhs_slot", GdVariantType.VARIANT);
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
                        null,
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT),
                        null,
                        "key_slot",
                        GdIntType.INT
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                leafSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );

        var instructions = block.getNonTerminatorInstructions();
        var castInsn = assertLirType(CallIntrinsicInsn.class, instructions.getFirst(), typedInstruction -> (CallIntrinsicInsn<Lir>) typedInstruction);
        var getKeyedInsn = assertLirType(VariantGetKeyedInsn.class, instructions.get(1), typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var setKeyedInsn = assertLirType(VariantSetKeyedInsn.class, instructions.get(2), typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);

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
        session.ensureVariable("rhs_slot", GdVariantType.VARIANT);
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
                        null,
                        "key_slot",
                        GdStringType.STRING,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        dictionaryType,
                        null,
                        "key_slot",
                        GdStringType.STRING
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                leafSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );

        var instructions = block.getNonTerminatorInstructions();
        var constructInsn = assertLirType(ConstructBuiltinInsn.class, instructions.getFirst(), typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var getNamedInsn = assertLirType(VariantGetNamedInsn.class, instructions.get(1), typedInstruction -> (VariantGetNamedInsn<Lir>) typedInstruction);
        var setNamedInsn = assertLirType(VariantSetNamedInsn.class, instructions.get(2), typedInstruction -> (VariantSetNamedInsn<Lir>) typedInstruction);
        var constructedKey = session.targetFunction().getVariableById(LirInstructionOps.resultId(constructInsn));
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
        session.ensureVariable("rhs_slot", GdVariantType.VARIANT);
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
                        null,
                        "key_slot",
                        GdStringNameType.STRING_NAME,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.SubscriptCommitStep(
                        "box_slot",
                        dictionaryType,
                        null,
                        "key_slot",
                        GdStringNameType.STRING_NAME
                ))
        );

        var leafSlotId = FrontendWritableRouteSupport.materializeLeafReadInto(session, block, chain, "leaf_result");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                leafSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );

        var instructions = block.getNonTerminatorInstructions();
        var constructInsn = assertLirType(ConstructBuiltinInsn.class, instructions.getFirst(), typedInstruction -> (ConstructBuiltinInsn<Lir>) typedInstruction);
        var getKeyedInsn = assertLirType(VariantGetKeyedInsn.class, instructions.get(1), typedInstruction -> (VariantGetKeyedInsn<Lir>) typedInstruction);
        var setKeyedInsn = assertLirType(VariantSetKeyedInsn.class, instructions.get(2), typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction);
        var constructedKey = session.targetFunction().getVariableById(LirInstructionOps.resultId(constructInsn));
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
    void reverseCommitWritesBackPropertyBaseAndHonorsGateHook() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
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
                        null,
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"))
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );
        var appliedInstructions = block.getNonTerminatorInstructions();
        var storeInsn = assertLirType(StorePropertyInsn.class, appliedInstructions.getLast(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("payload_slot", carrierSlotId),
                () -> assertEquals(2, appliedInstructions.size()),
                () -> assertEquals("payloads", storeInsn.propertyName()),
                () -> assertEquals("self", LirSlot.useId(storeInsn.object())),
                () -> assertEquals("payload_slot", LirSlot.useId(storeInsn.value()))
        );

        var gatedBlock = new LirBasicBlock("gated");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                gatedBlock,
                chain,
                carrierSlotId,
                (_, _) -> false
        );
        assertTrue(gatedBlock.getNonTerminatorInstructions().isEmpty());
    }

    @Test
    void reverseCommitThreadsCarrierAcrossMultipleSteps() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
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
                                null,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );
        var instructions = block.getNonTerminatorInstructions();
        var leafStore = assertLirType(StorePropertyInsn.class, instructions.get(0), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        var indexedStore = assertLirType(VariantSetIndexedInsn.class, instructions.get(1), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var outerStore = assertLirType(StorePropertyInsn.class, instructions.get(2), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals("element_slot", carrierSlotId),
                () -> assertEquals(3, instructions.size()),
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
    void reverseCommitUsesPromotedCarrierWhenGateRejectsInnerButAllowsOuter() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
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
                                null,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var observedCarriers = new ArrayList<String>();
        var gateDecisions = new ArrayList<Boolean>();
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                (_, currentCarrierSlotId) -> {
                    observedCarriers.add(currentCarrierSlotId);
                    var allow = observedCarriers.size() == 2;
                    gateDecisions.add(allow);
                    return allow;
                }
        );
        var instructions = block.getNonTerminatorInstructions();
        var leafStore = assertLirType(StorePropertyInsn.class, instructions.get(0), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        var outerStore = assertLirType(StorePropertyInsn.class, instructions.get(1), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertEquals(List.of("element_slot", "items_slot"), observedCarriers),
                () -> assertEquals(List.of(false, true), gateDecisions),
                () -> assertEquals(2, instructions.size()),
                () -> assertFalse(instructions.stream().anyMatch(VariantSetIndexedInsn.class::isInstance)),
                () -> assertEquals("x", leafStore.propertyName()),
                () -> assertEquals("element_slot", LirSlot.useId(leafStore.object())),
                () -> assertEquals("rhs_slot", LirSlot.useId(leafStore.value())),
                () -> assertEquals("items", outerStore.propertyName()),
                () -> assertEquals("self", LirSlot.useId(outerStore.object())),
                () -> assertEquals("items_slot", LirSlot.useId(outerStore.value()))
        );
    }

    @Test
    void reverseCommitWithRuntimeGateUsesStaticFastPathForConcreteCarrier() throws Exception {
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

        var emitterCalls = new ArrayList<String>();
        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "packed_slot",
                (_, _, _, currentCarrierSlotId) -> {
                    emitterCalls.add(currentCarrierSlotId);
                    return "unused_gate";
                },
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var instructions = block.getNonTerminatorInstructions();
        var storeInsn = assertLirType(StorePropertyInsn.class, instructions.getFirst(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertEquals(List.of(), emitterCalls),
                () -> assertFalse(block.hasTerminator()),
                () -> assertEquals(1, instructions.size()),
                () -> assertEquals("self", LirSlot.useId(storeInsn.object())),
                () -> assertEquals("values", storeInsn.propertyName()),
                () -> assertEquals("packed_slot", LirSlot.useId(storeInsn.value()))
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

        var emitterCalls = new ArrayList<String>();
        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "shared_slot",
                (_, _, _, currentCarrierSlotId) -> {
                    emitterCalls.add(currentCarrierSlotId);
                    return "unused_gate";
                },
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.ASSIGNMENT
        );

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertEquals(List.of(), emitterCalls),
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
                                null,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );
        var blocksBefore = session.targetFunction().getBasicBlockCount();
        var emittedRuntimeGateCarriers = new ArrayList<String>();
        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "element_slot",
                (innerSession, innerBlock, _, currentCarrierSlotId) -> {
                    emittedRuntimeGateCarriers.add(currentCarrierSlotId);
                    var gateSlotId = innerSession.allocateWritableRouteTemp("variant_requires_writeback", GdBoolType.BOOL);
                    innerBlock.appendNonTerminatorInstruction(CallGlobalInsn.lir(
                            gateSlotId,
                            "gdcc_variant_requires_writeback",
                            List.of(new LirSlot(currentCarrierSlotId))
                    ));
                    return gateSlotId;
                },
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );
        var entryInstructions = block.getNonTerminatorInstructions();
        var gateCallInsn = assertLirType(CallGlobalInsn.class, entryInstructions.getFirst(), typedInstruction -> (CallGlobalInsn<Lir>) typedInstruction);
        var entryTerminator = assertLirType(GoIfInsn.class, block.getTerminator(), typedInstruction -> (GoIfInsn<Lir>) typedInstruction);
        var applyBlock = session.requireBlock(LirEdge.labelOf(entryTerminator.yes()));
        var skipBlock = session.requireBlock(LirEdge.labelOf(entryTerminator.no()));
        var continueBlock = session.requireBlock(LirEdge.labelOf(assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction).target()));
        var applyInstructions = applyBlock.getNonTerminatorInstructions();
        var indexedStoreInsn = assertLirType(VariantSetIndexedInsn.class, applyInstructions.getFirst(), typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction);
        var skipTerminator = assertLirType(GotoInsn.class, skipBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction);
        var outerInstructions = continueBlock.getNonTerminatorInstructions();
        var outerStoreInsn = assertLirType(StorePropertyInsn.class, outerInstructions.getFirst(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);

        assertAll(
                () -> assertSame(continueBlock, continuationBlock),
                () -> assertEquals(List.of("element_slot"), emittedRuntimeGateCarriers),
                () -> assertEquals(blocksBefore + 3, session.targetFunction().getBasicBlockCount()),
                () -> assertEquals("gdcc_variant_requires_writeback", gateCallInsn.functionName()),
                () -> assertEquals("element_slot", ((LirSlot) gateCallInsn.args().getFirst()).id()),
                () -> assertEquals(LirInstructionOps.resultId(gateCallInsn), LirSlot.useId(entryTerminator.condition())),
                () -> assertEquals(1, applyInstructions.size()),
                () -> assertEquals("items_slot", LirSlot.useId(indexedStoreInsn.variant())),
                () -> assertEquals("key_slot", LirSlot.useId(indexedStoreInsn.index())),
                () -> assertEquals("element_slot", LirSlot.useId(indexedStoreInsn.value())),
                () -> assertEquals(LirEdge.labelOf(assertLirType(GotoInsn.class, applyBlock.getTerminator(), typedInstruction -> (GotoInsn<Lir>) typedInstruction).target()), LirEdge.labelOf(skipTerminator.target())),
                () -> assertEquals(1, outerInstructions.size()),
                () -> assertEquals("self", LirSlot.useId(outerStoreInsn.object())),
                () -> assertEquals("items", outerStoreInsn.propertyName()),
                () -> assertEquals("items_slot", LirSlot.useId(outerStoreInsn.value()))
        );
    }

    /// The engine-owned property layer of a mutating-call route must skip the packed writeback:
    /// the getter returned a detached copy and the interpreter does not persist the mutation.
    @Test
    void reverseCommitSkipsPackedEnginePropertyStepForMutatingCallGate() throws Exception {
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

        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                "packed_slot",
                FrontendWritableRouteSupport.createStaticCarrierWritebackGate(session)
        );

        assertTrue(block.getNonTerminatorInstructions().isEmpty());
    }

    /// The same packed carrier on a GDCC script property layer keeps the redundant same-identity
    /// store (retained route), anchoring that the engine-property skip is provenance-scoped.
    @Test
    void reverseCommitKeepsPackedScriptPropertyStepForMutatingCallGate() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.targetFunction().addBasicBlock(block);
        session.ensureVariable("packed_slot", GdPackedNumericArrayType.PACKED_INT32_ARRAY);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("payloads"),
                new FrontendWritableRouteSupport.FrontendWritableRoot(
                        "script receiver root",
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                new FrontendWritableRouteSupport.DirectSlotLeaf(
                        "packed_slot",
                        GdPackedNumericArrayType.PACKED_INT32_ARRAY
                ),
                List.of(new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"))
        );

        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                "packed_slot",
                FrontendWritableRouteSupport.createStaticCarrierWritebackGate(session)
        );

        var storeInsn = assertLirType(StorePropertyInsn.class, block.getNonTerminatorInstructions().getFirst(), typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction);
        assertAll(
                () -> assertEquals("self", LirSlot.useId(storeInsn.object())),
                () -> assertEquals("payloads", storeInsn.propertyName()),
                () -> assertEquals("packed_slot", LirSlot.useId(storeInsn.value()))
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

        var emitterCalls = new ArrayList<String>();
        var continuationBlock = FrontendWritableRouteSupport.reverseCommitWithRuntimeGate(
                session,
                block,
                chain,
                "packed_slot",
                (_, _, _, currentCarrierSlotId) -> {
                    emitterCalls.add(currentCarrierSlotId);
                    return "unused_gate";
                },
                FrontendWritableRouteSupport.ReverseCommitRouteOrigin.MUTATING_CALL
        );

        assertAll(
                () -> assertSame(block, continuationBlock),
                () -> assertEquals(List.of(), emitterCalls),
                () -> assertTrue(block.getNonTerminatorInstructions().isEmpty()),
                () -> assertFalse(block.hasTerminator())
        );
    }

    /// The identical engine-property step on an assignment route keeps the writeback: the
    /// interpreter persists `obj.prop[i] = v` through read-modify-write, so only mutating-call
    /// routes may skip.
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
                (_, _, _, _) -> {
                    throw new IllegalStateException("statically packed carrier must never reach the runtime emitter");
                },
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
    void reverseCommitUpdatesCarrierBeforeGatingOuterStep() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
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
                                null,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        var carrierSlotId = FrontendWritableRouteSupport.writeLeaf(session, block, chain, "rhs_slot");
        var observedCarriers = new ArrayList<String>();
        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                carrierSlotId,
                (_, currentCarrierSlotId) -> {
                    observedCarriers.add(currentCarrierSlotId);
                    return observedCarriers.size() == 1;
                }
        );
        var instructions = block.getNonTerminatorInstructions();
        var propertyStores = instructions.stream()
                .filter(StorePropertyInsn.class::isInstance)
                .map(typedInstruction -> (StorePropertyInsn<Lir>) typedInstruction)
                .toList();
        var indexedStores = instructions.stream()
                .filter(VariantSetIndexedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetIndexedInsn<Lir>) typedInstruction)
                .toList();

        assertAll(
                () -> assertEquals(List.of("element_slot", "items_slot"), observedCarriers),
                () -> assertEquals(2, instructions.size()),
                () -> assertEquals(1, propertyStores.size()),
                () -> assertEquals("x", propertyStores.getFirst().propertyName()),
                () -> assertEquals("element_slot", LirSlot.useId(propertyStores.getFirst().object())),
                () -> assertEquals("rhs_slot", LirSlot.useId(propertyStores.getFirst().value())),
                () -> assertEquals(1, indexedStores.size()),
                () -> assertEquals("items_slot", LirSlot.useId(indexedStores.getFirst().variant())),
                () -> assertEquals("key_slot", LirSlot.useId(indexedStores.getFirst().index())),
                () -> assertEquals("element_slot", LirSlot.useId(indexedStores.getFirst().value()))
        );
    }

    /// Value-semantic carriers still apply the static container writeback inline: reverse commit
    /// reloads the shared container through `LoadStaticInsn`, applies the indexed store and
    /// commits through `StoreStaticInsn`, with no Variant named-member instruction. The container
    /// type is honored for key materialization: a `float`-keyed Dictionary converts the `int` key
    /// and stays `KEYED` instead of degrading to the Variant named route.
    @Test
    void reverseCommitAppliesStaticContainerSubscriptThroughStaticStorageRoute() throws Exception {
        var fixture = prepareSessionFixture();
        var session = fixture.session();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("element_slot", GdFloatVectorType.VECTOR2);
        session.ensureVariable("key_slot", GdIntType.INT);
        var containerType = new GdDictionaryType(GdFloatType.FLOAT, GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("vectors"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("static container route", "obj_slot", GdObjectType.OBJECT),
                new FrontendWritableRouteSupport.InstancePropertyLeaf("element_slot", "x", GdFloatVectorType.VECTOR2),
                List.of(
                        new FrontendWritableRouteSupport.StaticContainerSubscriptCommitStep(
                                "RuntimeWritableRouteHelper",
                                "vectors",
                                containerType,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        FrontendWritableRouteSupport.reverseCommit(
                session,
                block,
                chain,
                "element_slot",
                FrontendWritableRouteSupport.ALWAYS_APPLY
        );

        var instructions = block.getNonTerminatorInstructions();
        var staticLoads = instructions.stream()
                .filter(LoadStaticInsn.class::isInstance)
                .map(typedInstruction -> (LoadStaticInsn<Lir>) typedInstruction)
                .toList();
        var staticStores = instructions.stream()
                .filter(StoreStaticInsn.class::isInstance)
                .map(typedInstruction -> (StoreStaticInsn<Lir>) typedInstruction)
                .toList();
        var keyedStores = instructions.stream()
                .filter(VariantSetKeyedInsn.class::isInstance)
                .map(typedInstruction -> (VariantSetKeyedInsn<Lir>) typedInstruction)
                .toList();
        assertAll(
                () -> assertEquals(1, staticLoads.size()),
                () -> assertEquals("RuntimeWritableRouteHelper", staticLoads.getFirst().className()),
                () -> assertEquals("vectors", staticLoads.getFirst().staticName()),
                () -> assertEquals(1, keyedStores.size()),
                () -> assertEquals(LirInstructionOps.resultId(staticLoads.getFirst()), LirSlot.useId(keyedStores.getFirst().keyedVariant())),
                () -> assertNotEquals("key_slot", LirSlot.useId(keyedStores.getFirst().key()),
                        "float-keyed container must materialize a converted key slot"),
                () -> assertEquals("element_slot", LirSlot.useId(keyedStores.getFirst().value())),
                () -> assertEquals(1, staticStores.size()),
                () -> assertEquals("RuntimeWritableRouteHelper", staticStores.getFirst().className()),
                () -> assertEquals("vectors", staticStores.getFirst().staticName()),
                () -> assertEquals(LirInstructionOps.resultId(staticLoads.getFirst()), LirSlot.useId(staticStores.getFirst().value())),
                // The reverse-commit scratch must carry the declared container type, never
                // Variant, or the backend static load/store assignability checks reject it.
                () -> assertEquals(
                        containerType,
                        fixture.function().getVariableById(LirInstructionOps.resultId(staticLoads.getFirst())).type()
                ),
                () -> assertEquals(
                        containerType,
                        fixture.function().getVariableById(LirSlot.useId(staticStores.getFirst().value())).type()
                ),
                () -> assertTrue(instructions.stream()
                        .noneMatch(instruction -> instruction instanceof VariantGetNamedInsn<Lir>
                                || instruction instanceof VariantSetNamedInsn<Lir>))
        );
    }

    @Test
    void reverseCommitFailsFastWhenStaticContainerSubscriptCommitIsNotTerminal() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("value_slot", GdVariantType.VARIANT);
        session.ensureVariable("key_slot", GdIntType.INT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("value"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("malformed route", "value_slot", GdVariantType.VARIANT),
                new FrontendWritableRouteSupport.DirectSlotLeaf("value_slot", GdVariantType.VARIANT),
                List.of(
                        new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"),
                        new FrontendWritableRouteSupport.StaticContainerSubscriptCommitStep(
                                "RuntimeWritableRouteHelper",
                                "payloads",
                                GdVariantType.VARIANT,
                                "key_slot",
                                GdIntType.INT
                        )
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> FrontendWritableRouteSupport.reverseCommit(
                        session,
                        block,
                        chain,
                        "value_slot",
                        FrontendWritableRouteSupport.ALWAYS_APPLY
                )
        );

        assertTrue(exception.getMessage().contains("StaticContainerSubscriptCommitStep"));
    }

    @Test
    void reverseCommitFailsFastWhenStaticPropertyCommitIsNotTerminal() throws Exception {
        var session = prepareSession();
        var block = new LirBasicBlock("entry");
        session.ensureVariable("value_slot", GdVariantType.VARIANT);
        var chain = new FrontendWritableRouteSupport.FrontendWritableAccessChain(
                identifier("value"),
                new FrontendWritableRouteSupport.FrontendWritableRoot("malformed route", "value_slot", GdVariantType.VARIANT),
                new FrontendWritableRouteSupport.DirectSlotLeaf("value_slot", GdVariantType.VARIANT),
                List.of(
                        new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", "payloads"),
                        new FrontendWritableRouteSupport.StaticPropertyCommitStep("RuntimeWritableRouteHelper", "payload")
                )
        );

        var exception = assertThrows(
                IllegalStateException.class,
                () -> FrontendWritableRouteSupport.reverseCommit(
                        session,
                        block,
                        chain,
                        "value_slot",
                        FrontendWritableRouteSupport.ALWAYS_APPLY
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
                        null,
                        " ",
                        GdIntType.INT,
                        GdVariantType.VARIANT
                )
        );
        var staticOwnerWithoutMember = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        null,
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT,
                        GdVariantType.VARIANT,
                        "MissingWorker"
                )
        );
        var blankProperty = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.InstancePropertyCommitStep("self", " ")
        );
        var typedInstanceWithoutMember = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        null,
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT,
                        new GdArrayType(GdIntType.INT),
                        null,
                        true
                )
        );
        var typedInstanceWithStaticOwner = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT,
                        new GdArrayType(GdIntType.INT),
                        "MissingWorker",
                        true
                )
        );
        var typedInstanceWithVariantContainer = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.SubscriptLeaf(
                        "receiver_slot",
                        GdVariantType.VARIANT,
                        "items",
                        "key_slot",
                        GdIntType.INT,
                        GdVariantType.VARIANT,
                        GdVariantType.VARIANT,
                        null,
                        true
                )
        );
        var typedInstanceCommitWithVariantContainer = assertThrows(
                IllegalArgumentException.class,
                () -> new FrontendWritableRouteSupport.InstanceContainerSubscriptCommitStep(
                        "receiver_slot",
                        "items",
                        GdVariantType.VARIANT,
                        "key_slot",
                        GdIntType.INT
                )
        );

        assertAll(
                () -> assertTrue(blankKey.getMessage().contains("keySlotId")),
                () -> assertTrue(staticOwnerWithoutMember.getMessage().contains("memberNameOrNull")),
                () -> assertTrue(blankProperty.getMessage().contains("propertyName")),
                () -> assertTrue(typedInstanceWithoutMember.getMessage().contains("memberNameOrNull")),
                () -> assertTrue(typedInstanceWithStaticOwner.getMessage().contains("staticOwnerNameOrNull")),
                () -> assertTrue(typedInstanceWithVariantContainer.getMessage().contains("containerSourceType")),
                () -> assertTrue(typedInstanceCommitWithVariantContainer.getMessage().contains("containerType"))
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

    private static <T extends LirInstruction<Lir>> T assertLirType(
            Class<?> type, LirInstruction<Lir> instruction, Function<LirInstruction<Lir>, T> narrow
    ) {
        assertInstanceOf(type, instruction);
        return narrow.apply(instruction);
    }
}
