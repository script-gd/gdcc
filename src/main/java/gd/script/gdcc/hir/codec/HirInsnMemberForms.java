package gd.script.gdcc.hir.codec;

import gd.script.gdcc.enums.GdInstruction;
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
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;

import static gd.script.gdcc.hir.codec.HirInsnFields.BINDING_OWNER;
import static gd.script.gdcc.hir.codec.HirInsnFields.HINT_OR_DASH;
import static gd.script.gdcc.hir.codec.HirInsnFields.KIND;
import static gd.script.gdcc.hir.codec.HirInsnFields.OBJECT_TARGET;
import static gd.script.gdcc.hir.codec.HirInsnFields.ONE_USE_TAIL;
import static gd.script.gdcc.hir.codec.HirInsnFields.OPTIONAL_HINT;
import static gd.script.gdcc.hir.codec.HirInsnFields.STATIC_OWNER;
import static gd.script.gdcc.hir.codec.HirInsnFields.SYMBOL;
import static gd.script.gdcc.hir.codec.HirInsnFields.USE;
import static gd.script.gdcc.hir.codec.HirInsnFields.USE_TAIL;
import static gd.script.gdcc.hir.codec.HirInsnForms.ResultRule.NONE;
import static gd.script.gdcc.hir.codec.HirInsnForms.ResultRule.OPTIONAL;
import static gd.script.gdcc.hir.codec.HirInsnForms.ResultRule.REQUIRED;
import static gd.script.gdcc.hir.codec.HirInsnForms.field;
import static gd.script.gdcc.hir.codec.HirInsnForms.fields;

/// Wire fields for construction, calls, Variant indexing, and member access.
final class HirInsnMemberForms {
    private HirInsnMemberForms() {
    }

