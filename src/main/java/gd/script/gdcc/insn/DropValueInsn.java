package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Ends the holding transferred at this use.
public record DropValueInsn(@NotNull Use<Hir> value) implements HirInstruction<Hir> {
    public DropValueInsn {
        Objects.requireNonNull(value, "value");
        if (!(value instanceof HirUse use) || use.mode() != HirUse.Mode.TAKE) {
            throw new IllegalArgumentException("drop_value requires take");
        }
    }

    @Override
    public @Nullable HirDef result() {
        return null;
    }

    @Override
    public HirOpcode opcode() {
        return HirOpcode.DROP_VALUE;
    }
}
