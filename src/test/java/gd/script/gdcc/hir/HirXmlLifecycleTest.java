package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CopyValueInsn;
import gd.script.gdcc.insn.DropValueInsn;
import gd.script.gdcc.insn.DynCallMethodInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.ReturnInsn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirXmlGoldenAssertions.assertGolden;
import static gd.script.gdcc.hir.HirXmlInstructionReadCases.compareBodies;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.frozenBody;
import static gd.script.gdcc.insn.HirOwnership.BORROWED;
import static gd.script.gdcc.insn.HirOwnership.OWNED;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.insn.HirUse.Mode.CONSUME;
import static gd.script.gdcc.insn.HirUse.Mode.TAKE;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringType.STRING;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirXmlLifecycleTest {
    @Test
    void writesExplicitRolesAndMarkedUsesWithoutDuplicatingEntryRoles() throws Exception {
        var module = new HirModuleBuilder("Text");
        var function = new HirFunctionDecl("duplicate", true, false, false, false, List.of(),
                List.of(new HirParameter("source", STRING, OWNED, null)), STRING, OWNED, null);
        module.addClass(hirClass("Words", "Object", false, function));
        module.defineBody("Words", "duplicate", editor -> {
            var entry = editor.allocateBlock();
            var exit = editor.allocateBlock();
            var source = new HirDef(editor.allocateValue(), STRING, OWNED);
            var length = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            var post = new HirDef(editor.allocateValue(), STRING, OWNED);
            var view = new HirDef(editor.allocateValue(), STRING, BORROWED);
            var copy = new HirDef(editor.allocateValue(), STRING, OWNED);
            editor.addBlock(entry, List.of(source));
            editor.addBlock(exit, List.of(view));
            editor.setEntryBlock(entry);
            editor.appendInstruction(entry, new CallMethodInsn<>(length, post, "length",
                    new HirUse(source.id(), CONSUME), List.of()));
            editor.setTerminator(entry, new GotoInsn<>(new HirEdge(exit, List.of(new HirUse(post.id())))));
            editor.appendInstruction(exit, new CopyValueInsn(copy, new HirUse(view.id(), CONSUME)));
            editor.appendInstruction(exit, new DropValueInsn(new HirUse(post.id(), TAKE)));
            editor.setTerminator(exit, new ReturnInsn<>(new HirUse(copy.id(), TAKE)));
        });
        var built = module.finish();
        var xml = write(built);
        assertGolden("lifecycle.xml", xml,
                "<parameter name=\"source\" type=\"String\" ownership=\"owned\"",
                "<parameter id=\"v3\" type=\"String\" ownership=\"borrowed\"");
        compareBodies(body(built), body(HirXmlCodec.read(new ByteArrayInputStream(xml))), "duplicate");
    }

    @Test
    void refusesToOmitAnEntryRoleThatDiffersFromTheDeclaration() {
        var module = new HirModuleBuilder("Text");
        var function = new HirFunctionDecl("length", true, false, false, false, List.of(),
                List.of(new HirParameter("source", STRING, OWNED, null)), INT, TRIVIAL, null);
        module.addClass(hirClass("Words", "Object", false, function));
        module.defineBody("Words", "length", editor -> {
            var entry = editor.allocateBlock();
            var source = new HirDef(editor.allocateValue(), STRING, BORROWED);
            var length = new HirDef(editor.allocateValue(), INT, TRIVIAL);
            var post = new HirDef(editor.allocateValue(), STRING, BORROWED);
            editor.addBlock(entry, List.of(source));
            editor.setEntryBlock(entry);
            editor.appendInstruction(entry, new CallMethodInsn<>(length, post, "length",
                    new HirUse(source.id(), CONSUME), List.of()));
            editor.setTerminator(entry, new ReturnInsn<>(new HirUse(length.id())));
        });
        var published = module.finish();
        var output = new ByteArrayOutputStream();
        var error = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.write(published, output));
        assertTrue(error.getMessage().contains("entry ownership"), error::getMessage);
        assertEquals(0, output.size());
    }

    @Test
    void preservesCapturePrefixAndEachUseAcrossBothArmsAndTheReturn() throws Exception {
        var module = read(fixture("lifecycle.xml"));
        var function = module.classes().getFirst().functions().getFirst();
        assertEquals(OWNED, function.captures().getFirst().ownership());
        assertEquals(List.of(TRIVIAL, OWNED), function.parameters().stream().map(HirParameter::ownership).toList());
        assertEquals(OWNED, function.returnOwnership());
        var body = frozenBody(function);
        var arm = body.blocks().getFirst();
        var entry = body.blocks().get(1);
        assertSame(body.entryBlockId(), entry.id());
        assertEquals(List.of(OWNED, TRIVIAL, OWNED), body.signature().parameterOwnerships());
        assertEquals(body.signature().parameterOwnerships(), entry.parameters().stream().map(HirDef::ownership).toList());
        assertEquals(List.of(BORROWED, BORROWED, OWNED, OWNED), arm.parameters().stream().map(HirDef::ownership).toList());

        var first = assertInstanceOf(CopyValueInsn.class, entry.instructions().getFirst());
        var second = assertInstanceOf(CopyValueInsn.class, entry.instructions().get(1));
        var saved = assertInstanceOf(CopyValueInsn.class, entry.instructions().get(2));
        var closure = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().get(3));
        assertEquals(new HirUse(entry.parameters().getFirst().id()), first.value());
        assertEquals(List.of(new HirUse(saved.result().id(), TAKE)), closure.captures());
        var drop = assertInstanceOf(DropValueInsn.class, entry.instructions().get(4));
        assertEquals(new HirUse(closure.result().id(), TAKE), drop.value());
        var branch = assertInstanceOf(GoIfInsn.class, entry.terminator());
        assertEquals(new HirUse(entry.parameters().get(1).id(), CONSUME), branch.condition());
        var data = new HirUse(entry.parameters().getFirst().id());
        var label = new HirUse(entry.parameters().getLast().id());
        var left = new HirUse(first.result().id(), TAKE);
        var right = new HirUse(second.result().id(), TAKE);
        assertEquals(new HirEdge(arm.id(), List.of(data, label, left, right)), branch.yes());
        assertEquals(new HirEdge(arm.id(), List.of(data, label, right, left)), branch.no());

        var call = assertInstanceOf(DynCallMethodInsn.class, arm.instructions().getFirst());
        assertEquals(new HirUse(arm.parameters().getFirst().id(), CONSUME), call.receiver());
        assertNotNull(call.returnResult());
        assertEquals(TRIVIAL, call.returnResult().ownership());
        assertNotNull(call.post());
        assertEquals(BORROWED, call.post().ownership());
        var check = assertInstanceOf(AssertInsn.class, arm.instructions().get(1));
        assertEquals(new HirUse(arm.parameters().get(1).id(), CONSUME), check.message());
        var print = assertInstanceOf(CallGlobalInsn.class, arm.instructions().get(2));
        assertEquals(List.of(new HirUse(call.post().id()), new HirUse(call.post().id(), CONSUME)), print.args());
        var jump = assertInstanceOf(GotoInsn.class, arm.terminator());
        var exit = body.blocks().getLast();
        assertEquals(new HirEdge(exit.id(), List.of(new HirUse(arm.parameters().get(2).id(), TAKE))), jump.target());
        var returned = assertInstanceOf(ReturnInsn.class, exit.terminator());
        assertEquals(new HirUse(exit.parameters().getFirst().id(), TAKE), returned.returnValue());

        var canonical = write(module);
        var reread = HirXmlCodec.read(new ByteArrayInputStream(canonical));
        compareBodies(body, body(reread), "choose");
        assertArrayEquals(canonical, write(reread));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "capture name=\"payload\" type=\"Variant\" ownership=\"owned\"",
            "parameter name=\"flag\" type=\"bool\" ownership=\"trivial\"",
            "return_type type=\"Variant\" ownership=\"owned\"",
            "parameter id=\"view\" type=\"Variant\" ownership=\"borrowed\"",
            "variable id=\"post\" type=\"Variant\" ownership=\"borrowed\""
    })
    void requiresAnExplicitLowercaseRoleAtEachDefinitionSite(String field) throws IOException {
        var xml = fixture("lifecycle.xml");
        var prefix = field.substring(0, field.indexOf(" ownership="));
        reject(xml, field, prefix, "missing attribute 'ownership'");
        reject(xml, field, prefix + " ownership=\"Owned\"", "invalid ownership");
    }

    @Test
    void rejectsRolesOnInheritedInputsVoidReturnsSignalsAndProperties() throws IOException {
        rejectExtraRole("lifecycle.xml", "<parameter id=\"data\" type=\"Variant\"");
        rejectExtraRole("lifecycle.xml", "<parameter id=\"test\" type=\"bool\"");
        rejectExtraRole("numeric-ids.xml", "<parameter name=\"callback\"");
        rejectExtraRole("numeric-ids.xml", "<property name=\"seed\"");
        rejectExtraRole("lambda.xml", "<return_type type=\"void\"");
    }

    private static void rejectExtraRole(String resource, String prefix) throws IOException {
        reject(fixture(resource), prefix, prefix + " ownership=\"owned\"", "unexpected attribute 'ownership'");
    }

    @ParameterizedTest
    @MethodSource("wrongInstructionForms")
    void rejectsInvalidResultAndOperandForms(String original, String replacement, String reason) throws IOException {
        reject(fixture("lifecycle.xml"), original, replacement, "<instructions>", reason);
    }

    private static Stream<Arguments> wrongInstructionForms() {
        var copy = "$first = copy_value $data;";
        var drop = "drop_value take{$cb};";
        return Stream.of(
                Arguments.of(copy, "copy_value $data;", "'copy_value' requires a result"),
                Arguments.of(copy, "$first, $second = copy_value $data;", "accepts at most one result"),
                Arguments.of(drop, "$first = drop_value take{$cb};", "'drop_value' must not have a result"),
                Arguments.of(copy, "$first = copy_value take{$data};", "copy_value does not accept take"),
                Arguments.of(drop, "drop_value $cb;", "drop_value requires take"),
                Arguments.of(drop, "drop_value consume{$cb};", "drop_value requires take"),
                Arguments.of(copy, "$first = copy_value;", "line 2, column"),
                Arguments.of(drop, "drop_value;", "line 6, column"),
                Arguments.of(copy, "$first = copy_value $data $data;", "Expected ';'"),
                Arguments.of(drop, "drop_value take{$cb} $data;", "Expected ';'"),
                Arguments.of(copy, "take{$first} = copy_value $data;", "line 2, column"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"move{$cb}", "TAKE{$cb}", "take{}", "take{cb}", "take{consume{$cb}}",
            "take{$cb", "take{$cb}}", "take {$cb}", "take{ $cb}", "take{$cb }", "take{$cb,$data}"})
    void rejectsIllFormedUseMarkers(String marker) throws IOException {
        reject(fixture("lifecycle.xml"), "take{$cb}", marker, "<instructions>", "line 6, column");
    }

    @Test
    void reportsUnknownInnerIdsWithTheirEdgeAndPhysicalColumn() throws IOException {
        var xml = fixture("lifecycle.xml");
        var branch = xml.lines().filter(line -> line.contains("go_if")).findFirst().orElseThrow();
        var marker = branch.lastIndexOf("$first");
        var broken = branch.substring(0, marker) + "$missing" + branch.substring(marker + "$first".length());
        reject(xml, branch, broken, "line 7, column " + (marker + 1) + ":", "unknown value ID 'missing'",
                "false edge argument 4");
        reject(xml, "take{$first},take{$second}", "take{$first}, take{$second}", "line 7, column");
        reject(xml, "consume{$view}", "consume{$missing}", "line 2, column", "unknown value ID 'missing' in operand");
    }

    private static HirFunction body(HirModule module) {
        return frozenBody(module.classes().getFirst().functions().getFirst());
    }

    private static String fixture(String name) throws IOException {
        try (var input = HirXmlLifecycleTest.class.getResourceAsStream("/hir/reader/" + name)) {
            assertNotNull(input, name);
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static HirModule read(String xml) throws IOException {
        return HirXmlCodec.read(new ByteArrayInputStream(xml.getBytes(UTF_8)));
    }

    private static byte[] write(HirModule module) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        return output.toByteArray();
    }

    private static void reject(String xml, String original, String replacement, String... details) {
        var at = xml.indexOf(original);
        assertTrue(at >= 0, original);
        assertEquals(at, xml.lastIndexOf(original), original);
        var invalid = xml.substring(0, at) + replacement + xml.substring(at + original.length());
        var failure = assertThrows(InvalidHirModuleException.class, () -> read(invalid));
        for (var part : details) {
            assertTrue(failure.getMessage().contains(part), failure::getMessage);
        }
    }
}
