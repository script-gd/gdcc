package gd.script.gdcc.hir.verify;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionReads;
import gd.script.gdcc.hir.verify.HirVerificationView.BlockView;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AwaitCoroutineInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.Def;
import gd.script.gdcc.insn.DropValueInsn;
import gd.script.gdcc.insn.DynCallMethodInsn;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirCallSuperMethodInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralNodePathInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.WithPropertyInsn;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


/// Checks function CFG, SSA use sites and instruction shape before freezing.
public final class HirFunctionVerifier {
    private final HirVerificationView view;
    private final Map<BlockId, Integer> blockNumbers = new HashMap<>();
    private final Map<BlockId, BlockView> blocks = new HashMap<>();
    private final Map<ValueId, Definition> definitions = new HashMap<>();
    private final Map<BlockId, List<EdgeOccurrence>> predecessors = new HashMap<>();
    private final List<EdgeOccurrence> edges = new ArrayList<>();

    private HirFunctionVerifier(HirVerificationView view) {
        this.view = view;
        for (var index = 0; index < view.blocks().size(); index++) {
            blockNumbers.putIfAbsent(view.blocks().get(index).id(), index + 1);
        }
    }

    /// Checks CFG and instruction shape without checking dominance.
    static ValidatedStructure validateStructure(HirVerificationView view) {
        var verifier = new HirFunctionVerifier(view);
        var entry = verifier.checkStructure();
        verifier.checkInstructionShapes();
        return new ValidatedStructure(entry, verifier.definitions, verifier.edges, verifier.predecessors);
    }

    /// Checks the current function, including SSA dominance and definition order.
    public static void validateHirFunction(HirVerificationView view) {
        var verifier = new HirFunctionVerifier(view);
        verifier.checkDominance(verifier.checkStructure());
        verifier.checkInstructionShapes();
    }

    private BlockId checkStructure() {
        var signature = view.signature();
        for (var index = 0; index < signature.parameterTypes().size(); index++) {
            HirTypeVerifier.checkShape(signature.parameterTypes().get(index), functionLocation() + ", signature parameter " + (index + 1));
        }
        HirTypeVerifier.checkShape(signature.returnType(), functionLocation() + " return type");
        var entry = checkGraph();
        collectDefinitions();
        checkEntrySignature(entry);
        checkTerminatorReads();
        checkEdgeArguments();
        checkOrdinaryReads();
        return entry;
    }

    private void checkDominance(BlockId entry) {
        var dominators = computeDominators(entry);

        for (var block : view.blocks()) {
            var site = new OrdinaryUseSite(block, dominators);
            for (var index = 0; index < block.instructions().size(); index++) {
                HirInstructionReads.forEachRead(block.instructions().get(index), this, site, index,
                        HirFunctionVerifier::checkOrdinaryDominance);
            }
            var terminator = block.terminator();
            var index = block.instructions().size();
            var id = block.id();
            if (terminator instanceof GoIfInsn(var condition, _, _)) {
                checkUseAt(dominators, (HirUse) condition, id, index, blockLocation(id) + ", go_if condition");
            } else if (terminator instanceof ReturnInsn(var value) && value != null) {
                checkUseAt(dominators, (HirUse) value, id, index, blockLocation(id) + ", return");
            }
        }
        for (var occurrence : edges) {
            // Edge arguments are read at the sender's terminator, not at the destination.
            var sender = occurrence.senderId();
            var index = blocks.get(sender).instructions().size();
            var args = occurrence.edge().args();
            var location = edgeLocation(occurrence);
            for (var argument = 0; argument < args.size(); argument++) {
                checkUseAt(dominators, args.get(argument), sender, index,
                        location + ", argument " + (argument + 1));
            }
        }
    }

