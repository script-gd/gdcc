package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AttributeOperand;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructContainerLiteralInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.insn.VarargOperand;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_ENGINE;
import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_GDCC;
import static gd.script.gdcc.insn.StandaloneCallableKind.UTILITY;
import static gd.script.gdcc.type.GdBasisType.BASIS;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdObjectType.OBJECT;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_FLOAT64_ARRAY;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT32_ARRAY;
import static gd.script.gdcc.type.GdProjectionType.PROJECTION;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdTransform2DType.TRANSFORM2D;
import static gd.script.gdcc.type.GdTransform3DType.TRANSFORM3D;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Freezes construction and binding instructions using the shipped extension API.
interface HirConstructionAdmissionCases {
    GdObjectType CONSTRUCT_NODE = new GdObjectType("Node");
    GdArrayType RAW_ARRAY = new GdArrayType(VARIANT);
    GdArrayType INT_ARRAY = new GdArrayType(INT);
    GdDictionaryType RAW_DICTIONARY = new GdDictionaryType(VARIANT, VARIANT);
    GdDictionaryType STRING_INT_DICTIONARY = new GdDictionaryType(STRING, INT);

    @Test
    default void admitsExactBuiltinConstructorParametersFromExtensionMetadata() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, builtin(VECTOR3, FLOAT, FLOAT, FLOAT));
        assertConstructed(facts, builtin(NIL, VARIANT));
        assertConstructionRejected(facts, builtin(VECTOR3, FLOAT, FLOAT, INT), "no exact builtin constructor signature");
        assertConstructionRejected(facts, builtin(INT, VARIANT), "no exact builtin constructor signature");
        assertConstructionRejected(facts, builtin(CONSTRUCT_NODE), "expected a builtin result type");
    }

    @ParameterizedTest(name = "{0} with {1} float parameters")
    @MethodSource("gd.script.gdcc.hir.HirConstructionAdmissionCases#flatFloatConstructors")
    default void admitsOnlyTheExactFlatFloatShimShape(GdType result, int arity) throws IOException {
        var facts = constructionFacts();
        var floats = Collections.<GdType>nCopies(arity, FLOAT);
        assertConstructed(facts, fixture(result, floats).builtin());
        assertConstructionRejected(facts, fixture(result, floats.subList(0, arity - 1)).builtin(),
                "no exact builtin constructor signature");
        var lastInt = new ArrayList<>(floats);
        lastInt.set(arity - 1, INT);
        assertConstructionRejected(facts, fixture(result, lastInt).builtin(), "no exact builtin constructor signature");
    }

    static Stream<Arguments> flatFloatConstructors() {
        return Stream.of(Arguments.of(TRANSFORM2D, 6), Arguments.of(TRANSFORM3D, 12),
                Arguments.of(BASIS, 9), Arguments.of(PROJECTION, 16));
    }

    @Test
    default void admitsRawMetadataConstructorsWithoutInferringTypedResults() throws IOException {
        var facts = constructionFacts();
        var arrayParameters = List.of(RAW_ARRAY, INT, STRING_NAME, VARIANT);
        var dictionaryParameters = List.of(RAW_DICTIONARY, INT, STRING_NAME, VARIANT, INT, STRING_NAME, VARIANT);
        assertConstructed(facts, fixture(RAW_ARRAY, arrayParameters).builtin());
        assertConstructed(facts, fixture(RAW_DICTIONARY, dictionaryParameters).builtin());
        assertConstructionRejected(facts, fixture(INT_ARRAY, arrayParameters).builtin(), "typed Array constructor");
        assertConstructionRejected(facts, fixture(STRING_INT_DICTIONARY, dictionaryParameters).builtin(),
                "typed Dictionary constructor");
        assertConstructionRejected(facts, builtin(RAW_ARRAY, RAW_ARRAY, STRING_NAME, INT, VARIANT));
        assertConstructionRejected(facts, builtin(RAW_DICTIONARY,
                RAW_DICTIONARY, INT, STRING_NAME, VARIANT, INT, STRING_NAME, NIL));
    }

    @Test
    default void admitsOnlyEmptyAndSameFamilyTypedContainerConstructors() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, builtin(INT_ARRAY));
        assertConstructed(facts, builtin(INT_ARRAY, RAW_ARRAY));
        assertConstructed(facts, builtin(STRING_INT_DICTIONARY));
        assertConstructed(facts, builtin(STRING_INT_DICTIONARY, RAW_DICTIONARY));
        assertConstructed(facts, builtin(new GdArrayType(RAW_ARRAY)));
        assertConstructionRejected(facts, builtin(INT_ARRAY, RAW_DICTIONARY));
        assertConstructionRejected(facts, builtin(STRING_INT_DICTIONARY, VARIANT));
        var unknownObjects = new GdArrayType(new GdObjectType("MissingHirConstructionClass"));
        assertConstructionRejected(facts, builtin(unknownObjects), "is not supported by the typed-container ABI");
        assertConstructionRejected(facts, builtin(new GdDictionaryType(STRING, NIL)),
                "typed-container constructor cannot distinguish a Nil leaf from Variant");
        assertNestedTypeRejected(facts, builtin(new GdArrayType(INT_ARRAY)),
                "block 'entry'", "instruction 1 result array element");
    }

    @Test
    default void admitsEmptyPackedCopyAndArrayToPackedConstructors() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, builtin(PACKED_INT32_ARRAY));
        assertConstructed(facts, builtin(PACKED_INT32_ARRAY, PACKED_INT32_ARRAY));
        assertConstructed(facts, builtin(PACKED_INT32_ARRAY, RAW_ARRAY));
        assertConstructed(facts, builtin(RAW_ARRAY, PACKED_INT32_ARRAY));
        assertConstructionRejected(facts, builtin(PACKED_INT32_ARRAY, PACKED_FLOAT64_ARRAY));
        assertConstructionRejected(facts, builtin(PACKED_INT32_ARRAY, RAW_ARRAY, RAW_ARRAY));
    }

    @Test
    default void admitsGenericObjectAndNameConstructorsWithoutSpecializedBindingChecks() throws IOException {
        var facts = constructionFacts();
        var callable = new GdCallableType();
        callable.arguments = List.of(FLOAT);
        callable.returnType = FLOAT;
        var signal = new GdSignalType(List.of(CONSTRUCT_NODE));
        for (var result : List.of(callable, signal)) {
            assertConstructed(facts, builtin(result, OBJECT, STRING_NAME));
            assertConstructionRejected(facts, builtin(result, OBJECT, STRING), "no exact builtin constructor signature");
            assertConstructionRejected(facts, builtin(result, CONSTRUCT_NODE, STRING_NAME),
                    "no exact builtin constructor signature");
        }
    }

    @Test
    default void admitsSignalCopiesOnlyWithAnIdenticalSignature() throws IOException {
        var facts = constructionFacts();
        var source = new GdSignalType(List.of(CONSTRUCT_NODE, STRING));
        assertConstructed(facts, builtin(new GdSignalType(List.of(CONSTRUCT_NODE, STRING)), source));
        assertConstructed(facts, builtin(new GdSignalType(), new GdSignalType()));
        assertConstructionRejected(facts, builtin(new GdSignalType(List.of(STRING, CONSTRUCT_NODE)), source),
                "copy result");
        assertConstructionRejected(facts, builtin(new GdSignalType(), source), "copy result");
    }

    @Test
    default void admitsCallableCopiesOnlyWithAnIdenticalSignature() throws IOException {
        var facts = constructionFacts();
        var source = callable(FLOAT, STRING, INT);
        var nativeSource = callable(FLOAT, STRING, INT);
        nativeSource.nativeCallable = true;
        var nativeCopy = callable(FLOAT, STRING, INT);
        nativeCopy.nativeCallable = true;
        var unknownParameters = new GdCallableType();
        unknownParameters.returnType = FLOAT;
        var noParameters = callable(FLOAT);

        assertConstructed(facts, builtin(callable(FLOAT, STRING, INT), source));
        assertConstructed(facts, builtin(nativeCopy, nativeSource));
        assertConstructed(facts, builtin(new GdCallableType(), new GdCallableType()));
        assertConstructed(facts, builtin(callable(FLOAT), noParameters));
        assertConstructionRejected(facts, builtin(callable(INT, STRING, INT), source), "copy result");
        assertConstructionRejected(facts, builtin(callable(FLOAT, INT, STRING), source), "copy result");
        assertConstructionRejected(facts, builtin(nativeCopy, source), "copy result");
        assertConstructionRejected(facts, builtin(noParameters, unknownParameters), "copy result");
        assertConstructionRejected(facts, builtin(unknownParameters, noParameters), "copy result");
    }

    @Test
    default void admitsOnlyTheExactElementHintForEmptyArrays() throws IOException {
        var facts = constructionFacts();
        var nodes = new GdArrayType(CONSTRUCT_NODE);
        assertConstructed(facts, emptyArray(RAW_ARRAY, null));
        assertConstructed(facts, emptyArray(INT_ARRAY, "int"));
        assertConstructed(facts, emptyArray(nodes, "Node"));
        assertConstructed(facts, emptyArray(PACKED_INT32_ARRAY, null));
        assertConstructionRejected(facts, emptyArray(INT_ARRAY, null));
        assertConstructionRejected(facts, emptyArray(INT_ARRAY, "float"));
        assertConstructionRejected(facts, emptyArray(nodes, "Array[Node]"));
        assertConstructionRejected(facts, emptyArray(nodes, "MissingHirConstructionClass"));
        assertConstructionRejected(facts, emptyArray(PACKED_INT32_ARRAY, ""));
        assertConstructionRejected(facts, emptyArray(RAW_DICTIONARY, null));
    }

    @Test
    default void validatesEmptyDictionaryHintsIndependently() throws IOException {
        var facts = constructionFacts();
        var stringNameKeys = new GdDictionaryType(STRING_NAME, VARIANT);
        var stringNameValues = new GdDictionaryType(VARIANT, STRING_NAME);
        assertConstructed(facts, emptyDictionary(RAW_DICTIONARY, null, null));
        assertConstructed(facts, emptyDictionary(stringNameKeys, "StringName", null));
        assertConstructed(facts, emptyDictionary(stringNameValues, null, "StringName"));
        assertConstructed(facts, emptyDictionary(STRING_INT_DICTIONARY, "String", "int"));
        assertConstructionRejected(facts, emptyDictionary(STRING_INT_DICTIONARY, "String", null),
                "value type hint: expected Variant, got int");
        assertConstructionRejected(facts, emptyDictionary(STRING_INT_DICTIONARY, null, "int"),
                "key type hint: expected Variant, got String");
        assertConstructionRejected(facts, emptyDictionary(STRING_INT_DICTIONARY, "int", "String"));
        assertConstructionRejected(facts, emptyDictionary(PACKED_INT32_ARRAY, null, null));
    }

    @Test
    default void admitsOrderedContainerLiteralsWithAlreadyMaterializedValues() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, literal(INT_ARRAY, INT, INT));
        assertConstructed(facts, literal(STRING_INT_DICTIONARY, STRING, INT, STRING, INT));
        assertConstructed(facts, literal(STRING_INT_DICTIONARY));
        assertConstructed(facts, literal(RAW_ARRAY, NIL, VARIANT, CONSTRUCT_NODE));
        assertConstructed(facts, literal(RAW_ARRAY, new GdArrayType(RAW_ARRAY)));
        assertConstructed(facts, literal(RAW_DICTIONARY, STRING_NAME, INT));
        assertConstructionRejected(facts, literal(STRING_INT_DICTIONARY, STRING, INT, STRING), "even number");
        assertConstructionRejected(facts, literal(STRING_INT_DICTIONARY, STRING, STRING, INT, INT),
                "value 1: expected int, got String");
        assertConstructionRejected(facts, literal(INT_ARRAY, FLOAT), "element 1: expected int, got float");
        assertConstructionRejected(facts, literal(PACKED_INT32_ARRAY, INT), "expected an Array or Dictionary literal");
        var unknownObjects = new GdArrayType(new GdObjectType("MissingHirConstructionClass"));
        assertConstructionRejected(facts, literal(RAW_ARRAY, unknownObjects),
                "element 1: cannot pack", "MissingHirConstructionClass", "as Variant");
        assertNestedTypeRejected(facts, literal(RAW_ARRAY, new GdArrayType(INT_ARRAY)),
                "signature parameter 1 array element");
    }

    @Test
    default void admitsOnlyTheDeclaredConstructibleCanonicalObjectClass() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, newObject(CONSTRUCT_NODE, "Node"));
        assertConstructionRejected(facts, newObject(OBJECT, "Node"));
        assertConstructionRejected(facts, newObject(new GdObjectType("Input"), "Input"));
        assertConstructionRejected(facts, newObject(CONSTRUCT_NODE, " Node "));
        var unknown = new GdObjectType("MissingHirConstructionClass");
        assertConstructionRejected(facts, newObject(unknown, unknown.className()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"append", "insert", "replace"})
    default void isolatesBuiltinArgumentsAtEachInstallationBoundary(String operation) throws IOException {
        var fixture = fixture(RAW_ARRAY, List.of(RAW_ARRAY, INT, STRING_NAME, VARIANT));
        var function = fixture.builder().takeEditableFunction();
        var callerArguments = new ArrayList<Operand<Hir>>(fixture.inputs());
        var instruction = new ConstructBuiltinInsn<>(fixture.result(), callerArguments);
        switch (operation) {
            case "append" -> function.appendInstruction(fixture.entry(), instruction);
            case "insert" -> function.insertInstruction(fixture.entry(), 0, instruction);
            case "replace" -> {
                function.appendInstruction(fixture.entry(), new NopInsn<>());
                function.replaceInstruction(fixture.entry(), 0, instruction);
            }
            default -> throw new AssertionError(operation);
        }
        callerArguments.clear();
        callerArguments.add(fixture.inputs().getLast());

        var frozen = function.freeze(constructionFacts());
        assertSame(function, frozen);
        var installed = assertInstanceOf(ConstructBuiltinInsn.class,
                frozen.blocks().getFirst().instructions().getFirst());
        assertSame(fixture.result(), installed.result());
        assertEquals(fixture.inputs().size(), installed.args().size());
        for (var index = 0; index < fixture.inputs().size(); index++) {
            assertSame(fixture.inputs().get(index), installed.args().get(index));
        }
    }

    @Test
    default void rejectsNonSsaAndRecursiveVarargBuiltinOperandsAtFreeze() throws IOException {
        var facts = constructionFacts();
        var attribute = fixture(FLOAT, List.of());
        assertConstructionRejected(facts, new ConstructionCase(attribute,
                new ConstructBuiltinInsn<>(attribute.result(), List.of(new AttributeOperand.FloatValue<>(1.0)))));
        var recursiveValues = new ArrayList<Operand<Hir>>();
        var recursive = new VarargOperand<>(recursiveValues);
        recursiveValues.add(recursive);
        var nested = fixture(FLOAT, List.of());
        assertConstructionRejected(facts, new ConstructionCase(nested,
                new ConstructBuiltinInsn<>(nested.result(), List.of(recursive))));
    }

    @Test
    default void rejectsKnownButAbstractOrIncompleteGdccObjectConstruction() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var constructible = new LirClassDef("ConstructibleHirClass", "Node");
        var abstractClass = new LirClassDef("AbstractHirClass", "Node");
        abstractClass.setAbstract(true);
        var missingParent = new LirClassDef("IncompleteHirClass", "MissingHirConstructionClass");
        registry.addGdccClass(constructible);
        registry.addGdccClass(abstractClass);
        registry.addGdccClass(missingParent);
        var facts = HirInstructionFacts.fromClassRegistry(registry);

        assertConstructed(facts, newObject(new GdObjectType(constructible.getName()), constructible.getName()));
        assertConstructionRejected(facts, newObject(new GdObjectType(abstractClass.getName()), abstractClass.getName()));
        assertConstructionRejected(facts, newObject(new GdObjectType(missingParent.getName()), missingParent.getName()));
    }

    @Test
    default void bindsAnInheritedSignalOnlyWithItsActualSignature() throws IOException {
        var facts = constructionFacts();
        var signature = new GdSignalType(List.of(CONSTRUCT_NODE));
        var correct = childEnteredSignal(signature);
        assertConstructed(facts, correct, List.of(guardFor(correct)));
        var ready = signal(new GdSignalType(), "ready");
        assertConstructed(facts, ready, List.of(guardFor(ready)));
        for (var forged : List.of(new GdSignalType(), new GdSignalType(List.of(STRING)))) {
            var wrong = childEnteredSignal(forged);
            assertGuardedConstructionRejected(facts, wrong);
        }
        var missing = signal(signature, "missing_hir_test_signal");
        assertGuardedConstructionRejected(facts, missing);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong value", "predecessor", "intervening call"})
    default void requiresAnImmediatelyPrecedingGuardForTheSameSignalReceiver(String guardPosition) throws IOException {
        var facts = constructionFacts();
        var test = childEnteredSignal(new GdSignalType(List.of(CONSTRUCT_NODE)));
        var fixture = test.fixture();
        var function = fixture.builder().takeEditableFunction();
        var target = fixture.entry();
        var targetName = "entry";
        var position = 1;
        switch (guardPosition) {
            case "missing" -> { }
            case "wrong value" -> {
                function.appendInstruction(target, new AssertObjectLiveInsn<>(fixture.inputs().get(1)));
                position = 2;
            }
            case "predecessor" -> {
                targetName = "bind";
                target = function.allocateBlock(targetName);
                function.addBlock(target, List.of());
                function.appendInstruction(fixture.entry(), guardFor(test));
                function.setTerminator(fixture.entry(), new GotoInsn<>(new HirEdge(target, List.of())));
                function.setTerminator(target, new ReturnInsn<>(null));
            }
            case "intervening call" -> {
                function.appendInstruction(target, guardFor(test));
                function.appendInstruction(target, new CallGlobalInsn<>(null, "print", List.of(fixture.inputs().getLast())));
                position = 3;
            }
            default -> throw new AssertionError(guardPosition);
        }
        function.appendInstruction(target, test.instruction());
        assertConstructionFailure(facts, function, test.instruction(), targetName, position, "assert_object_live");
    }

    @Test
    default void bindsObjectAndBuiltinInstanceMethodsWithoutCallingThem() throws IOException {
        var facts = constructionFacts();
        for (var result : List.of(new GdCallableType(), callable(VOID, STRING_NAME))) {
            var test = instanceCallable(CONSTRUCT_NODE, "set_name", result);
            assertConstructed(facts, test, List.of(guardFor(test)));
        }
        assertConstructed(facts, instanceCallable(VECTOR3, "rotated", callable(VECTOR3, VECTOR3, FLOAT)));
        assertConstructed(facts, instanceCallable(STRING, "substr", callable(STRING, INT, INT)));
        assertConstructionRejected(facts, instanceCallable(STRING, "substr", callable(STRING, INT)));
        assertConstructionRejected(facts, instanceCallable(CONSTRUCT_NODE, "set_name", new GdCallableType()),
                "assert_object_live");
        assertGuardedConstructionRejected(facts, instanceCallable(CONSTRUCT_NODE, "set_name", callable(VOID)));
        assertGuardedConstructionRejected(facts,
                instanceCallable(new GdObjectType("FileAccess"), "open", new GdCallableType()));
        assertConstructionRejected(facts, instanceCallable(VARIANT, "set_name", new GdCallableType()));
    }

    @Test
    default void bindsRealUtilitiesWithPlainOrProvenFixedCallableTypes() throws IOException {
        var facts = constructionFacts();
        assertConstructed(facts, standalone(UTILITY, "", "absf", new GdCallableType()));
        assertConstructed(facts, standalone(UTILITY, "", "absf", callable(FLOAT, FLOAT)));
        var nativeCallable = callable(FLOAT, FLOAT);
        nativeCallable.nativeCallable = true;
        for (var forged : List.of(callable(FLOAT, INT), callable(INT, FLOAT), nativeCallable)) {
            assertConstructionRejected(facts, standalone(UTILITY, "", "absf", forged));
        }
        assertConstructed(facts, standalone(UTILITY, "", "print", new GdCallableType()));
        assertConstructionRejected(facts, standalone(UTILITY, "", "print", callable(VOID, VARIANT)));
        assertConstructionRejected(facts, standalone(UTILITY, "", "is_instance_of", new GdCallableType()));
    }

    @Test
    default void bindsStaticCallablesOnlyUnderTheMatchingDeclarationKind() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var owner = new LirClassDef("HirStaticOwner", "RefCounted");
        var method = new LirFunctionDef("ping");
        method.setStatic(true);
        method.setReturnType(INT);
        owner.addFunction(method);
        registry.addGdccClass(owner);
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var fileAccess = new GdObjectType("FileAccess");
        assertConstructed(facts,
                standalone(STATIC_ENGINE, fileAccess.className(), "open", callable(fileAccess, STRING, INT)));
        assertConstructed(facts, standalone(STATIC_GDCC, owner.getName(), "ping", callable(INT)));
        assertConstructionRejected(facts, standalone(STATIC_ENGINE, owner.getName(), "ping", new GdCallableType()));
        assertConstructionRejected(facts,
                standalone(STATIC_GDCC, fileAccess.className(), "open", new GdCallableType()));
        assertConstructionRejected(facts,
                standalone(STATIC_ENGINE, "Node", "set_name", new GdCallableType()));
    }

    private static HirInstructionFacts constructionFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static ConstructionCase builtin(GdType result, GdType... inputs) {
        return fixture(result, List.of(inputs)).builtin();
    }

    private static ConstructionCase literal(GdType result, GdType... inputs) {
        var fixture = fixture(result, List.of(inputs));
        return new ConstructionCase(fixture,
                new ConstructContainerLiteralInsn<>(fixture.result(), List.copyOf(fixture.inputs())));
    }

    private static ConstructionCase emptyArray(GdType result, @Nullable String hint) {
        var fixture = fixture(result, List.of());
        return new ConstructionCase(fixture, new ConstructArrayInsn<>(fixture.result(), hint));
    }

    private static ConstructionCase emptyDictionary(GdType result, @Nullable String keyHint, @Nullable String valueHint) {
        var fixture = fixture(result, List.of());
        return new ConstructionCase(fixture, new ConstructDictionaryInsn<>(fixture.result(), keyHint, valueHint));
    }

    private static ConstructionCase newObject(GdType result, String className) {
        var fixture = fixture(result, List.of());
        return new ConstructionCase(fixture, new ConstructObjectInsn<>(fixture.result(), className));
    }

    private static ConstructionCase childEnteredSignal(GdSignalType result) {
        return signal(result, "child_entered_tree");
    }

    private static ConstructionCase signal(GdSignalType result, String name) {
        var node2d = new GdObjectType("Node2D");
        var fixture = fixture(result, List.of(node2d, node2d, VARIANT));
        return new ConstructionCase(fixture,
                new ConstructSignalInsn<>(fixture.result(), fixture.inputs().getFirst(), name));
    }

    private static ConstructionCase instanceCallable(GdType receiver, String name, GdCallableType result) {
        var fixture = fixture(result, List.of(receiver));
        return new ConstructionCase(fixture,
                new ConstructCallableInsn<>(fixture.result(), fixture.inputs().getFirst(), name));
    }

    private static ConstructionCase standalone(StandaloneCallableKind kind, String owner, String name, GdCallableType result) {
        var fixture = fixture(result, List.of());
        return new ConstructionCase(fixture, new ConstructStandaloneCallableInsn<>(fixture.result(), kind, owner, name));
    }

    private static GdCallableType callable(GdType result, GdType... parameters) {
        var type = new GdCallableType();
        type.returnType = result;
        type.arguments = List.of(parameters);
        return type;
    }

    private static AssertObjectLiveInsn<Hir> guardFor(ConstructionCase test) {
        return new AssertObjectLiveInsn<>(new HirUse(test.fixture().inputs().getFirst().id()));
    }

    private static ConstructionFixture fixture(GdType resultType, List<? extends GdType> inputTypes) {
        var builder = new HirFunctionBuilder("constructValue", new HirFunctionSignature(List.copyOf(inputTypes), VOID));
        var entry = builder.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>();
        for (var type : inputTypes) {
            parameters.add(new HirDef(builder.allocateValue("input" + parameters.size()), type));
        }
        builder.addBlock(entry, parameters);
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        var result = new HirDef(builder.allocateValue("result"), resultType);
        return new ConstructionFixture(builder, entry, result, parameters.stream().map(p -> new HirUse(p.id())).toList());
    }

    private static void assertConstructed(HirInstructionFacts facts, ConstructionCase test) {
        assertConstructed(facts, test, List.of());
    }

    private static void assertConstructed(HirInstructionFacts facts, ConstructionCase test,
                                          List<HirInstruction<Hir>> prefix) {
        var fixture = test.fixture();
        var expected = new ArrayList<>(prefix);
        expected.add(test.instruction());
        for (var instruction : expected) {
            fixture.builder().appendInstruction(fixture.entry(), instruction);
        }
        var function = fixture.builder().finish(facts);
        assertTrue(function.isFrozen());
        assertEquals(expected, function.blocks().getFirst().instructions());
    }

    private static void assertGuardedConstructionRejected(HirInstructionFacts facts, ConstructionCase test) {
        var fixture = test.fixture();
        fixture.builder().appendInstruction(fixture.entry(), guardFor(test));
        fixture.builder().appendInstruction(fixture.entry(), test.instruction());
        var function = fixture.builder().takeEditableFunction();
        assertConstructionFailure(facts, function, test.instruction(), "entry", 2);
    }

    private static void assertConstructionRejected(HirInstructionFacts facts, ConstructionCase test, String... fragments) {
        var fixture = test.fixture();
        fixture.builder().appendInstruction(fixture.entry(), test.instruction());
        var function = fixture.builder().takeEditableFunction();
        assertConstructionFailure(facts, function, test.instruction(), "entry", 1, fragments);
    }

    private static void assertNestedTypeRejected(HirInstructionFacts facts, ConstructionCase test, String... locations) {
        var fixture = test.fixture();
        fixture.builder().appendInstruction(fixture.entry(), test.instruction());
        var function = fixture.builder().takeEditableFunction();
        var failure = assertThrows(InvalidHirFunctionException.class, () -> function.freeze(facts));
        var message = Objects.requireNonNull(failure.getMessage());
        assertTrue(message.contains("Function 'constructValue'"), message);
        assertTrue(message.contains("directly nested typed container is not allowed"), message);
        for (var location : locations) {
            assertTrue(message.contains(location), message);
        }
        assertFalse(function.isFrozen());
    }

    private static void assertConstructionFailure(HirInstructionFacts facts, HirFunction function,
                                                  HirInstruction<Hir> instruction, String blockName, int position,
                                                  String... fragments) {
        var failure = assertThrows(InvalidHirFunctionException.class, () -> function.freeze(facts));
        var message = Objects.requireNonNull(failure.getMessage());
        for (var context : List.of("Function 'constructValue'", "block '" + blockName + "'",
                "instruction " + position, instruction.opcode().opcodeName())) {
            assertTrue(message.contains(context), () -> "Missing '" + context + "': " + message);
        }
        for (var fragment : fragments) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "': " + message);
        }
        assertFalse(function.isFrozen());
    }

    /// @param builder the real editable builder with entry parameters and a void terminator
    /// @param entry the entry block receiving construction instructions
    /// @param result the sole construction definition
    /// @param inputs the uses of entry parameters in signature order
    record ConstructionFixture(HirFunctionBuilder builder, BlockId entry, HirDef result, List<HirUse> inputs) {
        ConstructionCase builtin() {
            return new ConstructionCase(this, new ConstructBuiltinInsn<>(result, List.copyOf(inputs)));
        }
    }

    /// @param fixture the function and allocated SSA values
    /// @param instruction the construction under test
    record ConstructionCase(ConstructionFixture fixture, HirInstruction<Hir> instruction) {
    }
}
