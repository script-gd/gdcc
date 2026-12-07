package gd.script.gdcc.hir;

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
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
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
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Enumerates the ordinary HIR read slots in operand order, independently of their types.
public final class HirInstructionReads {
    private static final int FIXED_SLOT = -1;

    private HirInstructionReads() {
    }

    /// Visits required slots even if malformed, but omits absent optional slots.
    public static <C, P> void forEachRead(HirInstruction<Hir> instruction, C context, P position,
                                          int index, Visitor<C, P> visitor) {
        switch (instruction) {
            case LiteralIntInsn<?> _, LiteralBoolInsn<?> _, LiteralFloatInsn<?> _,
                 LiteralStringInsn<?> _, LiteralStringNameInsn<?> _, LiteralNodePathInsn<?> _,
                 LiteralNullInsn<?> _, LiteralNilInsn<?> _, NopInsn<?> _, LineNumberInsn<?> _,
                 ConstructArrayInsn<?> _, ConstructDictionaryInsn<?> _, ConstructObjectInsn<?> _,
                 ConstructStandaloneCallableInsn<?> _, LoadStaticInsn<?> _ -> {
            }
            case UnaryOpInsn(_, _, var operand) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "operand", operand);
            case BinaryOpInsn(_, _, var left, var right) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "left operand", left);
                visitor.visit(context, position, index, FIXED_SLOT, "right operand", right);
            }
            case GetVariantTypeInsn(_, var variant) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "variant", variant);
            case VariantIsNilInsn(_, var variant) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "variant", variant);
            case ObjectIsNullInsn(_, var object) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "object", object);
            case GetClassNameInsn(_, var value) -> visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case ObjectCastInsn(_, _, var value) -> visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case BuiltinCastInsn(_, _, var value) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case IsInstanceOfInsn(_, _, var value) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case PackVariantInsn(_, var value) -> visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case UnpackVariantInsn(_, var variant) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "variant", variant);
            case AssertInsn(var condition, var message) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "condition", condition);
                if (message != null) {
                    visitor.visit(context, position, index, FIXED_SLOT, "message", message);
                }
            }
            case AssertObjectLiveInsn(var object) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "object", object);
            case ConstructBuiltinInsn(_, var args) -> forEachArgument(args, context, position, index, visitor);
            case ConstructContainerLiteralInsn(_, var elements) ->
                    forEachArgument(elements, context, position, index, visitor);
            case ConstructSignalInsn(_, var receiver, _) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
            case ConstructCallableInsn(_, var receiver, _) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
            case CallGlobalInsn(_, _, var args) -> forEachArgument(args, context, position, index, visitor);
            case CallMethodInsn(_, _, var receiver, var args) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                forEachArgument(args, context, position, index, visitor);
            }
            case CallStaticMethodInsn(_, _, _, var args) -> forEachArgument(args, context, position, index, visitor);
            case CallIntrinsicInsn(_, _, var args) -> forEachArgument(args, context, position, index, visitor);
            case VariantGetInsn(_, var receiver, var key) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "key", key);
            }
            case VariantGetKeyedInsn(_, var receiver, var key) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "key", key);
            }
            case VariantGetNamedInsn(_, var receiver, var name) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "name", name);
            }
            case VariantGetIndexedInsn(_, var receiver, var offset) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "index", offset);
            }
            case VariantSetInsn(var receiver, var key, var value) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "key", key);
                visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            }
            case VariantSetKeyedInsn(var receiver, var key, var value) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "key", key);
                visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            }
            case VariantSetNamedInsn(var receiver, var name, var value) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "name", name);
                visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            }
            case VariantSetIndexedInsn(var receiver, var offset, var value) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "index", offset);
                visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            }
            case LoadPropertyInsn(_, _, var receiver) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
            case StorePropertyInsn(_, var receiver, var value) -> {
                visitor.visit(context, position, index, FIXED_SLOT, "receiver", receiver);
                visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            }
            case StoreStaticInsn(_, _, var value) ->
                    visitor.visit(context, position, index, FIXED_SLOT, "value", value);
            case HirTerminator<?> _ -> throw new IllegalArgumentException("Expected an ordinary HIR instruction");
        }
    }

    public static String describeRole(String role, int argumentIndex) {
        return argumentIndex == FIXED_SLOT ? role : role + " " + (argumentIndex + 1);
    }

    private static <C, P> void forEachArgument(List<Operand<Hir>> args, C context, P position,
                                               int index, Visitor<C, P> visitor) {
        for (var argument = 0; argument < args.size(); argument++) {
            visitor.visit(context, position, index, argument, "argument", args.get(argument));
        }
    }

    @FunctionalInterface
    public interface Visitor<C, P> {
        void visit(C context, P position, int index, int argumentIndex, String role, @Nullable Operand<Hir> operand);
    }
}
