package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedNumericArrayType;
import gd.script.gdcc.type.GdPackedStringArrayType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdccForRangeIterType;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.*;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_8;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_16;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_32;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_64;
import static org.junit.jupiter.api.Assertions.*;

interface HirModuleDeclarationCases {
    @Test
    default void publishesAnEmptyModuleAndKeepsAnEmptyClassSeparateFromItsName() throws IOException {
        var facts = externalFacts();
        var freeName = "Logical module\0\\";
        var empty = new HirModuleBuilder(freeName).finish(facts);
        assertEquals(freeName, empty.name());
        assertTrue(empty.classes().isEmpty());
        assertNull(empty.findClass(freeName));
        assertThrows(InvalidHirModuleException.class,
                () -> new HirModuleBuilder(" \t").finish(facts));

        var bare = withSimpleBodies("Logical module", hirClass("Empty", "Node", false)).finish(facts);
        assertEquals(List.of("Empty"), bare.classes().stream().map(HirClass::name).toList());
        var owner = requireClass(bare, "Empty");
        assertSame(bare.classes().getFirst(), owner);
        assertEquals("Node", owner.superName());
        assertTrue(owner.annotations().isEmpty());
        assertTrue(owner.signals().isEmpty());
        assertTrue(owner.properties().isEmpty());
        assertTrue(owner.functions().isEmpty());
        assertNull(owner.sourceFile());
        assertNull(owner.sourceClassName());
        assertNull(bare.findClass("empty"));
        assertNull(bare.findClass(" Empty"));
    }

    @Test
    default void publishesForwardDeclarationsInInsertionOrderWithoutLosingMetadata() throws IOException {
        var registry = externalRegistry();
        registry.freeze();
        var external = HirInstructionFacts.fromClassRegistry(registry);
        var later = new GdObjectType("Later");
        var signalAnnotations = new ArrayList<>(List.of(new HirAnnotation("signal&hint", "A\0\\B")));
        var signalParameters = new ArrayList<>(List.of(new HirSignalParameter("payload", later),
                new HirSignalParameter("status", INT)));
        var signals = new ArrayList<>(List.of(new HirSignal("changed\uD801\uDC00", signalAnnotations, signalParameters),
                new HirSignal("ready", List.of(), List.of())));
        var property = new HirProperty("ready", later, true, List.of(new HirAnnotation("property<hint", "")),
                null, null, null);
        var properties = new ArrayList<>(List.of(property, property("count", INT, false, null, null, null)));
        var declarations = new ArrayList<>(List.of(
                new HirFunctionDecl("ready", true, false, true, false, List.of(new HirAnnotation("function&hint", "v")),
                        List.of(parameter("payload", later), parameter("count", INT)), VOID, null),
                function("second", true, false, false, true, VOID)));
        var annotations = new ArrayList<>(List.of(new HirAnnotation("class<hint", ""), new HirAnnotation("class&hint", "\n")));
        var first = new HirClass("First", "Node", false, true, "logical dir/First\\name\0.gd", "", annotations,
                signals, properties, declarations);
        var sub = hirClass("SubLater", "Later", false, function("ready", true, false, false, false, VOID));
        var last = hirClass("Later", "Node", false);
        var builder = withSimpleBodies("Ordered module", first, sub, last);

        annotations.clear();
        signals.clear();
        signalAnnotations.clear();
        signalParameters.clear();
        properties.clear();
        declarations.clear();
        var module = builder.finish(external);
        assertEquals(List.of("First", "SubLater", "Later"), module.classes().stream().map(HirClass::name).toList());
        assertEquals("Later", requireClass(module, "SubLater").superName());
        var saved = requireClass(module, "First");
        assertTrue(saved.isTool());
        assertFalse(saved.isAbstract());
        assertEquals("logical dir/First\\name\0.gd", saved.sourceFile());
        assertEquals("", saved.sourceClassName());
        assertEquals(List.of(new HirAnnotation("class<hint", ""), new HirAnnotation("class&hint", "\n")), saved.annotations());
        assertEquals(List.of("changed\uD801\uDC00", "ready"), saved.signals().stream().map(HirSignal::name).toList());
        var signal = saved.signals().getFirst();
        assertEquals(List.of(new HirAnnotation("signal&hint", "A\0\\B")), signal.annotations());
        assertEquals(List.of(new HirSignalParameter("payload", later), new HirSignalParameter("status", INT)),
                signal.parameters());
        assertEquals(List.of("ready", "count"), saved.properties().stream().map(HirProperty::name).toList());
        assertEquals(property, saved.properties().getFirst());
        assertEquals(List.of("ready", "second"), saved.functions().stream().map(HirFunctionDecl::name).toList());
        var function = saved.functions().getFirst();
        assertTrue(function.isStatic());
        assertTrue(function.isVararg());
        assertFalse(function.isAbstract());
        assertFalse(function.isHidden());
        assertEquals(List.of(new HirAnnotation("function&hint", "v")), function.annotations());
        assertEquals(List.of(parameter("payload", later), parameter("count", INT)), function.parameters());
        assertTrue(saved.functions().getLast().isHidden());
        var body = function.body();
        assertNotNull(body);
        assertTrue(body.isFrozen());
        assertEquals(1, body.blocks().size());
        var entry = body.blocks().getFirst();
        assertSame(body.entryBlockId(), entry.id());
        assertEquals(List.of(later, INT), entry.parameters().stream().map(HirDef::type).toList());
        assertEquals(List.of(), entry.instructions());
        assertEquals(new ReturnInsn<>(null), entry.terminator());
        var otherBody = requireFunction(requireClass(module, "SubLater"), "ready").body();
        assertNotNull(otherBody);
        assertTrue(otherBody.isFrozen());
        assertNotSame(body.entryBlockId(), otherBody.entryBlockId());
        assertThrows(UnsupportedOperationException.class, () -> module.classes().clear());
        assertThrows(UnsupportedOperationException.class, () -> saved.signals().clear());
        assertThrows(UnsupportedOperationException.class, () -> signal.parameters().clear());
        assertThrows(UnsupportedOperationException.class, () -> saved.annotations().clear());
        assertThrows(UnsupportedOperationException.class, () -> function.parameters().clear());
        assertNull(external.findObjectClass("First"));
        assertNull(external.findObjectClass("SubLater"));
        assertNull(external.findObjectClass("Later"));
    }

