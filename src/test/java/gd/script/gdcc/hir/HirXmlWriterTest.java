package gd.script.gdcc.hir;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlCodec;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static gd.script.gdcc.hir.HirModuleDeclarationFixtures.externalFacts;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HirXmlWriterTest implements HirXmlOpcodeCases {
    @Test
    void writesCanonicalDeclarationsAndControlFlow() throws Exception {
        var facts = externalFacts();
        var module = HirXmlWriterFixtures.moduleAndCfg(facts);
        var xml = writeXml(module, facts);
        assertGolden("module-cfg.xml", xml,
                "<hir version=\"1\" name=\"Demo\\u0020module\"",
                "<class_def name=\"First\" super=\"Object\" is_tool=\"true\" "
                        + "source_file=\"res://a\\u0020b\\\\demo.gd\" source_class_name=\"\"",
                "<annotation key=\"a&lt;&amp;𐐀\" value=\"a\\u0020b\\t\\r\\n&lt;&amp;\\\\\\u0000\\uD800\"",
                "<property name=\"seed\" type=\"int\" is_static=\"true\" init_func=\"_default_s_pick$a\"",
                "<property name=\"count\" type=\"int\" init_func=\"initCount\" getter_func=\"readCount\" "
                        + "setter_func=\"writeCount\"",
                "<parameter name=\"a\" type=\"int\" default_value_func=\"_default_s_pick$a\"",
                "<parameter id=\"v3\" type=\"Object[Later]\" name=\"input\"",
                "<variable id=\"v4\" type=\"int\" name=\"value\\u0020&lt;&amp;\"");
        assertArrayEquals(xml, writeXml(module, facts));
    }

    @Test
    void writesLosslessTypeAttributesAndCanonicalNonSingletonLeaves() throws Exception {
        var facts = externalFacts();
        assertGolden("types.xml", writeXml(HirXmlWriterFixtures.types(facts), facts),
                "Object[ObjectAlias𐐀]");
    }

    @Test
    void writesAnEmptyModuleWithoutManagingTheCallerStream() throws Exception {
        var facts = HirInstructionFacts.empty();
        var module = new HirModuleBuilder("Only module").finish(facts);
        var output = new TrackingStream(() -> {
        });
        HirXmlCodec.write(module, output, facts);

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
        var facts = externalFacts();
        var module = validationModule(facts, new GdCallableType());
        var early = requireBody(module, "Early");
        var late = requireBody(module, "Late");
        var before = writeXml(module, facts);
        late.thaw();

        assertRejectedBeforeWriting(module, facts, "Writer validation", "Late", "tick", "frozen");
        assertTrue(early.isFrozen());
        assertFalse(late.isFrozen());
        late.freeze(facts);
        assertArrayEquals(before, writeXml(module, facts));
    }

    @Test
    void rechecksADeepDeclarationAgainstTheCurrentFacts() throws IOException {
        var facts = externalFacts();
        var knownDependency = new DependencyFacts(facts, () -> "Object");
        var unknownDependency = new DependencyFacts(facts, () -> null);
        var module = validationModule(knownDependency, dependencyType());
        var before = writeXml(module, knownDependency);

        assertRejectedBeforeWriting(module, unknownDependency, "Writer validation", "Late", "inspect", "XmlDependency");
        assertTrue(requireBody(module, "Early").isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
        assertArrayEquals(before, writeXml(module, knownDependency));
    }

    @Test
    void rechecksAnAcyclicNestedTypedContainerAddedAfterPublication() throws IOException {
        var facts = externalFacts();
        var mutableType = new GdCallableType();
        var validReturn = new GdArrayType(INT);
        mutableType.returnType = validReturn;
        var module = validationModule(facts, mutableType);
        var before = writeXml(module, facts);
        mutableType.returnType = new GdArrayType(validReturn);

        assertRejectedBeforeWriting(module, facts, "Writer validation", "Late", "inspect",
                "parameter 'input' Callable return array element", "directly nested typed container is not allowed");
        assertTrue(requireBody(module, "Early").isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
        mutableType.returnType = validReturn;
        assertArrayEquals(before, writeXml(module, facts));
    }

    @Test
    void blocksAThawDuringFactChecksButReleasesBodiesBeforeCallingTheOutputStream() throws IOException {
        var facts = externalFacts();
        var knownDependency = new DependencyFacts(facts, () -> "Object");
        var type = dependencyType();
        var module = validationModule(knownDependency, type);
        var early = requireBody(module, "Early");
        var before = writeXml(module, knownDependency);
        var attempted = new AtomicBoolean();
        var checkingFacts = new DependencyFacts(facts, () -> {
            attempted.set(true);
            assertThrows(IllegalStateException.class, early::thaw);
            assertTrue(early.isFrozen());
            try (var nestedOutput = new TrackingStream(() -> {
            })) {
                var failure = assertThrows(IllegalStateException.class,
                        () -> HirXmlCodec.write(module, nestedOutput, knownDependency));
                var message = failure.getMessage();
                assertNotNull(message);
                assertTrue(message.contains("already in a validated read"), message);
                assertEquals(0, nestedOutput.writes);
                nestedOutput.assertCallerOwned();
            }
            return "Object";
        });
        var output = new TrackingStream(() -> {
            assertTrue(attempted.get(), "the late signature must be checked before any bytes reach the caller");
            early.thaw();
            type.returnType = VOID;
        });

        HirXmlCodec.write(module, output, checkingFacts);

        assertFalse(early.isFrozen());
        assertTrue(requireBody(module, "Late").isFrozen());
        assertArrayEquals(before, output.bytes());
        output.assertCallerOwned();
        early.freeze(facts);
        assertFalse(Arrays.equals(before, writeXml(module, knownDependency)),
                "a subsequent write must see the changed type");
    }

    @Test
    void reportsTheCallerStreamIoFailureSeparatelyFromModelRejection() {
        var facts = HirInstructionFacts.empty();
        var module = new HirModuleBuilder("Caller stream").finish(facts);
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
            var thrown = assertThrows(IOException.class, () -> HirXmlCodec.write(module, output, facts));
            assertTrue(thrown == failure || thrown.getCause() == failure, "the I/O error must not lose its cause");
            assertFalse(flushed.get(), "writer must not flush the caller stream after I/O failure");
            assertFalse(closed.get(), "writer must not close the caller stream after I/O failure");
        }
    }

    private static HirModule validationModule(HirInstructionFacts facts, GdCallableType type) {
        var tick = function("tick", true, false, false, false, VOID);
        var inspect = function("inspect", false, true, false, false, VOID,
                receiver("Late"), parameter("input", type));
        return withSimpleBodies("Writer validation",
                hirClass("Early", "Object", false, tick), hirClass("Late", "Object", true, tick, inspect)).finish(facts);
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

    private static byte[] writeXml(HirModule module, HirInstructionFacts facts) throws IOException {
        var output = new ByteArrayOutputStream();
        HirXmlCodec.write(module, output, facts);
        return output.toByteArray();
    }

    private static void assertRejectedBeforeWriting(HirModule module, HirInstructionFacts facts,
                                                    String... diagnostics) {
        try (var output = new TrackingStream(() -> {
        })) {
            output.write(0x5a);
            var failure = assertThrows(InvalidHirModuleException.class, () -> HirXmlCodec.write(module, output, facts));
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

    /// Supplies one extra canonical object type without changing the other fixture facts.
    ///
    /// @param base                 the caller facts for the rest of the module
    /// @param dependencySuperclass the fact, or null, to use for the added type
    private record DependencyFacts(HirInstructionFacts base, Supplier<@Nullable String> dependencySuperclass)
            implements HirInstructionFacts {
        @Override
        public @NotNull CanonicalNameStatus exactCanonicalNameStatus(@NotNull String name) {
            return name.equals("XmlDependency") ? CanonicalNameStatus.OCCUPIED : base.exactCanonicalNameStatus(name);
        }

        @Override
        public @Nullable List<AbstractMethodContract> findAbstractInstanceContracts(@NotNull String owner) {
            return base.findAbstractInstanceContracts(owner);
        }

        @Override
        public boolean isAmbiguousTypeName(@NotNull String name) {
            return base.isAmbiguousTypeName(name);
        }

        @Override
        public @Nullable ObjectClass findObjectClass(@NotNull String name) {
            if (!name.equals("XmlDependency")) {
                return base.findObjectClass(name);
            }
            var parent = dependencySuperclass.get();
            return parent == null ? null : new ObjectClass(ScopeOwnerKind.GDCC, parent, false, true);
        }

        @Override
        public @Nullable String findObjectSuperclass(@NotNull String name) {
            return name.equals("XmlDependency") ? dependencySuperclass.get() : base.findObjectSuperclass(name);
        }

        @Override
        public @Nullable GdType resolveUnaryOperatorReturnType(@NotNull GodotOperator operator,
                                                               @NotNull GdType operand) {
            return base.resolveUnaryOperatorReturnType(operator, operand);
        }

        @Override
        public @Nullable GdType resolveBinaryOperatorReturnType(@NotNull GodotOperator operator,
                                                                @NotNull GdType left, @NotNull GdType right) {
            return base.resolveBinaryOperatorReturnType(operator, left, right);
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
