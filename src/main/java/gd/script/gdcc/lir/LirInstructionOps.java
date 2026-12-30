package gd.script.gdcc.lir;

import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AssignInsn;
import gd.script.gdcc.insn.AttributeOperand.BooleanValue;
import gd.script.gdcc.insn.AttributeOperand.FloatValue;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.AttributeOperand.OperatorValue;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// Projects LIR instructions onto the slots, labels, and attributes used by LIR text and comparison.
public final class LirInstructionOps {
    private LirInstructionOps() {
    }

    /// Returns the result slot identifier without `$`, or null if there is no result.
    public static @Nullable String resultId(@NotNull LirInstruction<Lir> instruction) {
        return LirSlot.defId(instruction.result());
    }

    /// Returns operands in LIR text order, excluding the result and lifecycle provenance.
    /// Variadic tails are appended in order; nested vararg operands are left intact.
    public static @NotNull List<Operand<Lir>> operands(@NotNull LirInstruction<Lir> instruction) {
        return switch (instruction) {
            case LiteralBoolInsn(_, var value) -> List.of(new BooleanValue<>(value));
            case LiteralIntInsn(_, var value) -> List.of(new IntValue<>(value));
            case LiteralFloatInsn(_, var value) -> List.of(new FloatValue<>(value));
            case LiteralStringInsn(_, var value) -> List.of(string(value));
            case LiteralStringNameInsn(_, var value) -> List.of(string(value));
            case LiteralNodePathInsn(_, var value) -> List.of(string(value));
            case LiteralNullInsn(_) -> List.of();
            case LiteralNilInsn(_) -> List.of();
            case ConstructBuiltinInsn(_, var args) -> args;
            case ConstructArrayInsn(_, var className) -> className == null ? List.of() : List.of(string(className));
            case ConstructDictionaryInsn(_, var keyClassName, var valueClassName) ->
                    dictionaryHints(keyClassName, valueClassName);
            case ConstructContainerLiteralInsn(_, var elements) -> elements;
            case ConstructObjectInsn(_, var className) -> List.of(string(className));
            case ConstructSignalInsn(_, var receiver, var signalName) -> List.of(receiver, string(signalName));
            case ConstructCallableInsn(_, var receiver, var methodName) -> List.of(receiver, string(methodName));
            case ConstructStandaloneCallableInsn(_, var kind, var ownerName, var callableName) ->
                    List.of(string(kind.token()), string(ownerName), string(callableName));
            case ConstructLambdaInsn(_, var lambdaName, var captures) -> appendTail(List.of(string(lambdaName)), captures);
            case UnaryOpInsn(_, var op, var operand) -> List.of(new OperatorValue<>(op), operand);
            case BinaryOpInsn(_, var op, var left, var right) -> List.of(new OperatorValue<>(op), left, right);
            case DestructInsn(var variable, _) -> List.of(variable);
            case TryOwnObjectInsn(var object, _) -> List.of(object);
            case TryReleaseObjectInsn(var object, _) -> List.of(object);
            case GetVariantTypeInsn(_, var variant) -> List.of(variant);
            case GetClassNameInsn(_, var value) -> List.of(value);
            case ObjectCastInsn(_, var className, var value) -> List.of(string(className), value);
            case BuiltinCastInsn(_, var targetTypeName, var value) -> List.of(string(targetTypeName), value);
            case IsInstanceOfInsn(_, var typeName, var value) -> List.of(string(typeName), value);
            case PackVariantInsn(_, var value) -> List.of(value);
            case UnpackVariantInsn(_, var variant) -> List.of(variant);
            case VariantIsNilInsn(_, var variant) -> List.of(variant);
            case ObjectIsNullInsn(_, var object) -> List.of(object);
            case VariantGetInsn(_, var variant, var key) -> List.of(variant, key);
            case VariantGetKeyedInsn(_, var variant, var key) -> List.of(variant, key);
            case VariantGetNamedInsn(_, var variant, var name) -> List.of(variant, name);
            case VariantGetIndexedInsn(_, var variant, var index) -> List.of(variant, index);
            case VariantSetInsn<Lir> set -> List.of(set.variant(), set.key(), set.value());
            case VariantSetKeyedInsn<Lir> set -> List.of(set.keyedVariant(), set.key(), set.value());
            case VariantSetNamedInsn<Lir> set -> List.of(set.namedVariant(), set.name(), set.value());
            case VariantSetIndexedInsn<Lir> set -> List.of(set.variant(), set.index(), set.value());
            case CallGlobalInsn(_, var functionName, var args) -> appendTail(List.of(string(functionName)), args);
            case CallMethodInsn(_, _, var methodName, var object, var args) ->
                    appendTail(List.of(string(methodName), object), args);
            case CallSuperMethodInsn(_, var methodName, var object, var args) ->
                    appendTail(List.of(string(methodName), object), args);
            case CallStaticMethodInsn(_, var className, var methodName, var args) ->
                    appendTail(List.of(string(className), string(methodName)), args);
            case CallIntrinsicInsn(_, var intrinsicName, var args) -> appendTail(List.of(string(intrinsicName)), args);
            case GotoInsn(var target) -> List.of(target);
            case GoIfInsn(var condition, var yes, var no) -> List.of(condition, yes, no);
            case ReturnInsn(var returnValue) ->
                    LirSlot.useId(returnValue) == null ? List.of() : List.of(returnValue);
            case AwaitInsn(_, var operand) -> List.of(operand);
            case LoadPropertyInsn(_, var propertyName, var object, var mode) ->
                    propertyOperands(mode, List.of(string(propertyName), object));
            case StorePropertyInsn(var propertyName, var object, var value, var mode) ->
                    propertyOperands(mode, List.of(string(propertyName), object, value));
            case LoadStaticInsn(_, var className, var staticName, var mode) ->
                    propertyOperands(mode, List.of(string(className), string(staticName)));
            case StoreStaticInsn(var className, var staticName, var value, var mode) ->
                    propertyOperands(mode, List.of(string(className), string(staticName), value));
            case AssignInsn(_, var source) -> List.of(source);
            case NopInsn<Lir> _ -> List.of();
            case LineNumberInsn(var lineNumber) -> List.of(new IntValue<>(lineNumber));
            case AssertInsn(var condition, var message) ->
                    LirSlot.useId(message) == null ? List.of(condition) : List.of(condition, message);
            case AssertObjectLiveInsn(var object) -> List.of(object);
        };
    }

