package gd.script.gdcc.backend.c.gen.insn;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.gdextension.ExtensionGdClass;
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.insn.LirSlot.defId;
import static gd.script.gdcc.insn.LirSlot.useId;

public final class LoadPropertyInsnGen implements CInsnGen<LoadPropertyInsn<Lir>> {
    private record PropertyReadResolution(@NotNull GdType propertyType,
                                          @Nullable BackendPropertyAccessResolver.ObjectPropertyLookup objectLookup) {
        private PropertyReadResolution {
            Objects.requireNonNull(propertyType);
        }
    }

    @Override
    public @NotNull EnumSet<GdInstruction> getInsnOpcodes() {
        return EnumSet.of(GdInstruction.LOAD_PROPERTY);
    }

    @Override
    public void generateCCode(@NotNull CBodyBuilder bodyBuilder) {
        var insn = bodyBuilder.getCurrentInsn(this);
        var func = bodyBuilder.func();

        if (defId(insn.result()) == null) {
            throw bodyBuilder.invalidInsn("Load property instruction missing result variable ID");
        }

        var objectVar = func.getVariableById(useId(insn.object()));
        if (objectVar == null) {
            throw bodyBuilder.invalidInsn("Object variable ID " + useId(insn.object()) + " does not exist");
        }
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, objectVar, "property load receiver");
        var resultVar = func.getVariableById(defId(insn.result()));
        if (resultVar == null) {
            throw bodyBuilder.invalidInsn("Result variable ID " + defId(insn.result()) + " does not exist");
        }
        if (resultVar.ref()) {
            throw bodyBuilder.invalidInsn("Result variable ID " + defId(insn.result()) + " cannot be a reference that cannot be written into");
        }
        InsnGenSupport.rejectCompilerOnlyVariable(bodyBuilder, resultVar, "property load result target");
        if (objectVar.type() instanceof GdVoidType || objectVar.type() instanceof GdNilType) {
            throw bodyBuilder.invalidInsn("Object variable ID " + useId(insn.object()) + " is not a valid property target type, but " + objectVar.type().getTypeName());
        }

        var readResolution = resolvePropertyRead(bodyBuilder, objectVar.type(), resultVar.type(), insn);
        var propertyType = readResolution.propertyType();
        var target = bodyBuilder.targetOfVar(resultVar);

