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

/// Anchors the frozen LIR contract for `object_cast`.
/// Text opcode and operand layout use `$value`; Java API exposes the use as [ObjectCastInsn#value()].
class ObjectCastInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static ObjectCastInsn<Lir> requireObjectCast(LirInstruction<Lir> insn) {
        assertInstanceOf(ObjectCastInsn.class, insn);
        return (ObjectCastInsn<Lir>) insn;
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
    void opcodeIsObjectCast() {
        var insn = ObjectCastInsn.lir("result", "Node2D", "value");
        assertEquals(GdInstruction.OBJECT_CAST, insn.opcode());
        assertEquals("object_cast", insn.opcode().opcode());
    }

    @Test
    void javaApiExposesValueUse() {
        var insn = ObjectCastInsn.lir("result", "Node", "src");
        assertEquals(new LirSlot("src"), insn.value());
        // Operand layout still STRING + VARIABLE (text-compatible with pre-rename LIR).
        var second = assertInstanceOf(LirSlot.class, LirInstructionOps.operands(insn).get(1));
        assertEquals("src", second.id());
    }

    @Test
    void operandStructureIsStringThenVariable() {
        var insn = ObjectCastInsn.lir("result", "CharacterBody2D", "obj");
        var operands = LirInstructionOps.operands(insn);
        assertEquals(2, operands.size());
        assertEquals(new StringValue<Lir>("CharacterBody2D"), operands.getFirst());
        assertEquals(new LirSlot("obj"), operands.get(1));
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        assertEquals(List.of(OperandKind.STRING, OperandKind.VARIABLE),
                GdInstruction.OBJECT_CAST.operandKinds());
        assertEquals(2, GdInstruction.OBJECT_CAST.minOperands());
        assertEquals(2, GdInstruction.OBJECT_CAST.maxOperands());
    }

    @Test
    void returnKindIsOptional() {
        assertEquals(ReturnKind.OPTIONAL, GdInstruction.OBJECT_CAST.returnKind());
    }

    @Test
    void implementsTypeInstructionGrouping() {
        assertInstanceOf(TypeInstruction.class, ObjectCastInsn.lir("r", "Node", "v"));
    }

    // --- className is opaque canonical text at LIR layer ---

    @ParameterizedTest
    @ValueSource(strings = {
            "Object",
            "Node",
            "Node2D",
            "RefCounted",
            "Outer__sub__Inner",
    })
    void classNameVariantsPreserveOpaqueText(String className) {
        var insn = ObjectCastInsn.lir("result", className, "value");
        assertEquals(className, insn.className());
        assertEquals(new StringValue<Lir>(className), LirInstructionOps.operands(insn).getFirst());
    }

    // --- Serialization (text format stable across rename) ---

    @Test
    void serializesToDocumentedFormat() {
        var insn = ObjectCastInsn.lir("result", "Node2D", "value");
        assertEquals("$result = object_cast \"Node2D\" $value;\n", serialize(insn));
    }

    @Test
    void serializesInnerClassCanonicalNameUnchanged() {
        var insn = ObjectCastInsn.lir("r", "Outer__sub__Inner", "v");
        assertEquals("$r = object_cast \"Outer__sub__Inner\" $v;\n", serialize(insn));
    }

    // --- Parsing ---

    @Test
    void parsesObjectCastWithValueId() {
        var insns = parse("$result = object_cast \"Node2D\" $value;\n");
        assertEquals(1, insns.size());
        var insn = requireObjectCast(insns.getFirst());
        assertAll(
                () -> assertEquals(new LirSlot("result"), insn.result()),
                () -> assertEquals("Node2D", insn.className()),
                () -> assertEquals(new LirSlot("value"), insn.value())
        );
    }

    @Test
    void parsesCanonicalInnerClassNameWithoutRewriting() {
        var insns = parse("$r = object_cast \"Outer__sub__Inner\" $obj;\n");
        var insn = requireObjectCast(insns.getFirst());
        assertEquals("Outer__sub__Inner", insn.className());
        assertEquals(new LirSlot("obj"), insn.value());
    }

    // --- Round-trip ---

    @ParameterizedTest
    @ValueSource(strings = {"Node", "Node2D", "Outer__sub__Inner", "RefCounted"})
    void roundTripPreservesInstruction(String className) {
        var original = ObjectCastInsn.lir("result", className, "value");
        var text = serialize(original);
        var parsed = requireObjectCast(parse(text).getFirst());

        assertTrue(LirInstructionOps.checkEquals(original, parsed),
                () -> "Round-trip failed for class '" + className + "': " + text);
    }

    // --- Optional result ---

    @Test
    void nullResultIdAllowed() {
        var insn = ObjectCastInsn.lir(null, "Node", "value");
        assertNull(insn.result());
        assertEquals("Node", insn.className());
        assertEquals(new LirSlot("value"), insn.value());
    }

    @Test
    void nullResultIdSerializesWithoutAssignmentPrefix() {
        var insn = ObjectCastInsn.lir(null, "Node", "value");
        assertEquals("object_cast \"Node\" $value;\n", serialize(insn));
    }

    @Test
    void parsesWithoutResultAssignment() {
        var insns = parse("object_cast \"Node\" $value;\n");
        var insn = requireObjectCast(insns.getFirst());
        assertNull(insn.result());
        assertEquals("Node", insn.className());
        assertEquals(new LirSlot("value"), insn.value());
    }

    // --- Negative: null fields ---

    @Test
    void nullClassNameRejected() {
        assertThrows(NullPointerException.class,
                () -> new ObjectCastInsn<>(new LirSlot("result"), null, new LirSlot("value")));
    }

    @Test
    void nullValueIdRejected() {
        var result = new LirSlot("result");
        var missingId = new LirSlot(null);
        assertThrows(NullPointerException.class, () -> new ObjectCastInsn<>(result, "Node", null));
        assertThrows(NullPointerException.class, () -> new ObjectCastInsn<>(result, "Node", missingId));
    }

    // --- Negative: parse errors ---

    @Test
    void parseMissingStringOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = object_cast $value;\n"));
    }

    @Test
    void parseMissingVariableOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = object_cast \"Node\";\n"));
    }

    @Test
    void parseExtraOperandFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = object_cast \"Node\" $x $y;\n"));
    }

    @Test
    void parseInvalidOperandKindFails() {
        assertThrows(LirInsnParsingException.class,
                () -> parse("$r = object_cast Node $x;\n"));
    }

    // --- Rename / separation from builtin_cast ---

    @Test
    void isSeparateFromBuiltinCast() {
        assertNotEquals(GdInstruction.BUILTIN_CAST, GdInstruction.OBJECT_CAST);
        var objectCast = ObjectCastInsn.lir("r", "Node", "v");
        var builtinCast = BuiltinCastInsn.lir("r", "int", "v");
        assertNotEquals(objectCast.opcode(), builtinCast.opcode());
    }
}
