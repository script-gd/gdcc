package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.LirTerminator;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;

import static gd.script.gdcc.insn.LirSlot.useId;
import static gd.script.gdcc.insn.LirEdge.labelOf;

public final class ControlFlowInsnGen implements CInsnGen<LirTerminator<Lir>> {
    private static final String RETURN_SLOT_ID = "_return_val";

    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.GOTO, GdInstruction.GO_IF, GdInstruction.RETURN);
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var instruction = bodyBuilder.getCurrentInsn(this);
        var func = bodyBuilder.func();
        switch (instruction) {
            case GotoInsn(var target) -> {
                var targetId = labelOf(target);
                if (targetId == null || func.getBasicBlock(targetId) == null) {
                    throw bodyBuilder.invalidInsn("Invalid target basic block ID " + targetId);
                }
                bodyBuilder.jump(targetId);
            }
            case GoIfInsn(var condition, var yes, var no) -> {
                var trueBlockId = labelOf(yes);
                var falseBlockId = labelOf(no);
                if (trueBlockId == null || func.getBasicBlock(trueBlockId) == null) {
                    throw bodyBuilder.invalidInsn("Invalid true target basic block ID " + trueBlockId);
                }
                if (falseBlockId == null || func.getBasicBlock(falseBlockId) == null) {
                    throw bodyBuilder.invalidInsn("Invalid false target basic block ID " + falseBlockId);
                }
                var conditionId = useId(condition);
                var variable = func.getVariableById(conditionId);
                if (variable == null) {
                    throw bodyBuilder.invalidInsn("Condition variable ID " + conditionId + " does not exist");
                }
                if (!(variable.type() instanceof GdBoolType)) {
                    throw bodyBuilder.invalidInsn("Condition variable ID " + conditionId + " is not of bool type");
                }
                bodyBuilder.jumpIf(bodyBuilder.valueOfVar(variable), trueBlockId, falseBlockId);
            }
            case ReturnInsn(var returnValue) -> {
                var returnValueId = useId(returnValue);
                if (func.getReturnType() instanceof GdVoidType) {
                    if (returnValueId != null) {
                        throw bodyBuilder.invalidInsn("Cannot return a value from void function");
                    }
                    bodyBuilder.returnVoid();
                } else {
                    if (returnValueId == null) {
                        throw bodyBuilder.invalidInsn("Return instruction missing return value for non-void function");
                    }
                    if (RETURN_SLOT_ID.equals(returnValueId)) {
                        // `_return_val` is a backend sentinel, not a user variable. Validation keeps it
                        // confined to the non-void `__finally__` terminator so object returns always
                        // publish through the same slot boundary.
                        if (bodyBuilder.checkInFinallyBlock()) {
                            bodyBuilder.returnTerminal();
                            return;
                        }
                    }
                    var variable = func.getVariableById(returnValueId);
                    if (variable == null) {
                        throw bodyBuilder.invalidInsn("Return value variable ID " + returnValueId + " does not exist");
                    }
                    bodyBuilder.returnValue(bodyBuilder.valueOfVar(variable));
                }
            }
        }
    }
}
