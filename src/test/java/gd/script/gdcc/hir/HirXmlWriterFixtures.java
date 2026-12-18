package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdIntVectorType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedNumericArrayType;
import gd.script.gdcc.type.GdPackedStringArrayType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdVoidType;

import java.util.List;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.function;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.parameter;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.receiver;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_8;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_32;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_64;

final class HirXmlWriterFixtures {
    private HirXmlWriterFixtures() {
    }

    static HirModule moduleAndCfg() {
        var laterType = new GdObjectType("Later");
        var firstPick = new HirFunctionDecl("pick", true, false, false, false,
                List.of(new HirAnnotation("method", "first")),
                List.of(parameter("flag", BOOL), parameter("a", INT),
                        parameter("other", FLOAT), parameter("later", laterType)), INT, TRIVIAL, null);
        var first = new HirClass("First", "Object", false, true, "res://a b\\demo.gd", "",
                List.of(new HirAnnotation("z", ""), new HirAnnotation("a<&𐐀", "a b\t\r\n<&\\\0" + (char) 0xd800)),
                List.of(), List.of(), List.of(firstPick));

        var laterPick = function("pick", true, false, false, false, INT,
                parameter("again", BOOL), new HirParameter("a", INT, TRIVIAL, "_default_s_pick$a"));
        var inspect = new HirFunctionDecl("inspect", false, true, true, false,
                List.of(new HirAnnotation("method", "declaration")), List.of(receiver("Later")), VOID, null, null);
        var defaultValue = function("_default_s_pick$a", true, false, false, true, INT);
        var init = function("initCount", false, false, false, true, INT, receiver("Later"));
        var getter = function("readCount", false, false, false, false, INT, receiver("Later"));
        var setter = function("writeCount", false, false, false, false, VOID,
                receiver("Later"), parameter("value", INT));
        var updated = new HirSignal("updated", List.of(new HirAnnotation("signal", "")),
                List.of(new HirSignalParameter("value", INT), new HirSignalParameter("label", STRING)));
        var cleared = new HirSignal("cleared", List.of(), List.of());
        var seed = new HirProperty("seed", INT, true, List.of(new HirAnnotation("property", "static")),
                defaultValue.name(), null, null);
        var count = new HirProperty("count", INT, false, List.of(), init.name(), getter.name(), setter.name());
        var later = new HirClass("Later", "Object", true, false, null, null,
                List.of(), List.of(updated, cleared), List.of(seed, count),
                List.of(laterPick, inspect, defaultValue, init, getter, setter));
        var empty = new HirClass("Empty", "First", false, false, null, null,
                List.of(), List.of(), List.of(), List.of());

        var builder = new HirModuleBuilder("Demo module");
        builder.addClass(first);
        builder.addClass(later);
        builder.addClass(empty);
        builder.defineBody(first.name(), firstPick.name(), editor -> writeSameTargetBody(editor, laterType));
        builder.defineBody(later.name(), laterPick.name(), HirXmlWriterFixtures::writeLoopBody);
        for (var helper : List.of(defaultValue, init, getter, setter)) {
            builder.defineBody(later.name(), helper.name(), editor -> writeHelperBody(editor, helper));
        }
        return builder.finish();
    }

    private static void writeSameTargetBody(HirModuleBuilder.BodyEditor editor, GdObjectType laterType) {
        var join = editor.allocateBlock("");
        var entry = editor.allocateBlock();
        var right = new HirDef(editor.allocateValue("item"), INT, TRIVIAL);
        var left = new HirDef(editor.allocateValue("item"), INT, TRIVIAL);
        var seed = new HirDef(editor.allocateValue("value <&"), INT, TRIVIAL);
        var later = new HirDef(editor.allocateValue("input"), laterType, OWNED);
        var other = new HirDef(editor.allocateValue("input"), FLOAT, TRIVIAL);
        var amount = new HirDef(editor.allocateValue(""), INT, TRIVIAL);
        var flag = new HirDef(editor.allocateValue(), BOOL, TRIVIAL);
        editor.addBlock(entry, List.of(flag, amount, other, later));
        editor.addBlock(join, List.of(left, right));
        editor.setEntryBlock(entry);
        editor.appendInstruction(entry, new LoadStaticInsn<>(seed, "Later", "seed"));
        editor.setTerminator(entry, new GoIfInsn<>(new HirUse(flag.id()),
                new HirEdge(join, List.of(new HirUse(amount.id()), new HirUse(seed.id()))),
                new HirEdge(join, List.of(new HirUse(seed.id()), new HirUse(amount.id())))));
        editor.setTerminator(join, new ReturnInsn<>(new HirUse(left.id())));
    }