        if (objectVar.type() instanceof GdObjectType) {
            var lookup = readResolution.objectLookup();
            if (lookup != null) {
                switch (lookup.ownerDispatchMode()) {
                    case GDCC -> {
                        if (insn.mode() == PropertyAccessMode.RAW) {
                            var expr = BackendPropertyAccessResolver.renderGdccFieldExpr(
                                    bodyBuilder, objectVar, lookup, "LOAD_PROPERTY");
                            // Copy from the existing field address: destroying a shallow temporary
                            // would invalidate the field's engine-side storage.
                            bodyBuilder.assignVar(target, bodyBuilder.valueOfAddressableExpr(expr, propertyType));
                            break;
                        }
                        var getterName = lookup.property().getGetterFunc();
                        if (getterName == null || getterName.isEmpty()) {
                            throw bodyBuilder.invalidInsn("Property '" + insn.propertyName() + "' in class " +
                                    lookup.ownerClass().getName() + " has no getter");
                        }
                        var getter = bodyBuilder.helper().propertyGetter(lookup.ownerClass(), lookup.property());
                        var dispatch = BackendPropertyAccessResolver.resolveGdccAccessor(
                                bodyBuilder, objectVar, lookup, getter.name(), "LOAD_PROPERTY");
                        new PropertyAccessorCall(bodyBuilder, lookup.property(), getter, dispatch).read(resultVar);
                    }
                    case ENGINE -> {
                        var receiverValue = BackendPropertyAccessResolver.renderOwnerReceiverValue(
                                bodyBuilder, objectVar, lookup, "LOAD_PROPERTY");
                        var accessor = BackendPropertyAccessResolver.resolveEnginePropertyReadAccessor(
                                bodyBuilder,
                                lookup,
                                "LOAD_PROPERTY"
                        );
                        var args = new ArrayList<CBodyBuilder.ValueRef>(accessor.index() == null ? 1 : 2);
                        args.add(receiverValue);
                        if (accessor.index() != null) {
                            args.add(bodyBuilder.valueOfExpr(Integer.toString(accessor.index()), GdIntType.INT));
                        }
                        bodyBuilder.callAssign(target, accessor.cFunctionName(), accessor.returnType(), args);
                        bodyBuilder.recordUsedEngineMethodCall(accessor.toResolvedMethodCall());
                    }
                }
            } else {
                // Pass objectVar directly; renderArgument will auto-convert GDCC ptrs
                // to Godot raw ptrs via gdcc_object_to_godot_object_ptr(value, Type_object_ptr) since godot_Object_get requires Godot ptrs.
                var objectValue = bodyBuilder.valueOfVar(objectVar);
                var propertyName = bodyBuilder.valueOfStringNamePtrLiteral(insn.propertyName());
                var tempVar = bodyBuilder.newTempVariable("variant", GdVariantType.VARIANT);
                bodyBuilder.declareTempVar(tempVar);
                bodyBuilder.callAssign(tempVar, "godot_Object_get", GdVariantType.VARIANT, List.of(objectValue, propertyName));
                var resultType = resultVar.type();
                InsnGenSupport.unpackVariantAssign(
                        bodyBuilder,
                        target,
                        resultType,
                        tempVar,
                        "property load result target",
                        tempVar
                );
                bodyBuilder.destroyTempVar(tempVar);
            }
        } else {
            var getterName = "godot_" + objectVar.type().getTypeName() + "_get_" + insn.propertyName();
            var objectValue = bodyBuilder.valueOfVar(objectVar);
            bodyBuilder.callAssign(target, getterName, propertyType, List.of(objectValue));
        }
    }

    private @NotNull PropertyReadResolution resolvePropertyRead(@NotNull CBodyBuilder bodyBuilder,
                                                                @NotNull GdType objectType,
                                                                @NotNull GdType resultType,
                                                                @NotNull LoadPropertyInsn<Lir> insn) {
        var registry = bodyBuilder.classRegistry();
        var propertyName = insn.propertyName();
        var lookup = BackendPropertyAccessResolver.resolveInstanceOwner(
                bodyBuilder, objectType, propertyName, insn.mode(), "LOAD_PROPERTY");
        if (objectType instanceof GdObjectType) {
            if (lookup == null) {
                // Unknown object types are read through godot_Object_get and unpacked into the expected result type.
                return new PropertyReadResolution(resultType, null);
            }
            if (lookup.property() instanceof ExtensionGdClass.PropertyInfo engineProperty &&
                    !engineProperty.isReadable()) {
                throw bodyBuilder.invalidInsn("Property '" + propertyName + "' in class " +
                        lookup.ownerClass().getName() + " is not readable");
            }
            var propertyType = lookup.property().getType();
            if (!registry.checkAssignable(propertyType, resultType)) {
                throw bodyBuilder.invalidInsn("Result type " + resultType.getTypeName() +
                        " is not assignable from property '" + propertyName + "' of type " + propertyType.getTypeName());
            }
            return new PropertyReadResolution(propertyType, lookup);
        }

        var builtin = BackendPropertyAccessResolver.resolveBuiltinProperty(bodyBuilder, objectType, propertyName);
        var builtinClass = builtin.builtinClass();
        if (!builtin.property().isReadable()) {
            throw bodyBuilder.invalidInsn("Property '" + propertyName + "' in builtin class " + builtinClass.getName() + " is not readable");
        }
        var propertyType = builtin.property().getType();
        if (!registry.checkAssignable(propertyType, resultType)) {
            throw bodyBuilder.invalidInsn("Result type " + resultType.getTypeName() +
                    " is not assignable from property '" + propertyName + "' of type " + propertyType.getTypeName());
        }
        return new PropertyReadResolution(propertyType, null);
    }

}
