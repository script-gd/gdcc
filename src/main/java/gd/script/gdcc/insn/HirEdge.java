package gd.script.gdcc.insn;

import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// A branch target with an immutable snapshot of its ordered arguments.
///
/// @param targetBlockId the identity of the destination block
/// @param args          the value reads passed in target parameter order
public record HirEdge(@NotNull BlockId targetBlockId, @NotNull List<HirUse> args) implements Edge<Hir> {
    public HirEdge {
        Objects.requireNonNull(targetBlockId, "targetBlockId");
        args = List.copyOf(args);
    }
}
