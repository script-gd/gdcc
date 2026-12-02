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

/// Anchors the frozen LIR contract for `builtin_cast`.
/// Covers opcode shape, required result, opaque target text (incl. parameterized containers),
/// serialize/parse round-trip, and negative parse cases.
class BuiltinCastInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static BuiltinCastInsn<Lir> requireBuiltinCast(LirInstruction<Lir> insn) {
        assertInstanceOf(BuiltinCastInsn.class, insn);
        return (BuiltinCastInsn<Lir>) insn;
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

    // --- Opcode / shape ---

    @Test
    void opcodeIsBuiltinCast() {
        var insn = BuiltinCastInsn.lir("result", "int", "value");
        assertEquals(GdInstruction.BUILTIN_CAST, insn.opcode());
        assertEquals("builtin_cast", insn.opcode().opcode());
    }

    @Test
    void operandStructureIsStringThenVariable() {
        var insn = BuiltinCastInsn.lir("result", "float", "value");
        var operands = LirInstructionOps.operands(insn);

        assertEquals(2, operands.size());
        StringValue<?> first = assertInstanceOf(StringValue.class, operands.getFirst());
        var second = assertInstanceOf(LirSlot.class, operands.get(1));
        assertEquals("float", first.value());
        assertEquals("value", second.id());
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        var declared = GdInstruction.BUILTIN_CAST.operandKinds();
        assertEquals(List.of(OperandKind.STRING, OperandKind.VARIABLE), declared);
        assertEquals(2, GdInstruction.BUILTIN_CAST.minOperands());
        assertEquals(2, GdInstruction.BUILTIN_CAST.maxOperands());
    }

    @Test
    void returnKindIsRequired() {
        assertEquals(ReturnKind.REQUIRED, GdInstruction.BUILTIN_CAST.returnKind());
    }

    @Test
    void implementsTypeInstructionGrouping() {
        assertInstanceOf(TypeInstruction.class, BuiltinCastInsn.lir("r", "int", "v"));
    }

    // --- Target type text variants (opaque; not re-resolved at LIR layer) ---

    @ParameterizedTest
    @ValueSource(strings = {
            "int",
            "float",
            "String",
            "StringName",
            "PackedInt32Array",
            "Array",
            "Dictionary",
            "Array[int]",
            "Dictionary[String, int]",
            "Vector2",
            "Color",
    })
    void targetTypeNameVariantsPreserveOpaqueText(String targetTypeName) {
        var insn = BuiltinCastInsn.lir("result", targetTypeName, "value");
        assertEquals(targetTypeName, insn.targetTypeName());
        assertEquals(new StringValue<Lir>(targetTypeName), LirInstructionOps.operands(insn).getFirst());
    }

    // --- Serialization ---

    @Test
    void serializesToDocumentedFormat() {
        var insn = BuiltinCastInsn.lir("result", "int", "value");
        assertEquals("$result = builtin_cast \"int\" $value;\n", serialize(insn));
    }

    @Test
    void serializesParameterizedContainerTypeTextUnchanged() {
        var insn = BuiltinCastInsn.lir("r", "Array[int]", "arr");
        assertEquals("$r = builtin_cast \"Array[int]\" $arr;\n", serialize(insn));
    }

    @Test
    void serializesDictionaryParameterizedTypeTextUnchanged() {
        var insn = BuiltinCastInsn.lir("r", "Dictionary[String, int]", "d");
        assertEquals("$r = builtin_cast \"Dictionary[String, int]\" $d;\n", serialize(insn));
    }

    // --- Parsing ---

    @Test
    void parsesBuiltinTarget() {
        var insns = parse("$result = builtin_cast \"int\" $value;\n");
        assertEquals(1, insns.size());
        var insn = requireBuiltinCast(insns.getFirst());
        assertAll(
                () -> assertEquals(new LirSlot("result"), insn.result()),
                () -> assertEquals("int", insn.targetTypeName()),
                () -> assertEquals(new LirSlot("value"), insn.value())
        );
    }

