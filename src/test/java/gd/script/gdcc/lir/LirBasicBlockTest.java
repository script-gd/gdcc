package gd.script.gdcc.lir;

import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ReturnInsn;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class LirBasicBlockTest {
    @Test
    public void blockApi_tracksTerminatorAndSuccessors() {
        var returnBlock = new LirBasicBlock("return");
        returnBlock.appendNonTerminatorInstruction(LineNumberInsn.lir(7));
        returnBlock.setTerminator(ReturnInsn.lir(null));

        var gotoBlock = new LirBasicBlock("goto");
        gotoBlock.appendNonTerminatorInstruction(NopInsn.lir());
        gotoBlock.setTerminator(GotoInsn.lir("exit"));

        var branchBlock = new LirBasicBlock("branch");
        branchBlock.appendNonTerminatorInstruction(LineNumberInsn.lir(9));
        branchBlock.setTerminator(GoIfInsn.lir("cond", "then", "else"));

        assertAll(
                () -> assertEquals(1, returnBlock.getNonTerminatorInstructions().size()),
                () -> assertInstanceOf(ReturnInsn.class, returnBlock.getTerminator()),
                () -> assertEquals(List.of(), returnBlock.getSuccessorIds()),
                () -> assertEquals(List.of("exit"), gotoBlock.getSuccessorIds()),
                () -> assertEquals(List.of("then", "else"), branchBlock.getSuccessorIds())
        );
    }

    @Test
    public void appendNonTerminatorInstruction_insertsBeforeExistingTerminator() {
        var block = new LirBasicBlock("entry");
        block.appendNonTerminatorInstruction(LineNumberInsn.lir(1));
        block.setTerminator(ReturnInsn.lir(null));

        block.appendNonTerminatorInstruction(NopInsn.lir());

        assertAll(
                () -> assertEquals(3, block.getInstructionCount()),
                () -> assertInstanceOf(LineNumberInsn.class, block.getInstructions().getFirst()),
                () -> assertInstanceOf(NopInsn.class, block.getInstruction(1)),
                () -> assertInstanceOf(ReturnInsn.class, block.getInstruction(2))
        );

        block.clearTerminator();

        assertAll(
                () -> assertFalse(block.hasTerminator()),
                () -> assertEquals(2, block.getInstructionCount())
        );
    }

    @Test
    public void instructionsView_rejectsAppendingOrdinaryInstructionAfterTerminator() {
        var block = new LirBasicBlock("entry");
        block.setTerminator(ReturnInsn.lir(null));

        var exception = assertThrows(IllegalStateException.class,
                () -> block.appendInstruction(NopInsn.lir()));

        assertTrue(exception.getMessage().contains("terminator"), exception.getMessage());
    }

    @Test
    public void instructionsIterator_insertsBeforeTerminatorButDoesNotReplaceInstructions() {
        var first = LineNumberInsn.lir(1);
        var terminator = ReturnInsn.lir(null);
        var block = new LirBasicBlock("entry", List.of(first, terminator));
        var readOnlyView = block.getInstructions();
        var readOnlyIterator = readOnlyView.listIterator();
        var inserted = NopInsn.lir();

        assertSame(first, readOnlyIterator.next());
        assertThrows(UnsupportedOperationException.class, () -> readOnlyIterator.set(LineNumberInsn.lir(2)));
        assertThrows(UnsupportedOperationException.class, () -> readOnlyIterator.add(inserted));
        assertEquals(List.of(first, terminator), readOnlyView);

        var iterator = block.instructions().listIterator();
        assertSame(first, iterator.next());
        assertThrows(UnsupportedOperationException.class, () -> iterator.set(LineNumberInsn.lir(2)));
        iterator.add(inserted);

        assertSame(terminator, iterator.next());
        assertThrows(UnsupportedOperationException.class, () -> iterator.set(GotoInsn.lir("other")));
        var exception = assertThrows(IllegalStateException.class, () -> iterator.add(NopInsn.lir()));
        assertTrue(exception.getMessage().contains("terminator"), exception.getMessage());
        assertEquals(List.of(first, inserted, terminator), readOnlyView);
        assertSame(terminator, block.getTerminator());
    }

    @Test
    public void setTerminator_rejectsSecondTerminator() {
        var block = new LirBasicBlock("entry");
        block.setTerminator(ReturnInsn.lir(null));

        var exception = assertThrows(IllegalStateException.class,
                () -> block.setTerminator(GotoInsn.lir("other")));

        assertTrue(exception.getMessage().contains("already has a terminator"), exception.getMessage());
    }

    @Test
    public void constructor_rejectsInstructionSequenceAfterTerminator() {
        var exception = assertThrows(IllegalStateException.class,
                () -> new LirBasicBlock("entry", List.of(ReturnInsn.lir(null), NopInsn.lir())));

        assertTrue(exception.getMessage().contains("terminator"), exception.getMessage());
    }
}
