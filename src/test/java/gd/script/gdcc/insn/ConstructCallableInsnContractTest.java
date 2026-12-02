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

/// Anchors the frozen LIR contract for `construct_callable`.
///
/// Covers opcode shape, `(receiver, method_name)` operands, serialize/parse round-trip,
/// and rejection of the old one-operand form.
class ConstructCallableInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static ConstructCallableInsn<Lir> requireConstructCallable(LirInstruction<Lir> insn) {
        assertInstanceOf(ConstructCallableInsn.class, insn);
        return (ConstructCallableInsn<Lir>) insn;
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
    void opcodeIsConstructCallable() {
        var insn = ConstructCallableInsn.lir("result", "self", "_handler");
        assertEquals(GdInstruction.CONSTRUCT_CALLABLE, insn.opcode());
        assertEquals("construct_callable", insn.opcode().opcode());
    }

    @Test
    void implementsConstructionInstruction() {
        assertInstanceOf(ConstructionInstruction.class, ConstructCallableInsn.lir("r", "self", "_handler"));
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        var declared = GdInstruction.CONSTRUCT_CALLABLE.operandKinds();
        assertEquals(List.of(OperandKind.VARIABLE, OperandKind.STRING), declared);
        assertEquals(2, GdInstruction.CONSTRUCT_CALLABLE.minOperands());
        assertEquals(2, GdInstruction.CONSTRUCT_CALLABLE.maxOperands());
        assertEquals(ReturnKind.REQUIRED, GdInstruction.CONSTRUCT_CALLABLE.returnKind());
    }

    @Test
    void operandsAreReceiverThenMethodName() {
        var insn = ConstructCallableInsn.lir("cb", "recv", "_handler");
        var operands = LirInstructionOps.operands(insn);
        assertEquals(new LirSlot("recv"), operands.getFirst());
        assertEquals(new StringValue<Lir>("_handler"), operands.get(1));
    }

    @Test
    void serializesReceiverAndQuotedMethodName() {
        var insn = ConstructCallableInsn.lir("cb", "recv", "_handler");
        assertEquals("$cb = construct_callable $recv \"_handler\";\n", serialize(insn));
    }

    @Test
    void parsesReceiverAndQuotedMethodName() {
        var insns = parse("$cb = construct_callable $self \"_handler\";\n");
        assertEquals(1, insns.size());
        var insn = requireConstructCallable(insns.getFirst());
        assertEquals(new LirSlot("cb"), insn.result());
        assertEquals(new LirSlot("self"), insn.receiver());
        assertEquals("_handler", insn.methodName());
    }

    @Test
    void roundTripPreservesOperands() {
        var original = ConstructCallableInsn.lir("result", "other", "ready");
        var parsed = requireConstructCallable(parse(serialize(original)).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed), () -> "round-trip failed: " + serialize(original));
    }

    @Test
    void parseRejectsOldOneOperandForm() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_callable \"_handler\";\n")
        );
        assertTrue(ex.getMessage().contains("operand"), ex.getMessage());
    }

    @Test
    void parseRejectsMissingMethodName() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_callable $self;\n")
        );
        assertTrue(ex.getMessage().contains("operand"), ex.getMessage());
    }

    @Test
    void parseRejectsStringReceiver() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_callable \"self\" \"_handler\";\n")
        );
        assertTrue(
                ex.getMessage().contains("variable") || ex.getMessage().contains("Expected"),
                ex.getMessage()
        );
    }

    @Test
    void parseRejectsVariableMethodName() {
        assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_callable $self $name;\n")
        );
    }

    @Test
    void doesNotCollideWithConstructSignalOpcode() {
        assertNotEquals(GdInstruction.CONSTRUCT_CALLABLE, GdInstruction.CONSTRUCT_SIGNAL);
        assertEquals("construct_callable", GdInstruction.CONSTRUCT_CALLABLE.opcode());
        assertEquals("construct_signal", GdInstruction.CONSTRUCT_SIGNAL.opcode());
    }
}
