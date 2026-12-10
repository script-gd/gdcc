package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.HirModuleBuilder.BodyEditor;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.insn.AssertInsn;
import gd.script.gdcc.insn.AssertObjectLiveInsn;
import gd.script.gdcc.insn.BinaryOpInsn;
import gd.script.gdcc.insn.BuiltinCastInsn;
import gd.script.gdcc.insn.CallGlobalInsn;
import gd.script.gdcc.insn.CallIntrinsicInsn;
import gd.script.gdcc.insn.CallMethodInsn;
import gd.script.gdcc.insn.CallStaticMethodInsn;
import gd.script.gdcc.insn.ConstructArrayInsn;
import gd.script.gdcc.insn.ConstructBuiltinInsn;
import gd.script.gdcc.insn.ConstructCallableInsn;
import gd.script.gdcc.insn.ConstructContainerLiteralInsn;
import gd.script.gdcc.insn.ConstructDictionaryInsn;
import gd.script.gdcc.insn.ConstructObjectInsn;
import gd.script.gdcc.insn.ConstructSignalInsn;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.GetClassNameInsn;
import gd.script.gdcc.insn.GetVariantTypeInsn;
import gd.script.gdcc.insn.GoIfInsn;
import gd.script.gdcc.insn.GotoInsn;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.HirTerminator;
import gd.script.gdcc.insn.HirUse;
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
import gd.script.gdcc.insn.LoadPropertyInsn;
import gd.script.gdcc.insn.LoadStaticInsn;
import gd.script.gdcc.insn.NopInsn;
import gd.script.gdcc.insn.ObjectCastInsn;
import gd.script.gdcc.insn.ObjectIsNullInsn;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.PackVariantInsn;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.ReturnInsn;
import gd.script.gdcc.insn.StorePropertyInsn;
import gd.script.gdcc.insn.StoreStaticInsn;
import gd.script.gdcc.insn.UnaryOpInsn;
import gd.script.gdcc.insn.UnpackVariantInsn;
import gd.script.gdcc.insn.VariantGetIndexedInsn;
import gd.script.gdcc.insn.VariantGetInsn;
import gd.script.gdcc.insn.VariantGetKeyedInsn;
import gd.script.gdcc.insn.VariantGetNamedInsn;
import gd.script.gdcc.insn.VariantIsNilInsn;
import gd.script.gdcc.insn.VariantSetIndexedInsn;
import gd.script.gdcc.insn.VariantSetInsn;
import gd.script.gdcc.insn.VariantSetKeyedInsn;
import gd.script.gdcc.insn.VariantSetNamedInsn;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import static gd.script.gdcc.enums.GodotOperator.ADD;
import static gd.script.gdcc.enums.GodotOperator.NEGATE;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.externalFacts;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.externalRegistry;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.function;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.parameter;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.property;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.insn.StandaloneCallableKind.UTILITY;
import static gd.script.gdcc.type.GdBoolType.BOOL;
import static gd.script.gdcc.type.GdFloatType.FLOAT;
import static gd.script.gdcc.type.GdFloatVectorType.VECTOR3;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdNilType.NIL;
import static gd.script.gdcc.type.GdNodePathType.NODE_PATH;
import static gd.script.gdcc.type.GdStringNameType.STRING_NAME;
import static gd.script.gdcc.type.GdStringType.STRING;
import static gd.script.gdcc.type.GdVariantType.VARIANT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Compares the writer's instruction lines with independent, hand-numbered expectations.
interface HirXmlOpcodeCases {
    String FIRST = "First";
    String LATER = "Later";
    String EXTERNAL_TARGET = "WriterExternalTarget";
    GdObjectType NODE = new GdObjectType("Node");
    GdObjectType NODE_2D = new GdObjectType("Node2D");
    GdObjectType LOCAL_OBJECT = new GdObjectType(LATER);
    GdArrayType RAW_ARRAY = new GdArrayType(VARIANT);
    GdDictionaryType RAW_DICTIONARY = new GdDictionaryType(VARIANT, VARIANT);