    @Test
    void parsesParameterizedContainerTargetWithoutRewriting() {
        var insns = parse("$r = builtin_cast \"Array[int]\" $arr;\n");
        var insn = requireBuiltinCast(insns.getFirst());
        assertEquals("Array[int]", insn.targetTypeName());
        assertEquals(new LirSlot("arr"), insn.value());
    }

    // --- Round-trip ---

    @ParameterizedTest
    @ValueSource(strings = {"int", "StringName", "Array[int]", "Dictionary[String, int]", "PackedByteArray"})
    void roundTripPreservesInstruction(String targetTypeName) {
        var original = BuiltinCastInsn.lir("result", targetTypeName, "value");
        var text = serialize(original);
        var parsed = requireBuiltinCast(parse(text).getFirst());

        assertTrue(LirInstructionOps.checkEquals(original, parsed),
                () -> "Round-trip failed for target '" + targetTypeName + "': " + text);
    }

    // --- Negative: null fields ---

    @Test
    void nullResultIdRejected() {
        var missingId = new LirSlot(null);
        var value = new LirSlot("value");
        assertThrows(NullPointerException.class, () -> BuiltinCastInsn.lir(null, "int", "value"));
        assertThrows(NullPointerException.class, () -> new BuiltinCastInsn<>(null, "int", value));
        var ex = assertThrows(NullPointerException.class, () -> new BuiltinCastInsn<>(missingId, "int", value));
        assertEquals("resultId must not be null", ex.getMessage());
    }

    @Test
    void nullTargetTypeNameRejected() {
        assertThrows(NullPointerException.class, () -> BuiltinCastInsn.lir("result", null, "value"));
        assertThrows(NullPointerException.class,
                () -> new BuiltinCastInsn<>(new LirSlot("result"), null, new LirSlot("value")));
    }

    @Test
    void nullValueIdRejected() {
        var result = new LirSlot("result");
        var missingId = new LirSlot(null);
        assertThrows(NullPointerException.class, () -> BuiltinCastInsn.lir("result", "int", null));
        assertThrows(NullPointerException.class, () -> new BuiltinCastInsn<>(result, "int", null));
        var ex = assertThrows(NullPointerException.class, () -> new BuiltinCastInsn<>(result, "int", missingId));
        assertEquals("valueId must not be null", ex.getMessage());
    }

    @Test
    void blankSlotIdsAreAllowedAtConstruction() {
        var result = new LirSlot("");
        var value = new LirSlot(" ");
        for (var insn : List.of(new BuiltinCastInsn<>(result, "int", value), BuiltinCastInsn.lir("", "int", " "))) {
            assertEquals(result, insn.result());
            assertEquals(value, insn.value());
        }
    }

    // --- Negative: parse errors ---

    @Test
    void parseMissingResultFails() {
        var ex = assertThrows(LirInsnParsingException.class,
                () -> parse("builtin_cast \"int\" $value;\n"));
        assertTrue(ex.getMessage().contains("requires a result"), ex.getMessage());
    }

    @Test
    void parseMissingStringOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = builtin_cast $value;\n"));
    }

    @Test
    void parseMissingVariableOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = builtin_cast \"int\";\n"));
    }

    @Test
    void parseExtraOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = builtin_cast \"int\" $x $y;\n"));
    }

    @Test
    void parseInvalidOperandKindFails() {
        // First operand must be string; bare identifier is not accepted.
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = builtin_cast int $x;\n"));
    }

    // --- Contract boundaries: this opcode is not for Object / is-test / pack ---

    @Test
    void objectCastIsSeparateOpcode() {
        assertNotEquals(GdInstruction.OBJECT_CAST, GdInstruction.BUILTIN_CAST);
        assertEquals("object_cast", GdInstruction.OBJECT_CAST.opcode());
        assertEquals("builtin_cast", GdInstruction.BUILTIN_CAST.opcode());
    }
}
