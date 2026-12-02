package gd.script.gdcc.insn;

/// Binds an instruction and its operand roles to the same representation.
public sealed interface Phase permits Phase.Lir, Phase.Hir {
    /// Type parameter for instructions that read and write variable slots.
    final class Lir implements Phase {
        private Lir() {
        }
    }

    /// Type parameter for instructions that use SSA values.
    final class Hir implements Phase {
        private Hir() {
        }
    }
}
