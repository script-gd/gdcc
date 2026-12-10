package gd.script.gdcc.hir;

import gd.script.gdcc.hir.verify.HirFunctionVerifier;
import gd.script.gdcc.hir.verify.HirVerificationView;
import gd.script.gdcc.hir.verify.HirVerificationView.BlockView;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.Def;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.Use;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// An executable control-flow graph (CFG), edited and frozen in place.
///
/// The body signature is used to verify entry block parameters and return instructions, not to
/// resolve calls to the function. In a published module, it must match the [HirFunctionDecl]
/// that supplies the class member's call contract.
///
/// Only a frozen function has passed validation. Referenced types and external instruction facts
/// must stay unchanged from validation through the end of consumption. The function is not thread-safe.
public final class HirFunction {
    private final HirFunctionDomain domain = HirFunctionDomain.create();
    private final String name;
    private HirFunctionSignature signature;
    private @Nullable BlockId entryBlockId;
    private final List<Block> blocks = new ArrayList<>();
    private final List<Block> blocksView = Collections.unmodifiableList(blocks);
    private final Map<BlockId, Block> blocksById = new HashMap<>();
    private final Map<BlockId, String> blockNames = new HashMap<>();
    private final Map<ValueId, String> valueNames = new HashMap<>();
    private final Map<ValueId, Integer> definitionCounts = new HashMap<>();
    private final HirVerificationView verificationView = new VerificationView();
    private State state = State.EDITABLE;
    private boolean moduleValidationPinned;

    private HirFunction(@NotNull String name, @NotNull HirFunctionSignature signature) {
        this.name = Objects.requireNonNull(name, "name");
        this.signature = Objects.requireNonNull(signature, "signature");
    }

    /// Creates an empty editable function. The caller must freeze it before consuming it as validated HIR.
    public static @NotNull HirFunction create(@NotNull String name, @NotNull HirFunctionSignature signature) {
        return new HirFunction(name, signature);
    }

    public boolean isFrozen() {
        return state == State.FROZEN;
    }

    /// Validates and freezes this function in place. A failed validation leaves its edits intact.
    /// If already frozen and not being validated for module publication, returns without revalidating.
    public @NotNull HirFunction freeze() {
        return freeze(HirInstructionFacts.empty());
    }

    /// Validates and freezes with the supplied facts without retaining them. If already frozen,
    /// returns this function without consulting the facts or revalidating. To use changed facts,
    /// stop consumers, thaw, and successfully freeze with the new facts before resuming consumption.
    /// Reentrant calls during validation, including module publication, are rejected.
    public @NotNull HirFunction freeze(@NotNull HirInstructionFacts facts) {
        checkNotPinnedForModuleValidation();
        if (state == State.FROZEN) {
            return this;
        }
        return freezeEditable(facts, false);
    }

    /// Validates and freezes a function created privately for a module.
    @NotNull HirFunction freezeForModule(@NotNull HirInstructionFacts facts) {
        return freezeEditable(facts, true);
    }

    private @NotNull HirFunction freezeEditable(@NotNull HirInstructionFacts facts, boolean forModule) {
        checkEditable();
        Objects.requireNonNull(facts, "facts");
        state = State.VALIDATING;
        try {
            if (forModule) {
                HirFunctionVerifier.validateModuleBody(verificationView(), facts);
            } else {
                HirFunctionVerifier.validateHirFunction(verificationView(), facts);
            }
            state = State.FROZEN;
            return this;
        } finally {
            if (state == State.VALIDATING) {
                state = State.EDITABLE;
            }
        }
    }

    /// Enables editing of this same function. Existing references observe subsequent edits.
    /// Stop consumers of the old validation before thawing.
    public void thaw() {
        checkNotPinnedForModuleValidation();
        if (state == State.FROZEN) {
            state = State.EDITABLE;
        } else {
            checkEditable();
        }
    }

    /// Keeps a caller's frozen body stable until the enclosing publication attempt ends.
    void pinForModuleValidation() {
        checkNotPinnedForModuleValidation();
        if (!isFrozen()) {
            throw new IllegalStateException("Function '" + name + "' is not frozen");
        }
        moduleValidationPinned = true;
    }

    /// Checks the current frozen body against the module's facts without changing its state.
    void validatePinnedForModule(@NotNull HirInstructionFacts facts) {
        if (!moduleValidationPinned) {
            throw new IllegalStateException("Function '" + name + "' is not pinned for module validation");
        }
        HirFunctionVerifier.validateModuleBody(verificationView(), facts);
    }

    /// Releases a pin acquired by the current publication attempt.
    void unpinAfterModuleValidation() {
        moduleValidationPinned = false;
    }

