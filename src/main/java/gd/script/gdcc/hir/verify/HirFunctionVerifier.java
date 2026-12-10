package gd.script.gdcc.hir.verify;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.hir.HirInstructionReads;
import gd.script.gdcc.hir.verify.HirVerificationView.BlockView;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructContainerLiteralInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.Def;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralBoolInsn;
import gd.script.gdcc.insn.LiteralFloatInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralNilInsn;
import gd.script.gdcc.insn.LiteralNodePathInsn;
import gd.script.gdcc.insn.LiteralNullInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LiteralStringNameInsn;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.ObjectIsNullInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantIsNilInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdNodePathType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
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
public final class HirFunctionVerifier {
    private final HirVerificationView view;
    private final HirInstructionFacts facts;
    private final Map<BlockId, Integer> blockNumbers = new HashMap<>();
    private final Map<BlockId, BlockView> blocks = new HashMap<>();
    private final Map<ValueId, Definition> definitions = new HashMap<>();
    private final Map<BlockId, List<EdgeOccurrence>> predecessors = new HashMap<>();
    private final List<EdgeOccurrence> edges = new ArrayList<>();

    private HirFunctionVerifier(HirVerificationView view, HirInstructionFacts facts) {
        this.view = view;
        this.facts = facts;
        for (var index = 0; index < view.blocks().size(); index++) {
            blockNumbers.putIfAbsent(view.blocks().get(index).id(), index + 1);
        }
    }

    /// Checks shape, types and opcode contracts without checking dominance.
    static ValidatedStructure validateStructure(HirVerificationView view) {
        var verifier = new HirFunctionVerifier(view, HirInstructionFacts.empty());
        var entry = verifier.checkStructure(null);
        verifier.checkOpcodeContracts();
        return new ValidatedStructure(entry, verifier.definitions, verifier.edges, verifier.predecessors);
    }

    /// Checks the current function, including SSA dominance and definition order.
    public static void validateHirFunction(HirVerificationView view, HirInstructionFacts facts) {
        validate(view, facts, null);
    }

    /// Checks a module body, requiring complete canonical Object chains at every type root.
    public static void validateModuleBody(HirVerificationView view, HirInstructionFacts facts) {
        validate(view, facts, Objects.requireNonNull(facts, "facts"));
    }

    private static void validate(HirVerificationView view, HirInstructionFacts facts,
                                 @Nullable HirInstructionFacts typeRootFacts) {
        var verifier = new HirFunctionVerifier(view, facts);
        var entry = verifier.checkStructure(typeRootFacts);
        verifier.checkDominance(entry);
        verifier.checkOpcodeContracts();
    }

    private BlockId checkStructure(@Nullable HirInstructionFacts typeRootFacts) {
        checkTypeRoots(typeRootFacts);
        var entry = checkGraph();
        collectDefinitions();
        checkEntrySignature(entry);
        checkTerminatorReads();
        checkEdgeArguments();
        checkOrdinaryReads();
        return entry;
    }