    @Test
    default void writesCanonicalOpcodeFieldsAndLiteralEscapes() throws Exception {
        var facts = externalFacts();
        var module = opcodeModule().finish(facts);
        var bytes = writeModule(module, facts);
        String expected;
        try (var golden = Objects.requireNonNull(HirXmlOpcodeCases.class.getResourceAsStream("/hir/writer/opcodes.txt"))) {
            expected = new String(golden.readAllBytes(), UTF_8).stripTrailing();
        }
        var document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(bytes));
        var xpath = XPathFactory.newDefaultInstance().newXPath();
        assertEquals(expected, instructionLines(document, xpath));
        assertBuildAndCallResults(document, xpath);
        var xml = new String(bytes, UTF_8);
        assertTrue(xml.contains("&lt;&amp;]]&gt;; &amp;amp;"), "missing XML escape layer around the decoded payload");
    }

    @Test
    default void rejectsTheLastOpcodeWithChangedFactsBeforeTouchingTheCallerStream() throws IOException {
        var usable = constructionFacts(false);
        var changed = constructionFacts(true);
        var before = Objects.requireNonNull(usable.findObjectClass(EXTERNAL_TARGET));
        var after = Objects.requireNonNull(changed.findObjectClass(EXTERNAL_TARGET));
        assertEquals(before.ownerKind(), after.ownerKind());
        assertEquals(before.superName(), after.superName());
        assertTrue(before.isConstructible());
        assertTrue(after.isAbstract());
        assertFalse(after.isConstructible());

        var early = declaration("early", VOID);
        var late = declaration("late", VOID);
        var builder = new HirModuleBuilder("Opcode revalidation");
        builder.addClass(hirClass(FIRST, "Node", false, early));
        builder.addClass(hirClass(LATER, "Node", false, late));
        authorVoid(builder, early, body -> body.append(new NopInsn<>()));
        builder.defineBody(LATER, late.name(), editor -> {
            var body = entry(editor, late);
            body.append(new ConstructObjectInsn<>(body.def("object", new GdObjectType(EXTERNAL_TARGET)), EXTERNAL_TARGET));
            body.terminate(new ReturnInsn<>(null));
        });
        var module = builder.finish(usable);
        var bytes = writeModule(module, usable);
        var firstBody = publishedBody(module, FIRST, early.name());
        var lastBody = publishedBody(module, LATER, late.name());
        var last = lastBody.blocks().getLast();
        var constructor = last.instructions().getLast();
        var terminator = last.terminator();

        var output = new ByteArrayOutputStream();
        var marker = new byte[]{1, 2, 3};
        output.writeBytes(marker);
        var failure = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.write(module, output, changed));
        var message = Objects.requireNonNull(failure.getMessage());
        for (var fragment : List.of("class 'Later', function 'late'", "block 'entry'", "instruction 1 (construct_object)",
                "Object class 'WriterExternalTarget' is abstract or not constructible")) {
            assertTrue(message.contains(fragment), message);
        }
        assertArrayEquals(marker, output.toByteArray());
        assertTrue(firstBody.isFrozen());
        assertTrue(lastBody.isFrozen());
        assertSame(constructor, lastBody.blocks().getLast().instructions().getLast());
        assertSame(terminator, lastBody.blocks().getLast().terminator());
        assertArrayEquals(bytes, writeModule(module, usable));
    }

    static HirModuleBuilder opcodeModule() {
        var lexical = declaration("lexical", VOID, parameter("flag", BOOL), parameter("number", INT),
                parameter("value", VARIANT), parameter("receiver", NODE_2D));
        var build = declaration("build_and_call", VOID, parameter("node", NODE), parameter("x", FLOAT),
                parameter("y", FLOAT), parameter("z", FLOAT), parameter("index", INT), parameter("text", STRING),
                parameter("key", STRING_NAME), parameter("first", VARIANT), parameter("second", VARIANT));
        var access = declaration("access", VOID, parameter("dictionary", RAW_DICTIONARY), parameter("key", STRING),
                parameter("name", STRING_NAME), parameter("index", INT), parameter("value", VARIANT),
                parameter("node", NODE));
        var route = declaration("route", INT, parameter("flag", BOOL), parameter("a", INT), parameter("b", INT));
        var choose = declaration("choose", INT, parameter("index", INT), parameter("text", STRING));

        var module = new HirModuleBuilder("Opcode fields");
        module.addClass(hirClass(FIRST, "Node", false, lexical, build, access, route));
        module.addClass(new HirClass(LATER, "Node", false, false, null, null, List.of(), List.of(),
                List.of(property("slot", INT, true, null, null, null)), List.of(choose)));
        authorVoid(module, lexical, HirXmlOpcodeCases::authorLexical);
        authorVoid(module, build, HirXmlOpcodeCases::authorBuildAndCall);
        authorVoid(module, access, HirXmlOpcodeCases::authorAccess);
        module.defineBody(FIRST, route.name(), editor -> authorRoute(editor, route));
        module.defineBody(LATER, choose.name(), editor -> {
            var body = entry(editor, choose);
            body.terminate(new ReturnInsn<>(body.input(0)));
        });
        return module;
    }

    private static void authorLexical(OpcodeBlock body) {
        body.append(new LineNumberInsn<>(37));
        body.append(new NopInsn<>());
        var truth = body.def("truth", BOOL);
        var min = body.def("min", INT);
        body.append(new LiteralBoolInsn<>(truth, true));
        body.append(new LiteralIntInsn<>(min, Long.MIN_VALUE));
        body.append(new LiteralFloatInsn<>(body.def("exactDouble", FLOAT), 16777217.0));
        body.append(new LiteralFloatInsn<>(body.def("negativeZero", FLOAT), -0.0));
        body.append(new LiteralFloatInsn<>(body.def("notANumber", FLOAT), Double.NaN));
        body.append(new LiteralFloatInsn<>(body.def("positiveInfinity", FLOAT), Double.POSITIVE_INFINITY));
        body.append(new LiteralFloatInsn<>(body.def("negativeInfinity", FLOAT), Double.NEGATIVE_INFINITY));
        var text = body.def("text", STRING);
        body.append(new LiteralStringInsn<>(text, "space kept \"\\\t\r\n\0\1" + (char) 0xfffe + "𝛼<&]]>; &amp;"));
        body.append(new LiteralStringNameInsn<>(body.def("name", STRING_NAME), "name\"\\<&"));
        body.append(new LiteralNodePathInsn<>(body.def("path", NODE_PATH), "child\\part:\"slot\"<&"));
        body.append(new LiteralNullInsn<>(body.def("nullObject", NODE_2D)));
        body.append(new LiteralNilInsn<>(body.def("nil", NIL)));
        body.append(new AssertInsn<>(read(truth), null));
        body.append(new AssertInsn<>(body.input(0), read(text)));
        var negative = body.def("negative", INT);
        var sum = body.def("sum", INT);
        body.append(new UnaryOpInsn<>(negative, NEGATE, body.input(1)));
        body.append(new BinaryOpInsn<>(sum, ADD, read(negative), read(min)));
        body.append(new GetVariantTypeInsn<>(body.def("tag", INT), body.input(2)));
        body.append(new VariantIsNilInsn<>(body.def("isNil", BOOL), body.input(2)));
        body.append(new ObjectIsNullInsn<>(body.def("isNull", BOOL), body.input(3)));
        body.append(new GetClassNameInsn<>(body.def("className", STRING), body.input(3)));
        var packed = body.def("packed", VARIANT);
        body.append(new PackVariantInsn<>(packed, read(sum)));
        body.append(new UnpackVariantInsn<>(body.def("unpacked", INT), read(packed)));
        body.append(new BuiltinCastInsn<>(body.def("array", new GdArrayType(LOCAL_OBJECT)), "Array[Later]", body.input(2)));
        body.append(new IsInstanceOfInsn<>(body.def("isDictionary", BOOL), "Dictionary[StringName, Later]", body.input(2)));
        body.append(new ObjectCastInsn<>(body.def("parent", NODE), "Node", body.input(3)));
        body.append(new ObjectCastInsn<>(null, "Node", body.input(3)));
    }

    private static void authorBuildAndCall(OpcodeBlock body) {
        body.append(new ConstructBuiltinInsn<>(body.def("vector", VECTOR3),
                List.of(body.input(3), body.input(1), body.input(2))));
        body.append(new ConstructArrayInsn<>(body.def("rawArray", RAW_ARRAY), null));
        body.append(new ConstructArrayInsn<>(body.def("typedArray", new GdArrayType(LOCAL_OBJECT)), LATER));
        body.append(new ConstructDictionaryInsn<>(body.def("keyHint", new GdDictionaryType(STRING_NAME, VARIANT)),
                "StringName", null));
        body.append(new ConstructDictionaryInsn<>(body.def("valueHint", new GdDictionaryType(VARIANT, STRING_NAME)),
                null, "StringName"));
        body.append(new ConstructDictionaryInsn<>(body.def("rawDictionary", RAW_DICTIONARY), null, null));
        body.append(new ConstructDictionaryInsn<>(body.def("variantHint", RAW_DICTIONARY), "Variant", null));
        body.append(new ConstructContainerLiteralInsn<>(body.def("dictionary", RAW_DICTIONARY),
                List.of(body.input(5), body.input(7), body.input(6), body.input(8))));
        body.append(new ConstructObjectInsn<>(body.def("object", LOCAL_OBJECT), LATER));
        body.append(new AssertObjectLiveInsn<>(body.input(0)));
        body.append(new ConstructSignalInsn<>(body.def("signal", new GdSignalType(List.of(NODE))),
                body.input(0), "child_entered_tree"));
        body.append(new ConstructCallableInsn<>(body.def("method", callable(STRING, INT, INT)), body.input(5), "substr"));
        body.append(new ConstructStandaloneCallableInsn<>(body.def("utility", callable(FLOAT, FLOAT)), UTILITY, "", "absf"));
        body.append(new CallGlobalInsn<>(body.def("absolute", FLOAT), "absf", List.of(body.input(2))));
        body.append(new CallGlobalInsn<>(null, "absf", List.of(body.input(1))));
        body.append(new CallGlobalInsn<>(null, "print", List.of(body.input(8), body.input(7), body.input(8))));
        var substringArgs = List.<Operand<Hir>>of(body.input(4), body.input(4));
        body.append(new CallMethodInsn<>(body.def("piece", STRING), "substr", body.input(5), substringArgs));
        body.append(new CallMethodInsn<>(null, "substr", body.input(5), substringArgs));
        var chooseArgs = List.<Operand<Hir>>of(body.input(4), body.input(5));
        body.append(new CallStaticMethodInsn<>(body.def("choice", INT), LATER, "choose", chooseArgs));
        body.append(new CallStaticMethodInsn<>(null, LATER, "choose", chooseArgs));
        body.append(new CallIntrinsicInsn<>(body.def("converted", FLOAT), "c_int_to_float", List.of(body.input(4))));
    }

    private static void authorAccess(OpcodeBlock body) {
        var dict = body.input(0);
        var key = body.input(1);
        var name = body.input(2);
        var index = body.input(3);
        var value = body.input(4);
        var node = body.input(5);
        body.append(new VariantGetInsn<>(body.def("genericRead", VARIANT), dict, index));
        body.append(new VariantGetKeyedInsn<>(body.def("keyedRead", VARIANT), dict, key));
        body.append(new VariantGetNamedInsn<>(body.def("namedRead", VARIANT), dict, name));
        body.append(new VariantGetIndexedInsn<>(body.def("indexedRead", VARIANT), dict, index));
        body.append(new VariantSetInsn<>(dict, index, value));
        body.append(new VariantSetKeyedInsn<>(dict, key, value));
        body.append(new VariantSetNamedInsn<>(dict, name, value));
        body.append(new VariantSetIndexedInsn<>(dict, index, value));
        body.append(new AssertObjectLiveInsn<>(node));
        body.append(new LoadPropertyInsn<>(body.def("propertyRead", STRING_NAME), "name", node));
        body.append(new AssertObjectLiveInsn<>(node));
        body.append(new StorePropertyInsn<>("name", node, name));
        body.append(new LoadStaticInsn<>(body.def("staticRead", INT), LATER, "slot"));
        body.append(new StoreStaticInsn<>(LATER, "slot", index));
    }

    private static void authorRoute(BodyEditor editor, HirFunctionDecl route) {
        var entry = entry(editor, route);
        var join = block(editor, "join", List.of(parameter("first", INT), parameter("second", INT)));
        var exit = block(editor, "exit", List.of(parameter("value", INT)));
        var left = entry.input(1);
        var right = entry.input(2);
        entry.terminate(new GoIfInsn<>(entry.input(0), new HirEdge(join.id(), List.of(left, right)),
                new HirEdge(join.id(), List.of(right, left))));
        join.terminate(new GotoInsn<>(new HirEdge(exit.id(), List.of(join.input(0)))));
        exit.terminate(new ReturnInsn<>(exit.input(0)));
    }

    private static HirFunctionDecl declaration(String name, GdType result, HirParameter... parameters) {
        return function(name, true, false, false, false, result, parameters);
    }

    private static void authorVoid(HirModuleBuilder module, HirFunctionDecl function, Consumer<OpcodeBlock> author) {
        module.defineBody(FIRST, function.name(), editor -> {
            var body = entry(editor, function);
            author.accept(body);
            body.terminate(new ReturnInsn<>(null));
        });
    }

    private static OpcodeBlock entry(BodyEditor editor, HirFunctionDecl declaration) {
        var block = block(editor, "entry", declaration.parameters());
        editor.setEntryBlock(block.id());
        return block;
    }

    private static OpcodeBlock block(BodyEditor editor, String name, List<HirParameter> parameters) {
        var id = editor.allocateBlock(name);
        var definitions = parameters.stream()
                .map(parameter -> new HirDef(editor.allocateValue(parameter.name()), parameter.type())).toList();
        editor.addBlock(id, definitions);
        return new OpcodeBlock(editor, id, definitions.stream().map(HirXmlOpcodeCases::read).toList());
    }

    private static HirUse read(HirDef definition) {
        return new HirUse(definition.id());
    }

    private static GdCallableType callable(GdType result, GdType... arguments) {
        var type = new GdCallableType();
        type.returnType = result;
        type.arguments = List.of(arguments);
        return type;
    }

    private static HirInstructionFacts constructionFacts(boolean abstractTarget) throws IOException {
        var registry = externalRegistry();
        var target = new LirClassDef(EXTERNAL_TARGET, "Node");
        target.setAbstract(abstractTarget);
        registry.addGdccClass(target);
        registry.freeze();
        return HirInstructionFacts.fromClassRegistry(registry);
    }

    private static HirFunction publishedBody(HirModule module, String owner, String name) {
        return Objects.requireNonNull(requireFunction(requireClass(module, owner), name).body());
    }

    private static byte[] writeModule(HirModule module, HirInstructionFacts facts) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output, facts);
        return output.toByteArray();
    }

    private static void assertBuildAndCallResults(Document document, XPath xpath) throws XPathExpressionException {
        var variables = xpath.evaluateExpression(
                "/hir/class_def[@name='First']/functions/function[@name='build_and_call']/variables/variable",
                document, XPathNodes.class);
        var expectedTypes = Map.of(
                "v12", "Dictionary[StringName, Variant]",
                "v13", "Dictionary[Variant, StringName]",
                "v18", "Signal[Object[Node]]",
                "v19", "Callable[[int, int], String, false]",
                "v20", "Callable[[float], float, false]");
        var ids = new ArrayList<String>();
        for (var node : variables) {
            var variable = assertInstanceOf(Element.class, node);
            var id = variable.getAttribute("id");
            ids.add(id);
            if (expectedTypes.containsKey(id)) {
                assertEquals(expectedTypes.get(id), variable.getAttribute("type"), "result " + id);
            }
        }
        assertEquals(List.of("v9", "v10", "v11", "v12", "v13", "v14", "v15", "v16",
                "v17", "v18", "v19", "v20", "v21", "v22", "v23", "v24"), ids);
    }

    private static String instructionLines(Document document, XPath xpath) throws XPathExpressionException {
        var blocks = xpath.evaluateExpression("/hir/class_def/functions/function/basic_blocks/basic_block",
                document, XPathNodes.class);
        var sections = new ArrayList<String>();
        for (var node : blocks) {
            var block = assertInstanceOf(Element.class, node);
            var function = assertInstanceOf(Element.class, node.getParentNode().getParentNode());
            var owner = assertInstanceOf(Element.class, function.getParentNode().getParentNode());
            var instructions = xpath.evaluateExpression("instructions", node, Node.class).getTextContent();
            var lines = instructions.strip().lines().map(String::stripLeading).toList();
            sections.add("[" + owner.getAttribute("name") + "." + function.getAttribute("name") + "/"
                    + block.getAttribute("id") + "]\n" + String.join("\n", lines));
        }
        return String.join("\n\n", sections);
    }

    /// @param editor authoring surface for the current function
    /// @param id     identity of the block being written
    /// @param inputs block parameter reads in declaration order
    record OpcodeBlock(BodyEditor editor, BlockId id, List<HirUse> inputs) {
        HirUse input(int index) {
            return inputs.get(index);
        }

        HirDef def(String name, GdType type) {
            return new HirDef(editor.allocateValue(name), type);
        }

        void append(HirInstruction<Hir> instruction) {
            editor.appendInstruction(id, instruction);
        }

        void terminate(HirTerminator<Hir> terminator) {
            editor.setTerminator(id, terminator);
        }
    }
}
