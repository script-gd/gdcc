package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVoidType;
import gd.script.gdcc.type.GdccForRangeIterType;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.insn.HirOwnership.BORROWED;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirStructuralPublicationTest {
    @Test
    void entryArityIncludesCapturesButDoesNotProveTheirTypes() {
        var body = HirFunction.create("callback", new HirFunctionSignature(List.of(INT, INT),
                List.of(TRIVIAL, TRIVIAL), VOID, null, false, true, 1));
        var entry = body.allocateBlock();
        var parameter = new HirDef(body.allocateValue(), INT, TRIVIAL);
        body.addBlock(entry, List.of(parameter));
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        var failure = assertThrows(InvalidHirFunctionException.class, body::freeze);
        assertTrue(failure.getMessage().contains("entry block parameters"), failure::getMessage);
        body.setBlockParameters(entry, List.of(new HirDef(body.allocateValue(), STRING, OWNED), parameter));
        assertSame(body, body.freeze());
    }

    @Test
    void attachesABodyWithAnIndependentDescriptionOfTheSameCompilerType() {
        var body = HirFunction.create("iterate", new HirFunctionSignature(List.of(),
                List.of(), new GdccForRangeIterType(), TRIVIAL));
        var entry = body.allocateBlock();
        body.addBlock(entry, List.of());
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        var declaration = new HirFunctionDecl("iterate", true, false, false, false,
                List.of(), List.of(), GdccForRangeIterType.FOR_RANGE_ITER, TRIVIAL, body.freeze());
        var builder = new HirModuleBuilder("Internal types");
        builder.addClass(HirModuleDeclarationFixtures.hirClass("Example", "Object", false, declaration));
        assertSame(body, builder.finish().classes().getFirst().functions().getFirst().body());
    }

    @Test
    void objectTargetsNeedClassNameSyntaxButNotAResolvedClass() {
        var body = HirFunction.create("cast", new HirFunctionSignature(List.of(), List.of(), VOID, null));
        var entry = body.allocateBlock();
        var result = new HirDef(body.allocateValue(), INT, TRIVIAL);
        body.addBlock(entry, List.of());
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        body.appendInstruction(entry, new ConstructObjectInsn<>(result, "Bad-Name"));
        assertThrows(InvalidHirFunctionException.class, body::freeze);
        body.replaceInstruction(entry, 0, new ConstructObjectInsn<>(result, "UnknownClass"));
        body.appendInstruction(entry, new ObjectCastInsn<>(null, "Bad-Name", new HirUse(result.id())));
        assertThrows(InvalidHirFunctionException.class, body::freeze);
        body.replaceInstruction(entry, 1, new ObjectCastInsn<>(null, "AnotherUnknown", new HirUse(result.id())));
        assertSame(body, body.freeze());
    }

    @Test
    void standaloneCallableRequiresAnEmptyUtilityOwnerAndNonblankNames() {
        var body = HirFunction.create("bind", new HirFunctionSignature(List.of(), List.of(), VOID, null));
        var result = new HirDef(body.allocateValue(), new GdCallableType(), OWNED);
        var utility = StandaloneCallableKind.UTILITY;
        assertEquals("", new ConstructStandaloneCallableInsn<>(result, utility, "", "absf").ownerName());
        for (var blank : List.of(" ", "\t", "\u0085", "\u00A0", "\u2007", "\u202F")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ConstructStandaloneCallableInsn<>(result, utility, blank, "absf"));
            assertThrows(IllegalArgumentException.class,
                    () -> new ConstructStandaloneCallableInsn<>(result, utility, "", blank));
            assertThrows(IllegalArgumentException.class,
                    () -> new ConstructStandaloneCallableInsn<>(result, StandaloneCallableKind.STATIC_GDCC, blank, "f"));
        }
    }

    @Test
    void rejectsUnrepresentableInstructionSymbolsDuringFreeze() {
        var body = HirFunction.create("symbols", new HirFunctionSignature(List.of(INT), List.of(TRIVIAL), VOID, null));
        var entry = body.allocateBlock();
        var input = new HirDef(body.allocateValue(), INT, TRIVIAL);
        var result = new HirDef(body.allocateValue(), INT, TRIVIAL);
        body.addBlock(entry, List.of(input));
        body.setEntryBlock(entry);
        body.setTerminator(entry, new ReturnInsn<>(null));
        var use = new HirUse(input.id());
        body.appendInstruction(entry, new CallGlobalInsn<>(null, "valid", List.of()));
        for (var insn : List.<HirInstruction<Hir>>of(
                new CallGlobalInsn<>(null, "x y", List.of()),
                new ConstructArrayInsn<>(result, "bad\tname"),
                new ConstructDictionaryInsn<>(result, "bad\0key", null),
                new ConstructDictionaryInsn<>(result, null, "bad\u0085value"),
                new ConstructStandaloneCallableInsn<>(result, StandaloneCallableKind.STATIC_GDCC, "bad owner", "m"),
                new ConstructStandaloneCallableInsn<>(result, StandaloneCallableKind.UTILITY, "", "bad name"),
                new HirConstructLambdaInsn(result, "Owner", "bad\uD800name", List.of()),
                new BuiltinCastInsn<>(result, "bad\ntype", use))) {
            body.replaceInstruction(entry, 0, insn);
            var failure = assertThrows(InvalidHirFunctionException.class, body::freeze, insn.opcode().opcodeName());
            assertTrue(failure.getMessage().contains("Unrepresentable instruction symbol"), failure::getMessage);
        }
        body.replaceInstruction(entry, 0, new BuiltinCastInsn<>(result, "Dictionary[int, String]", use));
        body.appendInstruction(entry, new CallGlobalInsn<>(null, "name𐐀", List.of()));
        assertSame(body, body.freeze());
    }

    @Test
    void borrowedParameterAndBareReceiverRoundTripWithoutImplicitLastUse() throws IOException {
        var xml = """
                <hir version="1" name="Example">
                  <class_def name="Example" super="UnknownBase">
                    <functions>
                      <function name="run" is_static="true">
                        <parameters><parameter name="x" type="String" ownership="borrowed"/></parameters>
                        <return_type type="void"/>
                        <variables><variable id="post" type="String" ownership="borrowed"/></variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            <parameters><parameter id="x" type="String"/></parameters>
                            <instructions>
                              $post = call_method "length" $x;
                              call_global "print" $x;
                              return;
                            </instructions>
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </hir>
                """;
        var module = HirXmlCodec.read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        var out = new ByteArrayOutputStream();
        HirXmlCodec.write(module, out);
        var owner = HirXmlCodec.read(new ByteArrayInputStream(out.toByteArray())).classes().getFirst();
        assertEquals("UnknownBase", owner.superName());
        var function = owner.functions().getFirst();
        assertEquals(BORROWED, function.parameters().getFirst().ownership());
        var entry = Objects.requireNonNull(function.body()).blocks().getFirst();
        var input = entry.parameters().getFirst();
        assertEquals(BORROWED, input.ownership());
        var call = assertInstanceOf(CallMethodInsn.class, entry.instructions().getFirst());
        assertEquals(new HirUse(input.id()), call.object());
        var print = assertInstanceOf(CallGlobalInsn.class, entry.instructions().getLast());
        assertEquals(List.of(new HirUse(input.id())), print.args());
    }

    @Test
    void preservesInvalidTypesUnresolvedTargetsAndActualArgumentsAcrossPublicationAndXml() throws IOException {
        var nestedVoid = new GdArrayType(new GdArrayType(VOID));
        var declaration = new HirFunctionDecl("run", true, false, false, false, List.of(),
                List.of(new HirParameter("input", INT, TRIVIAL, "missing_default")), VOID, null, null);
        var module = new HirModuleBuilder("Invalid source");
        module.addClass(new HirClass("Broken", "int", false, false, null, null, List.of(), List.of(),
                List.of(new HirProperty("payload", nestedVoid, true, List.of(), null, "missing_get", null)),
                List.of(declaration)));
        module.defineBody("Broken", "run", editor -> {
            var entry = editor.allocateBlock();
            var input = new HirDef(editor.allocateValue(), new GdObjectType("UnknownInput"), TRIVIAL);
            var literal = new HirDef(editor.allocateValue(), STRING, OWNED);
            var use = new HirUse(literal.id());
            editor.addBlock(entry, List.of(input));
            editor.setEntryBlock(entry);
            editor.appendInstruction(entry, new LiteralIntInsn<>(literal, 17));
            editor.appendInstruction(entry, new CallStaticMethodInsn<>(null, "Broken", "run", List.of(use, use)));
            editor.appendInstruction(entry, new CallGlobalInsn<>(null, "missing_function", List.of()));
            editor.appendInstruction(entry, new CallIntrinsicInsn<>(null, "missing_intrinsic", List.of(use, use)));
            editor.setTerminator(entry, new ReturnInsn<>(use));
        });

        var published = module.finish();
        assertInvalidSourcePreserved(published);
        var bytes = new ByteArrayOutputStream();
        HirXmlCodec.write(published, bytes);
        assertInvalidSourcePreserved(HirXmlCodec.read(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private static void assertInvalidSourcePreserved(HirModule module) {
        var owner = module.classes().getFirst();
        assertEquals("int", owner.superName());
        var property = owner.properties().getFirst();
        assertEquals("missing_get", property.getterFunc());
        var inner = assertInstanceOf(GdArrayType.class, assertInstanceOf(GdArrayType.class, property.type()).getValueType());
        assertInstanceOf(GdVoidType.class, inner.getValueType());
        var declared = owner.functions().getFirst();
        assertEquals("missing_default", declared.parameters().getFirst().defaultValueFunc());
        var body = Objects.requireNonNull(declared.body());
        assertTrue(body.isFrozen());
        assertEquals(INT, body.signature().parameterTypes().getFirst());
        var entry = body.blocks().getFirst();
        assertEquals(new GdObjectType("UnknownInput"), entry.parameters().getFirst().type());
        var instructions = entry.instructions();
        var literal = assertInstanceOf(LiteralIntInsn.class, instructions.getFirst());
        assertEquals(17, literal.value());
        var result = assertInstanceOf(HirDef.class, literal.result());
        assertEquals(STRING, result.type());
        var use = new HirUse(result.id());
        var call = assertInstanceOf(CallStaticMethodInsn.class, instructions.get(1));
        assertEquals("Broken", call.className());
        assertEquals("run", call.methodName());
        assertEquals(List.of(use, use), call.args());
        var missing = assertInstanceOf(CallGlobalInsn.class, instructions.get(2));
        assertEquals("missing_function", missing.functionName());
        assertTrue(missing.args().isEmpty());
        var intrinsic = assertInstanceOf(CallIntrinsicInsn.class, instructions.getLast());
        assertEquals("missing_intrinsic", intrinsic.intrinsicName());
        assertEquals(List.of(use, use), intrinsic.args());
        assertNull(intrinsic.result());
        assertEquals(VOID, declared.returnType());
        assertEquals(use, assertInstanceOf(ReturnInsn.class, entry.terminator()).returnValue());
    }
}
