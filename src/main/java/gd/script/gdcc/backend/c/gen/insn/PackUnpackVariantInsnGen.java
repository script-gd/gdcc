package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.TypeInstruction;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.type.GdVariantType;
import org.jetbrains.annotations.NotNull;

import java.util.EnumSet;

import static gd.script.gdcc.insn.LirSlot.defId;
import static gd.script.gdcc.insn.LirSlot.useId;

public final class PackUnpackVariantInsnGen implements CInsnGen<TypeInstruction<Lir>> {
    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.PACK_VARIANT, GdInstruction.UNPACK_VARIANT);
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var instruction = bodyBuilder.getCurrentInsn(this);
        var func = bodyBuilder.func();
        var resultId = defId(instruction.result());
        if (resultId == null) {
            throw bodyBuilder.invalidInsn("Instruction does not have a result variable ID");
        }
        var resultVar = func.getVariableById(resultId);
        if (resultVar == null) {
            throw bodyBuilder.invalidInsn("Result variable ID '" + resultId + "' not found in function");
        }
        var target = bodyBuilder.targetOfVar(resultVar);

        if (instruction instanceof UnpackVariantInsn<Lir> unpackVariantInsn) {
            var variantVar = func.getVariableById(useId(unpackVariantInsn.variant()));
            if (variantVar == null) {
                throw bodyBuilder.invalidInsn("Variant variable ID '" + useId(unpackVariantInsn.variant()) + "' not found in function");
            }
            if (!(variantVar.type() instanceof GdVariantType)) {
                throw bodyBuilder.invalidInsn("Variant variable ID '" + useId(unpackVariantInsn.variant()) +
                        "' is not of variant type, but " + variantVar.type().getTypeName());
            }

            InsnGenSupport.unpackVariantAssign(
                    bodyBuilder,
                    target,
                    resultVar.type(),
                    bodyBuilder.valueOfVar(variantVar),
                    "Variant unpack target"
            );
            return;
        }

        if (instruction instanceof PackVariantInsn<Lir> packVariantInsn) {
            var valueVar = func.getVariableById(useId(packVariantInsn.value()));
            if (valueVar == null) {
                throw bodyBuilder.invalidInsn("Value variable ID '" + useId(packVariantInsn.value()) + "' not found in function");
            }

            InsnGenSupport.packVariantAssign(bodyBuilder, target, valueVar);
            return;
        }

        throw bodyBuilder.invalidInsn(
                "Unsupported instruction type for PackUnpackVariantInsnGen: " + instruction.getClass().getName()
        );
    }
}
