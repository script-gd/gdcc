package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.ObjectIsNullInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantIsNilInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR2;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdIntVectorType.VECTOR2I;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdObjectType.OBJECT;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT32_ARRAY;
import static gd.script.gdcc.type.GdProjectionType.PROJECTION;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdTransform3DType.TRANSFORM3D;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static gd.script.gdcc.type.GdccForRangeIterType.FOR_RANGE_ITER;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Exercises shared instruction admission through function publication.
/// Acceptance checks IR declarations, not the runtime payload of a Variant conversion.
class HirInstructionAdmissionTest
        implements HirLiteralOperatorGuardCases, HirConstructionAdmissionCases, HirCallAdmissionCases,
        HirIndexAdmissionCases, HirPropertyStaticAdmissionCases {
    private static final GdObjectType NODE = new GdObjectType("Node");
    private static final GdObjectType NODE_2D = new GdObjectType("Node2D");
    private static final GdObjectType RESOURCE = new GdObjectType("Resource");
    private static final GdArrayType INT_ARRAY = new GdArrayType(INT);
    private static final GdDictionaryType STRING_INT_DICTIONARY = new GdDictionaryType(STRING, INT);
    private static final String UNKNOWN_CLASS = "UnregisteredHirTestClass";
    private static final GdObjectType CHAIN_LEAF = new GdObjectType("ChainLeaf");
    private static final Map<String, String> COMPLETE_CHAIN =
            Map.of("ChainLeaf", "ChainParent", "ChainParent", "Object", "Object", "");
    private static final HirInstructionFacts MISSING_PARENT =
            new ObjectGraphFacts(Map.of("ChainLeaf", "ChainParent", "Object", ""), Set.of());
    private static HirInstructionFacts facts;

    @BeforeAll
    static void loadTypeFacts() throws IOException {
        facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    @Test
    void admitsExactTypeQueriesWithoutAnObjectLivenessGuard() {
        assertAccepted(singleInstruction(VARIANT, INT, GetVariantTypeInsn::new));
        assertAccepted(singleInstruction(VARIANT, BOOL, VariantIsNilInsn::new));
        assertAccepted(singleInstruction(NODE, BOOL, ObjectIsNullInsn::new));
    }

    @Test
    void rejectsWrongTypeQueryOperandsAndResults() {
        assertRejected(singleInstruction(INT, INT, GetVariantTypeInsn::new), " variant: expected Variant, got int");
        assertRejected(singleInstruction(VARIANT, STRING, GetVariantTypeInsn::new), " result: expected int, got String");
        assertRejected(singleInstruction(NIL, BOOL, VariantIsNilInsn::new), " variant: expected Variant, got Nil");
        assertRejected(singleInstruction(VARIANT, INT, VariantIsNilInsn::new), " result: expected bool, got int");
        assertRejected(singleInstruction(VARIANT, BOOL, ObjectIsNullInsn::new), " object: expected Object, got Variant");
        assertRejected(singleInstruction(NODE, INT, ObjectIsNullInsn::new), " result: expected bool, got int");
    }

    @ParameterizedTest
    @MethodSource("classNameSources")
    void retainsGetClassNameForStaticVariantAndObjectSources(GdType source) {
        assertAccepted(singleInstruction(source, STRING, GetClassNameInsn::new));
    }

    static Stream<GdType> classNameSources() {
        return Stream.of(INT, VARIANT, NODE);
    }

    @Test
    void getClassNameRequiresAStringResult() {
        assertRejected(singleInstruction(INT, INT, GetClassNameInsn::new), " result: expected String, got int");
        assertRejected(singleInstruction(NODE, null, GetClassNameInsn::new), " result:", "got none");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("instanceTargets")
    void admitsTypeTestsForBuiltinCanonicalObjectAndTypedContainerTargets(String target) {
        assertAccepted(singleInstruction(VARIANT, BOOL, (result, input) -> new IsInstanceOfInsn<>(result, target, input)));
    }

    static Stream<String> instanceTargets() {
        return Stream.of("int", "Node", "Array[int]", "Array[Node]", "Dictionary[String, int]");
    }

    @Test
    void rejectsInvalidOrUnverifiableTypeTests() {
        assertRejected(singleInstruction(VARIANT, INT, (result, input) -> new IsInstanceOfInsn<>(result, "int", input)),
                " result: expected bool, got int");
        assertRejected(singleInstruction(VARIANT, BOOL, (result, input) -> new IsInstanceOfInsn<>(result, "Variant", input)),
                "Variant is not a type-test target");
        for (var target : List.of(UNKNOWN_CLASS, "Array[" + UNKNOWN_CLASS + "]", " Node")) {
            assertRejected(singleInstruction(VARIANT, BOOL, (result, input) -> new IsInstanceOfInsn<>(result, target, input)),
                    "target type '" + target + "'");
        }
    }

    @Test
    void rejectsAmbiguousBuiltinNamesInBareTargetsAndContainerLeaves() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        registry.addGdccClass(new LirClassDef("Vector2", "Object"));
        var collidingFacts = HirInstructionFacts.fromClassRegistry(registry);
        var array = new GdArrayType(VECTOR2);
        var dict = new GdDictionaryType(STRING, VECTOR2);

        for (var target : List.of("Vector2", "Array[Vector2]", "Dictionary[String, Vector2]")) {
            assertAccepted(instanceOf(target));
            assertRejectedWithFacts(instanceOf(target), collidingFacts, "target", "Vector2");
        }
        assertAccepted(builtinCast(VARIANT, "Vector2", VECTOR2));
        assertAccepted(builtinCast(VARIANT, "Array[Vector2]", array));
        assertAccepted(builtinCast(VARIANT, "Dictionary[String, Vector2]", dict));
        assertRejectedWithFacts(builtinCast(VARIANT, "Vector2", VECTOR2), collidingFacts, "target", "Vector2");
        assertRejectedWithFacts(builtinCast(VARIANT, "Array[Vector2]", array), collidingFacts, "target", "Vector2");
        assertRejectedWithFacts(builtinCast(VARIANT, "Dictionary[String, Vector2]", dict), collidingFacts,
                "target", "Vector2");
    }

    @Test
    void dictionaryTypeTestRequiresDistinguishableHintsButConversionTrustsThePayload() {
        var variantSide = new GdDictionaryType(STRING, VARIANT);
        var nilSide = new GdDictionaryType(STRING, NIL);
        assertAccepted(instanceOf("Dictionary[String, Variant]"));
        assertAccepted(builtinCast(VARIANT, "Dictionary[String, Variant]", variantSide));
        assertRejected(instanceOf("Dictionary[String, Nil]"), "cannot distinguish a Nil leaf from Variant");
        assertAccepted(builtinCast(VARIANT, "Dictionary[String, Nil]", nilSide));
        assertAccepted(singleInstruction(VARIANT, nilSide, UnpackVariantInsn::new));
    }

    @Test
    void rejectsNulInBareAndContainerTargetsInsteadOfNormalizingItAway() {
        assertAccepted(instanceOf("int"));
        assertAccepted(instanceOf("Array[int]"));
        assertAccepted(instanceOf("Dictionary[String, int]"));
        assertRejected(instanceOf("\0int"), "target");
        assertRejected(instanceOf("Array[\0int]"), "target");
        assertRejected(builtinCast(VARIANT, "Dictionary[String, \0int]", STRING_INT_DICTIONARY), "target");
    }

    @ParameterizedTest(name = "{0} to {1}")
    @MethodSource("objectCasts")
    void admitsClassifiedObjectCasts(GdType source, String target, GdObjectType resultType) {
        assertAccepted(objectCast(source, target, resultType));
    }

    static Stream<Arguments> objectCasts() {
        return Stream.of(
                Arguments.of(NODE, "Node", NODE),
                Arguments.of(NODE_2D, "Node", NODE),
                Arguments.of(NODE, "Node2D", NODE_2D),
                Arguments.of(VARIANT, "Node", NODE),
                Arguments.of(NIL, "Node", NODE),
                Arguments.of(NODE, "Node2D", null));
    }

    @Test
    void rejectsUnrelatedObjectCastsEvenWhenTheResultIsDiscarded() {
        assertRejected(objectCast(NODE, "Resource", RESOURCE), "cannot cast Object 'Node' to Object 'Resource'");
        assertRejected(objectCast(NODE, "Resource", null), "cannot cast Object 'Node' to Object 'Resource'");
    }

    @Test
    void objectCastRequiresCanonicalTargetAndExactResultType() {
        assertRejected(objectCast(NODE, "Node2D", NODE), " result: expected Object 'Node2D', got Object 'Node'");
        assertRejected(objectCast(VARIANT, UNKNOWN_CLASS, new GdObjectType(UNKNOWN_CLASS)),
                "known canonical Object target, got '" + UNKNOWN_CLASS + "'");
        assertRejected(objectCast(VARIANT, " Node", null), "known canonical Object target, got ' Node'");
        assertRejected(objectCast(VARIANT, "int", null), "known canonical Object target, got 'int'");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("objectChainUses")
    void objectDependentInstructionsRequireACompleteCanonicalChain(ChainUse use) {
        assertAcceptedWithFacts(use.fixture().get(), new ObjectGraphFacts(COMPLETE_CHAIN, Set.of()));
        assertRejectedWithFacts(use.fixture().get(), MISSING_PARENT, CHAIN_LEAF.className());
    }

    static Stream<Arguments> objectChainUses() {
        var leaf = CHAIN_LEAF.className();
        var array = new GdArrayType(CHAIN_LEAF);
        return Stream.of(
                        new ChainUse("type test", () -> instanceOf(leaf)),
                        new ChainUse("Array element hint", () -> instanceOf("Array[ChainLeaf]")),
                        new ChainUse("Dictionary key hint", () -> instanceOf("Dictionary[ChainLeaf, int]")),
                        new ChainUse("Dictionary value hint", () -> instanceOf("Dictionary[String, ChainLeaf]")),
                        new ChainUse("builtin cast declaration", () -> builtinCast(VARIANT, "Array[ChainLeaf]", array)),
                        new ChainUse("object cast target", () -> objectCast(VARIANT, leaf, CHAIN_LEAF)),
                        new ChainUse("object cast source", () -> objectCast(CHAIN_LEAF, "Object", OBJECT)),
                        new ChainUse("pack source", () -> singleInstruction(CHAIN_LEAF, VARIANT, PackVariantInsn::new)),
                        new ChainUse("pack Array source", () -> singleInstruction(array, VARIANT, PackVariantInsn::new)),
                        new ChainUse("unpack result", () -> singleInstruction(VARIANT, CHAIN_LEAF, UnpackVariantInsn::new)),
                        new ChainUse("dynamic operand", () -> dynamicAdd(CHAIN_LEAF, VARIANT)),
                        new ChainUse("dynamic result", () -> dynamicAdd(INT, CHAIN_LEAF)))
                .map(use -> Arguments.of(named(use.label(), use)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedParentGraphs")
    void typeTestRejectsMalformedParentsEvenWhenExternalFactsClaimTheyExist(HirInstructionFacts brokenFacts) {
        var leaf = CHAIN_LEAF.className();
        assertAcceptedWithFacts(instanceOf(leaf), new ObjectGraphFacts(COMPLETE_CHAIN, Set.of()));
        assertRejectedWithFacts(instanceOf(leaf), brokenFacts, leaf);
    }

    static Stream<Arguments> malformedParentGraphs() {
        var leaf = CHAIN_LEAF.className();
        return Stream.of(
                Arguments.of(named("builtin pretending to be a parent",
                        new ObjectGraphFacts(Map.of(leaf, "Vector2", "Vector2", "Object", "Object", ""), Set.of()))),
                Arguments.of(named("cycle",
                        new ObjectGraphFacts(Map.of(leaf, "ChainParent", "ChainParent", leaf, "Object", ""), Set.of()))),
                Arguments.of(named("space in reported parent",
                        new ObjectGraphFacts(Map.of(leaf, " Object ", " Object ", "", "Object", ""), Set.of()))),
                Arguments.of(named("ambiguous parent", new ObjectGraphFacts(COMPLETE_CHAIN, Set.of("ChainParent")))));
    }

    @Test
    void anExternalFactCannotMakeAWhitespacePaddedTargetCanonical() {
        var malformedFacts = new ObjectGraphFacts(Map.of("ChainLeaf", "Object", " ChainLeaf ", "Object", "Object", ""),
                Set.of());
        assertAcceptedWithFacts(instanceOf("ChainLeaf"), malformedFacts);
        assertRejectedWithFacts(instanceOf(" ChainLeaf "), malformedFacts, "target type ' ChainLeaf '");
        assertAcceptedWithFacts(objectCast(VARIANT, "ChainLeaf", null), malformedFacts);
        assertRejectedWithFacts(objectCast(VARIANT, " ChainLeaf ", null), malformedFacts,
                "known canonical Object target", "' ChainLeaf '");
    }

    @Test
    void unpackOfRootObjectRejectsMalformedRootFacts() {
        assertAcceptedWithFacts(singleInstruction(VARIANT, OBJECT, UnpackVariantInsn::new),
                new ObjectGraphFacts(Map.of("Object", ""), Set.of()));
        for (var brokenFacts : List.of(
                new ObjectGraphFacts(Map.of(), Set.of()),
                new ObjectGraphFacts(Map.of("Object", "MissingParent"), Set.of()),
                new ObjectGraphFacts(Map.of("Object", "Object"), Set.of()),
                new ObjectGraphFacts(Map.of("Object", " Object ", " Object ", ""), Set.of()),
                new ObjectGraphFacts(Map.of("Object", ""), Set.of("Object")))) {
            assertRejectedWithFacts(singleInstruction(VARIANT, OBJECT, UnpackVariantInsn::new),
                    brokenFacts, "result", "Object 'Object'");
        }
    }

    @Test
    void acceptsChangedFactsOnlyAfterThawAndKeepsFailedFreezeRepairable() {
        var fixture = objectCast(VARIANT, "Node", NODE);
        var function = fixture.builder().takeEditableFunction();
        var block = function.blocks().getFirst();
        var incomplete = HirInstructionFacts.empty();

        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, function::freeze),
                fixture.instruction(), "known canonical Object target, got 'Node'");
        assertFalse(function.isFrozen());
        assertSame(block, function.blocks().getFirst());
        assertSame(fixture.instruction(), block.instructions().getFirst());

        assertSame(function, function.freeze(facts));
        assertTrue(function.isFrozen());
        assertSame(function, function.freeze(incomplete));
        assertTrue(function.isFrozen());

        function.thaw();
        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, () -> function.freeze(incomplete)),
                fixture.instruction(), "known canonical Object target, got 'Node'");
        assertFalse(function.isFrozen());
        assertSame(block, function.blocks().getFirst());
        assertSame(fixture.instruction(), block.instructions().getFirst());

        assertSame(function, function.freeze(facts));
        assertTrue(function.isFrozen());
    }

    @ParameterizedTest(name = "{0} to {1}")
    @MethodSource("builtinCasts")
    void admitsRuntimeBuiltinCasts(GdType source, String target, GdType result) {
        assertAccepted(builtinCast(source, target, result));
    }

    static Stream<Arguments> builtinCasts() {
        return Stream.of(
                Arguments.of(INT, "float", FLOAT),
                Arguments.of(VECTOR2I, "Vector2", VECTOR2),
                Arguments.of(TRANSFORM3D, "Projection", PROJECTION),
                Arguments.of(VARIANT, "int", INT),
                Arguments.of(VARIANT, "Array[int]", INT_ARRAY),
                Arguments.of(VARIANT, "Dictionary[String, int]", STRING_INT_DICTIONARY),
                Arguments.of(PACKED_INT32_ARRAY, "PackedInt32Array", PACKED_INT32_ARRAY),
                Arguments.of(PACKED_INT32_ARRAY, "Array[int]", INT_ARRAY),
                Arguments.of(INT_ARRAY, "PackedInt32Array", PACKED_INT32_ARRAY));
    }

    @Test
    void rejectsNonBuiltinRuntimeCastRoutes() {
        assertRejected(builtinCast(INT, "int", INT), "runtime builtin conversion", "cannot cast int to int");
        assertRejected(builtinCast(INT, "Variant", VARIANT), "expected a runtime builtin target, got Variant");
        assertRejected(builtinCast(VARIANT, "Nil", NIL), "expected a runtime builtin target, got Nil");
        assertRejected(builtinCast(VARIANT, "Node", NODE), "expected a runtime builtin target, got Object 'Node'");
        assertRejected(builtinCast(BOOL, "Vector2", VECTOR2), "runtime builtin conversion", "cannot cast bool to Vector2");
        assertRejected(builtinCast(VARIANT, UNKNOWN_CLASS, INT), "target type '" + UNKNOWN_CLASS + "'");
    }

    @Test
    void builtinCastRequiresTheFullDeclaredResultType() {
        assertRejected(builtinCast(VARIANT, "float", INT), " result: expected float, got int");
        assertRejected(builtinCast(VARIANT, "Array[int]", new GdArrayType(FLOAT)),
                " result: expected Array[int], got Array[float]");
        assertRejected(builtinCast(VARIANT, "Dictionary[String, int]", new GdDictionaryType(STRING, FLOAT)),
                " result: expected Dictionary[String, int], got Dictionary[String, float]");
    }

    @Test
    void cannotUseBuiltinCastToRelabelTheSignatureOfAnExistingBinding() {
        var signal = new GdSignalType(List.of(INT));
        var handler = new GdCallableType();
        handler.arguments = List.of(INT);
        var plainCallable = new GdCallableType();

        assertRejected(builtinCast(signal, "Signal", new GdSignalType()), "cannot change", "signature");
        assertRejected(builtinCast(handler, "Callable", plainCallable), "cannot change", "signature");
        assertAccepted(singleInstruction(signal, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(handler, VARIANT, PackVariantInsn::new));
    }

    @Test
    void admitsVariantPackingAndUnpacking() {
        assertAccepted(singleInstruction(INT, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(NIL, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(NODE, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, INT, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, NIL, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, OBJECT, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, new GdArrayType(VARIANT), UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, new GdDictionaryType(VARIANT, VARIANT), UnpackVariantInsn::new));
        assertAccepted(singleInstruction(INT_ARRAY, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(STRING_INT_DICTIONARY, VARIANT, PackVariantInsn::new));
    }

    @Test
    void unpackTrustsTheDeclaredObjectSubclassAndContainerTypes() {
        assertAccepted(singleInstruction(VARIANT, NODE, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, INT_ARRAY, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, STRING_INT_DICTIONARY, UnpackVariantInsn::new));
    }

    @Test
    void trustsASignalDeclarationWhenConvertingFromVariant() {
        var zeroParameters = new GdSignalType();
        var intParameter = new GdSignalType(List.of(INT));
        assertAccepted(singleInstruction(VARIANT, zeroParameters, UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, intParameter, UnpackVariantInsn::new));
        assertAccepted(builtinCast(VARIANT, "Signal", zeroParameters));
        assertAccepted(singleInstruction(zeroParameters, VARIANT, PackVariantInsn::new));
        assertAccepted(singleInstruction(intParameter, VARIANT, PackVariantInsn::new));
    }

    @Test
    void unpackTrustsTheDeclaredCallableSignatureAndNativeStatus() {
        var signed = new GdCallableType();
        signed.arguments = List.of(INT);
        var typedReturn = new GdCallableType();
        typedReturn.returnType = INT;
        var nativeCallable = new GdCallableType();
        nativeCallable.nativeCallable = true;

        assertAccepted(singleInstruction(VARIANT, new GdCallableType(), UnpackVariantInsn::new));
        assertAccepted(builtinCast(VARIANT, "Callable", new GdCallableType()));
        for (var refined : List.of(signed, typedReturn, nativeCallable)) {
            assertAccepted(singleInstruction(VARIANT, refined, UnpackVariantInsn::new));
            assertAccepted(singleInstruction(refined, VARIANT, PackVariantInsn::new));
        }
    }

    @Test
    void rejectsBadVariantPackingAndUnpackingShapes() {
        assertRejected(singleInstruction(VARIANT, VARIANT, PackVariantInsn::new), " value: cannot pack Variant into Variant");
        assertRejected(singleInstruction(INT, INT, PackVariantInsn::new), " result: expected Variant, got int");
        assertRejected(singleInstruction(INT, null, PackVariantInsn::new), " result:", "got none");
        assertRejected(singleInstruction(INT, STRING, UnpackVariantInsn::new), " variant: expected Variant, got int");
        assertRejected(singleInstruction(VARIANT, VARIANT, UnpackVariantInsn::new),
                " result: cannot unpack Variant into Variant");
        assertRejected(singleInstruction(VARIANT, null, UnpackVariantInsn::new), " result:", "got none");
        assertRejected(singleInstruction(VARIANT, new GdObjectType(UNKNOWN_CLASS), UnpackVariantInsn::new),
                " result: cannot unpack Variant into Object '" + UNKNOWN_CLASS + "'");
    }

    @Test
    void unpackRejectsNestedTypedContainersOutsideTheAbi() {
        var rawArray = new GdArrayType(VARIANT);
        assertAccepted(singleInstruction(VARIANT, new GdArrayType(rawArray), UnpackVariantInsn::new));
        assertAccepted(singleInstruction(VARIANT, new GdArrayType(NODE), UnpackVariantInsn::new));
        var unknownObjects = new GdArrayType(new GdObjectType(UNKNOWN_CLASS));
        assertRejected(singleInstruction(VARIANT, unknownObjects, UnpackVariantInsn::new),
                " result: cannot unpack Variant into", UNKNOWN_CLASS);
        var nested = singleInstruction(VARIANT, new GdArrayType(INT_ARRAY), UnpackVariantInsn::new);
        var failure = assertThrows(InvalidHirFunctionException.class, () -> nested.builder().finish(facts));
        assertDiagnostic(failure, "result array element", "directly nested typed container is not allowed");
    }

    @Test
    void rejectsCompilerOnlyUnpackResultBeforeCheckingTheOpcodeContract() {
        var fixture = singleInstruction(VARIANT, FOR_RANGE_ITER, UnpackVariantInsn::new);
        var failure = assertThrows(InvalidHirFunctionException.class, () -> fixture.builder().finish(facts));
        assertDiagnostic(failure, "result", "compiler-only");
    }

    private static InstructionCase objectCast(GdType source, String target, @Nullable GdType resultType) {
        return singleInstruction(source, resultType, (result, input) -> new ObjectCastInsn<>(result, target, input));
    }

    private static InstructionCase builtinCast(GdType source, String target, GdType resultType) {
        return singleInstruction(source, resultType, (result, input) -> new BuiltinCastInsn<>(result, target, input));
    }

    private static InstructionCase instanceOf(String target) {
        return singleInstruction(VARIANT, BOOL, (result, input) -> new IsInstanceOfInsn<>(result, target, input));
    }

    private static InstructionCase dynamicAdd(GdType right, GdType resultType) {
        return instruction(List.of(VARIANT, right), resultType,
                (result, uses) -> new BinaryOpInsn<>(result, GodotOperator.ADD, uses.getFirst(), uses.getLast()));
    }

    private static InstructionCase singleInstruction(
            GdType source,
            @Nullable GdType resultType,
            BiFunction<HirDef, HirUse, HirInstruction<Hir>> makeInstruction
    ) {
        return instruction(List.of(source), resultType, (result, uses) -> makeInstruction.apply(result, uses.getFirst()));
    }

    private static InstructionCase instruction(
            List<GdType> sourceTypes,
            @Nullable GdType resultType,
            BiFunction<HirDef, List<HirUse>, HirInstruction<Hir>> makeInstruction
    ) {
        var builder = new HirFunctionBuilder("checkTypeInstruction", new HirFunctionSignature(sourceTypes, VOID));
        var entry = builder.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>();
        for (var sourceType : sourceTypes) {
            parameters.add(new HirDef(builder.allocateValue("input" + parameters.size()), sourceType));
        }
        var result = resultType == null ? null : new HirDef(builder.allocateValue("result"), resultType);
        var instruction = makeInstruction.apply(result, parameters.stream().map(def -> new HirUse(def.id())).toList());
        builder.addBlock(entry, parameters);
        builder.setEntryBlock(entry);
        builder.appendInstruction(entry, instruction);
        builder.setTerminator(entry, new ReturnInsn<>(null));
        return new InstructionCase(builder, instruction);
    }

    private static void assertAccepted(InstructionCase fixture) {
        assertAcceptedWithFacts(fixture, facts);
    }

    private static void assertAcceptedWithFacts(InstructionCase fixture, HirInstructionFacts facts) {
        var function = fixture.builder().finish(facts);
        assertTrue(function.isFrozen());
        var block = function.blocks().getFirst();
        assertEquals(List.of(fixture.instruction()), block.instructions());
        assertSame(fixture.instruction(), block.instructions().getFirst());
    }

    private static void assertRejected(InstructionCase fixture, String... fragments) {
        assertRejectedWithFacts(fixture, facts, fragments);
    }

    private static void assertRejectedWithFacts(InstructionCase fixture, HirInstructionFacts facts, String... fragments) {
        assertDiagnostic(assertThrows(InvalidHirFunctionException.class, () -> fixture.builder().finish(facts)),
                fixture.instruction(), fragments);
    }

    private static void assertDiagnostic(
            InvalidHirFunctionException failure,
            HirInstruction<Hir> instruction,
            String... fragments
    ) {
        var message = failure.getMessage();
        assertNotNull(message);
        var opcode = instruction.opcode().opcodeName();
        assertTrue(message.contains(opcode), () -> "Missing '" + opcode + "' in: " + message);
        assertDiagnostic(failure, fragments);
    }

    private static void assertDiagnostic(InvalidHirFunctionException failure, String... fragments) {
        var message = failure.getMessage();
        assertNotNull(message);
        for (var fragment : List.of("'checkTypeInstruction'", "block 'entry'", "instruction 1")) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
        for (var fragment : fragments) {
            assertTrue(message.contains(fragment), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    /// @param builder     the function containing one instruction and a void return
    /// @param instruction the exact typed record submitted to the function
    private record InstructionCase(HirFunctionBuilder builder, HirInstruction<Hir> instruction) {
    }

    /// @param label   the displayed class-dependent operation
    /// @param fixture supplies a fresh editable function for each facts world
    private record ChainUse(String label, Supplier<InstructionCase> fixture) {
    }

    /// @param parents        externally reported direct parents, including malformed entries for negative cases
    /// @param ambiguousNames names claimed by more than one type namespace
    private record ObjectGraphFacts(Map<String, String> parents, Set<String> ambiguousNames)
            implements HirInstructionFacts {
        @Override
        public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
            return ambiguousNames.contains(canonicalName);
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
            return parents.get(canonicalName);
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
            return null;
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(
                @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
            return null;
        }
    }
}
