package gd.script.gdcc.insn;

import gd.script.gdcc.enums.LifecycleProvenance;
import org.jetbrains.annotations.NotNull;

public sealed interface LifecycleInstruction<P extends Phase> extends ConstructionInstruction<P>
        permits DestructInsn, TryOwnObjectInsn, TryReleaseObjectInsn {
    @NotNull LifecycleProvenance getProvenance();
}
