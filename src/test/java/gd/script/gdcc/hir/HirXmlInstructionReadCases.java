package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.IsInstanceOfInsn;
import gd.script.gdcc.insn.LineNumberInsn;
import gd.script.gdcc.insn.LiteralFloatInsn;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.LiteralStringInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.externalFacts;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_GDCC;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Reader cases for instruction text and its binding to function-local SSA identities.
public interface HirXmlInstructionReadCases {
    @Test
    default void readsEveryCanonicalInstructionShapeWithItsFieldsAndIdentities() throws Exception {
        var facts = externalFacts();
        var expected = HirXmlOpcodeCases.opcodeModule().finish(facts);
        var actual = read(opcodeDocument(), facts);
        assertEquals(expected.name(), actual.name());
        assertEquals(expected.classes().stream().map(HirClass::name).toList(),
                actual.classes().stream().map(HirClass::name).toList());
        for (var owner : expected.classes()) {
            var readOwner = requireClass(actual, owner.name());
            assertEquals(owner.functions().stream().map(HirFunctionDecl::name).toList(),
                    readOwner.functions().stream().map(HirFunctionDecl::name).toList(), owner.name());
            for (var function : owner.functions()) {
                var readFunction = requireFunction(readOwner, function.name());
                compareBodies(Objects.requireNonNull(function.body()), Objects.requireNonNull(readFunction.body()),
                        owner.name() + "." + function.name());
            }
        }
        var lexical = firstBlock(actual, "lexical");
        var access = firstBlock(actual, "access");
        assertNotSame(lexical.id(), access.id(), "b0 is scoped to its function");
        assertNotSame(lexical.parameters().getFirst().id(), access.parameters().getFirst().id(),
                "$v0 is scoped to its function");
    }

    @Test
    default void readsNoncanonicalDecimalAndMixedXmlTextWithoutChangingLiteralValues() throws IOException {
        var xml = opcodeDocument()
                .replace("line_number 37;", "\tline_<![CDATA[number\t917]]>;\r\n\t")
                .replace("-9223372036854775808", "9223372036854775807")
                .replace("1.6777217E7", "16777217");
        xml = replaceLine(xml, "$v11 = literal_string ", "$v11 = literal_string \"&#x1D6FC; &amp;lt;\\uD800;\";");
        var instructions = firstBlock(read(xml, externalFacts()), "lexical").instructions();
        assertEquals(new LineNumberInsn<>(917), instructions.getFirst());
        assertEquals(Long.MAX_VALUE, assertInstanceOf(LiteralIntInsn.class, instructions.get(3)).value());
        assertEquals(16777217.0, assertInstanceOf(LiteralFloatInsn.class, instructions.get(4)).value());
        assertEquals("𝛼 &lt;" + (char) 0xd800 + ";", assertInstanceOf(LiteralStringInsn.class, instructions.get(9)).value());
    }

    @Test
    default void reportsPhysicalInstructionPositionInUtf16Columns() throws IOException {
        var facts = externalFacts();
        var xml = opcodeDocument().replace("line_number 37;", "line_number 917;");
        var trailing = replaceLine(xml, "$v11 = literal_string ",
                "\t\r\n\t  $v11 = literal_string \"&#x1D6FC;\";x");
        assertLineFailure(trailing, facts, "lexical", 12, 31);
        for (var escape : List.of("\\q", "\\U000041", "\\u123", "\\u+123", "\\u１２３４")) {
            var badEscape = replaceLine(xml, "$v11 = literal_string ",
                    "\t\r\n\t  $v11 = literal_string \"&#x1D6FC;" + escape + "\";");
            assertLineFailure(badEscape, facts, "lexical", 12, 29);
        }
        var noSemicolon = replaceLine(xml, "$v5 = literal_int ", "$v5 = literal_int -9223372036854775808");
        assertLineFailure(noSemicolon, facts, "lexical", 5, 39);
    }

