package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.hir.HirInstructionFacts.StaticAccessTarget;
import gd.script.gdcc.hir.HirModuleBuilder.BodyEditor;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

import static gd.script.gdcc.hir.HirInstructionFacts.StaticAccessKind.GDCC_FIELD;
import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_ENGINE;
import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_GDCC;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Publishes real function bodies against local declarations and the caller's external facts.
interface HirModuleFunctionCases {
    String EARLY = "First";
    String LATER = "Later";
    String SUB_LATER = "SubLater";
    String EXTERNAL_BASE = "ExternalBase";
    String EXTERNAL_CHILD = "Child";
    GdObjectType LATER_TYPE = new GdObjectType(LATER);
    GdObjectType SUB_LATER_TYPE = new GdObjectType(SUB_LATER);
    GdObjectType NODE_TYPE = new GdObjectType("Node");
    GdArrayType LATER_ARRAY = new GdArrayType(LATER_TYPE);
    GdDictionaryType LATER_MAP = new GdDictionaryType(STRING_NAME, LATER_TYPE);

    @Test
    default void resolvesForwardObjectConstructorsAndContainerHintsInFunctionBodies() throws IOException {
        var external = shippedModuleFacts();
        assertNull(external.findObjectClass(LATER));
        assertNull(external.findObjectClass(SUB_LATER));
        assertModuleProbePublishes(external,
                body -> body.append(new ConstructObjectInsn<>(body.def("object", LATER_TYPE), LATER)),
                "construct_object");
        assertModuleProbePublishes(external,
                body -> body.append(new ConstructArrayInsn<>(body.def("array", LATER_ARRAY), LATER)),
                "construct_array");
        assertModuleProbePublishes(external,
                body -> body.append(new ConstructDictionaryInsn<>(body.def("dict", LATER_MAP), "StringName", LATER)),
                "construct_dictionary");
        assertModuleProbeRejected(external, true,
                body -> body.append(new ConstructObjectInsn<>(body.def("object", LATER_TYPE), LATER)),
                "construct_object", "abstract or not constructible");
        assertModuleProbeRejected(external, false,
                body -> body.append(new ConstructObjectInsn<>(body.def("object", LATER_TYPE), "MissingModuleClass")),
                "construct_object", "MissingModuleClass");
        assertModuleProbeRejected(external, false,
                body -> body.append(new ConstructArrayInsn<>(body.def("array", LATER_ARRAY), "Array[Later]")),
                "construct_array", "Array[Later]");
        assertModuleProbeRejected(external, false,
                body -> body.append(new ConstructDictionaryInsn<>(body.def("dict", LATER_MAP), "StringName",
                        "MissingModuleElement")),
                "construct_dictionary", "MissingModuleElement");
        assertNull(external.findObjectClass(LATER));
        assertNull(external.findObjectClass(SUB_LATER));
    }

