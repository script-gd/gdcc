package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.consumer.HirPublicationCases;
import gd.script.gdcc.hir.verify.HirVerificationView;
import gd.script.gdcc.hir.verify.HirVerificationView.BlockView;
import gd.script.gdcc.hir.verify.HirVerifierAssertions;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.ownership;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static org.junit.jupiter.api.Assertions.*;

class HirFunctionValidationTest implements HirTypeValidationCases, HirPublicationCases, HirVariadicInstallationCases {
    @Test
    @SuppressWarnings("DataFlowIssue")
    void lambdaConstructionRequiresBothNamesEvenForAnEmptyCaptureList() {
        var builder = voidFunction("make");
        var result = define(builder, "cb", new GdCallableType());
        assertThrows(NullPointerException.class, () -> new HirConstructLambdaInsn(null, "Owner", "cb", List.of()));
        assertThrows(NullPointerException.class, () -> new HirConstructLambdaInsn(result, null, "cb", List.of()));
        assertThrows(NullPointerException.class, () -> new HirConstructLambdaInsn(result, "Owner", null, List.of()));
        for (var blank : List.of("", " ", "\u0085", "\u00A0", "\u2007", "\u202F")) {
            assertThrows(IllegalArgumentException.class, () -> new HirConstructLambdaInsn(result, blank, "cb", List.of()));
            assertThrows(IllegalArgumentException.class, () -> new HirConstructLambdaInsn(result, "Owner", blank, List.of()));
        }
        var entry = placeEntry(builder);
        builder.appendInstruction(entry, new HirConstructLambdaInsn(result, "Not-a-class", "cb", List.of()));
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var invalid = assertThrows(InvalidHirFunctionException.class, builder::finish);
        assertTrue(invalid.getMessage().contains("lambda owner"), invalid::getMessage);
    }

    @Test
    void lambdaCaptureReadsAreCheckedOnInstallationAndInInstructionOrder() {
        var builder = voidFunction("make");
        var entry = placeEntry(builder);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var result = define(builder, "cb", new GdCallableType());
        var input = define(builder, "value", GdIntType.INT);
        var read = new HirUse(input.id());
        var other = voidFunction("other").allocateValue("value");
        var foreign = new HirConstructLambdaInsn(result, "Owner", "cb", List.of(read, new HirUse(other)));
        assertRejectedWithoutMutation(builder, IllegalArgumentException.class, () -> builder.appendInstruction(entry, foreign));
        var body = builder.takeEditableFunction();
        var construction = new HirConstructLambdaInsn(result, "Owner", "cb", List.of(read));
        body.insertInstruction(entry, 0, construction);
        var installed = body.blocks().getFirst().instructions().getFirst();
        assertThrows(IllegalArgumentException.class, () -> body.replaceInstruction(entry, 0, foreign));
        assertSame(installed, body.blocks().getFirst().instructions().getFirst());
        var undefined = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(undefined.getMessage().contains("undefined value"), undefined::getMessage);
        var literal = new LiteralIntInsn<>(input, 1);
        body.appendInstruction(entry, literal);
        var early = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(early.getMessage().contains("defined before use"), early::getMessage);
        body.removeInstruction(entry, 1);
        body.insertInstruction(entry, 0, literal);
        assertTrue(body.freeze().isFrozen());
    }

