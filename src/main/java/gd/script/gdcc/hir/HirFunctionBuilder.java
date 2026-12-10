package gd.script.gdcc.hir;

import gd.script.gdcc.hir.verify.HirVerificationView;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.Phase.Hir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Collects the initial structure of a function before handing it to the caller once.
public final class HirFunctionBuilder {
    private @Nullable HirFunction function;

    public HirFunctionBuilder(@NotNull String name, @NotNull HirFunctionSignature signature) {
        function = HirFunction.create(name, signature);
    }

    public @NotNull ValueId allocateValue() {
        return requireFunction().allocateValue();
    }

    public @NotNull ValueId allocateValue(@NotNull String displayName) {
        return requireFunction().allocateValue(displayName);
    }

    public @NotNull BlockId allocateBlock() {
        return requireFunction().allocateBlock();
    }

    public @NotNull BlockId allocateBlock(@NotNull String displayName) {
        return requireFunction().allocateBlock(displayName);
    }

    public void addBlock(@NotNull BlockId id, @NotNull List<HirDef> parameters) {
        requireFunction().addBlock(id, parameters);
    }

    public void setEntryBlock(@NotNull BlockId id) {
        requireFunction().setEntryBlock(id);
    }

    public void appendInstruction(@NotNull BlockId id, @NotNull HirInstruction<Hir> instruction) {
        requireFunction().appendInstruction(id, instruction);
    }

    public void setTerminator(@NotNull BlockId id, @NotNull HirTerminator<Hir> terminator) {
        requireFunction().setInitialTerminator(id, terminator);
    }

    /// Freezes and hands off the function. A validation failure does not retire the builder.
    public @NotNull HirFunction finish() {
        return finish(HirInstructionFacts.empty());
    }

    /// Freezes with the supplied read-only facts, then hands off the function. The caller must
    /// keep those facts unchanged through consumption, as for [HirFunction#freeze(HirInstructionFacts)].
    public @NotNull HirFunction finish(@NotNull HirInstructionFacts facts) {
        var frozen = requireFunction().freeze(facts);
        function = null;
        return frozen;
    }

    /// Hands off the same editable function without validation, retiring this builder.
    public @NotNull HirFunction takeEditableFunction() {
        var editable = requireFunction();
        editable.checkEditable();
        function = null;
        return editable;
    }

    @NotNull HirVerificationView verificationView() {
        return requireFunction().verificationView();
    }

    private @NotNull HirFunction requireFunction() {
        if (function == null) {
            throw new IllegalStateException("This builder has already handed off its function");
        }
        return function;
    }
}
