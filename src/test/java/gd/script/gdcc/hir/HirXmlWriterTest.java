package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.function;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.hirClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.parameter;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.receiver;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireClass;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.requireFunction;
import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.withSimpleBodies;
import static gd.script.gdcc.hir.HirXmlGoldenAssertions.assertDocument;
import static gd.script.gdcc.hir.HirXmlGoldenAssertions.assertGolden;
import static gd.script.gdcc.type.GdIntType.INT;
import static gd.script.gdcc.type.GdVoidType.VOID;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirXmlWriterTest implements HirXmlOpcodeCases {
    @Test
    void writesTheCallAndTheThreeNormalWaitPathsWithDistinctPostResults() throws Exception {
        var xml = writeXml(HirLambdaFixtures.awaitingClosure());
        assertGolden("lambda-waits.xml", xml);
    }

    @Test
    void writesNestedClosuresWithSeparateSignaturesAndOrderedCaptureLayouts() throws Exception {
        var module = HirLambdaFixtures.nestedClosures();
        var xml = writeXml(module);
        assertGolden("lambda.xml", xml, "<captures/>", "$v2 = construct_lambda \"Counter\" \"bare\";",
                "$v3 = construct_lambda \"Counter\" \"inner\" $v0 $v2 $v1;",
                "call_site_context=\"return\\u0020&lt;&amp;\\t\\\\\\n\"");
        var copy = HirXmlCodec.read(new ByteArrayInputStream(xml));
        var owner = requireClass(copy, "Counter");
        for (var original : requireClass(module, "Counter").functions()) {
            var actual = requireFunction(owner, original.name());
            assertEquals(original.lambda(), actual.lambda());
            assertEquals(original.parameters(), actual.parameters());
            assertEquals(original.isVararg(), actual.isVararg());
            assertEquals(original.isCoroutine(), actual.isCoroutine());
            assertEquals(original.captures().size(), actual.body().signature().captureCount());
        }
        assertArrayEquals(xml, writeXml(copy));
    }

    @Test
    void writesCanonicalDeclarationsAndControlFlow() throws Exception {
        var module = HirXmlWriterFixtures.moduleAndCfg();
        var xml = writeXml(module);
        assertGolden("module-cfg.xml", xml,
                "<hir version=\"1\" name=\"Demo\\u0020module\"",
                "<class_def name=\"First\" super=\"Object\" is_tool=\"true\" "
                        + "source_file=\"res://a\\u0020b\\\\demo.gd\" source_class_name=\"\"",
                "<annotation key=\"a&lt;&amp;𐐀\" value=\"a\\u0020b\\t\\r\\n&lt;&amp;\\\\\\u0000\\uD800\"",
                "<property name=\"seed\" type=\"int\" is_static=\"true\" init_func=\"_default_s_pick$a\"",
                "<property name=\"count\" type=\"int\" init_func=\"initCount\" getter_func=\"readCount\" "
                        + "setter_func=\"writeCount\"",
                "<parameter name=\"a\" type=\"int\" ownership=\"trivial\" default_value_func=\"_default_s_pick$a\"",
                "<parameter id=\"v3\" type=\"Later\" name=\"input\"",
                "<variable id=\"v4\" type=\"int\" ownership=\"trivial\" name=\"value\\u0020&lt;&amp;\"");
        assertArrayEquals(xml, writeXml(module));
    }

    @Test
    void writesLosslessTypeAttributesAndCanonicalNonSingletonLeaves() throws Exception {
        assertGolden("types.xml", writeXml(HirXmlWriterFixtures.types()),
                "type=\"ObjectAlias𐐀\"", "type=\"Object\"");
    }

    @Test
    void rejectsObjectNamesThatCannotRoundTripAsObjects() {
        for (var name : List.of("Vector2", "Array", "Callable", "Signal", "GdccCoroState")) {
            var type = new GdCallableType();
            type.returnType = new GdObjectType(name);
            assertRejectedBeforeWriting(validationModule(type), name, "conflicts with a HIR type name");
        }
    }

    @Test
    void writesAnEmptyModuleWithoutManagingTheCallerStream() throws Exception {
        var module = new HirModuleBuilder("Only module").finish();
        var output = new TrackingStream(() -> {
        });
        HirXmlCodec.write(module, output);

        var expected = """
                <?xml version="1.0" encoding="UTF-8"?>
                <hir version="1" name="Only\\u0020module"/>
                """;
        assertDocument(expected.getBytes(UTF_8), output.bytes());
        output.assertCallerOwned();
        var xmlLength = output.bytes().length;
        output.write(0x5a);
        assertEquals(xmlLength + 1, output.bytes().length);
        assertEquals(0x5a, output.bytes()[xmlLength]);
    }

    @Test
    void rejectsALateThawedBodyWithoutWritingOrChangingItsState() throws IOException {
        var module = validationModule(new GdCallableType());
        var early = requireBody(module, "Early");
        var late = requireBody(module, "Late");
        var before = writeXml(module);
        late.thaw();

        assertRejectedBeforeWriting(module, "Writer validation", "Late", "tick", "frozen");
        assertTrue(early.isFrozen());
        assertFalse(late.isFrozen());
        late.freeze();
        assertArrayEquals(before, writeXml(module));
    }

    @Test
    void writesAndReadsAnUnknownObjectInADeepDeclaration() throws IOException {
        var module = validationModule(dependencyType());
        var xml = writeXml(module);
        assertTrue(new String(xml, UTF_8).contains("Callable[unknown, Array[XmlDependency], false]"));
        var read = HirXmlCodec.read(new ByteArrayInputStream(xml));
        assertNull(read.findClass("XmlDependency"));
        var inspect = requireFunction(requireClass(read, "Late"), "inspect");
        var callable = assertInstanceOf(GdCallableType.class, inspect.parameters().getLast().type());
        var array = assertInstanceOf(GdArrayType.class, callable.returnType);
        assertEquals(new GdObjectType("XmlDependency"), array.getValueType());
        assertArrayEquals(xml, writeXml(read));
        assertTrue(requireBody(module, "Early").isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
    }

    @Test
    void encodesANestedTypedContainerAddedAfterPublication() throws IOException {
        var mutableType = new GdCallableType();
        var validReturn = new GdArrayType(INT);
        mutableType.returnType = validReturn;
        var module = validationModule(mutableType);
        var before = writeXml(module);
        mutableType.returnType = new GdArrayType(validReturn);

        var nested = writeXml(module);
        assertTrue(new String(nested, UTF_8).contains("Array[Array[int]]"));
        assertArrayEquals(nested, writeXml(HirXmlCodec.read(new ByteArrayInputStream(nested))));
        assertTrue(requireBody(module, "Early").isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
        mutableType.returnType = validReturn;
        assertArrayEquals(before, writeXml(module));
    }

    @Test
    void pinsBodiesDuringReadAndReleasesThemBeforeWritingToTheCallerStream() throws IOException {
        var type = dependencyType();
        var module = validationModule(type);
        var early = requireBody(module, "Early");
        var before = writeXml(module);
        module.readValidated(pinned -> {
            assertSame(module, pinned);
            assertThrows(IllegalStateException.class, early::thaw);
            assertThrows(IllegalStateException.class, () -> pinned.readValidated(inner -> inner));
            return null;
        });
        var output = new TrackingStream(() -> {
            early.thaw();
            type.returnType = VOID;
        });

        HirXmlCodec.write(module, output);

        assertFalse(early.isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
        assertArrayEquals(before, output.bytes());
        output.assertCallerOwned();
        early.freeze();
        var rewritten = HirXmlCodec.read(new ByteArrayInputStream(writeXml(module)));
        var inspect = requireFunction(requireClass(rewritten, "Late"), "inspect");
        var callable = assertInstanceOf(GdCallableType.class, inspect.parameters().getLast().type());
        assertInstanceOf(GdVoidType.class, callable.returnType);
    }

    @Test
    void reportsTheCallerStreamIoFailureSeparatelyFromModelRejection() {
        var module = new HirModuleBuilder("Caller stream").finish();
        var failure = new IOException("caller write failed");
        var flushed = new AtomicBoolean();
        var closed = new AtomicBoolean();
        try (var output = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw failure;
            }

            @Override
            public void flush() {
                flushed.set(true);
            }

            @Override
            public void close() {
                closed.set(true);
            }
        }) {
            var thrown = assertThrows(IOException.class, () -> HirXmlCodec.write(module, output));
            assertTrue(thrown == failure || thrown.getCause() == failure, "the I/O error must not lose its cause");
            assertFalse(flushed.get(), "writer must not flush the caller stream after I/O failure");
            assertFalse(closed.get(), "writer must not close the caller stream after I/O failure");
        }
    }

    private static HirModule validationModule(GdCallableType type) {
        var tick = function("tick", true, false, false, false, VOID);
        var inspect = function("inspect", false, true, false, false, VOID,
                receiver("Late"), parameter("input", type));
        return withSimpleBodies("Writer validation",
                hirClass("Early", "Object", false, tick), hirClass("Late", "Node", true, tick, inspect)).finish();
    }

    private static GdCallableType dependencyType() {
        var type = new GdCallableType();
        type.returnType = new GdArrayType(new GdObjectType("XmlDependency"));
        return type;
    }

    private static HirFunction requireBody(HirModule module, String owner) {
        var body = requireFunction(requireClass(module, owner), "tick").body();
        assertNotNull(body, owner);
        return body;
    }

    private static byte[] writeXml(HirModule module) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output);
        return output.toByteArray();
    }

    private static void assertRejectedBeforeWriting(HirModule module,
                                                    String... diagnostics) {
        try (var output = new TrackingStream(() -> {
        })) {
            output.write(0x5a);
            var failure = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.write(module, output));
            var message = failure.getMessage();
            assertNotNull(message);
            for (var diagnostic : diagnostics) {
                assertTrue(message.toLowerCase(Locale.ROOT).contains(diagnostic.toLowerCase(Locale.ROOT)),
                        () -> "Missing '" + diagnostic + "' in: " + message);
            }
            assertEquals(1, output.writes);
            assertArrayEquals(new byte[]{0x5a}, output.bytes());
            output.assertCallerOwned();
        }
    }

    private static final class TrackingStream extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final Runnable onFirstWrite;
        private int writes;
        private boolean flushed;
        private boolean closed;

        private TrackingStream(Runnable onFirstWrite) {
            this.onFirstWrite = onFirstWrite;
        }

        @Override
        public void write(int value) {
            beginWrite();
            bytes.write(value);
        }

        @Override
        public void write(byte @NotNull [] input, int offset, int length) {
            beginWrite();
            bytes.write(input, offset, length);
        }

        @Override
        public void flush() {
            flushed = true;
        }

        @Override
        public void close() {
            closed = true;
        }

        private void beginWrite() {
            if (writes++ == 0) {
                onFirstWrite.run();
            }
        }

        private byte[] bytes() {
            return bytes.toByteArray();
        }

        private void assertCallerOwned() {
            assertFalse(flushed, "writer must not flush the caller stream");
            assertFalse(closed, "writer must not close the caller stream");
        }
    }
}
