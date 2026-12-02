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

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// Anchors the frozen LIR contract for `construct_container_literal`.
///
/// Covers opcode shape, slot-only operands, empty varargs, order-preserving
/// serialize/parse round-trip, and negative parse/construction cases.
class ConstructContainerLiteralInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static ConstructContainerLiteralInsn<Lir> requireContainerLiteral(LirInstruction<Lir> insn) {
        assertInstanceOf(ConstructContainerLiteralInsn.class, insn);
        return (ConstructContainerLiteralInsn<Lir>) insn;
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

    @Test
    void opcodeIsConstructContainerLiteral() {
        var insn = ConstructContainerLiteralInsn.lir("result", List.of(new LirSlot("a")));
        assertEquals(GdInstruction.CONSTRUCT_CONTAINER_LITERAL, insn.opcode());
        assertEquals("construct_container_literal", insn.opcode().opcode());
    }

    @Test
    void implementsConstructionInstruction() {
        assertInstanceOf(
                ConstructionInstruction.class,
                ConstructContainerLiteralInsn.lir("r", List.of())
        );
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        var declared = GdInstruction.CONSTRUCT_CONTAINER_LITERAL.operandKinds();
        assertEquals(List.of(OperandKind.VARARGS), declared);
        assertEquals(0, GdInstruction.CONSTRUCT_CONTAINER_LITERAL.minOperands());
        assertEquals(Integer.MAX_VALUE, GdInstruction.CONSTRUCT_CONTAINER_LITERAL.maxOperands());
        assertEquals(ReturnKind.REQUIRED, GdInstruction.CONSTRUCT_CONTAINER_LITERAL.returnKind());
    }

    @Test
    void preservesOperandOrder() {
        var insn = ConstructContainerLiteralInsn.lir(
                "result",
                List.of(
                        new LirSlot("e0"),
                        new LirSlot("e1"),
                        new LirSlot("e2")
                )
        );
        assertEquals(
                List.of(new LirSlot("e0"), new LirSlot("e1"), new LirSlot("e2")),
                LirInstructionOps.operands(insn)
        );
    }

    @Test
    void emptyOperandsAreLegal() {
        var insn = ConstructContainerLiteralInsn.lir("empty", List.of());
        assertTrue(LirInstructionOps.operands(insn).isEmpty());
        assertEquals("$empty = construct_container_literal;\n", serialize(insn));
    }

    @Test
    void serializesArrayElementOrder() {
        var insn = ConstructContainerLiteralInsn.lir(
                "arr",
                List.of(new LirSlot("a"), new LirSlot("b"))
        );
        assertEquals("$arr = construct_container_literal $a $b;\n", serialize(insn));
    }

    @Test
    void serializesDictionaryKeyValueOrder() {
        var insn = ConstructContainerLiteralInsn.lir(
                "dict",
                List.of(
                        new LirSlot("k0"),
                        new LirSlot("v0"),
                        new LirSlot("k1"),
                        new LirSlot("v1")
                )
        );
        assertEquals(
                "$dict = construct_container_literal $k0 $v0 $k1 $v1;\n",
                serialize(insn)
        );
    }

    @Test
    void parsesEmptyOperands() {
        var insns = parse("$empty = construct_container_literal;\n");
        assertEquals(1, insns.size());
        var insn = requireContainerLiteral(insns.getFirst());
        assertEquals(new LirSlot("empty"), insn.result());
        assertTrue(LirInstructionOps.operands(insn).isEmpty());
    }

    @Test
    void parsesArrayOperandOrder() {
        var insns = parse("$arr = construct_container_literal $e0 $e1 $e2;\n");
        var insn = requireContainerLiteral(insns.getFirst());
        assertEquals(
                List.of(new LirSlot("e0"), new LirSlot("e1"), new LirSlot("e2")),
                LirInstructionOps.operands(insn)
        );
    }

    @Test
    void parsesDictionaryKeyValueOrderWithEvenCount() {
        var insns = parse("$d = construct_container_literal $k0 $v0 $k1 $v1;\n");
        var insn = requireContainerLiteral(insns.getFirst());
        var operands = LirInstructionOps.operands(insn);
        assertEquals(4, operands.size());
        assertEquals(new LirSlot("k0"), operands.get(0));
        assertEquals(new LirSlot("v0"), operands.get(1));
        assertEquals(new LirSlot("k1"), operands.get(2));
        assertEquals(new LirSlot("v1"), operands.get(3));
    }

    @Test
    void roundTripPreservesArrayOrder() {
        var original = ConstructContainerLiteralInsn.lir(
                "result",
                List.of(new LirSlot("a"), new LirSlot("b"), new LirSlot("c"))
        );
        var parsed = requireContainerLiteral(parse(serialize(original)).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed), () -> "round-trip failed: " + serialize(original));
    }

    @Test
    void roundTripPreservesDictionaryOrder() {
        var original = ConstructContainerLiteralInsn.lir(
                "result",
                List.of(
                        new LirSlot("k0"),
                        new LirSlot("v0"),
                        new LirSlot("k1"),
                        new LirSlot("v1")
                )
        );
        var parsed = requireContainerLiteral(parse(serialize(original)).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed));
    }

    @Test
    void roundTripEmptyOperands() {
        var original = ConstructContainerLiteralInsn.lir("empty", List.of());
        var parsed = requireContainerLiteral(parse(serialize(original)).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed));
    }

    @Test
    void rejectsNonVariableOperandInRecord() {
        var ex = assertThrows(
                IllegalArgumentException.class,
                () -> new ConstructContainerLiteralInsn<>(
                        new LirSlot("r"),
                        List.of(new LirSlot("ok"), new StringValue<>("bad"))
                )
        );
        assertTrue(ex.getMessage().contains("VariableOperand"), ex.getMessage());
    }

    @Test
    void parseRejectsStringOperand() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$r = construct_container_literal \"bad\";\n")
        );
        assertTrue(
                ex.getMessage().contains("variable") || ex.getMessage().contains("Expected"),
                ex.getMessage()
        );
    }

    @Test
    void parseRejectsIntOperand() {
        assertThrows(
                LirInsnParsingException.class,
                () -> parse("$r = construct_container_literal 1;\n")
        );
    }

    @Test
    void parseWithoutResultProducesNullResultId() {
        // Parser currently permits a null resultId for REQUIRED construction opcodes;
        // backend rejects missing / ref / non-container results at codegen time.
        var insn = requireContainerLiteral(parse("construct_container_literal $a;\n").getFirst());
        assertNull(insn.result());
        assertEquals(1, LirInstructionOps.operands(insn).size());
    }

    @Test
    void doesNotCollideWithEmptyConstructArrayOpcode() {
        assertNotEquals(GdInstruction.CONSTRUCT_ARRAY, GdInstruction.CONSTRUCT_CONTAINER_LITERAL);
        assertNotEquals(GdInstruction.CONSTRUCT_DICTIONARY, GdInstruction.CONSTRUCT_CONTAINER_LITERAL);
        assertEquals("construct_array", GdInstruction.CONSTRUCT_ARRAY.opcode());
        assertEquals("construct_container_literal", GdInstruction.CONSTRUCT_CONTAINER_LITERAL.opcode());
    }
}
