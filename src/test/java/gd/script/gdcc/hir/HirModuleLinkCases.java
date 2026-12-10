package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdccCoroStateType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.*;
import static gd.script.gdcc.hir.HirInstructionFacts.CanonicalNameStatus.AVAILABLE;
import static gd.script.gdcc.hir.HirInstructionFacts.CanonicalNameStatus.OCCUPIED;
import static gd.script.gdcc.hir.HirInstructionFacts.CanonicalNameStatus.UNKNOWN;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.*;

interface HirModuleLinkCases {
    @Test
    default void requiresExactCanonicalParentsAndRejectsOwnerCollisions() throws IOException {
        var registry = externalRegistry();
        registry.addGdccClass(new LirClassDef("ExistingExternal", "Node"), "ExternalAlias");
        registry.freeze();
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var published = withSimpleBodies("Canonical classes",
                hirClass("Outer__sub__Inner", "GdccCoroState", false),
                hirClass("GdccCoroState", "ExistingExternal", false)).finish(facts);
        assertEquals("GdccCoroState", requireClass(published, "Outer__sub__Inner").superName());
        assertEquals("ExistingExternal", requireClass(published, "GdccCoroState").superName());

        for (var parent : List.of("Vector2", "Error", "UnknownParent", "node", "ExternalAlias")) {
            rejectModule(withSimpleBodies("Invalid parent", hirClass("Orphan", parent, false)), facts, "Orphan");
        }
        for (var collision : List.of("Node", "Vector2", "int", "Array", "Dictionary", "Error", "ExistingExternal",
                GdccCoroStateType.LIR_TYPE_TEXT, "_gdcc_coro_state_Later__coro__work")) {
            rejectModule(withSimpleBodies("Colliding class", hirClass(collision, "Node", false)), facts, collision);
        }
        rejectModule(withSimpleBodies("Cyclic classes", hirClass("CycleA", "CycleB", false),
                hirClass("CycleB", "CycleA", false)), facts, "inheritance cycle");
    }

    @Test
    default void distinguishesBodylessAbstractDeclarationsFromInvalidBodyShapes() throws IOException {
        var facts = externalFacts();
        var receiver = receiver("AbstractNode");
        var declaration = new HirFunctionDecl("operation", false, true, false, false,
                List.of(new HirAnnotation("contract", "")), List.of(receiver), VOID, null);
        var owner = hirClass("AbstractNode", "Node", true, declaration);
        var saved = requireFunction(requireClass(withSimpleBodies("Bodyless", owner).finish(facts), owner.name()), "operation");
        assertTrue(saved.isAbstract());
        assertFalse(saved.isStatic());
        assertEquals(List.of(receiver), saved.parameters());
        assertEquals(List.of(new HirAnnotation("contract", "")), saved.annotations());
        assertNull(saved.body());

        var builder = new HirFunctionBuilder("operation", new HirFunctionSignature(List.of(receiver.type()), VOID));
        var entry = builder.allocateBlock("entry");
        builder.addBlock(entry, List.of(new HirDef(builder.allocateValue(receiver.name()), receiver.type())));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var body = builder.finish();
        var abstractWithBody = new HirFunctionDecl("operation", false, true, false, false, List.of(),
                List.of(receiver), VOID, body);
        rejectModule(withSimpleBodies("Abstract has body", hirClass(owner.name(), "Node", true, abstractWithBody)),
                facts, owner.name(), "operation");
        assertTrue(body.isFrozen());
        rejectModule(withSimpleBodies("Abstract static", hirClass(owner.name(), "Node", true,
                function("operation", true, true, false, false, VOID))), facts, owner.name(), "operation");
        rejectModule(withSimpleBodies("Abstract on concrete", hirClass(owner.name(), "Node", false, declaration)),
                facts, owner.name(), "operation");

        var concreteWithoutBody = new HirModuleBuilder("Missing body");
        concreteWithoutBody.addClass(hirClass(owner.name(), "Node", false,
                function("operation", false, false, false, false, VOID, receiver)));
        rejectModule(concreteWithoutBody, facts, owner.name(), "operation");
    }