    private void checkNotPinnedForModuleValidation() {
        if (moduleValidationPinned) {
            throw new IllegalStateException("Function '" + name + "' is being validated for module publication");
        }
    }

    public @NotNull String name() {
        return name;
    }

    public @NotNull HirFunctionSignature signature() {
        return signature;
    }

    public void setSignature(@NotNull HirFunctionSignature signature) {
        checkEditable();
        this.signature = Objects.requireNonNull(signature, "signature");
    }

    /// Returns the selected entry identity, or null if none is selected.
    public @Nullable BlockId entryBlockId() {
        return entryBlockId;
    }

    /// Returns a read-only live view in placement order, which need not start with the entry block.
    public @NotNull List<Block> blocks() {
        return blocksView;
    }

    /// Returns the display name for a placed block, or null if the block is absent or unnamed.
    public @Nullable String blockName(@NotNull BlockId id) {
        return blocksById.containsKey(id) ? blockNames.get(id) : null;
    }

    /// Returns the display name for a defined value, or null if the definition is absent or unnamed.
    public @Nullable String valueName(@NotNull ValueId id) {
        return definitionCounts.containsKey(id) ? valueNames.get(id) : null;
    }

    /// Allocates a value identity without a display name.
    public @NotNull ValueId allocateValue() {
        checkEditable();
        return registerValue(null);
    }

    public @NotNull ValueId allocateValue(@NotNull String displayName) {
        checkEditable();
        return registerValue(Objects.requireNonNull(displayName, "displayName"));
    }

    private ValueId registerValue(@Nullable String displayName) {
        var id = domain.allocateValue();
        valueNames.put(id, displayName);
        return id;
    }

    /// Allocates a block identity without a display name.
    public @NotNull BlockId allocateBlock() {
        checkEditable();
        return registerBlock(null);
    }

    public @NotNull BlockId allocateBlock(@NotNull String displayName) {
        checkEditable();
        return registerBlock(Objects.requireNonNull(displayName, "displayName"));
    }

    private BlockId registerBlock(@Nullable String displayName) {
        var id = domain.allocateBlock();
        blockNames.put(id, displayName);
        return id;
    }

    public void addBlock(@NotNull BlockId id, @NotNull List<HirDef> parameters) {
        checkEditable();
        checkBlockRegistration(id, "block placement");
        if (blocksById.containsKey(id)) {
            throw new IllegalStateException(blockLocation(id) + " has already been placed");
        }
        var ownedParameters = copyParameters(id, parameters);
        var block = new Block(id, ownedParameters);
        blocks.add(block);
        blocksById.put(id, block);
        for (var parameter : ownedParameters) {
            addDefinition(parameter);
        }
    }

    /// Retires a placed block identity. Incoming edges must be repaired by the caller.
    public void removeBlock(@NotNull BlockId id) {
        checkEditable();
        var block = requirePlacedBlock(id);
        blocks.remove(block);
        blocksById.remove(id);
        blockNames.remove(id);
        if (entryBlockId == id) {
            entryBlockId = null;
        }
        for (var parameter : block.parameters) {
            removeDefinition(parameter);
        }
        for (var instruction : block.instructions) {
            removeDefinition(instruction.result());
        }
    }

    /// Moves a placed block to its zero-based index in the resulting order, without changing the entry.
    public void moveBlock(@NotNull BlockId id, int newIndex) {
        checkEditable();
        var block = requirePlacedBlock(id);
        Objects.checkIndex(newIndex, blocks.size());
        var oldIndex = blocks.indexOf(block);
        if (oldIndex != newIndex) {
            blocks.add(newIndex, blocks.remove(oldIndex));
        }
    }

    public void setEntryBlock(@NotNull BlockId id) {
        checkEditable();
        checkBlockRegistration(id, "entry block");
        entryBlockId = id;
    }

    public void setBlockParameters(@NotNull BlockId id, @NotNull List<HirDef> parameters) {
        checkEditable();
        var block = requirePlacedBlock(id);
        var replacement = copyParameters(id, parameters);
        for (var parameter : block.parameters) {
            removeDefinition(parameter);
        }
        block.parameters.clear();
        for (var parameter : replacement) {
            block.parameters.add(parameter);
            addDefinition(parameter);
        }
    }

    public void appendInstruction(@NotNull BlockId id, @NotNull HirInstruction<Hir> instruction) {
        checkEditable();
        var block = requirePlacedBlock(id);
        insertInstruction(block, block.instructions.size(), instruction);
    }

    public void insertInstruction(@NotNull BlockId id, int index, @NotNull HirInstruction<Hir> instruction) {
        checkEditable();
        insertInstruction(requirePlacedBlock(id), index, instruction);
    }

