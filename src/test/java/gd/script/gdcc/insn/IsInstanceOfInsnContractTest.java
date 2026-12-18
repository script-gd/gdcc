package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GdInstruction.OperandKind;
import gd.script.gdcc.enums.GdInstruction.ReturnKind;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnParser;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// Anchors the frozen contract for the unified `is_instance_of` LIR instruction.
/// Verifies: single opcode surface, operand structure, serialization format, parsing round-trip,
/// and type-name variants (builtin / object / parameterized container).
class IsInstanceOfInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static IsInstanceOfInsn<Lir> requireIsInstanceOf(LirInstruction<Lir> insn) {
        assertInstanceOf(IsInstanceOfInsn.class, insn);
        return (IsInstanceOfInsn<Lir>) insn;
    }

    private static String serialize(LirInstruction<Lir> insn) {
        var sw = new StringWriter();
        try {
            new SimpleLirBlockInsnSerializer().serialize(List.of(insn), sw);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return sw.toString();
    }

    // --- Opcode and operand structure ---

    @Test
    void opcodeIsSingleUnifiedIsInstanceOf() {
        var insn = IsInstanceOfInsn.lir("result", "Node2D", "value");
        assertEquals(GdInstruction.IS_INSTANCE_OF, insn.opcode());
        assertEquals("is_instance_of", insn.opcode().opcode());
    }

    @Test
    void operandStructureIsStringThenVariable() {
        var insn = IsInstanceOfInsn.lir("result", "int", "value");
        var operands = LirInstructionOps.operands(insn);

        assertEquals(2, operands.size());
        StringValue<?> first = assertInstanceOf(StringValue.class, operands.getFirst());
        var second = assertInstanceOf(LirSlot.class, operands.get(1));
        assertEquals("int", first.value());
        assertEquals("value", second.id());
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        var declared = GdInstruction.IS_INSTANCE_OF.operandKinds();
        assertEquals(List.of(OperandKind.STRING, OperandKind.VARIABLE), declared);
        assertEquals(2, GdInstruction.IS_INSTANCE_OF.minOperands());
        assertEquals(2, GdInstruction.IS_INSTANCE_OF.maxOperands());
    }

    @Test
    void returnKindIsRequiredBecauseResultIsAlwaysBool() {
        assertEquals(ReturnKind.REQUIRED, GdInstruction.IS_INSTANCE_OF.returnKind());
    }

    @Test
    void implementsTypeInstructionGrouping() {
        var insn = IsInstanceOfInsn.lir("r", "String", "v");
        assertInstanceOf(TypeInstruction.class, insn);
    }

    // --- Type name variants (unified surface: one opcode for all type families) ---

    @ParameterizedTest
    @ValueSource(strings = {
            "int",
            "float",
            "String",
            "PackedInt32Array",
            "Array",
            "Dictionary",
            "Node2D",
            "CharacterBody2D",
            "Array[int]",
            "Dictionary[String, int]",
    })
    void typeNameVariantsAllUseSameOpcodeAndStructure(String typeName) {
        var insn = IsInstanceOfInsn.lir("result", typeName, "value");
        assertEquals(GdInstruction.IS_INSTANCE_OF, insn.opcode());
        assertEquals(typeName, insn.typeName());
        assertEquals(new LirSlot("value"), insn.value());

        var operands = LirInstructionOps.operands(insn);
        assertEquals(2, operands.size());
        assertEquals(new StringValue<Lir>(typeName), operands.getFirst());
    }

    // --- Serialization format ---

    @Test
    void serializesToDocumentedFormat() {
        var insn = IsInstanceOfInsn.lir("result", "Node2D", "value");
        assertEquals("$result = is_instance_of \"Node2D\" $value;\n", serialize(insn));
    }

    @Test
    void serializesParameterizedContainerTypeText() {
        var insn = IsInstanceOfInsn.lir("r", "Array[int]", "arr");
        assertEquals("$r = is_instance_of \"Array[int]\" $arr;\n", serialize(insn));
    }

    @Test
    void serializesBuiltinTypeName() {
        var insn = IsInstanceOfInsn.lir("out", "int", "x");
        assertEquals("$out = is_instance_of \"int\" $x;\n", serialize(insn));
    }

    // --- Parsing ---

    @Test
    void parsesObjectClassTypeTest() {
        var insns = parse("$result = is_instance_of \"Node2D\" $value;\n");
        assertEquals(1, insns.size());
        var insn = requireIsInstanceOf(insns.getFirst());
        assertAll(
                () -> assertEquals(new LirSlot("result"), insn.result()),
                () -> assertEquals("Node2D", insn.typeName()),
                () -> assertEquals(new LirSlot("value"), insn.value())
        );
    }

    @Test
    void parsesBuiltinTypeTest() {
        var insns = parse("$r = is_instance_of \"int\" $x;\n");
        var insn = requireIsInstanceOf(insns.getFirst());
        assertEquals("int", insn.typeName());
        assertEquals(new LirSlot("x"), insn.value());
    }

    @Test
    void parsesParameterizedContainerTypeTest() {
        var insns = parse("$r = is_instance_of \"Dictionary[String, int]\" $d;\n");
        var insn = requireIsInstanceOf(insns.getFirst());
        assertEquals("Dictionary[String, int]", insn.typeName());
        assertEquals(new LirSlot("d"), insn.value());
    }

    // --- Round-trip: serialize → parse → same instruction ---

    @ParameterizedTest
    @ValueSource(strings = {"int", "Node2D", "Array[int]", "Dictionary[String, int]"})
    void roundTripPreservesInstruction(String typeName) {
        var original = IsInstanceOfInsn.lir("result", typeName, "value");
        var text = serialize(original);
        var parsed = requireIsInstanceOf(parse(text).getFirst());

        assertTrue(LirInstructionOps.checkEquals(original, parsed),
                () -> "Round-trip failed for type '" + typeName + "': " + text);
    }

    // --- Negative: null fields rejected ---
    // NOTE: Empty/blank type names are rejected by frontend resolution;
    // LIR layer only guards against null (defensive programming boundary).

    @Test
    void nullTypeNameRejected() {
        assertThrows(NullPointerException.class,
                () -> new IsInstanceOfInsn<>(new LirSlot("result"), null, new LirSlot("value")));
    }

    @Test
    void nullValueIdRejected() {
        var result = new LirSlot("result");
        var missingId = new LirSlot(null);
        assertThrows(NullPointerException.class, () -> new IsInstanceOfInsn<>(result, "int", null));
        assertThrows(NullPointerException.class, () -> new IsInstanceOfInsn<>(result, "int", missingId));
    }

    // --- Negative: parse errors for malformed input ---

    @Test
    void parseMissingStringOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = is_instance_of $value;\n"));
    }

    @Test
    void parseMissingVariableOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = is_instance_of \"int\";\n"));
    }

    @Test
    void parseExtraOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = is_instance_of \"int\" $x $y;\n"));
    }

    // --- resultId is nullable (unused result allowed) ---

    @Test
    void nullResultIdAllowedForUnusedResult() {
        var insn = IsInstanceOfInsn.lir(null, "int", "value");
        assertNull(insn.result());
        assertEquals("int", insn.typeName());
    }

    @Test
    void nullResultIdSerializesWithoutAssignmentPrefix() {
        var insn = IsInstanceOfInsn.lir(null, "int", "value");
        var text = serialize(insn);
        assertEquals("is_instance_of \"int\" $value;\n", text);
    }

    // --- Negative contract: no separate opcode for `is not` or type-family split ---

    @Test
    void noSeparateOpcodeForIsNotOrTypeFamilySplit() {
        var allOpcodes = java.util.Arrays.stream(GdInstruction.values())
                .map(GdInstruction::opcode)
                .toList();
        assertFalse(allOpcodes.contains("is_not_instance_of"));
        assertFalse(allOpcodes.contains("is_builtin_type"));
        assertFalse(allOpcodes.contains("is_object_class"));
        assertFalse(allOpcodes.contains("is_typed_container"));
    }
}