    @Test
    default void checksVisibleAbstractObligationsUsingExactStructuralAbi() throws IOException {
        var facts = externalFacts();
        var abstractFunction = function("compute", false, true, true, false, new GdIntType(),
                receiver("AbstractBase"), parameter("input", contractPayload(new GdIntType(), false)));
        var parent = hirClass("AbstractBase", "Node", true, abstractFunction);
        var intermediate = hirClass("AbstractMiddle", "AbstractBase", true);
        var correct = function("compute", false, false, true, false, new GdIntType(),
                receiver("LeafImpl"), parameter("renamed", contractPayload(new GdIntType(), false)));
        var implementation = hirClass("LeafImpl", "AbstractMiddle", false, correct);
        var module = withSimpleBodies("Forward abstract chain",
                hirClass("InheritedImpl", "LeafImpl", false), implementation, intermediate, parent).finish(facts);
        assertNull(requireFunction(requireClass(module, "AbstractBase"), "compute").body());
        assertTrue(requireClass(module, "AbstractMiddle").functions().isEmpty());
        assertTrue(requireClass(module, "InheritedImpl").functions().isEmpty());
        var concrete = requireFunction(requireClass(module, "LeafImpl"), "compute");
        assertEquals(List.of("receiver", "renamed"), concrete.parameters().stream().map(HirParameter::name).toList());
        assertTrue(concrete.isVararg());
        assertNotNull(concrete.body());

        var userParameter = correct.parameters().getLast();
        var alternatives = List.of(
                function("compute", true, false, true, false, INT, userParameter),
                function("compute", false, false, true, true, INT, receiver("LeafImpl"), userParameter),
                function("compute", false, false, false, false, INT, receiver("LeafImpl"), userParameter),
                function("compute", false, false, true, false, VOID, receiver("LeafImpl"), userParameter),
                function("compute", false, false, true, false, INT, receiver("LeafImpl")),
                function("compute", false, false, true, false, INT, receiver("LeafImpl"),
                        parameter("renamed", contractPayload(new GdFloatType(), false))),
                function("compute", false, false, true, false, INT, receiver("LeafImpl"),
                        parameter("renamed", contractPayload(new GdIntType(), true))));
        for (var mismatched : alternatives) {
            rejectModule(withSimpleBodies("Wrong implementation",
                            hirClass("LeafImpl", "AbstractMiddle", false, mismatched), intermediate, parent), facts,
                    "LeafImpl", "compute");
        }
        rejectModule(withSimpleBodies("Missing implementation",
                hirClass("LeafImpl", "AbstractMiddle", false), intermediate, parent), facts, "LeafImpl", "compute");
    }

    @Test
    default void provesExternalGdccObligationsWithoutTreatingNodeVirtualsAsRequired() throws IOException {
        var registry = externalRegistry();
        var externalBase = new LirClassDef("ExternalAbstract", "Node");
        externalBase.setAbstract(true);
        var method = new LirFunctionDef("score");
        method.setAbstract(true);
        method.setReturnType(new GdIntType());
        method.addParameter(new LirParameterDef("self", new GdObjectType("ExternalAbstract"), null, method));
        method.addParameter(new LirParameterDef("amount", new GdIntType(), null, method));
        externalBase.addFunction(method);
        registry.addGdccClass(externalBase);
        registry.freeze();
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        var implementation = function("score", false, false, false, false, new GdIntType(),
                receiver("ExternalChild"), parameter("value", new GdIntType()));
        var module = withSimpleBodies("External declaration",
                hirClass("ExternalChild", "ExternalAbstract", false, implementation),
                hirClass("OrdinaryNode", "Node", false)).finish(facts);
        assertEquals("ExternalAbstract", requireClass(module, "ExternalChild").superName());
        assertTrue(requireClass(module, "OrdinaryNode").functions().isEmpty());
        assertNull(module.findClass("ExternalAbstract"));
        rejectModule(withSimpleBodies("Unimplemented external declaration",
                hirClass("ExternalChild", "ExternalAbstract", false)), facts, "ExternalChild", "score");
    }

