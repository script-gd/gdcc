package gd.script.gdcc.hir.codec;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.AwaitCoroutineInsn;
import gd.script.gdcc.insn.AwaitSignalInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CopyValueInsn;
import gd.script.gdcc.insn.DropValueInsn;
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirOpcode;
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
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.ObjectIsNullInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantIsNilInsn;

import static gd.script.gdcc.hir.codec.HirInsnFields.*;
import static gd.script.gdcc.hir.codec.HirInsnForms.ResultRule.*;
import static gd.script.gdcc.hir.codec.HirInsnForms.field;
import static gd.script.gdcc.hir.codec.HirInsnForms.fields;
import static gd.script.gdcc.hir.codec.HirInsnForms.fieldsWithResults;
import static java.util.Objects.requireNonNull;

/// Wire forms for literals, value operations, block terminators and diagnostics.
final class HirInsnCoreForms {
    private HirInsnCoreForms() {
    }

    static void register(HirInsnForms.Builder builder) {
        builder.add(GdInstruction.LITERAL_BOOL, REQUIRED, insn -> insn instanceof LiteralBoolInsn<Hir> i ? i : null,
                fields(field(BOOL, LiteralBoolInsn::value),
                        LiteralBoolInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_INT, REQUIRED, insn -> insn instanceof LiteralIntInsn<Hir> i ? i : null,
                fields(field(LONG, LiteralIntInsn::value),
                        LiteralIntInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_FLOAT, REQUIRED, insn -> insn instanceof LiteralFloatInsn<Hir> i ? i : null,
                fields(field(DOUBLE, LiteralFloatInsn::value),
                        LiteralFloatInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_STRING, REQUIRED, insn -> insn instanceof LiteralStringInsn<Hir> i ? i : null,
                fields(field(LITERAL_TEXT, LiteralStringInsn::value),
                        LiteralStringInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_STRING_NAME, REQUIRED,
                insn -> insn instanceof LiteralStringNameInsn<Hir> i ? i : null,
                fields(field(LITERAL_TEXT, LiteralStringNameInsn::value),
                        LiteralStringNameInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_NODE_PATH, REQUIRED,
                insn -> insn instanceof LiteralNodePathInsn<Hir> i ? i : null,
                fields(field(LITERAL_TEXT, LiteralNodePathInsn::value),
                        LiteralNodePathInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_NULL, REQUIRED, insn -> insn instanceof LiteralNullInsn<Hir> i ? i : null, fields(LiteralNullInsn<Hir>::new));
        builder.add(GdInstruction.LITERAL_NIL, REQUIRED, insn -> insn instanceof LiteralNilInsn<Hir> i ? i : null, fields(LiteralNilInsn<Hir>::new));

        builder.add(GdInstruction.UNARY_OP, REQUIRED, insn -> insn instanceof UnaryOpInsn<Hir> i ? i : null,
                fields(field(OPERATOR, UnaryOpInsn::op), field(USE, UnaryOpInsn::operand),
                        UnaryOpInsn<Hir>::new));
        builder.add(GdInstruction.BINARY_OP, REQUIRED, insn -> insn instanceof BinaryOpInsn<Hir> i ? i : null,
                fields(field(OPERATOR, BinaryOpInsn::op), field(USE, BinaryOpInsn::left), field(USE, BinaryOpInsn::right),
                        BinaryOpInsn<Hir>::new));
        builder.add(GdInstruction.GET_VARIANT_TYPE, REQUIRED, insn -> insn instanceof GetVariantTypeInsn<Hir> i ? i : null,
                fields(field(USE, GetVariantTypeInsn::variant),
                        GetVariantTypeInsn<Hir>::new));
        builder.add(GdInstruction.VARIANT_IS_NIL, REQUIRED, insn -> insn instanceof VariantIsNilInsn<Hir> i ? i : null,
                fields(field(USE, VariantIsNilInsn::variant),
                        VariantIsNilInsn<Hir>::new));
        builder.add(GdInstruction.OBJECT_IS_NULL, REQUIRED, insn -> insn instanceof ObjectIsNullInsn<Hir> i ? i : null,
                fields(field(USE, ObjectIsNullInsn::object),
                        ObjectIsNullInsn<Hir>::new));
        builder.add(GdInstruction.GET_CLASS_NAME, REQUIRED, insn -> insn instanceof GetClassNameInsn<Hir> i ? i : null,
                fields(field(USE, GetClassNameInsn::value),
                        GetClassNameInsn<Hir>::new));
        builder.add(GdInstruction.OBJECT_CAST, OPTIONAL, insn -> insn instanceof ObjectCastInsn<Hir> i ? i : null,
                fields(field(OBJECT_TARGET, ObjectCastInsn::className), field(USE, ObjectCastInsn::value),
                        ObjectCastInsn<Hir>::new));
        builder.add(GdInstruction.BUILTIN_CAST, REQUIRED, insn -> insn instanceof BuiltinCastInsn<Hir> i ? i : null,
                fields(field(TYPE_TARGET, BuiltinCastInsn::targetTypeName), field(USE, BuiltinCastInsn::value),
                        (result, target, value) -> new BuiltinCastInsn<>(requireNonNull(result), target, value)));
        builder.add(GdInstruction.IS_INSTANCE_OF, REQUIRED, insn -> insn instanceof IsInstanceOfInsn<Hir> i ? i : null,
                fields(field(TYPE_TARGET, IsInstanceOfInsn::typeName), field(USE, IsInstanceOfInsn::value),
                        IsInstanceOfInsn<Hir>::new));
        builder.add(GdInstruction.PACK_VARIANT, REQUIRED, insn -> insn instanceof PackVariantInsn<Hir> i ? i : null,
                fields(field(USE, PackVariantInsn::value),
                        PackVariantInsn<Hir>::new));
        builder.add(GdInstruction.UNPACK_VARIANT, REQUIRED, insn -> insn instanceof UnpackVariantInsn<Hir> i ? i : null,
                fields(field(USE, UnpackVariantInsn::variant),
                        UnpackVariantInsn<Hir>::new));

        builder.add(HirOpcode.COPY_VALUE, REQUIRED, insn -> insn instanceof CopyValueInsn i ? i : null,
                fields(field(USE, CopyValueInsn::value),
                        (result, value) -> new CopyValueInsn(requireNonNull(result), value)));
        builder.add(HirOpcode.DROP_VALUE, NONE, insn -> insn instanceof DropValueInsn i ? i : null,
                fields(field(USE, DropValueInsn::value), (_, value) -> new DropValueInsn(value)));

        builder.add(HirOpcode.AWAIT_SIGNAL, REQUIRED, insn -> insn instanceof AwaitSignalInsn i ? i : null,
                fields(field(USE, AwaitSignalInsn::signal),
                        (result, signal) -> new AwaitSignalInsn(requireNonNull(result), signal)));
        builder.add(HirOpcode.AWAIT_COROUTINE, PAIR, insn -> insn instanceof AwaitCoroutineInsn i ? i : null,
                fieldsWithResults(field(USE, AwaitCoroutineInsn::state),
                        (results, state) -> new AwaitCoroutineInsn(results.getFirst(), results.getLast(), state)));

        builder.add(GdInstruction.GOTO, NONE, insn -> insn instanceof GotoInsn<Hir> i ? i : null,
                fields(field(EDGE, GotoInsn::target),
                        (_, target) -> new GotoInsn<>(target)));
        builder.add(GdInstruction.GO_IF, NONE, insn -> insn instanceof GoIfInsn<Hir> i ? i : null,
                fields(field(USE, GoIfInsn::condition), field(TRUE_EDGE, GoIfInsn::yes), field(FALSE_EDGE, GoIfInsn::no),
                        (_, condition, yes, no) -> new GoIfInsn<>(condition, yes, no)));
        builder.add(GdInstruction.RETURN, NONE, insn -> insn instanceof ReturnInsn<Hir> i ? i : null,
                fields(field(OPTIONAL_USE, ReturnInsn::returnValue),
                        (_, value) -> new ReturnInsn<>(value)));
        builder.add(GdInstruction.NOP, NONE, insn -> insn instanceof NopInsn<Hir> i ? i : null, fields(_ -> new NopInsn<>()));
        builder.add(GdInstruction.LINE_NUMBER, NONE, insn -> insn instanceof LineNumberInsn<Hir> i ? i : null,
                fields(field(LINE_INT, LineNumberInsn::lineNumber),
                        (_, number) -> new LineNumberInsn<>(number)));
        builder.add(GdInstruction.ASSERT, NONE, insn -> insn instanceof AssertInsn<Hir> i ? i : null,
                fields(field(USE, AssertInsn::condition), field(OPTIONAL_USE, AssertInsn::message),
                        (_, condition, message) -> new AssertInsn<>(condition, message)));
        builder.add(GdInstruction.ASSERT_OBJECT_LIVE, NONE,
                insn -> insn instanceof AssertObjectLiveInsn<Hir> i ? i : null,
                fields(field(USE, AssertObjectLiveInsn::object),
                        (_, object) -> new AssertObjectLiveInsn<>(object)));
    }
}
