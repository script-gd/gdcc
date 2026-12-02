package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;

/// An instruction shape available in the slot-based representation.
///
/// @param <P> representation phase of this instruction instance
public sealed interface LirInstruction<P extends Phase> extends Instruction<P>
        permits CallInstruction, ConstructionInstruction, CoroutineInstruction, IndexingInstruction, LirTerminator,
        LoadStoreInstruction, MiscInstruction, NewDataInstruction, TypeInstruction {
    @Override
    GdInstruction opcode();
}
