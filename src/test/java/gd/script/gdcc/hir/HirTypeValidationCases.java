package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.hir.verify.HirVerificationView;
import gd.script.gdcc.hir.verify.HirVerifierAssertions;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdAABBType;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBasisType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdNodePathType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedNumericArrayType;
import gd.script.gdcc.type.GdPackedStringArrayType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdPlaneType;
import gd.script.gdcc.type.GdProjectionType;
import gd.script.gdcc.type.GdQuaternionType;
import gd.script.gdcc.type.GdRect2Type;
import gd.script.gdcc.type.GdRect2iType;
import gd.script.gdcc.type.GdRidType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdTransform2DType;
import gd.script.gdcc.type.GdTransform3DType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.type.GdccCoroStateType;
import gd.script.gdcc.type.GdccForRangeIterType;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

import static gd.script.gdcc.type.PrimitiveSize.SIZE_1;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_8;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_16;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_32;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_64;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

interface HirTypeValidationCases {
    @Test
    default void statelessTypesMatchAcrossIndependentInstances() {
        var types = List.<Supplier<GdType>>of(
                GdBoolType::new, GdIntType::new, GdFloatType::new, GdNilType::new, GdVariantType::new,
                GdRidType::new, GdStringType::new, GdStringNameType::new, GdNodePathType::new,
                GdAABBType::new, GdBasisType::new, GdColorType::new, GdPlaneType::new, GdProjectionType::new,
                GdQuaternionType::new, GdRect2Type::new, GdRect2iType::new,
                GdTransform2DType::new, GdTransform3DType::new);
        for (var type : types) {
            var expected = type.get();
            assertMatchingTypes(expected.getClass().getSimpleName(), expected, type.get());
        }
    }

    @Test
    default void standardVectorAndPackedTypesMatchByStructure() {
        for (var dimension : List.of(2, 3, 4)) {
            assertMatchingTypes("Vector" + dimension,
                    new GdFloatVectorType(dimension), new GdFloatVectorType(dimension));
            assertMatchingTypes("Vector" + dimension + "i",
                    new GdIntVectorType(dimension), new GdIntVectorType(dimension));
            assertMatchingTypes("PackedVector" + dimension + "Array",
                    new GdPackedVectorArrayType(new GdFloatVectorType(dimension)),
                    new GdPackedVectorArrayType(new GdFloatVectorType(dimension)));
        }
        for (var size : List.of(SIZE_8, SIZE_32, SIZE_64)) {
            assertMatchingTypes("Packed int " + size,
                    new GdPackedNumericArrayType(size, GdIntType.INT),
                    new GdPackedNumericArrayType(size, new GdIntType()));
        }
        for (var size : List.of(SIZE_32, SIZE_64)) {
            assertMatchingTypes("Packed float " + size,
                    new GdPackedNumericArrayType(size, GdFloatType.FLOAT),
                    new GdPackedNumericArrayType(size, new GdFloatType()));
        }
        assertMatchingTypes("PackedColorArray", GdPackedVectorArrayType.PACKED_COLOR_ARRAY,
                new GdPackedVectorArrayType(new GdColorType()));
        assertMatchingTypes("PackedStringArray", GdPackedStringArrayType.PACKED_STRING_ARRAY,
                new GdPackedStringArrayType());
    }

    @Test
    default void nestedTypesMatchWithExactObjectNamesAndCallableStates() {
        var expected = new GdDictionaryType(new GdObjectType("Outer__sub__Inner"), new GdSignalType(
                List.of(new GdArrayType(callable(new GdVoidType(), List.of(new GdIntType()), true)))));
        var actual = new GdDictionaryType(new GdObjectType("Outer__sub__Inner"), new GdSignalType(
                List.of(new GdArrayType(callable(new GdVoidType(), List.of(new GdIntType()), true)))));
        assertMatchingTypes("nested dictionary, array, signal and Callable", expected, actual);
        assertMatchingTypes("known empty Signal", new GdSignalType(), new GdSignalType(List.of()));
        assertMatchingTypes("unknown Callable arguments", new GdCallableType(), new GdCallableType());
        assertMatchingTypes("known empty Callable arguments",
                callable(new GdVoidType(), List.of(), false), callable(new GdVoidType(), List.of(), false));
    }

