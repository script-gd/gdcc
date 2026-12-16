package gd.script.gdcc.hir;

import gd.script.gdcc.insn.AwaitCoroutineInsn;
import gd.script.gdcc.insn.AwaitSignalInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirCallSuperMethodInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;

import java.util.List;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.function;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.parameter;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;

final class HirLambdaFixtures {
    private HirLambdaFixtures() {
    }

    /// The two flags are supplied facts about the returned payload, not runtime type tests.
    static HirModule awaitingClosure() {
        var run = new HirFunctionDecl("run", true, false, false, false, true, List.of(),
                List.of(parameter("payload", VARIANT), parameter("x", INT),
                        parameter("isState", BOOL), parameter("isSignal", BOOL)), VARIANT, OWNED, null);
        var forward = new HirFunctionDecl("forward", true, false, false, true, false,
                new HirLambda(List.of(new HirCapture("payload", VARIANT, OWNED)), null),
                List.of(), List.of(parameter("arg", VARIANT)), VARIANT, OWNED, null);
        var module = new HirModuleBuilder("Wait");
        module.addClass(hirClass("Runner", "Object", false, run, forward));
        module.defineBody("Runner", "run", HirLambdaFixtures::writeDispatch);
        module.defineBody("Runner", "forward", editor -> {
            var entry = editor.allocateBlock();
            var payload = new HirDef(editor.allocateValue(), VARIANT, OWNED);
            editor.addBlock(entry, List.of(payload, new HirDef(editor.allocateValue(), VARIANT, OWNED)));
            editor.setEntryBlock(entry);
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(payload.id())));
        });
        return module.finish();
    }

    private static void writeDispatch(HirModuleBuilder.BodyEditor editor) {
        var entry = editor.allocateBlock("entry");
        var state = editor.allocateBlock("state");
        var classify = editor.allocateBlock("classify");
        var signal = editor.allocateBlock("signal");
        var direct = editor.allocateBlock("direct");
        var join = editor.allocateBlock("join");
        var payload = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        var input = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        var isState = new HirDef(editor.allocateValue(), BOOL, TRIVIAL);
        var isSignal = new HirDef(editor.allocateValue(), BOOL, TRIVIAL);
        editor.addBlock(entry, List.of(payload, input, isState, isSignal));
        editor.setEntryBlock(entry);
        var closure = new HirDef(editor.allocateValue(), new GdCallableType(), OWNED);
        var packed = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        var ret = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        var cbPost = new HirDef(editor.allocateValue(), closure.type(), OWNED);
        editor.appendInstruction(entry, new HirConstructLambdaInsn(closure, "Runner", "forward",
                List.of(new HirUse(payload.id()))));
        editor.appendInstruction(entry, new PackVariantInsn<>(packed, new HirUse(input.id())));
        editor.appendInstruction(entry, new CallMethodInsn<>(ret, cbPost, "call", new HirUse(closure.id()),
                List.of(new HirUse(packed.id()))));
        editor.setTerminator(entry, new GoIfInsn<>(new HirUse(isState.id()),
                new HirEdge(state, List.of()), new HirEdge(classify, List.of())));

        var returned = new HirUse(ret.id());
        editor.addBlock(state, List.of());
        var first = new AwaitCoroutineInsn(new HirDef(editor.allocateValue(), VARIANT, OWNED),
                new HirDef(editor.allocateValue(), VARIANT, OWNED), returned);
        var second = new AwaitCoroutineInsn(new HirDef(editor.allocateValue(), VARIANT, OWNED),
                new HirDef(editor.allocateValue(), VARIANT, OWNED), new HirUse(first.post().id()));
        editor.appendInstruction(state, first);
        editor.appendInstruction(state, second);
        editor.setTerminator(state, new GotoInsn<>(new HirEdge(join,
                List.of(new HirUse(second.resumeResult().id()), new HirUse(second.post().id())))));

        editor.addBlock(classify, List.of());
        editor.setTerminator(classify, new GoIfInsn<>(new HirUse(isSignal.id()),
                new HirEdge(signal, List.of()), new HirEdge(direct, List.of())));
        editor.addBlock(signal, List.of());
        var event = new HirDef(editor.allocateValue(), new GdSignalType(List.of(INT)), OWNED);
        var emitted = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        var value = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        var original = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        editor.appendInstruction(signal, new UnpackVariantInsn<>(event, returned));
        editor.appendInstruction(signal, new AwaitSignalInsn(emitted, new HirUse(event.id())));
        editor.appendInstruction(signal, new PackVariantInsn<>(value, new HirUse(emitted.id())));
        editor.appendInstruction(signal, new PackVariantInsn<>(original, new HirUse(event.id())));
        editor.setTerminator(signal, new GotoInsn<>(new HirEdge(join,
                List.of(new HirUse(value.id()), new HirUse(original.id())))));

        editor.addBlock(direct, List.of());
        editor.setTerminator(direct, new GotoInsn<>(new HirEdge(join, List.of(returned, returned))));
        var answer = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        var object = new HirDef(editor.allocateValue(), VARIANT, OWNED);
        editor.addBlock(join, List.of(answer, object));
        var after = new HirDef(editor.allocateValue(), closure.type(), OWNED);
        editor.appendInstruction(join, new CallMethodInsn<>(null, after, "call", new HirUse(cbPost.id()),
                List.of(new HirUse(object.id()))));
        editor.setTerminator(join, new ReturnInsn<>(new HirUse(answer.id())));
    }

    static HirModule nestedClosures() {
        var owner = new GdObjectType("Counter");
        var callable = new GdCallableType();
        var self = new HirCapture("self", owner, OWNED);
        var seed = new HirCapture("seed", INT, TRIVIAL);
        var make = function("make", false, false, false, false, callable,
                parameter("receiver", owner), parameter("base", INT));
        var bare = new HirFunctionDecl("bare", true, false, false, true, false, new HirLambda(List.of(), null),
                List.of(), List.of(), VOID, null, null);
        var outer = new HirFunctionDecl("outer", true, false, true, true, false,
                new HirLambda(List.of(self, seed), new HirLambdaMeta("Counter::make#1", "return <&\t\\\n")),
                List.of(), List.of(new HirParameter("x", INT, TRIVIAL, "defaultX")), callable, OWNED, null);
        var inner = new HirFunctionDecl("inner", true, false, false, true, true,
                new HirLambda(List.of(self, new HirCapture("x", INT, TRIVIAL), seed), new HirLambdaMeta("Counter::make#2", null)),
                List.of(), List.of(), INT, TRIVIAL, null);
        var module = new HirModuleBuilder("Closures");
        module.addClass(hirClass("Counter", "Node2D", false, make, bare, outer, inner));
        module.defineBody("Counter", "make", editor -> {
            var entry = editor.allocateBlock();
            var receiver = new HirDef(editor.allocateValue(), owner, OWNED);
            var base = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            editor.addBlock(entry, List.of(receiver, base));
            editor.setEntryBlock(entry);
            var empty = new HirDef(editor.allocateValue(), callable, OWNED);
            var callback = new HirDef(editor.allocateValue(), callable, OWNED);
            editor.appendInstruction(entry, new HirConstructLambdaInsn(empty, "Counter", "bare", List.of()));
            editor.appendInstruction(entry, new HirConstructLambdaInsn(callback, "Counter", "outer",
                    List.of(new HirUse(receiver.id()), new HirUse(base.id()))));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(callback.id())));
        });
        module.defineBody("Counter", "bare", editor -> {
            var entry = editor.allocateBlock();
            editor.addBlock(entry, List.of());
            editor.setEntryBlock(entry);
            editor.setTerminator(entry, new ReturnInsn<>(null));
        });
        module.defineBody("Counter", "outer", editor -> {
            var entry = editor.allocateBlock();
            var receiver = new HirDef(editor.allocateValue(), owner, OWNED);
            var saved = new HirDef(editor.allocateValue("saved"), INT, TRIVIAL);
            var input = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            editor.addBlock(entry, List.of(receiver, saved, input));
            editor.setEntryBlock(entry);
            var callback = new HirDef(editor.allocateValue(), callable, OWNED);
            editor.appendInstruction(entry, new HirConstructLambdaInsn(callback, "Counter", "inner",
                    List.of(new HirUse(receiver.id()), new HirUse(input.id()), new HirUse(saved.id()))));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(callback.id())));
        });
        module.defineBody("Counter", "inner", editor -> {
            var entry = editor.allocateBlock();
            var receiver = new HirDef(editor.allocateValue(), owner, OWNED);
            var first = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            var second = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            editor.addBlock(entry, List.of(receiver, first, second));
            editor.setEntryBlock(entry);
            editor.appendInstruction(entry, new HirCallSuperMethodInsn(null, "Counter", "queue_redraw",
                    new HirUse(receiver.id()), List.of()));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(second.id())));
        });
        return module.finish();
    }
}