    @Test
    default void rejectsDuplicatesInEachDeclarationScope() throws IOException {
        var facts = externalFacts();
        var owner = new HirClass("Declarations", "Node", true, false, null, null, List.of(), List.of(),
                List.of(), List.of());
        rejectModule(withSimpleBodies("Duplicate class", owner, owner), facts, "Declarations");
        var signal = new HirSignal("changed", List.of(), List.of());
        var property = property("item", INT, false, null, null, null);
        var method = function("read", false, true, false, false, VOID, receiver(owner.name()));
        var overload = function("read", false, true, false, false, VOID, receiver(owner.name()), parameter("n", INT));
        for (var duplicate : List.of(
                withMembers(owner, List.of(), List.of(signal, signal), List.of(), List.of()),
                withMembers(owner, List.of(), List.of(), List.of(property, property), List.of()),
                withMembers(owner, List.of(), List.of(), List.of(), List.of(method, overload)),
                withMembers(owner, List.of(), List.of(new HirSignal("changed", List.of(),
                                List.of(new HirSignalParameter("item", INT), new HirSignalParameter("item", INT)))),
                        List.of(), List.of()),
                withMembers(owner, List.of(), List.of(), List.of(), List.of(function("read", false, true, false,
                        false, VOID, receiver(owner.name()), parameter("item", INT), parameter("item", INT)))))) {
            rejectModule(withSimpleBodies("Scoped declaration", duplicate), facts, owner.name(), "duplicate");
        }

        var repeated = List.of(new HirAnnotation("tag", "one"), new HirAnnotation("tag", "two"));
        for (var duplicate : List.of(
                withMembers(owner, repeated, List.of(), List.of(), List.of()),
                withMembers(owner, List.of(), List.of(new HirSignal("changed", repeated, List.of())), List.of(), List.of()),
                withMembers(owner, List.of(), List.of(),
                        List.of(new HirProperty("item", INT, false, repeated, null, null, null)), List.of()),
                withMembers(owner, List.of(), List.of(), List.of(), List.of(
                        new HirFunctionDecl("read", false, true, false, false, repeated, method.parameters(), VOID, null))))) {
            rejectModule(withSimpleBodies("Scoped declaration", duplicate), facts, owner.name(), "tag", "duplicate");
        }
    }

