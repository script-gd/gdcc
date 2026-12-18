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

/// Anchors the frozen LIR contract for `construct_standalone_callable`.
class ConstructStandaloneCallableInsnContractTest {

    private static List<LirInstruction<Lir>> parse(String input) {
        return new SimpleLirBlockInsnParser().parse(new StringReader(input));
    }

    private static ConstructStandaloneCallableInsn<Lir> requireStandaloneCallable(LirInstruction<Lir> insn) {
        assertInstanceOf(ConstructStandaloneCallableInsn.class, insn);
        return (ConstructStandaloneCallableInsn<Lir>) insn;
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
    void opcodeIsConstructStandaloneCallable() {
        var insn = ConstructStandaloneCallableInsn.lir("cb", StandaloneCallableKind.UTILITY, "", "print");
        assertEquals(GdInstruction.CONSTRUCT_STANDALONE_CALLABLE, insn.opcode());
        assertEquals("construct_standalone_callable", insn.opcode().opcode());
    }

    @Test
    void implementsConstructionInstruction() {
        assertInstanceOf(
                ConstructionInstruction.class,
                ConstructStandaloneCallableInsn.lir("r", StandaloneCallableKind.UTILITY, "", "print")
        );
    }

    @Test
    void operandKindsMatchEnumDeclaration() {
        var declared = GdInstruction.CONSTRUCT_STANDALONE_CALLABLE.operandKinds();
        assertEquals(List.of(OperandKind.STRING, OperandKind.STRING, OperandKind.STRING), declared);
        assertEquals(3, GdInstruction.CONSTRUCT_STANDALONE_CALLABLE.minOperands());
        assertEquals(3, GdInstruction.CONSTRUCT_STANDALONE_CALLABLE.maxOperands());
        assertEquals(ReturnKind.REQUIRED, GdInstruction.CONSTRUCT_STANDALONE_CALLABLE.returnKind());
    }

    @Test
    void serializesKindOwnerAndName() {
        var insn = ConstructStandaloneCallableInsn.lir(
                "cb",
                StandaloneCallableKind.STATIC_GDCC,
                "Worker",
                "build"
        );
        assertEquals("$cb = construct_standalone_callable \"static_gdcc\" \"Worker\" \"build\";\n", serialize(insn));
    }

    @Test
    void parsesUtilityWithEmptyOwner() {
        var insn = requireStandaloneCallable(
                parse("$cb = construct_standalone_callable \"utility\" \"\" \"print\";\n").getFirst()
        );
        assertEquals(new LirSlot("cb"), insn.result());
        assertEquals(StandaloneCallableKind.UTILITY, insn.kind());
        assertEquals("", insn.ownerName());
        assertEquals("print", insn.callableName());
    }

    @Test
    void normalizesBlankUtilityOwnerInLir() {
        var parsed = parse("$cb = construct_standalone_callable \"utility\" \" \" \"print\";\n");
        assertEquals("", requireStandaloneCallable(parsed.getFirst()).ownerName());
        assertEquals("", ConstructStandaloneCallableInsn.lir(null, StandaloneCallableKind.UTILITY, "\t", "print").ownerName());
    }

    @Test
    void roundTripPreservesOperands() {
        var original = ConstructStandaloneCallableInsn.lir(
                "result",
                StandaloneCallableKind.STATIC_ENGINE,
                "JSON",
                "parse_string"
        );
        var parsed = requireStandaloneCallable(parse(serialize(original)).getFirst());
        assertTrue(LirInstructionOps.checkEquals(original, parsed), () -> "round-trip failed: " + serialize(original));
    }

    @Test
    void parseRejectsUnknownKind() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_standalone_callable \"lambda\" \"\" \"print\";\n")
        );
        assertTrue(ex.getMessage().contains("unknown construct_standalone_callable kind"), ex.getMessage());
    }

    @Test
    void parseRejectsMissingOwnerForStaticKind() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_standalone_callable \"static_gdcc\" \"\" \"build\";\n")
        );
        assertTrue(ex.getMessage().contains("owner must not be blank"), ex.getMessage());
    }

    @Test
    void parseRejectsUtilityWithOwner() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_standalone_callable \"utility\" \"Global\" \"print\";\n")
        );
        assertTrue(ex.getMessage().contains("utility owner must be empty"), ex.getMessage());
    }

    @Test
    void parseRejectsEmptyCallableName() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_standalone_callable \"utility\" \"\" \"\";\n")
        );
        assertTrue(ex.getMessage().contains("callableName"), ex.getMessage());
    }

    @Test
    void parseRejectsMissingOperand() {
        var ex = assertThrows(
                LirInsnParsingException.class,
                () -> parse("$cb = construct_standalone_callable \"utility\" \"print\";\n")
        );
        assertTrue(ex.getMessage().contains("operand"), ex.getMessage());
    }

    @Test
    void operandsAreKindThenOwnerThenName() {
        var insn = ConstructStandaloneCallableInsn.lir("cb", StandaloneCallableKind.UTILITY, "", "lerp");
        var operands = LirInstructionOps.operands(insn);
        assertEquals(new StringValue<Lir>("utility"), operands.get(0));
        assertEquals(new StringValue<Lir>(""), operands.get(1));
        assertEquals(new StringValue<Lir>("lerp"), operands.get(2));
    }
}
