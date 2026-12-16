package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.ownership;
import static gd.script.gdcc.insn.HirOwnership.BORROWED;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Checks ownership and lifecycle when publishing caller-provided bodies.
interface HirModuleFunctionCases {
    @Test
    default void lambdaRoleAndCoroutineFlagAreIndependentEvenWithoutCapturesOrMetadata() {
        var empty = new HirLambda(List.of(), null);
        for (var coroutine : List.of(false, true)) {
            var ordinary = new HirFunctionDecl("_lambda_0", true, false, false, true, coroutine,
                    List.of(), List.of(), VOID, null, null);
            var lambda = new HirFunctionDecl("callback", true, false, false, true, coroutine, empty,
                    List.of(), List.of(), VOID, null, null);
            assertFalse(ordinary.isLambda());
            assertTrue(lambda.isLambda());
            assertEquals(new HirFunctionSignature(List.of(),
                    List.of(), VOID, null, coroutine, false, 0), ordinary.bodySignature());
            assertEquals(new HirFunctionSignature(List.of(),
                    List.of(), VOID, null, coroutine, true, 0), lambda.bodySignature());
        }
    }

    @Test
    default void captureLayoutIsAnOrderedSnapshotSeparateFromDeclaredArguments() {
        var count = new HirCapture("count", INT, TRIVIAL);
        var ready = new HirCapture("ready", BOOL, TRIVIAL);
        var fields = new ArrayList<>(List.of(count, ready));
        var meta = new HirLambdaMeta("Worker::make#0", null);
        var lambda = new HirLambda(fields, meta);
        fields.clear();
        var input = new HirParameter("input", INT, TRIVIAL, "defaultInput");
        var declaration = new HirFunctionDecl("callback", true, false, true, true, true, lambda,
                List.of(), List.of(input), INT, TRIVIAL, null);
        assertEquals(List.of(count, ready), lambda.captures());
        assertThrows(UnsupportedOperationException.class, () -> lambda.captures().clear());
        assertEquals(meta, declaration.lambda().meta());
        assertEquals(List.of(input), declaration.parameters());
        assertTrue(declaration.isVararg());
        assertEquals(new HirFunctionSignature(List.of(INT, BOOL, INT),
                List.of(TRIVIAL, TRIVIAL, TRIVIAL), INT, TRIVIAL, true, true, 2), declaration.bodySignature());
        assertThrows(IllegalArgumentException.class, () -> new HirLambdaMeta(" ", null));
        assertThrows(IllegalArgumentException.class, () -> new HirLambdaMeta(meta.sourceIdentityKey(), ""));
    }

    @Test
    default void authoredLambdaRetainsItsLayoutAfterPublicationAndCoroutineEdits() {
        var lambda = new HirLambda(List.of(new HirCapture("ready", BOOL, TRIVIAL)), new HirLambdaMeta("First::make#0", "ctx"));
        var declaration = new HirFunctionDecl("callback", true, false, false, true, false, lambda,
                List.of(), List.of(new HirParameter("value", INT, TRIVIAL, null)), VOID, null, null);
        var module = HirModuleDeclarationFixtures.withSimpleBodies("Closure",
                hirClass("First", "Node", false, declaration)).finish();
        var published = module.classes().getFirst().functions().getFirst();
        assertEquals(lambda, published.lambda());
        var body = Objects.requireNonNull(published.body());
        var entry = body.blocks().getFirst();
        assertEquals(List.of(BOOL, INT), entry.parameters().stream().map(HirDef::type).toList());
        assertEquals(new HirFunctionSignature(List.of(BOOL, INT),
                List.of(TRIVIAL, TRIVIAL), VOID, null, false, true, 1), body.signature());
        body.thaw();
        body.setCoroutine(true);
        assertEquals(new HirFunctionSignature(List.of(BOOL, INT),
                List.of(TRIVIAL, TRIVIAL), VOID, null, true, true, 1), body.signature());
        body.freeze();
        var failure = assertThrows(InvalidHirModuleException.class, () -> module.readValidated(HirModule::name));
        assertTrue(failure.getMessage().contains("body coroutine flag"));
        body.thaw();
        body.setCoroutine(false);
        body.freeze();
        assertSame(body, module.readValidated(HirModuleFunctionCases::publishedFirstBody));
        assertEquals(lambda.meta(), published.lambda().meta());
    }

