package gd.script.gdcc.hir.consumer;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.hir.HirFunction;
import gd.script.gdcc.hir.HirFunctionBuilder;
import gd.script.gdcc.hir.HirFunctionSignature;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/// Exercises validated publication from outside the HIR implementation package.
public interface HirPublicationCases {
    @Test
    default void publishesDiamondWithExplicitNonFirstEntry() {
        var diamond = diamond(DiamondUse.JOIN_PARAMETER);
        var function = diamond.builder().finish();
        assertEquals("choose", function.name());
        assertEquals(new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT), function.signature());
        assertSame(diamond.entry(), function.entryBlockId());
        assertEquals(List.of(diamond.no(), diamond.entry(), diamond.yes(), diamond.join()),
                function.blocks().stream().map(HirFunction.Block::id).toList());

        var entry = function.blocks().get(1);
        assertEquals(List.of(diamond.flag()), entry.parameters());
        assertTrue(entry.instructions().isEmpty());
        assertEquals(new GoIfInsn<>(new HirUse(diamond.flag().id()),
                new HirEdge(diamond.yes(), List.of()), new HirEdge(diamond.no(), List.of())), entry.terminator());

        var yes = function.blocks().get(2);
        var no = function.blocks().getFirst();
        assertEquals(List.of(new LiteralIntInsn<>(diamond.yesResult(), 1L)), yes.instructions());
        assertEquals(List.of(new LiteralIntInsn<>(diamond.noResult(), 0L)), no.instructions());
        assertEquals(new HirEdge(diamond.join(), List.of(new HirUse(diamond.yesResult().id()))), gotoEdge(yes));
        assertEquals(new HirEdge(diamond.join(), List.of(new HirUse(diamond.noResult().id()))), gotoEdge(no));

