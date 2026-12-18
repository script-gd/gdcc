package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirFunctionSignature;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/// Read-only graph input for synchronous HIR validation.
/// The graph and referenced type expressions must remain stable for the duration of validation.
public interface HirVerificationView {
    String name();

    HirFunctionSignature signature();

    @Nullable BlockId entryBlockId();

    /// Returns placed blocks in placement order.
    List<? extends BlockView> blocks();

    /// Returns names for registered block identities, including those not yet placed.
    Map<BlockId, String> blockNames();

    /// Returns names for registered value identities, including those not yet defined.
    Map<ValueId, String> valueNames();

    /// Read-only access to a block's current contents.
    interface BlockView {
        BlockId id();

        List<HirDef> parameters();

        List<HirInstruction<Hir>> instructions();

        @Nullable HirTerminator<Hir> terminator();
    }
}
