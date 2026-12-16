package gd.script.gdcc.insn.contract;

import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.Def;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirOwnership;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.Use;
import gd.script.gdcc.insn.VarargOperand;
import gd.script.gdcc.type.GdIntType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedOperandRoleTest {
    @Test
    void allocationsAreFreshAndOwnedOnlyByTheirFunctionDomain() {
        var left = HirFunctionDomain.create();
        var right = HirFunctionDomain.create();
        ValueId leftValue = left.allocateValue();
        BlockId leftBlock = left.allocateBlock();
        ValueId rightValue = right.allocateValue();
        BlockId rightBlock = right.allocateBlock();

        assertNotEquals(leftValue, left.allocateValue());
        assertNotEquals(leftBlock, left.allocateBlock());
        assertNotEquals(leftValue, rightValue);
        assertNotEquals(leftBlock, rightBlock);
        assertTrue(left.owns(leftValue));
        assertTrue(left.owns(leftBlock));
        assertTrue(right.owns(rightValue));
        assertTrue(right.owns(rightBlock));
        assertFalse(left.owns(rightValue));
        assertFalse(left.owns(rightBlock));
        assertFalse(right.owns(leftValue));
        assertFalse(right.owns(leftBlock));
    }

    @Test
    void lirSlotSharesReadAndWriteIdentityAndEdgeKeepsItsBareLabel() {
        var slot = new LirSlot(" 00 ");
        Edge<Lir> edge = new LirEdge(" 02 ");

        assertSame(assertInstanceOf(Use.class, slot), assertInstanceOf(Def.class, slot));
        assertEquals(" 00 ", LirSlot.useId(slot));
        assertEquals(" 00 ", LirSlot.defId(slot));
        assertEquals(" 02 ", assertInstanceOf(LirEdge.class, edge).label());
    }

    @Test
    void hirUseAndTypedDefinitionReferToTheSameValue() {
        var id = HirFunctionDomain.create().allocateValue();
        Use<Hir> use = new HirUse(id);
        Def<Hir> def = new HirDef(id, GdIntType.INT, HirOwnership.TRIVIAL);

        var read = assertInstanceOf(HirUse.class, use);
        var definition = assertInstanceOf(HirDef.class, def);
        assertSame(id, read.id());
        assertSame(read.id(), definition.id());
        assertSame(GdIntType.INT, definition.type());
    }

    @Test
    void hirEdgeSnapshotsOrderedArgumentsWhileLirVarargsKeepTheInputAlias() {
        var domain = HirFunctionDomain.create();
        var target = domain.allocateBlock();
        var first = new HirUse(domain.allocateValue());
        var second = new HirUse(domain.allocateValue());
        var arguments = new ArrayList<>(List.of(first, first, second));
        Edge<Hir> edge = new HirEdge(target, arguments);
        var hirEdge = assertInstanceOf(HirEdge.class, edge);
        arguments.clear();

        assertSame(target, hirEdge.targetBlockId());
        assertEquals(List.of(first, first, second), hirEdge.args());
        assertThrows(UnsupportedOperationException.class, () -> hirEdge.args().set(0, second));
        assertThrows(UnsupportedOperationException.class, () -> hirEdge.args().add(second));
        assertTrue(new HirEdge(target, List.of()).args().isEmpty());

        var slot = new LirSlot("1");
        var immediate = new IntValue<Lir>(2);
        var legacyValues = new ArrayList<Operand<Lir>>(List.of(slot, immediate));
        var inner = new VarargOperand<>(legacyValues);
        var outer = new VarargOperand<>(List.of(inner));
        assertEquals(1, outer.values().size());
        assertSame(inner, outer.values().getFirst());
        assertEquals(List.of(slot, immediate), inner.values());

        var anotherSlot = new LirSlot("3");
        legacyValues.add(anotherSlot);
        assertSame(legacyValues, inner.values());
        assertEquals(List.of(slot, immediate, anotherSlot), inner.values());
    }

    @Test
    @SuppressWarnings("DataFlowIssue")
    void hirCarriersRejectNullComponentsAndArgumentElements() {
        var domain = HirFunctionDomain.create();
        var value = domain.allocateValue();
        var block = domain.allocateBlock();
        var argumentsWithNull = new ArrayList<HirUse>();
        argumentsWithNull.add(null);

        assertThrows(NullPointerException.class, () -> new HirUse(null));
        assertThrows(NullPointerException.class, () -> new HirUse(value, null));
        assertThrows(NullPointerException.class, () -> new HirDef(value, GdIntType.INT, null));
        assertThrows(NullPointerException.class, () -> new HirDef(null, GdIntType.INT, HirOwnership.TRIVIAL));
        assertThrows(NullPointerException.class, () -> new HirDef(value, null, HirOwnership.TRIVIAL));
        assertThrows(NullPointerException.class, () -> new HirEdge(null, List.of()));
        assertThrows(NullPointerException.class, () -> new HirEdge(block, null));
        assertThrows(NullPointerException.class, () -> new HirEdge(block, argumentsWithNull));
    }
}
