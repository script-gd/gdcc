package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;

public final class NopInsnGen implements CInsnGen<NopInsn<Lir>> {
    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.NOP);
    }
}
