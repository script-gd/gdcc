package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.HirIndexAdmissionCases.IndexAddress.GENERIC;
import static gd.script.gdcc.hir.HirIndexAdmissionCases.IndexAddress.INDEXED;
import static gd.script.gdcc.hir.HirIndexAdmissionCases.IndexAddress.KEYED;
import static gd.script.gdcc.hir.HirIndexAdmissionCases.IndexAddress.NAMED;
import static gd.script.gdcc.type.GdColorType.COLOR;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR2;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR4;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_BYTE_ARRAY;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_FLOAT32_ARRAY;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_FLOAT64_ARRAY;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT32_ARRAY;
import static gd.script.gdcc.type.GdPackedNumericArrayType.PACKED_INT64_ARRAY;
import static gd.script.gdcc.type.GdPackedStringArrayType.PACKED_STRING_ARRAY;
import static gd.script.gdcc.type.GdPackedVectorArrayType.PACKED_COLOR_ARRAY;
import static gd.script.gdcc.type.GdPackedVectorArrayType.PACKED_VECTOR2_ARRAY;
import static gd.script.gdcc.type.GdPackedVectorArrayType.PACKED_VECTOR3_ARRAY;
import static gd.script.gdcc.type.GdPackedVectorArrayType.PACKED_VECTOR4_ARRAY;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Checks index admission through real HIR functions without running the dynamic access.
interface HirIndexAdmissionCases {
    GdObjectType INDEX_NODE = new GdObjectType("Node");
    GdArrayType INDEX_RAW_ARRAY = new GdArrayType(VARIANT);
    GdArrayType INDEX_INT_ARRAY = new GdArrayType(INT);
    GdArrayType INDEX_NODE_ARRAY = new GdArrayType(INDEX_NODE);
    GdDictionaryType INDEX_RAW_DICTIONARY = new GdDictionaryType(VARIANT, VARIANT);
    GdDictionaryType INDEX_STRING_INT_DICTIONARY = new GdDictionaryType(STRING, INT);
    GdDictionaryType INDEX_NAMED_INT_DICTIONARY = new GdDictionaryType(STRING_NAME, INT);
    GdDictionaryType INDEX_INT_FLOAT_DICTIONARY = new GdDictionaryType(INT, FLOAT);

    @ParameterizedTest
    @EnumSource(IndexAddress.class)
    default void admitsMaterializableDynamicReadResultsAndRequiresAResultForEveryAddressMode(IndexAddress address)
            throws IOException {
        var facts = indexFacts();
        var key = address.witnessKey();
        assertIndexAccepted(read(address, VARIANT, key, VARIANT), facts);
        assertIndexAccepted(read(address, VARIANT, key, INT), facts);
        assertIndexAccepted(read(address, VARIANT, key, INDEX_INT_ARRAY), facts);
        assertIndexAccepted(read(address, VARIANT, key, NIL), facts);
        assertIndexAccepted(read(address, VARIANT, key, INDEX_NODE_ARRAY), facts);
        assertIndexRejected(read(address, VARIANT, key, INDEX_NODE_ARRAY), HirInstructionFacts.empty(),
                "result", "cannot unpack Variant result");
        assertIndexRejected(read(address, VARIANT, key, null), facts, "result");
    }