    @Test
    default void rejectsBadSymbolsBeforeAnXmlWriterIsInvolved() throws IOException {
        var facts = externalFacts();
        for (var bad : List.of("", "has space", "a\tb", "a\rb", "a\nb", "a\u0085b", "a\u00A0b", "a\0b", "a\1b",
                "a\uD800b", "a\uDC00b", "a\uFFFEb", "a\uFFFFb")) {
            var owner = hirClass("SymbolOwner", "Node", true);
            rejectModule(withSimpleBodies("Declaration spelling", withMembers(owner, List.of(new HirAnnotation(bad, "value")),
                    List.of(), List.of(), List.of())), facts, owner.name(), "annotation", "symbol");
            rejectModule(withSimpleBodies("Declaration spelling",
                    hirClass("SymbolOwner", "Node", true, function("inspect", false, true, false, false, VOID,
                            receiver("SymbolOwner"), parameter(bad, INT)))), facts, owner.name(), "inspect", "symbol");
        }
        var owner = hirClass("SymbolOwner", "Node", true);
        for (var bad : List.of(
                hirClass(" BadClass", "Node", true),
                hirClass(owner.name(), "Node ", true),
                withMembers(owner, List.of(), List.of(new HirSignal("bad signal", List.of(), List.of())),
                        List.of(), List.of()),
                withMembers(owner, List.of(), List.of(),
                        List.of(property("bad property", INT, true, null, null, null)), List.of()),
                hirClass(owner.name(), "Node", true,
                        function("bad method", false, true, false, false, VOID, receiver(owner.name()))),
                withMembers(owner, List.of(), List.of(),
                        List.of(property("item", new GdArrayType(new GdObjectType("Node ")), false, null, null, null)),
                        List.of()),
                withMembers(owner, List.of(), List.of(),
                        List.of(property("item", INT, true, "bad\tHelper", null, null)), List.of()))) {
            rejectModule(withSimpleBodies("Bad symbol", bad), facts);
        }
    }

    @Test
    default void keepsAnEmptyAnnotationValueButRejectsAMissingValueAtItsDeclaration() throws IOException {
        var facts = externalFacts();
        var owner = hirClass("AnnotationOwner", "Node", false);
        var empty = new HirAnnotation("ui&hint", "");
        var valid = withMembers(owner, List.of(), List.of(new HirSignal("changed", List.of(empty), List.of())),
                List.of(), List.of());
        var module = withSimpleBodies("Signal metadata", valid).finish(facts);
        assertEquals(List.of(empty), requireClass(module, owner.name()).signals().getFirst().annotations());

        // Intentionally omit the value to test the module verifier, not the annotation carrier.
        //noinspection DataFlowIssue
        var missing = new HirAnnotation(empty.key(), null);
        var invalid = withMembers(owner, List.of(), List.of(new HirSignal("changed", List.of(missing), List.of())),
                List.of(), List.of());
        rejectModule(withSimpleBodies("Signal metadata", invalid), facts, owner.name(), "changed", "annotation value",
                empty.key());
    }

