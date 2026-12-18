package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdBoolType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedStringArrayType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;

import java.util.List;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class HirXmlReaderAssertions {
    private HirXmlReaderAssertions() {
    }

    static void assertSection34(HirModule module) {
        assertEquals("demo", module.name());
        assertEquals(List.of("First", "Later"), module.classes().stream().map(HirClass::name).toList());
        var first = requireClass(module, "First");
        var later = requireClass(module, "Later");
        assertEquals("res://demo.gd", first.sourceFile());
        assertNull(first.sourceClassName());
        assertEquals(List.of(new HirAnnotation("note", "a b\t\r\n<&\\\0")), first.annotations());
        assertFalse(first.isAbstract());
        assertNull(later.sourceFile());
        assertTrue(later.isAbstract());
        assertEquals(List.of("pick", "inspect"), later.functions().stream().map(HirFunctionDecl::name).toList());

        assertEquals(1, later.signals().size());
        var signal = later.signals().getFirst();
        assertEquals("updated", signal.name());
        assertEquals(List.of("value"), signal.parameters().stream().map(HirSignalParameter::name).toList());
        assertInstanceOf(GdIntType.class, signal.parameters().getFirst().type());
        assertEquals(1, later.properties().size());
        var property = later.properties().getFirst();
        assertEquals("seed", property.name());
        assertTrue(property.isStatic());
        assertInstanceOf(GdIntType.class, property.type());

        var firstPick = requireFunction(first, "pick");
        assertTrue(firstPick.isStatic());
        assertEquals(List.of("flag", "a", "other", "later"),
                firstPick.parameters().stream().map(HirParameter::name).toList());
        assertInstanceOf(GdBoolType.class, firstPick.parameters().getFirst().type());
        assertInstanceOf(GdIntType.class, firstPick.parameters().get(1).type());
        assertInstanceOf(GdFloatType.class, firstPick.parameters().get(2).type());
        assertEquals(new GdObjectType("Later"), firstPick.parameters().getLast().type());
        assertInstanceOf(GdIntType.class, firstPick.returnType());
        var firstBody = frozenBody(firstPick);
        assertFirstPick(firstBody);

        var laterPick = requireFunction(later, "pick");
        assertTrue(laterPick.isStatic());
        assertEquals(List.of("a", "again"), laterPick.parameters().stream().map(HirParameter::name).toList());
        var laterBody = frozenBody(laterPick);
        assertLaterPick(laterBody);
        assertNotSame(firstBody.entryBlockId(), laterBody.entryBlockId());
        assertNotSame(firstBody.blocks().getFirst().parameters().get(1).id(),
                laterBody.blocks().getFirst().parameters().getFirst().id());

        var inspect = requireFunction(later, "inspect");
        assertTrue(inspect.isAbstract());
        assertNull(inspect.body());
        assertEquals(List.of("receiver", "payload"), inspect.parameters().stream().map(HirParameter::name).toList());
        assertEquals(new GdObjectType("Later"), inspect.parameters().getFirst().type());
        var payload = assertInstanceOf(GdCallableType.class, inspect.parameters().getLast().type());
        assertEquals(List.of(), payload.arguments);
        assertTrue(payload.nativeCallable);
        var dictionary = assertInstanceOf(GdDictionaryType.class, payload.returnType);
        assertInstanceOf(GdStringType.class, dictionary.getKeyType());
        assertInstanceOf(GdIntType.class, dictionary.getValueType());
        assertInstanceOf(GdVoidType.class, inspect.returnType());
    }

    private static void assertFirstPick(HirFunction body) {
        var blocks = body.blocks();
        assertEquals(2, blocks.size());
        var entry = blocks.getFirst();
        var join = blocks.getLast();
        assertSame(entry.id(), body.entryBlockId());
        assertEquals(4, entry.parameters().size());
        assertEquals(new GdObjectType("Later"), entry.parameters().getLast().type());
        assertEquals(1, entry.instructions().size());
        var load = assertInstanceOf(LoadStaticInsn.class, entry.instructions().getFirst());
        assertEquals("Later", load.className());
        assertEquals("seed", load.staticName());
        var seed = assertInstanceOf(HirDef.class, load.result());
        assertInstanceOf(GdIntType.class, seed.type());
        assertNull(body.valueName(seed.id()));
        var a = entry.parameters().get(1).id();
        var branch = assertInstanceOf(GoIfInsn.class, entry.terminator());
        assertSame(entry.parameters().getFirst().id(), assertInstanceOf(HirUse.class, branch.condition()).id());
        assertEdge(branch.yes(), join, a, seed.id());
        assertEdge(branch.no(), join, seed.id(), a);
        assertEquals(2, join.parameters().size());
        assertTrue(join.instructions().isEmpty());
        assertReturns(join, join.parameters().getFirst().id());
    }

    private static void assertLaterPick(HirFunction body) {
        var blocks = body.blocks();
        assertEquals(4, blocks.size());
        var entry = blocks.getFirst();
        var head = blocks.get(1);
        var step = blocks.get(2);
        var exit = blocks.getLast();
        assertSame(entry.id(), body.entryBlockId());
        assertEquals(2, entry.parameters().size());
        assertEquals(1, entry.instructions().size());
        var one = assertInstanceOf(LiteralIntInsn.class, entry.instructions().getFirst());
        assertEquals(1L, one.value());
        assertEdge(assertInstanceOf(GotoInsn.class, entry.terminator()).target(),
                head, entry.parameters().getFirst().id());
        assertEquals(1, head.parameters().size());
        var i = head.parameters().getFirst().id();
        var branch = assertInstanceOf(GoIfInsn.class, head.terminator());
        assertSame(entry.parameters().getLast().id(), assertInstanceOf(HirUse.class, branch.condition()).id());
        assertEdge(branch.yes(), step);
        assertEdge(branch.no(), exit, i);
        assertTrue(step.parameters().isEmpty());
        assertEquals(1, step.instructions().size());
        var next = assertInstanceOf(BinaryOpInsn.class, step.instructions().getFirst());
        assertEquals(GodotOperator.ADD, next.op());
        assertSame(i, assertInstanceOf(HirUse.class, next.left()).id());
        assertSame(assertInstanceOf(HirDef.class, one.result()).id(), assertInstanceOf(HirUse.class, next.right()).id());
        assertEdge(assertInstanceOf(GotoInsn.class, step.terminator()).target(),
                head, assertInstanceOf(HirDef.class, next.result()).id());
        assertEquals(1, exit.parameters().size());
        assertReturns(exit, exit.parameters().getFirst().id());
    }

    static void assertNumericIds(HirModule module) {
        assertEquals("Numeric IDs", module.name());
        assertEquals(List.of("First", "SubLater", "Later"), module.classes().stream().map(HirClass::name).toList());
        var first = requireClass(module, "First");
        var sub = requireClass(module, "SubLater");
        var later = requireClass(module, "Later");
        assertEquals("", first.sourceClassName());
        assertNull(sub.sourceClassName());
        assertEquals(List.of(new HirAnnotation("note<&𐐀", "")), first.annotations());
        assertEquals("Later", sub.superName());
        assertFalse(requireFunction(sub, "inspect").isAbstract());
        assertTrue(requireFunction(later, "inspect").isAbstract());

        var probe = frozenBody(requireFunction(first, "probe"));
        assertEquals(2, probe.blocks().size());
        var target = probe.blocks().getFirst();
        var entry = probe.blocks().getLast();
        assertSame(entry.id(), probe.entryBlockId());
        assertEquals("", probe.blockName(target.id()));
        assertNull(probe.blockName(entry.id()));
        var input = entry.parameters().getFirst().id();
        assertEquals("value <&", probe.valueName(input));
        var load = assertInstanceOf(LoadStaticInsn.class, entry.instructions().getFirst());
        assertEquals("SubLater", load.className());
        assertEquals("seed", load.staticName());
        var result = assertInstanceOf(HirDef.class, load.result()).id();
        assertNotSame(input, result);
        assertEquals("", probe.valueName(result));
        assertNull(probe.valueName(target.parameters().getFirst().id()));
        assertEdge(assertInstanceOf(GotoInsn.class, entry.terminator()).target(), target, input, result);
        assertReturns(target, target.parameters().getFirst().id());

        var unknown = assertInstanceOf(GdCallableType.class, later.signals().getFirst().parameters().getFirst().type());
        assertNull(unknown.arguments);
        assertEquals(new GdObjectType("Object"), unknown.returnType);
        assertFalse(unknown.nativeCallable);
        var known = assertInstanceOf(GdCallableType.class, later.properties().getLast().type());
        assertFalse(known.nativeCallable);
        var arguments = known.arguments;
        assertNotNull(arguments);
        assertEquals(2, arguments.size());
        var signal = assertInstanceOf(GdSignalType.class, arguments.getFirst());
        assertEquals(2, signal.parameterTypes().size());
        var array = assertInstanceOf(GdArrayType.class, signal.parameterTypes().getFirst());
        assertInstanceOf(GdIntType.class, array.getValueType());
        assertEquals(new GdObjectType("Later"), signal.parameterTypes().getLast());
        assertInstanceOf(GdPackedStringArrayType.class, arguments.getLast());
        var dictionary = assertInstanceOf(GdDictionaryType.class, known.returnType);
        assertInstanceOf(GdStringType.class, dictionary.getKeyType());
        assertInstanceOf(GdVariantType.class, dictionary.getValueType());
    }

    static HirFunction frozenBody(HirFunctionDecl declaration) {
        var body = declaration.body();
        assertNotNull(body, declaration.name());
        assertTrue(body.isFrozen(), declaration.name());
        return body;
    }

    private static void assertEdge(Object operand, HirFunction.Block target, ValueId... args) {
        var edge = assertInstanceOf(HirEdge.class, operand);
        assertSame(target.id(), edge.targetBlockId());
        assertEquals(List.of(args), edge.args().stream().map(HirUse::id).toList());
    }

    private static void assertReturns(HirFunction.Block block, ValueId value) {
        var terminator = assertInstanceOf(ReturnInsn.class, block.terminator());
        assertSame(value, assertInstanceOf(HirUse.class, terminator.returnValue()).id());
    }
}