    private void checkOrdinaryDominance(OrdinaryUseSite site, int index, int argumentIndex,
                                        String role, @Nullable Operand<Hir> operand) {
        var block = site.block();
        // Structure verification has already resolved every ordinary read to a HIR definition.
        if (!(operand instanceof HirUse use)) {
            throw invalidUseOperand(operand, ordinaryReadLocation(block, index, argumentIndex, role));
        }
        var failure = useOrderFailure(site.dominators(), use, block.id(), index);
        if (failure != null) {
            throw invalid(ordinaryReadLocation(block, index, argumentIndex, role), failure);
        }
    }

    private Map<BlockId, Set<BlockId>> computeDominators(BlockId entry) {
        var dominators = new HashMap<BlockId, Set<BlockId>>();
        for (var id : predecessors.keySet()) {
            dominators.put(id, id == entry ? Set.of(entry) : new HashSet<>(predecessors.keySet()));
        }

        boolean changed;
        do {
            changed = false;
            for (var block : view.blocks()) {
                var id = block.id();
                if (id == entry) {
                    continue;
                }
                var incoming = predecessors.get(id);
                // Every non-entry block is reachable. Start from a copy so a loop cannot change a predecessor's set.
                var next = new HashSet<>(dominators.get(incoming.getFirst().senderId()));
                for (var index = 1; index < incoming.size(); index++) {
                    next.retainAll(dominators.get(incoming.get(index).senderId()));
                }
                next.add(id);
                if (!next.equals(dominators.get(id))) {
                    dominators.put(id, next);
                    changed = true;
                }
            }
        } while (changed);
        return dominators;
    }

    private void checkUseAt(Map<BlockId, Set<BlockId>> dominators,
                            HirUse use, BlockId block, int index, String position) {
        var failure = useOrderFailure(dominators, use, block, index);
        if (failure != null) {
            throw invalid(position, failure);
        }
    }

    private @Nullable String useOrderFailure(Map<BlockId, Set<BlockId>> dominators,
                                             HirUse use, BlockId block, int index) {
        var definition = definitions.get(use.id());
        if (definition.blockId() == block) {
            if (definition.kind() == DefinitionKind.PARAMETER || definition.index() < index) {
                return null;
            }
            return valueLabel(use.id()) + " must be defined before use; defined at "
                    + definitionLocation(definition);
        }
        if (!dominators.get(block).contains(definition.blockId())) {
            return "definition of " + valueLabel(use.id()) + " at "
                    + definitionLocation(definition) + " does not dominate this use";
        }
        return null;
    }

    private BlockId checkGraph() {
        for (var block : view.blocks()) {
            var id = block.id();
            if (!view.blockNames().containsKey(id)) {
                throw invalid(blockLocation(id), "block identity is not registered in this function");
            }
            if (blocks.putIfAbsent(id, block) != null) {
                throw invalid(blockLocation(id), "duplicate block identity");
            }
            predecessors.put(id, new ArrayList<>());
        }
        var entry = view.entryBlockId();
        if (entry == null) {
            throw invalid(functionLocation(), "missing entry block");
        }
        if (!blocks.containsKey(entry)) {
            throw invalid(functionLocation(), "entry " + blockLabel(entry) + " has not been placed in this function");
        }

        var successors = new HashMap<BlockId, List<EdgeOccurrence>>();
        for (var block : view.blocks()) {
            var id = block.id();
            for (var index = 0; index < block.instructions().size(); index++) {
                if (block.instructions().get(index) instanceof HirTerminator<Hir> terminator) {
                    throw misplacedTerminator(id, index, terminator);
                }
            }
            var outgoing = switch (block.terminator()) {
                case GotoInsn(var target) -> List.of(checkEdge(id, EdgePosition.GOTO, target));
                case GoIfInsn(_, var yes, var no) -> List.of(
                        checkEdge(id, EdgePosition.TRUE, yes), checkEdge(id, EdgePosition.FALSE, no));
                case ReturnInsn<?> _ -> List.<EdgeOccurrence>of();
                case null -> throw invalid(blockLocation(id), "missing terminator");
            };
            successors.put(id, outgoing);
            for (var edge : outgoing) {
                edges.add(edge);
                predecessors.get(edge.edge().targetBlockId()).add(edge);
            }
        }
        var incoming = predecessors.get(entry);
        if (!incoming.isEmpty()) {
            throw invalid(edgeLocation(incoming.getFirst()), "entry block must not have a predecessor");
        }
        checkReachable(entry, successors);
        return entry;
    }