    @Test
    default void entryEdgeAndReturnRequireExactTypeEquality() {
        assertTypeFailure("entry distinguishes Nil and Variant",
                valueView(GdNilType.NIL, GdVariantType.VARIANT, new GdVoidType()), "entry", "parameter 1",
                "nil", "variant");
        assertTypeFailure("edges do not apply object subtyping",
                edgeView(new GdObjectType("Node2D"), new GdObjectType("Node")),
                "entry", "argument 1", "Object 'Node'", "Node2D");
        assertTypeFailure("returns do not normalize canonical object identity",
                valueView(new GdObjectType("Outer.Inner"), new GdObjectType("Outer.Inner"),
                        new GdObjectType("Outer__sub__Inner")), "entry", "return", "Outer.Inner", "Outer__sub__Inner");
    }

    @Test
    default void edgeMatchingDistinguishesVectorPackedAndContainerShapes() {
        assertEdgeMismatch("vector numeric family", new GdFloatVectorType(2), new GdIntVectorType(2));
        assertEdgeMismatch("vector dimension", new GdFloatVectorType(2), new GdFloatVectorType(3));
        assertEdgeMismatch("Packed numeric width",
                new GdPackedNumericArrayType(SIZE_32, new GdIntType()),
                new GdPackedNumericArrayType(SIZE_64, new GdIntType()));
        assertEdgeMismatch("Packed numeric element",
                new GdPackedNumericArrayType(SIZE_32, new GdIntType()),
                new GdPackedNumericArrayType(SIZE_32, new GdFloatType()));
        assertEdgeMismatch("Packed vector element",
                new GdPackedVectorArrayType(new GdFloatVectorType(3)),
                new GdPackedVectorArrayType(new GdColorType()));
        assertEdgeMismatch("Packed family", new GdPackedStringArrayType(),
                new GdPackedNumericArrayType(SIZE_8, new GdIntType()));
        assertEdgeMismatch("Array element", new GdArrayType(new GdIntType()), new GdArrayType(new GdFloatType()));
        assertEdgeMismatch("Dictionary key", new GdDictionaryType(new GdStringType(), new GdIntType()),
                new GdDictionaryType(new GdIntType(), new GdIntType()));
        assertEdgeMismatch("Dictionary value", new GdDictionaryType(new GdStringType(), new GdIntType()),
                new GdDictionaryType(new GdStringType(), new GdFloatType()));
    }

    @Test
    default void sameDisplayNameDoesNotHideSignalOrCallableSignatureDifferences() {
        var intType = new GdIntType();
        var floatType = new GdFloatType();
        var voidType = new GdVoidType();
        assertEdgeMismatch("Signal parameter count", new GdSignalType(List.of(intType)), new GdSignalType());
        assertEdgeMismatch("Signal parameter order",
                new GdSignalType(List.of(intType, floatType)), new GdSignalType(List.of(floatType, intType)));
        assertTypeFailure("Signal parameter type",
                edgeView(new GdSignalType(List.of(intType)), new GdSignalType(List.of(floatType))),
                "argument 1", "signal", "int", "float");
        assertEdgeMismatch("Callable return", callable(intType, List.of(), false), callable(floatType, List.of(), false));
        assertEdgeMismatch("Callable parameter count",
                callable(voidType, List.of(intType), false), callable(voidType, List.of(), false));
        assertEdgeMismatch("Callable parameter order",
                callable(voidType, List.of(intType, floatType), false),
                callable(voidType, List.of(floatType, intType), false));
        assertTypeFailure("Callable native flag",
                edgeView(callable(voidType, List.of(intType), true), callable(voidType, List.of(intType), false)),
                "argument 1", "callable", "native=false", "native=true");
        assertTypeFailure("unknown versus known empty Callable arguments",
                edgeView(callable(voidType, null, false), callable(voidType, List.of(), false)),
                "argument 1", "callable", "unknown", "[]");
    }

    @Test
    default void nonstandardVectorsAndPackedRepresentationsAreRejected() {
        for (var dimension : List.of(1, 5)) {
            assertIllegalValue("floating vector dimension " + dimension, new GdFloatVectorType(dimension), "vector");
            assertIllegalValue("integer vector dimension " + dimension, new GdIntVectorType(dimension), "vector");
        }
        for (var size : List.of(SIZE_1, SIZE_16)) {
            assertIllegalValue("Packed integer width " + size, new GdPackedNumericArrayType(size, new GdIntType()),
                    "Packed numeric width " + size.toInt());
        }
        for (var size : List.of(SIZE_1, SIZE_8, SIZE_16)) {
            assertIllegalValue("Packed float width " + size, new GdPackedNumericArrayType(size, new GdFloatType()),
                    "Packed numeric width " + size.toInt());
        }
        // Intentionally omit the width to exercise the verifier's missing-width diagnostic.
        //noinspection DataFlowIssue
        assertIllegalValue("missing Packed width", new GdPackedNumericArrayType(null, new GdIntType()),
                "Packed numeric width", "null");
        for (var dimension : List.of(2, 3, 4)) {
            assertIllegalValue("Packed integer vector " + dimension,
                    new GdPackedVectorArrayType(new GdIntVectorType(dimension)), "Packed vector element");
        }
    }

