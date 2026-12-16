package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.HirConstructLambdaInsn;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdObjectType;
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
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirXmlGoldenAssertions.fixtureText;
import static gd.script.gdcc.hir.HirXmlInstructionReadCases.compareBodies;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.assertNumericIds;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.assertSection34;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.frozenBody;
import static gd.script.gdcc.insn.HirOwnership.TRIVIAL;
import static gd.script.gdcc.type.GdIntType.INT;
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
    void readsTheWaitGraphWithFreshBindingsAndRejectsMissingResults() throws Exception {
        var original = HirLambdaFixtures.awaitingClosure();
        var xml = writeModule(original);
        var copy = readModule(xml);
        for (var function : requireClass(original, "Runner").functions()) {
            var actual = requireFunction(requireClass(copy, "Runner"), function.name());
            compareBodies(frozenBody(function), frozenBody(actual), function.name());
        }
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$v18 = call_method", "call_method")),
                List.of("call_method", "requires a result"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$v10, $v11 = await_coroutine", "$v10 = await_coroutine")),
                List.of("await_coroutine", "two results"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$v13 = await_signal", "await_signal")),
                List.of("await_signal", "requires a result"));
    }

    @Test
    void lambdaDeclarationsAndUsesSurviveWireRenumberingWithoutUsingDisplayNames() throws IOException {
        var module = readModule(readerFixture("lambda.xml"));
        var bytes = writeModule(module);
        var canonical = new String(bytes, UTF_8);
        assertFalse(canonical.contains("is_lambda=\"false\""));
        assertTrue(canonical.contains("<captures/>"));
        assertTrue(canonical.contains("$v1 = construct_lambda \"Adder\" \"bare\";"));
        var reread = readModule(bytes);
        assertArrayEquals(bytes, writeModule(reread));
        for (var copy : List.of(module, reread)) {
            var owner = requireClass(copy, "Adder");
            var make = requireFunction(owner, "make");
            assertFalse(make.isLambda());
            var entry = frozenBody(make).blocks().getFirst();
            var empty = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().getFirst());
            assertEquals("Adder", empty.owner());
            assertEquals("bare", empty.target());
            assertTrue(empty.captures().isEmpty());
            var bare = requireFunction(owner, "bare");
            assertTrue(bare.isLambda());
            assertNull(bare.lambda().meta());
            assertTrue(frozenBody(bare).signature().isLambda());
            var source = entry.parameters().getFirst();
            var construct = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().get(1));
            assertEquals(List.of(new HirUse(source.id())), construct.captures());
            var add = requireFunction(owner, construct.target());
            assertEquals(List.of(new HirCapture("offset", INT, TRIVIAL)), add.captures());
            assertEquals(new HirLambdaMeta("Adder::make#1", "return <&\n"), add.lambda().meta());
            assertEquals(List.of(new HirParameter("x", INT, TRIVIAL, null)), add.parameters());
            var body = frozenBody(add);
            assertEquals(1, body.signature().captureCount());
            var inputs = body.blocks().getFirst().parameters();
            assertEquals(2, inputs.size());
            assertNotSame(source.id(), inputs.getFirst().id());
            assertEquals("base", body.valueName(inputs.getFirst().id()));
        }
    }

    @Test
    void preservesExplicitCrossClassTargetAndRepeatedCapturesWithoutResolvingIt() throws IOException {
        var xml = replaceOnce(readerFixture("lambda.xml"), "\"Adder\" \"add\" $base;",
                "\"Other\" \"add\" $base $base;");
        var module = readModule(writeModule(readModule(xml)));
        var make = frozenBody(requireFunction(requireClass(module, "Adder"), "make"));
        var entry = make.blocks().getFirst();
        var construct = assertInstanceOf(HirConstructLambdaInsn.class, entry.instructions().get(1));
        assertEquals("Other", construct.owner());
        assertEquals("add", construct.target());
        var source = new HirUse(entry.parameters().getFirst().id());
        assertEquals(List.of(source, source), construct.captures());
    }

    @Test
    void requiresTwoQuotedNonemptySymbolsAndOneDefinitionOnEveryLambdaConstruction() throws IOException {
        var xml = readerFixture("lambda.xml");
        var original = "construct_lambda \"Adder\" \"bare\";";
        for (var invalid : List.of("\"bare\"", "\"Adder\"", "\"\" \"bare\"", "\"Adder\" \"\"",
                "Adder \"bare\"", "\"Adder\" bare")) {
            var failure = rejectDocument(replaceOnce(xml, original, "construct_lambda " + invalid + ";"));
            assertDiagnostic(failure, List.of("make", "<instructions>", "quoted symbol"));
        }
        assertDiagnostic(rejectDocument(replaceOnce(xml, original, "construct_lambda \"Bad-Owner\" \"bare\";")),
                List.of("make", "lambda owner", "canonical Object target name"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$empty = " + original, original)),
                List.of("construct_lambda", "requires a result"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$empty =", "$empty, $result =")),
                List.of("construct_lambda", "at most one result"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "\"add\" $base;", "\"add\" $missing;")),
                List.of("unknown value ID 'missing'"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "$result = construct_lambda", "$empty = construct_lambda")),
                List.of("duplicate instruction result ID 'empty'"));
    }

    @Test
    void rejectsMalformedLambdaDeclarationFieldsAtTheirXmlLocation() throws IOException {
        var xml = readerFixture("lambda.xml");
        var captures = "<captures><capture name=\"offset\" type=\"int\" ownership=\"trivial\"/></captures>";
        assertDiagnostic(rejectDocument(replaceOnce(xml, "is_lambda=\"false\"", "is_lambda=\"1\"")),
                List.of("<function>", "is_lambda"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "is_lambda=\"false\">", "is_lambda=\"false\"><captures/>")),
                List.of("<captures>", "only a lambda"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, captures, captures + "<captures/>")),
                List.of("duplicate <captures>"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "<capture name=", "<capture id=\"v0\" name=")),
                List.of("<capture>", "unexpected attribute 'id'"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, captures, captures.replace("int", "GdccCoroState"))),
                List.of("<capture>", "unknown type"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, captures, "<captures/>")),
                List.of("add", "entry block parameters"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "<meta ", "<meta source_identity_key=\"k\"/><meta ")),
                List.of("duplicate <meta>"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "source_identity_key=\"Adder::make#1\"", "")),
                List.of("<meta>", "source_identity_key"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "Adder::make#1", "\\u0020")), List.of("<meta>", "blank"));
        assertDiagnostic(rejectDocument(replaceOnce(xml, "return\\u0020", "return\\q")),
                List.of("<meta>", "call_site_context"));
    }

    @Test
    void lambdaMetadataRejectsUnicodeBlanksButPreservesWhitespaceAroundText() throws IOException {
        var xml = readerFixture("lambda.xml");
        for (var blank : List.of("&#x85;", "&#xA0;", "\\u2007", "\\u202F", "&#xA0;\\t\\u0085")) {
            assertDiagnostic(rejectDocument(replaceOnce(xml, "Adder::make#1", blank)),
                    List.of("<meta>", "sourceIdentityKey", "blank"));
            var context = replaceOnce(xml, "return\\u0020&lt;&amp;\\n", blank);
            assertDiagnostic(rejectDocument(context), List.of("<meta>", "callSiteContext", "blank"));
        }
        var padded = replaceOnce(xml, "Adder::make#1", "&#xA0;key\\u0085");
        var module = readModule(writeModule(readModule(padded)));
        var add = requireFunction(requireClass(module, "Adder"), "add");
        assertEquals("\u00A0key\u0085", add.lambda().meta().sourceIdentityKey());
    }

    @Test
    void readsSection34AndPreservesItsSemanticsAcrossReadWriteRead() throws IOException {
        var original = readModule(readerFixture("section-3-4.xml"));
        assertSection34(original);

        var canonical = writeModule(original);
        var reread = readModule(canonical);
        assertSection34(reread);
        var originalPick = frozenBody(requireFunction(requireClass(original, "First"), "pick"));
        var rereadPick = frozenBody(requireFunction(requireClass(reread, "First"), "pick"));
        assertNotSame(originalPick.entryBlockId(), rereadPick.entryBlockId());
        assertNotSame(originalPick.blocks().getFirst().parameters().getFirst().id(),
                rereadPick.blocks().getFirst().parameters().getFirst().id());
    }

    @Test
    void preservesCoroutineFlagsWithoutInferringThemFromAwaitInstructions() throws IOException {
        var original = HirXmlOpcodeCases.opcodeModule().finish();
        var canonical = writeModule(original);
        var marked = "<function name=\"waits\" is_static=\"true\" is_coroutine=\"true\">";
        assertTrue(new String(canonical, UTF_8).contains(marked));
        var reread = readModule(canonical);
        var waits = requireFunction(requireClass(reread, "First"), "waits");
        assertTrue(waits.isStatic());
        assertTrue(waits.isCoroutine());
        assertTrue(frozenBody(waits).isCoroutine());
        assertEquals(waits.returnType(), frozenBody(waits).signature().returnType());
        assertArrayEquals(canonical, writeModule(reread));

        for (var flag : List.of("", " is_coroutine=\"false\"")) {
            var xml = replaceOnce(canonical, marked, "<function name=\"waits\" is_static=\"true\"" + flag + ">");
            var module = readModule(xml);
            var unmarked = requireFunction(requireClass(module, "First"), "waits");
            assertFalse(unmarked.isCoroutine());
            assertFalse(frozenBody(unmarked).isCoroutine());
            assertFalse(new String(writeModule(module), UTF_8).contains("is_coroutine="));
        }
    }

    @Test
    void readsCoroutineFlagOnBodylessDeclarationsAndRejectsInvalidBooleans() throws IOException {
        var original = "<function name=\"inspect\" is_abstract=\"true\">";
        var marked = "<function name=\"inspect\" is_abstract=\"true\" is_coroutine=\"true\">";
        var module = readModule(mutateNumericIds(original, marked));
        var declaration = requireFunction(requireClass(module, "Later"), "inspect");
        assertTrue(declaration.isAbstract());
        assertTrue(declaration.isCoroutine());
        assertTrue(new String(writeModule(module), UTF_8).contains(marked));
        var malformed = mutateNumericIds(original, marked.replace("is_coroutine=\"true\"", "is_coroutine=\"1\""));
        assertDiagnostic(rejectDocument(malformed), List.of("<function>", "is_coroutine", "must be 'true' or 'false'"));
    }

    @Test
    void normalizesNumericIdsByDefinitionOrderWithoutChangingTheEntryOrBinding() throws IOException {
        var module = readModule(readerFixture("numeric-ids.xml"));
        assertNumericIds(module);
        var canonical = new String(writeModule(module), UTF_8);
        assertTrue(canonical.contains("<basic_blocks entry=\"b1\">"), canonical);
        assertTrue(canonical.contains("return $v0;"), canonical);
        assertTrue(canonical.contains("$v3 = load_static \"SubLater\" \"seed\";"), canonical);
        assertTrue(canonical.contains("goto b0($v2,$v3);"), canonical);
    }

    @Test
    void preservesProgrammaticModulesAcrossCanonicalWriteReadWrite() throws IOException, ReflectiveOperationException {
        var original = HirXmlWriterFixtures.moduleAndCfg();
        var canonical = writeModule(original);
        var reread = readModule(canonical);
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
        assertArrayEquals(canonical, writeModule(reread));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readsAnEmptyModuleOrAMemberlessClass(boolean withClass) throws IOException {
        var xml = withClass
                ? "<hir version=\"1\" name=\"Empty\"><class_def name=\"NoMembers\" super=\"Object\"/></hir>"
                : EMPTY_MODULE;
        var module = readModule(xml.getBytes(UTF_8));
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
        var error = rejectDocument(xml);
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
        var original = (XML_HEADER + EMPTY_MODULE).getBytes(UTF_8);
        var plain = readModule(original);
        var unbound = readModule(replaceOnce(original, "<hir ", "<hir xmlns=\"\" "));
        assertEquals(plain.name(), unbound.name());
        assertEquals(plain.classes(), unbound.classes());

        var bound = replaceOnce(original, "<hir ", "<hir xmlns:extra=\"urn:gdcc:n7:extra\" ");
        assertDiagnostic(rejectDocument(bound), List.of("HIR XML line 2, column ", "XML namespaces are not supported"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"<!DOCTYPE hir>", "<!DOCTYPE hir\n SYSTEM 'urn:gdcc:n7:never-resolve'>"})
    void rejectsDoctypeBeforeResolvingExternalIdentifiers(String doctype) throws IOException {
        assertEquals("Empty", readModule((XML_HEADER + EMPTY_MODULE).getBytes(UTF_8)).name());

        var error = rejectDocument((XML_HEADER + doctype + "\n" + EMPTY_MODULE).getBytes(UTF_8));
        // The parser denies the DTD on line 2, before the external identifier on line 3.
        assertDiagnostic(error, List.of("HIR XML line 2, column ", "JAXP00010008"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("section34Rejections")
    void rejectsOneInvalidFieldInSection34(String scenario, String original, String replacement,
                                           List<String> fragments) throws IOException {
        var xml = replaceOnce(readerFixture("section-3-4.xml"), original, replacement);
        var error = rejectDocument(xml);
        assertDiagnostic(error, fragments);
    }

    @Test
    void rejectsADuplicateValueDefinitionInTheSameFunction() throws IOException {
        var xml = replaceOnce(readerFixture("section-3-4.xml"), "<parameter id=\"y\" type=\"int\" ownership=\"trivial\"/>",
                "<parameter id=\"x\" type=\"int\" ownership=\"trivial\"/>");
        assertDiagnostic(rejectDocument(xml),
                List.of("First", "pick", "line 29, column ", "<parameter>", "duplicate value ID 'x'"));
    }

    @Test
    void rejectsUnexpectedBlockAttribute() throws IOException {
        var wrongSuper = mutateNumericIds("super=\"Later\"", "super=\"Vector2\"");
        var xml = replaceOnce(wrongSuper, "<basic_block id=\"1\">", "<basic_block id=\"1\" extension=\"on\">");
        assertDiagnostic(rejectDocument(xml),
                List.of("XML line 15, column ", "<basic_block>", "unexpected attribute 'extension'"));
    }

    @Test
    void preservesTheCauseOfAnInvalidBodyDisplayName() throws IOException {
        var xml = mutateNumericIds("<variable id=\"00\" type=\"int\" ownership=\"trivial\" name=\"\"/>",
                "<variable id=\"00\" type=\"int\" ownership=\"trivial\" name=\"bad\\q\"/>");
        var error = rejectDocument(xml);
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
                Arguments.of("bad free-text escape", "\\t\\r\\n", "\\q\\r\\n",
                        List.of("line 4, column ", "<annotation>", "attribute 'value'", "unsupported escape", "\\q")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Array[Variant]", "Dictionary[Variant, Variant]", "Signal[int,String]",
            "Array[int]tail", "Object[Later]", "Array[Object[Later]]", "Callable", "Signal",
            "1Later", "bad-name", " Later", "Later ", "Outer.Inner"})
    void rejectsTypeStringsOutsideTheCurrentGrammarAndObjectDomain(String invalidType) throws IOException {
        var xml = mutateNumericIds("Callable[unknown, Object, false]", invalidType);
        assertDiagnostic(rejectDocument(xml), List.of("Later", "changed", "callback"));
    }

    @Test
    void rejectsAnIllegalXmlCharacterReferenceInAnAnnotationKey() throws IOException {
        var xml = mutateNumericIds("note&lt;&amp;𐐀", "note&#xFFFE;");
        var error = rejectDocument(xml);
        assertInstanceOf(XMLStreamException.class, error.getCause());
        assertDiagnostic(error, List.of("HIR XML line 4, column ", "&#xFFFE"));
    }

    @Test
    void rejectsWhitespaceDecodedByXmlInAnAnnotationKey() throws IOException {
        var xml = mutateNumericIds("note&lt;&amp;𐐀", "note&#x20;key");
        assertDiagnostic(rejectDocument(xml),
                List.of("class 'First' annotation key", "symbol must not contain whitespace"));
    }

    @ParameterizedTest
    @CsvSource({"\\u0000, U+0", "\\u0001, U+1", "\\uD800, U+d800", "\\uFFFE, U+fffe", "\\uFFFF, U+ffff"})
    void rejectsAnInlineEscapeThatDecodesToAnIllegalSymbol(String escape, String codePoint) throws IOException {
        var xml = mutateNumericIds("load_static \"SubLater\" \"seed\";", "load_static \"SubLater\" \"se" + escape + "ed\";");
        assertDiagnostic(rejectDocument(xml),
                List.of("First", "probe", "block '1'", "<instructions>", "line 2, column ", "Invalid text for a quoted symbol",
                        "Unrepresentable instruction symbol or type character " + codePoint));
    }

    @Test
    void readsStandardVectorAndPackedLeavesInASignature() throws IOException {
        var module = readModule(withCallbackArguments("Vector2, PackedVector3Array"));
        var callback = requireClass(module, "Later").signals().getFirst().parameters().getFirst();
        var callable = assertInstanceOf(GdCallableType.class, callback.type());
        assertEquals(List.of(new GdFloatVectorType(2), new GdPackedVectorArrayType(new GdFloatVectorType(3))),
                callable.arguments);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Vector5", "PackedInt16Array", "PackedFloat8Array", "PackedVector2iArray",
            "_Outer__sub__内部𐐀", "Object", "vector2"})
    void readsNonBuiltinNamesAsObjectsInASignature(String name) throws IOException {
        var module = readModule(withCallbackArguments(name));
        var callback = requireClass(module, "Later").signals().getFirst().parameters().getFirst();
        var callable = assertInstanceOf(GdCallableType.class, callback.type());
        assertEquals(List.of(new GdObjectType(name)), callable.arguments);
        assertEquals(GdObjectType.OBJECT, callable.returnType);
        assertTrue(new String(writeModule(module), UTF_8).contains("Callable[[" + name + "], Object, false]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"123Bad", "GdccCoroState"})
    void reportsAnInvalidNestedTypeAtItsSignaturePosition(String leaf) throws IOException {
        assertDiagnostic(rejectDocument(withCallbackArguments(leaf)),
                List.of("class 'Later'", "signal 'changed'", "parameter 'callback'", "Callable parameter 1",
                        "type string column ", "unknown type '" + leaf + "'"));
    }

    private static byte[] withCallbackArguments(String types) throws IOException {
        return mutateNumericIds("Callable[unknown, Object, false]",
                "Callable[[" + types + "], Object, false]");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bodyPresenceRejections")
    void rejectsMalformedBodyPresence(String scenario, String original, String replacement,
                                      List<String> fragments) throws IOException {
        assertDiagnostic(rejectDocument(mutateNumericIds(original, replacement)), fragments);
    }

    private static Stream<Arguments> bodyPresenceRejections() {
        var abstractFunction = "<function name=\"inspect\" is_abstract=\"true\">";
        var parentParameters = "<parameters><parameter name=\"receiver\" type=\"Later\" ownership=\"owned\"/></parameters>";
        var abstractSignature = parentParameters + "\n        <return_type type=\"void\"/>";
        return Stream.of(
                Arguments.of("abstract function with a body", abstractSignature, abstractSignature + "\n        <variables/>",
                        List.of("line 55, column ", "<variables>", "abstract function must not have a body")),
                Arguments.of("concrete function with no body", abstractFunction, "<function name=\"inspect\">",
                        List.of("line 52, column ", "<function>", "missing <variables>")));
    }


    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reportsCallerTransportFailureWithoutClosingTheStream(boolean afterPrefix) {
        var prefix = afterPrefix ? "<hir version=\"1\" name=\"Broken\">".getBytes(UTF_8) : new byte[0];
        var failure = new IOException("caller read failed");
        try (var input = new FailingInput(prefix, failure)) {
            assertSame(failure, assertThrows(IOException.class,
                    () -> HirXmlCodec.read(input)));
            assertFalse(input.closed);
        }
    }

    @Test
    void reportsCallerEofAfterACompleteDocumentWithoutClosingTheStream() throws IOException {
        var xml = (EMPTY_MODULE + "\n   ").getBytes(UTF_8);
        assertEquals("Empty", readModule(xml).name());

        var failure = new EOFException("caller EOF after trailing whitespace");
        try (var input = new FailingInput(xml, failure)) {
            assertSame(failure, assertThrows(EOFException.class, () -> HirXmlCodec.read(input)));
            assertFalse(input.closed);
        }
    }

    @Test
    void rejectsMalformedUtf8AsModuleInputRatherThanCallerTransportFailure() {
        var xml = "<hir version=\"1\" name=\"ÿ\"/>".getBytes(ISO_8859_1);
        assertDiagnostic(rejectDocument(xml), List.of("HIR XML", "UTF-8"));
    }


    private static byte[] readerFixture(String name) throws IOException {
        try (var stream = HirXmlReaderTest.class.getResourceAsStream("/hir/reader/" + name)) {
            assertNotNull(stream, name);
            return stream.readAllBytes();
        }
    }

    private static byte[] mutateNumericIds(String original, String replacement) throws IOException {
        return replaceOnce(fixtureText("/hir/reader/numeric-ids.xml"), original, replacement);
    }

    private static byte[] replaceOnce(byte[] xml, String original, String replacement) {
        return replaceOnce(new String(xml, UTF_8), original, replacement);
    }

    private static byte[] replaceOnce(String text, String original, String replacement) {
        var start = text.indexOf(original);
        assertTrue(start >= 0, original);
        var end = start + original.length();
        assertEquals(-1, text.indexOf(original, end), original);
        return (text.substring(0, start) + replacement + text.substring(end)).getBytes(UTF_8);
    }

    private static HirModule readModule(byte[] xml) throws IOException {
        try (var input = new TrackingInput(xml)) {
            var module = HirXmlCodec.read(input);
            assertFalse(input.closed);
            return module;
        }
    }

    private static byte[] writeModule(HirModule module) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        return output.toByteArray();
    }

    private static InvalidHirModuleException rejectDocument(byte[] xml) {
        try (var input = new TrackingInput(xml)) {
            var error = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.read(input));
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