    private EdgeOccurrence checkEdge(BlockId sender, EdgePosition position, @Nullable Edge<Hir> operand) {
        if (!(operand instanceof HirEdge edge)) {
            throw invalid(blockLocation(sender) + ", " + position.label + " edge",
                    "expected a HIR edge, got " + presentOperand(operand));
        }
        var occurrence = new EdgeOccurrence(sender, position, edge);
        var target = blocks.get(edge.targetBlockId());
        if (target == null) {
            throw invalid(edgeLocation(occurrence), "unknown target block identity: no placed block");
        }
        checkArity(target.parameters().size(), edge.args().size(), edgeLocation(occurrence), "edge arguments");
        return occurrence;
    }

    private void checkReachable(BlockId entry, Map<BlockId, List<EdgeOccurrence>> successors) {
        var visited = new HashSet<BlockId>();
        var pending = new ArrayDeque<BlockId>();
        visited.add(entry);
        pending.add(entry);
        while (!pending.isEmpty()) {
            var current = pending.removeFirst();
            for (var occurrence : successors.get(current)) {
                var target = occurrence.edge().targetBlockId();
                if (visited.add(target)) {
                    pending.addLast(target);
                }
            }
        }
        for (var block : view.blocks()) {
            if (!visited.contains(block.id())) {
                throw invalid(blockLocation(block.id()), "unreachable from entry " + blockLabel(entry));
            }
        }
    }

    private void collectDefinitions() {
        for (var block : view.blocks()) {
            var id = block.id();
            for (var index = 0; index < block.parameters().size(); index++) {
                addDefinition(id, DefinitionKind.PARAMETER, index, 0, block.parameters().get(index));
            }
            for (var index = 0; index < block.instructions().size(); index++) {
                var instruction = block.instructions().get(index);
                var results = instruction.results();
                for (var slot = 0; slot < results.size(); slot++) {
                    var number = resultNumber(results.size(), slot);
                    var def = requireInstructionResult(results.get(slot), resultLocation(blockLocation(id), index, number));
                    addDefinition(id, DefinitionKind.INSTRUCTION_RESULT, index, number, def);
                }
            }
        }
    }

    private void addDefinition(BlockId block, DefinitionKind kind, int index, int resultNumber, HirDef def) {
        var definition = new Definition(block, kind, index, resultNumber);
        HirTypeVerifier.checkShape(def.type(), definitionLocation(definition));
        var id = def.id();
        if (!view.valueNames().containsKey(id)) {
            throw invalid(definitionLocation(definition), "definition must use a value identity registered in this function");
        }
        var previous = definitions.putIfAbsent(id, definition);
        if (previous != null) {
            throw invalid(definitionLocation(definition),
                    "duplicate definition of " + valueLabel(id)
                            + "; first defined at " + definitionLocation(previous));
        }
    }

    private void checkEntrySignature(BlockId entry) {
        var location = blockLocation(entry);
        var parameters = blocks.get(entry).parameters();
        var expectedTypes = view.signature().parameterTypes();
        checkArity(expectedTypes.size(), parameters.size(), location, "entry block parameters");
    }

    private void checkTerminatorReads() {
        for (var block : view.blocks()) {
            var terminator = block.terminator();
            if (terminator instanceof GoIfInsn(var condition, _, _)) {
                checkUse(condition, blockLocation(block.id()) + ", go_if condition");
            } else if (terminator instanceof ReturnInsn(var value) && value != null) {
                checkUse(value, blockLocation(block.id()) + ", return");
            }
        }
    }

    private void checkEdgeArguments() {
        for (var occurrence : edges) {
            var edge = occurrence.edge();
            var location = edgeLocation(occurrence);
            for (var index = 0; index < edge.args().size(); index++) {
                var position = location + ", argument " + (index + 1);
                checkUse(edge.args().get(index), position);
            }
        }
    }