    @Test
    void capturesCannotReadAValueDefinedOnlyOnTheOtherBranch() {
        var builder = voidFunction("make", GdBoolType.BOOL);
        var condition = define(builder, "flag", GdBoolType.BOOL);
        var entry = placeEntry(builder, condition);
        var yes = placeBlock(builder, "yes");
        var no = placeBlock(builder, "no");
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(condition.id()),
                new HirEdge(yes, List.of()), new HirEdge(no, List.of())));
        var local = define(builder, "local", GdIntType.INT);
        builder.appendInstruction(yes, new LiteralIntInsn<>(local, 7));
        builder.setTerminator(yes, new ReturnInsn<>(null));
        builder.appendInstruction(no, new HirConstructLambdaInsn(define(builder, "cb", new GdCallableType()),
                "Owner", "cb", List.of(new HirUse(condition.id()), new HirUse(local.id()))));
        builder.setTerminator(no, new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, builder::finish);
        assertTrue(failure.getMessage().contains("capture 2"), failure::getMessage);
        assertTrue(failure.getMessage().contains("does not dominate"), failure::getMessage);
    }

    @Test
    void standaloneLambdaSignatureRetainsItsCaptureBoundaryAndAllEntryTypes() {
        var types = new ArrayList<GdType>(List.of(GdIntType.INT, GdIntType.INT));
        var signature = new HirFunctionSignature(types, List.of(TRIVIAL, TRIVIAL), GdVoidType.VOID, null, false, true, 1);
        types.clear();
        assertEquals(List.of(GdIntType.INT, GdIntType.INT), signature.parameterTypes());
        assertTrue(signature.isLambda());
        assertEquals(1, signature.captureCount());
        assertFalse(new HirFunctionSignature(List.of(), List.of(), GdVoidType.VOID, null).isLambda());
        for (var count : List.of(-1, 3)) {
            assertThrows(IllegalArgumentException.class, () ->
                    new HirFunctionSignature(signature.parameterTypes(),
                            signature.parameterOwnerships(), signature.returnType(), signature.returnOwnership(), false, true, count));
        }
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionSignature(signature.parameterTypes(),
                        signature.parameterOwnerships(), signature.returnType(), signature.returnOwnership(), false, false, 1));
    }

    @Test
    void verificationViewPreservesExplicitEntryAndOrderedSeedInstructionsWithForwardReferences() {
        var signature = new HirFunctionSignature(List.of(GdBoolType.BOOL, GdIntType.INT),
                List.of(TRIVIAL, TRIVIAL), GdIntType.INT, TRIVIAL);
        var builder = new HirFunctionBuilder("choose", signature);
        var entry = builder.allocateBlock("entry");
        var whenTrue = builder.allocateBlock("yes");
        var whenFalse = builder.allocateBlock("no");
        var join = builder.allocateBlock("join");
        var flag = new HirDef(builder.allocateValue("flag"), GdBoolType.BOOL, TRIVIAL);
        var fallback = new HirDef(builder.allocateValue("fallback"), GdIntType.INT, TRIVIAL);
        var first = new HirDef(builder.allocateValue("first"), GdIntType.INT, TRIVIAL);
        var second = new HirDef(builder.allocateValue("second"), GdIntType.INT, TRIVIAL);
        var result = new HirDef(builder.allocateValue("result"), GdIntType.INT, TRIVIAL);

        builder.setEntryBlock(entry);
        builder.addBlock(whenFalse, List.of());
        var fallbackJump = new GotoInsn<>(new HirEdge(join, List.of(new HirUse(fallback.id()))));
        builder.setTerminator(whenFalse, fallbackJump);

        builder.addBlock(entry, List.of(flag, fallback));
        var branch = new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(whenTrue, List.of()), new HirEdge(whenFalse, List.of()));
        builder.setTerminator(entry, branch);

        builder.addBlock(whenTrue, List.of());
        var resultJump = new GotoInsn<>(new HirEdge(join, List.of(new HirUse(second.id()))));
        builder.setTerminator(whenTrue, resultJump);
        var firstLiteral = new LiteralIntInsn<>(first, 7L);
        var secondLiteral = new LiteralIntInsn<>(second, 19L);
        builder.appendInstruction(whenTrue, firstLiteral);
        builder.appendInstruction(whenTrue, secondLiteral);

        builder.addBlock(join, List.of(result));
        var finish = new ReturnInsn<>(new HirUse(result.id()));
        builder.setTerminator(join, finish);

        var view = builder.verificationView();
        assertEquals("choose", view.name());
        assertEquals(List.of(GdBoolType.BOOL, GdIntType.INT), view.signature().parameterTypes());
        assertSame(GdIntType.INT, view.signature().returnType());
        assertSame(entry, view.entryBlockId());
        assertEquals(List.of(whenFalse, entry, whenTrue, join), view.blocks().stream().map(BlockView::id).toList());

        var falseBlock = view.blocks().getFirst();
        var fallbackTerminator = falseBlock.terminator();
        assertNotNull(fallbackTerminator);
        var viewFallbackJump = assertInstanceOf(GotoInsn.class, fallbackTerminator);
        var fallbackEdge = assertInstanceOf(HirEdge.class, viewFallbackJump.target());
        assertEquals(fallbackJump, viewFallbackJump);
        assertSame(fallback.id(), fallbackEdge.args().getFirst().id());

        var entryBlock = view.blocks().get(1);
        assertEquals(List.of(flag, fallback), entryBlock.parameters());
        assertTrue(entryBlock.instructions().isEmpty());
        var entryTerminator = entryBlock.terminator();
        assertNotNull(entryTerminator);
        var viewBranch = assertInstanceOf(GoIfInsn.class, entryTerminator);
        var yes = assertInstanceOf(HirEdge.class, viewBranch.yes());
        var no = assertInstanceOf(HirEdge.class, viewBranch.no());
        assertEquals(branch, viewBranch);
        assertSame(whenTrue, yes.targetBlockId());
        assertSame(whenFalse, no.targetBlockId());

        var trueBlock = view.blocks().get(2);
        assertEquals(List.of(firstLiteral, secondLiteral), trueBlock.instructions());
        var resultTerminator = trueBlock.terminator();
        assertNotNull(resultTerminator);
        var viewResultJump = assertInstanceOf(GotoInsn.class, resultTerminator);
        var resultEdge = assertInstanceOf(HirEdge.class, viewResultJump.target());
        assertEquals(resultJump, viewResultJump);
        assertSame(join, resultEdge.targetBlockId());
        assertEquals(List.of(new HirUse(second.id())), resultEdge.args());

        var joinBlock = view.blocks().getLast();
        assertEquals(List.of(result), joinBlock.parameters());
        var returnTerminator = joinBlock.terminator();
        assertNotNull(returnTerminator);
        var viewReturn = assertInstanceOf(ReturnInsn.class, returnTerminator);
        var returnValue = assertInstanceOf(HirUse.class, viewReturn.returnValue());
        assertEquals(finish, viewReturn);
        assertSame(result.id(), returnValue.id());
        assertDoesNotThrow(() -> HirVerifierAssertions.validateStructure(view));
    }

    @Test
    void sameDisplayNamesKeepSeparateIdentitiesAndBranchArguments() {
        var builder = new HirFunctionBuilder("choose",
                new HirFunctionSignature(List.of(GdBoolType.BOOL, GdIntType.INT, GdIntType.INT),
                        List.of(TRIVIAL, TRIVIAL, TRIVIAL), GdVoidType.VOID, null));
        var entry = builder.allocateBlock("entry");
        var firstBlock = builder.allocateBlock("next");
        var secondBlock = builder.allocateBlock("next");
        var left = builder.allocateValue("item");
        var right = builder.allocateValue("item");
        var flag = new HirDef(builder.allocateValue("flag"), GdBoolType.BOOL, TRIVIAL);
        var firstParameter = new HirDef(builder.allocateValue("first"), GdIntType.INT, TRIVIAL);
        var secondParameter = new HirDef(builder.allocateValue("second"), GdIntType.INT, TRIVIAL);
        builder.addBlock(entry, List.of(flag, new HirDef(left, GdIntType.INT, TRIVIAL), new HirDef(right, GdIntType.INT, TRIVIAL)));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(firstBlock, List.of(new HirUse(left), new HirUse(right))),
                new HirEdge(firstBlock, List.of(new HirUse(right), new HirUse(left)))));
        builder.addBlock(firstBlock, List.of(firstParameter, secondParameter));
        builder.setTerminator(firstBlock, new GotoInsn<>(new HirEdge(secondBlock, List.of())));
        builder.addBlock(secondBlock, List.of());
        builder.setTerminator(secondBlock, new ReturnInsn<>(null));

        var view = builder.verificationView();
        assertNotEquals(left, right);
        assertNotEquals(firstBlock, secondBlock);
        assertEquals("item", view.valueNames().get(left));
        assertEquals("item", view.valueNames().get(right));
        assertEquals("next", view.blockNames().get(firstBlock));
        assertEquals("next", view.blockNames().get(secondBlock));
        assertEquals(List.of(entry, firstBlock, secondBlock), view.blocks().stream().map(BlockView::id).toList());

        var terminator = view.blocks().getFirst().terminator();
        assertNotNull(terminator);
        var branch = assertInstanceOf(GoIfInsn.class, terminator);
        var yes = assertInstanceOf(HirEdge.class, branch.yes());
        var no = assertInstanceOf(HirEdge.class, branch.no());
        assertSame(firstBlock, yes.targetBlockId());
        assertSame(firstBlock, no.targetBlockId());
        assertEquals(List.of(new HirUse(left), new HirUse(right)), yes.args());
        assertEquals(List.of(new HirUse(right), new HirUse(left)), no.args());
        assertEquals(new GotoInsn<>(new HirEdge(secondBlock, List.of())), view.blocks().get(1).terminator());

        HirVerifierAssertions.assertEntryBranchOrder(view, entry, firstBlock, yes, no);
    }

    @Test
    void verificationViewIsLiveReadOnlyAndIsolatedFromCallerLists() {
        var parameterTypes = new ArrayList<GdType>(List.of(GdIntType.INT));
        var signature = new HirFunctionSignature(parameterTypes, List.of(TRIVIAL), GdVoidType.VOID, null);
        var builder = new HirFunctionBuilder("liveView", signature);
        var entry = builder.allocateBlock("entry");
        var parameter = new HirDef(builder.allocateValue("input"), GdIntType.INT, TRIVIAL);
        var parameters = new ArrayList<>(List.of(parameter));
        builder.addBlock(entry, parameters);

        var view = builder.verificationView();
        var blocks = view.blocks();
        var entryView = blocks.getFirst();
        var instructions = entryView.instructions();
        var blockNames = view.blockNames();
        var valueNames = view.valueNames();
        assertNull(view.entryBlockId());
        assertEquals(1, blocks.size());
        assertSame(entry, entryView.id());
        assertNull(entryView.terminator());

        parameterTypes.set(0, GdBoolType.BOOL);
        parameters.clear();
        assertEquals(List.of(GdIntType.INT), view.signature().parameterTypes());
        assertEquals(List.of(parameter), entryView.parameters());

        builder.setEntryBlock(entry);
        assertSame(entry, view.entryBlockId());
        assertEquals(1, blockNames.size());
        assertEquals(1, valueNames.size());
        var later = builder.allocateBlock("later");
        var laterValue = builder.allocateValue("laterValue");
        assertEquals("later", blockNames.get(later));
        assertEquals("laterValue", valueNames.get(laterValue));
        assertEquals(1, blocks.size());
        assertTrue(instructions.isEmpty());

        builder.addBlock(later, List.of());
        var literal = new LiteralIntInsn<>(new HirDef(laterValue, GdIntType.INT, TRIVIAL), 7L);
        builder.appendInstruction(entry, literal);
        var jump = new GotoInsn<>(new HirEdge(later, List.of()));
        builder.setTerminator(entry, jump);

        assertEquals(List.of(entry, later), blocks.stream().map(BlockView::id).toList());
        assertEquals(List.of(parameter), entryView.parameters());
        assertEquals(List.of(literal), instructions);
        assertSame(jump, entryView.terminator());
        assertThrows(UnsupportedOperationException.class, () -> view.signature().parameterTypes().clear());
        assertThrows(UnsupportedOperationException.class, blocks::clear);
        assertThrows(UnsupportedOperationException.class, () -> entryView.parameters().clear());
        assertThrows(UnsupportedOperationException.class, instructions::clear);
        assertThrows(UnsupportedOperationException.class, blockNames::clear);
        assertThrows(UnsupportedOperationException.class, valueNames::clear);
    }

    @Test
    void foreignHandlesWithMatchingNamesAreRejectedWithoutPartialWrites() {
        var signature = new HirFunctionSignature(List.of(GdBoolType.BOOL, GdIntType.INT),
                List.of(TRIVIAL, TRIVIAL), GdIntType.INT, TRIVIAL);
        var local = new HirFunctionBuilder("local", signature);
        var foreign = new HirFunctionBuilder("foreign", signature);
        var entry = local.allocateBlock("entry");
        var target = local.allocateBlock("target");
        var foreignEntry = foreign.allocateBlock("entry");
        var foreignTarget = foreign.allocateBlock("target");
        var flag = new HirDef(local.allocateValue("flag"), GdBoolType.BOOL, TRIVIAL);
        var input = new HirDef(local.allocateValue("input"), GdIntType.INT, TRIVIAL);
        var result = new HirDef(local.allocateValue("result"), GdIntType.INT, TRIVIAL);
        var foreignFlag = new HirDef(foreign.allocateValue("flag"), GdBoolType.BOOL, TRIVIAL);
        var foreignInput = new HirDef(foreign.allocateValue("input"), GdIntType.INT, TRIVIAL);
        var foreignResult = new HirDef(foreign.allocateValue("result"), GdIntType.INT, TRIVIAL);
        local.addBlock(entry, List.of(flag, input));
        local.setEntryBlock(entry);
        foreign.addBlock(foreignEntry, List.of(foreignFlag, foreignInput));
        foreign.setEntryBlock(foreignEntry);
        foreign.addBlock(foreignTarget, List.of(foreignResult));
        var prior = new LiteralIntInsn<>(new HirDef(local.allocateValue("prior"), GdIntType.INT, TRIVIAL), 11L);
        local.appendInstruction(entry, prior);

        var use = new HirUse(input.id());
        var foreignUse = new HirUse(foreignInput.id());
        var condition = new HirUse(flag.id());
        var edge = new HirEdge(target, List.of(use));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.setEntryBlock(foreignEntry));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.addBlock(foreignTarget, List.of(result)));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.addBlock(target, List.of(foreignResult)));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.appendInstruction(foreignEntry, prior));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.appendInstruction(entry, new LiteralIntInsn<>(foreignResult, 19L)));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.setTerminator(entry, new GotoInsn<>(new HirEdge(foreignTarget, List.of(use)))));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.setTerminator(entry, new GoIfInsn<>(new HirUse(foreignFlag.id()), edge, edge)));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.setTerminator(entry, new GoIfInsn<>(condition, edge,
                        new HirEdge(target, List.of(foreignUse)))));
        assertRejectedWithoutMutation(local, IllegalArgumentException.class,
                () -> local.setTerminator(entry, new ReturnInsn<>(foreignUse)));

        local.setTerminator(entry, new GoIfInsn<>(condition, edge, edge));
        local.addBlock(target, List.of(result));
        local.setTerminator(target, new ReturnInsn<>(new HirUse(result.id())));
        var view = local.verificationView();
        assertSame(entry, view.entryBlockId());
        assertEquals(List.of(prior), view.blocks().getFirst().instructions());
        assertEquals(List.of(result), view.blocks().getLast().parameters());
    }

    @Test
    void builderRejectsDuplicatePlacementAndTerminatorWithoutOverwritingBlock() {
        var builder = new HirFunctionBuilder("edit", new HirFunctionSignature(List.of(GdIntType.INT),
                List.of(TRIVIAL), GdVoidType.VOID, null));
        var entry = builder.allocateBlock("entry");
        var parameter = new HirDef(builder.allocateValue("input"), GdIntType.INT, TRIVIAL);
        builder.addBlock(entry, List.of(parameter));
        builder.setEntryBlock(entry);
        var literal = new LiteralIntInsn<>(new HirDef(builder.allocateValue("result"), GdIntType.INT, TRIVIAL), 7L);
        builder.appendInstruction(entry, literal);
        var terminator = new ReturnInsn<Hir>(null);

        assertRejectedWithoutMutation(builder, IllegalArgumentException.class,
                () -> builder.appendInstruction(entry, terminator));
        builder.setTerminator(entry, terminator);
        assertRejectedWithoutMutation(builder, IllegalStateException.class,
                () -> builder.addBlock(entry, List.of()));
        assertRejectedWithoutMutation(builder, IllegalStateException.class,
                () -> builder.setTerminator(entry, new GotoInsn<>(new HirEdge(entry, List.of()))));
        var block = builder.verificationView().blocks().getFirst();
        assertEquals(List.of(parameter), block.parameters());
        assertEquals(List.of(literal), block.instructions());
        assertEquals(terminator, block.terminator());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "null")
    void distinguishesDisplayNamesInDuplicateBlockPlacement(@Nullable String name) {
        var builder = voidFunction("duplicatePlacement");
        var entry = name == null ? builder.allocateBlock() : builder.allocateBlock(name);
        builder.addBlock(entry, List.of());

        var failure = assertThrows(IllegalStateException.class, () -> builder.addBlock(entry, List.of()));
        var label = name == null ? "unnamed block" : "block '" + name + "'";
        assertEquals(label + " has already been placed", failure.getMessage());
    }

    @Test
    void validatesReachableNonEntryLoopWithBlockArguments() {
        var builder = voidFunction("repeat", GdBoolType.BOOL, GdIntType.INT);
        var flag = define(builder, "flag", GdBoolType.BOOL);
        var start = define(builder, "start", GdIntType.INT);
        var current = define(builder, "current", GdIntType.INT);
        var entry = placeEntry(builder, flag, start);
        var head = placeBlock(builder, "head", current);
        var step = placeBlock(builder, "step");
        var done = placeBlock(builder, "done");

        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(start.id())))));
        builder.setTerminator(head, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(step, List.of()), new HirEdge(done, List.of())));
        builder.setTerminator(step, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(current.id())))));
        builder.setTerminator(done, new ReturnInsn<>(null));

        assertDoesNotThrow(() -> HirVerifierAssertions.validateStructure(builder.verificationView()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsEntryThatIsNotSelectedOrNotPlaced(boolean selectUnplacedEntry) {
        var builder = voidFunction("badEntry");
        var block = placeBlock(builder, "body");
        builder.setTerminator(block, new ReturnInsn<>(null));
        if (selectUnplacedEntry) {
            builder.setEntryBlock(builder.allocateBlock("unplaced"));
            assertInvalidStructure(builder.verificationView(), "entry", "block 'unplaced'", "not been placed");
        } else {
            assertInvalidStructure(builder.verificationView(), "missing entry block");
        }
    }

    @Test
    void rejectsWrongEntryParameterCount() {
        var builder = voidFunction("badEntryCount", GdIntType.INT);
        var entry = placeEntry(builder);
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "parameters", "expected 1", "got 0");
    }

    @Test
    void acceptsWrongEntryParameterTypeAtItsPosition() {
        var builder = voidFunction("badEntryType", GdBoolType.BOOL, GdIntType.INT);
        var flag = define(builder, "flag", GdBoolType.BOOL);
        var wrong = define(builder, "wrong", GdFloatType.FLOAT);
        var entry = placeEntry(builder, flag, wrong);
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertTrue(builder.finish().isFrozen());
    }

    @Test
    void rejectsDuplicatePlacedBlockIdentityInVerifierInput() {
        var builder = voidFunction("duplicateBlock");
        var entry = placeEntry(builder);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var view = builder.verificationView();
        var block = view.blocks().getFirst();
        var duplicate = new MalformedFunctionView(view, List.of(block, block));

        assertInvalidStructure(duplicate, "block 'entry'", "duplicate block");
    }

    @Test
    void rejectsTerminatorInOrdinaryInstructionListInVerifierInput() {
        var builder = voidFunction("wrongRegion");
        var entry = placeEntry(builder);
        var end = new ReturnInsn<Hir>(null);
        builder.setTerminator(entry, end);
        var view = builder.verificationView();
        var block = new MalformedBlockView(entry, view.blocks().getFirst().parameters(), List.of(end), end);
        var wrongRegion = new MalformedFunctionView(view, List.of(block));

        assertInvalidStructure(wrongRegion, "block 'entry'", "instruction 1", "terminator");
    }

    @Test
    void rejectsBlockWithoutTerminator() {
        var builder = voidFunction("unterminated");
        var entry = placeEntry(builder);
        var tail = placeBlock(builder, "tail");
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(tail, List.of())));

        assertInvalidStructure(builder.verificationView(), "block 'tail'", "missing terminator");
    }

    @Test
    void rejectsEdgeToRegisteredButUnplacedTarget() {
        var builder = voidFunction("missingTarget");
        var entry = placeEntry(builder);
        var target = builder.allocateBlock("unplaced");
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(target, List.of())));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "goto edge", "block 'unplaced'", "unknown target");
    }

    @Test
    void rejectsBackEdgeToEntry() {
        var builder = voidFunction("badBackEdge");
        var entry = placeEntry(builder);
        var tail = placeBlock(builder, "tail");
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(tail, List.of())));
        builder.setTerminator(tail, new GotoInsn<>(new HirEdge(entry, List.of())));

        assertInvalidStructure(builder.verificationView(), "block 'tail'", "goto edge", "block 'entry'", "predecessor");
    }

    @Test
    void rejectsUnreachableCycleEvenWhenEveryBlockHasAnIncomingEdgeWithinIt() {
        var builder = voidFunction("isolatedCycle");
        var entry = placeEntry(builder);
        var first = placeBlock(builder, "isolatedHead");
        var second = placeBlock(builder, "isolatedStep");
        builder.setTerminator(entry, new ReturnInsn<>(null));
        builder.setTerminator(first, new GotoInsn<>(new HirEdge(second, List.of())));
        builder.setTerminator(second, new GotoInsn<>(new HirEdge(first, List.of())));

        assertInvalidStructure(builder.verificationView(), "block 'isolated", "unreachable");
    }

    @Test
    void rejectsDuplicateBlockParameterDefinition() {
        var builder = voidFunction("duplicateParameter", GdIntType.INT, GdIntType.INT);
        var value = define(builder, "shared", GdIntType.INT);
        var entry = placeEntry(builder, value, value);
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "parameter 2", "duplicate definition", "'shared'");
    }

    @Test
    void rejectsResultRedefiningBlockParameter() {
        var builder = voidFunction("parameterRedefined", GdIntType.INT);
        var value = define(builder, "shared", GdIntType.INT);
        var entry = placeEntry(builder, value);
        builder.appendInstruction(entry, new LiteralIntInsn<>(value, 7L));
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "instruction 1", "duplicate definition", "'shared'");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"shared", "null"})
    void rejectsResultRedefiningEarlierResult(@Nullable String name) {
        var builder = voidFunction("resultRedefined");
        var id = name == null ? builder.allocateValue() : builder.allocateValue(name);
        var value = new HirDef(id, GdIntType.INT, TRIVIAL);
        var entry = placeEntry(builder);
        builder.appendInstruction(entry, new LiteralIntInsn<>(value, 7L));
        builder.appendInstruction(entry, new LiteralIntInsn<>(value, 19L));
        builder.setTerminator(entry, new ReturnInsn<>(null));

        var label = name == null ? "unnamed value" : "value '" + name + "'";
        assertInvalidStructure(builder.verificationView(),
                "block 'entry' (#1), instruction 2 result: duplicate definition of " + label + ";",
                "first defined at Function 'resultRedefined', block 'entry' (#1), instruction 1 result");
    }

    @Test
    void rejectsEdgeArgumentThatWasRegisteredButNeverDefined() {
        var builder = voidFunction("missingDefinition");
        var entry = placeEntry(builder);
        var parameter = define(builder, "input", GdIntType.INT);
        var target = placeBlock(builder, "target", parameter);
        var undefined = new HirUse(builder.allocateValue("undefined"));
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(target, List.of(undefined))));
        builder.setTerminator(target, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "goto edge", "argument 1", "undefined value");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void rejectsEdgeWithTooFewOrTooManyArguments(int actualCount) {
        var builder = voidFunction("badEdgeArity", GdIntType.INT);
        var value = define(builder, "input", GdIntType.INT);
        var parameter = define(builder, "parameter", GdIntType.INT);
        var entry = placeEntry(builder, value);
        var target = placeBlock(builder, "target", parameter);
        var use = new HirUse(value.id());
        var args = actualCount == 0 ? List.<HirUse>of() : List.of(use, use);
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(target, args)));
        builder.setTerminator(target, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "goto edge", "block 'target'",
                "expected 1", "got " + actualCount);
    }

    @Test
    void acceptsMismatchedSecondArgumentOfFalseEdgeEvenWhenTrueEdgeHasSameTarget() {
        var builder = voidFunction("badFalseEdge", GdBoolType.BOOL, GdIntType.INT, GdIntType.INT, GdFloatType.FLOAT);
        var flag = define(builder, "flag", GdBoolType.BOOL);
        var left = define(builder, "left", GdIntType.INT);
        var right = define(builder, "right", GdIntType.INT);
        var wrong = define(builder, "wrong", GdFloatType.FLOAT);
        var entry = placeEntry(builder, flag, left, right, wrong);
        var first = define(builder, "first", GdIntType.INT);
        var second = define(builder, "second", GdIntType.INT);
        var join = placeBlock(builder, "join", first, second);
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(join, List.of(new HirUse(left.id()), new HirUse(right.id()))),
                new HirEdge(join, List.of(new HirUse(right.id()), new HirUse(wrong.id())))));
        builder.setTerminator(join, new ReturnInsn<>(null));

        assertTrue(builder.finish().isFrozen());
    }

    @Test
    void rejectsLiteralIntWithoutResult() {
        var builder = voidFunction("missingLiteralResult");
        var entry = placeEntry(builder);
        builder.appendInstruction(entry, new LiteralIntInsn<>(null, 7L));
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "instruction 1", "literal_int", "result", "got none");
    }

    @Test
    void acceptsLiteralIntWithNonIntResult() {
        var builder = voidFunction("badLiteralResult");
        var entry = placeEntry(builder);
        var result = define(builder, "result", GdBoolType.BOOL);
        builder.appendInstruction(entry, new LiteralIntInsn<>(result, 7L));
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertTrue(builder.finish().isFrozen());
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    void rejectsGotoWithoutEdge() {
        var builder = voidFunction("missingGotoEdge");
        var entry = placeEntry(builder);
        builder.setTerminator(entry, new GotoInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "goto edge", "got none");
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    void rejectsGoIfWithoutCondition() {
        var builder = voidFunction("missingCondition");
        var entry = placeEntry(builder);
        var target = placeBlock(builder, "target");
        var edge = new HirEdge(target, List.of());
        builder.setTerminator(entry, new GoIfInsn<>(null, edge, edge));
        builder.setTerminator(target, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'", "go_if condition", "got none");
    }

    @Test
    void acceptsGoIfWithNonBoolCondition() {
        var builder = voidFunction("badCondition", GdIntType.INT);
        var input = define(builder, "input", GdIntType.INT);
        var entry = placeEntry(builder, input);
        var target = placeBlock(builder, "target");
        var edge = new HirEdge(target, List.of());
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(input.id()), edge, edge));
        builder.setTerminator(target, new ReturnInsn<>(null));

        assertTrue(builder.finish().isFrozen());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("DataFlowIssue")
    void rejectsGoIfWithOneMissingEdge(boolean missingTrueEdge) {
        var builder = voidFunction("missingBranchEdge", GdBoolType.BOOL);
        var flag = define(builder, "flag", GdBoolType.BOOL);
        var entry = placeEntry(builder, flag);
        var target = placeBlock(builder, "target");
        var edge = new HirEdge(target, List.of());
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                missingTrueEdge ? null : edge, missingTrueEdge ? edge : null));
        builder.setTerminator(target, new ReturnInsn<>(null));

        assertInvalidStructure(builder.verificationView(), "block 'entry'",
                missingTrueEdge ? "go_if true edge" : "go_if false edge",
                "got none");
    }

    @Test
    void acceptsVoidReturnWithValue() {
        var builder = voidFunction("valueInVoidReturn", GdIntType.INT);
        var value = define(builder, "input", GdIntType.INT);
        var entry = placeEntry(builder, value);
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(value.id())));

        assertTrue(builder.finish().isFrozen());
    }

    @Test
    void acceptsNonVoidReturnWithoutValue() {
        var builder = new HirFunctionBuilder("missingReturnValue", new HirFunctionSignature(List.of(),
                List.of(), GdIntType.INT, TRIVIAL));
        var entry = placeEntry(builder);
        builder.setTerminator(entry, new ReturnInsn<>(null));

        assertTrue(builder.finish().isFrozen());
    }

    @Test
    void acceptsReturnWithDifferentType() {
        var signature = new HirFunctionSignature(List.of(GdFloatType.FLOAT), List.of(TRIVIAL), GdIntType.INT, TRIVIAL);
        var builder = new HirFunctionBuilder("badReturnType", signature);
        var value = define(builder, "input", GdFloatType.FLOAT);
        var entry = placeEntry(builder, value);
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(value.id())));

        assertTrue(builder.finish().isFrozen());
    }

    private static HirFunctionBuilder voidFunction(String name, GdType... parameterTypes) {
        return new HirFunctionBuilder(name, new HirFunctionSignature(List.of(parameterTypes),
                Arrays.stream(parameterTypes).map(HirModuleDeclarationFixtures::ownership).toList(), GdVoidType.VOID, null));
    }

    private static HirDef define(HirFunctionBuilder builder, String name, GdType type) {
        return new HirDef(builder.allocateValue(name), type, Objects.requireNonNull(ownership(type)));
    }

    private static BlockId placeBlock(HirFunctionBuilder builder, String name, HirDef... parameters) {
        var id = builder.allocateBlock(name);
        builder.addBlock(id, List.of(parameters));
        return id;
    }

    private static BlockId placeEntry(HirFunctionBuilder builder, HirDef... parameters) {
        var id = placeBlock(builder, "entry", parameters);
        builder.setEntryBlock(id);
        return id;
    }

    private static void assertInvalidStructure(HirVerificationView view, String... fragments) {
        var failure = assertThrows(InvalidHirFunctionException.class,
                () -> HirVerifierAssertions.validateStructure(view));
        var message = failure.getMessage();
        assertNotNull(message);
        assertTrue(message.contains("'" + view.name() + "'"), () -> "Missing function name in: " + message);
        for (var fragment : fragments) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    private static void assertRejectedWithoutMutation(
            HirFunctionBuilder builder, Class<? extends RuntimeException> error, Executable edit
    ) {
        var view = builder.verificationView();
        var entry = view.entryBlockId();
        var blockNames = Map.copyOf(view.blockNames());
        var valueNames = Map.copyOf(view.valueNames());
        var blocks = view.blocks().stream().map(BlockView::id).toList();
        var parameters = view.blocks().stream().map(block -> List.copyOf(block.parameters())).toList();
        var instructions = view.blocks().stream().map(block -> List.copyOf(block.instructions())).toList();
        var terminators = view.blocks().stream().map(BlockView::terminator).toList();

        assertThrows(error, edit);
        assertSame(entry, view.entryBlockId());
        assertEquals(blockNames, view.blockNames());
        assertEquals(valueNames, view.valueNames());
        assertEquals(blocks, view.blocks().stream().map(BlockView::id).toList());
        for (var i = 0; i < blocks.size(); i++) {
            var block = view.blocks().get(i);
            assertEquals(parameters.get(i), block.parameters());
            assertEquals(instructions.get(i), block.instructions());
            assertSame(terminators.get(i), block.terminator());
        }
    }

    /// Test-only view for shapes the builder rejects before validation.
    ///
    /// @param name         the source function name
    /// @param signature    the source signature
    /// @param entryBlockId the source entry identity
    /// @param blocks       the deliberately malformed placement list
    /// @param blockNames   the source block registrations
    /// @param valueNames   the source value registrations
    private record MalformedFunctionView(
            String name,
            HirFunctionSignature signature,
            BlockId entryBlockId,
            List<BlockView> blocks,
            Map<BlockId, String> blockNames,
            Map<ValueId, String> valueNames
    ) implements HirVerificationView {
        private MalformedFunctionView(HirVerificationView source, List<BlockView> blocks) {
            this(source.name(), source.signature(), source.entryBlockId(), blocks,
                    source.blockNames(), source.valueNames());
        }
    }

    /// Test-only block that can hold a terminator in its ordinary instruction list.
    ///
    /// @param id           the source block identity
    /// @param parameters   the source block parameters
    /// @param instructions the deliberately malformed ordinary instruction list
    /// @param terminator   the block's separate terminator
    private record MalformedBlockView(
            BlockId id,
            List<HirDef> parameters,
            List<HirInstruction<Hir>> instructions,
            HirTerminator<Hir> terminator
    ) implements BlockView {
    }
}