    /// Compares the opcode, slot result, and operand projection, not record identity or provenance.
    public static boolean checkEquals(@NotNull LirInstruction<Lir> first, @NotNull LirInstruction<Lir> second) {
        return first.opcode() == second.opcode()
                && Objects.equals(resultId(first), resultId(second))
                && Objects.equals(operands(first), operands(second));
    }

    private static StringValue<Lir> string(String value) {
        return new StringValue<>(value);
    }

    private static List<Operand<Lir>> propertyOperands(PropertyAccessMode mode, List<Operand<Lir>> required) {
        if (mode == PropertyAccessMode.DEFAULT) {
            return required;
        }
        var operands = new ArrayList<>(required);
        operands.add(string(PropertyAccessMode.RAW_TOKEN));
        return List.copyOf(operands);
    }

    private static List<Operand<Lir>> dictionaryHints(@Nullable String keyClassName, @Nullable String valueClassName) {
        var operands = new ArrayList<Operand<Lir>>();
        if (keyClassName != null) operands.add(string(keyClassName));
        if (valueClassName != null) operands.add(string(valueClassName));
        return operands;
    }

    private static List<Operand<Lir>> appendTail(List<Operand<Lir>> prefix, List<Operand<Lir>> tail) {
        var operands = new ArrayList<>(prefix);
        operands.addAll(tail);
        return operands;
    }
}
