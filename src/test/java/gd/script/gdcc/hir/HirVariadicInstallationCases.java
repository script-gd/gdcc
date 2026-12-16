package gd.script.gdcc.hir;

import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;

import java.util.AbstractList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

interface HirVariadicInstallationCases {
    @Test
    default void variadicAppendRejectsReentrantFreezeWithoutInstalling() {
        assertAtomicInstallation(HirFunction::appendInstruction, (function, _) -> function.freeze(), false);
    }

    @Test
    default void variadicInsertRejectsReentrantThawWithoutInstalling() {
        assertAtomicInstallation((function, entry, instruction) -> function.insertInstruction(entry, 1, instruction),
                (function, _) -> function.thaw(), false);
    }

    @Test
    default void variadicReplaceRejectsReentrantWriteWithoutRemovingTheOriginal() {
        assertAtomicInstallation((function, entry, instruction) -> function.replaceInstruction(entry, 1, instruction),
                HirFunction::clearTerminator, true);
    }

    private static void assertAtomicInstallation(Installation install,
                                                 BiConsumer<HirFunction, BlockId> onCopy, boolean replacesOriginal) {
        var function = HirFunction.create("variadicInstall", new HirFunctionSignature(List.of(),
                List.of(), GdVoidType.VOID, null));
        var entry = function.allocateBlock("entry");
        function.addBlock(entry, List.of());
        function.setEntryBlock(entry);
        var source = new HirDef(function.allocateValue("source"), GdIntType.INT, TRIVIAL);
        var prior = new HirDef(function.allocateValue("prior"), GdIntType.INT, TRIVIAL);
        var converted = new HirDef(function.allocateValue("converted"), GdFloatType.FLOAT, TRIVIAL);
        var sourceInstruction = new LiteralIntInsn<>(source, 1L);
        var priorInstruction = new LiteralIntInsn<>(prior, 2L);
        var terminator = new ReturnInsn<Hir>(null);
        function.appendInstruction(entry, sourceInstruction);
        function.appendInstruction(entry, priorInstruction);
        function.setTerminator(entry, terminator);

        var use = new HirUse(source.id());
        var args = new AbstractList<Operand<Hir>>() {
            @Override
            public Operand<Hir> get(int index) {
                Objects.checkIndex(index, size());
                onCopy.accept(function, entry);
                return use;
            }

            @Override
            public int size() {
                return 1;
            }
        };
        var attempt = new CallIntrinsicInsn<>(converted, "c_int_to_float", args);
        assertThrows(IllegalStateException.class, () -> install.apply(function, entry, attempt));
        assertFalse(function.isFrozen());
        var block = function.blocks().getFirst();
        var instructions = block.instructions();
        assertEquals(2, instructions.size());
        assertSame(sourceInstruction, instructions.getFirst());
        assertSame(priorInstruction, instructions.getLast());
        assertSame(terminator, block.terminator());
        assertEquals("prior", function.valueName(prior.id()));
        assertNull(function.valueName(converted.id()));

        install.apply(function, entry, new CallIntrinsicInsn<>(converted, "c_int_to_float", List.of(use)));
        assertEquals(replacesOriginal ? 2 : 3, instructions.size());
        assertEquals("converted", function.valueName(converted.id()));
        assertEquals(replacesOriginal ? null : "prior", function.valueName(prior.id()));
        assertSame(function, function.freeze());
    }

    @FunctionalInterface
    interface Installation {
        void apply(HirFunction function, BlockId entry, CallIntrinsicInsn<Hir> instruction);
    }
}
