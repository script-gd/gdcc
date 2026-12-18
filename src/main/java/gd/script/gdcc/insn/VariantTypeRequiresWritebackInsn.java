package gd.script.gdcc.insn;

import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;

/// Tests whether a Variant's runtime type needs an explicit outer writeback.
///
/// @param result   the boolean result
/// @param receiver the initialized Variant value to inspect
public record VariantTypeRequiresWritebackInsn(@NotNull HirDef result, @NotNull Use<Hir> receiver)
        implements HirInstruction<Hir> {
    @Override
    public HirOpcode opcode() {
        return HirOpcode.VARIANT_TYPE_REQUIRES_WRITEBACK;
    }
}
