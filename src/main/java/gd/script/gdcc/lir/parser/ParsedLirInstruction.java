package gd.script.gdcc.lir.parser;


import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AttributeOperand.BooleanValue;
import gd.script.gdcc.insn.AttributeOperand.FloatValue;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.AttributeOperand.OperatorValue;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.AwaitInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.CallSuperMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructContainerLiteralInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructLambdaInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.DestructInsn;
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirSlot;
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
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.TryOwnObjectInsn;
import gd.script.gdcc.insn.TryReleaseObjectInsn;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// A tokenized LIR instruction and its source location for conversion diagnostics.
///
/// @param resultId the result slot identifier without `$`, or null if absent
/// @param opcode the recognized LIR opcode
/// @param operands the tokenized operands in text order
/// @param lineNumber the one-based source line
/// @param columnNumber the one-based opcode column
/// @param lirLine the original instruction line
public record ParsedLirInstruction(
        @Nullable String resultId,
        @NotNull GdInstruction opcode,
        @NotNull List<Operand<Lir>> operands,
        int lineNumber,
        int columnNumber,
        @NotNull String lirLine
) {

    public @NotNull LirInstruction<Lir> toConcrete() {
        try {
            return switch (opcode) {
                case LITERAL_BOOL -> {
                    var v = (BooleanValue<Lir>) operands.getFirst();
                    yield LiteralBoolInsn.lir(resultId, v.value());
                }
                case LITERAL_INT -> {
                    var v = (IntValue<Lir>) operands.getFirst();
                    yield LiteralIntInsn.lir(resultId, v.value());
                }
                case LITERAL_FLOAT -> {
                    var v = (FloatValue<Lir>) operands.getFirst();
                    yield LiteralFloatInsn.lir(resultId, v.value());
                }
                case LITERAL_STRING -> {
                    var v = (StringValue<Lir>) operands.getFirst();
                    yield LiteralStringInsn.lir(resultId, v.value());
                }
                case LITERAL_STRING_NAME -> {
                    var v = (StringValue<Lir>) operands.getFirst();
                    yield LiteralStringNameInsn.lir(resultId, v.value());
                }
                case LITERAL_NODE_PATH -> {
                    var v = (StringValue<Lir>) operands.getFirst();
                    yield LiteralNodePathInsn.lir(resultId, v.value());
                }
                case LITERAL_NULL -> LiteralNullInsn.lir(resultId);
                case LITERAL_NIL -> LiteralNilInsn.lir(resultId);

                case CONSTRUCT_BUILTIN -> ConstructBuiltinInsn.lir(resultId, List.copyOf(operands));
                case CONSTRUCT_ARRAY -> {
                    String cls = null;
                    if (!operands.isEmpty()) cls = ((StringValue<Lir>) operands.getFirst()).value();
                    yield ConstructArrayInsn.lir(resultId, cls);
                }
                case CONSTRUCT_DICTIONARY -> {
                    String k = null, v = null;
                    if (!operands.isEmpty()) k = ((StringValue<Lir>) operands.getFirst()).value();
                    if (operands.size() > 1) v = ((StringValue<Lir>) operands.get(1)).value();
                    yield ConstructDictionaryInsn.lir(resultId, k, v);
                }
                case CONSTRUCT_CONTAINER_LITERAL -> ConstructContainerLiteralInsn.lir(resultId, List.copyOf(operands));
                case CONSTRUCT_OBJECT -> {
                    var cls = ((StringValue<Lir>) operands.getFirst()).value();
                    yield ConstructObjectInsn.lir(resultId, cls);
                }
                case CONSTRUCT_SIGNAL -> {
                    var receiverVarId = ((LirSlot) operands.getFirst()).id();
                    var signalName = ((StringValue<Lir>) operands.get(1)).value();
                    yield ConstructSignalInsn.lir(resultId, receiverVarId, signalName);
                }
                case CONSTRUCT_CALLABLE -> {
                    var receiverVarId = ((LirSlot) operands.getFirst()).id();
                    var methodName = ((StringValue<Lir>) operands.get(1)).value();
                    yield ConstructCallableInsn.lir(resultId, receiverVarId, methodName);
                }
                case CONSTRUCT_STANDALONE_CALLABLE -> {
                    var kindToken = ((StringValue<Lir>) operands.getFirst()).value();
                    var ownerName = ((StringValue<Lir>) operands.get(1)).value();
                    var callableName = ((StringValue<Lir>) operands.get(2)).value();
                    try {
                        yield ConstructStandaloneCallableInsn.lir(
                                resultId,
                                StandaloneCallableKind.requireToken(kindToken),
                                ownerName,
                                callableName
                        );
                    } catch (IllegalArgumentException ex) {
                        throw new LirInsnParsingException(lineNumber, columnNumber, lirLine, ex.getMessage());
                    }
                }
                case CONSTRUCT_LAMBDA -> {
                    var lambdaName = ((StringValue<Lir>) operands.getFirst()).value();
                    var captures = new ArrayList<Operand<Lir>>();
                    for (int i = 1; i < operands.size(); i++) captures.add(operands.get(i));
                    yield ConstructLambdaInsn.lir(resultId, lambdaName, captures);
                }

                case DESTRUCT -> {
                    var id = ((LirSlot) operands.getFirst()).id();
                    yield DestructInsn.lir(id, resolveLifecycleProvenance());
                }
                case TRY_OWN_OBJECT -> {
                    var id = ((LirSlot) operands.getFirst()).id();
                    yield TryOwnObjectInsn.lir(id, resolveLifecycleProvenance());
                }
                case TRY_RELEASE_OBJECT -> {
                    var id = ((LirSlot) operands.getFirst()).id();
                    yield TryReleaseObjectInsn.lir(id, resolveLifecycleProvenance());
                }

                case UNARY_OP -> {
                    var op = ((OperatorValue<Lir>) operands.getFirst()).operator();
                    var id = ((LirSlot) operands.get(1)).id();
                    yield UnaryOpInsn.lir(resultId, op, id);
                }
                case BINARY_OP -> {
                    var op = ((OperatorValue<Lir>) operands.getFirst()).operator();
                    var left = ((LirSlot) operands.get(1)).id();
                    var right = ((LirSlot) operands.get(2)).id();
                    yield BinaryOpInsn.lir(resultId, op, left, right);
                }

                case VARIANT_GET ->
                        VariantGetInsn.lir(resultId, ((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id());
                case VARIANT_GET_KEYED ->
                        VariantGetKeyedInsn.lir(resultId, ((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id());
                case VARIANT_GET_NAMED ->
                        VariantGetNamedInsn.lir(resultId, ((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id());
                case VARIANT_GET_INDEXED ->
                        VariantGetIndexedInsn.lir(resultId, ((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id());
                case VARIANT_SET ->
                        VariantSetInsn.lir(((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id(), ((LirSlot) operands.get(2)).id());
                case VARIANT_SET_KEYED ->
                        VariantSetKeyedInsn.lir(((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id(), ((LirSlot) operands.get(2)).id());
                case VARIANT_SET_NAMED ->
                        VariantSetNamedInsn.lir(((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id(), ((LirSlot) operands.get(2)).id());
                case VARIANT_SET_INDEXED ->
                        VariantSetIndexedInsn.lir(((LirSlot) operands.getFirst()).id(), ((LirSlot) operands.get(1)).id(), ((LirSlot) operands.get(2)).id());

                case GET_VARIANT_TYPE -> GetVariantTypeInsn.lir(resultId, ((LirSlot) operands.getFirst()).id());
                case GET_CLASS_NAME -> GetClassNameInsn.lir(resultId, ((LirSlot) operands.getFirst()).id());
                case OBJECT_CAST ->
                        ObjectCastInsn.lir(resultId, ((StringValue<Lir>) operands.getFirst()).value(), ((LirSlot) operands.get(1)).id());
                case BUILTIN_CAST -> {
                    // Result is required by LIR contract; fail parse instead of NPE from the record.
                    if (resultId == null) {
                        throw new LirInsnParsingException(
                                lineNumber, columnNumber, lirLine,
                                "builtin_cast requires a result variable");
                    }
                    yield BuiltinCastInsn.lir(
                            resultId,
                            ((StringValue<Lir>) operands.getFirst()).value(),
                            ((LirSlot) operands.get(1)).id());
                }
                case IS_INSTANCE_OF ->
                        IsInstanceOfInsn.lir(resultId, ((StringValue<Lir>) operands.getFirst()).value(), ((LirSlot) operands.get(1)).id());
                case PACK_VARIANT ->
                        PackVariantInsn.lir(Objects.requireNonNull(resultId), ((LirSlot) operands.getFirst()).id());
                case UNPACK_VARIANT ->
                        UnpackVariantInsn.lir(Objects.requireNonNull(resultId), ((LirSlot) operands.getFirst()).id());
                case VARIANT_IS_NIL -> VariantIsNilInsn.lir(resultId, ((LirSlot) operands.getFirst()).id());
                case OBJECT_IS_NULL -> ObjectIsNullInsn.lir(resultId, ((LirSlot) operands.getFirst()).id());

                case GOTO -> GotoInsn.lir(((LirEdge) operands.getFirst()).label());
                case GO_IF ->
                        GoIfInsn.lir(((LirSlot) operands.getFirst()).id(), ((LirEdge) operands.get(1)).label(), ((LirEdge) operands.get(2)).label());
                case RETURN -> {
                    if (operands.isEmpty()) yield ReturnInsn.lir(null);
                    yield ReturnInsn.lir(((LirSlot) operands.getFirst()).id());
                }

                case CALL_GLOBAL -> {
                    var fname = ((StringValue<Lir>) operands.getFirst()).value();
                    var args = new ArrayList<Operand<Lir>>();
                    for (int i = 1; i < operands.size(); i++) args.add(operands.get(i));
                    yield CallGlobalInsn.lir(resultId, fname, args);
                }
                case CALL_METHOD -> {
                    var mname = ((StringValue<Lir>) operands.getFirst()).value();
                    var obj = ((LirSlot) operands.get(1)).id();
                    var args = new ArrayList<Operand<Lir>>();
                    for (int i = 2; i < operands.size(); i++) args.add(operands.get(i));
                    yield CallMethodInsn.lir(resultId, mname, obj, args);
                }
                case CALL_SUPER_METHOD -> {
                    var mname = ((StringValue<Lir>) operands.getFirst()).value();
                    var obj = ((LirSlot) operands.get(1)).id();
                    var args = new ArrayList<Operand<Lir>>();
                    for (int i = 2; i < operands.size(); i++) args.add(operands.get(i));
                    yield CallSuperMethodInsn.lir(resultId, mname, obj, args);
                }
                case CALL_STATIC_METHOD -> {
                    var cname = ((StringValue<Lir>) operands.getFirst()).value();
                    var mname = ((StringValue<Lir>) operands.get(1)).value();
                    var args = new ArrayList<Operand<Lir>>();
                    for (int i = 2; i < operands.size(); i++) args.add(operands.get(i));
                    yield CallStaticMethodInsn.lir(resultId, cname, mname, args);
                }
                case CALL_INTRINSIC -> {
                    var iname = ((StringValue<Lir>) operands.getFirst()).value();
                    var args = new ArrayList<Operand<Lir>>();
                    for (int i = 1; i < operands.size(); i++) args.add(operands.get(i));
                    yield CallIntrinsicInsn.lir(resultId, iname, args);
                }

                case AWAIT -> {
                    // Result is required by LIR contract; fail parse instead of NPE from the record.
                    // Missing/extra/non-VARIABLE operands are already rejected by the generic shape
                    // checks in SimpleLirBlockInsnParser from the GdInstruction metadata. This layer
                    // only guarantees syntactic shape: operand type dispatch, result variable type,
                    // single-consumer ownership, and the isCoroutine placement rule are all deferred
                    // to the backend generator / validators.
                    if (resultId == null) {
                        throw new LirInsnParsingException(
                                lineNumber, columnNumber, lirLine,
                                "await requires a result variable");
                    }
                    yield AwaitInsn.lir(resultId, ((LirSlot) operands.getFirst()).id());
                }

                case LOAD_PROPERTY -> LoadPropertyInsn.lir(resultId, ((StringValue<Lir>) operands.getFirst()).value(),
                        ((LirSlot) operands.get(1)).id(), resolvePropertyAccessMode());
                case STORE_PROPERTY -> StorePropertyInsn.lir(((StringValue<Lir>) operands.getFirst()).value(),
                        ((LirSlot) operands.get(1)).id(), ((LirSlot) operands.get(2)).id(), resolvePropertyAccessMode());
                case LOAD_STATIC -> LoadStaticInsn.lir(resultId, ((StringValue<Lir>) operands.getFirst()).value(),
                        ((StringValue<Lir>) operands.get(1)).value(), resolvePropertyAccessMode());
                case STORE_STATIC -> StoreStaticInsn.lir(((StringValue<Lir>) operands.getFirst()).value(),
                        ((StringValue<Lir>) operands.get(1)).value(), ((LirSlot) operands.get(2)).id(),
                        resolvePropertyAccessMode());
                case ASSIGN ->
                        AssignInsn.lir(Objects.requireNonNull(resultId), ((LirSlot) operands.getFirst()).id());

                case NOP -> NopInsn.lir();
                case LINE_NUMBER -> LineNumberInsn.lir(Math.toIntExact(((IntValue<Lir>) operands.getFirst()).value()));
                case ASSERT -> {
                    // Operand count/kind are already enforced by SimpleLirBlockInsnParser from the
                    // GdInstruction metadata (1..2 VARIABLE). A parsed result prefix is silently
                    // discarded: AssertInsn has no result, so result() is always null.
                    var conditionId = ((LirSlot) operands.getFirst()).id();
                    String messageId = null;
                    if (operands.size() > 1) {
                        messageId = ((LirSlot) operands.getLast()).id();
                    }
                    yield AssertInsn.lir(conditionId, messageId);
                }
                case ASSERT_OBJECT_LIVE -> AssertObjectLiveInsn.lir(((LirSlot) operands.getFirst()).id());
            };
        } catch (IndexOutOfBoundsException | ClassCastException e) {
            throw new LirInsnParsingException(lineNumber, columnNumber, lirLine, "Error converting parsed instruction to concrete type: " + e.getMessage());
        }
    }

    private @NotNull PropertyAccessMode resolvePropertyAccessMode() {
        // A static member may itself be named "raw"; only an extra operand selects the mode.
        if (operands.size() == opcode.minOperands()) {
            return PropertyAccessMode.DEFAULT;
        }
        if (operands.size() == opcode.maxOperands() && operands.getLast() instanceof StringValue<Lir>(var token)
                && PropertyAccessMode.RAW_TOKEN.equals(token)) {
            return PropertyAccessMode.RAW;
        }
        throw new LirInsnParsingException(lineNumber, columnNumber, lirLine, "Expected property access mode \"raw\"");
    }

    private @NotNull LifecycleProvenance resolveLifecycleProvenance() {
        if (operands.size() < 2) {
            return LifecycleProvenance.UNKNOWN;
        }
        var provenanceName = ((StringValue<Lir>) operands.get(1)).value();
        try {
            return LifecycleProvenance.valueOf(provenanceName);
        } catch (IllegalArgumentException e) {
            throw new LirInsnParsingException(
                    lineNumber,
                    columnNumber,
                    lirLine,
                    "Unknown lifecycle provenance: " + provenanceName
            );
        }
    }
}
