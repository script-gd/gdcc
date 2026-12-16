package gd.script.gdcc.hir;

import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVoidType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.property;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.receiver;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.frozenBody;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Checks that XML preserves receivers, defaults and helper names without resolving their targets.
public interface HirXmlModuleContractReadCases {
    @Test
    default void readsExplicitReceiversDefaultsAndHelpersFromHandwrittenModule() throws IOException {
        var module = readContractModule(contractXml());
        assertEquals(List.of("First", "SubLater", "Later"), module.classes().stream().map(HirClass::name).toList());
        assertEquals("Later", requireClass(module, "SubLater").superName());

        var owner = requireClass(module, "Later");
        var integer = GdIntType.INT;
        var instanceDefault = new HirParameter("n", integer, TRIVIAL, "_default_m$n");
        var method = requireFunction(owner, "m");
        assertFalse(method.isStatic());
        assertFalse(method.isVararg());
        assertEquals(List.of(receiver("Later"), instanceDefault), method.parameters());
        assertEquals(List.of(new GdObjectType("Later"), integer), frozenBody(method).signature().parameterTypes());

        var vararg = requireFunction(owner, "mVararg");
        assertTrue(vararg.isVararg());
        assertEquals(List.of(receiver("Later"), new HirParameter("fixed", integer, TRIVIAL, null), instanceDefault,
                new HirParameter("extra", integer, TRIVIAL, "_default_s_m$n")), vararg.parameters());
        assertEquals(List.of(new GdObjectType("Later"), integer, integer, integer),
                frozenBody(vararg).signature().parameterTypes());

        var staticMethod = requireFunction(owner, "staticM");
        assertTrue(staticMethod.isStatic());
        assertEquals(List.of(new HirParameter("receiver", integer, TRIVIAL, "_default_s_m$n")), staticMethod.parameters());
        assertEquals(List.of(integer), frozenBody(staticMethod).signature().parameterTypes());
        assertHiddenIntHelper(owner, "_default_m$n", false, List.of(receiver("Later")));
        assertHiddenIntHelper(owner, "_default_s_m$n", true, List.of());
        assertHiddenIntHelper(owner, "initGlobal", true, List.of());

        assertEquals(List.of(property("global", integer, true, "initGlobal", null, null),
                property("count", integer, false, null, "readCount", "writeCount")), owner.properties());
        var getter = requireFunction(owner, "readCount");
        var setter = requireFunction(owner, "writeCount");
        assertFalse(getter.isHidden());
        assertFalse(setter.isHidden());
        assertEquals(List.of(new GdObjectType("Later")), frozenBody(getter).signature().parameterTypes());
        assertEquals(integer, getter.returnType());
        assertEquals(List.of(new GdObjectType("Later"), integer), frozenBody(setter).signature().parameterTypes());
        assertEquals(GdVoidType.VOID, setter.returnType());

        var body = frozenBody(requireFunction(requireClass(module, "First"), "callM"));
        var instructions = body.blocks().getFirst().instructions();
        var construct = assertInstanceOf(ConstructObjectInsn.class, instructions.getFirst());
        var target = assertInstanceOf(HirDef.class, construct.result());
        assertEquals("SubLater", construct.className());
        assertEquals(new GdObjectType("SubLater"), target.type());
        var literal = assertInstanceOf(LiteralIntInsn.class, instructions.get(1));
        var value = assertInstanceOf(HirDef.class, literal.result());
        var guard = assertInstanceOf(AssertObjectLiveInsn.class, instructions.get(2));
        var instanceCall = assertInstanceOf(CallMethodInsn.class, instructions.get(3));
        assertEquals("m", instanceCall.methodName());
        assertSame(target.id(), assertInstanceOf(HirUse.class, guard.object()).id());
        assertSame(target.id(), assertInstanceOf(HirUse.class, instanceCall.object()).id());
        assertEquals(List.of(new HirUse(value.id())), instanceCall.args());
        assertNull(instanceCall.returnResult());
        var post = assertInstanceOf(HirDef.class, instanceCall.post());
        assertEquals(target.type(), post.type());
        assertNotSame(target.id(), post.id());
        assertEquals(List.of(post), instanceCall.results());
        var staticCall = assertInstanceOf(CallStaticMethodInsn.class, instructions.get(4));
        assertEquals("SubLater", staticCall.className());
        assertEquals("staticM", staticCall.methodName());
        assertEquals(List.of(new HirUse(value.id())), staticCall.args());
    }