        var join = function.blocks().getLast();
        assertEquals(List.of(diamond.joinResult()), join.parameters());
        assertEquals(new ReturnInsn<>(new HirUse(diamond.joinResult().id())), join.terminator());
    }

    @Test
    default void publishesBothSameTargetBranchesWithTheirOwnArgumentOrder() {
        var fixture = sameTarget(false);
        var function = fixture.builder().finish();
        var entry = function.blocks().getFirst();
        assertSame(fixture.entry(), function.entryBlockId());
        assertSame(fixture.entry(), entry.id());
        var branch = assertInstanceOf(GoIfInsn.class, entry.terminator());
        var yes = assertInstanceOf(HirEdge.class, branch.yes());
        var no = assertInstanceOf(HirEdge.class, branch.no());
        assertSame(fixture.join(), yes.targetBlockId());
        assertSame(fixture.join(), no.targetBlockId());
        assertEquals(List.of(fixture.a(), fixture.b()), yes.args().stream().map(HirUse::id).toList());
        assertEquals(List.of(fixture.b(), fixture.a()), no.args().stream().map(HirUse::id).toList());
    }

    @Test
    default void refusesPublicationWhenOnlySecondFalseEdgeArgumentHasWrongType() {
        assertInvalidPublication(sameTarget(true).builder(), "'sameTarget'", "block 'entry'",
                "go_if false edge", "block 'join'", "argument 2", "expected int", "got float");
    }

    @Test
    default void publishesMinimalBackEdgeUsingHeaderParameter() {
        var loop = loop(false);
        var function = loop.builder().finish();
        assertSame(loop.entry(), function.entryBlockId());
        assertEquals(List.of(loop.entry(), loop.head(), loop.step(), loop.exit()),
                function.blocks().stream().map(HirFunction.Block::id).toList());
        var entry = function.blocks().getFirst();
        var head = function.blocks().get(1);
        var step = function.blocks().get(2);
        var exit = function.blocks().getLast();
        assertEquals(List.of(new LiteralIntInsn<>(loop.initial(), 0L)), entry.instructions());
        assertEquals(new HirEdge(loop.head(), List.of(new HirUse(loop.initial().id()))), gotoEdge(entry));
        assertEquals(List.of(loop.index()), head.parameters());
        var branch = assertInstanceOf(GoIfInsn.class, head.terminator());
        var indexArgument = List.of(new HirUse(loop.index().id()));
        assertEquals(new HirEdge(loop.step(), List.of()), branch.yes());
        assertEquals(new HirEdge(loop.exit(), indexArgument), branch.no());
        assertTrue(step.instructions().isEmpty());
        assertEquals(new HirEdge(loop.head(), indexArgument), gotoEdge(step));
        assertEquals(List.of(loop.exitResult()), exit.parameters());
        assertEquals(new ReturnInsn<>(new HirUse(loop.exitResult().id())), exit.terminator());
    }

    @Test
    default void publishesCountingLoopWithAnAddOnItsBackEdge() throws IOException {
        var builder = new HirFunctionBuilder("count",
                new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT));
        var entry = builder.allocateBlock("entry");
        var head = builder.allocateBlock("head");
        var step = builder.allocateBlock("step");
        var exit = builder.allocateBlock("exit");
        var again = definition(builder, "again", GdBoolType.BOOL);
        var zero = definition(builder, "zero", GdIntType.INT);
        var one = definition(builder, "one", GdIntType.INT);
        var i = definition(builder, "i", GdIntType.INT);
        var next = definition(builder, "next", GdIntType.INT);
        var r = definition(builder, "r", GdIntType.INT);
        var add = new BinaryOpInsn<>(next, GodotOperator.ADD, new HirUse(i.id()), new HirUse(one.id()));
        var returned = new ReturnInsn<>(new HirUse(r.id()));
        builder.addBlock(entry, List.of(again));
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, new LiteralIntInsn<>(zero, 0L));
        builder.appendInstruction(entry, new LiteralIntInsn<>(one, 1L));
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(zero.id())))));
        builder.addBlock(head, List.of(i));
        builder.setTerminator(head, new GoIfInsn<>(new HirUse(again.id()),
                new HirEdge(step, List.of()), new HirEdge(exit, List.of(new HirUse(i.id())))));
        builder.addBlock(step, List.of());
        builder.appendInstruction(step, add);
        builder.setTerminator(step, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(next.id())))));
        builder.addBlock(exit, List.of(r));
        builder.setTerminator(exit, returned);

        var function = builder.finish(operatorFacts());

        assertTrue(function.isFrozen());
        assertSame(entry, function.entryBlockId());
        var blocks = function.blocks();
        assertEquals(List.of(entry, head, step, exit), blocks.stream().map(HirFunction.Block::id).toList());
        assertEquals(List.of(new LiteralIntInsn<>(zero, 0L), new LiteralIntInsn<>(one, 1L)),
                blocks.getFirst().instructions());
        assertEquals(new HirEdge(head, List.of(new HirUse(zero.id()))), gotoEdge(blocks.getFirst()));
        assertEquals(List.of(i), blocks.get(1).parameters());
        assertEquals(new GoIfInsn<>(new HirUse(again.id()),
                new HirEdge(step, List.of()), new HirEdge(exit, List.of(new HirUse(i.id())))),
                blocks.get(1).terminator());
        assertSame(add, blocks.get(2).instructions().getFirst());
        assertEquals(new HirEdge(head, List.of(new HirUse(next.id()))), gotoEdge(blocks.get(2)));
        assertEquals(List.of(r), blocks.getLast().parameters());
        assertEquals(returned, blocks.getLast().terminator());
    }

    @Test
    default void refusesPublicationWhenAddReadsItsOwnResult() throws IOException {
        refusesAddBeforeDefinition(true);
    }

    @Test
    default void refusesPublicationWhenAddReadsALaterInstructionResult() throws IOException {
        refusesAddBeforeDefinition(false);
    }

    @Test
    default void diagnosesAddSelfUseBeforeALaterInvalidLineNumber() throws IOException {
        var facts = operatorFacts();
        var selfUseBeforeBadLine = addBeforeOptionalBadLine(true, true);
        assertAddSelfUse(assertThrows(InvalidHirFunctionException.class, () -> selfUseBeforeBadLine.finish(facts)));

        var validAddBeforeBadLine = addBeforeOptionalBadLine(false, true);
        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, () -> validAddBeforeBadLine.finish(facts)),
                "block 'entry'", "instruction 2", "line_number", "positive line number", "got 0");
    }

    @Test
    default void diagnosesAddSelfUseBeforeMissingOperatorFacts() {
        assertAddSelfUse(assertThrows(InvalidHirFunctionException.class, addBeforeOptionalBadLine(true, false)::finish));

        assertInvalidPublication(addBeforeOptionalBadLine(false, false), "block 'entry'", "instruction 1", "binary_op",
                "unsupported static signature", "ADD");
    }

    @Test
    default void refusesPublicationWhenEntryUsesHeaderParameterBeforeItDominates() {
        assertInvalidPublication(loop(true).builder(), "'repeat'", "block 'entry'", "goto edge", "block 'head'",
                "argument 1", "'index'", "does not dominate");
    }

    @Test
    default void refusesPublicationWhenSiblingDefinitionDoesNotDominateEdgeSender() {
        assertInvalidPublication(diamond(DiamondUse.SIBLING_EDGE_ARGUMENT).builder(), "'choose'",
                "block 'no'", "goto edge", "block 'join'", "argument 1", "'yesResult'", "does not dominate");
    }

    @Test
    default void refusesJoinReturnDefinedByOnlyItsFirstPredecessor() {
        // The false block supplies the first incoming edge, but the true branch reaches the join without it.
        assertInvalidPublication(diamond(DiamondUse.FIRST_PREDECESSOR_RETURN).builder(), "'choose'",
                "block 'join'", "return", "'noResult'", "does not dominate");
    }

    @Test
    default void checksDominanceAtBranchConditionsAndReturnValues() {
        assertDoesNotThrow(() -> terminalUses(TerminatorUse.VALID).finish());
        assertAll(
                () -> assertInvalidPublication(terminalUses(TerminatorUse.CONDITION), "'terminalUses'",
                        "block 'check'", "go_if condition", "'siblingFlag'", "does not dominate"),
                () -> assertInvalidPublication(terminalUses(TerminatorUse.RETURN), "'terminalUses'",
                        "block 'done'", "return", "'siblingResult'", "does not dominate"));
    }

    @Test
    default void finishIsolatesCallerListsAndRetiresBuilderEvenAfterThaw() {
        var signatureTypes = new ArrayList<GdType>(List.of(GdIntType.INT, GdBoolType.BOOL));
        var builder = new HirFunctionBuilder("frozen", new HirFunctionSignature(signatureTypes, GdVoidType.VOID));
        var entry = builder.allocateBlock("entry");
        var exit = builder.allocateBlock("exit");
        var unplaced = builder.allocateBlock("unplaced");
        var undefined = builder.allocateValue("undefined");
        var input = definition(builder, "input", GdIntType.INT);
        var flag = definition(builder, "flag", GdBoolType.BOOL);
        var exitParameter = definition(builder, "exitParameter", GdIntType.INT);
        var result = definition(builder, "result", GdIntType.INT);
        var saved = definition(builder, "saved", GdIntType.INT);
        var parameters = new ArrayList<>(List.of(input, flag));
        var arguments = new ArrayList<>(List.of(new HirUse(result.id())));
        builder.addBlock(entry, parameters);
        builder.setEntryBlock(entry);
        builder.addBlock(exit, List.of(exitParameter));
        var literal = new LiteralIntInsn<>(result, 7L);
        var savedLiteral = new LiteralIntInsn<>(saved, 3L);
        builder.appendInstruction(entry, literal);
        builder.appendInstruction(entry, savedLiteral);
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(exit, arguments)));
        builder.setTerminator(exit, new ReturnInsn<>(null));

        var function = builder.finish();
        assertTrue(function.isFrozen());
        signatureTypes.clear();
        parameters.clear();
        arguments.set(0, new HirUse(input.id()));
        assertThrows(IllegalStateException.class, () -> builder.allocateValue("added"));
        assertThrows(IllegalStateException.class, builder::finish);
        assertThrows(IllegalStateException.class, builder::takeEditableFunction);

        assertEquals("frozen", function.name());
        assertEquals(new HirFunctionSignature(List.of(GdIntType.INT, GdBoolType.BOOL), GdVoidType.VOID),
                function.signature());
        assertSame(entry, function.entryBlockId());
        var blocks = function.blocks();
        assertEquals(List.of(entry, exit), blocks.stream().map(HirFunction.Block::id).toList());
        var frozenEntry = blocks.getFirst();
        var frozenExit = blocks.getLast();
        var frozenEdge = gotoEdge(frozenEntry);
        assertEquals(List.of(input, flag), frozenEntry.parameters());
        assertEquals(List.of(literal, savedLiteral), frozenEntry.instructions());
        assertSame(exit, frozenEdge.targetBlockId());
        assertEquals(List.of(new HirUse(result.id())), frozenEdge.args());
        assertEquals(List.of(exitParameter), frozenExit.parameters());
        assertEquals(new ReturnInsn<>(null), frozenExit.terminator());
        assertEquals("entry", function.blockName(entry));
        assertEquals("exit", function.blockName(exit));
        assertEquals("input", function.valueName(input.id()));
        assertEquals("flag", function.valueName(flag.id()));
        assertEquals("result", function.valueName(result.id()));
        assertEquals("saved", function.valueName(saved.id()));
        assertEquals("exitParameter", function.valueName(exitParameter.id()));
        assertNull(function.blockName(unplaced));
        assertNull(function.valueName(undefined));

        assertThrows(UnsupportedOperationException.class, () -> function.signature().parameterTypes().clear());
        assertThrows(UnsupportedOperationException.class, blocks::clear);
        assertThrows(UnsupportedOperationException.class, frozenEntry.parameters()::clear);
        assertThrows(UnsupportedOperationException.class, frozenEntry.instructions()::clear);
        assertThrows(UnsupportedOperationException.class, () -> frozenEdge.args().clear());

        function.thaw();
        assertThrows(IllegalStateException.class, () -> builder.addBlock(unplaced, List.of()));
        assertThrows(IllegalStateException.class, builder::finish);
        assertThrows(IllegalStateException.class, builder::takeEditableFunction);
        var added = new LiteralIntInsn<>(new HirDef(undefined, GdIntType.INT), 23L);
        function.addBlock(unplaced, List.of());
        function.appendInstruction(unplaced, added);
        function.setTerminator(unplaced, new ReturnInsn<>(null));
        function.setTerminator(exit, new GotoInsn<>(new HirEdge(unplaced, List.of())));

        assertSame(function, function.freeze());
        assertEquals(List.of(entry, exit, unplaced), blocks.stream().map(HirFunction.Block::id).toList());
        assertSame(entry, function.entryBlockId());
        assertSame(unplaced, gotoEdge(frozenExit).targetBlockId());
        assertEquals(List.of(added), blocks.getLast().instructions());
        assertEquals("unplaced", function.blockName(unplaced));
        assertEquals("undefined", function.valueName(undefined));
    }

    @Test
    default void editsAndRefreezesTheSameFunctionWithStableBlockViews() {
        var originalSignature = new HirFunctionSignature(List.of(GdIntType.INT, GdBoolType.BOOL), GdVoidType.VOID);
        var function = HirFunction.create("edit", originalSignature);
        assertFalse(function.isFrozen());
        assertNull(function.entryBlockId());
        var entry = function.allocateBlock("entry");
        var exit = function.allocateBlock("exit");
        var spare = function.allocateBlock("spare");
        var input = definition(function, "input", GdIntType.INT);
        var unused = definition(function, "unused", GdBoolType.BOOL);
        var result = definition(function, "result", GdIntType.INT);
        var exitParam = definition(function, "exitParam", GdIntType.INT);
        var spareResult = definition(function, "spareResult", GdIntType.INT);
        function.addBlock(entry, List.of(input, unused));
        function.addBlock(exit, List.of(exitParam));
        function.setEntryBlock(entry);
        var blocks = function.blocks();
        var entryBlock = blocks.getFirst();
        var exitBlock = blocks.getLast();
        var params = entryBlock.parameters();
        var instructions = entryBlock.instructions();
        assertNull(entryBlock.terminator());
        var literal = new LiteralIntInsn<>(result, 7L);
        var rewrittenLiteral = new LiteralIntInsn<>(result, 19L);
        var spareLiteral = new LiteralIntInsn<>(spareResult, 29L);
        var oldEdge = new HirEdge(exit, List.of(new HirUse(result.id())));
        var newEdge = new HirEdge(exit, List.of(new HirUse(input.id())));
        function.appendInstruction(entry, literal);
        function.setTerminator(entry, new GotoInsn<>(oldEdge));
        function.setTerminator(exit, new ReturnInsn<>(null));

        var blockIterator = blocks.iterator();
        assertSame(entryBlock, blockIterator.next());
        var instructionIterator = instructions.listIterator();
        assertEquals(literal, instructionIterator.next());
        var shortened = new HirFunctionSignature(List.of(GdIntType.INT), GdVoidType.VOID);
        assertSame(function, function.freeze());
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertAll(
                () -> assertThrows(IllegalStateException.class, () -> function.allocateBlock("newBlock")),
                () -> assertThrows(IllegalStateException.class, () -> function.allocateValue("newValue")),
                () -> assertThrows(IllegalStateException.class, () -> function.setSignature(shortened)),
                () -> assertThrows(IllegalStateException.class, () -> function.addBlock(spare, List.of())),
                () -> assertThrows(IllegalStateException.class, () -> function.removeBlock(exit)),
                () -> assertThrows(IllegalStateException.class, () -> function.setEntryBlock(exit)),
                () -> assertThrows(IllegalStateException.class, () -> function.setBlockParameters(entry, List.of(input))),
                () -> assertThrows(IllegalStateException.class, () -> function.moveBlock(exit, 0)),
                () -> assertThrows(IllegalStateException.class, () -> function.appendInstruction(entry, spareLiteral)),
                () -> assertThrows(IllegalStateException.class, () -> function.insertInstruction(entry, 0, spareLiteral)),
                () -> assertThrows(IllegalStateException.class, () -> function.replaceInstruction(entry, 0, rewrittenLiteral)),
                () -> assertThrows(IllegalStateException.class, () -> function.removeInstruction(entry, 0)),
                () -> assertThrows(IllegalStateException.class, () -> function.setTerminator(entry, new GotoInsn<>(newEdge))),
                () -> assertThrows(IllegalStateException.class, () -> function.clearTerminator(entry)),
                () -> assertThrows(UnsupportedOperationException.class, blockIterator::remove),
                () -> assertThrows(UnsupportedOperationException.class, () -> instructionIterator.set(rewrittenLiteral)),
                () -> assertThrows(UnsupportedOperationException.class, () -> instructionIterator.add(rewrittenLiteral)),
                () -> assertThrows(UnsupportedOperationException.class, instructionIterator::remove),
                () -> assertThrows(UnsupportedOperationException.class, () -> blocks.subList(0, 1).clear()),
                () -> assertThrows(UnsupportedOperationException.class, params::clear));
        assertEquals(originalSignature, function.signature());
        assertEquals(List.of(entryBlock, exitBlock), blocks);
        assertEquals(List.of(input, unused), params);
        assertEquals(List.of(literal), instructions);
        assertEquals(oldEdge, gotoEdge(entryBlock));
        assertNull(function.blockName(spare));
        assertNull(function.valueName(spareResult.id()));

        function.thaw();
        function.thaw();
        assertFalse(function.isFrozen());
        assertThrows(UnsupportedOperationException.class, instructions::clear);
        var replacementParams = new ArrayList<>(List.of(input));
        function.setBlockParameters(entry, replacementParams);
        replacementParams.clear();
        assertInvalidFreeze(function, "'edit'", "block 'entry'", "expected 2 entry block parameters", "got 1");
        assertFalse(function.isFrozen());
        assertEquals(originalSignature, function.signature());
        assertEquals(List.of(input), params);
        function.setSignature(shortened);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());

        function.thaw();
        function.moveBlock(exit, 0);
        function.replaceInstruction(entry, 0, rewrittenLiteral);
        function.clearTerminator(entry);
        assertNull(entryBlock.terminator());
        assertInvalidFreeze(function, "'edit'", "block 'entry'", "missing terminator");
        assertFalse(function.isFrozen());
        function.setTerminator(entry, new GotoInsn<>(newEdge));

        assertEquals(List.of(exitBlock, entryBlock), blocks);
        assertSame(exitBlock, function.blocks().getFirst());
        assertSame(entryBlock, function.blocks().getLast());
        assertSame(entry, function.entryBlockId());
        assertEquals("edit", function.name());
        assertEquals(shortened, function.signature());
        assertEquals(List.of(input), params);
        assertEquals(List.of(rewrittenLiteral), instructions);
        assertEquals(newEdge, gotoEdge(entryBlock));
        assertEquals(List.of(new HirUse(result.id())), oldEdge.args());
        assertEquals("result", function.valueName(result.id()));
        assertNull(function.valueName(unused.id()));
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertThrows(IllegalStateException.class, () -> function.replaceInstruction(entry, 0, literal));
        assertEquals(List.of(rewrittenLiteral), instructions);
    }

    @Test
    default void removingAReferencedDefinitionRequiresRepairBeforeRefreeze() {
        var function = HirFunction.create("removeDefinition", new HirFunctionSignature(List.of(), GdIntType.INT));
        var entry = function.allocateBlock("entry");
        var result = definition(function, "result", GdIntType.INT);
        var literal = new LiteralIntInsn<>(result, 7L);
        var retained = new LiteralIntInsn<>(definition(function, "retained", GdIntType.INT), 19L);
        var returned = new ReturnInsn<>(new HirUse(result.id()));
        function.addBlock(entry, List.of());
        function.setEntryBlock(entry);
        function.appendInstruction(entry, literal);
        function.appendInstruction(entry, retained);
        function.setTerminator(entry, returned);
        assertSame(function, function.freeze());
        var block = function.blocks().getFirst();
        var instructions = block.instructions();

        function.thaw();
        function.removeInstruction(entry, 0);
        assertEquals(List.of(retained), instructions);
        assertNull(function.valueName(result.id()));
        assertEquals(returned, block.terminator());
        assertInvalidFreeze(function, "'removeDefinition'", "block 'entry'", "return", "undefined value 'result'");
        assertFalse(function.isFrozen());

        function.insertInstruction(entry, 0, literal);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertEquals(List.of(literal, retained), instructions);
        assertEquals("result", function.valueName(result.id()));
        assertEquals(returned, block.terminator());
    }

    @Test
    default void removingTheEntryRetiresItsIdentityAndAllowsANewEntry() {
        var function = HirFunction.create("removeEntry",
                new HirFunctionSignature(List.of(GdIntType.INT), GdIntType.INT));
        var entry = function.allocateBlock("entry");
        var oldParam = definition(function, "oldParam", GdIntType.INT);
        var oldResult = definition(function, "oldResult", GdIntType.INT);
        function.addBlock(entry, List.of(oldParam));
        function.setEntryBlock(entry);
        function.appendInstruction(entry, new LiteralIntInsn<>(oldResult, 7L));
        function.setTerminator(entry, new ReturnInsn<>(new HirUse(oldResult.id())));
        assertSame(function, function.freeze());
        var blocks = function.blocks();

        function.thaw();
        function.removeBlock(entry);
        assertNull(function.entryBlockId());
        assertNull(function.blockName(entry));
        assertNull(function.valueName(oldParam.id()));
        assertNull(function.valueName(oldResult.id()));
        assertThrows(IllegalArgumentException.class, () -> function.addBlock(entry, List.of(oldParam)));
        assertTrue(blocks.isEmpty());
        assertInvalidFreeze(function, "'removeEntry'", "missing entry block");
        assertFalse(function.isFrozen());

        var replacement = function.allocateBlock("entry");
        var input = definition(function, "input", GdIntType.INT);
        assertNotSame(entry, replacement);
        function.addBlock(replacement, List.of(input));
        function.setEntryBlock(replacement);
        var returned = new ReturnInsn<>(new HirUse(input.id()));
        function.setTerminator(replacement, returned);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertSame(replacement, function.entryBlockId());
        assertEquals(List.of(replacement), blocks.stream().map(HirFunction.Block::id).toList());
        assertEquals("entry", function.blockName(replacement));
        assertNull(function.blockName(entry));

        function.thaw();
        var target = function.allocateBlock("target");
        function.addBlock(target, List.of());
        var jump = new GotoInsn<>(new HirEdge(target, List.of()));
        function.setTerminator(replacement, jump);
        function.setTerminator(target, returned);
        assertSame(function, function.freeze());
        var sender = blocks.getFirst();

        function.thaw();
        function.removeBlock(target);
        assertEquals(List.of(sender), blocks);
        assertNull(function.blockName(target));
        assertEquals(jump, sender.terminator());
        assertInvalidFreeze(function, "'removeEntry'", "block 'entry'", "goto edge", "unknown target");
        assertFalse(function.isFrozen());

        function.setTerminator(replacement, returned);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertSame(replacement, function.entryBlockId());
        assertEquals(returned, sender.terminator());
    }

    @Test
    default void freezeRechecksDominanceAfterAddingABypassAndCanBeRepaired() {
        var function = HirFunction.create("reroute",
                new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT));
        var entry = function.allocateBlock("entry");
        var define = function.allocateBlock("define");
        var bridge = function.allocateBlock("bridge");
        var join = function.allocateBlock("join");
        var flag = definition(function, "flag", GdBoolType.BOOL);
        var result = definition(function, "result", GdIntType.INT);
        function.addBlock(entry, List.of(flag));
        function.addBlock(define, List.of());
        function.addBlock(bridge, List.of());
        function.addBlock(join, List.of());
        function.setEntryBlock(entry);
        var toDefine = new HirEdge(define, List.of());
        var toBridge = new HirEdge(bridge, List.of());
        var toJoin = new HirEdge(join, List.of());
        var condition = new HirUse(flag.id());
        function.setTerminator(entry, new GotoInsn<>(toDefine));
        function.appendInstruction(define, new LiteralIntInsn<>(result, 7L));
        function.setTerminator(define, new GoIfInsn<>(condition, toBridge, toJoin));
        function.setTerminator(bridge, new GotoInsn<>(toJoin));
        function.setTerminator(join, new ReturnInsn<>(new HirUse(result.id())));
        assertSame(function, function.freeze());

        var entryBlock = function.blocks().getFirst();
        var bypass = new GoIfInsn<>(condition, toDefine, toBridge);
        function.thaw();
        function.setTerminator(entry, bypass);
        assertInvalidFreeze(function, "'reroute'", "block 'join'", "return", "'result'", "does not dominate");
        assertFalse(function.isFrozen());
        assertEquals(bypass, entryBlock.terminator());

        var local = definition(function, "local", GdIntType.INT);
        var replacement = new LiteralIntInsn<>(local, 19L);
        function.appendInstruction(join, replacement);
        var returned = new ReturnInsn<>(new HirUse(local.id()));
        function.setTerminator(join, returned);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertEquals(bypass, entryBlock.terminator());
        assertEquals(List.of(replacement), function.blocks().getLast().instructions());
        assertEquals(returned, function.blocks().getLast().terminator());
    }

    @Test
    default void freezeRechecksEdgeTypesAfterThawAndAllowsRepair() {
        var fixture = sameTarget(false);
        var function = fixture.builder().finish();
        var entry = function.blocks().getFirst();
        var initial = assertInstanceOf(GoIfInsn.class, entry.terminator());
        var condition = assertInstanceOf(HirUse.class, initial.condition());
        var yes = assertInstanceOf(HirEdge.class, initial.yes());
        var no = assertInstanceOf(HirEdge.class, initial.no());
        var floating = entry.parameters().getLast().id();
        var wrong = new GoIfInsn<>(condition, yes,
                new HirEdge(fixture.join(), List.of(new HirUse(fixture.b()), new HirUse(floating))));

        function.thaw();
        function.setTerminator(fixture.entry(), wrong);
        assertInvalidFreeze(function, "'sameTarget'", "block 'entry'", "go_if false edge",
                "block 'join'", "argument 2", "expected int", "got float");
        assertFalse(function.isFrozen());
        assertEquals(wrong, entry.terminator());

        function.setTerminator(fixture.entry(), new GoIfInsn<>(condition, yes, no));
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertEquals(initial, entry.terminator());
    }

    @Test
    default void failedFinishKeepsBuilderEditableUntilItHandsOffTheSameIds() {
        var builder = new HirFunctionBuilder("handoff", new HirFunctionSignature(List.of(), GdVoidType.VOID));
        var entry = builder.allocateBlock("entry");
        builder.addBlock(entry, List.of());
        builder.setEntryBlock(entry);
        assertInvalidPublication(builder, "'handoff'", "block 'entry'", "missing terminator");
        var value = definition(builder, "value", GdIntType.INT);
        var literal = new LiteralIntInsn<>(value, 13L);
        builder.appendInstruction(entry, literal);

        var function = builder.takeEditableFunction();
        assertFalse(function.isFrozen());
        assertSame(entry, function.entryBlockId());
        var block = function.blocks().getFirst();
        assertSame(entry, block.id());
        assertEquals(List.of(literal), block.instructions());
        assertNull(block.terminator());
        assertEquals("value", function.valueName(value.id()));
        assertThrows(IllegalStateException.class, () -> builder.setTerminator(entry, new ReturnInsn<>(null)));
        assertThrows(IllegalStateException.class, builder::finish);
        assertThrows(IllegalStateException.class, builder::takeEditableFunction);

        function.setTerminator(entry, new ReturnInsn<>(null));
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertSame(block, function.blocks().getFirst());
    }

    @Test
    default void parameterListCallbacksCannotFreezeDuringAnEdit() {
        var function = HirFunction.create("copy", new HirFunctionSignature(List.of(GdIntType.INT), GdVoidType.VOID));
        var entry = function.allocateBlock("entry");
        var spare = function.allocateBlock("spare");
        var existing = definition(function, "existing", GdIntType.INT);
        var replacement = definition(function, "replacement", GdIntType.INT);
        function.addBlock(entry, List.of(existing));
        function.setEntryBlock(entry);
        function.setTerminator(entry, new ReturnInsn<>(null));
        var block = function.blocks().getFirst();
        var callbackReached = new AtomicBoolean();
        var reentrant = onRead(replacement, () -> {
            callbackReached.set(true);
            function.freeze();
        });

        assertThrows(IllegalStateException.class, () -> function.addBlock(spare, reentrant));
        assertTrue(callbackReached.getAndSet(false));
        assertFalse(function.isFrozen());
        assertEquals(List.of(block), function.blocks());
        assertNull(function.blockName(spare));
        assertThrows(IllegalStateException.class, () -> function.setBlockParameters(entry, reentrant));
        assertTrue(callbackReached.get());
        assertFalse(function.isFrozen());
        assertEquals(List.of(existing), block.parameters());
        assertNull(function.valueName(replacement.id()));

        function.setBlockParameters(entry, List.of(replacement));
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertEquals(List.of(replacement), block.parameters());
    }

    @Test
    default void validationCallbackCannotThawOrWriteAndFailedFreezeIsRepairable() {
        var callable = new GdCallableType();
        var function = HirFunction.create("reentrant",
                new HirFunctionSignature(List.of(callable), GdVoidType.VOID));
        var entry = function.allocateBlock("entry");
        var parameter = definition(function, "callback", callable);
        var result = definition(function, "result", GdIntType.INT);
        var literal = new LiteralIntInsn<>(result, 7L);
        function.addBlock(entry, List.of(parameter));
        function.setEntryBlock(entry);
        function.setTerminator(entry, new ReturnInsn<>(null));
        var block = function.blocks().getFirst();
        var callbackReached = new AtomicBoolean();
        callable.arguments = onRead(GdIntType.INT, () -> {
            callbackReached.set(true);
            assertThrows(IllegalStateException.class, function::thaw);
            function.appendInstruction(entry, literal);
        });

        assertThrows(IllegalStateException.class, function::freeze);
        assertTrue(callbackReached.get());
        assertFalse(function.isFrozen());
        assertTrue(block.instructions().isEmpty());
        assertNull(function.valueName(result.id()));

        callable.arguments = List.of(GdIntType.INT);
        function.appendInstruction(entry, literal);
        assertSame(function, function.freeze());
        assertTrue(function.isFrozen());
        assertSame(callable, block.parameters().getFirst().type());
        assertEquals(List.of(literal), block.instructions());
    }

    @Test
    default void thawAndIdentityOwnershipAreIsolatedBetweenFunctions() {
        var signature = new HirFunctionSignature(List.of(), GdIntType.INT);
        var left = HirFunction.create("same", signature);
        var right = HirFunction.create("same", signature);
        var leftEntry = left.allocateBlock("entry");
        var rightEntry = right.allocateBlock("entry");
        var leftDef = definition(left, "result", GdIntType.INT);
        var rightDef = definition(right, "result", GdIntType.INT);
        assertNotSame(leftEntry, rightEntry);
        assertNotSame(leftDef.id(), rightDef.id());
        left.addBlock(leftEntry, List.of());
        right.addBlock(rightEntry, List.of());
        left.setEntryBlock(leftEntry);
        right.setEntryBlock(rightEntry);
        var leftLiteral = new LiteralIntInsn<>(leftDef, 7L);
        var rightLiteral = new LiteralIntInsn<>(rightDef, 11L);
        var leftReturn = new ReturnInsn<>(new HirUse(leftDef.id()));
        var rightReturn = new ReturnInsn<>(new HirUse(rightDef.id()));
        left.appendInstruction(leftEntry, leftLiteral);
        right.appendInstruction(rightEntry, rightLiteral);
        left.setTerminator(leftEntry, leftReturn);
        right.setTerminator(rightEntry, rightReturn);
        left.freeze();
        right.freeze();

        left.thaw();
        assertFalse(left.isFrozen());
        assertTrue(right.isFrozen());
        var localReplacement = new LiteralIntInsn<>(leftDef, 19L);
        left.replaceInstruction(leftEntry, 0, localReplacement);
        assertThrows(IllegalStateException.class, () -> right.replaceInstruction(rightEntry, 0, rightLiteral));
        assertThrows(IllegalArgumentException.class, () -> left.setEntryBlock(rightEntry));
        assertThrows(IllegalArgumentException.class, () -> left.replaceInstruction(leftEntry, 0, rightLiteral));
        assertThrows(IllegalArgumentException.class,
                () -> left.setTerminator(leftEntry, new GotoInsn<>(new HirEdge(rightEntry, List.of()))));

        assertSame(left, left.freeze());
        assertTrue(left.isFrozen());
        assertTrue(right.isFrozen());
        assertSame(leftEntry, left.entryBlockId());
        assertSame(rightEntry, right.entryBlockId());
        assertEquals(List.of(localReplacement), left.blocks().getFirst().instructions());
        assertEquals(List.of(rightLiteral), right.blocks().getFirst().instructions());
        assertEquals(leftReturn, left.blocks().getFirst().terminator());
        assertEquals(rightReturn, right.blocks().getFirst().terminator());
        assertEquals("result", left.valueName(leftDef.id()));
        assertEquals("result", right.valueName(rightDef.id()));
        assertNull(left.blockName(rightEntry));
        assertNull(right.valueName(leftDef.id()));
    }

    private static Diamond diamond(DiamondUse use) {
        var builder = new HirFunctionBuilder("choose",
                new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT));
        var entry = builder.allocateBlock("entry");
        var yes = builder.allocateBlock("yes");
        var no = builder.allocateBlock("no");
        var join = builder.allocateBlock("join");
        var flag = definition(builder, "flag", GdBoolType.BOOL);
        var yesResult = definition(builder, "yesResult", GdIntType.INT);
        var noResult = definition(builder, "noResult", GdIntType.INT);
        var joinResult = definition(builder, "joinResult", GdIntType.INT);

        builder.addBlock(no, List.of());
        builder.appendInstruction(no, new LiteralIntInsn<>(noResult, 0L));
        var noArgument = use == DiamondUse.SIBLING_EDGE_ARGUMENT ? yesResult.id() : noResult.id();
        builder.setTerminator(no, new GotoInsn<>(new HirEdge(join, List.of(new HirUse(noArgument)))));
        builder.addBlock(entry, List.of(flag));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(yes, List.of()), new HirEdge(no, List.of())));
        builder.addBlock(yes, List.of());
        builder.appendInstruction(yes, new LiteralIntInsn<>(yesResult, 1L));
        builder.setTerminator(yes, new GotoInsn<>(new HirEdge(join, List.of(new HirUse(yesResult.id())))));
        builder.addBlock(join, List.of(joinResult));
        var returned = use == DiamondUse.FIRST_PREDECESSOR_RETURN ? noResult : joinResult;
        builder.setTerminator(join, new ReturnInsn<>(new HirUse(returned.id())));
        return new Diamond(builder, entry, yes, no, join, flag, yesResult, noResult, joinResult);
    }

    private static SameTarget sameTarget(boolean wrongFalseArgument) {
        var signature = new HirFunctionSignature(
                List.of(GdBoolType.BOOL, GdIntType.INT, GdIntType.INT, GdFloatType.FLOAT), GdVoidType.VOID);
        var builder = new HirFunctionBuilder("sameTarget", signature);
        var entry = builder.allocateBlock("entry");
        var join = builder.allocateBlock("join");
        var flag = definition(builder, "flag", GdBoolType.BOOL);
        var a = definition(builder, "a", GdIntType.INT);
        var b = definition(builder, "b", GdIntType.INT);
        var floating = definition(builder, "floating", GdFloatType.FLOAT);
        builder.addBlock(entry, List.of(flag, a, b, floating));
        builder.setEntryBlock(entry);
        var falseSecond = wrongFalseArgument ? floating.id() : a.id();
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(join, List.of(new HirUse(a.id()), new HirUse(b.id()))),
                new HirEdge(join, List.of(new HirUse(b.id()), new HirUse(falseSecond)))));
        builder.addBlock(join, List.of(definition(builder, "first", GdIntType.INT),
                definition(builder, "second", GdIntType.INT)));
        builder.setTerminator(join, new ReturnInsn<>(null));
        return new SameTarget(builder, entry, join, a.id(), b.id());
    }

    private static Loop loop(boolean useHeaderValueOnEntry) {
        var builder = new HirFunctionBuilder("repeat",
                new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT));
        var entry = builder.allocateBlock("entry");
        var head = builder.allocateBlock("head");
        var step = builder.allocateBlock("step");
        var exit = builder.allocateBlock("exit");
        var flag = definition(builder, "flag", GdBoolType.BOOL);
        var initial = definition(builder, "initial", GdIntType.INT);
        var index = definition(builder, "index", GdIntType.INT);
        var exitResult = definition(builder, "exitResult", GdIntType.INT);
        var incoming = useHeaderValueOnEntry ? index.id() : initial.id();
        builder.addBlock(entry, List.of(flag));
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, new LiteralIntInsn<>(initial, 0L));
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(incoming)))));
        builder.addBlock(head, List.of(index));
        builder.setTerminator(head, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(step, List.of()), new HirEdge(exit, List.of(new HirUse(index.id())))));
        builder.addBlock(step, List.of());
        builder.setTerminator(step, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(index.id())))));
        builder.addBlock(exit, List.of(exitResult));
        builder.setTerminator(exit, new ReturnInsn<>(new HirUse(exitResult.id())));
        return new Loop(builder, entry, head, step, exit, initial, index, exitResult);
    }

    private static HirFunctionBuilder terminalUses(TerminatorUse invalidUse) {
        var signature = new HirFunctionSignature(List.of(GdBoolType.BOOL), GdIntType.INT);
        var builder = new HirFunctionBuilder("terminalUses", signature);
        var entry = builder.allocateBlock("entry");
        var yes = builder.allocateBlock("yes");
        var no = builder.allocateBlock("no");
        var check = builder.allocateBlock("check");
        var done = builder.allocateBlock("done");
        var flag = definition(builder, "flag", GdBoolType.BOOL);
        var siblingFlag = definition(builder, "siblingFlag", GdBoolType.BOOL);
        var siblingResult = definition(builder, "siblingResult", GdIntType.INT);
        var localResult = definition(builder, "localResult", GdIntType.INT);

        // Placing consumers before their predecessors makes one pass insufficient to rule out sibling dominance.
        builder.addBlock(done, List.of());
        builder.appendInstruction(done, new LiteralIntInsn<>(localResult, 0L));
        var returned = invalidUse == TerminatorUse.RETURN ? siblingResult : localResult;
        builder.setTerminator(done, new ReturnInsn<>(new HirUse(returned.id())));
        builder.addBlock(check, List.of());
        var condition = invalidUse == TerminatorUse.CONDITION ? siblingFlag : flag;
        var toDone = new HirEdge(done, List.of());
        builder.setTerminator(check, new GoIfInsn<>(new HirUse(condition.id()), toDone, toDone));
        builder.addBlock(no, List.of());
        builder.setTerminator(no, new GotoInsn<>(new HirEdge(check, List.of())));
        builder.addBlock(entry, List.of(flag));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(yes, List.of(new HirUse(flag.id()))), new HirEdge(no, List.of())));
        builder.addBlock(yes, List.of(siblingFlag));
        builder.appendInstruction(yes, new LiteralIntInsn<>(siblingResult, 1L));
        builder.setTerminator(yes, new ReturnInsn<>(new HirUse(siblingResult.id())));
        return builder;
    }

    private static HirFunctionBuilder addBeforeOptionalBadLine(boolean selfUse, boolean badLine) {
        var builder = new HirFunctionBuilder("wrongOrder",
                new HirFunctionSignature(List.of(GdIntType.INT), GdIntType.INT));
        var entry = builder.allocateBlock("entry");
        var one = definition(builder, "one", GdIntType.INT);
        var x = definition(builder, "x", GdIntType.INT);
        builder.addBlock(entry, List.of(one));
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, new BinaryOpInsn<>(x, GodotOperator.ADD,
                new HirUse(selfUse ? x.id() : one.id()), new HirUse(one.id())));
        if (badLine) {
            builder.appendInstruction(entry, new LineNumberInsn<>(0));
        }
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(x.id())));
        return builder;
    }

    private static void assertAddSelfUse(InvalidHirFunctionException failure) {
        assertDiagnostic(failure, "'wrongOrder'", "block 'entry'", "instruction 1 (binary_op) left operand",
                "'x' must be defined before use", "instruction 1 result");
    }

    private static void refusesAddBeforeDefinition(boolean selfUse) throws IOException {
        var builder = new HirFunctionBuilder("wrongOrder",
                new HirFunctionSignature(List.of(GdIntType.INT), GdIntType.INT));
        var entry = builder.allocateBlock("entry");
        var one = definition(builder, "one", GdIntType.INT);
        var x = definition(builder, "x", GdIntType.INT);
        var result = selfUse ? x : definition(builder, "y", GdIntType.INT);
        builder.addBlock(entry, List.of(one));
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, new BinaryOpInsn<>(result, GodotOperator.ADD,
                new HirUse(x.id()), new HirUse(one.id())));
        if (!selfUse) {
            builder.appendInstruction(entry, new LiteralIntInsn<>(x, 1L));
        }
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(result.id())));
        var facts = operatorFacts();

        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, () -> builder.finish(facts)),
                "'wrongOrder'", "block 'entry'", "instruction 1", "binary_op", "left operand",
                "'x'", "defined before use",
                "instruction " + (selfUse ? 1 : 2) + " result");
    }

    private static HirInstructionFacts operatorFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static HirDef definition(HirFunctionBuilder builder, String name, GdType type) {
        return new HirDef(builder.allocateValue(name), type);
    }

    private static HirDef definition(HirFunction function, String name, GdType type) {
        return new HirDef(function.allocateValue(name), type);
    }

    private static <T> List<T> onRead(T value, Runnable callback) {
        return new AbstractList<>() {
            @Override
            public T get(int index) {
                Objects.checkIndex(index, 1);
                callback.run();
                return value;
            }

            @Override
            public int size() {
                return 1;
            }
        };
    }

    private static HirEdge gotoEdge(HirFunction.Block block) {
        var jump = assertInstanceOf(GotoInsn.class, block.terminator());
        return assertInstanceOf(HirEdge.class, jump.target());
    }

    private static void assertInvalidPublication(HirFunctionBuilder builder, String... fragments) {
        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, builder::finish), fragments);
    }

    private static void assertInvalidFreeze(HirFunction function, String... fragments) {
        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, function::freeze), fragments);
    }

    private static void assertDiagnostic(InvalidHirFunctionException failure, String... fragments) {
        var message = failure.getMessage();
        assertNotNull(message);
        for (var fragment : fragments) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    enum DiamondUse { JOIN_PARAMETER, SIBLING_EDGE_ARGUMENT, FIRST_PREDECESSOR_RETURN }

    enum TerminatorUse { VALID, CONDITION, RETURN }

    /// @param builder the configured diamond
    /// @param entry the explicitly selected entry, placed after the false block
    /// @param yes the true block
    /// @param no the false block
    /// @param join the common successor
    /// @param flag the branch condition
    /// @param yesResult the true block's literal result
    /// @param noResult the false block's literal result
    /// @param joinResult the join parameter returned in the valid case
    record Diamond(HirFunctionBuilder builder, BlockId entry, BlockId yes, BlockId no, BlockId join,
                   HirDef flag, HirDef yesResult, HirDef noResult, HirDef joinResult) {
    }

    /// @param builder the configured function with two edges to the same target
    /// @param entry the sending block of both edges
    /// @param join the receiving block of both edges
    /// @param a the first true-edge argument
    /// @param b the first false-edge argument
    record SameTarget(HirFunctionBuilder builder, BlockId entry, BlockId join, ValueId a, ValueId b) {
    }

    /// @param builder the configured loop
    /// @param entry the initial predecessor of the loop header
    /// @param head the loop header
    /// @param step the sending block of the back edge
    /// @param exit the returning block
    /// @param initial the literal result used to enter the loop in the valid case
    /// @param index the header parameter used by the back edge
    /// @param exitResult the parameter returned by the exit
    record Loop(HirFunctionBuilder builder, BlockId entry, BlockId head, BlockId step, BlockId exit,
                HirDef initial, HirDef index, HirDef exitResult) {
    }
}