    public void replaceInstruction(@NotNull BlockId id, int index, @NotNull HirInstruction<Hir> instruction) {
        checkEditable();
        var block = requirePlacedBlock(id);
        var installed = prepareInstruction(block, index, instruction);
        var previous = block.instructions.set(index, installed).result();
        var replacement = installed.result();
        if (previous instanceof HirDef(var previousId, _) && replacement instanceof HirDef(var replacementId, _)
                && previousId == replacementId) {
            return;
        }
        removeDefinition(previous);
        addDefinition(replacement);
    }

    public void removeInstruction(@NotNull BlockId id, int index) {
        checkEditable();
        var instruction = requirePlacedBlock(id).instructions.remove(index);
        removeDefinition(instruction.result());
    }

    /// Sets or replaces the terminator, including its outgoing edges.
    public void setTerminator(@NotNull BlockId id, @NotNull HirTerminator<Hir> terminator) {
        setTerminator(id, terminator, true);
    }

    public void clearTerminator(@NotNull BlockId id) {
        checkEditable();
        requirePlacedBlock(id).terminator = null;
    }

    void setInitialTerminator(@NotNull BlockId id, @NotNull HirTerminator<Hir> terminator) {
        setTerminator(id, terminator, false);
    }

    @NotNull HirVerificationView verificationView() {
        return verificationView;
    }

    void checkEditable() {
        if (state != State.EDITABLE) {
            throw new IllegalStateException("Function '" + name + "' is not editable");
        }
    }

    private void insertInstruction(Block block, int index, HirInstruction<Hir> instruction) {
        var installed = prepareInstruction(block, index, instruction);
        block.instructions.add(index, installed);
        addDefinition(installed.result());
    }

    private HirInstruction<Hir> prepareInstruction(Block block, int index, HirInstruction<Hir> instruction) {
        if (Objects.requireNonNull(instruction, "instruction") instanceof HirTerminator<?>) {
            throw new IllegalArgumentException(blockLocation(block.id) + " requires a separate terminator slot");
        }
        if (instruction.result() instanceof HirDef(var id, _) && isUnregisteredValue(id)) {
            throw invalidValueRegistration(blockLocation(block.id) + " instruction result");
        }
        var installed = switch (instruction) {
            case ConstructBuiltinInsn(var result, var args) ->
                    new ConstructBuiltinInsn<>(result, snapshotArguments(args));
            case CallGlobalInsn(var result, var functionName, var args) ->
                    new CallGlobalInsn<>(result, functionName, snapshotArguments(args));
            case CallMethodInsn(var result, var methodName, var receiver, var args) ->
                    new CallMethodInsn<>(result, methodName, receiver, snapshotArguments(args));
            case CallStaticMethodInsn(var result, var owner, var methodName, var args) ->
                    new CallStaticMethodInsn<>(result, owner, methodName, snapshotArguments(args));
            case CallIntrinsicInsn(var result, var intrinsicName, var args) ->
                    new CallIntrinsicInsn<>(result, intrinsicName, snapshotArguments(args));
            default -> instruction;
        };
        HirInstructionReads.forEachRead(installed, this, block, index, HirFunction::checkInstalledRead);
        return installed;
    }

    private List<Operand<Hir>> snapshotArguments(List<Operand<Hir>> args) {
        // Leave bad slots intact for the verifier's operand diagnostics.
        return Collections.unmodifiableList(copyCallerList(args));
    }

    private void checkInstalledRead(Block block, int index, int argumentIndex, String role,
                                    @Nullable Operand<Hir> operand) {
        if (operand instanceof HirUse(var id) && isUnregisteredValue(id)) {
            throw invalidValueRegistration(blockLocation(block.id) + " instruction " + (index + 1) + " "
                    + HirInstructionReads.describeRole(role, argumentIndex));
        }
    }

    private void setTerminator(BlockId id, HirTerminator<Hir> terminator, boolean replace) {
        checkEditable();
        var block = requirePlacedBlock(id);
        var location = blockLocation(id);
        if (!replace && block.terminator != null) {
            throw new IllegalStateException(location + " already has a terminator");
        }
        switch (Objects.requireNonNull(terminator, "terminator")) {
            case GotoInsn(var target) -> checkEdge(target, location + " goto edge");
            case GoIfInsn(var condition, var yes, var no) -> {
                checkUse(condition, location + " branch condition");
                checkEdge(yes, location + " true edge");
                checkEdge(no, location + " false edge");
            }
            case ReturnInsn(var returnValue) -> checkUse(returnValue, location + " return value");
        }
        block.terminator = terminator;
    }

