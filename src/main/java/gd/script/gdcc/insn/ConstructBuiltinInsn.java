package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Constructs a builtin value from a list retained by reference.
///
/// @param <P>    the instruction phase
/// @param result the destination for the result, if present
/// @param args   the constructor argument list, retained by reference
public record ConstructBuiltinInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull List<Operand<P>> args
) implements ConstructionInstruction<P>, HirInstruction<P> {

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_BUILTIN;
    }

    public static ConstructBuiltinInsn<Lir> lir(@Nullable String resultId, @NotNull List<Operand<Lir>> args) {
        return new ConstructBuiltinInsn<>(LirSlot.ofNullableId(resultId), args);
    }
}