    @Test
    default void rejectsWrongResultFormsAndUnknownOrLirOnlyMnemonics() throws IOException {
        var xml = opcodeDocument();
        var facts = externalFacts();
        assertLineFailure(replaceLine(xml, "nop;", "$v4 = nop;"), facts, "lexical", 3, 1);
        assertLineFailure(replaceLine(xml, "$v5 = literal_int ", "literal_int 0;"), facts, "lexical", 5, 1);
        assertLineFailure(replaceLine(xml, "$v24 = call_intrinsic ", "call_intrinsic \"c_int_to_float\" $v4;"),
                facts, "build_and_call", 22, 1);
        assertLineFailure(replaceLine(xml, "nop;", "unknown_opcode;"), facts, "lexical", 3, 1);
        assertLineFailure(replaceLine(xml, "nop;", "$v4 = assign $v0;"), facts, "lexical", 3, 7);
    }

    @Test
    default void rejectsWrongWireFieldKindsAndNumericSpellings() throws IOException {
        var xml = opcodeDocument();
        var facts = externalFacts();
        assertLineFailure(replaceLine(xml, "$v14 = construct_dictionary ", "$v14 = construct_dictionary -;"),
                facts, "build_and_call", 7, 30);
        assertLineFailure(replaceLine(xml, "$v10 = construct_array;", "$v10 = construct_array -;"),
                facts, "build_and_call", 3, 24);
        assertLineFailure(replaceLine(xml, "$v8 = variant_get_named ", "$v8 = variant_get_named $v0 \"name\";"),
                facts, "access", 4, 29);
        assertLineFailure(replaceLine(xml, "$v10 = load_property ", "$v10 = load_property $v2 $v5;"),
                facts, "access", 11, 22);
        var quotedDash = replaceLine(xml, "$v14 = construct_dictionary ", "$v14 = construct_dictionary \"-\" -;");
        var quotedDashFailure = assertThrows(InvalidHirModuleException.class, () -> read(quotedDash, facts));
        assertMessageContains(quotedDashFailure, "build_and_call", "construct_dictionary");
        assertLineFailure(replaceLine(xml, "$v5 = literal_int ", "$v5 = literal_int 9223372036854775808;"),
                facts, "lexical", 5, 19);
        for (var token : List.of("nan", "+Infinity", "1e400", "0x1p0", "1.0f")) {
            assertLineFailure(replaceLine(xml, "$v6 = literal_float ", "$v6 = literal_float " + token + ";"),
                    facts, "lexical", 6, 21);
        }
    }

    @Test
    default void rejectsNonemptyUtilityOwnerBeforeRecordNormalization() throws IOException {
        var xml = opcodeDocument();
        var facts = externalFacts();
        for (var owner : List.of(" ", "\\u0020")) {
            var invalid = replaceLine(xml, "$v20 = construct_standalone_callable ",
                    "$v20 = construct_standalone_callable \"utility\" \"" + owner + "\" \"absf\";");
            assertLineFailure(invalid, facts, "build_and_call", 14, 48);
        }
        var invalidOwnerAndCallable = replaceLine(xml, "$v20 = construct_standalone_callable ",
                "$v20 = construct_standalone_callable \"utility\" \"Node\" \"\";");
        assertLineFailure(invalidOwnerAndCallable, facts, "build_and_call", 14, 48, "utility", "owner");
    }