    private ArrayList<HirDef> copyParameters(BlockId id, List<HirDef> parameters) {
        var copy = copyCallerList(parameters);
        var location = blockLocation(id);
        for (var index = 0; index < copy.size(); index++) {
            checkValueRegistration(copy.get(index).id(), location + " parameter " + index);
        }
        return copy;
    }

    private <T> ArrayList<T> copyCallerList(List<T> list) {
        // A caller-provided list can call back into this function while it is being copied.
        state = State.COPYING_LIST;
        try {
            return new ArrayList<>(list);
        } finally {
            state = State.EDITABLE;
        }
    }

    private void addDefinition(@Nullable Def<Hir> definition) {
        if (definition instanceof HirDef(var id, _)) {
            definitionCounts.merge(id, 1, Integer::sum);
        }
    }

    private void removeDefinition(@Nullable Def<Hir> definition) {
        if (definition instanceof HirDef(var id, _)) {
            definitionCounts.computeIfPresent(id, (_, count) -> count == 1 ? null : count - 1);
        }
    }

    private void checkUse(@Nullable Use<Hir> use, String position) {
        if (use instanceof HirUse(var id)) {
            checkValueRegistration(id, position);
        }
    }

    private void checkEdge(@Nullable Edge<Hir> edge, String position) {
        if (edge instanceof HirEdge(var target, var args)) {
            checkBlockRegistration(target, position + " target");
            for (var index = 0; index < args.size(); index++) {
                checkValueRegistration(args.get(index).id(), position + " argument " + index);
            }
        }
    }

    private void checkBlockRegistration(BlockId id, String position) {
        if (!domain.owns(id) || !blockNames.containsKey(id)) {
            throw new IllegalArgumentException("Function '" + name + "': " + position
                    + " must use a block identity registered in this function");
        }
    }

    private void checkValueRegistration(ValueId id, String position) {
        if (isUnregisteredValue(id)) {
            throw invalidValueRegistration(position);
        }
    }

    private boolean isUnregisteredValue(ValueId id) {
        return !domain.owns(id) || !valueNames.containsKey(id);
    }

    private IllegalArgumentException invalidValueRegistration(String position) {
        return new IllegalArgumentException("Function '" + name + "': " + position
                + " must use a value identity registered in this function");
    }

    private @NotNull Block requirePlacedBlock(BlockId id) {
        checkBlockRegistration(id, "block to edit");
        var block = blocksById.get(id);
        if (block == null) {
            throw new IllegalStateException(blockLocation(id) + " has not been placed");
        }
        return block;
    }

    private @NotNull String blockLocation(BlockId id) {
        var name = blockNames.get(id);
        return name == null ? "unnamed block" : "block '" + name + "'";
    }

    private enum State {
        EDITABLE,
        COPYING_LIST,
        VALIDATING,
        FROZEN
    }

    private final class VerificationView implements HirVerificationView {
        private final Map<BlockId, String> registeredBlockNames = Collections.unmodifiableMap(blockNames);
        private final Map<ValueId, String> registeredValueNames = Collections.unmodifiableMap(valueNames);

        @Override
        public @NotNull String name() {
            return name;
        }

        @Override
        public @NotNull HirFunctionSignature signature() {
            return signature;
        }

        @Override
        public @Nullable BlockId entryBlockId() {
            return entryBlockId;
        }

        @Override
        public @NotNull List<Block> blocks() {
            return blocksView;
        }

        @Override
        public @NotNull Map<BlockId, String> blockNames() {
            return registeredBlockNames;
        }

        @Override
        public @NotNull Map<ValueId, String> valueNames() {
            return registeredValueNames;
        }
    }

    /// A read-only view of a block. Held views of a placed block observe subsequent edits.
    public static final class Block implements BlockView {
        private final BlockId id;
        private final List<HirDef> parameters;
        private final List<HirDef> parametersView;
        private final List<HirInstruction<Hir>> instructions = new ArrayList<>();
        private final List<HirInstruction<Hir>> instructionsView = Collections.unmodifiableList(instructions);
        private @Nullable HirTerminator<Hir> terminator;

        private Block(BlockId id, ArrayList<HirDef> parameters) {
            this.id = id;
            this.parameters = parameters;
            parametersView = Collections.unmodifiableList(parameters);
        }

        @Override
        public @NotNull BlockId id() {
            return id;
        }

        @Override
        public @NotNull List<HirDef> parameters() {
            return parametersView;
        }

        @Override
        public @NotNull List<HirInstruction<Hir>> instructions() {
            return instructionsView;
        }

        /// Returns the current terminator, or null if it has not been set.
        @Override
        public @Nullable HirTerminator<Hir> terminator() {
            return terminator;
        }
    }
}
