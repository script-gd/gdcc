package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// Acquires a separate holding without taking the source.
public record CopyValueInsn(@NotNull HirDef result, @NotNull Use<Hir> value) implements HirInstruction<Hir> {
    public CopyValueInsn {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(value, "value");
        if (value instanceof HirUse use && use.mode() == HirUse.Mode.TAKE) {
            throw new IllegalArgumentException("copy_value does not accept take");
        }
    }

    @Override
    public HirOpcode opcode() {
        return HirOpcode.COPY_VALUE;
    }
}
