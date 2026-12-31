package gd.script.gdcc.hir;

import gd.script.gdcc.hir.verify.HirTypeVerifier;
import static org.junit.jupiter.api.Assertions.assertFalse;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.verify.HirVerificationView;
import gd.script.gdcc.hir.verify.HirVerifierAssertions;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ReturnInsn;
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
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.function.Supplier;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.ownership;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_32;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_64;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_8;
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
    default void differingDimensionsObjectNamesAndCallableStatesDoNotMatch() {
        assertFalse(HirTypeVerifier.sameShape(new GdFloatVectorType(2), new GdFloatVectorType(3)));
        assertFalse(HirTypeVerifier.sameShape(new GdObjectType("Outer__sub__Inner"), new GdObjectType("Inner")));
        assertFalse(HirTypeVerifier.sameShape(new GdCallableType(), callable(new GdVoidType(), List.of(), false)));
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
    default void deepIndependentTypeGraphsAreAccepted() {
        var intArray = deepArrayAndSignal(new GdIntType());
        assertMatchingTypes("independent deep Array and Signal graphs", intArray, deepArrayAndSignal(new GdIntType()));
    }

    @Test
    default void deepIllegalMembersAndCyclesAreRejectedAsTypeErrors() {

        var cycle = new GdCallableType();
        cycle.returnType = deepArrayAndSignal(cycle);
        assertIllegalValue("deep Array path back to Callable", cycle, "cycle", "callable");
    }

    @Test
    default void checksMemberGraphsInsideNestedContainers() {
        var cycle = new GdCallableType();
        cycle.returnType = new GdArrayType(new GdArrayType(cycle));
        assertIllegalValue("cycle through directly nested Arrays", cycle, "cycle", "callable");
        // Intentionally omit the inner element to check that its diagnostic comes first.
        //noinspection DataFlowIssue
        assertIllegalValue("missing child in a directly nested Array", new GdArrayType(new GdArrayType(null)),
                "array element array element", "missing type");
    }


    @Test
    default void typeGraphsAreCheckedAtBlockParametersAndInstructionResults() {
        var valid = new GdIntType();
        //noinspection DataFlowIssue
        var illegal = new GdArrayType(null);
        assertTypeFailure("invalid block parameter type graph",
                valueView(valid, illegal, new GdVoidType()), "entry", "parameter 1", "missing type", "array element");

        var builder = new HirFunctionBuilder("resultTypes", new HirFunctionSignature(List.of(),
                List.of(), new GdVoidType(), null));
        var entry = builder.allocateBlock("entry");
        builder.addBlock(entry, List.of());
        builder.setEntryBlock(entry);
        var result = new HirDef(builder.allocateValue("result"), illegal, OWNED);
        builder.appendInstruction(entry, new LiteralIntInsn<>(result, 1));
        builder.setTerminator(entry, new ReturnInsn<>(null));
        assertTypeFailure("invalid result type graph", builder.verificationView(),
                "entry", "instruction 1", "result", "missing type", "array element");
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
        var builder = new HirFunctionBuilder("valueTypes", new HirFunctionSignature(List.of(signatureParameter),
                List.of(Objects.requireNonNull(ownership(signatureParameter))), returnType, ownership(returnType)));
        var entry = builder.allocateBlock("entry");
        var value = new HirDef(builder.allocateValue("input"), entryParameter, Objects.requireNonNull(ownership(entryParameter)));
        builder.addBlock(entry, List.of(value));
        builder.setEntryBlock(entry);
        builder.setTerminator(entry, new ReturnInsn<>(returnType instanceof GdVoidType ? null : new HirUse(value.id())));
        return builder.verificationView();
    }


    private static void assertMatchingTypes(String label, GdType expected, GdType actual) {
        assertTrue(HirTypeVerifier.sameShape(expected, actual), label);
        assertDoesNotThrow(() -> HirVerifierAssertions.validateStructure(valueView(expected, actual, expected)), label);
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
