package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralBoolInsn;
import gd.script.gdcc.insn.LiteralFloatInsn;
import gd.script.gdcc.insn.LiteralNilInsn;
import gd.script.gdcc.insn.LiteralNodePathInsn;
import gd.script.gdcc.insn.LiteralNullInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdNodePathType.NODE_PATH;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

interface HirLiteralOperatorGuardCases {
    @Test
    default void freezesExactLiteralDefinitionsAndPreservesRuntimePayloads() {
        var fixture = body("literalResults");
        var bool = fixture.define("bool", BOOL);
        var floating = fixture.define("float", FLOAT);
        var string = fixture.define("string", STRING);
        var name = fixture.define("name", STRING_NAME);
        var path = fixture.define("path", NODE_PATH);
        var object = fixture.define("object", new GdObjectType("Node"));
        var nil = fixture.define("nil", NIL);
        var variant = fixture.define("variant", VARIANT);
        var instructions = List.<HirInstruction<Hir>>of(
                new LiteralBoolInsn<>(bool, true),
                new LiteralFloatInsn<>(floating, -0.0),
                new LiteralStringInsn<>(string, "null"),
                new LiteralStringNameInsn<>(name, "&\"display\""),
                new LiteralNodePathInsn<>(path, "^\"child\""),
                new LiteralNullInsn<>(object),
                new LiteralNilInsn<>(nil),
                new LiteralNilInsn<>(variant));

        var verified = assertFrozen(fixture, HirInstructionFacts.empty(), instructions);
        assertEquals(List.of(bool, floating, string, name, path, object, nil, variant),
                verified.instructions().stream().map(HirInstruction::result).toList());
    }

    @ParameterizedTest
    @EnumSource(names = {"LITERAL_BOOL", "LITERAL_FLOAT", "LITERAL_STRING", "LITERAL_STRING_NAME",
            "LITERAL_NODE_PATH", "LITERAL_NULL", "LITERAL_NIL"})
    default void rejectsWrongLiteralResultTypes(GdInstruction opcode) {
        var fixture = body("wrongLiteralResult");
        HirInstruction<Hir> instruction = switch (opcode) {
            case LITERAL_BOOL -> new LiteralBoolInsn<>(fixture.define("result", INT), true);
            case LITERAL_FLOAT -> new LiteralFloatInsn<>(fixture.define("result", INT), 1.5);
            case LITERAL_STRING -> new LiteralStringInsn<>(fixture.define("result", STRING_NAME), "label");
            case LITERAL_STRING_NAME -> new LiteralStringNameInsn<>(fixture.define("result", STRING), "label");
            case LITERAL_NODE_PATH -> new LiteralNodePathInsn<>(fixture.define("result", STRING), "child");
            case LITERAL_NULL -> new LiteralNullInsn<>(fixture.define("result", VARIANT));
            case LITERAL_NIL -> new LiteralNilInsn<>(fixture.define("result", new GdObjectType("Node")));
            default -> throw new AssertionError(opcode);
        };

        assertRejected(fixture, HirInstructionFacts.empty(), instruction,
                opcode.name(), "result", "expected");
    }

    @Test
    default void rejectsLiteralWithoutDefinition() {
        assertRejected(body("literalMissingResult"), HirInstructionFacts.empty(), new LiteralBoolInsn<>(null, true),
                "literal_bool", "result", "none");
    }

    @Test
    default void freezesStaticUnaryAndBinaryOperatorsWithRegistryMetadata() throws IOException {
        var fixture = body("staticOperators", BOOL, INT, INT);
        var flag = fixture.inputs().getFirst();
        var left = fixture.inputs().get(1);
        var right = fixture.inputs().get(2);
        assertFrozen(fixture, operatorFacts(), List.of(
                new UnaryOpInsn<>(fixture.define("not", BOOL), GodotOperator.NOT, flag),
                new UnaryOpInsn<>(fixture.define("negate", INT), GodotOperator.NEGATE, left),
                new BinaryOpInsn<>(fixture.define("sum", INT), GodotOperator.ADD, left, right)));
    }

