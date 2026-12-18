package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// Creates a fresh closure without invoking its target. Trivial captures pass by value.
/// The environment takes one owned holding per nontrivial capture via `take`, including
/// captured self. To keep the source holding, transfer a separate `copy_value` result.
/// Capturing a shared reference does not clone its payload.
///
/// @param result   the new Callable
/// @param owner    the canonical class declaring the lambda, even at a same-class construction site
/// @param target   the lambda function name within that class
/// @param captures evaluated inputs in the target's capture order, independent of SSA names
public record HirConstructLambdaInsn(@NotNull HirDef result, @NotNull String owner, @NotNull String target,
                                     @NotNull List<Operand<Hir>> captures) implements HirInstruction<Hir> {
    public HirConstructLambdaInsn {
        Objects.requireNonNull(result, "result");
        owner = StringUtil.requireUnicodeNonBlank(owner, "owner");
        target = StringUtil.requireUnicodeNonBlank(target, "target");
        captures = List.copyOf(captures);
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_LAMBDA;
    }
}
