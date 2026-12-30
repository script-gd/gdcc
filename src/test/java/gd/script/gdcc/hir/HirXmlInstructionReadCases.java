package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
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
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.PropertyAccessMode;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.insn.VariantTypeRequiresWritebackInsn;
import gd.script.gdcc.insn.WithPropertyInsn;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirXmlGoldenAssertions.fixtureText;
import static gd.script.gdcc.hir.HirXmlReaderAssertions.frozenBody;
import static gd.script.gdcc.insn.StandaloneCallableKind.STATIC_GDCC;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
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
        var expected = HirXmlOpcodeCases.opcodeModule().finish();
        var actual = read(opcodeDocument());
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
    default void readsConditionalVariantWritebackInTheTrueSuccessor() throws IOException {
        var module = read("""
                <hir version="1" name="conditional-writeback">
                  <class_def name="First" super="Node">
                    <functions>
                      <function name="write_back" is_static="true">
                        <parameters>
                          <parameter name="parent" type="Variant" ownership="owned"/>
                          <parameter name="member" type="StringName" ownership="owned"/>
                          <parameter name="child" type="Variant" ownership="owned"/>
                          <parameter name="index" type="int" ownership="trivial"/>
                          <parameter name="replacement" type="Variant" ownership="owned"/>
                        </parameters>
                        <return_type type="Variant" ownership="owned"/>
                        <variables>
                          <variable id="childPost" type="Variant" ownership="owned"/>
                          <variable id="needs" type="bool" ownership="trivial"/>
                          <variable id="parentPost" type="Variant" ownership="owned"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            <parameters>
                              <parameter id="parent" type="Variant"/>
                              <parameter id="member" type="StringName"/>
                              <parameter id="child" type="Variant"/>
                              <parameter id="index" type="int"/>
                              <parameter id="replacement" type="Variant"/>
                            </parameters>
                            <instructions>
                              $childPost = variant_set_indexed $child $index $replacement;
                              $needs = variant_type_requires_writeback $childPost;
                              go_if $needs commit() unchanged();
                            </instructions>
                          </basic_block>
                          <basic_block id="commit">
                            <parameters/>
                            <instructions>
                              $parentPost = variant_set_named $parent $member $childPost;
                              return $parentPost;
                            </instructions>
                          </basic_block>
                          <basic_block id="unchanged">
                            <parameters/>
                            <instructions>return $parent;</instructions>
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </hir>
                """);
        var body = frozenBody(requireFunction(requireClass(module, "First"), "write_back"));
        var blocks = body.blocks();
        assertEquals(3, blocks.size());
        var entry = blocks.getFirst();
        var commit = blocks.get(1);
        var unchanged = blocks.getLast();
        assertSame(entry.id(), body.entryBlockId());

        assertEquals(2, entry.instructions().size());
        var childWrite = assertInstanceOf(VariantSetIndexedInsn.class, entry.instructions().getFirst());
        var childPost = assertInstanceOf(HirDef.class, childWrite.result()).id();
        var predicate = assertInstanceOf(VariantTypeRequiresWritebackInsn.class, entry.instructions().getLast());
        assertSame(childPost, assertInstanceOf(HirUse.class, predicate.receiver()).id());
        var branch = assertInstanceOf(GoIfInsn.class, entry.terminator());
        assertSame(predicate.result().id(), assertInstanceOf(HirUse.class, branch.condition()).id());
        assertSame(commit.id(), assertInstanceOf(HirEdge.class, branch.yes()).targetBlockId());
        assertSame(unchanged.id(), assertInstanceOf(HirEdge.class, branch.no()).targetBlockId());

        var parent = entry.parameters().getFirst().id();
        var member = entry.parameters().get(1).id();
        assertEquals(1, commit.instructions().size());
        var parentWrite = assertInstanceOf(VariantSetNamedInsn.class, commit.instructions().getFirst());
        assertSame(parent, assertInstanceOf(HirUse.class, parentWrite.namedVariant()).id());
        assertSame(member, assertInstanceOf(HirUse.class, parentWrite.name()).id());
        assertSame(childPost, assertInstanceOf(HirUse.class, parentWrite.value()).id());
        var parentPost = assertInstanceOf(HirDef.class, parentWrite.result()).id();
        var committedReturn = assertInstanceOf(ReturnInsn.class, commit.terminator());
        assertSame(parentPost, assertInstanceOf(HirUse.class, committedReturn.returnValue()).id());
        assertTrue(unchanged.instructions().isEmpty());
        var unchangedReturn = assertInstanceOf(ReturnInsn.class, unchanged.terminator());
        assertSame(parent, assertInstanceOf(HirUse.class, unchangedReturn.returnValue()).id());
    }

    @Test
    default void preservesRawPropertyAccessAcrossXmlRoundTrip() throws IOException {
        var xml = fixtureText("/hir/reader/module-contracts.xml")
                .replace("<variable id=\"one\" type=\"int\" ownership=\"trivial\"/>", """
                        <variable id="one" type="int" ownership="trivial"/>
                        <variable id="count" type="int" ownership="trivial"/>
                        <variable id="total" type="int" ownership="trivial"/>""")
                .replace("call_static_method \"SubLater\" \"staticM\" $one;", """
                        assert_object_live $target;
                        $count = load_property "count" $target "raw";
                        store_property "count" $target $one "raw";
                        $total = load_static "SubLater" "global" "raw";
                        store_static "SubLater" "global" $count "raw";""");
        var module = read(xml);
        assertRawProperties(firstBlock(module, "callM"));
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        assertRawProperties(firstBlock(read(output.toString(UTF_8)), "callM"));
    }

    private static void assertRawProperties(HirFunction.Block block) {
        assertEquals(PropertyAccessMode.RAW, firstInstruction(block, LoadPropertyInsn.class).mode());
        assertEquals(PropertyAccessMode.RAW, firstInstruction(block, StorePropertyInsn.class).mode());
        assertEquals(PropertyAccessMode.RAW, firstInstruction(block, LoadStaticInsn.class).mode());
        assertEquals(PropertyAccessMode.RAW, firstInstruction(block, StoreStaticInsn.class).mode());
    }

    @Test
    default void rejectsInvalidPropertyAccessModes() throws IOException {
        var xml = opcodeDocument();
        for (var instruction : List.of("$v14 = load_property \"name\" $v5", "store_property \"name\" $v5 $v2",
                "$v15 = load_static \"Later\" \"slot\"", "store_static \"Later\" \"slot\" $v3")) {
            for (var invalid : List.of("raw", "\"RAW\"", "\"default\"", "\"\"", "\"raw\" \"raw\"")) {
                var mutated = replaceLine(xml, instruction, instruction + " " + invalid + ";");
                var failure = assertThrows(InvalidHirModuleException.class, () -> read(mutated));
                assertMessageContains(failure, "access", "<instructions>");
            }
        }
    }

    @Test
    default void readsAndRoundTripsNestedBuiltinPropertyUpdates() throws IOException {
        var module = read(propertyUpdateDocument());
        assertNestedPropertyUpdates(firstBlock(module, "update_origin"));

        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        var reread = HirXmlCodec.read(new ByteArrayInputStream(output.toByteArray()));
        assertNestedPropertyUpdates(firstBlock(reread, "update_origin"));
    }

    @Test
    default void rejectsMissingWithPropertyResultAndInvalidFields() {
        var xml = propertyUpdateDocument();
        var missing = xml.replace("$newOrigin = with_property", "with_property");
        var missingFailure = assertThrows(InvalidHirModuleException.class, () -> read(missing));
        assertMessageContains(missingFailure, "update_origin", "block 'entry'", "<instructions>",
                "line 3, column 15:", "'with_property' requires a result");

        var dynamicName = xml.replace("with_property \"x\"", "with_property $replacement");
        var dynamicFailure = assertThrows(InvalidHirModuleException.class, () -> read(dynamicName));
        assertMessageContains(dynamicFailure, "update_origin", "block 'entry'", "<instructions>",
                "line 3, column 42:", "Expected a quoted symbol");

        var extraValue = xml.replace("$oldOrigin $replacement;", "$oldOrigin $replacement $replacement;");
        var extraFailure = assertThrows(InvalidHirModuleException.class, () -> read(extraValue));
        assertMessageContains(extraFailure, "update_origin", "block 'entry'", "<instructions>",
                "line 3, column 70:", "Expected ';' after the instruction fields");
    }

    @Test
    default void readsAndRoundTripsAlreadyEvaluatedDynamicOperatorOperands() throws IOException {
        var module = read(dynamicOperatorDocument());
        assertDynamicOperatorBody(firstBlock(module, "evaluate"));

        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        var reread = HirXmlCodec.read(new ByteArrayInputStream(output.toByteArray()));
        assertDynamicOperatorBody(firstBlock(reread, "evaluate"));
    }

    @Test
    default void rejectsMissingBinaryAndExtraUnaryUsesInHandwrittenOperators() {
        var xml = dynamicOperatorDocument();
        var missing = xml.replace("binary_op \"SUBTRACT\" $left $right;", "binary_op \"SUBTRACT\" $left;");
        var missingFailure = assertThrows(InvalidHirModuleException.class, () -> read(missing));
        assertMessageContains(missingFailure, "evaluate", "block 'entry'", "<instructions>", "Expected an SSA value use");

        var extra = xml.replace("unary_op \"NEGATE\" $difference;", "unary_op \"NEGATE\" $difference $right;");
        var extraFailure = assertThrows(InvalidHirModuleException.class, () -> read(extra));
        assertMessageContains(extraFailure, "evaluate", "block 'entry'", "<instructions>",
                "Expected ';' after the instruction fields");
    }

    @Test
    default void rejectsDynamicOperatorUseBeforeTheRightOperandIsEvaluated() {
        var right = "$right = literal_int 4;";
        var subtract = "$difference = binary_op \"SUBTRACT\" $left $right;";
        var early = dynamicOperatorDocument().replace(right, "").replace(subtract, subtract + "\n" + right);
        var failure = assertThrows(InvalidHirModuleException.class, () -> read(early));
        assertMessageContains(failure, "evaluate", "block 'entry'", "instruction 3 (binary_op) right operand",
                "'right' must be defined before use");
    }

    @Test
    default void roundTripsSymbolicTargetsAndExplicitCastAndConstructionResultTypes() throws IOException {
        assertConversionRoundTrip(fixtureText("/hir/reader/section-6-6.xml"), "Sprite2D");
    }

    @Test
    default void roundTripsAnUnresolvedConstructionTargetWithAnExplicitResult() throws IOException {
        var xml = fixtureText("/hir/reader/section-6-6.xml")
                .replace("construct_object \"Sprite2D\"", "construct_object \"RuntimeOnly\"");
        assertConversionRoundTrip(xml, "RuntimeOnly");
    }

    private static void assertConversionRoundTrip(String xml, String constructedClass)
            throws IOException {
        var module = read(xml);
        assertConversionBody(module, constructedClass);

        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        assertConversionBody(HirXmlCodec.read(new ByteArrayInputStream(output.toByteArray())), constructedClass);
    }


    private static void assertConversionBody(HirModule module, String constructedClass) {
        var runtime = new GdObjectType("RuntimeOnly");
        assertNull(module.findClass(runtime.className()));
        var declaration = requireFunction(requireClass(module, "First"), "convert");
        assertEquals(runtime, declaration.returnType());
        assertEquals(runtime, declaration.parameters().get(1).type());
        var body = frozenBody(declaration);
        assertEquals(2, body.blocks().size());
        var entry = body.blocks().getFirst();
        var exit = body.blocks().getLast();
        var insns = entry.instructions();
        assertEquals(8, insns.size());
        var cast = assertInstanceOf(ObjectCastInsn.class, insns.getFirst());
        assertEquals(runtime.className(), cast.className());
        assertEquals(new HirUse(entry.parameters().getFirst().id()), cast.value());
        var castDef = assertInstanceOf(HirDef.class, cast.result());
        assertEquals(runtime, castDef.type());

        var targets = List.of("Variant", "RuntimeOnly", "Array[RuntimeElement]");
        var parameters = entry.parameters();
        var value = new HirUse(parameters.getFirst().id());
        var testInputs = List.of(value, new HirUse(parameters.get(1).id()), value);
        for (var i = 0; i < targets.size(); i++) {
            var test = assertInstanceOf(IsInstanceOfInsn.class, insns.get(i + 1));
            assertEquals(targets.get(i), test.typeName());
            assertEquals(testInputs.get(i), test.value());
            assertEquals(BOOL, assertInstanceOf(HirDef.class, test.result()).type());
        }

        var callCast = assertInstanceOf(BuiltinCastInsn.class, insns.get(4));
        assertEquals("Callable", callCast.targetTypeName());
        assertEquals(new HirUse(parameters.get(2).id()), callCast.value());
        var binding = assertInstanceOf(HirDef.class, callCast.result());
        assertIntToBoolCallable(binding.type());
        var arrayCast = assertInstanceOf(BuiltinCastInsn.class, insns.get(5));
        assertEquals("Array", arrayCast.targetTypeName());
        assertEquals(new HirUse(parameters.get(3).id()), arrayCast.value());
        assertEquals(new GdArrayType(FLOAT), assertInstanceOf(HirDef.class, arrayCast.result()).type());
        var dictionaryCast = assertInstanceOf(BuiltinCastInsn.class, insns.get(6));
        assertEquals("Dictionary[int, float]", dictionaryCast.targetTypeName());
        assertEquals(new HirUse(parameters.getLast().id()), dictionaryCast.value());
        assertEquals(new GdDictionaryType(BOOL, STRING), assertInstanceOf(HirDef.class, dictionaryCast.result()).type());
        var construction = assertInstanceOf(ConstructObjectInsn.class, insns.getLast());
        assertEquals(constructedClass, construction.className());
        assertEquals(new GdObjectType("Node2D"), assertInstanceOf(HirDef.class, construction.result()).type());

        assertEquals(new GotoInsn<>(new HirEdge(exit.id(), List.of(new HirUse(castDef.id()), new HirUse(binding.id())))),
                entry.terminator());
        var returned = exit.parameters().getFirst();
        assertEquals(runtime, returned.type());
        assertIntToBoolCallable(exit.parameters().getLast().type());
        assertEquals(new ReturnInsn<>(new HirUse(returned.id())), exit.terminator());
    }

    private static void assertIntToBoolCallable(GdType type) {
        var callable = assertInstanceOf(GdCallableType.class, type);
        assertEquals(List.of(INT), callable.arguments);
        assertEquals(BOOL, callable.returnType);
        assertFalse(callable.nativeCallable);
    }

    @Test
    default void readsNoncanonicalDecimalAndMixedXmlTextWithoutChangingLiteralValues() throws IOException {
        var xml = opcodeDocument()
                .replace("line_number 37;", "\tline_<![CDATA[number\t917]]>;\r\n\t")
                .replace("-9223372036854775808", "9223372036854775807")
                .replace("1.6777217E7", "16777217");
        xml = replaceLine(xml, "$v11 = literal_string ", "$v11 = literal_string \"&#x1D6FC; &amp;lt;\\uD800;\";");
        var instructions = firstBlock(read(xml), "lexical").instructions();
        assertEquals(new LineNumberInsn<>(917), instructions.getFirst());
        assertEquals(Long.MAX_VALUE, assertInstanceOf(LiteralIntInsn.class, instructions.get(3)).value());
        assertEquals(16777217.0, assertInstanceOf(LiteralFloatInsn.class, instructions.get(4)).value());
        assertEquals("𝛼 &lt;" + (char) 0xd800 + ";", assertInstanceOf(LiteralStringInsn.class, instructions.get(9)).value());
    }

    @Test
    default void reportsPhysicalInstructionPositionInUtf16Columns() throws IOException {
        var xml = opcodeDocument().replace("line_number 37;", "line_number 917;");
        var trailing = replaceLine(xml, "$v11 = literal_string ",
                "\t\r\n\t  $v11 = literal_string \"&#x1D6FC;\";x");
        assertLineFailure(trailing, "lexical", 12, 31);
        for (var escape : List.of("\\q", "\\U000041", "\\u123", "\\u+123", "\\u１２３４")) {
            var badEscape = replaceLine(xml, "$v11 = literal_string ",
                    "\t\r\n\t  $v11 = literal_string \"&#x1D6FC;" + escape + "\";");
            assertLineFailure(badEscape, "lexical", 12, 29);
        }
        var noSemicolon = replaceLine(xml, "$v5 = literal_int ", "$v5 = literal_int -9223372036854775808");
        assertLineFailure(noSemicolon, "lexical", 5, 39);
    }

    @Test
    default void rejectsWrongResultFormsAndUnknownOrLirOnlyMnemonics() throws IOException {
        var xml = opcodeDocument();
        assertLineFailure(replaceLine(xml, "nop;", "$v4 = nop;"), "lexical", 3, 1);
        assertLineFailure(replaceLine(xml, "$v5 = literal_int ", "literal_int 0;"), "lexical", 5, 1);
        assertLineFailure(replaceLine(xml, "nop;", "unknown_opcode;"), "lexical", 3, 1);
        assertLineFailure(replaceLine(xml, "nop;", "$v4 = assign $v0;"), "lexical", 3, 7);
    }

    @Test
    default void checksMultiResultOrderAndWritebackRoles() throws IOException {
        var xml = opcodeDocument();
        rejectMutations(xml, "build_and_call",
                new WireMutation("$v22, $v23 = call_method", "$v22, $v23, $v24 = call_method",
                        "call_method", "accepts at most 2 results"));
        rejectMutations(xml, "access",
                new WireMutation("$v10 = variant_set ", "$v10, $v11 = variant_set ",
                        "variant_set", "accepts at most one result"),
                new WireMutation("$v18 = dyn_call_method", "dyn_call_method",
                        "dyn_call_method", "requires a result"));
    }

    @Test
    default void rejectsSuperPostAndRequiresExplicitLexicalClassMethodAndReceiver() throws IOException {
        var xml = opcodeDocument();
        rejectMutations(xml, "super_calls",
                new WireMutation("$v3 = call_super_method", "$v3, $v4 = call_super_method",
                        "call_super_method", "accepts at most one result"));
        var prefix = "call_super_method \"First\" \"request_ready\"";
        var lirForm = "call_super_method \"request_ready\" $v0;";
        assertLineFailure(replaceLine(xml, prefix, lirForm), "super_calls", 3,
                lirForm.indexOf("$v0") + 1, "Expected a quoted symbol");
        assertLineFailure(replaceLine(xml, prefix, prefix + ";"), "super_calls", 3,
                prefix.length() + 1, "Expected an SSA value use");
    }

    @Test
    default void checksRequiredAwaitResultAndOperandCounts() throws IOException {
        var xml = opcodeDocument();
        rejectMutations(xml, "waits",
                new WireMutation("$v3 = await_signal", "await_signal", "await_signal", "requires a result"),
                new WireMutation("$v3 = await_signal", "$v3, $v4 = await_signal", "await_signal", "at most one"),
                new WireMutation("$v4, $v5 = await_coroutine", "await_coroutine", "await_coroutine", "two results"),
                new WireMutation("$v4, $v5 = await_coroutine", "$v4 = await_coroutine", "await_coroutine", "two results"),
                new WireMutation("$v4, $v5 = await_coroutine", "$v4, $v5, $v6 = await_coroutine", "await_coroutine", "two results"));
        var extra = "$v4, $v5 = await_coroutine $v2 $v1;";
        assertLineFailure(replaceLine(xml, "$v4, $v5 = await_coroutine", extra), "waits", 4,
                extra.indexOf("$v1") + 1, "Expected ';'");
    }

    @Test
    default void rejectsWrongWireFieldKindsAndNumericSpellings() throws IOException {
        var xml = opcodeDocument();
        assertLineFailure(replaceLine(xml, "$v14 = construct_dictionary ", "$v14 = construct_dictionary -;"), "build_and_call", 7, 30);
        assertLineFailure(replaceLine(xml, "$v10 = construct_array;", "$v10 = construct_array -;"), "build_and_call", 3, 24);
        assertLineFailure(replaceLine(xml, "$v8 = variant_get_named ", "$v8 = variant_get_named $v0 \"name\";"), "access", 4, 29);
        assertLineFailure(replaceLine(xml, "$v14 = load_property ", "$v14 = load_property $v2 $v5;"), "access", 11, 22);
        var quotedDash = replaceLine(xml, "$v14 = construct_dictionary ", "$v14 = construct_dictionary \"-\" -;");
        var quotedModule = read(quotedDash);
        var body = frozenBody(requireFunction(requireClass(quotedModule, "First"), "build_and_call"));
        var dictionary = body.blocks().getFirst().instructions().stream()
                .filter(instruction -> instruction instanceof ConstructDictionaryInsn<?> && instruction.result() instanceof HirDef def
                        && "rawDictionary".equals(body.valueName(def.id())))
                .findFirst().orElseThrow();
        var constructor = assertInstanceOf(ConstructDictionaryInsn.class, dictionary);
        assertEquals("-", constructor.keyClassName());
        assertNull(constructor.valueClassName());
        assertLineFailure(replaceLine(xml, "$v5 = literal_int ", "$v5 = literal_int 9223372036854775808;"), "lexical", 5, 19);
        for (var token : List.of("nan", "+Infinity", "1e400", "0x1p0", "1.0f")) {
            assertLineFailure(replaceLine(xml, "$v6 = literal_float ", "$v6 = literal_float " + token + ";"), "lexical", 6, 21);
        }
    }

    @Test
    default void rejectsNonemptyUtilityOwnerOnRead() throws IOException {
        var xml = opcodeDocument();
        for (var owner : List.of(" ", "\\u0020", "\\u0085", "\\u00A0", "\\u2007", "\\u202F")) {
            var invalid = replaceLine(xml, "$v20 = construct_standalone_callable ",
                    "$v20 = construct_standalone_callable \"utility\" \"" + owner + "\" \"absf\";");
            assertLineFailure(invalid, "build_and_call", 14, 48);
        }
        var invalidOwnerAndCallable = replaceLine(xml, "$v20 = construct_standalone_callable ",
                "$v20 = construct_standalone_callable \"utility\" \"Node\" \"\";");
        assertLineFailure(invalidOwnerAndCallable, "build_and_call", 14, 48, "utility", "owner");
    }

    @Test
    default void reportsUnknownWireIdsWithTheirEdgeRoleAndPosition() throws IOException {
        var xml = opcodeDocument();
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 missing($v1,$v2) b1($v2,$v1);"), "route", 2, 11, "true edge target", "missing");
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 b1($v1,$v2) b1($v2,$missing);"), "route", 2, 30, "false edge argument 2", "missing");
        assertLineFailure(replaceLine(xml, "go_if $v0 ", "go_if $v0 b1($v1,$v2) b1($v2,$2x);"), "route", 2, 32);
    }

    @Test
    default void resolvesObjectAndContainerTextAgainstTheWholeModule() throws IOException {
        var xml = opcodeDocument()
                .replace("<class_def name=\"Later\" super=\"Node\">", """
                        <class_def name="SubLater" super="Later"/>
                        <class_def name="Later" super="Node">""")
                .replace("name=\"receiver\" type=\"Node2D\"", "name=\"receiver\" type=\"SubLater\"")
                .replace("name=\"parent\" type=\"Node\"", "name=\"parent\" type=\"Later\"")
                .replace("$v26 = object_cast \"Node\"", "$v26 = object_cast \"Later\"")
                .replace("is_instance_of \"Dictionary[StringName, Later]\"", "is_instance_of \"Array[Later]\"")
                .replace("name=\"keyHint\" type=\"Dictionary[StringName, Variant]\"",
                        "name=\"keyHint\" type=\"Dictionary[StringName, Later]\"")
                .replace("construct_dictionary \"StringName\" -", "construct_dictionary \"StringName\" \"Later\"");
        var module = read(xml);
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

        var symbolic = read(xml.replace("construct_object \"Later\"", "construct_object \"Missing\""));
        var construction = firstInstruction(firstBlock(symbolic, "build_and_call"), ConstructObjectInsn.class);
        assertNull(symbolic.findClass("Missing"));
        assertEquals("Missing", construction.className());
        assertEquals(new GdObjectType("Later"), assertInstanceOf(HirDef.class, construction.result()).type());

        var raw = xml.replace("builtin_cast \"Array[Later]\"", "builtin_cast \"Array[Callable]\"")
                .replace("name=\"array\" type=\"Array[Later]\"",
                        "name=\"array\" type=\"Array[Callable[unknown, Variant, false]]\"");
        var rawCast = firstInstruction(firstBlock(read(raw), "lexical"), BuiltinCastInsn.class);
        assertEquals("Array[Callable]", rawCast.targetTypeName());
        assertEquals(new GdArrayType(new GdCallableType()), assertInstanceOf(HirDef.class, rawCast.result()).type());
    }

    @Test
    default void bindsInheritedStaticMembersWithoutLosingTheLookupOwnerOrSignature() throws IOException {
        var xml = fixtureText("/hir/reader/module-contracts.xml")
                .replace("<class_def name=\"SubLater\" super=\"Later\"/>", """
                        <class_def name="SubLater" super="Later">
                          <properties><property name="global" type="String"/></properties>
                        </class_def>""")
                .replace("<variable id=\"one\" type=\"int\" ownership=\"trivial\"/>", """
                        <variable id="one" type="int" ownership="trivial"/>
                        <variable id="binding" type="Callable[[int], void, false]" ownership="owned"/>
                        <variable id="loaded" type="int" ownership="trivial"/>""")
                .replace("call_static_method \"SubLater\" \"staticM\" $one;", """
                        call_static_method "SubLater" "staticM" $one;
                        $binding = construct_standalone_callable "static_gdcc" "SubLater" "staticM";
                        $loaded = load_static "SubLater" "global";
                        store_static "SubLater" "global" $one;""");
        var module = read(xml);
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

    }

    @Test
    default void preservesCallOperandsIndependentOfParameterTypes() throws IOException {
        var callbackArray = "Array[Callable[[int], String, false]]";
        var signalArray = "Array[Signal[int]]";
        var xml = fixtureText("/hir/reader/module-contracts.xml")
                .replace("<function name=\"callM\"",
                        staticVoidFunction("match", "call_static_method \"SubLater\" \"accept\" $v0 $v1 $v2 $v3;",
                                "SubLater", "Array[SubLater]", callbackArray, signalArray)
                                + "<function name=\"callM\"")
                .replace("<function name=\"m\">",
                        staticVoidFunction("accept", "", "Later", "Array[Later]", callbackArray, signalArray)
                                + "<function name=\"m\">");
        var block = firstBlock(read(xml), "match");
        var call = firstInstruction(block, CallStaticMethodInsn.class);
        assertEquals(List.of("SubLater", "accept"), List.of(call.className(), call.methodName()));
        assertEquals(block.parameters().stream().map(parameter -> new HirUse(parameter.id())).toList(), call.args());
        assertEquals(new GdArrayType(new GdObjectType("SubLater")), block.parameters().get(1).type());
        assertEquals("Array[Callable]", block.parameters().get(2).type().getTypeName());
        assertEquals("Array[Signal]", block.parameters().get(3).type().getTypeName());

        for (var pair : List.of(
                List.of("SubLater", "Resource"),
                List.of("Array[SubLater]", "Array[Resource]"),
                List.of(callbackArray, "Array[Callable[[float], String, false]]"),
                List.of(signalArray, "Array[Signal[float]]"))) {
            var actual = xml.indexOf("<function name=\"match\"");
            var end = xml.indexOf("</function>", actual);
            var changed = xml.substring(0, actual) + xml.substring(actual, end).replace(
                    "type=\"" + pair.getFirst() + "\"", "type=\"" + pair.getLast() + "\"") + xml.substring(end);
            var mismatched = firstBlock(read(changed), "match");
            assertEquals(mismatched.parameters().stream().map(parameter -> new HirUse(parameter.id())).toList(),
                    firstInstruction(mismatched, CallStaticMethodInsn.class).args());
        }
    }

    private static <T> T firstInstruction(HirFunction.Block block, Class<T> type) {
        return block.instructions().stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private static String staticVoidFunction(String name, String instructions, String... types) {
        var signature = new StringBuilder();
        var entry = new StringBuilder();
        for (var i = 0; i < types.length; i++) {
            signature.append("<parameter name=\"p%d\" type=\"%s\" ownership=\"owned\"/>".formatted(i, types[i]));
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
    /// @param after  replacement that breaks only this contract
    /// @param opcode expected failing instruction
    /// @param reason expected diagnostic fragment
    record WireMutation(String before, String after, String opcode, String reason) {
    }

    private static void rejectMutations(String xml, String function, WireMutation... changes) {
        for (var change : changes) {
            var start = xml.indexOf(change.before());
            assertTrue(start >= 0, change.before());
            assertEquals(start, xml.lastIndexOf(change.before()), change.before());
            var broken = xml.substring(0, start) + change.after() + xml.substring(start + change.before().length());
            var failure = assertThrows(InvalidHirModuleException.class, () -> read(broken), change.after());
            assertMessageContains(failure, function, change.opcode(), change.reason());
        }
    }

    private static String replaceLine(String xml, String prefix, String replacement) {
        var start = xml.indexOf("\n" + prefix);
        assertTrue(start >= 0, prefix);
        var end = xml.indexOf('\n', start + 1);
        return xml.substring(0, start + 1) + replacement + xml.substring(end);
    }

    private static void assertLineFailure(String xml, String function, int line, int column,
                                          String... details) {
        var failure = assertThrows(InvalidHirModuleException.class, () -> read(xml));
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

    private static String propertyUpdateDocument() {
        return """
                <hir version="1" name="nested-property-update">
                  <class_def name="First" super="Node">
                    <functions>
                      <function name="update_origin" is_static="true">
                        <parameters>
                          <parameter name="transform" type="Transform2D" ownership="trivial"/>
                          <parameter name="replacement" type="float" ownership="trivial"/>
                        </parameters>
                        <return_type type="Transform2D" ownership="trivial"/>
                        <variables>
                          <variable id="oldOrigin" type="Vector2" ownership="trivial"/>
                          <variable id="newOrigin" type="Vector2" ownership="trivial"/>
                          <variable id="updated" type="Transform2D" ownership="trivial"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry">
                            <parameters>
                              <parameter id="transform" type="Transform2D"/>
                              <parameter id="replacement" type="float"/>
                            </parameters>
                            <instructions>
                              $oldOrigin = load_property "origin" $transform;
                              $newOrigin = with_property "x" $oldOrigin $replacement;
                              $updated = with_property "origin" $transform $newOrigin;
                              return $updated;
                            </instructions>
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </hir>
                """;
    }

    private static void assertNestedPropertyUpdates(HirFunction.Block block) {
        var instructions = block.instructions();
        assertEquals(3, instructions.size());
        var originalTransform = block.parameters().getFirst().id();
        var replacement = block.parameters().get(1).id();
        var load = assertInstanceOf(LoadPropertyInsn.class, instructions.getFirst());
        var inner = assertInstanceOf(WithPropertyInsn.class, instructions.get(1));
        var outer = assertInstanceOf(WithPropertyInsn.class, instructions.getLast());
        assertEquals("origin", load.propertyName());
        assertSame(originalTransform, assertInstanceOf(HirUse.class, load.object()).id());
        var oldOrigin = assertInstanceOf(HirDef.class, load.result()).id();
        assertEquals("x", inner.propertyName());
        assertEquals("Vector2", inner.result().type().getTypeName());
        assertNotSame(oldOrigin, inner.result().id());
        assertSame(oldOrigin, assertInstanceOf(HirUse.class, inner.receiver()).id());
        assertSame(replacement, assertInstanceOf(HirUse.class, inner.value()).id());
        assertEquals("origin", outer.propertyName());
        assertEquals("Transform2D", outer.result().type().getTypeName());
        assertNotSame(originalTransform, outer.result().id());
        assertSame(originalTransform, assertInstanceOf(HirUse.class, outer.receiver()).id());
        assertSame(inner.result().id(), assertInstanceOf(HirUse.class, outer.value()).id());
        var terminator = assertInstanceOf(ReturnInsn.class, block.terminator());
        assertSame(outer.result().id(), assertInstanceOf(HirUse.class, terminator.returnValue()).id());
    }

    private static String dynamicOperatorDocument() {
        return """
                <hir version="1" name="dynamic-operator-order">
                  <class_def name="First" super="Node">
                    <functions>
                      <function name="evaluate" is_static="true">
                        <parameters/>
                        <return_type type="int" ownership="trivial"/>
                        <variables>
                          <variable id="leftValue" type="int" ownership="trivial"/>
                          <variable id="left" type="Variant" ownership="owned"/>
                          <variable id="right" name="right" type="int" ownership="trivial"/>
                          <variable id="difference" type="Variant" ownership="owned"/>
                          <variable id="negated" type="Variant" ownership="owned"/>
                          <variable id="declared" type="int" ownership="trivial"/>
                        </variables>
                        <basic_blocks entry="entry">
                          <basic_block id="entry" name="entry">
                            <parameters/>
                            <instructions>
                              $leftValue = literal_int 9;
                              $left = pack_variant $leftValue;
                              $right = literal_int 4;
                              $difference = binary_op "SUBTRACT" $left $right;
                              $negated = unary_op "NEGATE" $difference;
                              $declared = unary_op "NEGATE" $negated;
                              return $declared;
                            </instructions>
                          </basic_block>
                        </basic_blocks>
                      </function>
                    </functions>
                  </class_def>
                </hir>
                """;
    }

    private static void assertDynamicOperatorBody(HirFunction.Block block) {
        var instructions = block.instructions();
        assertEquals(6, instructions.size());
        var leftValue = assertInstanceOf(LiteralIntInsn.class, instructions.getFirst());
        assertEquals(9L, leftValue.value());
        var pack = assertInstanceOf(PackVariantInsn.class, instructions.get(1));
        var rightValue = assertInstanceOf(LiteralIntInsn.class, instructions.get(2));
        assertEquals(4L, rightValue.value());
        var left = assertInstanceOf(HirDef.class, pack.result());
        var right = assertInstanceOf(HirDef.class, rightValue.result());
        assertOperatorReads(instructions.get(1), assertInstanceOf(HirDef.class, leftValue.result()).id());

        var subtract = assertInstanceOf(BinaryOpInsn.class, instructions.get(3));
        assertEquals(GodotOperator.SUBTRACT, subtract.op());
        assertOperatorReads(instructions.get(3), left.id(), right.id());
        var difference = assertInstanceOf(HirDef.class, subtract.result());
        assertInstanceOf(GdVariantType.class, difference.type());
        var negated = assertNegation(instructions.get(4), difference.id());
        assertInstanceOf(GdVariantType.class, negated.type());
        var declared = assertNegation(instructions.getLast(), negated.id());
        assertInstanceOf(GdIntType.class, declared.type());
        var terminator = assertInstanceOf(ReturnInsn.class, block.terminator());
        assertSame(declared.id(), assertInstanceOf(HirUse.class, terminator.returnValue()).id());
    }

    private static HirDef assertNegation(HirInstruction<Hir> instruction, ValueId operand) {
        var negate = assertInstanceOf(UnaryOpInsn.class, instruction);
        assertEquals(GodotOperator.NEGATE, negate.op());
        assertOperatorReads(instruction, operand);
        return assertInstanceOf(HirDef.class, negate.result());
    }

    private static void assertOperatorReads(HirInstruction<Hir> instruction, ValueId... expected) {
        var actual = new ArrayList<ValueId>();
        HirInstructionReads.forEachRead(instruction, actual, null, 0,
                (reads, _, _, _, _, operand) -> reads.add(assertInstanceOf(HirUse.class, operand).id()));
        assertEquals(List.of(expected), actual);
    }

    private static String opcodeDocument() throws IOException {
        var document = fixtureText("/hir/reader/opcode-envelope.xml");
        // The checked-in instruction golden is input, not freshly serialized writer output.
        for (var section : fixtureText("/hir/writer/opcodes.txt").stripTrailing().split("\n\n")) {
            var end = section.indexOf("]\n");
            var marker = "@@" + section.substring(1, end) + "@@";
            assertTrue(document.contains(marker), marker);
            document = document.replace(marker, "\n" + escapeXmlText(section.substring(end + 2)) + "\n");
        }
        return document;
    }

    private static String escapeXmlText(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace("]]>", "]]&gt;");
    }

    private static HirModule read(String xml) throws IOException {
        return HirXmlCodec.read(new ByteArrayInputStream(xml.getBytes(UTF_8)));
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
                var leftResults = left.instructions().get(j).results();
                var rightResults = right.instructions().get(j).results();
                assertEquals(leftResults.size(), rightResults.size(), position);
                for (var slot = 0; slot < leftResults.size(); slot++) {
                    bindValue(values, readDefinitions, expected, actual,
                            assertInstanceOf(HirDef.class, leftResults.get(slot)),
                            assertInstanceOf(HirDef.class, rightResults.get(slot)), position);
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
        assertEquals(left.ownership(), right.ownership(), position);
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
                assertEquals(use.mode(), readUse.mode(), at);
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