    private void checkOrdinaryReads() {
        for (var block : view.blocks()) {
            for (var index = 0; index < block.instructions().size(); index++) {
                HirInstructionReads.forEachRead(block.instructions().get(index), this, block, index,
                        HirFunctionVerifier::checkOrdinaryRead);
            }
        }
    }

    private void checkOrdinaryRead(BlockView block, int index, int argumentIndex,
                                   String role, @Nullable Operand<Hir> operand) {
        if (!(operand instanceof HirUse(var id, _)) || !definitions.containsKey(id)) {
            checkUse(operand, ordinaryReadLocation(block, index, argumentIndex, role));
        }
    }

    private void checkInstructionShapes() {
        for (var block : view.blocks()) {
            for (var index = 0; index < block.instructions().size(); index++) {
                var instruction = block.instructions().get(index);
                checkInstructionShape(instruction, ordinaryLocation(blockLocation(block.id()), index, instruction));
            }
        }
    }

    private static void checkInstructionShape(HirInstruction<Hir> instruction, String position) {
        switch (instruction) {
            // Both required await results are already checked when collecting definitions.
            case AwaitCoroutineInsn _ -> {
            }
            case CallMethodInsn<Hir> call -> requireInstructionResult(call.post(), position + " post");
            case DynCallMethodInsn call -> requireInstructionResult(call.post(), position + " post");
            case CallGlobalInsn<?> _, HirCallSuperMethodInsn _, CallStaticMethodInsn<?> _, CallIntrinsicInsn<?> _,
                 ObjectCastInsn<?> _,
                 NopInsn<?> _, LineNumberInsn<?> _, AssertInsn<?> _, AssertObjectLiveInsn<?> _,
                 DropValueInsn _, StorePropertyInsn<?> _, StoreStaticInsn<?> _ -> {
            }
            default -> requireInstructionResult(instruction.result(), position + " result");
        }
        switch (instruction) {
            case LiteralStringInsn(_, var value) -> checkLiteralText(value, position);
            case LiteralStringNameInsn(_, var value) -> checkLiteralText(value, position);
            case LiteralNodePathInsn(_, var value) -> checkLiteralText(value, position);
            case LineNumberInsn(var line) when line <= 0 ->
                    throw invalid(position, "expected a positive line number, got " + line);
            case UnaryOpInsn(_, var op, _) -> checkOperator(op, position);
            case BinaryOpInsn(_, var op, _, _) -> checkOperator(op, position);
            case CallGlobalInsn(_, var name, _) -> checkSymbol(name, position);
            case CallIntrinsicInsn(_, var name, _) -> checkSymbol(name, position);
            case CallMethodInsn(_, _, var name, _, _) -> checkSymbol(name, position);
            case DynCallMethodInsn(_, _, var name, _, _) -> checkSymbol(name, position);
            case HirCallSuperMethodInsn(_, var lexicalClass, var name, _, _) -> {
                checkObjectTarget(lexicalClass, position + " lexical class");
                checkSymbol(name, position);
            }
            case CallStaticMethodInsn(_, var owner, var name, _) -> {
                checkSymbol(owner, position);
                checkSymbol(name, position);
            }
            case LoadStaticInsn(_, var owner, var name, _) -> {
                checkSymbol(owner, position);
                checkSymbol(name, position);
            }
            case StoreStaticInsn(var owner, var name, _, _) -> {
                checkSymbol(owner, position);
                checkSymbol(name, position);
            }
            case ConstructObjectInsn(_, var name) -> checkObjectTarget(name, position);
            case ConstructArrayInsn(_, var hint) when hint != null -> checkSymbol(hint, position);
            case ConstructDictionaryInsn(_, var key, var value) -> {
                if (key != null) {
                    checkSymbol(key, position + " key hint");
                }
                if (value != null) {
                    checkSymbol(value, position + " value hint");
                }
            }
            case ConstructSignalInsn(_, _, var name) -> checkSymbol(name, position);
            case ConstructCallableInsn(_, _, var name) -> checkSymbol(name, position);
            case ConstructStandaloneCallableInsn(_, var kind, var owner, var name) -> {
                if (kind != StandaloneCallableKind.UTILITY) {
                    checkSymbol(owner, position + " owner");
                }
                checkSymbol(name, position);
            }
            case HirConstructLambdaInsn(_, var owner, var target, _) -> {
                checkObjectTarget(owner, position + " lambda owner");
                checkSymbol(target, position + " lambda target");
            }
            case LoadPropertyInsn(_, var name, _, _) -> checkSymbol(name, position);
            case WithPropertyInsn(_, var name, _, _) -> checkSymbol(name, position);
            case StorePropertyInsn(var name, _, _, _) -> checkSymbol(name, position);
            case ObjectCastInsn(_, var name, _) -> checkObjectTarget(name, position);
            case BuiltinCastInsn(_, var name, _) -> checkText(name, position, true);
            case IsInstanceOfInsn(_, var name, _) -> checkText(name, position, true);
            default -> {
            }
        }
    }

