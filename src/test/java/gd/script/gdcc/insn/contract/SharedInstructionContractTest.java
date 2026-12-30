package gd.script.gdcc.insn.contract;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.*;
import gd.script.gdcc.insn.AttributeOperand.BooleanValue;
import gd.script.gdcc.insn.AttributeOperand.FloatValue;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.AttributeOperand.OperatorValue;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.lir.parser.ParsedLirInstruction;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnParser;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnSerializer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SharedInstructionContractTest {
    @Test
    void corpusContainsEveryOpcodeExactlyOnce() {
        var seen = EnumSet.noneOf(GdInstruction.class);
        for (var row : cases().toList()) {
            assertTrue(seen.add(row.opcode()), () -> "Duplicate fixture: " + row.opcode());
        }
        assertEquals(EnumSet.allOf(GdInstruction.class), seen);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void constructsProjectsAndRoundTripsCanonicalText(InstructionCase row) throws IOException {
        var original = row.instruction();
        assertProjection(row, original);
        var opcode = original.opcode();
        assertEquals(row.opcode().opcode(), opcode.opcodeName());

        var text = serialize(original);
        assertEquals(row.text(), text);
        var decoded = parseOne(text);
        assertProjection(row, decoded);

        if (row.opcode() == GdInstruction.NOP) {
            assertInstanceOf(NopInsn.class, decoded);
            assertNotSame(original, decoded);
            assertNotEquals(original, decoded);
        } else {
            // Canonical records in the corpus keep every component, including provenance.
            assertEquals(original, decoded);
        }
        assertTrue(LirInstructionOps.checkEquals(original, decoded));
    }

    @Test
    void builtinProjectsTheSameLiveArgumentListEvenWithANonSlot() {
        var args = new ArrayList<Operand<Lir>>(List.of(slot("first"), new IntValue<>(19)));
        var instruction = ConstructBuiltinInsn.lir("vector", args);
        var projection = LirInstructionOps.operands(instruction);

        assertSame(args, instruction.args());
        assertSame(args, projection);
        assertEquals(List.of(slot("first"), new IntValue<Lir>(19)), projection);

        args.addFirst(slot("second"));
        args.set(2, slot("second"));
        assertEquals(slots("second", "first", "second"), projection);
        assertSame(projection, LirInstructionOps.operands(instruction));

        args.clear();
        assertEquals(List.of(), projection);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rawPropertyCases")
    void roundTripsExplicitPropertyStorageAccess(String prefix, LirInstruction<Lir> raw) throws IOException {
        var ordinary = parseOne(prefix + ";");
        var line = prefix + " \"raw\";\n";
        assertEquals(raw, parseOne(line));
        assertEquals(line, serialize(raw));
        assertEquals(prefix + ";\n", serialize(ordinary));
        assertFalse(LirInstructionOps.checkEquals(ordinary, raw));
        for (var invalid : List.of("raw", "\"RAW\"", "\"default\"", "\"\"", "\"raw \"", "\"raw\" \"raw\"")) {
            assertThrows(LirInsnParsingException.class, () -> parseOne(prefix + " " + invalid + ";"), invalid);
        }
    }

    private static Stream<Arguments> rawPropertyCases() {
        return Stream.of(
                Arguments.of("$n = load_property \"x\" $obj",
                        LoadPropertyInsn.lir("n", "x", "obj", PropertyAccessMode.RAW)),
                Arguments.of("store_property \"x\" $obj $n",
                        StorePropertyInsn.lir("x", "obj", "n", PropertyAccessMode.RAW)),
                Arguments.of("$n = load_static \"Counter\" \"raw\"",
                        LoadStaticInsn.lir("n", "Counter", "raw", PropertyAccessMode.RAW)),
                Arguments.of("store_static \"Counter\" \"total\" $n",
                        StoreStaticInsn.lir("Counter", "total", "n", PropertyAccessMode.RAW))
        );
    }

    @Test
    void callsKeepTheLiveArgumentListButProjectFreshListsWithFixedPrefixes() {
        var args = new ArrayList<Operand<Lir>>(List.of(slot("first"), new IntValue<>(19)));
        var global = CallGlobalInsn.lir(null, "global_fn", args);
        var method = CallMethodInsn.lir(null, "instance_fn", "receiver", args);
        var superMethod = CallSuperMethodInsn.lir(null, "super_fn", "self", args);
        var staticMethod = CallStaticMethodInsn.lir(null, "DeclaringClass", "static_fn", args);
        var intrinsic = CallIntrinsicInsn.lir(null, "intrinsic_fn", args);
        var calls = List.of(
                new CallAlias(global, global.args(), List.of(text("global_fn"))),
                new CallAlias(method, method.args(), List.of(text("instance_fn"), slot("receiver"))),
                new CallAlias(superMethod, superMethod.args(), List.of(text("super_fn"), slot("self"))),
                new CallAlias(staticMethod, staticMethod.args(), List.of(text("DeclaringClass"), text("static_fn"))),
                new CallAlias(intrinsic, intrinsic.args(), List.of(text("intrinsic_fn")))
        );
        var initial = calls.stream().map(row -> {
            assertSame(args, row.args(), row.instruction().opcode().opcodeName());
            return assertCallTail(row, List.of(slot("first"), new IntValue<>(19)));
        }).toList();

        args.addFirst(slot("second"));
        args.set(2, slot("second"));
        for (var i = 0; i < calls.size(); i++) {
            var row = calls.get(i);
            var updated = assertCallTail(row, slots("second", "first", "second"));
            var prior = initial.get(i);
            assertNotSame(prior, updated, row.instruction().opcode().opcodeName());
            assertEquals(List.of(slot("first"), new IntValue<Lir>(19)), prior.subList(row.prefix().size(), prior.size()));
        }

        args.clear();
        for (var row : calls) {
            assertCallTail(row, List.of());
        }
    }

    @Test
    void containerAndLambdaRetainImmutableSnapshotsOfOrderedInputs() {
        var source = new ArrayList<>(slots("first", "second", "first"));
        var container = ConstructContainerLiteralInsn.lir("array", source);
        var lambda = ConstructLambdaInsn.lir("closure", "lambda_1", source);
        source.set(0, slot("replacement"));
        source.add(slot("extra"));

        var expected = slots("first", "second", "first");
        assertEquals(expected, container.elements());
        assertEquals(expected, lambda.captures());
        assertEquals(expected, LirInstructionOps.operands(container));
        assertEquals(List.of(text("lambda_1"), slot("first"), slot("second"), slot("first")),
                LirInstructionOps.operands(lambda));
        assertThrows(UnsupportedOperationException.class, () -> container.elements().add(slot("new")));
        assertThrows(UnsupportedOperationException.class, () -> lambda.captures().add(slot("new")));
    }

    @Test
    void nestedVarargsFlattenInTextButNotInTheProjectionOrComparison() throws IOException {
        var nested = new VarargOperand<>(List.of(slot("second"), new VarargOperand<>(slots("first", "third"))));
        var original = ConstructBuiltinInsn.lir("vector", List.of(slot("first"), nested));
        var flat = ConstructBuiltinInsn.lir("vector", slots("first", "second", "first", "third"));
        var expectedNested = List.of(slot("first"),
                new VarargOperand<>(List.of(slot("second"), new VarargOperand<>(slots("first", "third")))));

        assertEquals(expectedNested, LirInstructionOps.operands(original));
        assertFalse(LirInstructionOps.checkEquals(original, flat));

        var text = serialize(original);
        assertEquals("$vector = construct_builtin $first $second $first $third;\n", text);
        var decoded = parseOne(text);
        assertEquals(flat, decoded);
        assertTrue(LirInstructionOps.checkEquals(flat, decoded));
    }

    @Test
    void dictionarySingleHintTextReadsBackIntoTheKeyPosition() throws IOException {
        var keyOnly = ConstructDictionaryInsn.lir("d", "Node", null);
        var valueOnly = ConstructDictionaryInsn.lir("d", null, "Node");
        assertNotEquals(keyOnly, valueOnly);
        assertEquals(List.of(text("Node")), LirInstructionOps.operands(keyOnly));
        assertEquals(List.of(text("Node")), LirInstructionOps.operands(valueOnly));
        assertTrue(LirInstructionOps.checkEquals(keyOnly, valueOnly));

        var text = serialize(valueOnly);
        assertEquals("$d = construct_dictionary \"Node\";\n", text);
        assertEquals(text, serialize(keyOnly));
        var decoded = parseOne(text);
        assertEquals(keyOnly, decoded);
        assertNotEquals(valueOnly, decoded);
        assertTrue(LirInstructionOps.checkEquals(valueOnly, decoded));
    }

    @Test
    void lifecycleRecordsPreserveProvenanceBeyondTheirProjection() throws IOException {
        assertProvenanceRoundTrip(
                new DestructInsn(slot("temporary"), LifecycleProvenance.INTERNAL),
                new DestructInsn(slot("temporary"), LifecycleProvenance.USER_EXPLICIT),
                "destruct $temporary \"INTERNAL\";\n", "destruct $temporary \"USER_EXPLICIT\";\n", "temporary");
        assertProvenanceRoundTrip(
                new TryOwnObjectInsn(slot("borrowed"), LifecycleProvenance.INTERNAL),
                new TryOwnObjectInsn(slot("borrowed"), LifecycleProvenance.USER_EXPLICIT),
                "try_own_object $borrowed \"INTERNAL\";\n", "try_own_object $borrowed \"USER_EXPLICIT\";\n", "borrowed");
        assertProvenanceRoundTrip(
                new TryReleaseObjectInsn(slot("owned"), LifecycleProvenance.INTERNAL),
                new TryReleaseObjectInsn(slot("owned"), LifecycleProvenance.USER_EXPLICIT),
                "try_release_object $owned \"INTERNAL\";\n", "try_release_object $owned \"USER_EXPLICIT\";\n", "owned");

        var absent = parseOne("destruct $temporary;\n");
        var explicitUnknown = parseOne("destruct $temporary \"UNKNOWN\";\n");
        assertEquals(new DestructInsn(slot("temporary"), LifecycleProvenance.UNKNOWN), explicitUnknown);
        assertEquals(absent, explicitUnknown);
        assertEquals("destruct $temporary;\n", serialize(explicitUnknown));
    }

    @Test
    void projectionComparisonIncludesOpcodeResultAndOperandOrder() {
        assertFalse(LirInstructionOps.checkEquals(
                LiteralNilInsn.lir("same"), LiteralNullInsn.lir("same")));
        assertFalse(LirInstructionOps.checkEquals(
                LiteralIntInsn.lir("one", 42), LiteralIntInsn.lir("two", 42)));
        assertFalse(LirInstructionOps.checkEquals(
                GoIfInsn.lir("cond", "a", "b"), GoIfInsn.lir("cond", "b", "a")));
    }

    @ParameterizedTest
    @EnumSource(value = GdInstruction.class, names = {"ASSIGN", "PACK_VARIANT", "UNPACK_VARIANT"})
    void missingResultFailsConversionAndIsWrappedByThePublicParser(GdInstruction opcode) {
        var line = "  " + opcode.opcodeName() + " $source;";
        var tokenized = new ParsedLirInstruction(null, opcode, slots("source"), 2, 3, line);
        assertThrows(NullPointerException.class, tokenized::toConcrete);

        var ex = assertThrows(LirInsnParsingException.class,
                () -> new SimpleLirBlockInsnParser().parse("\n" + line + "\n"));
        assertEquals(2, ex.lineNumber);
        assertEquals(1, ex.columnNumber);
        assertEquals(line, ex.lirLine);
        assertEquals("java.lang.NullPointerException", ex.reason);
    }

    @Test
    void literalFloatPreservesLegacySinglePrecisionOnlyForIntegerTokens() throws IOException {
        assertFloatNormalization("$number = literal_float 16777217;\n",
                16777216.0, "$number = literal_float 1.6777216E7;\n");
        assertFloatNormalization("$number = literal_float 16777217.0;\n",
                16777217.0, "$number = literal_float 1.6777217E7;\n");
    }

    private static List<Operand<Lir>> assertCallTail(CallAlias row, List<Operand<Lir>> tail) {
        var expected = new ArrayList<>(row.prefix());
        expected.addAll(tail);
        var projected = LirInstructionOps.operands(row.instruction());
        assertEquals(expected, projected, row.instruction().opcode().opcodeName());
        return projected;
    }

    private static void assertProvenanceRoundTrip(
            LifecycleInstruction<Lir> first, LifecycleInstruction<Lir> second,
            String firstText, String secondText, String id
    ) throws IOException {
        assertNotEquals(first, second);
        assertEquals(slots(id), LirInstructionOps.operands(first));
        assertEquals(slots(id), LirInstructionOps.operands(second));
        assertTrue(LirInstructionOps.checkEquals(first, second));
        var actualFirst = serialize(first);
        var actualSecond = serialize(second);
        assertEquals(firstText, actualFirst);
        assertEquals(secondText, actualSecond);
        assertEquals(first, parseOne(actualFirst));
        assertEquals(second, parseOne(actualSecond));
    }

    private static void assertFloatNormalization(String input, double value, String canonical) throws IOException {
        var instruction = parseOne(input);
        assertEquals(new LiteralFloatInsn<>(slot("number"), value), instruction);
        assertEquals(List.of(new FloatValue<Lir>(value)), LirInstructionOps.operands(instruction));
        assertEquals(canonical, serialize(instruction));
    }

    private static Stream<InstructionCase> cases() {
        return Stream.of(literals(), constructions(), lifecycle(), types(), indexing(), calls(),
                controlFlow(), storage(), coroutineAndMisc()).flatMap(List::stream);
    }

    private static List<InstructionCase> literals() {
        return List.of(
                new InstructionCase(GdInstruction.LITERAL_BOOL, new LiteralBoolInsn<>(slot("flag"), false),
                        "$flag = literal_bool false;\n", "flag", List.of(new BooleanValue<>(false))),
                new InstructionCase(GdInstruction.LITERAL_INT, new LiteralIntInsn<>(slot("wide"), 9007199254740993L),
                        "$wide = literal_int 9007199254740993;\n", "wide", List.of(new IntValue<>(9007199254740993L))),
                new InstructionCase(GdInstruction.LITERAL_FLOAT, new LiteralFloatInsn<>(slot("negativeZero"), -0.0),
                        "$negativeZero = literal_float -0.0;\n", "negativeZero", List.of(new FloatValue<>(-0.0))),
                new InstructionCase(GdInstruction.LITERAL_STRING, new LiteralStringInsn<>(slot("text"), "say \"hi\"\n"),
                        "$text = literal_string \"say \\\"hi\\\"\\n\";\n", "text", List.of(text("say \"hi\"\n"))),
                new InstructionCase(GdInstruction.LITERAL_STRING_NAME,
                        new LiteralStringNameInsn<>(slot("name"), "health_changed"),
                        "$name = literal_string_name \"health_changed\";\n", "name", List.of(text("health_changed"))),
                new InstructionCase(GdInstruction.LITERAL_NODE_PATH,
                        new LiteralNodePathInsn<>(slot("path"), "scene/路径"),
                        "$path = literal_node_path \"scene/路径\";\n", "path", List.of(text("scene/路径"))),
                new InstructionCase(GdInstruction.LITERAL_NULL, new LiteralNullInsn<>(slot("objectNull")),
                        "$objectNull = literal_null;\n", "objectNull", List.of()),
                new InstructionCase(GdInstruction.LITERAL_NIL, new LiteralNilInsn<>(slot("variantNil")),
                        "$variantNil = literal_nil;\n", "variantNil", List.of())
        );
    }

    private static List<InstructionCase> constructions() {
        return List.of(
                new InstructionCase(GdInstruction.CONSTRUCT_BUILTIN,
                        new ConstructBuiltinInsn<>(slot("vector"), List.of(slot("x"), slot("y"))),
                        "$vector = construct_builtin $x $y;\n", "vector", slots("x", "y")),
                new InstructionCase(GdInstruction.CONSTRUCT_ARRAY, new ConstructArrayInsn<>(slot("array"), "Node"),
                        "$array = construct_array \"Node\";\n", "array", List.of(text("Node"))),
                new InstructionCase(GdInstruction.CONSTRUCT_DICTIONARY,
                        new ConstructDictionaryInsn<>(slot("dictionary"), "StringName", "Node2D"),
                        "$dictionary = construct_dictionary \"StringName\" \"Node2D\";\n", "dictionary",
                        List.of(text("StringName"), text("Node2D"))),
                new InstructionCase(GdInstruction.CONSTRUCT_CONTAINER_LITERAL,
                        new ConstructContainerLiteralInsn<>(slot("entries"), slots("key0", "val0", "key1", "val1")),
                        "$entries = construct_container_literal $key0 $val0 $key1 $val1;\n", "entries",
                        slots("key0", "val0", "key1", "val1")),
                new InstructionCase(GdInstruction.CONSTRUCT_OBJECT,
                        new ConstructObjectInsn<>(slot("node"), "Outer__sub__Inner"),
                        "$node = construct_object \"Outer__sub__Inner\";\n", "node", List.of(text("Outer__sub__Inner"))),
                new InstructionCase(GdInstruction.CONSTRUCT_SIGNAL,
                        new ConstructSignalInsn<>(slot("signal"), slot("emitter"), "changed"),
                        "$signal = construct_signal $emitter \"changed\";\n", "signal",
                        List.of(slot("emitter"), text("changed"))),
                new InstructionCase(GdInstruction.CONSTRUCT_CALLABLE,
                        new ConstructCallableInsn<>(slot("bound"), slot("target"), "_on_event"),
                        "$bound = construct_callable $target \"_on_event\";\n", "bound",
                        List.of(slot("target"), text("_on_event"))),
                new InstructionCase(GdInstruction.CONSTRUCT_STANDALONE_CALLABLE,
                        new ConstructStandaloneCallableInsn<>(
                                slot("standalone"), StandaloneCallableKind.STATIC_ENGINE, "JSON", "parse_string"),
                        "$standalone = construct_standalone_callable \"static_engine\" \"JSON\" \"parse_string\";\n",
                        "standalone", List.of(text("static_engine"), text("JSON"), text("parse_string"))),
                new InstructionCase(GdInstruction.CONSTRUCT_LAMBDA,
                        new ConstructLambdaInsn(slot("closure"), "lambda_0", slots("capturedA", "capturedB")),
                        "$closure = construct_lambda \"lambda_0\" $capturedA $capturedB;\n", "closure",
                        List.of(text("lambda_0"), slot("capturedA"), slot("capturedB"))),
                new InstructionCase(GdInstruction.UNARY_OP,
                        new UnaryOpInsn<>(slot("negative"), GodotOperator.NEGATE, slot("positive")),
                        "$negative = unary_op \"NEGATE\" $positive;\n", "negative",
                        List.of(new OperatorValue<>(GodotOperator.NEGATE), slot("positive"))),
                new InstructionCase(GdInstruction.BINARY_OP,
                        new BinaryOpInsn<>(slot("difference"), GodotOperator.SUBTRACT, slot("left"), slot("right")),
                        "$difference = binary_op \"SUBTRACT\" $left $right;\n", "difference",
                        List.of(new OperatorValue<>(GodotOperator.SUBTRACT), slot("left"), slot("right")))
        );
    }

    private static List<InstructionCase> lifecycle() {
        return List.of(
                new InstructionCase(GdInstruction.DESTRUCT,
                        new DestructInsn(slot("temporary"), LifecycleProvenance.AUTO_GENERATED),
                        "destruct $temporary \"AUTO_GENERATED\";\n", null, slots("temporary")),
                new InstructionCase(GdInstruction.TRY_OWN_OBJECT,
                        new TryOwnObjectInsn(slot("borrowed"), LifecycleProvenance.INTERNAL),
                        "try_own_object $borrowed \"INTERNAL\";\n", null, slots("borrowed")),
                new InstructionCase(GdInstruction.TRY_RELEASE_OBJECT,
                        new TryReleaseObjectInsn(slot("owned"), LifecycleProvenance.USER_EXPLICIT),
                        "try_release_object $owned \"USER_EXPLICIT\";\n", null, slots("owned"))
        );
    }

    private static List<InstructionCase> types() {
        return List.of(
                new InstructionCase(GdInstruction.GET_VARIANT_TYPE,
                        new GetVariantTypeInsn<>(slot("typeTag"), slot("boxed")),
                        "$typeTag = get_variant_type $boxed;\n", "typeTag", slots("boxed")),
                new InstructionCase(GdInstruction.GET_CLASS_NAME,
                        new GetClassNameInsn<>(slot("className"), slot("instance")),
                        "$className = get_class_name $instance;\n", "className", slots("instance")),
                new InstructionCase(GdInstruction.OBJECT_CAST,
                        new ObjectCastInsn<>(null, "Node2D", slot("object")),
                        "object_cast \"Node2D\" $object;\n", null, List.of(text("Node2D"), slot("object"))),
                new InstructionCase(GdInstruction.BUILTIN_CAST,
                        new BuiltinCastInsn<>(slot("converted"), "Dictionary[String, int]", slot("input")),
                        "$converted = builtin_cast \"Dictionary[String, int]\" $input;\n", "converted",
                        List.of(text("Dictionary[String, int]"), slot("input"))),
                new InstructionCase(GdInstruction.IS_INSTANCE_OF,
                        new IsInstanceOfInsn<>(slot("matches"), "Array[int]", slot("candidate")),
                        "$matches = is_instance_of \"Array[int]\" $candidate;\n", "matches",
                        List.of(text("Array[int]"), slot("candidate"))),
                new InstructionCase(GdInstruction.PACK_VARIANT,
                        new PackVariantInsn<>(slot("boxed"), slot("scalar")),
                        "$boxed = pack_variant $scalar;\n", "boxed", slots("scalar")),
                new InstructionCase(GdInstruction.UNPACK_VARIANT,
                        new UnpackVariantInsn<>(slot("scalar"), slot("boxed")),
                        "$scalar = unpack_variant $boxed;\n", "scalar", slots("boxed")),
                new InstructionCase(GdInstruction.VARIANT_IS_NIL,
                        new VariantIsNilInsn<>(slot("isNil"), slot("variant")),
                        "$isNil = variant_is_nil $variant;\n", "isNil", slots("variant")),
                new InstructionCase(GdInstruction.OBJECT_IS_NULL,
                        new ObjectIsNullInsn<>(slot("isNull"), slot("instance")),
                        "$isNull = object_is_null $instance;\n", "isNull", slots("instance"))
        );
    }

    private static List<InstructionCase> indexing() {
        return List.of(
                new InstructionCase(GdInstruction.VARIANT_GET,
                        new VariantGetInsn<>(slot("value"), slot("container"), slot("key")),
                        "$value = variant_get $container $key;\n", "value", slots("container", "key")),
                new InstructionCase(GdInstruction.VARIANT_GET_KEYED,
                        new VariantGetKeyedInsn<>(slot("value"), slot("table"), slot("key")),
                        "$value = variant_get_keyed $table $key;\n", "value", slots("table", "key")),
                new InstructionCase(GdInstruction.VARIANT_GET_NAMED,
                        new VariantGetNamedInsn<>(slot("value"), slot("instance"), slot("name")),
                        "$value = variant_get_named $instance $name;\n", "value", slots("instance", "name")),
                new InstructionCase(GdInstruction.VARIANT_GET_INDEXED,
                        new VariantGetIndexedInsn<>(slot("value"), slot("sequence"), slot("index")),
                        "$value = variant_get_indexed $sequence $index;\n", "value", slots("sequence", "index")),
                new InstructionCase(GdInstruction.VARIANT_SET,
                        new VariantSetInsn<>(null, slot("container"), slot("key"), slot("value")),
                        "variant_set $container $key $value;\n", null, slots("container", "key", "value")),
                new InstructionCase(GdInstruction.VARIANT_SET_KEYED,
                        new VariantSetKeyedInsn<>(null, slot("table"), slot("key"), slot("value")),
                        "variant_set_keyed $table $key $value;\n", null, slots("table", "key", "value")),
                new InstructionCase(GdInstruction.VARIANT_SET_NAMED,
                        new VariantSetNamedInsn<>(null, slot("instance"), slot("name"), slot("value")),
                        "variant_set_named $instance $name $value;\n", null, slots("instance", "name", "value")),
                new InstructionCase(GdInstruction.VARIANT_SET_INDEXED,
                        new VariantSetIndexedInsn<>(null, slot("sequence"), slot("index"), slot("value")),
                        "variant_set_indexed $sequence $index $value;\n", null, slots("sequence", "index", "value"))
        );
    }

    private static List<InstructionCase> calls() {
        return List.of(
                new InstructionCase(GdInstruction.CALL_GLOBAL,
                        new CallGlobalInsn<>(slot("rangeResult"), "range", slots("start", "stop")),
                        "$rangeResult = call_global \"range\" $start $stop;\n", "rangeResult",
                        List.of(text("range"), slot("start"), slot("stop"))),
                new InstructionCase(GdInstruction.CALL_METHOD,
                        new CallMethodInsn<>(
                                slot("res"), null, "route", slot("receiver"), slots("first", "second", "first", "third")),
                        "$res = call_method \"route\" $receiver $first $second $first $third;\n", "res",
                        List.of(text("route"), slot("receiver"),
                                slot("first"), slot("second"), slot("first"), slot("third"))),
                new InstructionCase(GdInstruction.CALL_SUPER_METHOD,
                        new CallSuperMethodInsn(null, "echo", slot("self"), slots("text", "extra")),
                        "call_super_method \"echo\" $self $text $extra;\n", null,
                        List.of(text("echo"), slot("self"), slot("text"), slot("extra"))),
                new InstructionCase(GdInstruction.CALL_STATIC_METHOD,
                        new CallStaticMethodInsn<>(slot("color"), "Color", "from_hsv", slots("h", "s", "v", "alpha")),
                        "$color = call_static_method \"Color\" \"from_hsv\" $h $s $v $alpha;\n", "color",
                        List.of(text("Color"), text("from_hsv"), slot("h"), slot("s"), slot("v"), slot("alpha"))),
                new InstructionCase(GdInstruction.CALL_INTRINSIC,
                        new CallIntrinsicInsn<>(slot("iter"), "gdcc.for_range_iter.init", slots("start", "end", "step")),
                        "$iter = call_intrinsic \"gdcc.for_range_iter.init\" $start $end $step;\n", "iter",
                        List.of(text("gdcc.for_range_iter.init"), slot("start"), slot("end"), slot("step")))
        );
    }

    private static List<InstructionCase> controlFlow() {
        return List.of(
                new InstructionCase(GdInstruction.GOTO, new GotoInsn<>(new LirEdge("finish")),
                        "goto finish;\n", null, List.of(new LirEdge("finish"))),
                new InstructionCase(GdInstruction.GO_IF,
                        new GoIfInsn<>(slot("branchCond"), new LirEdge("+2"), new LirEdge("fallback")),
                        "go_if $branchCond +2 fallback;\n", null,
                        List.of(slot("branchCond"), new LirEdge("+2"), new LirEdge("fallback"))),
                new InstructionCase(GdInstruction.RETURN, new ReturnInsn<>(slot("_return_val")),
                        "return $_return_val;\n", null, slots("_return_val"))
        );
    }

    private static List<InstructionCase> storage() {
        return List.of(
                new InstructionCase(GdInstruction.LOAD_PROPERTY,
                        new LoadPropertyInsn<>(slot("loaded"), "health", slot("receiver")),
                        "$loaded = load_property \"health\" $receiver;\n", "loaded",
                        List.of(text("health"), slot("receiver"))),
                new InstructionCase(GdInstruction.STORE_PROPERTY,
                        new StorePropertyInsn<>("health", slot("receiver"), slot("newValue")),
                        "store_property \"health\" $receiver $newValue;\n", null,
                        List.of(text("health"), slot("receiver"), slot("newValue"))),
                new InstructionCase(GdInstruction.LOAD_STATIC,
                        new LoadStaticInsn<>(slot("engine"), "@GlobalScope", "Engine"),
                        "$engine = load_static \"@GlobalScope\" \"Engine\";\n", "engine",
                        List.of(text("@GlobalScope"), text("Engine"))),
                new InstructionCase(GdInstruction.STORE_STATIC,
                        new StoreStaticInsn<>("Counter", "total", slot("newTotal")),
                        "store_static \"Counter\" \"total\" $newTotal;\n", null,
                        List.of(text("Counter"), text("total"), slot("newTotal"))),
                new InstructionCase(GdInstruction.ASSIGN, new AssignInsn(slot("destination"), slot("source")),
                        "$destination = assign $source;\n", "destination", slots("source"))
        );
    }

    private static List<InstructionCase> coroutineAndMisc() {
        return List.of(
                new InstructionCase(GdInstruction.AWAIT, new AwaitInsn(slot("resumed"), slot("signal")),
                        "$resumed = await $signal;\n", "resumed", slots("signal")),
                new InstructionCase(GdInstruction.NOP, new NopInsn<>(), "nop;\n", null, List.of()),
                new InstructionCase(GdInstruction.LINE_NUMBER, new LineNumberInsn<>(2147483647),
                        "line_number 2147483647;\n", null, List.of(new IntValue<>(2147483647L))),
                new InstructionCase(GdInstruction.ASSERT, new AssertInsn<>(slot("condition"), slot("message")),
                        "assert $condition $message;\n", null, slots("condition", "message")),
                new InstructionCase(GdInstruction.ASSERT_OBJECT_LIVE, new AssertObjectLiveInsn<>(slot("receiver")),
                        "assert_object_live $receiver;\n", null, slots("receiver"))
        );
    }

    private static void assertProjection(InstructionCase row, LirInstruction<Lir> instruction) {
        assertEquals(row.opcode(), instruction.opcode());
        assertEquals(row.resultId() == null ? null : slot(row.resultId()), instruction.result());
        assertEquals(row.resultId(), LirInstructionOps.resultId(instruction));
        assertEquals(row.operands(), LirInstructionOps.operands(instruction));
    }

    private static LirSlot slot(String id) {
        return new LirSlot(id);
    }

    private static List<Operand<Lir>> slots(String... ids) {
        return Stream.of(ids).<Operand<Lir>>map(SharedInstructionContractTest::slot).toList();
    }

    private static StringValue<Lir> text(String value) {
        return new StringValue<>(value);
    }

    private static LirInstruction<Lir> parseOne(String text) {
        var instructions = new SimpleLirBlockInsnParser().parse(text);
        assertEquals(1, instructions.size());
        return instructions.getFirst();
    }

    private static String serialize(LirInstruction<Lir> instruction) throws IOException {
        var writer = new StringWriter();
        new SimpleLirBlockInsnSerializer().serialize(List.of(instruction), writer);
        return writer.toString();
    }

    /// @param opcode      expected concrete opcode
    /// @param instruction the real LIR leaf built directly with its typed inputs
    /// @param text        independently specified canonical instruction line
    /// @param resultId    expected result slot, or null when absent
    /// @param operands    expected typed projection in text order
    private record InstructionCase(
            GdInstruction opcode,
            LirInstruction<Lir> instruction,
            String text,
            @Nullable String resultId,
            List<Operand<Lir>> operands
    ) {
        @Override
        public @NotNull String toString() {
            return opcode.opcodeName();
        }
    }

    /// @param instruction the call consuming the live argument list
    /// @param args        the call's argument accessor result
    /// @param prefix      the expected projection before the argument tail
    private record CallAlias(LirInstruction<Lir> instruction, List<Operand<Lir>> args, List<Operand<Lir>> prefix) {
    }
}