    @Test
    default void comparesOwnershipWhenLinkingAnOtherwiseIdenticalDetachedSignature() {
        var builder = new HirFunctionBuilder("forward",
                new HirFunctionSignature(List.of(STRING), List.of(OWNED), STRING, OWNED));
        var input = new HirDef(builder.allocateValue(), STRING, OWNED);
        var entry = builder.allocateBlock();
        builder.addBlock(entry, List.of(input));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(new HirUse(input.id(), HirUse.Mode.TAKE)));
        var body = builder.finish();

        assertSame(body, publishedFirstBody(forwardModule(body, OWNED, OWNED).finish()));
        assertModuleFunctionFailure(forwardModule(body, BORROWED, OWNED), "forward", "body signature input ownership");
        assertModuleFunctionFailure(forwardModule(body, OWNED, BORROWED), "forward", "body signature return ownership");
    }

    private static HirModuleBuilder forwardModule(HirFunction body, HirOwnership input, HirOwnership result) {
        var declaration = new HirFunctionDecl("forward", true, false, false, false, List.of(),
                List.of(new HirParameter("input", STRING, input, null)), STRING, result, body);
        var owner = hirClass("First", "Node", false, declaration);
        return HirModuleDeclarationFixtures.withSimpleBodies("Attached", owner);
    }

    @Test
    default void declarationsRequireReturnOwnershipExactlyForNonVoidResults() {
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionDecl("missing", true, false, false, false, List.of(), List.of(), STRING, null, null));
        assertThrows(IllegalArgumentException.class, () ->
                new HirFunctionDecl("extra", true, false, false, false, List.of(), List.of(), VOID, OWNED, null));
    }

    @Test
    default void matchesDetachedLambdaByRoleAndBoundaryEvenWhenAllInputsHaveTheSameType() {
        var types = List.<GdType>of(INT, INT);
        var builder = new HirFunctionBuilder("work", new HirFunctionSignature(types,
                List.of(TRIVIAL, TRIVIAL), VOID, null, false, true, 1));
        var entry = builder.allocateBlock();
        builder.addBlock(entry, List.of(new HirDef(builder.allocateValue("a"), INT, TRIVIAL),
                new HirDef(builder.allocateValue("b"), INT, TRIVIAL)));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var body = builder.finish();
        var declaration = new HirFunctionDecl("work", true, false, false, true, false,
                new HirLambda(List.of(new HirCapture("offset", INT, TRIVIAL)), null), List.of(),
                List.of(new HirParameter("x", INT, TRIVIAL, null)), VOID, null, body);
        var owner = hirClass("First", "Node", false, declaration);
        var module = HirModuleDeclarationFixtures.withSimpleBodies("Attached", owner).finish();
        assertSame(body, publishedFirstBody(module));
        body.thaw();
        body.setSignature(new HirFunctionSignature(types, List.of(TRIVIAL, TRIVIAL), VOID, null, false, true, 0));
        body.freeze();
        var mismatch = assertThrows(InvalidHirModuleException.class, () -> module.readValidated(HirModule::name));
        assertTrue(mismatch.getMessage().contains("body capture count"));
        assertModuleFunctionFailure(callerModule(body), "work", "body lambda role");
        body.thaw();
        body.setSignature(new HirFunctionSignature(List.of(BOOL, INT),
                List.of(TRIVIAL, TRIVIAL), VOID, null, false, true, 1));
        body.freeze();
        assertModuleFunctionFailure(HirModuleDeclarationFixtures.withSimpleBodies("Mismatch", owner),
                "work", "body signature capture #1");
    }

    @Test
    default void callerCoroutineFlagIsEditableOnlyBeforeFreezeAndMustMatchTheDeclaration() {
        var body = callerIntBody("work");
        assertFalse(body.isCoroutine());
        body.setCoroutine(true);
        assertEquals(new HirFunctionSignature(List.of(), List.of(), VOID, null, true), body.signature());
        body.freeze();
        assertThrows(IllegalStateException.class, () -> body.setCoroutine(false));
        assertModuleFunctionFailure(callerModule(body), "work", "body coroutine flag");

        var declaration = new HirFunctionDecl("work", true, false, false, false, true,
                List.of(), List.of(), VOID, null, body);
        var builder = new HirModuleBuilder("Coroutine bodies");
        builder.addClass(hirClass("First", "Node", false, declaration));
        var module = builder.finish();
        assertSame(body, publishedFirstBody(module));
        assertTrue(body.isCoroutine());

        body.thaw();
        body.setSignature(new HirFunctionSignature(List.of(), List.of(), VOID, null));
        body.freeze();
        assertFalse(body.isCoroutine());
        var failure = assertThrows(InvalidHirModuleException.class, () -> module.readValidated(HirModule::name));
        assertTrue(failure.getMessage().contains("body coroutine flag"), failure::getMessage);
        body.thaw();
        body.setCoroutine(true);
        body.freeze();
        assertSame(body, module.readValidated(HirModuleFunctionCases::publishedFirstBody));
        assertTrue(body.isCoroutine());
    }

    @Test
    default void rejectsAnEditableCallerBodyWithoutFreezingOrChangingIt() {
        var caller = callerIntBody("editable");
        var entry = caller.blocks().getFirst();
        var construct = entry.instructions().getFirst();
        assertModuleFunctionFailure(callerModule(caller), "editable",
                "caller-provided body must be frozen");
        assertFalse(caller.isFrozen());
        assertSame(construct, entry.instructions().getFirst());

        caller.freeze();
        assertSame(caller, publishedFirstBody(callerModule(caller).finish()));
        caller.thaw();
        assertFalse(caller.isFrozen());
    }

    @Test
    default void requiresDistinctFrozenCallerBodiesForSameNamedFunctionsOnDifferentOwners() {
        var first = callerIntBody("work").freeze();
        assertModuleFunctionFailure(twoOwnerModule(first, first), "work",
                "class 'Later', function 'work'", "caller-provided body is already used",
                "by class 'First', function 'work'");
        assertTrue(first.isFrozen());
        first.thaw();
        assertFalse(first.isFrozen());

        first.freeze();
        var second = callerIntBody("work").freeze();
        var published = twoOwnerModule(first, second).finish();
        var firstBody = publishedFirstBody(published);
        var secondBody = Objects.requireNonNull(published.findClass("Later")).functions().getFirst().body();
        assertSame(first, firstBody);
        assertSame(second, secondBody);
        assertNotSame(firstBody, secondBody);
        assertTrue(first.isFrozen());
        assertTrue(second.isFrozen());
    }

    private static @Nullable HirFunction publishedFirstBody(HirModule module) {
        return Objects.requireNonNull(module.findClass("First")).functions().getFirst().body();
    }

    private static HirModuleBuilder callerModule(HirFunction caller) {
        var builder = new HirModuleBuilder("Caller bodies");
        builder.addClass(hirClass("First", "Node", false, callerDeclaration(caller)));
        builder.addClass(hirClass("Later", "Node", false));
        return builder;
    }

    private static HirModuleBuilder twoOwnerModule(HirFunction first, HirFunction second) {
        var builder = new HirModuleBuilder("Distinct body ownership");
        builder.addClass(hirClass("First", "Node", false, callerDeclaration(first)));
        builder.addClass(hirClass("Later", "Node", false, callerDeclaration(second)));
        return builder;
    }

    private static HirFunctionDecl callerDeclaration(HirFunction caller) {
        var signature = caller.signature();
        return moduleFunction(caller.name(), signature.returnType(), signature.parameterTypes(), caller);
    }

    private static HirFunction callerIntBody(String name) {
        var caller = HirFunction.create(name, new HirFunctionSignature(List.of(), List.of(), VOID, null));
        var entry = caller.allocateBlock("entry");
        caller.addBlock(entry, List.of());
        caller.setEntryBlock(entry);
        var def = new HirDef(caller.allocateValue("result"), INT, TRIVIAL);
        caller.appendInstruction(entry, new ConstructBuiltinInsn<>(def, List.of()));
        caller.setTerminator(entry, new ReturnInsn<>(null));
        return caller;
    }

    private static void assertModuleFunctionFailure(HirModuleBuilder builder, String name,
                                                    String... expected) {
        var failure = assertThrows(InvalidHirModuleException.class, builder::finish);
        var message = Objects.requireNonNull(failure.getMessage());
        assertTrue(message.contains("'" + name + "'"), message);
        for (var part : expected) {
            assertTrue(message.contains(part), () -> "Missing '" + part + "': " + message);
        }
    }

    private static HirFunctionDecl moduleFunction(String name, GdType result, List<GdType> inputs,
                                                  @Nullable HirFunction body) {
        var parameters = new ArrayList<HirParameter>();
        for (var type : inputs) {
            parameters.add(new HirParameter("input" + parameters.size(), type, Objects.requireNonNull(ownership(type)), null));
        }
        return new HirFunctionDecl(name, true, false, false, false, List.of(), parameters, result, ownership(result), body);
    }

}