    @Test
    default void onlyDirectFunctionAndCallableReturnsAllowVoid() {
        var voidType = new GdVoidType();
        assertMatchingTypes("Callable directly returns void", callable(voidType, List.of(), false),
                callable(new GdVoidType(), List.of(), false));
        assertIllegalValue("void in value position", voidType, "void");
        assertIllegalValue("void array element", new GdArrayType(voidType), "void");
        assertIllegalValue("void dictionary key", new GdDictionaryType(voidType, new GdIntType()), "void");
        assertIllegalValue("void dictionary value", new GdDictionaryType(new GdIntType(), voidType), "void");
        assertIllegalValue("void Signal parameter", new GdSignalType(List.of(voidType)), "void");
        assertIllegalValue("void Callable parameter",
                callable(voidType, List.of(voidType), false), "void");
        assertIllegalValue("valid return use of a type does not permit a later value use",
                new GdSignalType(List.of(callable(voidType, List.of(), false), voidType)), "Signal parameter 2", "void");
        assertIllegalValue("Callable return does not permit nested void",
                callable(new GdArrayType(voidType), List.of(), false), "void");
        assertTypeFailure("function return does not permit nested void",
                valueView(new GdIntType(), new GdIntType(), new GdArrayType(voidType)), "void");
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    default void malformedTypeMembersAreRejectedWithoutLegacyTypeRendering() {
        // These carriers accept null at runtime despite their annotations.
        assertIllegalValue("null Array element", new GdArrayType(null), "array element", "missing type");
        assertIllegalValue("null Dictionary key", new GdDictionaryType(null, new GdIntType()), "dictionary key", "missing type");
        assertIllegalValue("null Dictionary value", new GdDictionaryType(new GdIntType(), null), "dictionary value", "missing type");
        assertIllegalValue("null Object identity", new GdObjectType(null), "object", "canonical class name");
        var missingReturn = new GdCallableType();
        missingReturn.returnType = null;
        assertIllegalValue("null Callable return", missingReturn, "Callable return", "missing type");
        assertIllegalValue("null Callable argument",
                callable(new GdVoidType(), Collections.singletonList(null), false), "Callable parameter 1", "missing type");
        assertIllegalValue("blank Object identity", new GdObjectType(" \t"), "object", "canonical class name");
        HirVerifierAssertions.assertRejectsMissingValueType();
    }

    @Test
    default void rejectsDirectTypedContainerMembersAcrossAllMemberPositions() {
        var integer = new GdIntType();
        for (var member : List.of(new GdArrayType(integer),
                new GdDictionaryType(integer, new GdVariantType()))) {
            assertIllegalValue("direct typed Array element", new GdArrayType(member),
                    "array element", "nested typed container");
            assertIllegalValue("direct typed Dictionary key", new GdDictionaryType(member, integer),
                    "dictionary key", "nested typed container");
            assertIllegalValue("direct typed Dictionary value", new GdDictionaryType(integer, member),
                    "dictionary value", "nested typed container");
        }
        var integerArray = new GdArrayType(integer);
        for (var member : List.of(new GdArrayType(new GdVariantType()),
                new GdDictionaryType(new GdVariantType(), new GdVariantType()), new GdPackedStringArrayType(),
                new GdSignalType(List.of(integerArray)), callable(integerArray, List.of(integerArray), false))) {
            assertMatchingTypes("legal container leaf", new GdArrayType(member), new GdArrayType(member));
            assertMatchingTypes("legal dictionary leaves",
                    new GdDictionaryType(member, member), new GdDictionaryType(member, member));
        }
    }

    @Test
    default void directNestedTypedContainersFailPublicFreezeAndModulePublication() throws Exception {
        var nested = new GdArrayType(new GdArrayType(new GdIntType()));
        var function = HirFunction.create("nested", new HirFunctionSignature(List.of(nested), new GdVoidType()));
        var block = function.allocateBlock("entry");
        function.addBlock(block, List.of(new HirDef(function.allocateValue("input"), nested)));
        function.setEntryBlock(block);
        function.setTerminator(block, new ReturnInsn<>(null));
        assertDiagnostic("public freeze", assertThrows(InvalidHirFunctionException.class, function::freeze).getMessage(),
                "nested", "signature parameter 1", "array element", "nested typed container");

        var facts = HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
        var builder = new HirModuleBuilder("nested_module");
        var property = new HirProperty("payload", nested, false, List.of(), null, null, null);
        builder.addClass(new HirClass("Owner", "Object", false, false, null, null,
                List.of(), List.of(), List.of(property), List.of()));
        assertDiagnostic("module publication",
                assertThrows(InvalidHirModuleException.class, () -> builder.finish(facts)).getMessage(),
                "nested_module", "Owner", "payload", "array element", "nested typed container");
    }

    @Test
    default void sharedTypeSubtreesPassButCallableArrayCyclesDoNotOverflow() {
        var shared = callable(new GdVoidType(), List.of(new GdIntType()), false);
        var expected = new GdDictionaryType(shared, new GdSignalType(List.of(new GdArrayType(shared))));
        var actual = new GdDictionaryType(callable(new GdVoidType(), List.of(new GdIntType()), false),
                new GdSignalType(List.of(new GdArrayType(callable(new GdVoidType(), List.of(new GdIntType()), false)))));
        assertMatchingTypes("shared Callable left and unshared Callable right", expected, actual);

        var cycle = new GdCallableType();
        cycle.returnType = new GdArrayType(cycle);
        assertIllegalValue("Callable returns an Array of itself", cycle, "cycle", "callable", "array");

        var argumentCycle = new GdCallableType();
        argumentCycle.arguments = List.of(argumentCycle);
        assertIllegalValue("Callable accepts itself", argumentCycle, "cycle", "Callable parameter 1");
    }

    @Test
    default void sharedTypeMismatchReportsCompactDistinguishableTypes() {
        var sent = repeatedDictionary(new GdFloatType());
        var received = repeatedDictionary(new GdIntType());
        var message = assertTypeFailure("mismatched leaves in shared dictionaries", edgeView(sent, received),
                "entry", "argument 1", "dictionary", "expected", "int", "float");
        assertTrue(message.length() <= 8_192, () -> "Shared type diagnostic expanded to " + message.length() + " characters");
    }

    @Test
    default void deepIndependentTypeGraphsMatchButDifferentLeavesAreDiagnosed() {
        var intArray = deepArrayAndSignal(new GdIntType());
        assertMatchingTypes("independent deep Array and Signal graphs", intArray, deepArrayAndSignal(new GdIntType()));
        assertTypeFailure("deep Array leaf mismatch", edgeView(deepArrayAndSignal(new GdFloatType()), intArray),
                "entry", "argument 1", "expected", "int", "float");
    }

    @Test
    default void deepIllegalMembersAndCyclesAreRejectedAsTypeErrors() {
        assertIllegalValue("deep compiler-only Array element", deepArrayAndSignal(GdccCoroStateType.CORO_STATE), "compiler-only");

        var cycle = new GdCallableType();
        cycle.returnType = deepArrayAndSignal(cycle);
        assertIllegalValue("deep Array path back to Callable", cycle, "cycle", "callable");
    }

    @Test
    default void checksMemberGraphsBeforeRejectingTheirDirectNesting() {
        var cycle = new GdCallableType();
        cycle.returnType = new GdArrayType(new GdArrayType(cycle));
        assertIllegalValue("cycle through directly nested Arrays", cycle, "cycle", "callable");
        // Intentionally omit the inner element to check that its diagnostic comes first.
        //noinspection DataFlowIssue
        assertIllegalValue("missing child in a directly nested Array", new GdArrayType(new GdArrayType(null)),
                "array element array element", "missing type");
    }

    @Test
    default void compilerOnlyTypesAreRejectedEvenWithoutAConstructingInstruction() {
        var iterator = GdccForRangeIterType.FOR_RANGE_ITER;
        var state = GdccCoroStateType.CORO_STATE;
        for (var illegal : List.of(iterator, state,
                new GdSignalType(List.of(state)),
                new GdDictionaryType(iterator, new GdIntType()),
                new GdDictionaryType(new GdIntType(), state),
                callable(new GdVoidType(), List.of(new GdArrayType(iterator)), false),
                callable(new GdArrayType(state), List.of(), false))) {
            assertIllegalValue("compiler-only value or member", illegal, "compiler");
        }
        var nestedState = new GdArrayType(state);
        var returnArgument = valueView(nestedState, nestedState, nestedState);
        assertTypeFailure("returning an input does not bypass the type gate", returnArgument, "compiler", "parameter 1");
    }

    @Test
    default void typeGraphsAreCheckedAtBlockParametersAndInstructionResults() {
        var valid = new GdIntType();
        var illegal = new GdArrayType(GdccCoroStateType.CORO_STATE);
        assertTypeFailure("invalid block parameter type graph",
                valueView(valid, illegal, new GdVoidType()), "entry", "parameter 1", "compiler", "array element");

        var builder = new HirFunctionBuilder("resultTypes", new HirFunctionSignature(List.of(), new GdVoidType()));
        var entry = builder.allocateBlock("entry");
        builder.addBlock(entry, List.of());
        builder.setEntryBlock(entry);
        var result = new HirDef(builder.allocateValue("result"), illegal);
        builder.appendInstruction(entry, new LiteralIntInsn<>(result, 1));
        builder.setTerminator(entry, new ReturnInsn<>(null));
        assertTypeFailure("invalid result type graph", builder.verificationView(),
                "entry", "instruction 1", "result", "compiler", "array element");
    }

    private static GdType repeatedDictionary(GdType leaf) {
        // Each layer adds one node but has two links to the previous node.
        var type = leaf;
        for (var layer = 0; layer < 9; layer++) {
            var member = new GdSignalType(List.of(type));
            type = new GdDictionaryType(member, member);
        }
        return type;
    }

    private static GdType deepArrayAndSignal(GdType leaf) {
        var type = leaf;
        for (var layer = 0; layer < 6_000; layer++) {
            type = new GdArrayType(new GdSignalType(List.of(type)));
        }
        return type;
    }

    private static GdCallableType callable(GdType returnType, List<GdType> arguments, boolean isNative) {
        var type = new GdCallableType();
        type.returnType = returnType;
        type.arguments = arguments;
        type.nativeCallable = isNative;
        return type;
    }

    private static HirVerificationView valueView(GdType signatureParameter, GdType entryParameter, GdType returnType) {
        var builder = new HirFunctionBuilder("valueTypes", new HirFunctionSignature(List.of(signatureParameter), returnType));
        var entry = builder.allocateBlock("entry");
        var value = new HirDef(builder.allocateValue("input"), entryParameter);
        builder.addBlock(entry, List.of(value));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(returnType instanceof GdVoidType ? null : new HirUse(value.id())));
        return builder.verificationView();
    }

