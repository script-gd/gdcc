package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.exception.InvalidControlFlowGraphException;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.type.GdIntType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SharedSeedInstructionTest {
    @Test
    void hirLiteralKeepsItsTypedDefinition() {
        var id = HirFunctionDomain.create().allocateValue();
        HirInstruction<Hir> instruction =
                new LiteralIntInsn<>(new HirDef(id, GdIntType.INT, HirOwnership.TRIVIAL), 7L);

        var result = assertInstanceOf(HirDef.class, instruction.result());
        assertSame(id, result.id());
        assertSame(GdIntType.INT, result.type());
        assertEquals(GdInstruction.LITERAL_INT, instruction.opcode());
        assertEquals(7L, assertInstanceOf(LiteralIntInsn.class, instruction).value());
    }

    @Test
    void hirTerminatorsKeepSeparateArgumentsForEdgesToTheSameTarget() {
        var domain = HirFunctionDomain.create();
        var target = domain.allocateBlock();
        var condition = new HirUse(domain.allocateValue());
        var first = new HirUse(domain.allocateValue());
        var second = new HirUse(domain.allocateValue());
        var yes = new HirEdge(target, List.of(first, second));
        var no = new HirEdge(target, List.of(second, first));

        var jump = new GotoInsn<>(yes);
        var branch = new GoIfInsn<>(condition, yes, no);
        var returnValue = new ReturnInsn<>(first);
        var returnVoid = new ReturnInsn<Hir>(null);
        List<HirTerminator<Hir>> terminators = List.of(jump, branch, returnValue, returnVoid);

        assertSame(yes, jump.target());
        assertEquals(condition, branch.condition());
        var trueEdge = assertInstanceOf(HirEdge.class, branch.yes());
        var falseEdge = assertInstanceOf(HirEdge.class, branch.no());
        assertSame(target, trueEdge.targetBlockId());
        assertSame(target, falseEdge.targetBlockId());
        assertEquals(List.of(first, second), trueEdge.args());
        assertEquals(List.of(second, first), falseEdge.args());
        assertEquals(first, returnValue.returnValue());
        assertNull(returnVoid.returnValue());
        for (var terminator : terminators) {
            assertNull(terminator.result(), terminator.opcode().opcodeName());
        }
    }

    @Test
    void lirFactoriesUseSlotsAndBareLabels() {
        LirInstruction<Lir> literal = LiteralIntInsn.lir("0", 7L);
        LirTerminator<Lir> jump = GotoInsn.lir("+2");
        var branch = GoIfInsn.lir("cond", "+2", "3");
        LirTerminator<Lir> returnValue = ReturnInsn.lir("_return_val");
        LirTerminator<Lir> returnVoid = ReturnInsn.lir(null);

        assertEquals(new LirSlot("0"), literal.result());
        assertEquals("0", LirInstructionOps.resultId(literal));
        assertEquals(List.of(new IntValue<Lir>(7L)), LirInstructionOps.operands(literal));
        assertEquals(List.of(new LirEdge("+2")), LirInstructionOps.operands(jump));
        assertEquals(new LirSlot("cond"), branch.condition());
        assertEquals(new LirEdge("+2"), branch.yes());
        assertEquals(new LirEdge("3"), branch.no());
        assertEquals(List.of(new LirSlot("cond"), new LirEdge("+2"), new LirEdge("3")),
                LirInstructionOps.operands(branch));
        assertNull(returnValue.result());
        assertEquals(List.of(new LirSlot("_return_val")), LirInstructionOps.operands(returnValue));
        assertEquals(List.of(), LirInstructionOps.operands(returnVoid));
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    void lirFactoriesDistinguishPermissiveFixedInputsFromAbsentSlots() {
        var branch = GoIfInsn.lir(null, null, "3");
        assertEquals(new LirSlot(null), branch.condition());
        assertEquals(new LirEdge(null), branch.yes());
        assertEquals(List.of(new LirSlot(null), new LirEdge(null), new LirEdge("3")),
                LirInstructionOps.operands(branch));

        assertNull(LiteralIntInsn.lir(null, 7L).result());
        assertNull(ReturnInsn.lir(null).returnValue());

        assertAll(
                () -> assertMissingSuccessorLabel(new GotoInsn<>(branch.yes()), "goto"),
                () -> assertMissingSuccessorLabel(branch, "go_if true"),
                () -> assertMissingSuccessorLabel(new GoIfInsn<>(branch.condition(), branch.no(), branch.yes()),
                        "go_if false")
        );
    }

    private static void assertMissingSuccessorLabel(LirTerminator<Lir> terminator, String successor) {
        var block = new LirBasicBlock("entry", List.of(terminator));
        var exception = assertThrows(InvalidControlFlowGraphException.class, block::getSuccessorIds);
        assertEquals("Basic block 'entry': " + successor + " successor has no target label", exception.getMessage());
    }
}