    private static void writeLoopBody(HirModuleBuilder.BodyEditor editor) {
        var step = editor.allocateBlock();
        var exit = editor.allocateBlock();
        var entry = editor.allocateBlock();
        var head = editor.allocateBlock("loop head");
        var next = new HirDef(editor.allocateValue(""), INT, TRIVIAL);
        var one = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        var r = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        var a = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        var again = new HirDef(editor.allocateValue(), BOOL, TRIVIAL);
        var i = new HirDef(editor.allocateValue(), INT, TRIVIAL);
        editor.addBlock(head, List.of(i));
        editor.addBlock(entry, List.of(again, a));
        editor.addBlock(step, List.of());
        editor.addBlock(exit, List.of(r));
        editor.setEntryBlock(entry);
        editor.appendInstruction(entry, new LiteralIntInsn<>(one, 1));
        editor.setTerminator(entry, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(a.id())))));
        editor.setTerminator(head, new GoIfInsn<>(new HirUse(again.id()),
                new HirEdge(step, List.of()), new HirEdge(exit, List.of(new HirUse(i.id())))));
        editor.appendInstruction(step,
                new BinaryOpInsn<>(next, GodotOperator.ADD, new HirUse(i.id()), new HirUse(one.id())));
        editor.setTerminator(step, new GotoInsn<>(new HirEdge(head, List.of(new HirUse(next.id())))));
        editor.setTerminator(exit, new ReturnInsn<>(new HirUse(r.id())));
    }

    private static void writeHelperBody(HirModuleBuilder.BodyEditor editor, HirFunctionDecl helper) {
        var entry = editor.allocateBlock();
        var parameters = helper.parameters().stream()
                .map(parameter -> new HirDef(editor.allocateValue(), parameter.type(), parameter.ownership()))
                .toList();
        editor.addBlock(entry, parameters);
        editor.setEntryBlock(entry);
        if (helper.returnType() instanceof GdVoidType) {
            editor.setTerminator(entry, new ReturnInsn<>(null));
        } else {
            var value = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            editor.appendInstruction(entry, new LiteralIntInsn<>(value, 7));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(value.id())));
        }
    }

    static HirModule types() {
        var sharedArray = new GdArrayType(new GdObjectType("Typed"));
        var payload = new GdSignalType(List.of(sharedArray, sharedArray));
        var property = new HirProperty("payload", new GdDictionaryType(STRING, payload), false,
                List.of(new HirAnnotation("type", "shared")), null, null, null);
        var rawArray = new GdArrayType(VARIANT);
        var rawDictionary = new GdDictionaryType(VARIANT, VARIANT);
        var bytes = new GdPackedNumericArrayType(SIZE_8, new GdIntType());
        var known = new GdCallableType();
        known.arguments = List.of(STRING, INT, sharedArray);
        known.returnType = new GdSignalType(List.of(FLOAT, BOOL));
        var zeroNative = new GdCallableType();
        zeroNative.arguments = List.of();
        zeroNative.returnType = VOID;
        zeroNative.nativeCallable = true;
        var nested = new GdSignalType(List.of(known, new GdCallableType(), zeroNative, new GdSignalType(List.of())));
        var signature = function("inspect", false, true, false, false, known,
                receiver("Typed"), parameter("rootObject", new GdObjectType("Object")),
                parameter("unicode", new GdObjectType("ObjectAlias𐐀")),
                parameter("types", nested), parameter("array", rawArray),
                parameter("dictionary", rawDictionary), parameter("arrayHandles", new GdArrayType(rawArray)),
                parameter("dictionaryHandles", new GdDictionaryType(STRING, rawDictionary)),
                parameter("packedArrays", new GdArrayType(bytes)),
                parameter("typedKey", new GdDictionaryType(STRING_NAME, VARIANT)),
                parameter("typedValue", new GdDictionaryType(VARIANT, STRING_NAME)),
                parameter("vector2", new GdFloatVectorType(2)), parameter("vector3", new GdFloatVectorType(3)),
                parameter("vector4", new GdFloatVectorType(4)), parameter("vector2i", new GdIntVectorType(2)),
                parameter("vector3i", new GdIntVectorType(3)), parameter("vector4i", new GdIntVectorType(4)),
                parameter("bytes", bytes),
                parameter("ints32", new GdPackedNumericArrayType(SIZE_32, new GdIntType())),
                parameter("ints64", new GdPackedNumericArrayType(SIZE_64, new GdIntType())),
                parameter("floats32", new GdPackedNumericArrayType(SIZE_32, new GdFloatType())),
                parameter("floats64", new GdPackedNumericArrayType(SIZE_64, new GdFloatType())),
                parameter("strings", new GdPackedStringArrayType()),
                parameter("vectors2", new GdPackedVectorArrayType(new GdFloatVectorType(2))),
                parameter("vectors3", new GdPackedVectorArrayType(new GdFloatVectorType(3))),
                parameter("vectors4", new GdPackedVectorArrayType(new GdFloatVectorType(4))),
                parameter("colors", new GdPackedVectorArrayType(new GdColorType())));
        var builder = new HirModuleBuilder("Type graph");
        builder.addClass(new HirClass("Typed", "Object", true, false, null, null, List.of(),
                List.of(), List.of(property), List.of(signature)));
        builder.addClass(new HirClass("ObjectAlias𐐀", "Object", false, false, null, null, List.of(),
                List.of(), List.of(), List.of()));
        return builder.finish();
    }
}
