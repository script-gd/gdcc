package gd.script.gdcc.insn;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/// Groups operands in order, allowing nested groups in the same phase.
///
/// @param <P>    the instruction phase
/// @param values the members, retained by reference without copying
public record VarargOperand<P extends Phase>(@NotNull List<Operand<P>> values) implements Operand<P> {
}
