package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import javax.xml.stream.XMLStreamException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.externalFacts;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirXmlInstructionReadCases.compareBodies;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.assertNumericIds;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.assertSection34;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.frozenBody;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirXmlReaderTest implements HirXmlInstructionReadCases, HirXmlModuleContractReadCases {
    private static final String XML_HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    private static final String EMPTY_MODULE = "<hir version=\"1\" name=\"Empty\"/>";

    @Test
    void readsSection34AndPreservesItsSemanticsAcrossReadWriteRead() throws IOException {
        var facts = externalFacts();
        var original = readModule(readerFixture("section-3-4.xml"), facts);
        assertSection34(original);

        var canonical = writeModule(original, facts);
        var reread = readModule(canonical, facts);
        assertSection34(reread);
        var originalPick = frozenBody(requireFunction(requireClass(original, "First"), "pick"));
        var rereadPick = frozenBody(requireFunction(requireClass(reread, "First"), "pick"));
        assertNotSame(originalPick.entryBlockId(), rereadPick.entryBlockId());
        assertNotSame(originalPick.blocks().getFirst().parameters().getFirst().id(),
                rereadPick.blocks().getFirst().parameters().getFirst().id());
    }

    @Test
    void normalizesNumericIdsByDefinitionOrderWithoutChangingTheEntryOrBinding() throws IOException {
        var facts = externalFacts();
        var module = readModule(readerFixture("numeric-ids.xml"), facts);
        assertNumericIds(module);
        var canonical = new String(writeModule(module, facts), UTF_8);
        assertTrue(canonical.contains("<basic_blocks entry=\"b1\">"), canonical);
        assertTrue(canonical.contains("return $v0;"), canonical);
        assertTrue(canonical.contains("$v3 = load_static \"SubLater\" \"seed\";"), canonical);
        assertTrue(canonical.contains("goto b0($v2,$v3);"), canonical);
    }

    @Test
    void preservesProgrammaticModulesAcrossCanonicalWriteReadWrite() throws IOException, ReflectiveOperationException {
        var facts = externalFacts();
        var original = HirXmlWriterFixtures.moduleAndCfg(facts);
        var canonical = writeModule(original, facts);
        var reread = readModule(canonical, facts);
        var first = requireClass(reread, "First");
        var later = requireClass(reread, "Later");
        assertEquals("", first.sourceClassName());
        assertTrue(first.isTool());
        var count = later.properties().getLast();
        assertEquals("count", count.name());
        assertEquals("initCount", count.initFunc());
        assertEquals("readCount", count.getterFunc());
        assertEquals("writeCount", count.setterFunc());
        assertEquals("_default_s_pick$a", requireFunction(later, "pick").parameters().getLast().defaultValueFunc());
        var originalFirstPick = frozenBody(requireFunction(requireClass(original, "First"), "pick"));
        var rereadFirstPick = frozenBody(requireFunction(first, "pick"));
        assertNotSame(originalFirstPick, rereadFirstPick);
        compareBodies(originalFirstPick, rereadFirstPick, "First.pick");
        compareBodies(frozenBody(requireFunction(requireClass(original, "Later"), "pick")),
                frozenBody(requireFunction(later, "pick")), "Later.pick");
        assertArrayEquals(canonical, writeModule(reread, facts));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAnEmptyModuleOrAMemberlessClass(boolean withClass) throws IOException {
        var xml = withClass
                ? "<hir version=\"1\" name=\"Empty\"><class_def name=\"NoMembers\" super=\"Object\"/></hir>"
                : EMPTY_MODULE;
        var module = readModule(xml.getBytes(UTF_8), externalFacts());
        assertEquals("Empty", module.name());
        assertEquals(withClass ? 1 : 0, module.classes().size());
        if (withClass) {
            var owner = requireClass(module, "NoMembers");
            assertEquals("Object", owner.superName());
            assertTrue(owner.annotations().isEmpty());
            assertTrue(owner.signals().isEmpty());
            assertTrue(owner.properties().isEmpty());
            assertTrue(owner.functions().isEmpty());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentShellRejections")
    void rejectsInvalidDocumentShell(String scenario, String original, String replacement, List<String> fragments) {
        var xml = replaceOnce((XML_HEADER + EMPTY_MODULE).getBytes(UTF_8), original, replacement);
        var error = rejectDocument(xml, HirInstructionFacts.empty());
        assertDiagnostic(error, List.of("XML line 2, column "));
        assertDiagnostic(error, fragments);
    }

    private static Stream<Arguments> documentShellRejections() {
        return Stream.of(
                Arguments.of("wrong root", "<hir ", "<module ",
                        List.of("<module>", "expected <hir> document root")),
                Arguments.of("unsupported version", "version=\"1\" name=", "version=\"2\" name=",
                        List.of("<hir>", "unsupported HIR version '2'")),
                Arguments.of("unknown extension attribute", " name=", " extension=\"on\" name=",
                        List.of("<hir>", "unexpected attribute 'extension'")));
    }

    @Test
    void distinguishesAnEmptyDefaultNamespaceFromAnExtraBinding() throws IOException {
        var facts = HirInstructionFacts.empty();
        var original = (XML_HEADER + EMPTY_MODULE).getBytes(UTF_8);
        var plain = readModule(original, facts);
        var unbound = readModule(replaceOnce(original, "<hir ", "<hir xmlns=\"\" "), facts);
        assertEquals(plain.name(), unbound.name());
        assertEquals(plain.classes(), unbound.classes());

        var bound = replaceOnce(original, "<hir ", "<hir xmlns:extra=\"urn:gdcc:n7:extra\" ");
        assertDiagnostic(rejectDocument(bound, facts), List.of("HIR XML line 2, column ", "XML namespaces are not supported"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<!DOCTYPE hir>", "<!DOCTYPE hir\n SYSTEM 'urn:gdcc:n7:never-resolve'>"})
    void rejectsDoctypeBeforeResolvingExternalIdentifiers(String doctype) throws IOException {
        var facts = HirInstructionFacts.empty();
        assertEquals("Empty", readModule((XML_HEADER + EMPTY_MODULE).getBytes(UTF_8), facts).name());

        var error = rejectDocument((XML_HEADER + doctype + "\n" + EMPTY_MODULE).getBytes(UTF_8), facts);
        // The parser denies the DTD on line 2, before the external identifier on line 3.
        assertDiagnostic(error, List.of("HIR XML line 2, column ", "JAXP00010008"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("section34Rejections")
    void rejectsOneInvalidFieldInSection34(String scenario, String original, String replacement,
                                            List<String> fragments) throws IOException {
        var xml = replaceOnce(readerFixture("section-3-4.xml"), original, replacement);
        var error = rejectDocument(xml, externalFacts());
        assertDiagnostic(error, fragments);
    }

    @Test
    void rejectsADuplicateValueDefinitionInTheSameFunction() throws IOException {
        var xml = replaceOnce(readerFixture("section-3-4.xml"), "<parameter id=\"y\" type=\"int\"/>",
                "<parameter id=\"x\" type=\"int\"/>");
        assertDiagnostic(rejectDocument(xml, externalFacts()),
                List.of("First", "pick", "line 29, column ", "<parameter>", "duplicate value ID 'x'"));
    }

    @Test
    void rejectsMalformedBodyShapeBeforeConsultingCallerFacts() throws IOException {
        var wrongSuper = mutateNumericIds("super=\"Later\"", "super=\"Vector2\"");
        var xml = replaceOnce(wrongSuper, "<basic_block id=\"1\">", "<basic_block id=\"1\" extension=\"on\">");
        var facts = (HirInstructionFacts) Proxy.newProxyInstance(HirInstructionFacts.class.getClassLoader(),
                new Class<?>[]{HirInstructionFacts.class}, (_, method, _) -> {
                    throw new AssertionError("Unexpected caller facts query: " + method.getName());
                });
        assertDiagnostic(rejectDocument(xml, facts),
                List.of("XML line 15, column ", "<basic_block>", "unexpected attribute 'extension'"));
    }

    @Test
    void preservesTheCauseOfAnInvalidBodyDisplayName() throws IOException {
        var xml = mutateNumericIds("<variable id=\"00\" type=\"int\" name=\"\"/>",
                "<variable id=\"00\" type=\"int\" name=\"bad\\q\"/>");
        var error = rejectDocument(xml, externalFacts());
        assertDiagnostic(error, List.of("class 'First'", "function 'probe'", "XML line 9, column ", "<variable>"));
        var cause = error.getCause();
        while (cause instanceof InvalidHirModuleException) {
            cause = cause.getCause();
        }
        assertDiagnostic(assertInstanceOf(IllegalArgumentException.class, cause), List.of("unsupported escape", "\\q"));
        assertDiagnostic(error, List.of("attribute 'name'"));
    }

    private static Stream<Arguments> section34Rejections() {
        return Stream.of(
                Arguments.of("malformed Callable arguments",
                        "Callable[[], Dictionary[String, int], true]", "Callable[unknown[], Dictionary[String, int], true]",
                        List.of("Later", "inspect", "payload")),
                Arguments.of("direct typed container nesting",
                        "Callable[[], Dictionary[String, int], true]", "Callable[[], Dictionary[String, Array[int]], true]",
                        List.of("Later", "inspect", "payload", "nested typed container")),
                Arguments.of("the false edge has the wrong second argument",
                        "join($a,$seed) join($seed,$a);", "join($a,$seed) join($seed,$other);",
                        List.of("First", "pick", "false edge", "argument 2", "expected int", "got float")),
                Arguments.of("bad free-text escape", "\\t\\r\\n", "\\q\\r\\n",
                        List.of("line 4, column ", "<annotation>", "attribute 'value'", "unsupported escape", "\\q")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Array[Variant]", "Dictionary[Variant, Variant]", "Signal[int,String]",
            "Array[int]tail", "Object[Vector2]", "Object"})
    void rejectsTypeStringsOutsideTheCurrentGrammarAndObjectDomain(String invalidType) throws IOException {
        var xml = mutateNumericIds("Callable[unknown, Object[Object], false]", invalidType);
        assertDiagnostic(rejectDocument(xml, externalFacts()), List.of("Later", "changed", "callback"));
    }

    @Test
    void rejectsAnIllegalXmlCharacterReferenceInAnAnnotationKey() throws IOException {
        var xml = mutateNumericIds("note&lt;&amp;𐐀", "note&#xFFFE;");
        var error = rejectDocument(xml, externalFacts());
        assertInstanceOf(XMLStreamException.class, error.getCause());
        assertDiagnostic(error, List.of("HIR XML line 4, column ", "&#xFFFE"));
    }

    @Test
    void rejectsWhitespaceDecodedByXmlInAnAnnotationKey() throws IOException {
        var xml = mutateNumericIds("note&lt;&amp;𐐀", "note&#x20;key");
        assertDiagnostic(rejectDocument(xml, externalFacts()),
                List.of("class 'First' annotation key", "symbol must not contain whitespace"));
    }

    @ParameterizedTest
    @CsvSource({"\\u0000, U+0", "\\u0001, U+1", "\\uD800, U+d800", "\\uFFFE, U+fffe", "\\uFFFF, U+ffff"})
    void rejectsAnInlineEscapeThatDecodesToAnIllegalSymbol(String escape, String codePoint) throws IOException {
        var xml = mutateNumericIds("load_static \"SubLater\" \"seed\";", "load_static \"SubLater\" \"se" + escape + "ed\";");
        assertDiagnostic(rejectDocument(xml, externalFacts()),
                List.of("First", "probe", "block '1'", "<instructions>", "line 2, column ", "Invalid text for a quoted symbol",
                        "Unrepresentable instruction symbol or type character " + codePoint));
    }

    @Test
    void readsStandardVectorAndPackedLeavesInASignature() throws IOException {
        var module = readModule(withCallbackArguments("Vector2, PackedVector3Array"), externalFacts());
        var callback = requireClass(module, "Later").signals().getFirst().parameters().getFirst();
        var callable = assertInstanceOf(GdCallableType.class, callback.type());
        assertEquals(List.of(new GdFloatVectorType(2), new GdPackedVectorArrayType(new GdFloatVectorType(3))),
                callable.arguments);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Vector5", "PackedInt16Array", "PackedFloat8Array", "PackedVector2iArray"})
    void rejectsFakeVectorAndPackedLeavesInASignature(String leaf) throws IOException {
        assertDiagnostic(rejectDocument(withCallbackArguments(leaf), externalFacts()),
                List.of("class 'Later'", "signal 'changed'", "parameter 'callback'", "Callable parameter 1",
                        "type string column ", "unknown type '" + leaf + "'"));
    }

    private static byte[] withCallbackArguments(String types) throws IOException {
        return mutateNumericIds("Callable[unknown, Object[Object], false]",
                "Callable[[" + types + "], Object[Object], false]");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inheritanceRejections")
    void rejectsInvalidInheritanceOrAbstractDeclaration(String scenario, String original, String replacement,
                                                        List<String> fragments) throws IOException {
        assertDiagnostic(rejectDocument(mutateNumericIds(original, replacement), externalFacts()), fragments);
    }

    private static Stream<Arguments> inheritanceRejections() {
        var abstractFunction = "<function name=\"inspect\" is_abstract=\"true\">";
        var abstractOwner = "name=\"Later\" super=\"Object\" is_abstract=\"true\"";
        var parentParameters = "<parameters><parameter name=\"receiver\" type=\"Object[Later]\"/></parameters>";
        var abstractSignature = parentParameters + "\n        <return_type type=\"void\"/>";
        var missingImplementation = List.of("class 'SubLater'", "does not implement abstract instance contract 'Later.inspect'",
                "nearest declaration is on 'SubLater'");
        return Stream.of(
                Arguments.of("non-Object superclass", "super=\"Later\"", "super=\"Vector2\"",
                        List.of("class 'SubLater'", "superclass 'Vector2' is not a known canonical Object class")),
                Arguments.of("inheritance cycle", abstractOwner, "name=\"Later\" super=\"SubLater\" is_abstract=\"true\"",
                        List.of("class 'SubLater'", "inheritance cycle through 'Later'")),
                Arguments.of("hidden implementation", "<function name=\"inspect\">",
                        "<function name=\"inspect\" is_hidden=\"true\">", missingImplementation),
                Arguments.of("different user signature", parentParameters,
                        parentParameters.replace("</parameters>", "<parameter name=\"extra\" type=\"int\"/></parameters>"),
                        missingImplementation),
                Arguments.of("abstract function with a body", abstractSignature, abstractSignature + "\n        <variables/>",
                        List.of("line 55, column ", "<variables>", "abstract function must not have a body")),
                Arguments.of("concrete function with no body", abstractFunction, "<function name=\"inspect\">",
                        List.of("line 52, column ", "<function>", "missing <variables>")),
                Arguments.of("abstract function on a concrete class", abstractOwner, "name=\"Later\" super=\"Object\"",
                        List.of("class 'Later', function 'inspect'", "owned by an abstract class")));
    }

    @Test
    void rejectsALateBodyWithoutPublishingOrChangingTheCallerFacts() throws IOException {
        var facts = externalFacts();
        var original = readerFixture("section-3-4.xml");
        var changed = replaceOnce(original, "goto head($next);", "goto head($again);");
        var objectBefore = facts.findObjectClass("Object");
        assertNotNull(objectBefore);
        assertNoLocalClassesIn(facts);

        var error = rejectDocument(changed, facts);
        assertDiagnostic(error, List.of("demo", "Later", "pick", "block", "edge", "argument 1",
                "expected int", "got bool"));
        var message = error.getMessage();
        assertNotNull(message);
        assertTrue(message.contains("step") || message.contains("#3"), message);
        assertNoLocalClassesIn(facts);
        assertEquals(objectBefore, facts.findObjectClass("Object"));
        assertSection34(readModule(original, facts));
        assertNoLocalClassesIn(facts);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reportsCallerTransportFailureWithoutClosingTheStream(boolean afterPrefix) {
        var prefix = afterPrefix ? "<hir version=\"1\" name=\"Broken\">".getBytes(UTF_8) : new byte[0];
        var failure = new IOException("caller read failed");
        try (var input = new FailingInput(prefix, failure)) {
            assertSame(failure, assertThrows(IOException.class,
                    () -> HirXmlCodec.read(input, HirInstructionFacts.empty())));
            assertFalse(input.closed);
        }
    }

    @Test
    void reportsCallerEofAfterACompleteDocumentWithoutClosingTheStream() throws IOException {
        var xml = (EMPTY_MODULE + "\n   ").getBytes(UTF_8);
        var facts = HirInstructionFacts.empty();
        assertEquals("Empty", readModule(xml, facts).name());

        var failure = new EOFException("caller EOF after trailing whitespace");
        try (var input = new FailingInput(xml, failure)) {
            assertSame(failure, assertThrows(EOFException.class, () -> HirXmlCodec.read(input, facts)));
            assertFalse(input.closed);
        }
    }

    @Test
    void rejectsMalformedUtf8AsModuleInputRatherThanCallerTransportFailure() {
        var xml = "<hir version=\"1\" name=\"ÿ\"/>".getBytes(ISO_8859_1);
        assertDiagnostic(rejectDocument(xml, HirInstructionFacts.empty()), List.of("HIR XML", "UTF-8"));
    }

    private static void assertNoLocalClassesIn(HirInstructionFacts facts) {
        for (var name : List.of("First", "Later")) {
            assertEquals(HirInstructionFacts.CanonicalNameStatus.AVAILABLE, facts.exactCanonicalNameStatus(name));
            assertNull(facts.findObjectClass(name));
        }
    }

    private static byte[] readerFixture(String name) throws IOException {
        try (var stream = HirXmlReaderTest.class.getResourceAsStream("/hir/reader/" + name)) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }

    private static byte[] mutateNumericIds(String original, String replacement) throws IOException {
        return replaceOnce(readerFixture("numeric-ids.xml"), original, replacement);
    }

    private static byte[] replaceOnce(byte[] xml, String original, String replacement) {
        var text = new String(xml, UTF_8);
        var start = text.indexOf(original);
        assertTrue(start >= 0, original);
        var end = start + original.length();
        assertEquals(-1, text.indexOf(original, end), original);
        return (text.substring(0, start) + replacement + text.substring(end)).getBytes(UTF_8);
    }

    private static HirModule readModule(byte[] xml, HirInstructionFacts facts) throws IOException {
        try (var input = new TrackingInput(xml)) {
            var module = HirXmlCodec.read(input, facts);
            assertFalse(input.closed);
            return module;
        }
    }

    private static byte[] writeModule(HirModule module, HirInstructionFacts facts) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output, facts);
        return output.toByteArray();
    }

    private static InvalidHirModuleException rejectDocument(byte[] xml, HirInstructionFacts facts) {
        try (var input = new TrackingInput(xml)) {
            var error = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.read(input, facts));
            assertFalse(input.closed);
            return error;
        }
    }

    private static void assertDiagnostic(Throwable error, List<String> fragments) {
        var message = error.getMessage();
        assertNotNull(message);
        var lower = message.toLowerCase(Locale.ROOT);
        for (var fragment : fragments) {
            assertTrue(lower.contains(fragment.toLowerCase(Locale.ROOT)), () -> "Missing '" + fragment + "' in: " + message);
        }
    }

    private static final class TrackingInput extends ByteArrayInputStream {
        private boolean closed;

        private TrackingInput(byte[] bytes) {
            super(bytes);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static final class FailingInput extends InputStream {
        private final ByteArrayInputStream prefix;
        private final IOException failure;
        private boolean closed;

        private FailingInput(byte[] prefix, IOException failure) {
            this.prefix = new ByteArrayInputStream(prefix);
            this.failure = failure;
        }

        @Override
        public int read() throws IOException {
            var next = prefix.read();
            if (next < 0) {
                throw failure;
            }
            return next;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
