package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirVerificationView.BlockView;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.Use;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Checks function structure, types and SSA use sites before freezing.
final class HirFunctionVerifier {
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

    /// Checks shape and types without checking dominance, and returns the checked structure facts.
    static ValidatedStructure validateStructure(HirVerificationView view) {
        var verifier = new HirFunctionVerifier(view);
        var entry = verifier.checkStructure();
        return new ValidatedStructure(entry, verifier.definitions, verifier.edges, verifier.predecessors);
    }

    /// Checks the current function, including SSA dominance and definition order.
    static void validateHirFunction(HirVerificationView view) {
        var verifier = new HirFunctionVerifier(view);
        var entry = verifier.checkStructure();
        verifier.checkDominance(entry);
    }

    private BlockId checkStructure() {
        checkTypeRoots();
        var entry = checkGraph();
        collectDefinitions();
        checkEntrySignature(entry);
        checkTerminatorUses();
        checkEdgeArguments();
        return entry;
    }

    private void checkDominance(BlockId entry) {
        var dominators = computeDominators(entry);

        // The ordinary instruction literal_int defines a value but does not read one.
        for (var block : view.blocks()) {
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
        var definition = definitions.get(use.id());
        if (definition.blockId() == block) {
            if (definition.kind() == DefinitionKind.PARAMETER || definition.index() < index) {
                return;
            }
            throw invalid(position, "value '" + view.valueNames().get(use.id()) + "' must be defined before use; defined at "
                    + definitionLocation(definition));
        }
        if (!dominators.get(block).contains(definition.blockId())) {
            throw invalid(position, "definition of value '" + view.valueNames().get(use.id()) + "' at "
                    + definitionLocation(definition) + " does not dominate this use");
        }
    }

    private void checkTypeRoots() {
        var signature = view.signature();
        var function = functionLocation();
        for (var index = 0; index < signature.parameterTypes().size(); index++) {
            HirTypeVerifier.checkValueType(signature.parameterTypes().get(index),
                    function + ", signature parameter " + (index + 1));
        }
        HirTypeVerifier.checkReturnType(signature.returnType(), function + ", signature return type");
        for (var block : view.blocks()) {
            var location = blockLocation(block.id());
            for (var index = 0; index < block.parameters().size(); index++) {
                HirTypeVerifier.checkValueType(block.parameters().get(index).type(), parameterLocation(location, index));
            }
            for (var index = 0; index < block.instructions().size(); index++) {
                var insn = block.instructions().get(index);
                if (insn.result() instanceof HirDef def) {
                    HirTypeVerifier.checkValueType(def.type(), instructionLocation(location, index) + " result");
                }
            }
        }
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
            var location = blockLocation(id);
            for (var index = 0; index < block.parameters().size(); index++) {
                addDefinition(id, DefinitionKind.PARAMETER, index, block.parameters().get(index));
            }
            for (var index = 0; index < block.instructions().size(); index++) {
                switch (block.instructions().get(index)) {
                    case LiteralIntInsn(var result, _) -> {
                        var resultPosition = instructionLocation(location, index) + " (literal_int) result";
                        if (!(result instanceof HirDef def)) {
                            throw invalid(resultPosition, "expected a HIR definition, got " + presentOperand(result));
                        }
                        addDefinition(id, DefinitionKind.INSTRUCTION_RESULT, index, def);
                        checkType(GdIntType.INT, def.type(), resultPosition);
                    }
                    case HirTerminator<Hir> terminator -> throw misplacedTerminator(id, index, terminator);
                }
            }
        }
    }

    private void addDefinition(BlockId block, DefinitionKind kind, int index, HirDef def) {
        var definition = new Definition(block, kind, index, def.type());
        var id = def.id();
        if (!view.valueNames().containsKey(id)) {
            throw invalid(definitionLocation(definition), "definition must use a value identity registered in this function");
        }
        var previous = definitions.putIfAbsent(id, definition);
        if (previous != null) {
            throw invalid(definitionLocation(definition),
                    "duplicate definition of value '" + view.valueNames().get(id)
                            + "'; first defined at " + definitionLocation(previous));
        }
    }

    private void checkEntrySignature(BlockId entry) {
        var location = blockLocation(entry);
        var parameters = blocks.get(entry).parameters();
        var expectedTypes = view.signature().parameterTypes();
        checkArity(expectedTypes.size(), parameters.size(), location, "entry block parameters");
        for (var index = 0; index < parameters.size(); index++) {
            checkType(expectedTypes.get(index), parameters.get(index).type(), parameterLocation(location, index));
        }
    }

    private void checkTerminatorUses() {
        for (var block : view.blocks()) {
            var location = blockLocation(block.id());
            switch (Objects.requireNonNull(block.terminator())) {
                case GotoInsn<?> _ -> {
                }
                case GoIfInsn(var condition, _, _) -> {
                    var position = location + ", go_if condition";
                    checkType(GdBoolType.BOOL, requireUseType(condition, position), position);
                }
                case ReturnInsn(var value) -> {
                    var position = location + ", return";
                    var expected = view.signature().returnType();
                    if (expected instanceof GdVoidType) {
                        if (value != null) {
                            throw invalid(position, "void function requires no return value, got a value operand");
                        }
                    } else {
                        if (value == null) {
                            throw invalid(position, "non-void function requires a return value, got none");
                        }
                        checkType(expected, requireUseType(value, position), position);
                    }
                }
            }
        }
    }

    private void checkEdgeArguments() {
        for (var occurrence : edges) {
            var edge = occurrence.edge();
            var location = edgeLocation(occurrence);
            var parameters = blocks.get(edge.targetBlockId()).parameters();
            for (var index = 0; index < edge.args().size(); index++) {
                var position = location + ", argument " + (index + 1);
                checkType(parameters.get(index).type(), requireUseType(edge.args().get(index), position), position);
            }
        }
    }

    private GdType requireUseType(@Nullable Use<Hir> operand, String position) {
        if (!(operand instanceof HirUse(var id))) {
            throw invalid(position, "expected a HIR value use, got " + presentOperand(operand));
        }
        var definition = definitions.get(id);
        if (definition == null) {
            var name = view.valueNames().get(id);
            throw invalid(position, name == null ? "use of an unregistered value identity"
                    : "use of undefined value '" + name + "'");
        }
        return definition.type();
    }

    private static void checkType(GdType expected, GdType actual, String position) {
        if (!HirTypeVerifier.sameValidatedType(expected, actual)) {
            throw invalid(position, "expected " + HirTypeVerifier.describeValidatedType(expected)
                    + ", got " + HirTypeVerifier.describeValidatedType(actual));
        }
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
            case INSTRUCTION_RESULT -> instructionLocation(block, definition.index()) + " result";
        };
    }

    private static String parameterLocation(String block, int index) {
        return block + ", parameter " + (index + 1);
    }

    private static String instructionLocation(String block, int index) {
        return block + ", instruction " + (index + 1);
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

    private String functionLocation() {
        return "Function '" + view.name() + "'";
    }

    private static InvalidHirFunctionException invalid(String position, String reason) {
        return new InvalidHirFunctionException(position + ": " + reason);
    }

    /// Checked structure facts from a single validation run.
    ///
    /// @param entryBlockId the checked entry block identity
    /// @param definitions  the unique defining point and type of each SSA value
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

    /// Defining point of an SSA value.
    ///
    /// @param blockId the defining block
    /// @param kind    whether this is a parameter or a result
    /// @param index   the zero-based position in the parameter or ordinary instruction list
    /// @param type    the checked type of the value
    record Definition(BlockId blockId, DefinitionKind kind, int index, GdType type) {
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
