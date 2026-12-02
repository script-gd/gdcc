package gd.script.gdcc.frontend.lowering.pass.body;

import gd.script.gdcc.frontend.lowering.FrontendSubscriptAccessSupport;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

public final class FrontendSubscriptInsnSupport {
    private FrontendSubscriptInsnSupport() {
    }

    static void appendLoad(
            @NotNull LirBasicBlock block,
            @NotNull String resultSlotId,
            @NotNull String receiverSlotId,
            @NotNull GdType receiverType,
            @NotNull String keySlotId,
            @NotNull GdType keyType
    ) {
        appendLoad(
                block,
                resultSlotId,
                receiverSlotId,
                keySlotId,
                FrontendSubscriptAccessSupport.determineAccessKind(receiverType, keyType)
        );
    }

    static void appendLoad(
            @NotNull LirBasicBlock block,
            @NotNull String resultSlotId,
            @NotNull String receiverSlotId,
            @NotNull String keySlotId,
            @NotNull FrontendSubscriptAccessSupport.AccessKind accessKind
    ) {
        switch (accessKind) {
            case GENERIC -> block.appendNonTerminatorInstruction(VariantGetInsn.lir(
                    resultSlotId,
                    receiverSlotId,
                    keySlotId
            ));
            case KEYED -> block.appendNonTerminatorInstruction(VariantGetKeyedInsn.lir(
                    resultSlotId,
                    receiverSlotId,
                    keySlotId
            ));
            case NAMED -> block.appendNonTerminatorInstruction(VariantGetNamedInsn.lir(
                    resultSlotId,
                    receiverSlotId,
                    keySlotId
            ));
            case INDEXED -> block.appendNonTerminatorInstruction(VariantGetIndexedInsn.lir(
                    resultSlotId,
                    receiverSlotId,
                    keySlotId
            ));
        }
    }

    static void appendStore(
            @NotNull LirBasicBlock block,
            @NotNull String receiverSlotId,
            @NotNull GdType receiverType,
            @NotNull String keySlotId,
            @NotNull GdType keyType,
            @NotNull String rhsSlotId
    ) {
        appendStore(
                block,
                receiverSlotId,
                keySlotId,
                rhsSlotId,
                FrontendSubscriptAccessSupport.determineAccessKind(receiverType, keyType)
        );
    }

    static void appendStore(
            @NotNull LirBasicBlock block,
            @NotNull String receiverSlotId,
            @NotNull String keySlotId,
            @NotNull String rhsSlotId,
            @NotNull FrontendSubscriptAccessSupport.AccessKind accessKind
    ) {
        switch (accessKind) {
            case GENERIC -> block.appendNonTerminatorInstruction(VariantSetInsn.lir(
                    receiverSlotId,
                    keySlotId,
                    rhsSlotId
            ));
            case KEYED -> block.appendNonTerminatorInstruction(VariantSetKeyedInsn.lir(
                    receiverSlotId,
                    keySlotId,
                    rhsSlotId
            ));
            case NAMED -> block.appendNonTerminatorInstruction(VariantSetNamedInsn.lir(
                    receiverSlotId,
                    keySlotId,
                    rhsSlotId
            ));
            case INDEXED -> block.appendNonTerminatorInstruction(VariantSetIndexedInsn.lir(
                    receiverSlotId,
                    keySlotId,
                    rhsSlotId
            ));
        }
    }

}