    @Test
    default void resolvesLocalTypesInCastsAndRuntimeTypeTestTargets() throws IOException {
        var facts = shippedModuleFacts();
        assertModuleProbePublishes(facts,
                body -> body.append(new BuiltinCastInsn<>(body.def("array", LATER_ARRAY), "Array[Later]", body.input(3))),
                "builtin_cast");
        assertModuleProbePublishes(facts,
                body -> body.append(new IsInstanceOfInsn<>(body.def("matches", BOOL), "Array[Later]", body.input(3))),
                "is_instance_of");
        assertModuleProbePublishes(facts,
                body -> body.append(new ObjectCastInsn<>(body.def("base", LATER_TYPE), LATER, body.input(0))),
                "object_cast");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new BuiltinCastInsn<>(body.def("array", LATER_ARRAY),
                        "Array[Array[Later]]", body.input(3))),
                "builtin_cast", "Array[Array[Later]]");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new IsInstanceOfInsn<>(body.def("matches", BOOL),
                        "Array[MissingModuleClass]", body.input(3))),
                "is_instance_of", "Array[MissingModuleClass]");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new IsInstanceOfInsn<>(body.def("matches", INT), "Array[Later]", body.input(3))),
                "is_instance_of", "result");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new BuiltinCastInsn<>(body.def("callable", moduleCallable(LATER_TYPE, INT)),
                        "Callable", body.input(3))),
                "builtin_cast", "result");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new ObjectCastInsn<>(body.def("target", new GdObjectType("Resource")),
                        "Resource", body.input(0))),
                "object_cast", "cannot cast");
    }

    @Test
    default void projectsOnlyTheLocalInstanceReceiverAndKeepsTheGuard() throws IOException {
        var facts = shippedModuleFacts();
        assertModuleProbePublishes(facts, body -> {
            body.guard();
            body.append(new CallMethodInsn<>(body.def("computed", INT), "compute", body.input(0),
                    List.of(body.input(2))));
        }, "assert_object_live", "call_method");
        assertModuleProbeRejected(facts, false, body -> {
            body.guard();
            body.append(new CallMethodInsn<>(body.def("computed", INT), "compute", body.input(0),
                    List.of(body.input(0), body.input(2))));
        }, "call_method", "no unique exact call route");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new CallMethodInsn<>(body.def("computed", INT), "compute", body.input(0),
                        List.of(body.input(2)))),
                "call_method", "assert_object_live");
    }

    @Test
    default void bindsLocalAndExternalInheritedMembersUsingTheirDeclaredTypes() throws IOException {
        var facts = shippedModuleFacts();
        assertModuleProbePublishes(facts, body -> {
            body.guard();
            body.append(new ConstructCallableInsn<>(body.def("method", moduleCallable(INT, INT)),
                    body.input(0), "compute"));
        }, "assert_object_live", "construct_callable");
        assertModuleProbeRejected(facts, false, body -> {
            body.guard();
            body.append(new ConstructCallableInsn<>(body.def("method", moduleCallable(INT, SUB_LATER_TYPE, INT)),
                    body.input(0), "compute"));
        }, "construct_callable", "result");
        assertModuleProbePublishes(facts, body -> {
            body.guard();
            body.append(new ConstructSignalInsn<>(body.def("local", new GdSignalType(List.of(LATER_TYPE))),
                    body.input(0), "changed"));
        }, "assert_object_live", "construct_signal");
        assertModuleProbePublishes(facts, body -> {
            body.guard();
            body.append(new ConstructSignalInsn<>(body.def("engine", new GdSignalType(List.of(NODE_TYPE))),
                    body.input(0), "child_entered_tree"));
        }, "assert_object_live", "construct_signal");
        assertModuleProbeRejected(facts, false, body -> {
            body.guard();
            body.append(new ConstructSignalInsn<>(body.def("wrong", new GdSignalType(List.of(SUB_LATER_TYPE))),
                    body.input(0), "changed"));
        }, "construct_signal", "result");
    }

    @Test
    default void resolvesInheritedLocalStaticsWithoutDroppingTheFirstArgument() throws IOException {
        var facts = shippedModuleFacts();
        Consumer<ModuleBody> bindEcho = body -> body.append(new ConstructStandaloneCallableInsn<>(
                body.def("callable", moduleCallable(LATER_TYPE, LATER_TYPE)), STATIC_GDCC, SUB_LATER, "echo"));
        assertModuleProbePublishes(facts,
                body -> body.append(new CallStaticMethodInsn<>(body.def("object", LATER_TYPE), SUB_LATER,
                        "echo", List.of(body.input(0)))),
                "call_static_method");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new CallStaticMethodInsn<>(body.def("object", LATER_TYPE), SUB_LATER,
                        "echo", List.of(body.input(2)))),
                "call_static_method", "no unique exact call route");
        assertModuleProbePublishes(facts, bindEcho, "construct_standalone_callable");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new ConstructStandaloneCallableInsn<>(
                        body.def("callable", moduleCallable(LATER_TYPE, LATER_TYPE)), STATIC_ENGINE, SUB_LATER, "echo")),
                "construct_standalone_callable", "does not bind the declaration");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new ConstructStandaloneCallableInsn<>(
                        body.def("callable", moduleCallable(LATER_TYPE, SUB_LATER_TYPE)), STATIC_GDCC, SUB_LATER, "echo")),
                "construct_standalone_callable", "result");

        assertModuleFunctionFailure(moduleProbe(false, false, bindEcho), facts, "probe",
                "construct_standalone_callable", "expected a unique binding target for 'echo'");
        assertModuleProbeRejected(facts, false, body -> {
            var nativeResult = moduleCallable(LATER_TYPE, LATER_TYPE);
            nativeResult.nativeCallable = true;
            body.append(new ConstructStandaloneCallableInsn<>(
                    body.def("callable", nativeResult), STATIC_GDCC, SUB_LATER, "echo"));
        }, "construct_standalone_callable", "result");
    }

    @Test
    default void reachesTheActualStaticStoragePastAnInstancePropertyOfTheSameName() throws IOException {
        var facts = shippedModuleFacts();
        assertModuleProbePublishes(facts, body -> {
            var loaded = body.def("loaded", LATER_MAP);
            body.append(new LoadStaticInsn<>(loaded, SUB_LATER, "shared"));
            body.append(new StoreStaticInsn<>(SUB_LATER, "shared", new HirUse(loaded.id())));
        }, "load_static", "store_static");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new StoreStaticInsn<>(SUB_LATER, "shared", body.input(2))),
                "store_static", "value");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new StoreStaticInsn<>(SUB_LATER, "instance_only", body.input(2))),
                "store_static", "no verified static target");
    }

    @Test
    default void doesNotUseLocalObjectFactsToProveAnExternalStaticStorageType() throws IOException {
        for (var storageType : List.<Function<GdObjectType, GdType>>of(
                type -> type,
                type -> new GdDictionaryType(INT, type),
                type -> moduleCallable(VOID, new GdSignalType(List.of(new GdArrayType(type)))))) {
            var knownType = storageType.apply(NODE_TYPE);
            var localOnlyType = storageType.apply(LATER_TYPE);
            var known = externalStaticFacts(knownType);
            var localOnly = externalStaticFacts(localOnlyType);
            assertNull(known.findObjectClass(LATER));
            assertNull(localOnly.findObjectClass(LATER));
            for (var owner : List.of(EXTERNAL_BASE, EXTERNAL_CHILD)) {
                assertExternalSlotPublishes(known, knownType, slotLoad(owner, knownType));
                assertExternalSlotPublishes(known, knownType, slotStore(owner));
                assertModuleFunctionFailure(externalSlotProbe(localOnlyType, slotLoad(owner, localOnlyType)),
                        localOnly, "probe", "instruction 1 (load_static)", "no verified static target '" + owner + ".slot'");
                assertModuleFunctionFailure(externalSlotProbe(localOnlyType, slotStore(owner)),
                        localOnly, "probe", "instruction 1 (store_static)", "no verified static target '" + owner + ".slot'");
            }
        }
    }

    @Test
    default void preservesReadAccessWhenTheSameInheritedExternalStorageIsNotWritable() throws IOException {
        var writable = externalStaticFacts(INT);
        var target = Objects.requireNonNull(writable.findStaticAccessTarget(EXTERNAL_BASE, "slot"));
        var readOnly = new ModuleFacts(writable) {
            @Override
            public @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String owner, @NotNull String name) {
                if (owner.equals(EXTERNAL_BASE) && name.equals("slot")) {
                    return new StaticAccessTarget(target.startOwner(), target.declaringOwner(), target.kind(),
                            target.type(), false);
                }
                return super.findStaticAccessTarget(owner, name);
            }
        };
        Consumer<ModuleBody> loadAndStore = body -> {
            var loaded = body.def("loaded", INT);
            body.append(new LoadStaticInsn<>(loaded, EXTERNAL_CHILD, "slot"));
            body.append(new StoreStaticInsn<>(EXTERNAL_CHILD, "slot", new HirUse(loaded.id())));
        };
        assertExternalSlotPublishes(writable, INT, loadAndStore);
        assertExternalSlotPublishes(readOnly, INT, slotLoad(EXTERNAL_CHILD, INT));
        assertModuleFunctionFailure(externalSlotProbe(INT, loadAndStore), readOnly, "probe",
                "instruction 2 (store_static)", "only a writable GDCC static field can be stored");
    }

    @Test
    default void comparesContainerMembersStructurallyAtLocalCalls() throws IOException {
        var facts = shippedModuleFacts();
        assertModuleProbePublishes(facts,
                body -> body.append(new CallStaticMethodInsn<>(null, LATER, "accept_array",
                        List.of(body.input(4)))),
                "call_static_method");
        assertModuleProbePublishes(facts,
                body -> body.append(new CallStaticMethodInsn<>(null, LATER, "accept_plain_array",
                        List.of(body.input(4)))),
                "call_static_method");
        assertModuleProbeRejected(facts, false,
                body -> body.append(new CallStaticMethodInsn<>(null, LATER, "accept_array",
                        List.of(body.input(5)))),
                "call_static_method", "no unique exact call route");
    }

    @Test
    default void revalidatesTheSameFrozenCallerBodyAgainstThePublishingModulesDeclarations() throws IOException {
        var facts = shippedModuleFacts();
        var source = moduleProbe(false, body ->
                body.append(new ConstructObjectInsn<>(body.def("object", LATER_TYPE), LATER))).finish(facts);
        var caller = Objects.requireNonNull(publishedFirstBody(source));
        var entry = caller.blocks().getFirst();
        var construct = entry.instructions().getFirst();
        var finish = entry.terminator();

        var accepted = callerModule(false, caller).finish(facts);
        assertSame(caller, publishedFirstBody(accepted));
        assertModuleFunctionFailure(callerModule(true, caller), facts, caller.name(),
                "block 'entry'", "construct_object", "Object class 'Later' is abstract or not constructible");

        assertTrue(caller.isFrozen());
        assertSame(entry, caller.blocks().getFirst());
        assertSame(construct, entry.instructions().getFirst());
        assertSame(finish, entry.terminator());
        assertNull(facts.findObjectClass(LATER));
    }

    @Test
    default void rejectsAnEditableCallerBodyWithoutFreezingOrChangingIt() throws IOException {
        var facts = shippedModuleFacts();
        var caller = callerBuiltinBody("editable", INT);
        var entry = caller.blocks().getFirst();
        var construct = entry.instructions().getFirst();
        assertModuleFunctionFailure(callerModule(false, caller), facts, "editable",
                "caller-provided body must be frozen");
        assertFalse(caller.isFrozen());
        assertSame(construct, entry.instructions().getFirst());

        caller.freeze(facts);
        assertSame(caller, publishedFirstBody(callerModule(false, caller).finish(facts)));
        caller.thaw();
        assertFalse(caller.isFrozen());
    }

    @Test
    default void leavesAllCallerBodiesFrozenAndReleasesTheirPinsAfterTheLastBodyFails() throws IOException {
        var external = shippedModuleFacts();
        var first = callerBuiltinBody("first", BOOL).freeze(external);
        var last = callerBuiltinBody("last", INT).freeze(external);
        var sawFirst = new AtomicBoolean();
        var sawLast = new AtomicBoolean();
        var facts = new ModuleFacts(external) {
            @Override
            public @NotNull List<List<GdType>> findBuiltinConstructorParameters(@NotNull GdType family) {
                if (family.equals(BOOL)) {
                    sawFirst.set(true);
                }
                if (family.equals(INT)) {
                    assertTrue(sawFirst.get(), "the earlier body must reach constructor verification first");
                    for (var caller : List.of(first, last)) {
                        assertTrue(caller.isFrozen());
                        assertThrows(IllegalStateException.class, caller::thaw);
                        assertThrows(IllegalStateException.class, () -> caller.allocateValue("reentrant"));
                        assertThrows(IllegalStateException.class, () -> caller.freeze(external));
                        assertTrue(caller.isFrozen());
                    }
                    sawLast.set(true);
                    return List.of();
                }
                return super.findBuiltinConstructorParameters(family);
            }
        };
        assertModuleFunctionFailure(callerModule(false, first, last), facts, "last",
                "block 'entry'", "construct_builtin", "no exact builtin constructor signature");
        assertTrue(sawLast.get());
        for (var caller : List.of(first, last)) {
            assertTrue(caller.isFrozen());
            caller.thaw();
            assertFalse(caller.isFrozen());
        }
        assertFalse(external.findBuiltinConstructorParameters(INT).isEmpty());
        assertNull(external.findObjectClass(LATER));
    }

    @Test
    default void requiresDistinctFrozenCallerBodiesForSameNamedFunctionsOnDifferentOwners() throws IOException {
        var facts = shippedModuleFacts();
        var first = callerBuiltinBody("work", INT).freeze(facts);
        assertModuleFunctionFailure(twoOwnerModule(first, first), facts, "work",
                "class 'Later', function 'work'", "caller-provided body is already used",
                "by class 'First', function 'work'");
        assertTrue(first.isFrozen());
        first.thaw();
        assertFalse(first.isFrozen());

        first.freeze(facts);
        var second = callerBuiltinBody("work", INT).freeze(facts);
        var published = twoOwnerModule(first, second).finish(facts);
        var firstBody = publishedFirstBody(published);
        var secondBody = Objects.requireNonNull(published.findClass(LATER)).functions().getFirst().body();
        assertSame(first, firstBody);
        assertSame(second, secondBody);
        assertNotSame(firstBody, secondBody);
        assertTrue(first.isFrozen());
        assertTrue(second.isFrozen());
    }

    private static HirInstructionFacts externalStaticFacts(GdType type) throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var base = new LirClassDef(EXTERNAL_BASE, "Node");
        var slot = new LirPropertyDef("slot", type);
        slot.setStatic(true);
        base.addProperty(slot);
        registry.addGdccClass(base);
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        assertEquals(new StaticAccessTarget(EXTERNAL_BASE, EXTERNAL_BASE, GDCC_FIELD, type, true),
                facts.findStaticAccessTarget(EXTERNAL_BASE, "slot"));
        return facts;
    }

    private static Consumer<ModuleBody> slotLoad(String owner, GdType type) {
        return body -> body.append(new LoadStaticInsn<>(body.def("loaded", type), owner, "slot"));
    }

    private static Consumer<ModuleBody> slotStore(String owner) {
        return body -> body.append(new StoreStaticInsn<>(owner, "slot", body.input(0)));
    }

    private static void assertExternalSlotPublishes(HirInstructionFacts facts, GdType type, Consumer<ModuleBody> author) {
        var module = externalSlotProbe(type, author).finish(facts);
        assertTrue(Objects.requireNonNull(publishedFirstBody(module)).isFrozen());
    }

    private static HirModuleBuilder externalSlotProbe(GdType type, Consumer<ModuleBody> author) {
        var probe = moduleFunction("probe", true, VOID, List.of(type), null);
        var builder = new HirModuleBuilder("External storage");
        builder.addClass(moduleClass(EARLY, "Node", false, List.of(), List.of(), List.of(probe)));
        builder.addClass(moduleClass(EXTERNAL_CHILD, EXTERNAL_BASE, false, List.of(), List.of(), List.of()));
        builder.addClass(moduleClass(LATER, "Node", false, List.of(), List.of(), List.of()));
        builder.defineBody(EARLY, probe.name(), editor -> {
            var body = moduleBody(editor, probe);
            author.accept(body);
            body.finish(null);
        });
        return builder;
    }

    private static void assertModuleProbePublishes(HirInstructionFacts facts,
                                                   Consumer<ModuleBody> author, String... opcodes) {
        var module = moduleProbe(false, author).finish(facts);
        assertEquals(List.of(EARLY, SUB_LATER, LATER), module.classes().stream().map(HirClass::name).toList());
        var body = Objects.requireNonNull(publishedFirstBody(module));
        assertTrue(body.isFrozen());
        assertEquals(List.of(opcodes), body.blocks().getFirst().instructions().stream()
                .map(instruction -> instruction.opcode().opcodeName()).toList());
    }

    private static void assertModuleProbeRejected(HirInstructionFacts facts, boolean abstractLater,
                                                  Consumer<ModuleBody> author, String... expected) {
        var builder = moduleProbe(abstractLater, author);
        assertModuleFunctionFailure(builder, facts, "probe", expected);
    }

    private static @Nullable HirFunction publishedFirstBody(HirModule module) {
        return Objects.requireNonNull(module.findClass(EARLY)).functions().getFirst().body();
    }

    private static HirModuleBuilder callerModule(boolean abstractLater, HirFunction... callers) {
        var declarations = Arrays.stream(callers).map(HirModuleFunctionCases::callerDeclaration).toList();
        var builder = new HirModuleBuilder("Caller bodies");
        builder.addClass(moduleClass(EARLY, "Node", false, List.of(), List.of(), declarations));
        builder.addClass(moduleClass(LATER, "Node", abstractLater, List.of(), List.of(), List.of()));
        // All declared signature types must stay known even when only the constructor target changes.
        builder.addClass(moduleClass(SUB_LATER, LATER, false, List.of(), List.of(), List.of()));
        return builder;
    }

    private static HirModuleBuilder twoOwnerModule(HirFunction first, HirFunction second) {
        var builder = new HirModuleBuilder("Distinct body ownership");
        builder.addClass(moduleClass(EARLY, "Node", false, List.of(), List.of(), List.of(callerDeclaration(first))));
        builder.addClass(moduleClass(LATER, "Node", false, List.of(), List.of(), List.of(callerDeclaration(second))));
        return builder;
    }

    private static HirFunctionDecl callerDeclaration(HirFunction caller) {
        var signature = caller.signature();
        return moduleFunction(caller.name(), true, signature.returnType(), signature.parameterTypes(), caller);
    }

    private static HirFunction callerBuiltinBody(String name, GdType family) {
        var caller = HirFunction.create(name, new HirFunctionSignature(List.of(), VOID));
        var entry = caller.allocateBlock("entry");
        caller.addBlock(entry, List.of());
        caller.setEntryBlock(entry);
        var def = new HirDef(caller.allocateValue("result"), family);
        caller.appendInstruction(entry, new ConstructBuiltinInsn<>(def, List.of()));
        caller.setTerminator(entry, new ReturnInsn<>(null));
        return caller;
    }

    private static void assertModuleFunctionFailure(HirModuleBuilder builder, HirInstructionFacts facts, String name,
                                                    String... expected) {
        var failure = assertThrows(InvalidHirModuleException.class, () -> builder.finish(facts));
        var message = Objects.requireNonNull(failure.getMessage());
        assertTrue(message.contains("'" + name + "'"), message);
        for (var part : expected) {
            assertTrue(message.contains(part), () -> "Missing '" + part + "': " + message);
        }
    }

    private static HirModuleBuilder moduleProbe(boolean abstractLater, Consumer<ModuleBody> author) {
        return moduleProbe(abstractLater, true, author);
    }

    private static HirModuleBuilder moduleProbe(boolean abstractLater, boolean staticEcho, Consumer<ModuleBody> author) {
        var goodArray = new GdArrayType(moduleCallable(INT, LATER_TYPE));
        var otherArray = new GdArrayType(moduleCallable(INT, SUB_LATER_TYPE));
        var probe = moduleFunction("probe", true, VOID,
                List.of(SUB_LATER_TYPE, LATER_TYPE, INT, VARIANT, goodArray, otherArray), null);
        var echo = moduleFunction("echo", staticEcho, LATER_TYPE, List.of(LATER_TYPE), null);
        var compute = moduleFunction("compute", false, INT, List.of(LATER_TYPE, INT), null);
        var acceptArray = moduleFunction("accept_array", true, VOID, List.of(goodArray), null);
        var acceptPlainArray = moduleFunction("accept_plain_array", true, VOID,
                List.of(new GdArrayType(VARIANT)), null);
        var module = new HirModuleBuilder("Forward declarations");
        module.addClass(moduleClass(EARLY, "Node", false, List.of(), List.of(), List.of(probe)));
        module.addClass(moduleClass(SUB_LATER, LATER, false, List.of(),
                List.of(moduleField("shared", INT, false), moduleField("instance_only", INT, false)), List.of()));
        module.addClass(moduleClass(LATER, "Node", abstractLater,
                List.of(new HirSignal("changed", List.of(), List.of(new HirSignalParameter("object", LATER_TYPE)))),
                List.of(moduleField("shared", LATER_MAP, true)), List.of(echo, compute, acceptArray, acceptPlainArray)));
        module.defineBody(EARLY, probe.name(), editor -> {
            var body = moduleBody(editor, probe);
            author.accept(body);
            body.finish(null);
        });
        module.defineBody(LATER, echo.name(), editor -> {
            var body = moduleBody(editor, echo);
            body.finish(body.input(0));
        });
        module.defineBody(LATER, compute.name(), editor -> {
            var body = moduleBody(editor, compute);
            body.finish(body.input(1));
        });
        module.defineBody(LATER, acceptArray.name(), editor -> moduleBody(editor, acceptArray).finish(null));
        module.defineBody(LATER, acceptPlainArray.name(), editor -> moduleBody(editor, acceptPlainArray).finish(null));
        return module;
    }

    private static HirClass moduleClass(String name, String parent, boolean isAbstract, List<HirSignal> signals,
                                        List<HirProperty> properties, List<HirFunctionDecl> methods) {
        return new HirClass(name, parent, isAbstract, false, null, null, List.of(), signals, properties, methods);
    }

    private static HirProperty moduleField(String name, GdType type, boolean isStatic) {
        return new HirProperty(name, type, isStatic, List.of(), null, null, null);
    }

    private static HirFunctionDecl moduleFunction(String name, boolean isStatic, GdType result, List<GdType> inputs,
                                                  @Nullable HirFunction body) {
        var parameters = new ArrayList<HirParameter>();
        for (var type : inputs) {
            parameters.add(new HirParameter("input" + parameters.size(), type, null));
        }
        return new HirFunctionDecl(name, isStatic, false, false, false, List.of(), parameters, result, body);
    }

    private static HirInstructionFacts shippedModuleFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static GdCallableType moduleCallable(GdType result, GdType... inputs) {
        var type = new GdCallableType();
        type.returnType = result;
        type.arguments = List.of(inputs);
        return type;
    }

    private static ModuleBody moduleBody(BodyEditor editor, HirFunctionDecl declaration) {
        var entry = editor.allocateBlock("entry");
        var parameters = declaration.parameters().stream()
                .map(parameter -> new HirDef(editor.allocateValue(parameter.name()), parameter.type())).toList();
        editor.addBlock(entry, parameters);
        editor.setEntryBlock(entry);
        return new ModuleBody(editor, entry, parameters.stream().map(value -> new HirUse(value.id())).toList());
    }

    /// Retains registry evidence while a probe replaces a single instruction fact.
    class ModuleFacts implements HirInstructionFacts {
        private final HirInstructionFacts external;

        private ModuleFacts(HirInstructionFacts external) {
            this.external = external;
        }

        @Override
        public @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String name) {
            return external.exactCanonicalNameStatus(name);
        }

        @Override
        public @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(@NotNull String owner) {
            return external.findAbstractInstanceContracts(owner);
        }

        @Override
        public boolean isAmbiguousTypeName(@NotNull String name) {
            return external.isAmbiguousTypeName(name);
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String name) {
            return external.findObjectSuperclass(name);
        }

        @Override
        public @Nullable ObjectClass findObjectClass(@NotNull String name) {
            return external.findObjectClass(name);
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
            return external.resolveUnaryOperatorReturnType(op, operand);
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(
                @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
            return external.resolveBinaryOperatorReturnType(op, left, right);
        }

        @Override
        public @NotNull List<List<GdType>> findBuiltinConstructorParameters(@NotNull GdType resultFamily) {
            return external.findBuiltinConstructorParameters(resultFamily);
        }

        @Override
        public @Nullable StaticAccessTarget findStaticAccessTarget(@NotNull String owner, @NotNull String name) {
            return external.findStaticAccessTarget(owner, name);
        }
    }

    /// @param editor module-owned authoring projection
    /// @param entry  the body receiving the test instructions
    /// @param inputs the entry parameter uses in declaration order
    record ModuleBody(BodyEditor editor, BlockId entry, List<HirUse> inputs) {
        HirUse input(int index) {
            return inputs.get(index);
        }

        HirDef def(String name, GdType type) {
            return new HirDef(editor.allocateValue(name), type);
        }

        void append(HirInstruction<Hir> instruction) {
            editor.appendInstruction(entry, instruction);
        }

        void guard() {
            append(new AssertObjectLiveInsn<>(input(0)));
        }

        void finish(@Nullable HirUse value) {
            editor.setTerminator(entry, new ReturnInsn<>(value));
        }
    }
}