    static void register(HirInsnForms.Builder b) {
        b.add(GdInstruction.CONSTRUCT_BUILTIN, REQUIRED,
                instruction -> instruction instanceof ConstructBuiltinInsn<Hir> insn ? insn : null,
                fields(field(USE_TAIL, ConstructBuiltinInsn::args), ConstructBuiltinInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_ARRAY, REQUIRED,
                instruction -> instruction instanceof ConstructArrayInsn<Hir> insn ? insn : null,
                fields(field(OPTIONAL_HINT, ConstructArrayInsn::className), ConstructArrayInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_DICTIONARY, REQUIRED,
                instruction -> instruction instanceof ConstructDictionaryInsn<Hir> insn ? insn : null,
                fields(field(HINT_OR_DASH, ConstructDictionaryInsn::keyClassName),
                        field(HINT_OR_DASH, ConstructDictionaryInsn::valueClassName), ConstructDictionaryInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_CONTAINER_LITERAL, REQUIRED,
                instruction -> instruction instanceof ConstructContainerLiteralInsn<Hir> insn ? insn : null,
                fields(field(USE_TAIL, ConstructContainerLiteralInsn::elements), ConstructContainerLiteralInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_OBJECT, REQUIRED,
                instruction -> instruction instanceof ConstructObjectInsn<Hir> insn ? insn : null,
                fields(field(OBJECT_TARGET, ConstructObjectInsn::className), ConstructObjectInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_SIGNAL, REQUIRED,
                instruction -> instruction instanceof ConstructSignalInsn<Hir> insn ? insn : null,
                fields(field(USE, ConstructSignalInsn::receiver), field(SYMBOL, ConstructSignalInsn::signalName),
                        ConstructSignalInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_CALLABLE, REQUIRED,
                instruction -> instruction instanceof ConstructCallableInsn<Hir> insn ? insn : null,
                fields(field(USE, ConstructCallableInsn::receiver), field(SYMBOL, ConstructCallableInsn::methodName),
                        ConstructCallableInsn<Hir>::new));
        b.add(GdInstruction.CONSTRUCT_STANDALONE_CALLABLE, REQUIRED,
                instruction -> instruction instanceof ConstructStandaloneCallableInsn<Hir> insn ? insn : null,
                fields(field(KIND, ConstructStandaloneCallableInsn::kind),
                        field(BINDING_OWNER, ConstructStandaloneCallableInsn::ownerName),
                        field(SYMBOL, ConstructStandaloneCallableInsn::callableName),
                        HirInsnFields::checkStandaloneOwner,
                        HirInsnFields::constructStandaloneCallable));

        b.add(GdInstruction.CALL_GLOBAL, OPTIONAL,
                instruction -> instruction instanceof CallGlobalInsn<Hir> insn ? insn : null,
                fields(field(SYMBOL, CallGlobalInsn::functionName), field(USE_TAIL, CallGlobalInsn::args),
                        CallGlobalInsn<Hir>::new));
        b.add(GdInstruction.CALL_METHOD, OPTIONAL,
                instruction -> instruction instanceof CallMethodInsn<Hir> insn ? insn : null,
                fields(field(SYMBOL, CallMethodInsn::methodName), field(USE, CallMethodInsn::object),
                        field(USE_TAIL, CallMethodInsn::args), CallMethodInsn<Hir>::new));
        b.add(GdInstruction.CALL_STATIC_METHOD, OPTIONAL,
                instruction -> instruction instanceof CallStaticMethodInsn<Hir> insn ? insn : null,
                fields(field(STATIC_OWNER, CallStaticMethodInsn::className), field(SYMBOL, CallStaticMethodInsn::methodName),
                        field(USE_TAIL, CallStaticMethodInsn::args), CallStaticMethodInsn<Hir>::new));
        b.add(GdInstruction.CALL_INTRINSIC, REQUIRED,
                instruction -> instruction instanceof CallIntrinsicInsn<Hir> insn ? insn : null,
                fields(field(SYMBOL, CallIntrinsicInsn::intrinsicName), field(ONE_USE_TAIL, CallIntrinsicInsn::args),
                        CallIntrinsicInsn<Hir>::new));

        b.add(GdInstruction.VARIANT_GET, REQUIRED,
                instruction -> instruction instanceof VariantGetInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantGetInsn::variant), field(USE, VariantGetInsn::key), VariantGetInsn<Hir>::new));
        b.add(GdInstruction.VARIANT_GET_KEYED, REQUIRED,
                instruction -> instruction instanceof VariantGetKeyedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantGetKeyedInsn::keyedVariant), field(USE, VariantGetKeyedInsn::key),
                        VariantGetKeyedInsn<Hir>::new));
        b.add(GdInstruction.VARIANT_GET_NAMED, REQUIRED,
                instruction -> instruction instanceof VariantGetNamedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantGetNamedInsn::namedVariant), field(USE, VariantGetNamedInsn::name),
                        VariantGetNamedInsn<Hir>::new));
        b.add(GdInstruction.VARIANT_GET_INDEXED, REQUIRED,
                instruction -> instruction instanceof VariantGetIndexedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantGetIndexedInsn::variant), field(USE, VariantGetIndexedInsn::index),
                        VariantGetIndexedInsn<Hir>::new));
        b.add(GdInstruction.VARIANT_SET, NONE,
                instruction -> instruction instanceof VariantSetInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantSetInsn::variant), field(USE, VariantSetInsn::key),
                        field(USE, VariantSetInsn::value),
                        (_, variant, key, value) -> new VariantSetInsn<>(variant, key, value)));
        b.add(GdInstruction.VARIANT_SET_KEYED, NONE,
                instruction -> instruction instanceof VariantSetKeyedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantSetKeyedInsn::keyedVariant), field(USE, VariantSetKeyedInsn::key),
                        field(USE, VariantSetKeyedInsn::value),
                        (_, variant, key, value) -> new VariantSetKeyedInsn<>(variant, key, value)));
        b.add(GdInstruction.VARIANT_SET_NAMED, NONE,
                instruction -> instruction instanceof VariantSetNamedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantSetNamedInsn::namedVariant), field(USE, VariantSetNamedInsn::name),
                        field(USE, VariantSetNamedInsn::value),
                        (_, variant, name, value) -> new VariantSetNamedInsn<>(variant, name, value)));
        b.add(GdInstruction.VARIANT_SET_INDEXED, NONE,
                instruction -> instruction instanceof VariantSetIndexedInsn<Hir> insn ? insn : null,
                fields(field(USE, VariantSetIndexedInsn::variant), field(USE, VariantSetIndexedInsn::index),
                        field(USE, VariantSetIndexedInsn::value),
                        (_, variant, index, value) -> new VariantSetIndexedInsn<>(variant, index, value)));

        b.add(GdInstruction.LOAD_PROPERTY, REQUIRED,
                instruction -> instruction instanceof LoadPropertyInsn<Hir> insn ? insn : null,
                fields(field(SYMBOL, LoadPropertyInsn::propertyName), field(USE, LoadPropertyInsn::object),
                        LoadPropertyInsn<Hir>::new));
        b.add(GdInstruction.STORE_PROPERTY, NONE,
                instruction -> instruction instanceof StorePropertyInsn<Hir> insn ? insn : null,
                fields(field(SYMBOL, StorePropertyInsn::propertyName), field(USE, StorePropertyInsn::object),
                        field(USE, StorePropertyInsn::value),
                        (_, propertyName, object, value) -> new StorePropertyInsn<>(propertyName, object, value)));
        b.add(GdInstruction.LOAD_STATIC, REQUIRED,
                instruction -> instruction instanceof LoadStaticInsn<Hir> insn ? insn : null,
                fields(field(STATIC_OWNER, LoadStaticInsn::className), field(SYMBOL, LoadStaticInsn::staticName),
                        LoadStaticInsn<Hir>::new));
        b.add(GdInstruction.STORE_STATIC, NONE,
                instruction -> instruction instanceof StoreStaticInsn<Hir> insn ? insn : null,
                fields(field(STATIC_OWNER, StoreStaticInsn::className), field(SYMBOL, StoreStaticInsn::staticName),
                        field(USE, StoreStaticInsn::value),
                        (_, className, staticName, value) -> new StoreStaticInsn<>(className, staticName, value)));
    }
}