    private static void checkOperator(@Nullable GodotOperator operator, String position) {
        // The shared instruction records declare the operator non-null but do not enforce it.
        if (operator == null) {
            throw invalid(position, "missing operator");
        }
    }

    private static void checkSymbol(@Nullable String name, String position) {
        checkText(name, position, false);
    }

    private static void checkText(@Nullable String name, String position, boolean allowTypeSpaces) {
        if (name == null || StringUtil.isUnicodeBlank(name)) {
            throw invalid(position, "missing instruction name");
        }
        try {
            HirSymbolVerifier.checkInstructionText(name, allowTypeSpaces);
        } catch (IllegalArgumentException ex) {
            throw invalid(position, ex.getMessage());
        }
    }

    private static void checkObjectTarget(@Nullable String name, String position) {
        if (!HirTypeVerifier.isClassName(name)) {
            throw invalid(position, "expected a canonical Object target name");
        }
    }

    private static void checkLiteralText(@Nullable String text, String position) {
        if (text == null) {
            throw invalid(position, "expected a string payload, got none");
        }
    }

    private static HirDef requireInstructionResult(@Nullable Def<Hir> result, String position) {
        if (!(result instanceof HirDef def)) {
            throw invalid(position, "expected a HIR definition, got " + presentOperand(result));
        }
        return def;
    }

    private void checkUse(@Nullable Operand<Hir> operand, String position) {
        if (!(operand instanceof HirUse(var id, _))) {
            throw invalidUseOperand(operand, position);
        }
        var definition = definitions.get(id);
        if (definition == null) {
            var registeredValues = view.valueNames();
            if (!registeredValues.containsKey(id)) {
                throw invalid(position, "use of an unregistered value identity");
            }
            var name = registeredValues.get(id);
            throw invalid(position, name == null ? "use of an undefined unnamed value" : "use of undefined value '" + name + "'");
        }
    }

    private static InvalidHirFunctionException invalidUseOperand(@Nullable Operand<Hir> operand, String position) {
        return invalid(position, "expected a HIR value use, got " + presentOperand(operand));
    }

    private static void checkArity(int expected, int actual, String position, String roles) {
        if (expected != actual) {
            throw invalid(position, "expected " + expected + " " + roles + ", got " + actual);
        }
    }

    private static String presentOperand(@Nullable Object operand) {
        return operand == null ? "none" : operand.getClass().getSimpleName();
    }

    private InvalidHirFunctionException misplacedTerminator(BlockId block, int index, HirTerminator<Hir> terminator) {
        return invalid(instructionLocation(blockLocation(block), index),
                "terminator " + terminator.opcode() + " belongs in the separate terminator slot");
    }

    private String definitionLocation(Definition definition) {
        var block = blockLocation(definition.blockId());
        return switch (definition.kind()) {
            case PARAMETER -> parameterLocation(block, definition.index());
            case INSTRUCTION_RESULT -> resultLocation(block, definition.index(), definition.resultNumber());
        };
    }

