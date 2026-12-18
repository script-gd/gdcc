package gd.script.gdcc.lir.parser;

import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.*;
import gd.script.gdcc.insn.Phase.Lir;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class SimpleLirBlockInsnParserTest {

    // --- helpers ---
    private static List<LirInstruction<Lir>> parse(String input) {
        var parser = new SimpleLirBlockInsnParser();
        return parser.parse(new StringReader(input));
    }

    private static void assertCallIntrinsic(
            LirInstruction<Lir> insn,
            String resultId,
            String intrinsicName,
            String argumentId
    ) {
        assertInstanceOf(CallIntrinsicInsn.class, insn);
        var callInsn = (CallIntrinsicInsn<Lir>) insn;
        var arg = assertInstanceOf(LirSlot.class, callInsn.args().getFirst());
        assertAll(
                () -> assertEquals(resultId, LirSlot.defId(callInsn.result())),
                () -> assertEquals(intrinsicName, callInsn.intrinsicName()),
                () -> assertEquals(1, callInsn.args().size()),
                () -> assertEquals(argumentId, arg.id())
        );
    }

    @SuppressWarnings("SameParameterValue")
    private static void assertParseError(String line, int expectedLine, int expectedCol, String expectedReasonSubstring) {
        var parser = new SimpleLirBlockInsnParser();
        var ex = assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader(line)));
        assertEquals(expectedLine, ex.lineNumber);
        assertEquals(expectedCol, ex.columnNumber);
        assertEquals(line, ex.lirLine);
        assertTrue(ex.reason.contains(expectedReasonSubstring), () -> "Expected reason to contain '" + expectedReasonSubstring + "' but was '" + ex.reason + "'");
    }

    // --- tests ---
    @Test
    public void parse_validInstructions() {
        var input = """
                $0 = literal_string "Camera init";
                call_global "print" $1;
                goto entry;
                go_if $2 true_bb false_bb;
                return $3;
                """;

        var insns = parse(input);
        assertEquals(5, insns.size());

        assertInstanceOf(LiteralStringInsn.class, insns.getFirst());
        var s0 = (LiteralStringInsn<Lir>) insns.getFirst();
        assertEquals("0", LirSlot.defId(s0.result()));
        assertEquals("Camera init", s0.value());

        assertInstanceOf(CallGlobalInsn.class, insns.get(1));
        var c1 = (CallGlobalInsn<Lir>) insns.get(1);
        assertNull(LirSlot.defId(c1.result()));
        assertEquals("print", c1.functionName());
        assertEquals(1, c1.args().size());
        assertInstanceOf(LirSlot.class, c1.args().getFirst());

        assertInstanceOf(GotoInsn.class, insns.get(2));
        var g = (GotoInsn<Lir>) insns.get(2);
        assertEquals("entry", LirEdge.labelOf(g.target()));

        assertInstanceOf(GoIfInsn.class, insns.get(3));
        var gi = (GoIfInsn<Lir>) insns.get(3);
        assertEquals("2", LirSlot.useId(gi.condition()));
        assertEquals("true_bb", LirEdge.labelOf(gi.yes()));
        assertEquals("false_bb", LirEdge.labelOf(gi.no()));

        assertInstanceOf(ReturnInsn.class, insns.get(4));
        var r = (ReturnInsn<Lir>) insns.get(4);
        assertEquals("3", LirSlot.useId(r.returnValue()));
    }

    @Test
    public void parse_stringLikeLiteralsNormalizeRuntimePayloads() {
        var input = """
                $0 = literal_string "line\\nbreak";
                $1 = literal_string_name "Node_2D";
                $2 = literal_string "tab\\tquote\\"";
                """;

        var insns = parse(input);
        assertEquals(3, insns.size());

        assertInstanceOf(LiteralStringInsn.class, insns.get(0));
        var stringInsn = (LiteralStringInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralStringNameInsn.class, insns.get(1));
        var stringNameInsn = (LiteralStringNameInsn<Lir>) insns.get(1);
        assertInstanceOf(LiteralStringInsn.class, insns.get(2));
        var escapedStringInsn = (LiteralStringInsn<Lir>) insns.get(2);

        assertAll(
                () -> assertEquals("line\nbreak", stringInsn.value()),
                () -> assertEquals("Node_2D", stringNameInsn.value()),
                () -> assertEquals("tab\tquote\"", escapedStringInsn.value())
        );
    }

    @Test
    public void parse_stringLiteralDecodesUnicodeEscapesStrictly() {
        var input = """
                $0 = literal_string "a\\u0000b";
                $1 = literal_string "caf\\u00E9";
                $2 = literal_string "nul\\u00001";
                $3 = literal_string "text\\\\u0000";
                """;

        var insns = parse(input);
        assertInstanceOf(LiteralStringInsn.class, insns.get(0));
        var s0 = (LiteralStringInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralStringInsn.class, insns.get(1));
        var s1 = (LiteralStringInsn<Lir>) insns.get(1);
        assertInstanceOf(LiteralStringInsn.class, insns.get(2));
        var s2 = (LiteralStringInsn<Lir>) insns.get(2);
        assertInstanceOf(LiteralStringInsn.class, insns.get(3));
        var s3 = (LiteralStringInsn<Lir>) insns.get(3);

        assertAll(
                // A serialized real NUL decodes back to the character, keeping the tail intact.
                () -> assertEquals("a\0b", s0.value()),
                () -> assertEquals(3, s0.value().length()),
                () -> assertEquals('b', s0.value().charAt(2)),
                () -> assertEquals("café", s1.value()),
                // Exactly four hex digits: `\u0000` consumed, the trailing `1` stays literal.
                () -> assertEquals("nul\0" + "1", s2.value()),
                // `\\u0000` is escaped backslash + literal text — never confused with a real NUL.
                () -> assertEquals("text\\u0000", s3.value())
        );
    }

    @Test
    public void parse_stringLiteralRejectsMalformedEscapes() {
        // Unknown escape letters lose their backslash silently under the old lax decode; the
        // strict decoder turns every malformed sequence into a positioned parse error.
        assertParseError("$0 = literal_string \"a\\u000\";", 1, 21, "truncated");
        assertParseError("$0 = literal_string \"a\\u00G1\";", 1, 21, "malformed");
        // A leading sign is not a hex digit, even though Integer.parseInt would accept it.
        assertParseError("$0 = literal_string \"a\\u+041\";", 1, 21, "malformed");
        assertParseError("$0 = literal_string \"a\\qb\";", 1, 21, "unsupported escape");
        assertParseError("$0 = literal_string \"a\\U0001F600\";", 1, 21, "unsupported escape");
    }

    @Test
    public void parse_stringLiteralRejectsUnterminatedTokens() {
        assertParseError("$0 = literal_string \"abc", 1, 21, "Unterminated string literal");
        // A trailing backslash cannot close the token either — the escape swallows the quote.
        assertParseError("$0 = literal_string \"abc\\", 1, 21, "Unterminated string literal");
    }

    @Test
    public void parse_moreOpcodes() {
        var input = """
                $1 = literal_int 42;
                $2 = literal_float 3.14;
                $3 = literal_bool true;
                $4 = unary_op "NEGATE" $5;
                $6 = binary_op "ADD" $7 $8;
                """;
        var insns = parse(input);
        assertEquals(5, insns.size());
        assertInstanceOf(LiteralIntInsn.class, insns.getFirst());
        assertInstanceOf(LiteralFloatInsn.class, insns.get(1));
        assertInstanceOf(LiteralBoolInsn.class, insns.get(2));
        assertInstanceOf(UnaryOpInsn.class, insns.get(3));
        assertInstanceOf(BinaryOpInsn.class, insns.get(4));
    }

    @Test
    public void parse_assertObjectLiveUsesVariableOperand() {
        var insns = parse("assert_object_live $obj;");
        assertInstanceOf(AssertObjectLiveInsn.class, insns.getFirst());
        var insn = (AssertObjectLiveInsn<Lir>) insns.getFirst();

        assertAll(
                () -> assertNull(LirSlot.defId(insn.result())),
                () -> assertEquals("obj", LirSlot.useId(insn.object()))
        );
    }

    @Test
    public void parse_assertUsesConditionOnly() {
        var insnParsed = parse("assert $cond;").getFirst();
        assertInstanceOf(AssertInsn.class, insnParsed);
        var insn = (AssertInsn<Lir>) insnParsed;
        assertAll(
                () -> assertNull(LirSlot.defId(insn.result())),
                () -> assertEquals("cond", LirSlot.useId(insn.condition())),
                () -> assertNull(LirSlot.useId(insn.message()))
        );
    }

    @Test
    public void parse_assertUsesConditionAndMessage() {
        var insnParsed = parse("assert $cond $msg;").getFirst();
        assertInstanceOf(AssertInsn.class, insnParsed);
        var insn = (AssertInsn<Lir>) insnParsed;
        assertAll(
                () -> assertNull(LirSlot.defId(insn.result())),
                () -> assertEquals("cond", LirSlot.useId(insn.condition())),
                () -> assertEquals("msg", LirSlot.useId(insn.message()))
        );
    }

    @Test
    public void parse_objectIsNullUsesResultAndVariableOperand() {
        var insns = parse("$result = object_is_null $obj;");
        assertInstanceOf(ObjectIsNullInsn.class, insns.getFirst());
        var insn = (ObjectIsNullInsn<Lir>) insns.getFirst();

        assertAll(
                () -> assertEquals("result", LirSlot.defId(insn.result())),
                () -> assertEquals("obj", LirSlot.useId(insn.object()))
        );
    }

    @Test
    public void parse_objectIsNullRequiresOperand() {
        var parser = new SimpleLirBlockInsnParser();
        var ex = assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader("$result = object_is_null;")));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    public void parse_assertObjectLiveRequiresOperand() {
        var parser = new SimpleLirBlockInsnParser();
        var ex = assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader("assert_object_live;")));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    public void parse_assertRequiresOperand() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert;"));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    public void parse_assertRejectsThreeOperands() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert $c $m $extra;"));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    public void parse_assertRequiresVariableOperands() {
        var line = "assert true;";
        var col = line.indexOf("true") + 1;
        assertParseError(line, 1, col, "Expected variable operand");
    }

    @Test
    public void parse_literalIntShouldPreserveGodotInt64Width() {
        var insns = parse("$wide = literal_int 4294967296;");
        assertInstanceOf(LiteralIntInsn.class, insns.getFirst());
        var literal = (LiteralIntInsn<Lir>) insns.getFirst();

        assertEquals(4_294_967_296L, literal.value());
    }

    @Test
    public void parse_indexedInstructionsUseVariableIndexOperand() {
        var input = """
                $result = variant_get_indexed $arr $idx;
                variant_set_indexed $arr $idx $value;
                """;
        var insns = parse(input);
        assertEquals(2, insns.size());

        assertInstanceOf(VariantGetIndexedInsn.class, insns.getFirst());
        var getInsn = (VariantGetIndexedInsn<Lir>) insns.getFirst();
        assertEquals("result", LirSlot.defId(getInsn.result()));
        assertEquals("arr", LirSlot.useId(getInsn.variant()));
        assertEquals("idx", LirSlot.useId(getInsn.index()));

        assertInstanceOf(VariantSetIndexedInsn.class, insns.getLast());
        var setInsn = (VariantSetIndexedInsn<Lir>) insns.getLast();
        assertEquals("arr", LirSlot.useId(setInsn.variant()));
        assertEquals("idx", LirSlot.useId(setInsn.index()));
        assertEquals("value", LirSlot.useId(setInsn.value()));
    }

    @Test
    public void parse_namedInstructionsUseStringNameVariableOperand() {
        var input = """
                $result = variant_get_named $obj $name;
                variant_set_named $obj $name $value;
                """;
        var insns = parse(input);
        assertEquals(2, insns.size());

        assertInstanceOf(VariantGetNamedInsn.class, insns.getFirst());
        var getInsn = (VariantGetNamedInsn<Lir>) insns.getFirst();
        assertEquals("result", LirSlot.defId(getInsn.result()));
        assertEquals("obj", LirSlot.useId(getInsn.namedVariant()));
        assertEquals("name", LirSlot.useId(getInsn.name()));

        assertInstanceOf(VariantSetNamedInsn.class, insns.getLast());
        var setInsn = (VariantSetNamedInsn<Lir>) insns.getLast();
        assertEquals("obj", LirSlot.useId(setInsn.namedVariant()));
        assertEquals("name", LirSlot.useId(setInsn.name()));
        assertEquals("value", LirSlot.useId(setInsn.value()));
    }

    @Test
    public void parse_callIntrinsicInstruction() {
        var insns = parse("$f = call_intrinsic \"c_int_to_float\" $i;");
        assertEquals(1, insns.size());

        assertInstanceOf(CallIntrinsicInsn.class, insns.getFirst());
        var callInsn = (CallIntrinsicInsn<Lir>) insns.getFirst();
        var arg = assertInstanceOf(LirSlot.class, callInsn.args().getFirst());
        assertAll(
                () -> assertEquals("f", LirSlot.defId(callInsn.result())),
                () -> assertEquals("c_int_to_float", callInsn.intrinsicName()),
                () -> assertEquals(1, callInsn.args().size()),
                () -> assertEquals("i", arg.id())
        );
    }

    @Test
    public void parse_callIntrinsicVectorInstructionsPreservesNamesAndVariableArgs() {
        var insns = parse("""
                $v2 = call_intrinsic "c_vector2i_to_vector2" $v2i;
                $v3 = call_intrinsic "c_vector3i_to_vector3" $v3i;
                $v4 = call_intrinsic "c_vector4i_to_vector4" $v4i;
                """);
        assertEquals(3, insns.size());

        assertCallIntrinsic(insns.get(0), "v2", "c_vector2i_to_vector2", "v2i");
        assertCallIntrinsic(insns.get(1), "v3", "c_vector3i_to_vector3", "v3i");
        assertCallIntrinsic(insns.get(2), "v4", "c_vector4i_to_vector4", "v4i");
    }

    @Test
    public void parse_callIntrinsicVectorInstructionRoundTripsThroughSerializer() throws Exception {
        var input = "$v = call_intrinsic \"c_vector3i_to_vector3\" $vi;\n";
        var parsed = parse(input);
        var serializer = new SimpleLirBlockInsnSerializer();
        var out = new StringWriter();

        serializer.serialize(parsed, out);
        var reparsed = parse(out.toString());

        assertAll(
                () -> assertEquals(input, out.toString()),
                () -> assertEquals(1, reparsed.size()),
                () -> assertCallIntrinsic(reparsed.getFirst(), "v", "c_vector3i_to_vector3", "vi")
        );
    }

    @Test
    public void parse_callIntrinsicRangeIteratorInstructionsPreservesNamesAndVariableArgs() throws Exception {
        var input = """
                $iter = call_intrinsic "gdcc.for_range_iter.init" $start $end $step;
                $cond = call_intrinsic "gdcc.for_range_iter.should_continue" $iter;
                $value = call_intrinsic "gdcc.for_range_iter.get" $iter;
                $iter2 = call_intrinsic "gdcc.for_range_iter.next" $iter;
                """;
        var parsed = parse(input);
        var serializer = new SimpleLirBlockInsnSerializer();
        var out = new StringWriter();

        serializer.serialize(parsed, out);
        var reparsed = parse(out.toString());

        assertEquals(input, out.toString());
        assertEquals(4, reparsed.size());
        assertInstanceOf(CallIntrinsicInsn.class, reparsed.getFirst());
        var init = (CallIntrinsicInsn<Lir>) reparsed.getFirst();
        assertEquals("iter", LirSlot.defId(init.result()));
        assertEquals("gdcc.for_range_iter.init", init.intrinsicName());
        assertEquals(3, init.args().size());
        assertCallIntrinsic(reparsed.get(1), "cond", "gdcc.for_range_iter.should_continue", "iter");
        assertCallIntrinsic(reparsed.get(2), "value", "gdcc.for_range_iter.get", "iter");
        assertCallIntrinsic(reparsed.get(3), "iter2", "gdcc.for_range_iter.next", "iter");
    }

    @Test
    public void parse_loadStaticGlobalScopeSingletonSurfaceRoundTripsThroughSerializer() throws Exception {
        var input = "$engine = load_static \"@GlobalScope\" \"Engine\";\n";
        var parsed = parse(input);
        var serializer = new SimpleLirBlockInsnSerializer();
        var out = new StringWriter();

        serializer.serialize(parsed, out);
        var reparsed = parse(out.toString());
        assertInstanceOf(LoadStaticInsn.class, reparsed.getFirst());
        var loadStatic = (LoadStaticInsn<Lir>) reparsed.getFirst();

        assertAll(
                () -> assertEquals(input, out.toString()),
                () -> assertEquals(1, reparsed.size()),
                () -> assertEquals("engine", LirSlot.defId(loadStatic.result())),
                () -> assertEquals("@GlobalScope", loadStatic.className()),
                () -> assertEquals("Engine", loadStatic.staticName())
        );
    }

    @Test
    public void parse_callIntrinsicRequiresQuotedIntrinsicName() {
        var line = "$f = call_intrinsic c_int_to_float $i;";
        var col = line.indexOf("c_int_to_float") + 1;
        assertParseError(line, 1, col, "Expected string operand");
    }

    @Test
    public void parse_callIntrinsicVarargsRequireVariables() {
        // Intrinsic arguments are materialized LIR slots, not literal operands.
        var line = "$v = call_intrinsic \"c_vector3i_to_vector3\" 42;";
        var col = line.indexOf("42") + 1;
        assertParseError(line, 1, col, "Expected variable operand");
    }

    @Test
    public void parse_callIntrinsicRangeIteratorRejectsLiteralBounds() {
        var line = "$iter = call_intrinsic \"gdcc.for_range_iter.init\" 0 $end $step;";
        var col = line.indexOf("0") + 1;
        assertParseError(line, 1, col, "Expected variable operand");
    }

    @Test
    public void parse_assignInstruction() {
        var input = "$a = assign $b;";
        var insns = parse(input);
        assertEquals(1, insns.size());

        var assignInsn = assertInstanceOf(AssignInsn.class, insns.getFirst());
        assertEquals("a", LirSlot.defId(assignInsn.result()));
        assertEquals("b", LirSlot.useId(assignInsn.source()));
    }

    @SuppressWarnings("TrailingWhitespacesInTextBlock")
    @Test
    public void parse_whitespaceVariants() {
        // tabs, leading and trailing spaces, empty lines
        var input = """
                \t$0 = literal_string "WithTab";   
                
                  call_global   "print"   $0;\t
                \tgoto   entry  ;
                """;
        var insns = parse(input);
        assertEquals(3, insns.size());
        assertInstanceOf(LiteralStringInsn.class, insns.getFirst());
        var s = (LiteralStringInsn<Lir>) insns.getFirst();
        assertEquals("WithTab", s.value());
        assertInstanceOf(CallGlobalInsn.class, insns.get(1));
        assertInstanceOf(GotoInsn.class, insns.get(2));
    }

    @Test
    public void parse_unknownOpcodeReportsPosition() {
        var line = "$0 = unknown_op 1;";
        // opcode starts after "$0 = " which is 5 chars, so column should point to 6 (1-based)
        assertParseError(line, 1, 6, "Unknown opcode");
    }

    @Test
    public void parse_rejectsHirOnlyWithProperty() {
        assertParseError("$0 = with_property \"x\" $1 $2;", 1, 6, "Unknown opcode: with_property");
    }

    @Test
    public void parse_missingVariableIdReportsColumn() {
        var line = "$ = literal_int 5;";
        // column should point right after '$'
        assertParseError(line, 1, 2, "Expected variable id");
    }

    @Test
    public void parse_wrongOperandTypeReportsPosition() {
        var line = "$0 = literal_int \"abc\";";
        var col = line.indexOf('"') + 1;
        assertParseError(line, 1, col, "Expected integer operand");
    }

    @Test
    public void parse_invalidOperandCountReports() {
        var line = "goto a b;"; // goto expects 1 operand
        var parser = new SimpleLirBlockInsnParser();
        var ex = assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader(line)));
        assertEquals(1, ex.lineNumber);
        assertEquals(line, ex.lirLine);
        assertTrue(ex.reason.contains("Invalid operand count") || ex.reason.contains("Too many operands"));
        // parser may report position at the end of the line; ensure column is within valid bounds
        assertTrue(ex.columnNumber >= 1 && ex.columnNumber <= line.length() + 1, () -> "Unexpected column: " + ex.columnNumber);
    }

    @Test
    public void parse_errorPositionWithLeadingTabsAndSpaces() {
        var line = "\t  unknown_x 1;"; // leading tab + spaces
        var col = line.indexOf("unknown_x") + 1;
        assertParseError(line, 1, col, "Unknown opcode");
    }

    @Test
    public void parse_errorPositionWithTrailingWhitespace() {
        var line = "   $0 = literal_int    \"notint\"   ;  ";
        var col = line.indexOf('"') + 1;
        assertParseError(line, 1, col, "Expected integer operand");
    }

    @Test
    public void parse_lifecycleInstructionsWithAndWithoutProvenance() {
        var input = """
                destruct $0;
                try_own_object $obj "INTERNAL";
                try_release_object $obj "AUTO_GENERATED";
                """;
        var insns = parse(input);
        assertEquals(3, insns.size());

        var destructInsn = assertInstanceOf(DestructInsn.class, insns.getFirst());
        assertEquals(LifecycleProvenance.UNKNOWN, destructInsn.getProvenance());

        var ownInsn = assertInstanceOf(TryOwnObjectInsn.class, insns.get(1));
        assertEquals(LifecycleProvenance.INTERNAL, ownInsn.getProvenance());

        var releaseInsn = assertInstanceOf(TryReleaseObjectInsn.class, insns.getLast());
        assertEquals(LifecycleProvenance.AUTO_GENERATED, releaseInsn.getProvenance());
    }

    @Test
    public void parse_literalFloatPreservesFullDoublePrecision() {
        // Float payloads round-trip through Java `double` semantics; a Float.parseFloat path
        // would collapse these to 0.30000001192092896 and 0.0.
        var insns = parse("""
                $0 = literal_float 0.30000000000000004;
                $1 = literal_float 1e-320;
                """);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(0));
        var precise = (LiteralFloatInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(1));
        var subnormal = (LiteralFloatInsn<Lir>) insns.get(1);
        assertAll(
                () -> assertEquals(0.30000000000000004, precise.value()),
                () -> assertEquals(1e-320, subnormal.value())
        );
    }

    @Test
    public void parse_literalFloatAcceptsNonFiniteCanonicalSpellings() {
        var insns = parse("""
                $0 = literal_float NaN;
                $1 = literal_float Infinity;
                $2 = literal_float -Infinity;
                """);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(0));
        var nan = (LiteralFloatInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(1));
        var infinity = (LiteralFloatInsn<Lir>) insns.get(1);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(2));
        var negativeInfinity = (LiteralFloatInsn<Lir>) insns.get(2);
        assertAll(
                () -> assertTrue(Double.isNaN(nan.value())),
                () -> assertEquals(Double.POSITIVE_INFINITY, infinity.value()),
                () -> assertEquals(Double.NEGATIVE_INFINITY, negativeInfinity.value())
        );
    }

    @Test
    public void parse_literalFloatAcceptsInfNanAliasesAsCanonicalValues() {
        var insns = parse("""
                $0 = literal_float INF;
                $1 = literal_float NAN;
                $2 = literal_float -INF;
                """);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(0));
        var infinity = (LiteralFloatInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(1));
        var nan = (LiteralFloatInsn<Lir>) insns.get(1);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(2));
        var negativeInfinity = (LiteralFloatInsn<Lir>) insns.get(2);
        assertAll(
                () -> assertEquals(Double.POSITIVE_INFINITY, infinity.value()),
                () -> assertTrue(Double.isNaN(nan.value())),
                () -> assertEquals(Double.NEGATIVE_INFINITY, negativeInfinity.value())
        );
    }

    @Test
    public void parse_literalFloatPreservesSignedZeroRawBits() {
        var insns = parse("""
                $0 = literal_float -0.0;
                $1 = literal_float 0.0;
                """);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(0));
        var negativeZero = (LiteralFloatInsn<Lir>) insns.get(0);
        assertInstanceOf(LiteralFloatInsn.class, insns.get(1));
        var positiveZero = (LiteralFloatInsn<Lir>) insns.get(1);
        assertAll(
                () -> assertEquals(Double.doubleToRawLongBits(-0.0),
                        Double.doubleToRawLongBits(negativeZero.value())),
                () -> assertEquals(Double.doubleToRawLongBits(0.0),
                        Double.doubleToRawLongBits(positiveZero.value()))
        );
    }

    @Test
    public void parse_literalFloatRoundTripsAllCanonicalSpellings() throws Exception {
        var values = List.of(
                0.30000000000000004,
                -0.0,
                1.0,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY
        );
        var serializer = new SimpleLirBlockInsnSerializer();
        for (var value : values) {
            var out = new StringWriter();
            serializer.serialize(List.of(LiteralFloatInsn.lir("x", value)), out);
            var reparsedParsed = parse(out.toString()).getFirst();
            assertInstanceOf(LiteralFloatInsn.class, reparsedParsed);
            var reparsed = (LiteralFloatInsn<Lir>) reparsedParsed;
            assertEquals(
                    Double.doubleToRawLongBits(value),
                    Double.doubleToRawLongBits(reparsed.value()),
                    () -> "roundtrip of " + out
            );
        }
    }

    @Test
    public void parse_nonFiniteFloatWordsAreNotLabelsOrVariables() {
        // Non-finite spellings tokenize as FLOAT, so they can never be swallowed by the
        // identifier/label fallback.
        var labelLine = "goto Infinity;";
        var labelColumn = labelLine.indexOf("Infinity") + 1;
        assertParseError(labelLine, 1, labelColumn, "Expected label identifier");

        var variableLine = "$r = unary_op \"NEGATE\" NaN;";
        var variableColumn = variableLine.indexOf("NaN") + 1;
        assertParseError(variableLine, 1, variableColumn, "Expected variable operand");
    }

    @Test
    public void parse_constructBuiltinRejectsNonVariableOperands() {
        // construct_builtin operands are materialized slots — never immediate literals.
        var line = "$v = construct_builtin 1.5;";
        var column = line.indexOf("1.5") + 1;
        assertParseError(line, 1, column, "Expected variable operand");
    }

    @Test
    public void parse_lifecycleInstructionWithUnknownProvenanceShouldFail() {
        var line = "destruct $0 \"NOT_A_PROVENANCE\";";
        var parser = new SimpleLirBlockInsnParser();
        var ex = assertThrows(LirInsnParsingException.class, () -> parser.parse(new StringReader(line)));
        assertEquals(1, ex.lineNumber);
        assertEquals(line, ex.lirLine);
        assertTrue(ex.reason.contains("Unknown lifecycle provenance"));
    }
}