    @Test
    default void reportsUnknownWireIdsWithTheirEdgeRoleAndPosition() throws IOException {
        var facts = externalFacts();
        var xml = opcodeDocument();
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 missing($v1,$v2) b1($v2,$v1);"),
                facts, "route", 2, 11, "true edge target", "missing");
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 b1($v1,$v2) b1($v2,$missing);"),
                facts, "route", 2, 30, "false edge argument 2", "missing");
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 b1($v1,$v2) b1($v2,$2x);"),
                facts, "route", 2, 32);
    }

    @Test
    default void resolvesObjectAndContainerTextAgainstTheWholeModule() throws IOException {
        var facts = externalFacts();
        var xml = opcodeDocument()
                .replace("<class_def name=\"Later\" super=\"Node\">", """
                        <class_def name="SubLater" super="Later"/>
                        <class_def name="Later" super="Node">""")
                .replace("name=\"receiver\" type=\"Object[Node2D]\"", "name=\"receiver\" type=\"Object[SubLater]\"")
                .replace("name=\"parent\" type=\"Object[Node]\"", "name=\"parent\" type=\"Object[Later]\"")
                .replace("$v26 = object_cast \"Node\"", "$v26 = object_cast \"Later\"")
                .replace("is_instance_of \"Dictionary[StringName, Later]\"", "is_instance_of \"Array[Later]\"")
                .replace("name=\"keyHint\" type=\"Dictionary[StringName, Variant]\"",
                        "name=\"keyHint\" type=\"Dictionary[StringName, Object[Later]]\"")
                .replace("construct_dictionary \"StringName\" -", "construct_dictionary \"StringName\" \"Later\"");
        var module = read(xml, facts);
        var lexical = firstBlock(module, "lexical");
        var target = firstInstruction(lexical, IsInstanceOfInsn.class);
        assertEquals("Array[Later]", target.typeName());
        assertEquals(new HirUse(lexical.parameters().get(2).id()), target.value());
        var cast = firstInstruction(lexical, ObjectCastInsn.class);
        assertEquals("Later", cast.className());
        assertEquals(new HirUse(lexical.parameters().getLast().id()), cast.value());
        assertEquals(new GdObjectType("SubLater"), lexical.parameters().getLast().type());
        assertEquals(new GdObjectType("Later"), assertInstanceOf(HirDef.class, cast.result()).type());
        var dictionary = firstInstruction(firstBlock(module, "build_and_call"), ConstructDictionaryInsn.class);
        assertEquals("StringName", dictionary.keyClassName());
        assertEquals("Later", dictionary.valueClassName());
        assertEquals(new GdDictionaryType(STRING_NAME, new GdObjectType("Later")),
                assertInstanceOf(HirDef.class, dictionary.result()).type());

        rejectMutations(xml, facts, "build_and_call",
                new WireMutation("construct_object \"Later\"", "construct_object \"Missing\"",
                        "construct_object", "unknown or unsupported Object class"),
                new WireMutation("<class_def name=\"Later\" super=\"Node\">",
                        "<class_def name=\"Later\" super=\"Node\" is_abstract=\"true\">",
                        "construct_object", "abstract or not constructible"),
                new WireMutation("construct_array \"Later\"", "construct_array \"Array[Later]\"",
                        "construct_array", "unsupported type hint"),
                new WireMutation("construct_dictionary \"StringName\" \"Later\"",
                        "construct_dictionary \"StringName\" \"Missing\"", "construct_dictionary", "unsupported type hint"),
                new WireMutation("construct_dictionary \"StringName\" \"Later\"",
                        "construct_dictionary \"String\" \"Later\"", "construct_dictionary", "key type hint"));
        rejectMutations(xml, facts, "lexical",
                new WireMutation("is_instance_of \"Array[Later]\"", "is_instance_of \"Array[Array[Later]]\"",
                        "is_instance_of", "unsupported target type"),
                new WireMutation("builtin_cast \"Array[Later]\"", "builtin_cast \"Array[Missing]\"",
                        "builtin_cast", "unsupported target type"),
                new WireMutation("builtin_cast \"Array[Later]\"", "builtin_cast \"Array[int]\"",
                        "builtin_cast", "result"),
                new WireMutation("builtin_cast \"Array[Later]\"", "builtin_cast \"Array[Callable[[int], int, false]]\"",
                        "builtin_cast", "unsupported target type"),
                new WireMutation("$v26 = object_cast \"Later\"", "$v26 = object_cast \"Resource\"",
                        "object_cast", "cannot cast"));

        var raw = xml.replace("builtin_cast \"Array[Later]\"", "builtin_cast \"Array[Callable]\"")
                .replace("name=\"array\" type=\"Array[Object[Later]]\"",
                        "name=\"array\" type=\"Array[Callable[unknown, Variant, false]]\"");
        var rawCast = firstInstruction(firstBlock(read(raw, facts), "lexical"), BuiltinCastInsn.class);
        assertEquals("Array[Callable]", rawCast.targetTypeName());
        assertEquals(new GdArrayType(new GdCallableType()), assertInstanceOf(HirDef.class, rawCast.result()).type());
        rejectMutations(raw, facts, "lexical",
                new WireMutation("Array[Callable[unknown, Variant, false]]", "Array[Callable[[int], int, false]]",
                        "builtin_cast", "result"));
    }

    @Test
    default void bindsInheritedStaticMembersWithoutLosingTheLookupOwnerOrSignature() throws IOException {
        var facts = externalFacts();
        var xml = resource("/hir/reader/module-contracts.xml")
                .replace("<class_def name=\"SubLater\" super=\"Later\"/>", """
                        <class_def name="SubLater" super="Later">
                          <properties><property name="global" type="String"/></properties>
                        </class_def>""")
                .replace("<variable id=\"one\" type=\"int\"/>", """
                        <variable id="one" type="int"/>
                        <variable id="binding" type="Callable[[int], void, false]"/>
                        <variable id="loaded" type="int"/>""")
                .replace("call_static_method \"SubLater\" \"staticM\" $one;", """
                        call_static_method "SubLater" "staticM" $one;
                        $binding = construct_standalone_callable "static_gdcc" "SubLater" "staticM";
                        $loaded = load_static "SubLater" "global";
                        store_static "SubLater" "global" $one;""");
        var module = read(xml, facts);
        var sub = requireClass(module, "SubLater");
        var later = requireClass(module, sub.superName());
        assertTrue(sub.functions().stream().noneMatch(function -> function.name().equals("staticM")));
        var declaration = requireFunction(later, "staticM");
        assertTrue(declaration.isStatic());
        var block = firstBlock(module, "callM");
        var one = assertInstanceOf(HirDef.class, firstInstruction(block, LiteralIntInsn.class).result());
        var call = firstInstruction(block, CallStaticMethodInsn.class);
        assertEquals("SubLater", call.className());
        assertEquals(declaration.name(), call.methodName());
        assertEquals(List.of(new HirUse(one.id())), call.args());
        var bind = firstInstruction(block, ConstructStandaloneCallableInsn.class);
        assertEquals(STATIC_GDCC, bind.kind());
        assertEquals("SubLater", bind.ownerName());
        assertEquals(declaration.name(), bind.callableName());
        var signature = assertInstanceOf(GdCallableType.class, assertInstanceOf(HirDef.class, bind.result()).type());
        assertEquals(declaration.parameters().stream().map(HirParameter::type).toList(), signature.arguments);
        assertEquals(declaration.returnType(), signature.returnType);
        assertFalse(signature.nativeCallable);
        var load = firstInstruction(block, LoadStaticInsn.class);
        var store = firstInstruction(block, StoreStaticInsn.class);
        assertEquals(List.of("SubLater", "global"), List.of(load.className(), load.staticName()));
        assertEquals(List.of("SubLater", "global"), List.of(store.className(), store.staticName()));
        assertFalse(sub.properties().getFirst().isStatic());
        var global = later.properties().getFirst();
        assertTrue(global.isStatic());
        assertEquals(global.type(), assertInstanceOf(HirDef.class, load.result()).type());
        assertEquals(new HirUse(one.id()), store.value());

        rejectMutations(xml, facts, "callM",
                new WireMutation("\"static_gdcc\" \"SubLater\" \"staticM\"", "\"static_engine\" \"SubLater\" \"staticM\"",
                        "construct_standalone_callable", "declaration on 'Later'"),
                new WireMutation("\"static_gdcc\" \"SubLater\" \"staticM\"", "\"static_gdcc\" \"SubLater\" \"m\"",
                        "construct_standalone_callable", "unique binding target"),
                new WireMutation("Callable[[int], void, false]", "Callable[[float], void, false]",
                        "construct_standalone_callable", "result"),
                new WireMutation("Callable[[int], void, false]", "Callable[[int], float, false]",
                        "construct_standalone_callable", "result"),
                new WireMutation("Callable[[int], void, false]", "Callable[[int], void, true]",
                        "construct_standalone_callable", "result"),
                new WireMutation("store_static \"SubLater\" \"global\"", "store_static \"SubLater\" \"count\"",
                        "store_static", "no verified static target"),
                new WireMutation("store_static \"SubLater\" \"global\"",
                        "store_static \"Node2D\" \"NOTIFICATION_ENTER_TREE\"",
                        "store_static", "only a writable GDCC static field"));
    }

    @Test
    default void admitsCovariantCallArgumentsButNotEqualDisplayNamesWithDifferentSignatures() throws IOException {
        var facts = externalFacts();
        var callbackArray = "Array[Callable[[int], String, false]]";
        var signalArray = "Array[Signal[int]]";
        var xml = resource("/hir/reader/module-contracts.xml")
                .replace("<function name=\"callM\"",
                        staticVoidFunction("match", "call_static_method \"SubLater\" \"accept\" $v0 $v1 $v2 $v3;",
                                "Object[SubLater]", "Array[Object[SubLater]]", callbackArray, signalArray)
                                + "<function name=\"callM\"")
                .replace("<function name=\"m\">",
                        staticVoidFunction("accept", "", "Object[Later]", "Array[Object[Later]]", callbackArray, signalArray)
                                + "<function name=\"m\">");
        var block = firstBlock(read(xml, facts), "match");
        var call = firstInstruction(block, CallStaticMethodInsn.class);
        assertEquals(List.of("SubLater", "accept"), List.of(call.className(), call.methodName()));
        assertEquals(block.parameters().stream().map(parameter -> new HirUse(parameter.id())).toList(), call.args());
        assertEquals(new GdArrayType(new GdObjectType("SubLater")), block.parameters().get(1).type());
        assertEquals("Array[Callable]", block.parameters().get(2).type().getTypeName());
        assertEquals("Array[Signal]", block.parameters().get(3).type().getTypeName());

        for (var pair : List.of(
                List.of("Object[SubLater]", "Object[Resource]"),
                List.of("Array[Object[SubLater]]", "Array[Object[Resource]]"),
                List.of(callbackArray, "Array[Callable[[float], String, false]]"),
                List.of(signalArray, "Array[Signal[float]]"))) {
            var actual = xml.indexOf("<function name=\"match\"");
            var end = xml.indexOf("</function>", actual);
            var changed = xml.substring(0, actual) + xml.substring(actual, end).replace(
                    "type=\"" + pair.getFirst() + "\"", "type=\"" + pair.getLast() + "\"") + xml.substring(end);
            var failure = assertThrows(InvalidHirModuleException.class, () -> read(changed, facts));
            assertMessageContains(failure, "match", "call_static_method", "no unique exact call route");
        }
    }

    private static <T> T firstInstruction(HirFunction.Block block, Class<T> type) {
        return block.instructions().stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private static String staticVoidFunction(String name, String instructions, String... types) {
        var signature = new StringBuilder();
        var entry = new StringBuilder();
        for (var i = 0; i < types.length; i++) {
            signature.append("<parameter name=\"p%d\" type=\"%s\"/>".formatted(i, types[i]));
            entry.append("<parameter id=\"v%d\" type=\"%s\"/>".formatted(i, types[i]));
        }
        return """
                <function name="%s" is_static="true">
                  <parameters>%s</parameters>
                  <return_type type="void"/>
                  <variables/>
                  <basic_blocks entry="entry"><basic_block id="entry">
                    <parameters>%s</parameters>
                    <instructions>%s
                return;</instructions>
                  </basic_block></basic_blocks>
                </function>
                """.formatted(name, signature, entry, instructions);
    }

    /// @param before unique text in the valid XML
    /// @param after replacement that breaks only this contract
    /// @param opcode expected failing instruction
    /// @param reason expected diagnostic fragment
    record WireMutation(String before, String after, String opcode, String reason) {
    }

    private static void rejectMutations(String xml, HirInstructionFacts facts, String function, WireMutation... changes) {
        for (var change : changes) {
            var start = xml.indexOf(change.before());
            assertTrue(start >= 0, change.before());
            assertEquals(start, xml.lastIndexOf(change.before()), change.before());
            var broken = xml.substring(0, start) + change.after() + xml.substring(start + change.before().length());
            var failure = assertThrows(InvalidHirModuleException.class, () -> read(broken, facts), change.after());
            assertMessageContains(failure, function, change.opcode(), change.reason());
        }
    }

    private static String replaceLine(String xml, String prefix, String replacement) {
        var start = xml.indexOf("\n" + prefix);
        assertTrue(start >= 0, prefix);
        var end = xml.indexOf('\n', start + 1);
        return xml.substring(0, start + 1) + replacement + xml.substring(end);
    }

    private static void assertLineFailure(String xml, HirInstructionFacts facts, String function, int line, int column,
                                          String... details) {
        var failure = assertThrows(InvalidHirModuleException.class, () -> read(xml, facts));
        assertMessageContains(failure, "Opcode fields", "First", function, "block 'b0'", "<instructions>",
                "line " + line + ", column " + column + ":");
        assertMessageContains(failure, details);
    }

    private static void assertMessageContains(InvalidHirModuleException failure, String... anchors) {
        var message = failure.getMessage();
        for (var anchor : anchors) {
            assertTrue(message.contains(anchor), () -> "Missing " + anchor + " in: " + message);
        }
    }

    private static String opcodeDocument() throws IOException {
        var document = resource("/hir/reader/opcode-envelope.xml");
        // The checked-in instruction golden is input, not freshly serialized writer output.
        for (var section : resource("/hir/writer/opcodes.txt").stripTrailing().split("\n\n")) {
            var end = section.indexOf("]\n");
            var marker = "@@" + section.substring(1, end) + "@@";
            assertTrue(document.contains(marker), marker);
            document = document.replace(marker, "\n" + escapeXmlText(section.substring(end + 2)) + "\n");
        }
        return document;
    }

    private static String resource(String path) throws IOException {
        try (var input = Objects.requireNonNull(HirXmlInstructionReadCases.class.getResourceAsStream(path), path)) {
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static String escapeXmlText(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace("]]>", "]]&gt;");
    }

    private static HirModule read(String xml, HirInstructionFacts facts) throws IOException {
        return HirXmlCodec.read(new ByteArrayInputStream(xml.getBytes(UTF_8)), facts);
    }

    private static HirFunction.Block firstBlock(HirModule module, String name) {
        return Objects.requireNonNull(requireFunction(requireClass(module, "First"), name).body()).blocks().getFirst();
    }

    static void compareBodies(HirFunction expected, HirFunction actual, String position)
            throws ReflectiveOperationException {
        assertEquals(expected.signature(), actual.signature(), position);
        assertTrue(actual.isFrozen(), position);
        var expectedBlocks = expected.blocks();
        var actualBlocks = actual.blocks();
        assertEquals(expectedBlocks.size(), actualBlocks.size(), position);
        var blocks = new IdentityHashMap<BlockId, BlockId>();
        var values = new IdentityHashMap<ValueId, ValueId>();
        var readDefinitions = new IdentityHashMap<ValueId, ValueId>();
        for (var i = 0; i < expectedBlocks.size(); i++) {
            var left = expectedBlocks.get(i);
            var right = actualBlocks.get(i);
            assertNull(blocks.put(left.id(), right.id()), position);
            assertEquals(expected.blockName(left.id()), actual.blockName(right.id()), position);
            assertEquals(left.parameters().size(), right.parameters().size(), position);
            for (var j = 0; j < left.parameters().size(); j++) {
                bindValue(values, readDefinitions, expected, actual,
                        left.parameters().get(j), right.parameters().get(j), position);
            }
            assertEquals(left.instructions().size(), right.instructions().size(), position);
            for (var j = 0; j < left.instructions().size(); j++) {
                var leftResult = left.instructions().get(j).result();
                var rightResult = right.instructions().get(j).result();
                if (leftResult == null) {
                    assertNull(rightResult, position);
                } else {
                    bindValue(values, readDefinitions, expected, actual,
                            assertInstanceOf(HirDef.class, leftResult), assertInstanceOf(HirDef.class, rightResult),
                            position);
                }
            }
        }
        assertEquals(actualBlocks.size(), blocks.values().stream().distinct().count(), position);
        assertSame(blocks.get(expected.entryBlockId()), actual.entryBlockId(), position);
        for (var i = 0; i < expectedBlocks.size(); i++) {
            var left = expectedBlocks.get(i);
            var right = actualBlocks.get(i);
            var at = position + " block " + i;
            for (var j = 0; j < left.instructions().size(); j++) {
                compareFields(left.instructions().get(j), right.instructions().get(j), blocks, values,
                        at + " instruction " + (j + 1));
            }
            compareFields(left.terminator(), right.terminator(), blocks, values, at + " terminator");
        }
    }

    private static void bindValue(IdentityHashMap<ValueId, ValueId> values,
                                  IdentityHashMap<ValueId, ValueId> readDefinitions,
                                  HirFunction expected, HirFunction actual, HirDef left, HirDef right,
                                  String position) {
        assertNull(values.put(left.id(), right.id()), position);
        assertNull(readDefinitions.put(right.id(), left.id()), position);
        assertEquals(expected.valueName(left.id()), actual.valueName(right.id()), position);
        assertEquals(left.type(), right.type(), position);
    }

    private static void compareFields(Object expected, Object actual,
                                      IdentityHashMap<BlockId, BlockId> blocks,
                                      IdentityHashMap<ValueId, ValueId> values, String at)
            throws ReflectiveOperationException {
        switch (expected) {
            case HirDef def -> {
                var readDef = assertInstanceOf(HirDef.class, actual, at);
                assertNotNull(values.get(def.id()), at);
                assertSame(values.get(def.id()), readDef.id(), at);
                assertEquals(def.type(), readDef.type(), at);
            }
            case HirUse use -> {
                var readUse = assertInstanceOf(HirUse.class, actual, at);
                assertNotNull(values.get(use.id()), at);
                assertSame(values.get(use.id()), readUse.id(), at);
            }
            case HirEdge edge -> {
                var readEdge = assertInstanceOf(HirEdge.class, actual, at);
                assertNotNull(blocks.get(edge.targetBlockId()), at);
                assertSame(blocks.get(edge.targetBlockId()), readEdge.targetBlockId(), at);
                compareFields(edge.args(), readEdge.args(), blocks, values, at + ".args");
            }
            case List<?> items -> {
                var readItems = assertInstanceOf(List.class, actual, at);
                assertEquals(items.size(), readItems.size(), at);
                for (var i = 0; i < items.size(); i++) {
                    compareFields(items.get(i), readItems.get(i), blocks, values, at + "[" + i + "]");
                }
            }
            case HirInstruction<?> instruction -> {
                var readInstruction = assertInstanceOf(HirInstruction.class, actual, at);
                var type = instruction.getClass();
                assertEquals(type, readInstruction.getClass(), at);
                assertEquals(instruction.opcode(), readInstruction.opcode(), at);
                if (!(instruction instanceof NopInsn<?>)) {
                    assertTrue(type.isRecord(), at);
                    for (var field : type.getRecordComponents()) {
                        var accessor = field.getAccessor();
                        compareFields(accessor.invoke(instruction), accessor.invoke(actual), blocks, values,
                                at + "." + field.getName());
                    }
                }
            }
            case Double number -> {
                var readNumber = assertInstanceOf(Double.class, actual, at);
                if (number.isNaN()) {
                    assertTrue(readNumber.isNaN(), at);
                } else {
                    assertEquals(Double.doubleToRawLongBits(number), Double.doubleToRawLongBits(readNumber), at);
                }
            }
            case null, default -> assertEquals(expected, actual, at);
        }
    }
}