    @Test
    default void validatesDeclarationTypeGraphsEvenWithoutConcreteBodies() throws IOException {
        var facts = externalFacts();
        var accepted = new ArrayList<GdType>();
        for (var dimension : List.of(2, 3, 4)) {
            accepted.add(new GdFloatVectorType(dimension));
            accepted.add(new GdIntVectorType(dimension));
            accepted.add(new GdPackedVectorArrayType(new GdFloatVectorType(dimension)));
        }
        for (var size : List.of(SIZE_8, SIZE_32, SIZE_64)) {
            accepted.add(new GdPackedNumericArrayType(size, new GdIntType()));
        }
        for (var size : List.of(SIZE_32, SIZE_64)) {
            accepted.add(new GdPackedNumericArrayType(size, new GdFloatType()));
        }
        accepted.add(new GdPackedVectorArrayType(new GdColorType()));
        accepted.add(new GdPackedStringArrayType());
        var shared = new GdArrayType(new GdObjectType("Node"));
        var signal = new GdSignalType(List.of(shared, shared));
        var unknownArguments = new GdCallableType();
        var knownEmpty = new GdCallableType();
        knownEmpty.arguments = List.of();
        knownEmpty.nativeCallable = true;
        var nested = new GdSignalType(List.of(
                new GdDictionaryType(new GdStringNameType(), signal), unknownArguments, knownEmpty));
        accepted.add(nested);
        var parameters = new ArrayList<HirParameter>();
        parameters.add(receiver("Typed"));
        for (var i = 0; i < accepted.size(); i++) {
            parameters.add(parameter("item" + i, accepted.get(i)));
        }
        var declaration = new HirFunctionDecl("accepts", false, true, false, false, List.of(), parameters, nested, null);
        var typeOwner = hirClass("Typed", "Node", true, declaration);
        var saved = requireFunction(requireClass(withSimpleBodies("Type graph", typeOwner).finish(facts), "Typed"), "accepts");
        var savedParameters = saved.parameters();
        assertEquals(parameters, savedParameters);
        var result = assertInstanceOf(GdSignalType.class, saved.returnType());
        var dictionary = assertInstanceOf(GdDictionaryType.class, result.parameterTypes().getFirst());
        assertInstanceOf(GdStringNameType.class, dictionary.getKeyType());
        var payload = assertInstanceOf(GdSignalType.class, dictionary.getValueType());
        var nodeArray = new GdArrayType(new GdObjectType("Node"));
        assertEquals(List.of(nodeArray, nodeArray), payload.parameterTypes());
        var unknown = assertInstanceOf(GdCallableType.class, result.parameterTypes().get(1));
        var zero = assertInstanceOf(GdCallableType.class, result.parameterTypes().getLast());
        assertNull(unknown.arguments);
        assertEquals(List.of(), zero.arguments);
        assertTrue(zero.nativeCallable);
        assertNull(saved.body());

        for (var bad : List.of(new GdFloatVectorType(5), new GdIntVectorType(5),
                new GdPackedNumericArrayType(SIZE_16, new GdIntType()),
                new GdPackedNumericArrayType(SIZE_8, new GdFloatType()),
                new GdPackedVectorArrayType(new GdIntVectorType(3)))) {
            rejectModule(withSimpleBodies("Invalid signature", hirClass("Typed", "Node", true,
                            function("accepts", false, true, false, false, VOID, receiver("Typed"), parameter("item", bad)))),
                    facts, "Typed", "accepts");
        }
        var cycle = new GdCallableType();
        cycle.returnType = new GdArrayType(cycle);
        var noMembers = hirClass("Typed", "Node", true);
        for (var invalid : List.of(
                withMembers(noMembers, List.of(), List.of(), List.of(property("item",
                        new GdArrayType(GdccForRangeIterType.FOR_RANGE_ITER), false, null, null, null)), List.of()),
                withMembers(noMembers, List.of(), List.of(new HirSignal("changed", List.of(),
                        List.of(new HirSignalParameter("item", new GdSignalType(List.of(VOID)))))), List.of(), List.of()),
                hirClass("Typed", "Node", true, function("accepts", false, true, false, false,
                        new GdDictionaryType(new GdStringNameType(), new GdObjectType("MissingModuleType")), receiver("Typed"))),
                hirClass("Typed", "Node", true, function("accepts", false, true, false, false, VOID,
                        receiver("Typed"), parameter("item", cycle))))) {
            rejectModule(withSimpleBodies("Invalid declaration type", invalid), facts, "Typed");
        }
    }

    private static HirClass withMembers(HirClass owner, List<HirAnnotation> annotations, List<HirSignal> signals,
                                        List<HirProperty> properties, List<HirFunctionDecl> functions) {
        return new HirClass(owner.name(), owner.superName(), owner.isAbstract(), owner.isTool(), null, null,
                annotations, signals, properties, functions);
    }
}