    private static HirVerificationView edgeView(GdType sentType, GdType receivedType) {
        var signature = new HirFunctionSignature(List.of(sentType), new GdVoidType());
        var builder = new HirFunctionBuilder("edgeTypes", signature);
        var entry = builder.allocateBlock("entry");
        var target = builder.allocateBlock("target");
        var sent = new HirDef(builder.allocateValue("sent"), sentType);
        var received = new HirDef(builder.allocateValue("received"), receivedType);
        builder.addBlock(entry, List.of(sent));
        builder.addBlock(target, List.of(received));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new GotoInsn<>(new HirEdge(target, List.of(new HirUse(sent.id())))));
        builder.setTerminator(target, new ReturnInsn<>(null));
        return builder.verificationView();
    }

    private static void assertMatchingTypes(String label, GdType expected, GdType actual) {
        assertDoesNotThrow(() -> {
            HirVerifierAssertions.validateStructure(valueView(expected, actual, expected));
            HirVerifierAssertions.validateStructure(edgeView(actual, expected));
        }, label);
    }

    private static void assertEdgeMismatch(String label, GdType sent, GdType received) {
        assertTypeFailure(label, edgeView(sent, received), "entry", "argument 1");
    }

    private static void assertIllegalValue(String label, GdType type, String... fragments) {
        var message = assertTypeFailure(label, valueView(type, type, new GdVoidType()), fragments);
        assertDiagnostic(label, message, "signature parameter 1");
    }

    private static String assertTypeFailure(String label, HirVerificationView view, String... fragments) {
        var failure = assertThrows(InvalidHirFunctionException.class,
                () -> HirVerifierAssertions.validateStructure(view), label);
        var message = failure.getMessage();
        assertDiagnostic(label, message, view.name());
        assertDiagnostic(label, message, fragments);
        return message;
    }

    private static void assertDiagnostic(String label, String message, String... fragments) {
        var diagnostic = message.toLowerCase(Locale.ROOT);
        for (var fragment : fragments) {
            assertTrue(diagnostic.contains(fragment.toLowerCase(Locale.ROOT)),
                    () -> label + " (expected " + fragment + "): " + message);
        }
    }
}
