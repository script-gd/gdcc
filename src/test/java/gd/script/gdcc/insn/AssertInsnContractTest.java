package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GdInstruction.OperandKind;
import gd.script.gdcc.enums.GdInstruction.ReturnKind;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnParser;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnSerializer;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/// Anchors the frozen LIR contract for `assert` (`gdcc_low_ir.md` §Misc Instructions):
/// `assert $<cond>` / `assert $<cond> $<msg>` with 1..2 VARIABLE operands, no result,
/// no lifecycle provenance. Condition-is-bool and message-is-String rules are
/// deliberately NOT checked here — they are backend generator validation.
class AssertInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static AssertInsn<Lir> requireAssert(LirInstruction<Lir> insn) {
        assertInstanceOf(AssertInsn.class, insn);
        return (AssertInsn<Lir>) insn;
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
    void opcodeIsAssert() {
        var insn = AssertInsn.lir("cond", null);
        assertEquals(GdInstruction.ASSERT, insn.opcode());
        assertEquals("assert", insn.opcode().opcode());
    }

    @Test
    void operandStructureOmitsMessageWhenNull() {
        var insn = AssertInsn.lir("cond", null);
        var operands = LirInstructionOps.operands(insn);
        assertEquals(1, operands.size());
        assertEquals("cond", assertInstanceOf(LirSlot.class, operands.getFirst()).id());
    }

    @Test
    void operandStructureIncludesMessageWhenPresent() {
        var insn = AssertInsn.lir("cond", "msg");
        var operands = LirInstructionOps.operands(insn);
        assertEquals(2, operands.size());
        assertEquals("cond", assertInstanceOf(LirSlot.class, operands.getFirst()).id());
        assertEquals("msg", assertInstanceOf(LirSlot.class, operands.get(1)).id());
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        assertEquals(List.of(OperandKind.VARIABLE, OperandKind.VARIABLE), GdInstruction.ASSERT.operandKinds());
        assertEquals(1, GdInstruction.ASSERT.minOperands());
        assertEquals(2, GdInstruction.ASSERT.maxOperands());
    }

    @Test
    void returnKindIsNone() {
        assertEquals(ReturnKind.NONE, GdInstruction.ASSERT.returnKind());
    }

    @Test
    void implementsMiscInstructionAndIsNotLifecycle() {
        LirInstruction<Lir> insn = AssertInsn.lir("cond", null);
        assertInstanceOf(MiscInstruction.class, insn);
        assertFalse(insn instanceof LifecycleInstruction<Lir>);
        assertFalse(insn instanceof ControlFlowInstruction<Lir>);
    }

    @Test
    void resultIdIsAlwaysNull() {
        assertNull(AssertInsn.lir("cond", "msg").result());
    }

    // --- Serialization ---

    @Test
    void serializesConditionOnlyToDocumentedFormat() {
        assertEquals("assert $cond;\n", serialize(AssertInsn.lir("cond", null)));
    }

    @Test
    void serializesConditionAndMessageToDocumentedFormat() {
        assertEquals("assert $cond $msg;\n", serialize(AssertInsn.lir("cond", "msg")));
    }

    // --- Parsing ---

    @Test
    void parsesAssertWithConditionOnly() {
        var insns = parse("assert $cond;\n");
        assertEquals(1, insns.size());
        var insn = requireAssert(insns.getFirst());
        assertAll(
                () -> assertNull(insn.result()),
                () -> assertEquals(new LirSlot("cond"), insn.condition()),
                () -> assertNull(insn.message())
        );
    }

    @Test
    void parsesAssertWithConditionAndMessage() {
        var insns = parse("assert $cond $msg;\n");
        assertEquals(1, insns.size());
        var insn = requireAssert(insns.getFirst());
        assertAll(
                () -> assertNull(insn.result()),
                () -> assertEquals(new LirSlot("cond"), insn.condition()),
                () -> assertEquals(new LirSlot("msg"), insn.message())
        );
    }

    @Test
    void parseResultPrefixIsDiscarded() {
        // Official contract: ReturnKind.NONE is not enforced by the generic parser.
        // Concrete AssertInsn always reports no result; the `$r =` prefix is silently
        // discarded at toConcrete() and is not a backend fail-fast.
        var insn = requireAssert(parse("$r = assert $cond;\n").getFirst());
        assertNull(insn.result());
        assertEquals(new LirSlot("cond"), insn.condition());
        assertEquals("assert $cond;\n", serialize(insn));
    }

    // --- Round-trip ---

    @Test
    void roundTripPreservesConditionOnly() {
        var original = AssertInsn.lir("cond", null);
        var text = serialize(original);
        var parsed = requireAssert(parse(text).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed), () -> "Round-trip failed: " + text);
    }

    @Test
    void roundTripPreservesConditionAndMessage() {
        var original = AssertInsn.lir("cond", "msg");
        var text = serialize(original);
        var parsed = requireAssert(parse(text).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed), () -> "Round-trip failed: " + text);
    }

    // --- Not a terminator ---

    @Test
    void assertIsNotABlockTerminator() {
        var block = new LirBasicBlock("entry", List.of(
                AssertInsn.lir("cond", null),
                ReturnInsn.lir(null)
        ));
        assertEquals(2, block.getInstructionCount());
        assertInstanceOf(ReturnInsn.class, block.getTerminator());
        assertInstanceOf(AssertInsn.class, block.getNonTerminatorInstructions().getFirst());
    }

    @Test
    void assertAloneDoesNotSatisfyTerminatorRequirement() {
        var block = new LirBasicBlock("entry", List.of(AssertInsn.lir("cond", "msg")));
        assertNull(block.getTerminator());
    }

    // --- Negative: null fields ---

    @Test
    void nullConditionIdRejectedByRecord() {
        var missingId = new LirSlot(null);
        assertThrows(NullPointerException.class, () -> AssertInsn.lir(null, null));
        assertThrows(NullPointerException.class, () -> new AssertInsn<Lir>(null, null));
        var ex = assertThrows(NullPointerException.class, () -> new AssertInsn<>(missingId, null));
        assertEquals("conditionId must not be null", ex.getMessage());
    }

    @Test
    void blankConditionIdIsAllowedAtConstruction() {
        assertEquals(new LirSlot(" "), new AssertInsn<>(new LirSlot(" "), null).condition());
        assertEquals(new LirSlot(""), AssertInsn.lir("", null).condition());
    }

    @Test
    void nullMessageIdIsAllowed() {
        var insn = AssertInsn.lir("cond", null);
        assertNull(insn.message());
        assertEquals(1, LirInstructionOps.operands(insn).size());
    }

    // --- Negative: parse errors ---

    @Test
    void parseMissingOperandFails() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert;\n"));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    void parseExtraOperandFails() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert $c $m $extra;\n"));
        assertTrue(ex.reason.contains("Invalid operand count"), ex.reason);
    }

    @Test
    void parseNonVariableConditionFails() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert true;\n"));
        assertTrue(ex.reason.contains("Expected variable operand"), ex.reason);
    }

    @Test
    void parseNonVariableMessageFails() {
        var ex = assertThrows(LirInsnParsingException.class, () -> parse("assert $cond \"msg\";\n"));
        assertTrue(ex.reason.contains("Expected variable operand"), ex.reason);
    }
}
