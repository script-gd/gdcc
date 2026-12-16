package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.insn.AwaitCoroutineInsn;
import gd.script.gdcc.insn.AwaitSignalInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CopyValueInsn;
import gd.script.gdcc.insn.DropValueInsn;
import gd.script.gdcc.insn.DynCallMethodInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirCallSuperMethodInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirOpcode;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantTypeRequiresWritebackInsn;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirFunctionResultsTest {
    @Test
    void lifecycleUsesRetainMarkersButOnlyTheirValueIdsParticipateInDominance() {
        var signature = new HirFunctionSignature(List.of(GdVariantType.VARIANT), List.of(OWNED),
                GdVoidType.VOID, null);
        var body = HirFunction.create("release", signature);
        var source = new HirDef(body.allocateValue(), GdVariantType.VARIANT, OWNED);
        var result = new HirDef(body.allocateValue(), GdVariantType.VARIANT, OWNED);
        var entry = body.allocateBlock();
        body.addBlock(entry, List.of(source));
        body.setEntryBlock(entry);
        var plain = new HirUse(source.id());
        var last = new HirUse(source.id(), HirUse.Mode.CONSUME);
        var take = new HirUse(result.id(), HirUse.Mode.TAKE);
        assertEquals(HirUse.Mode.PLAIN, plain.mode());
        var copy = new CopyValueInsn(result, last);
        var drop = new DropValueInsn(take);
        assertEquals(HirOpcode.COPY_VALUE, copy.opcode());
        assertEquals(List.of(result), copy.results());
        assertEquals(HirOpcode.DROP_VALUE, drop.opcode());
        assertNull(drop.result());
        assertEquals(List.of(), drop.results());
        assertThrows(IllegalArgumentException.class, () -> new CopyValueInsn(result, take));
        //noinspection DataFlowIssue
        assertThrows(NullPointerException.class, () -> new DropValueInsn(null));
        assertThrows(IllegalArgumentException.class, () -> new DropValueInsn(plain));
        assertThrows(IllegalArgumentException.class, () -> new DropValueInsn(last));

        var other = HirFunction.create("foreign", signature).allocateValue();
        assertThrows(IllegalArgumentException.class, () -> body.appendInstruction(entry,
                new DropValueInsn(new HirUse(other, HirUse.Mode.TAKE))));
        body.appendInstruction(entry, drop);
        body.appendInstruction(entry, copy);
        body.setTerminator(entry, new ReturnInsn<>(null));
        var error = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(error.getMessage().contains("must be defined before use"), error::getMessage);

        body.replaceInstruction(entry, 0, copy);
        body.replaceInstruction(entry, 1, drop);
        // The second transfer and the missing cleanup of the source are not syntax errors.
        body.appendInstruction(entry, drop);
        var installed = body.freeze().blocks().getFirst().instructions();
        assertEquals(List.of(copy, drop, drop), installed);
        body.thaw();
        var missing = new HirUse(body.allocateValue("missing"));
        body.replaceInstruction(entry, 0, new CopyValueInsn(result, missing));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("undefined value 'missing'"), failure::getMessage);
        body.replaceInstruction(entry, 0, new CopyValueInsn(result, plain));
        assertTrue(body.freeze().isFrozen());
    }

    @Test
    void signatureRequiresOneRolePerInputAndOneForEachNonVoidReturn() {
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionSignature(List.of(), List.of(OWNED), GdVoidType.VOID, null));
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionSignature(List.of(), List.of(), GdVoidType.VOID, TRIVIAL));
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionSignature(List.of(), List.of(), GdVariantType.VARIANT, null));
        var roles = new ArrayList<>(List.of(OWNED));
        var signature = new HirFunctionSignature(List.of(GdVariantType.VARIANT), roles, GdVariantType.VARIANT, OWNED);
        roles.clear();
        var body = HirFunction.create("start", signature);
        body.setCoroutine(true);
        assertEquals(List.of(OWNED), body.signature().parameterOwnerships());
        assertEquals(OWNED, body.signature().returnOwnership());
    }

    @Test
    void waitsOnTheCallResultAndRoutesTheLiveValueFromEachPathToTheJoin() {
        var run = HirLambdaFixtures.awaitingClosure().classes().getFirst().functions().getFirst().body();
        var blocks = run.blocks();
        var entry = blocks.getFirst();
        var state = blocks.get(1);
        var signal = blocks.get(3);
        var direct = blocks.get(4);
        var join = blocks.getLast();
        var closure = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().getFirst());
        var packed = assertInstanceOf(PackVariantInsn.class, entry.instructions().get(1));
        var call = assertInstanceOf(CallMethodInsn.class, entry.instructions().getLast());
        assertEquals(new HirUse(closure.result().id()), call.object());
        assertEquals(List.of(new HirUse(assertInstanceOf(HirDef.class, packed.result()).id())), call.args());
        var ret = assertInstanceOf(HirDef.class, call.returnResult());
        var cbPost = assertInstanceOf(HirDef.class, call.post());
        assertEquals(GdVariantType.VARIANT, ret.type());
        assertEquals(closure.result().type(), cbPost.type());
        var returned = new HirUse(ret.id());
        var first = assertInstanceOf(AwaitCoroutineInsn.class, state.instructions().getFirst());
        var second = assertInstanceOf(AwaitCoroutineInsn.class, state.instructions().getLast());
        assertEquals(returned, first.state());
        assertEquals(new HirUse(first.post().id()), second.state());
        assertEquals(new GotoInsn<>(new HirEdge(join.id(), List.of(new HirUse(second.resumeResult().id()),
                new HirUse(second.post().id())))), state.terminator());

        var unpack = assertInstanceOf(UnpackVariantInsn.class, signal.instructions().getFirst());
        var wait = assertInstanceOf(AwaitSignalInsn.class, signal.instructions().get(1));
        var emitted = assertInstanceOf(PackVariantInsn.class, signal.instructions().get(2));
        var retained = assertInstanceOf(PackVariantInsn.class, signal.instructions().getLast());
        assertEquals(returned, unpack.variant());
        assertEquals(new HirUse(assertInstanceOf(HirDef.class, unpack.result()).id()), wait.signal());
        assertEquals(new HirUse(wait.result().id()), emitted.value());
        assertEquals(wait.signal(), retained.value());
        assertEquals(new GotoInsn<>(new HirEdge(join.id(), List.of(
                new HirUse(assertInstanceOf(HirDef.class, emitted.result()).id()),
                new HirUse(assertInstanceOf(HirDef.class, retained.result()).id())))), signal.terminator());
        assertTrue(direct.instructions().isEmpty());
        assertEquals(new GotoInsn<>(new HirEdge(join.id(), List.of(returned, returned))), direct.terminator());
        assertEquals(List.of(GdVariantType.VARIANT, GdVariantType.VARIANT),
                join.parameters().stream().map(HirDef::type).toList());
        var discard = assertInstanceOf(CallMethodInsn.class, join.instructions().getFirst());
        assertEquals(new HirUse(cbPost.id()), discard.object());
        assertNull(discard.returnResult());
        assertEquals(List.of(discard.post()), discard.results());
        assertEquals(List.of(new HirUse(join.parameters().getLast().id())), discard.args());
        assertEquals(new ReturnInsn<>(new HirUse(join.parameters().getFirst().id())), join.terminator());
    }

    @Test
    void lambdaConstructionPreservesItsExplicitTargetAndOrderedReadsAcrossEdits() {
        var callable = new GdCallableType();
        var body = HirFunction.create("make", new HirFunctionSignature(List.of(GdIntType.INT, GdIntType.INT),
                List.of(TRIVIAL, TRIVIAL), callable, OWNED));
        var entry = body.allocateBlock();
        var left = new HirDef(body.allocateValue("same"), GdIntType.INT, TRIVIAL);
        var right = new HirDef(body.allocateValue("same"), GdIntType.INT, TRIVIAL);
        body.addBlock(entry, List.of(left, right));
        body.setEntryBlock(entry);
        var result = new HirDef(body.allocateValue(), callable, OWNED);
        var original = new HirConstructLambdaInsn(result, "UnknownOwner", "callback", List.of());
        body.appendInstruction(entry, original);
        body.setTerminator(entry, new ReturnInsn<>(new HirUse(result.id())));
        body.freeze();
        assertEquals(GdInstruction.CONSTRUCT_LAMBDA, original.opcode());
        assertEquals(List.of(result), original.results());
        assertSame(result, original.result());
        var first = new HirUse(right.id());
        var second = new HirUse(left.id());
        var captures = new ArrayList<Operand<Hir>>(List.of(first, second, first));
        body.thaw();
        var replacement = new HirConstructLambdaInsn(result, "Elsewhere", "inner", captures);
        body.replaceInstruction(entry, 0, replacement);
        captures.clear();
        var installed = assertInstanceOf(HirConstructLambdaInsn.class,
                body.freeze().blocks().getFirst().instructions().getFirst());
        assertEquals("Elsewhere", installed.owner());
        assertEquals("inner", installed.target());
        assertEquals(List.of(first, second, first), installed.captures());
        assertThrows(UnsupportedOperationException.class, () -> installed.captures().clear());
        var reads = new ArrayList<Operand<Hir>>();
        HirInstructionReads.forEachRead(installed, reads, entry, 0, (list, _, _, i, _, operand) -> {
            assertEquals(list.size(), i);
            list.add(operand);
        });
        assertEquals(List.of(first, second, first), reads);
    }

    @Test
    void sameClassCapturelessTargetSurvivesEditingAnotherClosureAndRefreezing() {
        var make = HirLambdaFixtures.nestedClosures().classes().getFirst().functions().getFirst().body();
        var entry = make.blocks().getFirst();
        var outer = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().get(1));
        make.thaw();
        var seed = new HirDef(make.allocateValue(), GdIntType.INT, TRIVIAL);
        make.insertInstruction(entry.id(), 1, new LiteralIntInsn<>(seed, 42));
        make.replaceInstruction(entry.id(), 2, new HirConstructLambdaInsn(outer.result(), outer.owner(), outer.target(),
                List.of(outer.captures().getFirst(), new HirUse(seed.id()))));

        var installed = make.freeze().blocks().getFirst().instructions();
        var empty = assertInstanceOf(HirConstructLambdaInsn.class, installed.getFirst());
        assertEquals("Counter", empty.owner());
        assertEquals("bare", empty.target());
        assertTrue(empty.captures().isEmpty());
        var edited = assertInstanceOf(HirConstructLambdaInsn.class, installed.get(2));
        assertEquals(new HirUse(seed.id()), edited.captures().getLast());
    }

    @Test
    void nestedConstructionPassesTheCurrentFunctionsOwnInputsInTargetOrder() {
        var functions = HirLambdaFixtures.nestedClosures().classes().getFirst().functions();
        var make = functions.getFirst().body().blocks().getFirst();
        var empty = assertInstanceOf(HirConstructLambdaInsn.class, make.instructions().getFirst());
        assertEquals("Counter", empty.owner());
        assertEquals("bare", empty.target());
        assertTrue(empty.captures().isEmpty());
        var outer = functions.get(2).body().blocks().getFirst();
        var nested = assertInstanceOf(HirConstructLambdaInsn.class, outer.instructions().getFirst());
        var inputs = outer.parameters();
        assertNotSame(make.parameters().getFirst().id(), inputs.getFirst().id());
        assertEquals(List.of(new HirUse(inputs.getFirst().id()), new HirUse(inputs.get(2).id()),
                new HirUse(inputs.get(1).id())), nested.captures());
        var inner = functions.getLast();
        assertEquals(List.of("self", "x", "seed"), inner.captures().stream().map(HirCapture::name).toList());
        var block = inner.body().blocks().getFirst();
        var call = assertInstanceOf(HirCallSuperMethodInsn.class, block.instructions().getFirst());
        assertEquals("Counter", call.lexicalClass());
        assertEquals(new HirUse(block.parameters().getFirst().id()), call.receiver());
    }

    @Test
    void coroutineAwaitDefinesTwoFreshValuesWithoutInferringTransferFromABareRead() {
        var body = HirFunction.create("wait", new HirFunctionSignature(List.of(GdVariantType.VARIANT),
                List.of(OWNED), GdVariantType.VARIANT, OWNED));
        var entry = body.allocateBlock();
        var input = new HirDef(body.allocateValue("input"), GdVariantType.VARIANT, OWNED);
        var result = new HirDef(body.allocateValue("result"), GdVariantType.VARIANT, OWNED);
        var post = new HirDef(body.allocateValue("post"), GdVariantType.VARIANT, OWNED);
        body.addBlock(entry, List.of(input));
        body.setEntryBlock(entry);
        var await = new AwaitCoroutineInsn(result, post, new HirUse(input.id()));
        body.appendInstruction(entry, await);
        // A plain read does not end the name. Requiring take is a lifetime check, not SSA dominance.
        body.setTerminator(entry, new ReturnInsn<>(new HirUse(input.id())));
        assertTrue(body.freeze().isFrozen());
        assertEquals(List.of(result, post), await.results());
        assertThrows(IllegalStateException.class, await::result);

        body.thaw();
        body.replaceInstruction(entry, 0, new AwaitCoroutineInsn(result, result, new HirUse(input.id())));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("result 2: duplicate definition"), failure::getMessage);
    }

    @Test
    void exposesImmutableZeroAndSingleResultListsWithoutChangingTheScalarApi() {
        var body = HirFunction.create("constant", new HirFunctionSignature(List.of(), List.of(), GdIntType.INT, TRIVIAL));
        var entry = body.allocateBlock();
        var value = new HirDef(body.allocateValue(), GdIntType.INT, TRIVIAL);
        body.addBlock(entry, List.of());
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new NopInsn<>());
        body.appendInstruction(entry, new LiteralIntInsn<>(value, 7));
        body.setTerminator(entry, new ReturnInsn<>(new HirUse(value.id())));

        var instructions = body.freeze().blocks().getFirst().instructions();
        assertNull(instructions.getFirst().result());
        assertTrue(instructions.getFirst().results().isEmpty());
        var literal = instructions.getLast();
        assertSame(value, literal.result());
        assertSame(value, literal.results().getFirst());
        assertEquals(1, literal.results().size());
        assertThrows(UnsupportedOperationException.class, () -> literal.results().add(value));

        var lirLiteral = LiteralIntInsn.lir("value", 7);
        assertEquals(1, lirLiteral.results().size());
        assertSame(lirLiteral.result(), lirLiteral.results().getFirst());
    }

    @Test
    void replacementAndRemovalsMaintainDefinedValueNames() {
        var body = HirFunction.create("edits", new HirFunctionSignature(List.of(), List.of(), GdVoidType.VOID, null));
        var entry = body.allocateBlock();
        var first = new HirDef(body.allocateValue("first"), GdIntType.INT, TRIVIAL);
        var second = new HirDef(body.allocateValue("second"), GdIntType.INT, TRIVIAL);
        body.addBlock(entry, List.of());
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new LiteralIntInsn<>(first, 1));
        body.setTerminator(entry, new ReturnInsn<>(null));
        body.freeze().thaw();

        body.replaceInstruction(entry, 0, new LiteralIntInsn<>(first, 2));
        assertEquals("first", body.valueName(first.id()));
        body.replaceInstruction(entry, 0, new LiteralIntInsn<>(second, 3));
        assertNull(body.valueName(first.id()));
        assertEquals("second", body.valueName(second.id()));
        body.removeInstruction(entry, 0);
        assertNull(body.valueName(second.id()));
        body.appendInstruction(entry, new LiteralIntInsn<>(first, 4));
        body.removeBlock(entry);
        assertNull(body.valueName(first.id()));
    }

    @Test
    void tracksBothCallResultsAcrossAnEdgeAndAfterReplacement() {
        var body = HirFunction.create("calls",
                new HirFunctionSignature(List.of(GdVariantType.VARIANT), List.of(OWNED), GdIntType.INT, TRIVIAL));
        var entry = body.allocateBlock("entry");
        var exit = body.allocateBlock("exit");
        var receiver = new HirDef(body.allocateValue("receiver"), GdVariantType.VARIANT, OWNED);
        var result = new HirDef(body.allocateValue("answer"), GdIntType.INT, TRIVIAL);
        var post = new HirDef(body.allocateValue("post"), GdVariantType.VARIANT, OWNED);
        var exitPost = new HirDef(body.allocateValue("exitPost"), GdVariantType.VARIANT, OWNED);
        var exitResult = new HirDef(body.allocateValue("exitResult"), GdIntType.INT, TRIVIAL);
        var input = new HirUse(receiver.id());
        body.addBlock(entry, List.of(receiver));
        body.addBlock(exit, List.of(exitPost, exitResult));
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new DynCallMethodInsn(result, post, "size", input, List.of()));
        body.setTerminator(entry, new GotoInsn<>(new HirEdge(exit, List.of(new HirUse(post.id()), new HirUse(result.id())))));
        body.setTerminator(exit, new ReturnInsn<>(new HirUse(exitResult.id())));
        var call = body.freeze().blocks().getFirst().instructions().getFirst();
        assertEquals(List.of(result, post), call.results());
        assertThrows(IllegalStateException.class, call::result);
        assertThrows(UnsupportedOperationException.class, () -> call.results().clear());

        body.thaw();
        body.replaceInstruction(entry, 0, new DynCallMethodInsn(null, post, "size", input, List.of()));
        assertNull(body.valueName(result.id()));
        assertEquals("post", body.valueName(post.id()));
        var discarded = body.blocks().getFirst().instructions().getFirst();
        assertSame(post, discarded.result());
        assertEquals(List.of(post), discarded.results());
        body.appendInstruction(entry, new LiteralIntInsn<>(result, 1));
        assertTrue(body.freeze().isFrozen());
    }

    @Test
    void superCallsKeepTheOriginalReceiverUsableWithoutAPostResult() {
        var type = new GdObjectType("Derived");
        var body = HirFunction.create("inlined", new HirFunctionSignature(List.of(type), List.of(OWNED), type, OWNED));
        var entry = body.allocateBlock();
        var receiver = new HirDef(body.allocateValue("instance"), type, OWNED);
        var self = new HirUse(receiver.id());
        var result = new HirDef(body.allocateValue("answer"), GdIntType.INT, TRIVIAL);
        body.addBlock(entry, List.of(receiver));
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new HirCallSuperMethodInsn(result, "Outer__sub__Base", "read", self, List.of()));
        var args = new ArrayList<Operand<Hir>>(List.of(new HirUse(result.id())));
        body.appendInstruction(entry, new HirCallSuperMethodInsn(null, "Outer__sub__Base", "write", self, args));
        args.clear();
        body.setTerminator(entry, new ReturnInsn<>(self));

        var calls = body.freeze().blocks().getFirst().instructions();
        assertSame(result, calls.getFirst().result());
        assertEquals(List.of(result), calls.getFirst().results());
        var write = assertInstanceOf(HirCallSuperMethodInsn.class, calls.getLast());
        assertNull(write.result());
        assertTrue(write.results().isEmpty());
        assertEquals("Outer__sub__Base", write.lexicalClass());
        assertEquals(self, write.receiver());
        assertEquals(List.of(new HirUse(result.id())), write.args());
        assertThrows(UnsupportedOperationException.class, () -> write.args().clear());
    }

    @Test
    void superCallsCheckBothNamesAndReadTheReceiverAndEveryArgument() {
        var type = new GdObjectType("Child");
        var body = HirFunction.create("run", new HirFunctionSignature(List.of(type), List.of(OWNED), GdVoidType.VOID, null));
        var entry = body.allocateBlock();
        var receiver = new HirDef(body.allocateValue(), type, OWNED);
        var self = new HirUse(receiver.id());
        var missing = new HirUse(body.allocateValue("missing"));
        body.addBlock(entry, List.of(receiver));
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        body.appendInstruction(entry, new HirCallSuperMethodInsn(null, "Bad-Name", "run", self, List.of()));
        var owner = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(owner.getMessage().contains("lexical class"), owner::getMessage);
        body.replaceInstruction(entry, 0, new HirCallSuperMethodInsn(null, "Child", " ", self, List.of()));
        var method = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(method.getMessage().contains("missing instruction name"), method::getMessage);
        body.replaceInstruction(entry, 0, new HirCallSuperMethodInsn(null, "Child", "run", missing, List.of()));
        var target = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(target.getMessage().contains("receiver: use of undefined value 'missing'"), target::getMessage);
        body.replaceInstruction(entry, 0, new HirCallSuperMethodInsn(null, "Child", "run", self, List.of(self, missing)));
        var arg = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(arg.getMessage().contains("argument 2: use of undefined value 'missing'"), arg::getMessage);
    }

    @Test
    void cannotSubstituteAReturnResultForTheMandatoryReceiverResult() {
        var body = HirFunction.create("missingPost", new HirFunctionSignature(List.of(GdIntType.INT),
                List.of(TRIVIAL), GdVoidType.VOID, null));
        var entry = body.allocateBlock();
        var receiver = new HirDef(body.allocateValue(), GdIntType.INT, TRIVIAL);
        var returned = new HirDef(body.allocateValue(), GdIntType.INT, TRIVIAL);
        body.addBlock(entry, List.of(receiver));
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        body.appendInstruction(entry, new CallMethodInsn<>(returned, null, "missing", new HirUse(receiver.id()), List.of()));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("post"), failure::getMessage);
    }

    @Test
    void unresolvedCallsStillRequireDefinitionsForEveryActualArgument() {
        var body = HirFunction.create("undefinedArgument", new HirFunctionSignature(List.of(),
                List.of(), GdVoidType.VOID, null));
        var entry = body.allocateBlock();
        var missing = new HirUse(body.allocateValue("missing"));
        body.addBlock(entry, List.of());
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new CallGlobalInsn<>(null, "unknown", List.of(missing)));
        body.setTerminator(entry, new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("argument 1: use of undefined value 'missing'"), failure::getMessage);
    }

    @Test
    void rejectsReusingOneSsaIdentityAsBothCallResults() {
        var body = HirFunction.create("duplicate",
                new HirFunctionSignature(List.of(GdVariantType.VARIANT), List.of(OWNED), GdVoidType.VOID, null));
        var entry = body.allocateBlock("entry");
        var receiver = new HirDef(body.allocateValue("receiver"), GdVariantType.VARIANT, OWNED);
        var duplicated = new HirDef(body.allocateValue("duplicate"), GdVariantType.VARIANT, OWNED);
        body.addBlock(entry, List.of(receiver));
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new DynCallMethodInsn(duplicated, duplicated, "copy",
                new HirUse(receiver.id()), List.of()));
        body.setTerminator(entry, new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("result 2: duplicate definition of value 'duplicate'"),
                failure::getMessage);
        assertTrue(failure.getMessage().contains("first defined at")
                        && failure.getMessage().contains("instruction 1 result 1"),
                failure::getMessage);
    }

    @Test
    void rejectsReadingThePostBeforeItsCall() {
        var body = HirFunction.create("earlyPost",
                new HirFunctionSignature(List.of(GdVariantType.VARIANT), List.of(OWNED), GdVoidType.VOID, null));
        var entry = body.allocateBlock("entry");
        var receiver = new HirDef(body.allocateValue("receiver"), GdVariantType.VARIANT, OWNED);
        var result = new HirDef(body.allocateValue("result"), GdVariantType.VARIANT, OWNED);
        var post = new HirDef(body.allocateValue("post"), GdVariantType.VARIANT, OWNED);
        var needsWriteback = new HirDef(body.allocateValue("needsWriteback"), GdBoolType.BOOL, TRIVIAL);
        body.addBlock(entry, List.of(receiver));
        body.setEntryBlock(entry);
        body.appendInstruction(entry, new VariantTypeRequiresWritebackInsn(needsWriteback, new HirUse(post.id())));
        body.appendInstruction(entry, new DynCallMethodInsn(result, post, "copy", new HirUse(receiver.id()), List.of()));
        body.setTerminator(entry, new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("receiver: value 'post' must be defined before use"),
                failure::getMessage);
    }
}
