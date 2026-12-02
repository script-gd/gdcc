package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;

import static gd.script.gdcc.insn.LirSlot.useId;

/// Lowers `assert_object_live` to an explicit hard-fail guard.
/// The guard stays visible in generated C so later optimization passes can model its error edge.
public final class AssertObjectLiveInsnGen implements CInsnGen<AssertObjectLiveInsn<Lir>> {
    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.ASSERT_OBJECT_LIVE);
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var insn = bodyBuilder.getCurrentInsn(this);
        var variable = bodyBuilder.func().getVariableById(useId(insn.object()));
        if (variable == null) {
            throw bodyBuilder.invalidInsn("assert_object_live target variable not found: " + useId(insn.object()));
        }
        bodyBuilder.emitAssertObjectLiveGuard(variable);
    }
}