    @Test
    default void freezesVariantOperatorsWithEitherSideDynamicAndAConcreteResult() {
        var fixture = body("dynamicOperators", VARIANT, INT, NIL);
        var variant = fixture.inputs().getFirst();
        var number = fixture.inputs().get(1);
        var nil = fixture.inputs().get(2);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("variantSum", VARIANT), GodotOperator.ADD, variant, number),
                new BinaryOpInsn<>(fixture.define("reverseSum", VARIANT), GodotOperator.ADD, number, variant),
                new BinaryOpInsn<>(fixture.define("contains", BOOL), GodotOperator.IN, variant, number),
                new BinaryOpInsn<>(fixture.define("variantNilEqual", BOOL), GodotOperator.EQUAL, nil, variant)));
    }

    @Test
    default void freezesNilAndObjectEqualitySpecializationsWithoutMetadata() {
        var fixture = body("staticEquality", NIL, INT, new GdObjectType("Node"), new GdObjectType("Object"));
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("nilEqual", BOOL), GodotOperator.EQUAL,
                        fixture.inputs().getFirst(), fixture.inputs().get(1)),
                new BinaryOpInsn<>(fixture.define("nilObjectEqual", BOOL), GodotOperator.EQUAL,
                        fixture.inputs().getFirst(), fixture.inputs().get(2)),
                new BinaryOpInsn<>(fixture.define("objectNotEqual", BOOL), GodotOperator.NOT_EQUAL,
                        fixture.inputs().get(2), fixture.inputs().get(3))));
    }

    @Test
    default void rejectsOrderedComparisonsInTheEqualityOnlySpecializations() {
        var nil = body("orderedNil", NIL, INT);
        assertRejected(nil, HirInstructionFacts.empty(), new BinaryOpInsn<>(nil.define("result", BOOL),
                GodotOperator.LESS, nil.inputs().getFirst(), nil.inputs().get(1)),
                "binary_op", "unsupported static signature", "LESS", "nil");

        var object = body("orderedObjects", new GdObjectType("Node"), new GdObjectType("Object"));
        assertRejected(object, HirInstructionFacts.empty(), new BinaryOpInsn<>(object.define("result", BOOL),
                GodotOperator.LESS, object.inputs().getFirst(), object.inputs().get(1)),
                "binary_op", "unsupported static signature", "LESS", "object");
    }

    @Test
    default void rejectsWrongArityEvenWhenAnOperandIsVariant() throws IOException {
        var facts = operatorFacts();
        var unary = body("binaryOperatorInUnaryInstruction", INT);
        assertRejected(unary, facts,
                new UnaryOpInsn<>(unary.define("result", INT), GodotOperator.ADD, unary.inputs().getFirst()),
                "unary_op", "expected a unary operator", "got binary operator ADD");

        var binary = body("unaryOperatorInBinaryInstruction", VARIANT, INT);
        assertRejected(binary, facts, new BinaryOpInsn<>(binary.define("result", VARIANT), GodotOperator.NOT,
                binary.inputs().getFirst(), binary.inputs().get(1)),
                "binary_op", "expected a binary operator", "got unary operator NOT");
    }

    @Test
    default void rejectsUnaryVariantInputWithoutAUnaryEvaluator() throws IOException {
        var fixture = body("unaryVariant", VARIANT);
        assertRejected(fixture, operatorFacts(),
                new UnaryOpInsn<>(fixture.define("result", BOOL), GodotOperator.NOT, fixture.inputs().getFirst()),
                "unary_op", "unary operator NOT", "no Variant evaluator");
    }

    @Test
    default void rejectsWrongStaticResultInsteadOfCoercingIt() throws IOException {
        var fixture = body("wrongStaticResult", INT, INT);
        assertRejected(fixture, operatorFacts(),
                new BinaryOpInsn<>(fixture.define("result", FLOAT), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1)),
                "binary_op", "result", "int", "float");
    }

    @Test
    default void checksOrderedStaticMetadataWithoutTryingTheReverseSignature() throws IOException {
        var facts = operatorFacts();
        var array = new GdArrayType(VARIANT);
        var forward = body("orderedMembership", INT, array);
        assertFrozen(forward, facts, List.of(new BinaryOpInsn<>(forward.define("result", BOOL), GodotOperator.IN,
                forward.inputs().getFirst(), forward.inputs().get(1))));

        var reverse = body("reversedMembership", array, INT);
        assertRejected(reverse, facts, new BinaryOpInsn<>(reverse.define("result", BOOL), GodotOperator.IN,
                reverse.inputs().getFirst(), reverse.inputs().get(1)),
                "binary_op", "unsupported static signature for binary operator IN", "Array", "and int");
    }

    @Test
    default void staticMetadataOperatorRejectsBrokenCanonicalObjectOperandChain() throws IOException {
        var facts = operatorFacts();
        var object = new GdObjectType("Object");
        var valid = body("orderedObjectOperand", BOOL, object);
        assertFrozen(valid, facts, List.of(new BinaryOpInsn<>(valid.define("result", BOOL), GodotOperator.OR,
                valid.inputs().getFirst(), valid.inputs().get(1))));

        var broken = body("brokenObjectOperand", BOOL, object);
        assertRejected(broken, withBrokenObjectRoot(facts),
                new BinaryOpInsn<>(broken.define("result", BOOL), GodotOperator.OR,
                        broken.inputs().getFirst(), broken.inputs().get(1)),
                "binary_op", "right operand", "Object 'Object' has no known canonical class chain");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    default void staticTypedMetadataChecksTheObjectChainInAnArrayResult(boolean knownParent) {
        var result = new GdArrayType(new GdObjectType("Dangling"));
        var fixture = body("staticObjectArrayResult", new GdArrayType(VARIANT), new GdArrayType(VARIANT));
        var facts = new TypedArrayOperatorFacts(result, Map.of("Object", "", "Dangling",
                knownParent ? "Object" : "MissingOperatorParent"));
        var addition = arrayAddition(fixture, result);
        if (knownParent) {
            assertFrozen(fixture, facts, List.of(addition));
        } else {
            assertRejected(fixture, facts, addition, "binary_op", "signature result array element",
                    "Object 'Dangling' has no known canonical class chain");
        }
    }

    @Test
    default void staticTypedMetadataKeepsBuiltinArrayLeafDespiteTextualNameCollision() {
        var result = new GdArrayType(new GdFloatVectorType(2));
        var fixture = body("staticBuiltinArrayResult", new GdArrayType(VARIANT), new GdArrayType(VARIANT));
        var facts = new TypedArrayOperatorFacts(result, Map.of());

        assertFrozen(fixture, facts, List.of(arrayAddition(fixture, result)));
    }

    @Test
    default void freezesDeclaredNilResultWithTheExistingVariantConversion() {
        var fixture = body("dynamicNilResult", VARIANT, INT);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("result", NIL), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1))));
    }

    @Test
    default void freezesTypedDynamicSourcesWhenARawArrayOrBoolResultCanBeChecked() {
        var fixture = body("checkedDynamicResults", VARIANT, new GdArrayType(INT),
                new GdDictionaryType(STRING, INT));
        var variant = fixture.inputs().getFirst();
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("rawArray", new GdArrayType(VARIANT)), GodotOperator.ADD,
                        variant, fixture.inputs().get(1)),
                new BinaryOpInsn<>(fixture.define("hasKey", BOOL), GodotOperator.IN,
                        variant, fixture.inputs().get(2))));
    }

    @Test
    default void freezesKnownObjectAndPlainCallableOperatorResults() throws IOException {
        var fixture = body("dynamicObjectAndCallable", VARIANT, VARIANT);
        var left = fixture.inputs().getFirst();
        var right = fixture.inputs().get(1);
        assertFrozen(fixture, operatorFacts(), List.of(
                new BinaryOpInsn<>(fixture.define("node", new GdObjectType("Node")), GodotOperator.ADD, left, right),
                new BinaryOpInsn<>(fixture.define("callable", new GdCallableType()), GodotOperator.ADD, left, right)));
    }

    @Test
    default void freezesTypedArrayResultAndPackableTypedArraySource() {
        var typedArray = new GdArrayType(INT);
        var fixture = body("typedDynamicArray", VARIANT, typedArray);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("result", typedArray), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1))));
    }

    @Test
    default void freezesTypedDictionaryResultFromADynamicOperator() {
        var fixture = body("typedDynamicDictionary", VARIANT, VARIANT);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("result", new GdDictionaryType(STRING, INT)), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"arguments", "return", "native"})
    default void freezesRefinedCallableResultFromADynamicOperator(String refinement) {
        var callable = new GdCallableType();
        switch (refinement) {
            case "arguments" -> callable.arguments = List.of(INT);
            case "return" -> callable.returnType = INT;
            case "native" -> callable.nativeCallable = true;
            default -> throw new AssertionError(refinement);
        }
        var fixture = body("refinedDynamicCallable", VARIANT, VARIANT);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("result", callable), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1))));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    default void freezesDeclaredSignalResultFromADynamicOperator(boolean hasParameter) {
        var signal = new GdSignalType(hasParameter ? List.of(INT) : List.of());
        var fixture = body("declaredDynamicSignal", VARIANT, VARIANT);
        assertFrozen(fixture, HirInstructionFacts.empty(), List.of(
                new BinaryOpInsn<>(fixture.define("result", signal), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1))));
    }

    @Test
    default void rejectsDynamicObjectResultWithoutAKnownTargetClass() throws IOException {
        var fixture = body("unresolvedDynamicObject", VARIANT, VARIANT);
        assertRejected(fixture, operatorFacts(),
                new BinaryOpInsn<>(fixture.define("result", new GdObjectType("MissingOperatorResultClass")),
                        GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1)),
                "binary_op", "cannot unpack Variant result as Object 'MissingOperatorResultClass'");
    }

    @Test
    default void rejectsDynamicOperandThatIsLegalHirButHasNoPackingRoute() throws IOException {
        var nodeArray = new GdArrayType(new GdObjectType("Node"));
        var noClassFacts = HirInstructionFacts.empty();
        assertFrozen(body("nodeArrayWithoutMaterialization", nodeArray), noClassFacts, List.of());

        var positive = body("dynamicOperandPackable", VARIANT, nodeArray);
        assertFrozen(positive, operatorFacts(), List.of(
                new BinaryOpInsn<>(positive.define("result", VARIANT), GodotOperator.ADD,
                        positive.inputs().getFirst(), positive.inputs().get(1))));

        var fixture = body("dynamicOperandNotPackable", VARIANT, nodeArray);
        assertRejected(fixture, noClassFacts,
                new BinaryOpInsn<>(fixture.define("result", VARIANT), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1)),
                "binary_op", "cannot pack right operand of type Array[Object 'Node'] as Variant");
    }

    @Test
    default void rejectsDynamicTypedArrayResultWithoutAProvenObjectLeaf() throws IOException {
        var nodeArray = new GdArrayType(new GdObjectType("Node"));
        var positive = body("dynamicTypedArrayResult", VARIANT, VARIANT);
        assertFrozen(positive, operatorFacts(), List.of(
                new BinaryOpInsn<>(positive.define("result", nodeArray), GodotOperator.ADD,
                        positive.inputs().getFirst(), positive.inputs().get(1))));

        var fixture = body("dynamicTypedArrayResultWithoutClassFacts", VARIANT, VARIANT);
        assertRejected(fixture, HirInstructionFacts.empty(),
                new BinaryOpInsn<>(fixture.define("result", nodeArray), GodotOperator.ADD,
                        fixture.inputs().getFirst(), fixture.inputs().get(1)),
                "binary_op", "cannot unpack Variant result as Array[Object 'Node']");
    }

    @Test
    default void freezesOrderedMarkersAndGuardsAsOrdinaryInstructionsWithoutResults() {
        var fixture = body("orderedGuards", BOOL, STRING, new GdObjectType("Node"));
        var condition = fixture.inputs().getFirst();
        var instructions = List.<HirInstruction<Hir>>of(
                new LineNumberInsn<>(42),
                new NopInsn<>(),
                new AssertInsn<>(condition, null),
                new AssertInsn<>(condition, fixture.inputs().get(1)),
                new AssertObjectLiveInsn<>(fixture.inputs().get(2)));
        var block = assertFrozen(fixture, HirInstructionFacts.empty(), instructions);

        for (var instruction : block.instructions()) {
            assertNull(instruction.result());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    default void rejectsNonPositiveLineMetadata(int line) {
        assertRejected(body("badLine"), HirInstructionFacts.empty(), new LineNumberInsn<>(line),
                "line_number", "positive");
    }

    @Test
    default void rejectsAssertConditionThatRequiresTruthinessConversion() {
        var fixture = body("badAssertCondition", INT);
        assertRejected(fixture, HirInstructionFacts.empty(), new AssertInsn<>(fixture.inputs().getFirst(), null),
                "assert", "condition", "bool", "int");
    }

    @Test
    default void rejectsAssertMessageThatRequiresConversionToString() {
        var fixture = body("badAssertMessage", BOOL, STRING_NAME);
        assertRejected(fixture, HirInstructionFacts.empty(),
                new AssertInsn<>(fixture.inputs().getFirst(), fixture.inputs().get(1)),
                "assert", "message", "String", "StringName");
    }

    @Test
    default void rejectsLiveGuardOnVariantWithoutAnObjectType() {
        var fixture = body("badLiveGuard", VARIANT);
        assertRejected(fixture, HirInstructionFacts.empty(), new AssertObjectLiveInsn<>(fixture.inputs().getFirst()),
                "assert_object_live", "object", "variant");
    }

    private static HirInstructionFacts operatorFacts() throws IOException {
        return HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()));
    }

    private static BinaryOpInsn<Hir> arrayAddition(BodyFixture fixture, GdArrayType result) {
        return new BinaryOpInsn<>(fixture.define("result", result), GodotOperator.ADD,
                fixture.inputs().getFirst(), fixture.inputs().get(1));
    }

    private static HirInstructionFacts withBrokenObjectRoot(HirInstructionFacts facts) {
        return new HirInstructionFacts() {
            @Override
            public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
                return facts.isAmbiguousTypeName(canonicalName);
            }

            @Override
            public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
                return canonicalName.equals("Object") ? "MissingOperatorParent" : facts.findObjectSuperclass(canonicalName);
            }

            @Override
            public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
                return facts.resolveUnaryOperatorReturnType(op, operand);
            }

            @Override
            public @Nullable GdType resolveBinaryOperatorReturnType(
                    @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
                return facts.resolveBinaryOperatorReturnType(op, left, right);
            }
        };
    }

    /// Supplies an already typed Array operator signature without resolving any type text.
    ///
    /// @param result the typed result of adding two arrays
    /// @param objectParents the known canonical parent names
    record TypedArrayOperatorFacts(GdArrayType result, Map<String, String> objectParents) implements HirInstructionFacts {
        @Override
        public boolean isAmbiguousTypeName(@NotNull String canonicalName) {
            return canonicalName.equals("Vector2");
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String canonicalName) {
            return objectParents.get(canonicalName);
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator op, @NotNull GdType operand) {
            return null;
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(
                @NotNull GodotOperator op, @NotNull GdType left, @NotNull GdType right) {
            return op == GodotOperator.ADD && left instanceof GdArrayType && right instanceof GdArrayType
                    ? result : null;
        }
    }

    private static BodyFixture body(String name, GdType... inputTypes) {
        var builder = new HirFunctionBuilder(name, new HirFunctionSignature(List.of(inputTypes), VOID));
        var entry = builder.allocateBlock("entry");
        var parameters = new ArrayList<HirDef>();
        var inputs = new ArrayList<HirUse>();
        for (var type : inputTypes) {
            var id = builder.allocateValue("input" + parameters.size());
            parameters.add(new HirDef(id, type));
            inputs.add(new HirUse(id));
        }
        builder.addBlock(entry, parameters);
        builder.setEntryBlock(entry);
        return new BodyFixture(name, builder, entry, List.copyOf(inputs));
    }

    private static HirFunction.Block assertFrozen(BodyFixture fixture, HirInstructionFacts facts,
                                                  List<HirInstruction<Hir>> instructions) {
        for (var instruction : instructions) {
            fixture.builder().appendInstruction(fixture.entry(), instruction);
        }
        var terminator = new ReturnInsn<Hir>(null);
        fixture.builder().setTerminator(fixture.entry(), terminator);
        var function = fixture.builder().finish(facts);
        assertTrue(function.isFrozen());
        assertEquals(1, function.blocks().size());
        var block = function.blocks().getFirst();
        assertSame(fixture.entry(), block.id());
        assertSame(terminator, block.terminator());
        assertEquals(instructions.size(), block.instructions().size());
        for (var i = 0; i < instructions.size(); i++) {
            assertSame(instructions.get(i), block.instructions().get(i));
        }
        return block;
    }

    private static void assertRejected(BodyFixture fixture, HirInstructionFacts facts, HirInstruction<Hir> instruction,
                                       String... fragments) {
        fixture.builder().appendInstruction(fixture.entry(), instruction);
        fixture.builder().setTerminator(fixture.entry(), new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, () -> fixture.builder().finish(facts));
        var message = Objects.requireNonNull(failure.getMessage());
        var diagnostic = message.toLowerCase(Locale.ROOT);
        assertTrue(diagnostic.contains("function '" + fixture.name().toLowerCase(Locale.ROOT) + "'"), message);
        assertTrue(diagnostic.contains("block 'entry'"), message);
        assertTrue(diagnostic.contains("instruction 1"), message);
        for (var fragment : fragments) {
            assertTrue(diagnostic.contains(fragment.toLowerCase(Locale.ROOT)), () -> "Missing '" + fragment + "': " + message);
        }
    }

    /// A true builder and the SSA values declared on its entry block.
    ///
    /// @param name the name used for function diagnostics
    /// @param builder the editable function's builder
    /// @param entry the placed entry block
    /// @param inputs uses of the entry parameters in signature order
    record BodyFixture(String name, HirFunctionBuilder builder, BlockId entry, List<HirUse> inputs) {
        HirDef define(String name, GdType type) {
            return new HirDef(builder.allocateValue(name), type);
        }
    }
}