    private void checkOpcodeContracts() {
        checkTerminatorUses();
        checkOrdinaryInstructions();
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
            return valueLabel(use.id(), "value") + " must be defined before use; defined at "
                    + definitionLocation(definition);
        }
        if (!dominators.get(block).contains(definition.blockId())) {
            return "definition of " + valueLabel(use.id(), "value") + " at "
                    + definitionLocation(definition) + " does not dominate this use";
        }
        return null;
    }

    private void checkTypeRoots(@Nullable HirInstructionFacts typeRootFacts) {
        var signature = view.signature();
        var function = functionLocation();
        for (var index = 0; index < signature.parameterTypes().size(); index++) {
            HirTypeVerifier.checkRootType(signature.parameterTypes().get(index), typeRootFacts,
                    function + ", signature parameter " + (index + 1), false);
        }
        HirTypeVerifier.checkRootType(signature.returnType(), typeRootFacts, function + ", signature return type", true);
        for (var block : view.blocks()) {
            var location = blockLocation(block.id());
            for (var index = 0; index < block.parameters().size(); index++) {
                HirTypeVerifier.checkRootType(block.parameters().get(index).type(), typeRootFacts,
                        parameterLocation(location, index), false);
            }
            for (var index = 0; index < block.instructions().size(); index++) {
                var insn = block.instructions().get(index);
                if (insn.result() instanceof HirDef def) {
                    HirTypeVerifier.checkRootType(def.type(), typeRootFacts,
                            instructionLocation(location, index) + " result", false);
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
            for (var index = 0; index < block.parameters().size(); index++) {
                addDefinition(id, DefinitionKind.PARAMETER, index, block.parameters().get(index));
            }
            for (var index = 0; index < block.instructions().size(); index++) {
                if (block.instructions().get(index).result() instanceof HirDef def) {
                    addDefinition(id, DefinitionKind.INSTRUCTION_RESULT, index, def);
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
                    "duplicate definition of " + valueLabel(id, "value")
                            + "; first defined at " + definitionLocation(previous));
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

    private void checkTerminatorReads() {
        for (var block : view.blocks()) {
            var terminator = block.terminator();
            if (terminator instanceof GoIfInsn(var condition, _, _)) {
                requireUseType(condition, blockLocation(block.id()) + ", go_if condition");
            } else if (terminator instanceof ReturnInsn(var value) && value != null) {
                requireUseType(value, blockLocation(block.id()) + ", return");
            }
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
                    checkType(GdBoolType.BOOL, resolvedUseType(condition), position);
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
                        checkType(expected, resolvedUseType(value), position);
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
        if (operand instanceof HirUse(var id) && definitions.containsKey(id)) {
            return;
        }
        requireUseType(operand, ordinaryReadLocation(block, index, argumentIndex, role));
    }

    private void checkOrdinaryInstructions() {
        for (var block : view.blocks()) {
            var location = blockLocation(block.id());
            for (var index = 0; index < block.instructions().size(); index++) {
                var instruction = block.instructions().get(index);
                var position = ordinaryLocation(location, index, instruction);
                switch (instruction) {
                    case NopInsn<?> _ -> {
                    }
                    case LiteralIntInsn<?> _ -> checkResultType(GdIntType.INT, instruction, position);
                    case LiteralBoolInsn<?> _ -> checkResultType(GdBoolType.BOOL, instruction, position);
                    case LiteralFloatInsn<?> _ -> checkResultType(GdFloatType.FLOAT, instruction, position);
                    case LiteralStringInsn(_, var value) -> {
                        checkResultType(GdStringType.STRING, instruction, position);
                        checkLiteralText(value, position);
                    }
                    case LiteralStringNameInsn(_, var value) -> {
                        checkResultType(GdStringNameType.STRING_NAME, instruction, position);
                        checkLiteralText(value, position);
                    }
                    case LiteralNodePathInsn(_, var value) -> {
                        checkResultType(GdNodePathType.NODE_PATH, instruction, position);
                        checkLiteralText(value, position);
                    }
                    case LiteralNullInsn<?> _ -> checkObject(resultType(instruction, position), position + " result");
                    case LiteralNilInsn<?> _ -> {
                        var result = resultType(instruction, position);
                        if (!(result instanceof GdNilType || result instanceof GdVariantType)) {
                            throw invalid(position + " result", "expected Nil or Variant, got " + describe(result));
                        }
                    }
                    case LineNumberInsn(var line) -> {
                        if (line <= 0) {
                            throw invalid(position, "expected a positive line number, got " + line);
                        }
                    }
                    case UnaryOpInsn(_, var op, var operand) -> HirOperatorVerifier.checkUnary(
                            op, resolvedUseType(operand), resultType(instruction, position), facts, position);
                    case BinaryOpInsn(_, var op, var left, var right) -> HirOperatorVerifier.checkBinary(
                            op, resolvedUseType(left), resolvedUseType(right), resultType(instruction, position), facts, position);
                    case AssertInsn(var condition, var message) -> {
                        checkType(GdBoolType.BOOL, resolvedUseType(condition), position + " condition");
                        if (message != null) {
                            checkType(GdStringType.STRING, resolvedUseType(message), position + " message");
                        }
                    }
                    case AssertObjectLiveInsn(var object) -> checkObject(resolvedUseType(object), position + " object");
                    case ObjectIsNullInsn(_, var object) -> {
                        checkResultType(GdBoolType.BOOL, instruction, position);
                        checkObject(resolvedUseType(object), position + " object");
                    }
                    case GetVariantTypeInsn(_, var variant) -> {
                        checkResultType(GdIntType.INT, instruction, position);
                        checkType(GdVariantType.VARIANT, resolvedUseType(variant), position + " variant");
                    }
                    case VariantIsNilInsn(_, var variant) -> {
                        checkResultType(GdBoolType.BOOL, instruction, position);
                        checkType(GdVariantType.VARIANT, resolvedUseType(variant), position + " variant");
                    }
                    case GetClassNameInsn<?> _ -> checkResultType(GdStringType.STRING, instruction, position);
                    case ObjectCastInsn(var result, var name, var source) -> HirTypeInstructionVerifier.checkObjectCast(
                            name, resolvedUseType(source),
                            result == null ? null : requireInstructionResult(result, position + " result").type(),
                            facts, position);
                    case BuiltinCastInsn(_, var name, var source) -> HirTypeInstructionVerifier.checkBuiltinCast(
                            name, resolvedUseType(source), resultType(instruction, position), facts, position);
                    case IsInstanceOfInsn(_, var name, var source) -> {
                        checkResultType(GdBoolType.BOOL, instruction, position);
                        HirTypeInstructionVerifier.checkInstanceOf(name, resolvedUseType(source), facts, position);
                    }
                    case PackVariantInsn(_, var value) -> {
                        checkResultType(GdVariantType.VARIANT, instruction, position);
                        var type = resolvedUseType(value);
                        if (!HirVariantTypeSupport.supportsPayload(type, facts)) {
                            throw invalid(position + " value", "cannot pack " + describe(type) + " into Variant");
                        }
                    }
                    case UnpackVariantInsn(_, var variant) -> {
                        var result = resultType(instruction, position);
                        checkType(GdVariantType.VARIANT, resolvedUseType(variant), position + " variant");
                        if (!HirVariantTypeSupport.supportsPayload(result, facts)) {
                            throw invalid(position + " result", "cannot unpack Variant into " + describe(result));
                        }
                    }
                    case ConstructBuiltinInsn(_, var args) -> HirConstructionVerifier.checkBuiltin(
                            resultType(instruction, position), resolvedArgumentTypes(args), facts, position);
                    case ConstructArrayInsn(_, var hint) -> HirConstructionVerifier.checkArray(
                            hint, resultType(instruction, position), facts, position);
                    case ConstructDictionaryInsn(_, var keyHint, var valueHint) ->
                            HirConstructionVerifier.checkDictionary(
                                    keyHint, valueHint, resultType(instruction, position), facts, position);
                    case ConstructContainerLiteralInsn(_, var elements) ->
                            HirConstructionVerifier.checkContainerLiteral(
                                    resultType(instruction, position), resolvedArgumentTypes(elements), facts, position);
                    case ConstructObjectInsn(_, var name) -> HirConstructionVerifier.checkObject(
                            name, resultType(instruction, position), facts, position);
                    case ConstructSignalInsn(_, var receiver, var name) -> {
                        var receiverId = resolvedUseId(receiver);
                        HirBindingInstructionVerifier.checkSignal(
                                name, resolvedUseType(receiverId), resultType(instruction, position), facts, position);
                        checkLiveGuardBefore(block, index, receiverId, position);
                    }
                    case ConstructCallableInsn(_, var receiver, var name) -> {
                        var receiverId = resolvedUseId(receiver);
                        var receiverType = resolvedUseType(receiverId);
                        HirBindingInstructionVerifier.checkCallable(
                                name, receiverType, resultType(instruction, position), facts, position);
                        if (receiverType instanceof GdObjectType) {
                            checkLiveGuardBefore(block, index, receiverId, position);
                        }
                    }
                    case ConstructStandaloneCallableInsn(_, var kind, var owner, var name) ->
                            HirBindingInstructionVerifier.checkStandaloneCallable(
                                    kind, owner, name, resultType(instruction, position), facts, position);
                    case CallGlobalInsn(var result, var name, var args) -> HirCallVerifier.checkGlobal(
                            name, resolvedArgumentTypes(args), optionalResultType(result, position), facts, position);
                    case CallMethodInsn(var result, var name, var receiver, var args) -> {
                        var receiverId = resolvedUseId(receiver);
                        var receiverType = resolvedUseType(receiverId);
                        HirCallVerifier.checkMethod(name, receiverType, resolvedArgumentTypes(args),
                                optionalResultType(result, position), facts, position);
                        if (receiverType instanceof GdObjectType) {
                            checkLiveGuardBefore(block, index, receiverId, position);
                        }
                    }
                    case CallStaticMethodInsn(var result, var owner, var name, var args) ->
                            HirCallVerifier.checkStaticMethod(
                                    owner, name, resolvedArgumentTypes(args), optionalResultType(result, position), facts, position);
                    case CallIntrinsicInsn(_, var name, var args) -> HirCallVerifier.checkIntrinsic(
                            name, resolvedArgumentTypes(args), resultType(instruction, position), position);
                    case VariantGetInsn(_, var receiver, var key) -> HirIndexAccessVerifier.checkGet(
                            GdInstruction.VARIANT_GET, resolvedUseType(receiver), resolvedUseType(key),
                            resultType(instruction, position), facts, position);
                    case VariantGetKeyedInsn(_, var receiver, var key) -> HirIndexAccessVerifier.checkGet(
                            GdInstruction.VARIANT_GET_KEYED, resolvedUseType(receiver), resolvedUseType(key),
                            resultType(instruction, position), facts, position);
                    case VariantGetNamedInsn(_, var receiver, var name) -> HirIndexAccessVerifier.checkGet(
                            GdInstruction.VARIANT_GET_NAMED, resolvedUseType(receiver), resolvedUseType(name),
                            resultType(instruction, position), facts, position);
                    case VariantGetIndexedInsn(_, var receiver, var offset) -> HirIndexAccessVerifier.checkGet(
                            GdInstruction.VARIANT_GET_INDEXED, resolvedUseType(receiver), resolvedUseType(offset),
                            resultType(instruction, position), facts, position);
                    case VariantSetInsn(var receiver, var key, var value) -> HirIndexAccessVerifier.checkSet(
                            GdInstruction.VARIANT_SET, resolvedUseType(receiver), resolvedUseType(key),
                            resolvedUseType(value), facts, position);
                    case VariantSetKeyedInsn(var receiver, var key, var value) -> HirIndexAccessVerifier.checkSet(
                            GdInstruction.VARIANT_SET_KEYED, resolvedUseType(receiver), resolvedUseType(key),
                            resolvedUseType(value), facts, position);
                    case VariantSetNamedInsn(var receiver, var name, var value) -> HirIndexAccessVerifier.checkSet(
                            GdInstruction.VARIANT_SET_NAMED, resolvedUseType(receiver), resolvedUseType(name),
                            resolvedUseType(value), facts, position);
                    case VariantSetIndexedInsn(var receiver, var offset, var value) -> HirIndexAccessVerifier.checkSet(
                            GdInstruction.VARIANT_SET_INDEXED, resolvedUseType(receiver), resolvedUseType(offset),
                            resolvedUseType(value), facts, position);
                    case LoadPropertyInsn(_, var name, var receiver) -> {
                        var receiverId = resolvedUseId(receiver);
                        var receiverType = resolvedUseType(receiverId);
                        HirPropertyAccessVerifier.checkLoad(name, receiverType, resultType(instruction, position),
                                facts, position);
                        if (receiverType instanceof GdObjectType) {
                            checkLiveGuardBefore(block, index, receiverId, position);
                        }
                    }
                    case StorePropertyInsn(var name, var receiver, var value) -> {
                        var receiverId = resolvedUseId(receiver);
                        HirPropertyAccessVerifier.checkStore(name, resolvedUseType(receiverId), resolvedUseType(value),
                                facts, position);
                        checkLiveGuardBefore(block, index, receiverId, position);
                    }
                    case LoadStaticInsn(_, var owner, var name) -> HirStaticAccessVerifier.checkLoad(
                            owner, name, resultType(instruction, position), facts, position);
                    case StoreStaticInsn(var owner, var name, var value) -> HirStaticAccessVerifier.checkStore(
                            owner, name, resolvedUseType(value), facts, position);
                    case HirTerminator<Hir> terminator -> throw misplacedTerminator(block.id(), index, terminator);
                }
            }
        }
    }

    private static void checkLiteralText(@Nullable String text, String position) {
        if (text == null) {
            throw invalid(position, "expected a string payload, got none");
        }
    }

    private static void checkObject(GdType actual, String position) {
        if (!(actual instanceof GdObjectType)) {
            throw invalid(position, "expected Object, got " + describe(actual));
        }
    }

    private void checkLiveGuardBefore(BlockView block, int index, ValueId receiverId, String position) {
        if (index > 0 && block.instructions().get(index - 1) instanceof AssertObjectLiveInsn(var guarded)
                && guarded instanceof HirUse(var guardedId) && guardedId == receiverId) {
            return;
        }
        throw invalid(position + " receiver", "expected an immediately preceding assert_object_live on the same "
                + valueLabel(receiverId, "SSA value"));
    }

    private static void checkResultType(GdType expected, HirInstruction<Hir> instruction, String position) {
        checkType(expected, resultType(instruction, position), position + " result");
    }

    private static GdType resultType(HirInstruction<Hir> instruction, String position) {
        return requireInstructionResult(instruction.result(), position + " result").type();
    }

    private static @Nullable GdType optionalResultType(@Nullable Def<Hir> result, String position) {
        return result == null ? null : requireInstructionResult(result, position + " result").type();
    }

    private static HirDef requireInstructionResult(@Nullable Def<Hir> result, String position) {
        if (!(result instanceof HirDef def)) {
            throw invalid(position, "expected a HIR definition, got " + presentOperand(result));
        }
        return def;
    }

    private GdType resolvedUseType(Operand<Hir> operand) {
        return resolvedUseType(resolvedUseId(operand));
    }

    private GdType resolvedUseType(ValueId id) {
        return definitions.get(id).type();
    }

    private static ValueId resolvedUseId(Operand<Hir> operand) {
        if (operand instanceof HirUse(var id)) {
            return id;
        }
        throw new IllegalStateException("A verified read must be a HIR value use");
    }

    private List<GdType> resolvedArgumentTypes(List<Operand<Hir>> arguments) {
        if (arguments.isEmpty()) {
            return List.of();
        }
        var types = new ArrayList<GdType>(arguments.size());
        for (var argument : arguments) {
            types.add(resolvedUseType(argument));
        }
        return types;
    }

    private GdType requireUseType(@Nullable Operand<Hir> operand, String position) {
        if (!(operand instanceof HirUse(var id))) {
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
        return definition.type();
    }

    private static InvalidHirFunctionException invalidUseOperand(@Nullable Operand<Hir> operand, String position) {
        return invalid(position, "expected a HIR value use, got " + presentOperand(operand));
    }

    static void checkType(GdType expected, GdType actual, String position) {
        if (!HirTypeVerifier.sameValidatedType(expected, actual)) {
            throw invalid(position, "expected " + HirTypeVerifier.describeValidatedType(expected)
                    + ", got " + HirTypeVerifier.describeValidatedType(actual));
        }
    }

    private static String describe(GdType type) {
        return HirTypeVerifier.describeValidatedType(type);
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

    private String valueLabel(ValueId id, String kind) {
        var name = view.valueNames().get(id);
        return name == null ? "unnamed " + kind : kind + " '" + name + "'";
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

    /// The block and dominator sets shared by all ordinary reads in the block.
    ///
    /// @param block      the block whose instructions contain the reads
    /// @param dominators the dominator sets for this validation run
    private record OrdinaryUseSite(BlockView block, Map<BlockId, Set<BlockId>> dominators) {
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
