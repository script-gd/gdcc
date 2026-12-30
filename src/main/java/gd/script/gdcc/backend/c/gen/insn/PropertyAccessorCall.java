package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CBodyBuilder.TargetRef;
import gd.script.gdcc.backend.c.gen.CBodyBuilder.TempVar;
import gd.script.gdcc.backend.c.gen.CBodyBuilder.ValueRef;
import gd.script.gdcc.backend.c.gen.CPropertyAccessor;
import gd.script.gdcc.backend.c.gen.insn.BackendPropertyAccessResolver.GdccAccessor;
import gd.script.gdcc.lir.LirVariable;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.type.*;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Conversion belongs to the function executing the property instruction. In particular, the
/// engine's registration adapter and an internal caller have different failure continuations.
///
/// @param property declared property, not the (possibly wider) result slot
/// @param signature actual method types, independent of the chosen implementation
/// @param dispatch selected method entry and borrowed receiver, if any
record PropertyAccessorCall(@NotNull CBodyBuilder body, @NotNull PropertyDef property,
                            @NotNull CPropertyAccessor signature, @NotNull GdccAccessor dispatch) {
    /// Subclass and instance syntax both target the declaring class, without a self argument.
    static @NotNull PropertyAccessorCall forStatic(@NotNull CBodyBuilder body,
                                                   @NotNull ClassRegistry.ClassPropertyLookup lookup,
                                                   @NotNull CPropertyAccessor signature) {
        var function = lookup.ownerClass().getName() + "_" + signature.name();
        return new PropertyAccessorCall(body, lookup.property(), signature, new GdccAccessor.Direct(function, null));
    }

    void read(@NotNull LirVariable result) {
        var target = body.targetOfVar(result);
        if (body.classRegistry().checkAssignable(signature.returnType(), property.getType())) {
            invoke(target, null);
            return;
        }
        var raw = body.newTempVariable("getter_result", signature.returnType());
        body.declareUninitializedTempVar(raw);
        invoke(raw, null);
        convert(raw, target, property.getType(), result);
        body.destroyOwnedTemp(raw);
    }

    void write(@NotNull ValueRef value) {
        if (body.classRegistry().checkAssignable(property.getType(), signature.valueType())) {
            invoke(body.discardRef(), value);
            return;
        }
        var argument = body.newTempVariable("setter_arg", signature.valueType());
        body.declareUninitializedTempVar(argument);
        convert(value, argument, signature.valueType(), null);
        invoke(body.discardRef(), argument);
        body.destroyOwnedTemp(argument);
    }

    private void invoke(@NotNull TargetRef target, @Nullable ValueRef argument) {
        var returnType = signature.returnType();
        switch (dispatch) {
            case GdccAccessor.Direct(var function, var receiver) -> {
                var args = arguments(receiver, argument);
                if (returnType instanceof GdVoidType) {
                    body.callVoid(function, args);
                } else {
                    body.callAssign(target, function, returnType, args);
                }
            }
            case GdccAccessor.Virtual(var slot, var receiver) -> {
                var args = arguments(receiver, argument);
                if (returnType instanceof GdVoidType) {
                    body.callVoidVtableSlot(slot, receiver, args);
                } else {
                    body.callAssignVtableSlot(target, slot, receiver, returnType, args);
                }
            }
        }
    }

    private static @NotNull List<ValueRef> arguments(@Nullable ValueRef receiver, @Nullable ValueRef argument) {
        if (receiver == null) {
            return argument == null ? List.of() : List.of(argument);
        }
        return argument == null ? List.of(receiver) : List.of(receiver, argument);
    }

    /// @param readResult non-null for a getter: the source is then an owned temporary and
    ///                   the destination still contains its pre-call value on failure
    private void convert(@NotNull ValueRef source, @NotNull TargetRef target, @NotNull GdType type,
                         @Nullable LirVariable readResult) {
        var from = source.type();
        if (type instanceof GdVariantType) {
            InsnGenSupport.packVariantAssign(body, target, source);
        } else if (from instanceof GdVariantType) {
            unpack(source, target, type, readResult);
        } else if (from instanceof GdFloatType && type instanceof GdIntType) {
            // Delegate truncation, including non-finite and out-of-range values, to the engine.
            var boxed = body.newTempVariable("property_float", GdVariantType.VARIANT);
            body.declareUninitializedTempVar(boxed);
            InsnGenSupport.packVariantAssign(body, boxed, source);
            body.callAssign(target, body.helper().renderUnpackFunctionName(type), type, List.of(boxed));
            body.destroyTempVar(boxed);
        } else if (from instanceof GdIntType && type instanceof GdFloatType) {
            body.assignExpr(target, "(godot_float)" + source.generateCode(), type);
        } else if (from instanceof GdStringType && type instanceof GdStringNameType
                || from instanceof GdStringNameType && type instanceof GdStringType
                || from instanceof GdIntVectorType ints && type instanceof GdFloatVectorType floats
                && ints.getDimension() == floats.getDimension()) {
            var ctor = body.helper().builtinBuilder().renderConstructorFunctionNameByTypes(type, List.of(from));
            body.callAssign(target, ctor, type, List.of(source));
        } else if (readResult == null && from instanceof GdObjectType && type instanceof GdObjectType object
                && body.classRegistry().checkAssignable(object, from)) {
            var code = source.generateCode();
            var cast = "gdcc_object_cast_raw_and_id(" + body.renderNullQueryRawOperand(code) + ", "
                    + code + ".instance_id, " + CBodyBuilder.renderStaticStringNameLiteral(type.getTypeName()) + ")";
            checkedObject(source, target, object, cast, body.renderObjectIsNullExpr(code), null);
        } else {
            throw body.invalidInsn("Cannot convert " + from.getTypeName() + " to " + type.getTypeName()
                    + " for property " + property.getName());
        }
    }

    private void unpack(@NotNull ValueRef source, @NotNull TargetRef target, @NotNull GdType type,
                        @Nullable LirVariable readResult) {
        var helper = body.helper();
        var ptr = InsnGenSupport.renderArgumentCode(body, source, "property conversion");
        var tag = body.newTempVariable("payload_tag", GdIntType.INT, "godot_variant_get_type(" + ptr + ")");
        body.declareTempVar(tag);
        if (type instanceof GdObjectType object) {
            var cast = "gdcc_object_cast_variant(" + ptr + ", "
                    + CBodyBuilder.renderStaticStringNameLiteral(type.getTypeName()) + ")";
            var isNull = tag.name() + " == GDEXTENSION_VARIANT_TYPE_NIL || (" + tag.name()
                    + " == GDEXTENSION_VARIANT_TYPE_OBJECT && gdcc_object_is_null(godot_variant_get_object_instance_id("
                    + ptr + ")))";
            checkedObject(source, target, object, cast, isNull, readResult);
            return;
        }

        // Typed metadata must match exactly even though a statically typed source may be
        // covariant. An Array must never reach the ordinary unpacker's Array-to-Packed copy.
        var accepts = helper.renderCallWrapperVariantTypeGate(type, tag.name());
        if (type instanceof GdIntType) {
            accepts += " || " + tag.name() + " == GDEXTENSION_VARIANT_TYPE_FLOAT";
        } else if (helper.needsTypedArrayCallGuard(type)) {
            accepts += " && gdcc_is_instance_of_typed_array_variant(" + ptr + ", "
                    + helper.renderTypedArrayGuardBuiltinTypeLiteral(type) + ", "
                    + helper.renderTypedArrayGuardClassNameExpr(type) + ")";
        } else if (helper.needsTypedDictionaryCallGuard(type)) {
            accepts += " && gdcc_is_instance_of_typed_dictionary_variant(" + ptr + ", "
                    + helper.renderTypedDictionaryGuardBuiltinTypeLiteral(type, "key") + ", "
                    + helper.renderTypedDictionaryGuardClassNameExpr(type, "key") + ", "
                    + helper.renderTypedDictionaryGuardBuiltinTypeLiteral(type, "value") + ", "
                    + helper.renderTypedDictionaryGuardClassNameExpr(type, "value") + ")";
        }
        guard(accepts, source, type, readResult);
        body.moveOwnedCallIntoSlot(target, helper.renderCallWrapperUnpackExpr(type, ptr, tag.name()), type);
    }

    /// A null cast result alone does not distinguish a null input from a live incompatible instance.
    private void checkedObject(@NotNull ValueRef source, @NotNull TargetRef target, @NotNull GdObjectType type,
                               @NotNull String cast, @NotNull String isNull, @Nullable LirVariable readResult) {
        var raw = body.newTempVariable("accessor_raw", GdBoolType.BOOL).name();
        body.appendLine("GDExtensionObjectPtr " + raw + " = " + cast + ";");
        guard(raw + " != NULL || " + isNull, source, type, readResult);
        body.assignExpr(target, "(" + raw + " != NULL ? " + body.renderFatPtrFromRaw(raw, type)
                + " : " + body.helper().renderDefaultValueExprInC(type) + ")", type);
    }

    private void guard(@NotNull String accepts, @NotNull ValueRef source, @NotNull GdType type,
                       @Nullable LirVariable readResult) {
        body.appendLine("if (!(" + accepts + ")) {");
        var direction = readResult == null ? "setter" : "getter";
        var description = "Cannot convert value to " + type.getTypeName() + " in " + direction
                + " for property " + property.getName();
        body.appendLine("GDCC_PRINT_RUNTIME_ERROR(\"" + StringUtil.escapeStringLiteral(description)
                + "\", __func__, __FILE__, __LINE__);");
        if (readResult != null) {
            var result = (TempVar) source;
            body.destroyOwnedTemp(result);
            // Cleanup above belongs only to the failure branch.
            result.setInitialized(true);
        }
        if (readResult != null && signature.needsAdapter()
                && body.func().getName().equals(signature.registrationName())
                && (body.helper().needsTypedArrayCallGuard(type) || body.helper().needsTypedDictionaryCallGuard(type))) {
            // Only the one-instruction registration getter is guaranteed to have a pristine
            // typed result from __prepare__. Ordinary returnDefault creates an untyped container.
            body.returnValue(body.valueOfVar(readResult));
        } else {
            body.returnDefault();
        }
        body.appendLine("}");
    }
}