    private static int resultNumber(int count, int slot) {
        return count > 1 ? slot + 1 : 0;
    }

    private static String resultLocation(String block, int index, int resultNumber) {
        return instructionLocation(block, index) + (resultNumber == 0 ? " result" : " result " + resultNumber);
    }

    private static String parameterLocation(String block, int index) {
        return block + ", parameter " + (index + 1);
    }

    private static String instructionLocation(String block, int index) {
        return block + ", instruction " + (index + 1);
    }

    private static String ordinaryLocation(String block, int index, HirInstruction<Hir> instruction) {
        return instructionLocation(block, index) + " (" + instruction.opcode().opcodeName() + ")";
    }

    private String ordinaryReadLocation(BlockView block, int index, int argumentIndex, String role) {
        return ordinaryLocation(blockLocation(block.id()), index, block.instructions().get(index)) + " "
                + HirInstructionReads.describeRole(role, argumentIndex);
    }

    private String edgeLocation(EdgeOccurrence occurrence) {
        return blockLocation(occurrence.senderId()) + ", " + occurrence.position().label + " edge to "
                + blockLabel(occurrence.edge().targetBlockId());
    }

    private String blockLocation(BlockId id) {
        return functionLocation() + ", " + blockLabel(id);
    }

    private String blockLabel(BlockId id) {
        var name = view.blockNames().get(id);
        var number = blockNumbers.get(id);
        var label = name == null ? "unnamed block" : "block '" + name + "'";
        return number == null ? label : label + " (#" + number + ")";
    }

    private String valueLabel(ValueId id) {
        var name = view.valueNames().get(id);
        return name == null ? "unnamed value" : "value '" + name + "'";
    }

    private String functionLocation() {
        return "Function '" + view.name() + "'";
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }

    /// Checked structure facts from a single validation run.
    ///
    /// @param entryBlockId the checked entry block identity
    /// @param definitions  the unique defining point of each SSA value
    /// @param edges        the edge occurrences in block order, with true before false
    /// @param predecessors the ordered incoming edge occurrences for each block, including entry
    record ValidatedStructure(
            BlockId entryBlockId,
            Map<ValueId, Definition> definitions,
            List<EdgeOccurrence> edges,
            Map<BlockId, List<EdgeOccurrence>> predecessors
    ) {
        ValidatedStructure {
            definitions = Map.copyOf(definitions);
            edges = List.copyOf(edges);
            var incoming = new HashMap<BlockId, List<EdgeOccurrence>>();
            predecessors.forEach((block, occurrences) -> incoming.put(block, List.copyOf(occurrences)));
            predecessors = Map.copyOf(incoming);
        }
    }

    /// The block and dominator sets shared by all ordinary reads in the block.
    ///
    /// @param block      the block whose instructions contain the reads
    /// @param dominators the dominator sets for this validation run
    private record OrdinaryUseSite(BlockView block, Map<BlockId, Set<BlockId>> dominators) {
    }

    /// Defining point of an SSA value.
    ///
    /// @param blockId      the defining block
    /// @param kind         whether this is a parameter or a result
    /// @param index        the zero-based position in the parameter or ordinary instruction list
    /// @param resultNumber the one-based result position for multi-result instructions, zero otherwise
    record Definition(BlockId blockId, DefinitionKind kind, int index, int resultNumber) {
    }

    enum DefinitionKind {PARAMETER, INSTRUCTION_RESULT}

    /// One use of an edge at its sender's terminator, even if another branch uses the same edge.
    ///
    /// @param senderId the block whose terminator sends the edge
    /// @param position the outgoing branch slot in that terminator
    /// @param edge     the checked target identity and ordered argument list
    record EdgeOccurrence(BlockId senderId, EdgePosition position, HirEdge edge) {
    }

    enum EdgePosition {
        GOTO("goto"), TRUE("go_if true"), FALSE("go_if false");

        private final String label;

        EdgePosition(String label) {
            this.label = label;
        }
    }
}