    @Test
    default void readsAnOtherwiseValidInstanceCallWithoutAGuard() throws IOException {
        var xml = contractXml();
        var guard = "assert_object_live $target;";
        var start = xml.indexOf(guard);
        assertTrue(start >= 0, "Missing guard anchor");
        assertEquals(start, xml.lastIndexOf(guard), "Ambiguous guard anchor");
        var unguarded = readContractModule(xml.replace(guard, ""));
        var body = frozenBody(requireFunction(requireClass(unguarded, "First"), "callM"));
        assertEquals(List.of("construct_object", "literal_int", "call_method", "call_static_method"),
                body.blocks().getFirst().instructions().stream().map(insn -> insn.opcode().opcodeName()).toList());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("gd.script.gdcc.hir.HirXmlModuleContractReadCases#moduleContractMutations")
    default void preservesInvalidCallsAndHelperDeclarations(String description, String anchor, String replacement) throws IOException {
        var xml = contractXml();
        var start = xml.indexOf(anchor);
        assertTrue(start >= 0, "Missing " + description + " anchor");
        assertEquals(start, xml.lastIndexOf(anchor), "Ambiguous " + description + " anchor");
        var mutated = xml.substring(0, start) + replacement + xml.substring(start + anchor.length());
        var module = readContractModule(mutated);
        var bytes = new ByteArrayOutputStream();
        HirXmlCodec.write(module, bytes);
        var reread = HirXmlCodec.read(new ByteArrayInputStream(bytes.toByteArray()));
        var canonical = new ByteArrayOutputStream();
        HirXmlCodec.write(reread, canonical);
        assertArrayEquals(bytes.toByteArray(), canonical.toByteArray());
    }

    private static Stream<Arguments> moduleContractMutations() {
        var methodReceiver = """
                <function name="m">
                        <parameters>
                          <parameter name="receiver" type="Later" ownership="owned"/>""";
        var receiverParameter = "<parameter name=\"receiver\" type=\"Later\" ownership=\"owned\"/>";
        return Stream.of(
                Arguments.of("instance call cannot omit a defaulted argument",
                        "$afterCall = call_method \"m\" $target $one;", "$afterCall = call_method \"m\" $target;"),
                Arguments.of("instance call cannot pass the receiver again",
                        "$afterCall = call_method \"m\" $target $one;", "$afterCall = call_method \"m\" $target $target $one;"),
                Arguments.of("static call retains its first parameter",
                        "call_static_method \"SubLater\" \"staticM\" $one;", "call_static_method \"SubLater\" \"staticM\";"),
                Arguments.of("a variadic GDCC declaration has no direct call route",
                        "<function name=\"m\">", "<function name=\"m\" is_vararg=\"true\">"),
                Arguments.of("receiver must use the exact owner type", methodReceiver,
                        methodReceiver.replace("Later", "Object")),
                Arguments.of("a receiver cannot declare a default", methodReceiver,
                        methodReceiver.replace(receiverParameter, """
                                <parameter name="receiver" type="Later" ownership="owned" default_value_func="_default_m$n"/>""")),
                Arguments.of("default parameters must be contiguous",
                        "name=\"extra\" type=\"int\" ownership=\"trivial\" default_value_func=\"_default_s_m$n\"", "name=\"extra\" type=\"int\" ownership=\"trivial\""),
                Arguments.of("helper must belong to the declaring class",
                        "name=\"extra\" type=\"int\" ownership=\"trivial\" default_value_func=\"_default_s_m$n\"",
                        "name=\"extra\" type=\"int\" ownership=\"trivial\" default_value_func=\"callM\""),
                Arguments.of("static default cannot use the instance helper",
                        "name=\"receiver\" type=\"int\" ownership=\"trivial\" default_value_func=\"_default_s_m$n\"",
                        "name=\"receiver\" type=\"int\" ownership=\"trivial\" default_value_func=\"_default_m$n\""),
                Arguments.of("a default helper must be hidden",
                        "<function name=\"_default_m$n\" is_hidden=\"true\">", "<function name=\"_default_m$n\">"),
                Arguments.of("a helper cannot be variadic",
                        "<function name=\"_default_m$n\" is_hidden=\"true\">",
                        "<function name=\"_default_m$n\" is_hidden=\"true\" is_vararg=\"true\">"),
                Arguments.of("a helper cannot have its own default parameters",
                        "init_func=\"initGlobal\"", "init_func=\"staticM\""),
                Arguments.of("an initializer must use the same staticness",
                        "init_func=\"initGlobal\"", "init_func=\"_default_m$n\""),
                Arguments.of("initializer return type must match the property exactly",
                        "name=\"global\" type=\"int\"", "name=\"global\" type=\"float\""),
                Arguments.of("a static property cannot declare setget",
                        "init_func=\"initGlobal\"", "init_func=\"initGlobal\" setter_func=\"writeCount\""),
                Arguments.of("a getter must be bindable",
                        "<function name=\"readCount\">", "<function name=\"readCount\" is_hidden=\"true\">"),
                Arguments.of("the setter value type must match exactly",
                        "name=\"value\" type=\"int\"", "name=\"value\" type=\"float\""));
    }

    private static void assertHiddenIntHelper(HirClass owner, String name, boolean isStatic, List<HirParameter> params) {
        var helper = requireFunction(owner, name);
        assertTrue(helper.isHidden(), name);
        assertEquals(isStatic, helper.isStatic(), name);
        assertEquals(params, helper.parameters(), name);
        assertEquals(GdIntType.INT, frozenBody(helper).signature().returnType(), name);
    }

    private static String contractXml() throws IOException {
        try (var resource = HirXmlModuleContractReadCases.class.getResourceAsStream("/hir/reader/module-contracts.xml")) {
            assertNotNull(resource, "module-contracts.xml");
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static HirModule readContractModule(String xml) throws IOException {
        return HirXmlCodec.read(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }
}