    @Test
    default void trustsDynamicResultDeclarationsWithoutInferringTheReadRoute() throws IOException {
        var facts = indexFacts();
        var unknownObject = new GdObjectType("MissingHirIndexResultClass");
        assertIndexAccepted(read(GENERIC, INDEX_NODE, STRING_NAME, INDEX_NODE), facts);
        assertIndexAccepted(read(KEYED, INDEX_RAW_DICTIONARY, STRING, INDEX_INT_ARRAY), facts);
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, new GdCallableType()), facts);
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, FLOAT), facts);
        assertIndexAccepted(read(INDEXED, INDEX_RAW_ARRAY, INT, FLOAT), facts);
        assertIndexAccepted(read(GENERIC, INDEX_INT_ARRAY, VARIANT, STRING), facts);
        assertIndexRejected(read(NAMED, VECTOR2, STRING_NAME, unknownObject), facts,
                "result", "cannot unpack Variant result");
        assertIndexRejected(read(NAMED, NIL, STRING_NAME, new GdCallableType()), facts, "receiver");
        assertIndexRejected(read(INDEXED, VECTOR2, INT, new GdCallableType()), facts, "result", "expected float");
        assertIndexRejected(read(GENERIC, INDEX_INT_ARRAY, INT, STRING), facts, "result", "expected int");
    }

    @Test
    default void admitsKnownDynamicReferenceRoutesWithoutAnObjectGuard() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(read(GENERIC, INDEX_NODE, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(KEYED, INDEX_NODE, STRING, VARIANT), facts);
        assertIndexAccepted(read(NAMED, INDEX_NODE, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(GENERIC, INDEX_RAW_DICTIONARY, INT, VARIANT), facts);
        assertIndexAccepted(read(KEYED, INDEX_RAW_DICTIONARY, STRING, VARIANT), facts);
        assertIndexAccepted(read(NAMED, INDEX_RAW_DICTIONARY, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(INDEXED, INDEX_RAW_DICTIONARY, INT, VARIANT), facts);
        assertIndexRejected(read(GENERIC, new GdObjectType("MissingHirIndexClass"), STRING_NAME, VARIANT), facts);
        assertIndexRejected(read(KEYED, INDEX_RAW_ARRAY, INT, VARIANT), facts);
        assertIndexRejected(read(INDEXED, INDEX_NODE, INT, VARIANT), facts);
    }

    @Test
    default void requiresSsaStringNameAndIntReadsAndPackableGenericKeys() throws IOException {
        var facts = indexFacts();
        var withoutClassFacts = HirInstructionFacts.empty();
        assertIndexAccepted(read(GENERIC, INDEX_RAW_DICTIONARY, INDEX_NODE_ARRAY, VARIANT), facts);
        assertIndexAccepted(read(KEYED, INDEX_RAW_DICTIONARY, INDEX_NODE_ARRAY, VARIANT), facts);
        assertIndexRejected(read(GENERIC, INDEX_RAW_DICTIONARY, INDEX_NODE_ARRAY, VARIANT), withoutClassFacts,
                "key: cannot pack");
        assertIndexRejected(read(KEYED, INDEX_RAW_DICTIONARY, INDEX_NODE_ARRAY, VARIANT), withoutClassFacts,
                "key: cannot pack");
        assertIndexRejected(read(NAMED, INDEX_RAW_DICTIONARY, STRING, VARIANT), facts, "name");
        assertIndexRejected(read(INDEXED, INDEX_RAW_ARRAY, FLOAT, VARIANT), facts, "index");
    }

    @Test
    default void verifiesKnownTypedIndexReadResultsAndExactDictionaryKeys() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(read(INDEXED, INDEX_INT_ARRAY, INT, INT), facts);
        assertIndexAccepted(read(INDEXED, INDEX_INT_ARRAY, INT, VARIANT), facts);
        assertIndexAccepted(read(KEYED, INDEX_STRING_INT_DICTIONARY, STRING, INT), facts);
        assertIndexAccepted(read(KEYED, INDEX_STRING_INT_DICTIONARY, STRING, VARIANT), facts);
        assertIndexRejected(read(INDEXED, INDEX_INT_ARRAY, INT, FLOAT), facts, "result");
        assertIndexRejected(read(KEYED, INDEX_STRING_INT_DICTIONARY, STRING, FLOAT), facts, "result");
        assertIndexRejected(read(KEYED, INDEX_STRING_INT_DICTIONARY, STRING_NAME, VARIANT), facts, "key");
    }

    @Test
    default void checksObjectChainsEvenWhenTheIndexedResultMatchesTheElementType() throws IOException {
        var facts = indexFacts();
        var signalArray = new GdArrayType(new GdSignalType(List.of(INDEX_NODE)));
        assertIndexAccepted(read(INDEXED, signalArray, INT, new GdSignalType(List.of(new GdObjectType("Node")))),
                facts);

        var missing = "MissingHirIndexedSignalParameterClass";
        var invalidArray = new GdArrayType(new GdSignalType(List.of(new GdObjectType(missing))));
        var invalidResult = new GdSignalType(List.of(new GdObjectType(missing)));
        assertIndexRejected(read(INDEXED, invalidArray, INT, invalidResult), facts,
                "result Signal parameter 1", "Object '" + missing + "'", "no known canonical class chain");
    }

    @Test
    default void admitsNamedBuiltinLookupThroughMembersOrMethods() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(NAMED, STRING, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(GENERIC, STRING, STRING, VARIANT), facts);
        assertIndexAccepted(read(NAMED, INDEX_RAW_ARRAY, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(NAMED, PACKED_INT32_ARRAY, STRING_NAME, VARIANT), facts);
        assertIndexRejected(read(NAMED, STRING, STRING, VARIANT), facts, "name");
        assertIndexRejected(read(NAMED, NIL, STRING_NAME, VARIANT), facts, "receiver");
        assertIndexRejected(read(NAMED, INDEX_RAW_ARRAY, STRING_NAME, VARIANT), HirInstructionFacts.empty(), "receiver");
        assertIndexRejected(write(NAMED, STRING, STRING_NAME, INT), facts, "receiver");
    }

    @Test
    default void restrictsMethodOnlyNamedReadsToCallableWithoutProvingASignature() throws IOException {
        var facts = indexFacts();
        var signature = new GdCallableType();
        signature.arguments = List.of(STRING);
        signature.returnType = INT;

        // The name is an entry argument, not a known method. String lookup proves only the Callable carrier.
        assertIndexAccepted(read(NAMED, STRING, STRING_NAME, VARIANT), facts);
        assertIndexAccepted(read(NAMED, STRING, STRING_NAME, new GdCallableType()), facts);
        assertIndexAccepted(read(NAMED, STRING, STRING_NAME, signature), facts);
        assertIndexRejected(read(NAMED, STRING, STRING_NAME, INT), facts, "result", "Callable");
        assertIndexRejected(read(NAMED, STRING, STRING_NAME, new GdSignalType()), facts, "result", "Callable");
        assertIndexRejected(read(GENERIC, STRING, STRING, INT), facts, "result", "Callable");
    }

    @Test
    default void requiresTheCommonComponentTypeOnlyWhenTheNamedRouteIsKnown() {
        var components = List.of(new ExtensionBuiltinClass.MemberInfo("x", "float"),
                new ExtensionBuiltinClass.MemberInfo("y", "float"));
        var vector = new ExtensionBuiltinClass("Vector2", false, List.of(), List.of(), List.of(),
                List.of(), components, List.of());
        var api = new ExtensionAPI(null, List.of(), List.of(), List.of(), List.of(),
                List.of(vector), List.of(), List.of(), List.of());
        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(api));

        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, FLOAT), facts);
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, VARIANT), facts);
        assertIndexRejected(read(NAMED, VECTOR2, STRING_NAME, INT), facts, "result", "expected float");
        assertIndexAccepted(read(GENERIC, VECTOR2, STRING, FLOAT), facts);
        assertIndexRejected(read(GENERIC, VECTOR2, STRING, INT), facts, "result", "expected float");
        // A Variant key does not select the named route; the declaration does not prove the addressed type.
        assertIndexAccepted(read(GENERIC, VECTOR2, VARIANT, INT), facts);
        assertIndexRejected(read(KEYED, VECTOR2, VARIANT, FLOAT), facts, "receiver");
    }

    @Test
    default void checksObjectChainsInsideDynamicResultDeclarations() throws IOException {
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var broken = "HirIndexResultWithMissingParent";
        registry.addGdccClass(new LirClassDef(broken, "MissingHirIndexResultParent"));
        var facts = HirInstructionFacts.fromClassRegistry(registry);
        var signature = new GdCallableType();
        signature.returnType = new GdSignalType(List.of(INDEX_NODE));

        // Vector2 can yield a component or a method. The declared signature does not select either.
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, FLOAT), facts);
        assertIndexAccepted(read(NAMED, VECTOR2, STRING_NAME, signature), facts);
        for (var name : List.of(" Node ", "UnknownHirNestedResultClass", broken)) {
            var invalid = new GdCallableType();
            invalid.returnType = new GdSignalType(List.of(new GdObjectType(name)));
            assertIndexRejected(read(NAMED, VECTOR2, STRING_NAME, invalid), facts,
                    "result", "Callable return", "Signal parameter 1", "Object '" + name + "'",
                    "no known canonical class chain");
        }
    }

    @Test
    default void readsKnownIndexedValueTypesWithoutAdmittingValueWriteback() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(read(INDEXED, STRING, INT, STRING), facts);
        assertIndexAccepted(read(INDEXED, VECTOR2, INT, FLOAT), facts);
        assertIndexAccepted(read(GENERIC, VECTOR2, FLOAT, FLOAT), facts);
        assertIndexRejected(read(INDEXED, STRING, INT, INT), facts, "result");
        assertIndexRejected(read(INDEXED, VECTOR2, FLOAT, FLOAT), facts, "index");
    }

    @Test
    default void letsFixedDictionaryAddressesSupplyTheKeyWithoutRelaxingOtherSlots() throws IOException {
        var facts = indexFacts();
        var variantKeys = new GdDictionaryType(VARIANT, INT);
        var variantValues = new GdDictionaryType(STRING_NAME, VARIANT);
        assertIndexAccepted(read(NAMED, variantKeys, STRING_NAME, INT), facts);
        assertIndexAccepted(read(INDEXED, variantKeys, INT, INT), facts);
        assertIndexAccepted(write(NAMED, variantKeys, STRING_NAME, INT), facts);
        assertIndexAccepted(write(INDEXED, variantKeys, INT, INT), facts);
        assertIndexRejected(write(NAMED, variantKeys, STRING_NAME, FLOAT), facts, "value");
        assertIndexRejected(write(INDEXED, variantKeys, INT, FLOAT), facts, "value");
        assertIndexAccepted(write(NAMED, variantValues, STRING_NAME, VARIANT), facts);
        assertIndexRejected(write(NAMED, variantValues, STRING_NAME, INT), facts, "value");
        assertIndexAccepted(read(GENERIC, variantKeys, VARIANT, INT), facts);
        assertIndexAccepted(write(KEYED, variantKeys, VARIANT, INT), facts);
        assertIndexRejected(read(GENERIC, variantKeys, STRING_NAME, INT), facts, "key");
        assertIndexRejected(write(KEYED, variantKeys, INT, INT), facts, "key");
    }

    @Test
    default void admitsGenericStoreOnlyOnReferenceIdentityRoutes() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(write(GENERIC, INDEX_NODE, STRING_NAME, INT), facts);
        assertIndexAccepted(write(GENERIC, INDEX_RAW_ARRAY, INT, NIL), facts);
        assertIndexAccepted(write(GENERIC, INDEX_RAW_DICTIONARY, STRING, INT), facts);
        assertIndexAccepted(write(GENERIC, INDEX_STRING_INT_DICTIONARY, STRING, INT), facts);
        assertIndexRejected(write(GENERIC, INDEX_STRING_INT_DICTIONARY, STRING, FLOAT), facts, "value");
        assertIndexRejected(write(GENERIC, VARIANT, INT, INT), facts, "receiver");
        assertIndexRejected(write(GENERIC, VECTOR2, INT, FLOAT), facts, "receiver");
        assertIndexRejected(write(GENERIC, PACKED_INT32_ARRAY, INT, INT), facts, "receiver");
    }

    @Test
    default void admitsKeyedStoresOnlyOnObjectAndDictionary() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(write(KEYED, INDEX_NODE, STRING, INT), facts);
        assertIndexAccepted(write(KEYED, INDEX_RAW_DICTIONARY, INT, NIL), facts);
        assertIndexAccepted(write(KEYED, INDEX_STRING_INT_DICTIONARY, STRING, INT), facts);
        assertIndexRejected(write(KEYED, INDEX_STRING_INT_DICTIONARY, STRING_NAME, INT), facts, "key");
        assertIndexRejected(write(KEYED, INDEX_STRING_INT_DICTIONARY, STRING, FLOAT), facts, "value");
        assertIndexRejected(write(KEYED, INDEX_RAW_ARRAY, INT, INT), facts, "receiver");
        assertIndexRejected(write(KEYED, VARIANT, STRING, INT), facts, "receiver");
        assertIndexRejected(write(KEYED, PACKED_INT32_ARRAY, INT, INT), facts, "receiver");
    }

    @Test
    default void admitsNamedStoresWithExactSsaNamesAndNoValueWriteback() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(write(NAMED, INDEX_NODE, STRING_NAME, INT), facts);
        assertIndexAccepted(write(NAMED, INDEX_RAW_DICTIONARY, STRING_NAME, NIL), facts);
        assertIndexAccepted(write(NAMED, INDEX_NAMED_INT_DICTIONARY, STRING_NAME, INT), facts);
        assertIndexRejected(write(NAMED, INDEX_RAW_DICTIONARY, STRING, INT), facts, "name");
        assertIndexRejected(write(NAMED, INDEX_STRING_INT_DICTIONARY, STRING_NAME, INT), facts);
        assertIndexRejected(write(NAMED, INDEX_NAMED_INT_DICTIONARY, STRING_NAME, FLOAT), facts, "value");
        assertIndexRejected(write(NAMED, VARIANT, STRING_NAME, INT), facts, "receiver");
        assertIndexRejected(write(NAMED, VECTOR2, STRING_NAME, FLOAT), facts, "receiver");
        assertIndexRejected(write(NAMED, PACKED_INT32_ARRAY, STRING_NAME, INT), facts, "receiver");
    }

    @Test
    default void admitsIndexedStoresWithExactIndicesAndElementTypes() throws IOException {
        var facts = indexFacts();
        assertIndexAccepted(write(INDEXED, INDEX_RAW_ARRAY, INT, NIL), facts);
        assertIndexAccepted(write(INDEXED, INDEX_INT_ARRAY, INT, INT), facts);
        assertIndexAccepted(write(INDEXED, INDEX_RAW_DICTIONARY, INT, STRING), facts);
        assertIndexAccepted(write(INDEXED, INDEX_INT_FLOAT_DICTIONARY, INT, FLOAT), facts);
        assertIndexRejected(write(INDEXED, INDEX_RAW_ARRAY, FLOAT, INT), facts, "index");
        assertIndexRejected(write(INDEXED, INDEX_INT_ARRAY, INT, FLOAT), facts, "value");
        assertIndexRejected(write(INDEXED, INDEX_STRING_INT_DICTIONARY, INT, INT), facts);
        assertIndexRejected(write(INDEXED, INDEX_INT_FLOAT_DICTIONARY, INT, INT), facts, "value");
        assertIndexRejected(write(INDEXED, VARIANT, INT, INT), facts, "receiver");
        assertIndexRejected(write(INDEXED, VECTOR2, INT, FLOAT), facts, "receiver");
        assertIndexRejected(write(INDEXED, STRING, INT, STRING), facts, "receiver");
    }

    @ParameterizedTest(name = "{0} indexes {1}")
    @MethodSource("gd.script.gdcc.hir.HirIndexAdmissionCases#packedIndexShapes")
    default void admitsPackedIndexedReadsAndStoresInTheirKnownFamily(GdPackedArrayType packed, GdType element) {
        var facts = HirInstructionFacts.empty();
        var wrong = element == INT ? FLOAT : INT;
        assertIndexAccepted(read(INDEXED, packed, INT, element), facts);
        assertIndexAccepted(read(INDEXED, packed, INT, VARIANT), facts);
        assertIndexAccepted(write(INDEXED, packed, INT, element), facts);
        assertIndexRejected(read(INDEXED, packed, INT, wrong), facts, "result");
        assertIndexRejected(write(INDEXED, packed, INT, wrong), facts, "value");
    }

    static Stream<Arguments> packedIndexShapes() {
        return Stream.of(Arguments.of(PACKED_BYTE_ARRAY, INT), Arguments.of(PACKED_INT32_ARRAY, INT),
                Arguments.of(PACKED_INT64_ARRAY, INT), Arguments.of(PACKED_FLOAT32_ARRAY, FLOAT),
                Arguments.of(PACKED_FLOAT64_ARRAY, FLOAT), Arguments.of(PACKED_STRING_ARRAY, STRING),
                Arguments.of(PACKED_VECTOR2_ARRAY, VECTOR2), Arguments.of(PACKED_VECTOR3_ARRAY, VECTOR3),
                Arguments.of(PACKED_VECTOR4_ARRAY, VECTOR4), Arguments.of(PACKED_COLOR_ARRAY, COLOR));
    }

    @ParameterizedTest
    @EnumSource(IndexAddress.class)
    default void publishesTheReadResultAndKeepsTheOriginalReceiverAfterAStore(IndexAddress address) {
        var fixture = indexFixture(INT, INDEX_RAW_DICTIONARY, address.witnessKey(), INT);
        var body = fixture.builder();
        var receiver = fixture.inputs().getFirst();
        var key = fixture.inputs().get(1);
        var result = new HirDef(body.allocateValue("read"), VARIANT);
        var store = address.store(receiver, key, fixture.inputs().getLast());
        var load = address.load(result, receiver, key);
        var narrowed = new HirDef(body.allocateValue("narrowed"), INT);
        var unpack = new UnpackVariantInsn<>(narrowed, new HirUse(result.id()));
        body.appendInstruction(fixture.entry(), store);
        body.appendInstruction(fixture.entry(), load);
        body.appendInstruction(fixture.entry(), unpack);
        body.setTerminator(fixture.entry(), new ReturnInsn<>(new HirUse(narrowed.id())));

        var function = body.finish();
        var block = function.blocks().getFirst();
        assertTrue(function.isFrozen());
        assertSame(store, block.instructions().getFirst());
        assertNull(store.result());
        assertSame(load, block.instructions().get(1));
        assertSame(result, load.result());
        assertSame(unpack, block.instructions().getLast());
        assertNotSame(receiver.id(), result.id());
        assertSame(receiver.id(), block.parameters().getFirst().id());
    }

    @ParameterizedTest
    @EnumSource(IndexAddress.class)
    default void readsEachIndexSlotInReceiverAddressValueOrder(IndexAddress address) {
        var facts = HirInstructionFacts.empty();
        var key = address.witnessKey();
        var load = indexFixture(VOID, VARIANT, key);
        var loadReceiver = load.undefinedUse("receiver");
        var loadKey = load.undefinedUse(address.role());
        var loadResult = new HirDef(load.builder().allocateValue("read"), VARIANT);
        assertIndexRejected(new IndexCase(load, address.load(loadResult, loadReceiver, loadKey)), facts,
                ") receiver: use of undefined value 'receiver'");

        var missingAddress = indexFixture(VOID, VARIANT, key);
        var missing = missingAddress.undefinedUse(address.role());
        var otherResult = new HirDef(missingAddress.builder().allocateValue("read"), VARIANT);
        assertIndexRejected(new IndexCase(missingAddress,
                        address.load(otherResult, missingAddress.inputs().getFirst(), missing)),
                facts, ") " + address.role() + ": use of undefined value");

        for (var firstMissing = 0; firstMissing < 3; firstMissing++) {
            var store = indexFixture(VOID, INDEX_RAW_DICTIONARY, key, INT);
            var roles = List.of("receiver", address.role(), "value");
            var reads = new ArrayList<>(store.inputs());
            for (var i = firstMissing; i < roles.size(); i++) {
                reads.set(i, store.undefinedUse(roles.get(i)));
            }
            var expected = roles.get(firstMissing);
            assertIndexRejected(new IndexCase(store, address.store(reads.getFirst(), reads.get(1), reads.getLast())),
                    facts, ") " + expected + ": use of undefined value '" + expected + "'");
        }
    }

    @Test
    default void rejectsAReadFromADistinctSameNamedSsaValueDefinedLater() {
        var fixture = indexFixture(VOID, INDEX_RAW_ARRAY, INT);
        var lateIndex = new HirDef(fixture.builder().allocateValue("input1"), INT);
        var result = new HirDef(fixture.builder().allocateValue("read"), VARIANT);
        var load = INDEXED.load(result, fixture.inputs().getFirst(), new HirUse(lateIndex.id()));
        fixture.builder().appendInstruction(fixture.entry(), load);
        fixture.builder().appendInstruction(fixture.entry(), new LiteralIntInsn<>(lateIndex, 0));
        fixture.builder().setTerminator(fixture.entry(), new ReturnInsn<>(null));
        assertIndexFailure(fixture.builder(), load, HirInstructionFacts.empty(),
                ") index: value 'input1' must be defined before use");
    }

    @Test
    default void rejectsAForeignSameNamedIndexOperandBeforeInstalling() {
        var local = indexFixture(VOID, INDEX_RAW_ARRAY, INT, INT);
        var foreign = indexFixture(VOID, INDEX_RAW_ARRAY, INT, INT);
        var receiver = local.inputs().getFirst();
        var value = local.inputs().getLast();
        var invalid = INDEXED.store(receiver, foreign.inputs().get(1), value);
        var failure = assertThrows(IllegalArgumentException.class,
                () -> local.builder().appendInstruction(local.entry(), invalid));
        var message = Objects.requireNonNull(failure.getMessage());
        assertTrue(message.contains("instruction 1 index must use a value identity registered in this function"), message);
        var valid = INDEXED.store(receiver, local.inputs().get(1), value);
        assertIndexAccepted(new IndexCase(local, valid), HirInstructionFacts.empty());
    }

    private static HirInstructionFacts indexFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static IndexCase read(IndexAddress address, GdType receiver, GdType key, @Nullable GdType resultType) {
        var fixture = indexFixture(VOID, receiver, key);
        var result = resultType == null ? null : new HirDef(fixture.builder().allocateValue("read"), resultType);
        return new IndexCase(fixture, address.load(result, fixture.inputs().getFirst(), fixture.inputs().getLast()));
    }

    private static IndexCase write(IndexAddress address, GdType receiver, GdType key, GdType value) {
        var fixture = indexFixture(VOID, receiver, key, value);
        var inputs = fixture.inputs();
        return new IndexCase(fixture, address.store(inputs.getFirst(), inputs.get(1), inputs.getLast()));
    }

    private static IndexFixture indexFixture(GdType returnType, GdType... inputs) {
        var builder = new HirFunctionBuilder("indexValue", new HirFunctionSignature(List.of(inputs), returnType));
        var entry = builder.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>();
        for (var input : inputs) {
            parameters.add(new HirDef(builder.allocateValue("input" + parameters.size()), input));
        }
        builder.addBlock(entry, parameters);
        builder.setEntryBlock(entry);
        return new IndexFixture(builder, entry, parameters.stream().map(p -> new HirUse(p.id())).toList());
    }

    private static void assertIndexAccepted(IndexCase test, HirInstructionFacts facts) {
        var builder = installIndexStatement(test);
        var function = builder.finish(facts);
        assertTrue(function.isFrozen());
        var instructions = function.blocks().getFirst().instructions();
        assertEquals(1, instructions.size());
        assertSame(test.instruction(), instructions.getFirst());
    }

    private static void assertIndexRejected(IndexCase test, HirInstructionFacts facts, String... details) {
        assertIndexFailure(installIndexStatement(test), test.instruction(), facts, details);
    }

    private static HirFunctionBuilder installIndexStatement(IndexCase test) {
        var fixture = test.fixture();
        var builder = fixture.builder();
        builder.appendInstruction(fixture.entry(), test.instruction());
        builder.setTerminator(fixture.entry(), new ReturnInsn<>(null));
        return builder;
    }

    private static void assertIndexFailure(HirFunctionBuilder builder, HirInstruction<Hir> instruction,
                                           HirInstructionFacts facts, String... details) {
        var function = builder.takeEditableFunction();
        var failure = assertThrows(InvalidHirFunctionException.class, () -> function.freeze(facts));
        var message = Objects.requireNonNull(failure.getMessage());
        assertTrue(message.contains("Function 'indexValue', block 'entry'"), message);
        assertTrue(message.contains("instruction 1 (" + instruction.opcode().opcodeName() + ")"), message);
        for (var detail : details) {
            assertTrue(message.contains(detail), () -> "Missing '" + detail + "': " + message);
        }
        assertFalse(function.isFrozen());
    }

    /// @param builder the editable function with its entry parameters placed
    /// @param entry   the entry block that receives the tested access
    /// @param inputs  the entry parameter uses in declaration order
    record IndexFixture(HirFunctionBuilder builder, BlockId entry, List<HirUse> inputs) {
        HirUse undefinedUse(String name) {
            return new HirUse(builder.allocateValue(name));
        }
    }

    /// @param fixture     the function and its SSA values
    /// @param instruction the access being checked
    record IndexCase(IndexFixture fixture, HirInstruction<Hir> instruction) {
    }

    enum IndexAddress {
        GENERIC, KEYED, NAMED, INDEXED;

        String role() {
            return switch (this) {
                case GENERIC, KEYED -> "key";
                case NAMED -> "name";
                case INDEXED -> "index";
            };
        }

        GdType witnessKey() {
            return switch (this) {
                case GENERIC, KEYED -> STRING;
                case NAMED -> STRING_NAME;
                case INDEXED -> INT;
            };
        }

        HirInstruction<Hir> load(@Nullable HirDef result, HirUse receiver, HirUse key) {
            return switch (this) {
                case GENERIC -> new VariantGetInsn<>(result, receiver, key);
                case KEYED -> new VariantGetKeyedInsn<>(result, receiver, key);
                case NAMED -> new VariantGetNamedInsn<>(result, receiver, key);
                case INDEXED -> new VariantGetIndexedInsn<>(result, receiver, key);
            };
        }

        HirInstruction<Hir> store(HirUse receiver, HirUse key, HirUse value) {
            return switch (this) {
                case GENERIC -> new VariantSetInsn<>(receiver, key, value);
                case KEYED -> new VariantSetKeyedInsn<>(receiver, key, value);
                case NAMED -> new VariantSetNamedInsn<>(receiver, key, value);
                case INDEXED -> new VariantSetIndexedInsn<>(receiver, key, value);
            };
        }
    }
}