    @Test
    default void requiresTheShippedEditorScriptVirtualButNotOptionalEngineVirtuals() throws IOException {
        var facts = externalFacts();
        var partial = hirClass("ScriptImplementation", "EditorScript", false);
        rejectModule(withSimpleBodies("Missing required engine method", partial), facts, partial.name(), "_run");

        var method = function("_run", false, false, false, false, VOID, receiver(partial.name()));
        var module = withSimpleBodies("Implements required engine method",
                hirClass(partial.name(), "EditorScript", false, method), hirClass("OptionalVirtuals", "Node", false))
                .finish(facts);
        var saved = requireFunction(requireClass(module, partial.name()), "_run");
        assertNotNull(saved.body());
        assertTrue(saved.body().isFrozen());
        assertTrue(requireClass(module, "OptionalVirtuals").functions().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    default void retainsARequiredContractThroughAnAlreadyValidImplementation(boolean externalParent) throws IOException {
        var inherited = runChain(externalParent);
        var owner = requireClass(inherited.builder().finish(inherited.facts()), "RunLeaf");
        assertTrue(owner.functions().isEmpty());

        var reimplementation = runChain(externalParent,
                function("_run", false, false, false, false, VOID, receiver("RunLeaf")));
        var exact = requireFunction(requireClass(reimplementation.builder().finish(reimplementation.facts()), "RunLeaf"), "_run");
        assertNotNull(exact.body());
        assertTrue(exact.body().isFrozen());

        var sameNameStatic = runChain(externalParent, function("_run", true, false, false, false, INT));
        var staticFunction = requireFunction(
                requireClass(sameNameStatic.builder().finish(sameNameStatic.facts()), "RunLeaf"), "_run");
        assertTrue(staticFunction.isStatic());
        assertNotNull(staticFunction.body());
        assertTrue(staticFunction.body().isFrozen());
    }

    @ParameterizedTest
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    default void rejectsANearerUnusableOverrideOfAnAlreadyImplementedRequiredMethod(boolean externalParent, boolean hidden)
            throws IOException {
        var nearer = function("_run", false, false, false, hidden, hidden ? VOID : INT, receiver("RunLeaf"));
        var unrelated = withSimpleBodies("Ordinary method",
                hirClass("RunLeaf", "Node", false, nearer)).finish(externalFacts());
        assertNotNull(requireFunction(requireClass(unrelated, "RunLeaf"), "_run").body());

        var fixture = runChain(externalParent, nearer);
        rejectModule(fixture.builder(), fixture.facts(), "RunLeaf", "abstract instance contract", "EditorScript._run",
                "nearest declaration");
    }

    @Test
    default void aNoncanonicalMethodNameCannotDischargeAnAbstractInstanceContract() throws IOException {
        var facts = externalFacts();
        var accepted = namedContract("bindable_name").finish(facts);
        assertNull(requireFunction(requireClass(accepted, "BindBase"), "bindable_name").body());
        var implementation = requireFunction(requireClass(accepted, "BindLeaf"), "bindable_name").body();
        assertNotNull(implementation);
        assertTrue(implementation.isFrozen());

        rejectModule(namedContract("bad-name"), facts, "BindBase", "bad-name", "abstract");
    }

    @Test
    default void distinguishesIntrinsicOccupancyFromNamesKnownOnlyToTheRegistry() throws IOException {
        var empty = HirInstructionFacts.empty();
        var registry = externalRegistry();
        registry.addGdccClass(new LirClassDef("ExternalOccupant", "Node"));
        registry.freeze();
        var loaded = HirInstructionFacts.fromClassRegistry(registry);
        assertAll(
                () -> {
                    for (var name : List.of("Node", "Error", "ExternalOccupant", "UnusedModuleName")) {
                        assertEquals(UNKNOWN, empty.exactCanonicalNameStatus(name), name);
                    }
                },
                () -> {
                    for (var name : List.of("int", "Vector2", "Array", GdccCoroStateType.LIR_TYPE_TEXT,
                            "_gdcc_coro_state_Later__coro__work")) {
                        assertEquals(OCCUPIED, empty.exactCanonicalNameStatus(name), name);
                    }
                },
                () -> {
                    for (var name : List.of("Node", "Error", "ExternalOccupant")) {
                        assertEquals(OCCUPIED, loaded.exactCanonicalNameStatus(name), name);
                    }
                    assertEquals(AVAILABLE, loaded.exactCanonicalNameStatus("UnusedModuleName"));
                }
        );
    }

    @Test
    default void parentFactsAloneCannotProveThatAnUnregisteredClassNameIsAvailable() throws IOException {
        var loaded = externalFacts();
        var empty = HirInstructionFacts.empty();
        var parentOnly = limitedFacts(loaded, empty::exactCanonicalNameStatus, false);
        var candidate = hirClass("UnusedModuleName", "Node", true);
        assertNotNull(parentOnly.findObjectClass("Node"));
        assertEquals(loaded.findObjectSuperclass("Node"), parentOnly.findObjectSuperclass("Node"));
        assertNotNull(requireClass(withSimpleBodies("Known namespace", candidate).finish(loaded), candidate.name()));

        assertAll(
                () -> rejectModule(withSimpleBodies("Partial facts", candidate),
                        parentOnly, candidate.name(), "occupancy"),
                () -> rejectModule(withSimpleBodies("Partial facts", hirClass("Error", "Node", true)),
                        parentOnly, "Error", "occupancy")
        );
    }

    @Test
    default void rejectsUnknownExternalProofRatherThanAssumingAnEmptyAnswer() throws IOException {
        var facts = externalFacts();
        var owner = hirClass("NeedsExternalProof", "Node", false);
        withSimpleBodies("Known facts", owner).finish(facts);
        rejectModule(withSimpleBodies("Proof boundary", owner),
                limitedFacts(facts, _ -> UNKNOWN, true), owner.name(), "occupancy");
        rejectModule(withSimpleBodies("Proof boundary", owner),
                limitedFacts(facts, facts::exactCanonicalNameStatus, false), owner.name(), "abstract instance contracts");
    }

    @Test
    default void preservesExplicitReceiversAndDefaultSuffixesWithoutInventingARestParameter() throws IOException {
        var facts = externalFacts();
        var receiver = receiver("Later");
        var helper = function("_default_m$n", false, false, false, true, INT, receiver);
        var staticHelper = function("_default_s_m$n", true, false, false, true, INT);
        var first = parameter("fixed", INT);
        var second = new HirParameter("n", INT, helper.name());
        var third = new HirParameter("extra", INT, staticHelper.name());
        var method = function("m", false, false, true, false, VOID, receiver, first, second, third);
        var staticFirst = new HirParameter("receiver", INT, staticHelper.name());
        var staticMethod = function("staticM", true, false, false, false, VOID, staticFirst);
        var good = withSimpleBodies("Default suffix",
                hirClass("Later", "Node", false, method, staticMethod, helper, staticHelper)).finish(facts);
        var saved = requireClass(good, "Later");
        assertEquals(List.of(receiver, first, second, third), requireFunction(saved, "m").parameters());
        assertTrue(requireFunction(saved, "m").isVararg());
        assertEquals(List.of(staticFirst), requireFunction(saved, "staticM").parameters());
        assertTrue(requireFunction(saved, helper.name()).isHidden());
        assertTrue(requireFunction(saved, staticHelper.name()).isStatic());

        for (var invalid : List.of(
                function("m", false, false, true, false, VOID),
                function("m", false, false, true, false, VOID, parameter("receiver", INT)),
                function("m", false, false, true, false, VOID, receiver("Node"), first, second, third),
                function("m", false, false, true, false, VOID, new HirParameter("receiver", receiver.type(), helper.name()),
                        first, second, third),
                function("m", false, false, true, false, VOID, receiver, second, first))) {
            rejectModule(withSimpleBodies("Wrong signature", hirClass("Later", "Node", false, invalid, helper, staticHelper)),
                    facts, "Later", "m");
        }
        var invalidStatic = function("staticM", true, false, false, false, VOID,
                new HirParameter("n", INT, helper.name()));
        rejectModule(withSimpleBodies("Static cannot use instance default",
                hirClass("Later", "Node", false, invalidStatic, helper, staticHelper)), facts, "Later", "staticM");
    }

    @Test
    default void linksPropertyHelpersByRoleAndExactOwnerWithoutSynthesizingAccessors() throws IOException {
        var facts = externalFacts();
        var self = receiver("Later");
        var initStatic = function("initGlobal", true, false, false, true, new GdIntType());
        var initInstance = function("initCount", false, false, false, true, new GdIntType(), self);
        var getter = function("readCount", false, false, false, false, new GdIntType(), self);
        var setter = function("writeCount", false, false, false, false, VOID, self, parameter("value", new GdIntType()));
        var count = property("count", INT, false, initInstance.name(), getter.name(), setter.name());
        var global = property("global", INT, true, initStatic.name(), null, null);
        var noHelpers = property("plain", INT, false, null, null, null);
        var module = withSimpleBodies("Property links",
                propertyClass("Later", "Node", List.of(count, global, noHelpers), initStatic, initInstance, getter, setter))
                .finish(facts);
        var saved = requireClass(module, "Later");
        assertEquals(List.of(count, global, noHelpers), saved.properties());
        assertEquals(List.of("initGlobal", "initCount", "readCount", "writeCount"),
                saved.functions().stream().map(HirFunctionDecl::name).toList());
        assertNull(saved.properties().getLast().getterFunc());
        assertNull(saved.properties().getLast().setterFunc());

        for (var invalid : List.of(
                property("global", INT, true, initStatic.name(), getter.name(), null),
                property("global", INT, true, initStatic.name(), null, setter.name()),
                property("global", INT, true, initInstance.name(), null, null),
                property("count", INT, false, initStatic.name(), getter.name(), setter.name()),
                property("count", INT, false, "InitCount", getter.name(), setter.name()),
                property("count", INT, false, initInstance.name(), "unknownGetter", setter.name()))) {
            rejectModule(withSimpleBodies("Bad property link",
                            propertyClass("Later", "Node", List.of(invalid), initStatic, initInstance, getter, setter)),
                    facts, "Later", invalid.name());
        }

        var inheritedInitializer = function("initCount", false, false, false, true, INT, receiver("Base"));
        var base = hirClass("Base", "Node", false, inheritedInitializer);
        rejectModule(withSimpleBodies("Inherited helper is not same owner",
                propertyClass("Later", "Base", List.of(property("count", INT, false, initInstance.name(), null, null))),
                base), facts, "Later", "count");
        rejectModule(withSimpleBodies("Another class cannot provide a helper",
                propertyClass("Later", "Node", List.of(property("count", INT, false, initInstance.name(), null, null))),
                base), facts, "Later", "count");
    }

    @Test
    default void rejectsWrongHelperAbiEvenWhenTheTargetIsAnOtherwiseLegalFunction() throws IOException {
        var facts = externalFacts();
        var self = receiver("Later");
        var value = parameter("value", INT);
        var fallback = function("fallback", true, false, false, true, INT);
        var owningProperty = property("count", INT, false, null, "readCount", "writeCount");
        var getter = function("readCount", false, false, false, false, INT, self);
        var setter = function("writeCount", false, false, false, false, VOID, self, value);

        for (var badGetter : List.of(
                function("readCount", false, false, false, true, INT, self),
                function("readCount", true, false, false, false, INT),
                function("readCount", false, false, true, false, INT, self),
                function("readCount", false, false, false, false, INT, self,
                        new HirParameter("value", INT, fallback.name())),
                function("readCount", false, false, false, false, VOID, self),
                function("readCount", false, false, false, false, INT, self, value))) {
            withSimpleBodies("Functions are valid without the link",
                    hirClass("Later", "Node", false, badGetter, setter, fallback)).finish(facts);
            rejectModule(withSimpleBodies("Bad getter",
                            propertyClass("Later", "Node", List.of(owningProperty), badGetter, setter, fallback)),
                    facts, "Later", "count");
        }
        for (var badSetter : List.of(
                function("writeCount", false, false, false, false, VOID, self),
                function("writeCount", false, false, false, false, VOID, self, parameter("value", STRING_NAME)),
                function("writeCount", false, false, false, false, INT, self, value))) {
            withSimpleBodies("Functions are valid without the link", hirClass("Later", "Node", false, getter, badSetter))
                    .finish(facts);
            rejectModule(withSimpleBodies("Bad setter",
                            propertyClass("Later", "Node", List.of(owningProperty), getter, badSetter)),
                    facts, "Later", "count");
        }
        var declaredAbstractGetter = function("readCount", false, true, false, false, INT, self);
        var abstractOwner = new HirClass("Later", "Node", true, false, null, null, List.of(), List.of(),
                List.of(owningProperty), List.of(declaredAbstractGetter, setter));
        rejectModule(withSimpleBodies("Accessor cannot be abstract", abstractOwner), facts, "Later", "count");

        var payload = property("payload", new GdObjectType("Node"), false, null, "readPayload", null);
        var exact = function("readPayload", false, false, false, false, new GdObjectType("Node"), self);
        var upcastOnly = function("readPayload", false, false, false, false, new GdObjectType("Later"), self);
        withSimpleBodies("Exact object accessor",
                propertyClass("Later", "Node", List.of(payload), exact)).finish(facts);
        withSimpleBodies("The covariant-looking function itself is valid", hirClass("Later", "Node", false, upcastOnly))
                .finish(facts);
        rejectModule(withSimpleBodies("Accessor return must be exact",
                propertyClass("Later", "Node", List.of(payload), upcastOnly)), facts, "Later", "payload");
    }

    @Test
    default void rejectsDefaultAndInitializerHelpersThatWouldRequireImplicitAdaptation() throws IOException {
        var facts = externalFacts();
        var self = receiver("Later");
        var source = function("fallback", true, false, false, true, INT);
        var alternatives = List.of(
                function("defaultCount", true, false, false, false, INT),
                function("defaultCount", true, false, true, true, INT),
                function("defaultCount", true, false, false, true, VOID),
                function("defaultCount", true, false, false, true, INT, parameter("input", INT)),
                function("defaultCount", true, false, false, true, INT, new HirParameter("input", INT, source.name())));
        var ownerFunction = function("consume", false, false, false, false, VOID, self,
                new HirParameter("count", INT, "defaultCount"));
        var field = property("count", INT, true, "defaultCount", null, null);
        for (var invalid : alternatives) {
            withSimpleBodies("Valid stand-alone helper declaration", hirClass("Later", "Node", false, invalid, source))
                    .finish(facts);
            rejectModule(withSimpleBodies("Invalid default link",
                    hirClass("Later", "Node", false, ownerFunction, invalid, source)), facts, "Later", "consume");
            rejectModule(withSimpleBodies("Invalid initializer link",
                    propertyClass("Later", "Node", List.of(field), invalid, source)), facts, "Later", "count");
        }
    }

    @Test
    default void failedLastDeclarationDoesNotPublishOrPolluteCallerFacts() throws IOException {
        var registry = externalRegistry();
        var existing = new LirClassDef("ExternalStable", "Node");
        registry.addGdccClass(existing);
        registry.freeze();
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var first = hirClass("First", "ExternalStable", false);
        var init = function("initCount", true, false, false, true, INT);
        var invalid = propertyClass("Last", "First", List.of(property("late", INT, true, "InitCount", null, null)), init);
        rejectModule(withSimpleBodies("Last declaration fails", first, invalid), facts, "Last", "late");
        assertTrue(registry.isFrozen());
        assertSame(existing, registry.findGdccClass("ExternalStable"));
        assertNull(facts.findObjectClass("First"));
        assertNull(facts.findObjectClass("Last"));

        var repaired = propertyClass("Last", "First", List.of(property("late", INT, true, init.name(), null, null)), init);
        var module = withSimpleBodies("Last declaration repaired", first, repaired).finish(facts);
        assertEquals(List.of("First", "Last"), module.classes().stream().map(HirClass::name).toList());
        assertNull(facts.findObjectClass("First"));
        assertNull(facts.findObjectClass("Last"));
    }

    private static HirClass propertyClass(String name, String parent, List<HirProperty> properties,
                                          HirFunctionDecl... functions) {
        return new HirClass(name, parent, false, false, null, null, List.of(), List.of(), properties, List.of(functions));
    }

    private static GdType contractPayload(GdType callableArgument, boolean nativeCallable) {
        var callable = new GdCallableType();
        callable.returnType = VOID;
        callable.arguments = List.of(callableArgument);
        callable.nativeCallable = nativeCallable;
        return new GdDictionaryType(STRING_NAME, new GdSignalType(List.of(new GdArrayType(callable))));
    }

    private static RunChain runChain(boolean externalParent, HirFunctionDecl... leafMethods) throws IOException {
        var registry = externalRegistry();
        HirModuleBuilder builder;
        if (externalParent) {
            var middle = new LirClassDef("ExternalRunBase", "EditorScript");
            var method = new LirFunctionDef("_run");
            method.setReturnType(VOID);
            method.addParameter(new LirParameterDef("self", new GdObjectType("ExternalRunBase"), null, method));
            middle.addFunction(method);
            registry.addGdccClass(middle);
            builder = withSimpleBodies("Protected instance contract", hirClass("RunLeaf", "ExternalRunBase", false, leafMethods));
        } else {
            var implementation = function("_run", false, false, false, false, VOID, receiver("LocalRunBase"));
            builder = withSimpleBodies("Protected instance contract", hirClass("RunLeaf", "LocalRunBase", false, leafMethods),
                    hirClass("LocalRunBase", "EditorScript", false, implementation));
        }
        registry.freeze();
        return new RunChain(builder, HirInstructionFacts.fromClassRegistry(registry));
    }

    private static HirModuleBuilder namedContract(String name) {
        return withSimpleBodies("Named instance contract",
                hirClass("BindLeaf", "BindBase", false, function(name, false, false, false, false, VOID, receiver("BindLeaf"))),
                hirClass("BindBase", "Node", true, function(name, false, true, false, false, VOID, receiver("BindBase"))));
    }

    private static HirInstructionFacts limitedFacts(HirInstructionFacts registryFacts,
                                                    Function<String, HirInstructionFacts.CanonicalNameStatus> occupancy,
                                                    boolean provesAbstractContracts) {
        return new HirInstructionFacts() {
            @Override
            public @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String canonicalName) {
                return occupancy.apply(canonicalName);
            }

            @Override
            public @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(
                    @NotNull String canonicalOwner
            ) {
                return provesAbstractContracts ? registryFacts.findAbstractInstanceContracts(canonicalOwner) : null;
            }

            @Override
            public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
                return registryFacts.isAmbiguousTypeName(canonicalName);
            }

            @Override
            public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
                return registryFacts.findObjectSuperclass(canonicalName);
            }

            @Override
            public @Nullable ObjectClass findObjectClass(@NotNull String canonicalName) {
                return registryFacts.findObjectClass(canonicalName);
            }

            @Override
            public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
                return registryFacts.resolveUnaryOperatorReturnType(op, operand);
            }

            @Override
            public @Nullable GdType resolveBinaryOperatorReturnType(
                    @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right
            ) {
                return registryFacts.resolveBinaryOperatorReturnType(op, left, right);
            }
        };
    }

    /// @param builder the public builder for the class chain
    /// @param facts   the external facts against which the chain is published
    record RunChain(HirModuleBuilder builder, HirInstructionFacts facts) {
    }
}
