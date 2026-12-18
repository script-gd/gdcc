package gd.script.gdcc.insn.contract;

import gd.script.gdcc.backend.c.gen.CBodyBuilder;
import gd.script.gdcc.backend.c.gen.CGenHelper;
import gd.script.gdcc.backend.c.gen.CInsnGen;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.hir.HirFunction;
import gd.script.gdcc.insn.Instruction;
import gd.script.gdcc.insn.LiteralIntInsn;
import gd.script.gdcc.insn.Opcode;
import gd.script.gdcc.lir.LirBasicBlock;
import gd.script.gdcc.lir.parser.SimpleLirBlockInsnParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class SharedInstructionPhaseTypingTest {
    private static final URI FIXTURE_URI = URI.create("string:///probe/external/PhaseProbe.java");
    private static final String INCOMPATIBLE_TYPE = "compiler.err.prob.found.req";
    private static final String UNREGISTERED_MNEMONIC = "gdcc_n4_unregistered";
    private static final String FIXTURE = """
            package probe.external;
            
            import gd.script.gdcc.backend.c.gen.CBodyBuilder;
            import gd.script.gdcc.backend.c.gen.CGenHelper;
            import gd.script.gdcc.backend.c.gen.CInsnGen;
            import gd.script.gdcc.enums.GdInstruction;
            import gd.script.gdcc.hir.HirFunction;
            import gd.script.gdcc.hir.HirFunctionBuilder;
            import gd.script.gdcc.hir.HirFunctionSignature;
            import gd.script.gdcc.insn.AssignInsn;
            import gd.script.gdcc.insn.AwaitInsn;
            import gd.script.gdcc.insn.ConstructLambdaInsn;
            import gd.script.gdcc.insn.GotoInsn;
            import gd.script.gdcc.insn.HirConstructLambdaInsn;
            import gd.script.gdcc.insn.CopyValueInsn;
            import gd.script.gdcc.insn.DropValueInsn;
            import gd.script.gdcc.insn.HirDef;
            import gd.script.gdcc.insn.HirOwnership;
            import gd.script.gdcc.insn.HirEdge;
            import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
            import gd.script.gdcc.insn.HirInstruction;
            import gd.script.gdcc.insn.HirTerminator;
            import gd.script.gdcc.insn.HirUse;
            import gd.script.gdcc.insn.LirEdge;
            import gd.script.gdcc.insn.LirInstruction;
            import gd.script.gdcc.insn.LirSlot;
            import gd.script.gdcc.insn.LirTerminator;
            import gd.script.gdcc.insn.LiteralIntInsn;
            import gd.script.gdcc.insn.Opcode;
            import gd.script.gdcc.insn.Operand;
            import gd.script.gdcc.insn.Phase.Hir;
            import gd.script.gdcc.insn.Phase.Lir;
            import gd.script.gdcc.insn.ReturnInsn;
            import gd.script.gdcc.insn.WithPropertyInsn;
            import gd.script.gdcc.lir.LirBasicBlock;
            import gd.script.gdcc.lir.LirClassDef;
            import gd.script.gdcc.lir.LirFunctionDef;
            import gd.script.gdcc.lir.LirInstructionOps;
            import gd.script.gdcc.type.GdIntType;
            
            import java.util.EnumMap;
            import java.util.List;
            import java.util.ListIterator;
            
            final class PhaseProbe {
                static void compileOnly(CBodyBuilder body, CGenHelper helper, LirClassDef clazz,
                                        CInsnGen<LiteralIntInsn<Lir>> generator) {
                    var builder = new HirFunctionBuilder("hir", new HirFunctionSignature(List.of(), List.of(), GdIntType.INT, HirOwnership.TRIVIAL));
                    var hirEntry = builder.allocateBlock("entry");
                    var hirExit = builder.allocateBlock("exit");
                    var hirDef = new HirDef(builder.allocateValue("result"), GdIntType.INT, HirOwnership.TRIVIAL);
                    var hirParam = new HirDef(builder.allocateValue("input"), GdIntType.INT, HirOwnership.TRIVIAL);
                    var hirAddedDef = new HirDef(builder.allocateValue("added"), GdIntType.INT, HirOwnership.TRIVIAL);
                    var hirUse = new HirUse(hirDef.id());
                    var hirReturnUse = new HirUse(hirParam.id());
                    var lirSlot = new LirSlot("$result");
                    List<HirUse> hirArgs = List.of(hirUse);
                    List<LirSlot> lirSlots = List.of(lirSlot);
                    var lirEdge = new LirEdge("exit");
                    HirEdge hirEdge = new HirEdge(hirExit, hirArgs); // hir-edge-arguments
                    LiteralIntInsn<Lir> lirLiteral = new LiteralIntInsn<Lir>(lirSlot, 7L); // lir-result-slot
                    LiteralIntInsn<Hir> hirLiteral = new LiteralIntInsn<Hir>(hirDef, 7L); // hir-result-slot
                    GotoInsn<Lir> lirGoto = new GotoInsn<Lir>(lirEdge); // lir-edge-slot
                    GotoInsn<Hir> hirGoto = new GotoInsn<Hir>(hirEdge); // hir-edge-slot
                    ReturnInsn<Lir> lirReturn = new ReturnInsn<Lir>(lirSlot); // lir-use-slot
                    ReturnInsn<Hir> hirReturn = new ReturnInsn<Hir>(hirReturnUse); // hir-use-slot
            
                    builder.addBlock(hirEntry, List.of());
                    builder.addBlock(hirExit, List.of(hirParam));
                    builder.setEntryBlock(hirEntry);
                    builder.appendInstruction(hirEntry, hirLiteral); // hir-append
                    builder.setTerminator(hirEntry, hirGoto); // hir-terminator-kind
                    builder.setTerminator(hirExit, hirReturn); // hir-terminator-phase
                    HirFunction hir = builder.finish();
                    hir.thaw();
                    var hirAdded = new LiteralIntInsn<Hir>(hirAddedDef, 8L);
                    var hirUpdated = new LiteralIntInsn<Hir>(hirDef, 9L);
                    hir.insertInstruction(hirEntry, 1, hirAdded); // hir-owner-insert
                    hir.replaceInstruction(hirEntry, 0, hirUpdated); // hir-owner-replace
                    hir.setTerminator(hirEntry, hirGoto); // hir-owner-terminator-kind
                    hir.setTerminator(hirExit, hirReturn); // hir-owner-terminator-phase
                    hir.freeze();
                    HirFunction.Block hirBlock = hir.blocks().getFirst();
                    List<HirInstruction<Hir>> hirInstructions = hirBlock.instructions();
                    HirTerminator<Hir> hirEnd = hirBlock.terminator();
            
                    var lir = new LirFunctionDef("lir");
                    List<LirInstruction<Lir>> lirSeed = List.of(lirLiteral);
                    List<LirInstruction<Hir>> wrongPhaseSeed = List.of(hirLiteral);
                    LirBasicBlock lirBlock = new LirBasicBlock("entry", lirSeed); // lir-block-constructor
                    var lirExit = new LirBasicBlock("exit");
                    lirBlock.appendInstruction(LiteralIntInsn.lir("$extra", 3L)); // lir-append
                    var assign = AssignInsn.lir("$assigned", "$result");
                    var await = AwaitInsn.lir("$completed", "$assigned");
                    lirBlock.appendInstruction(assign); // assign-placement
                    lirBlock.appendInstruction(await); // await-placement
                    lirBlock.setTerminator(lirGoto); // lir-terminator-kind
                    lirExit.setTerminator(lirReturn); // lir-terminator-phase
                    LirTerminator<Lir> lirEnd = lirBlock.getTerminator();
                    lir.addBasicBlock(lirBlock); // lir-block-placement
                    lir.addBasicBlock(lirExit);
                    lir.setEntryBlockId("entry");
            
                    LirBasicBlock lirBlockRead = lir.iterator().next(); // lir-block-read
                    HirFunction.Block hirBlockRead = hir.blocks().getFirst(); // hir-block-read
                    ListIterator<LirInstruction<Lir>> lirRead = lirBlockRead.instructions().listIterator();
                    ListIterator<HirInstruction<Hir>> hirRead = hirBlockRead.instructions().listIterator();
                    LirInstruction<Lir> lirInstruction = lirRead.next(); // lir-instruction-read
                    HirInstruction<Hir> hirInstruction = hirRead.next(); // hir-instruction-read
                    List<Operand<Lir>> lirOperands = LirInstructionOps.operands(lirLiteral); // lir-projection
                    String resultId = LirInstructionOps.resultId(lirInstruction);
                    body.setCurrentPosition(lirBlock, 0, lirLiteral); // c-position
                    generator.generateCCode(helper, clazz, lir, lirBlock, 0, lirLiteral); // c-generator-argument
                    var registered = new EnumMap<GdInstruction, String>(GdInstruction.class);
                    Opcode customOpcode = () -> "%s";
                    registered.put(lirLiteral.opcode(), resultId); // enum-key
            
                    // The HIR lists are read-only at runtime; javac still checks their element types.
                    hir.blocks().add(hirBlock); // hir-block-placement
                    hirBlock.instructions().listIterator().add(hirLiteral); // hir-iterator-add
                    lirBlock.instructions().listIterator().add(lirLiteral); // lir-iterator-add
                }
            
                static void acceptValueUpdate(HirFunctionBuilder builder, BlockId block, LirBasicBlock lirBlock,
                                              HirDef result, HirUse receiver, HirUse value) {
                    var valueUpdate = new WithPropertyInsn(result, "x", receiver, value);
                    builder.appendInstruction(block, valueUpdate); // with-property-placement
                    var copy = new CopyValueInsn(result, value);
                    var drop = new DropValueInsn(new HirUse(result.id(), HirUse.Mode.TAKE));
                    builder.appendInstruction(block, copy); // hir-copy-placement
                    builder.appendInstruction(block, drop); // hir-drop-placement
                    var hirLambda = new HirConstructLambdaInsn(result, "First", "callback", List.of(value));
                    var lirLambda = ConstructLambdaInsn.lir("closure", "callback", List.of());
                    builder.appendInstruction(block, hirLambda); // hir-lambda-placement
                    lirBlock.appendInstruction(lirLambda); // lir-lambda-placement
                }

                static void acceptGenerator(CInsnGen<LiteralIntInsn<Lir>> generator) {} // c-generator-bound
            }
            """.formatted(UNREGISTERED_MNEMONIC);

    @TempDir
    static Path outputRoot;
    private static List<String> compilerOptions;

    @BeforeAll
    static void checkPositiveControl() throws IOException, URISyntaxException {
        compilerOptions = List.of("--class-path", productionClassPath(), "-proc:none",
                "--release", "25", "-Xlint:rawtypes,unchecked", "-Werror");
        // A clean compile of the same public fixture proves that its imports, classpath and
        // API calls work before a deliberately mismatched statement can count as isolation.
        var control = compile(FIXTURE);
        assertTrue(control.success(), control::summary);
        assertTrue(control.errors().isEmpty(), control::summary);
        assertTrue(control.warnings().isEmpty(), control::summary);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("phaseMismatches")
    void rejectsOnlyTheTargetedTypeMismatch(String marker, String replacement, String compilerCode) throws IOException {
        var lines = new ArrayList<>(FIXTURE.lines().toList());
        var suffix = " // " + marker;
        var target = -1;
        for (var index = 0; index < lines.size(); index++) {
            if (lines.get(index).endsWith(suffix)) {
                assertEquals(-1, target, () -> "Duplicate fixture marker: " + marker);
                target = index;
            }
        }
        assertTrue(target >= 0, () -> "Missing fixture marker: " + marker);
        lines.set(target, replacement + suffix);
        var result = compile(String.join("\n", lines));

        // Do not let an unrelated compile failure, including a missing class or a warning
        // promoted by -Werror, masquerade as a rejection at this statement.
        assertFalse(result.success(), () -> "Unexpectedly compiled: " + replacement);
        assertTrue(result.warnings().isEmpty(), result::summary);
        var errors = result.errors();
        assertEquals(1, errors.size(), result::summary);
        var error = errors.getFirst();
        assertNotNull(error.getSource(), result::summary);
        assertEquals(FIXTURE_URI, error.getSource().toUri(), result::summary);
        assertEquals(target + 1L, error.getLineNumber(), result::summary);
        if ("hir-owner-insert".equals(marker)) {
            // javac may report a direct mismatch or summarize overload candidates.
            var actualCode = error.getCode();
            assertTrue(compilerCode.equals(actualCode) || "compiler.err.cant.apply.symbols".equals(actualCode),
                    result::summary);
            assertTrue(error.getMessage(Locale.ROOT).contains(
                    "gd.script.gdcc.insn.LiteralIntInsn<gd.script.gdcc.insn.Phase.Lir>"
                            + " cannot be converted to gd.script.gdcc.insn.HirInstruction<gd.script.gdcc.insn.Phase.Hir>"),
                    result::summary);
        } else {
            assertEquals(compilerCode, error.getCode(), result::summary);
        }
    }

    @Test
    void lirParserDoesNotRegisterAnArbitraryOpcode() {
        var parser = new SimpleLirBlockInsnParser();
        var accepted = parser.parse("$destination = literal_int 7;");
        assertEquals(List.of(LiteralIntInsn.lir("destination", 7L)), accepted);
        Opcode custom = () -> UNREGISTERED_MNEMONIC;
        var text = "$destination = " + custom.opcodeName() + " 7;";

        var failure = assertThrows(LirInsnParsingException.class, () -> parser.parse(text));
        assertEquals(1, failure.lineNumber);
        assertEquals(text, failure.lirLine);
        assertEquals("Unknown opcode: " + custom.opcodeName(), failure.reason);
    }

    private static Stream<Arguments> phaseMismatches() {
        return Stream.of(
                mismatch("lir-block-placement", "lir.addBasicBlock(hirBlock);"),
                mismatch("hir-block-placement", "hir.blocks().add(lirBlock);"),
                mismatch("lir-block-read", "LirBasicBlock lirBlockRead = hir.blocks().getFirst();"),
                mismatch("hir-block-read", "HirFunction.Block hirBlockRead = lir.iterator().next();"),
                mismatch("lir-block-constructor", "LirBasicBlock lirBlock = new LirBasicBlock(\"entry\", wrongPhaseSeed);"),
                mismatch("lir-append", "lirBlock.appendInstruction(hirLiteral);"),
                mismatch("with-property-placement", "lirBlock.appendInstruction(valueUpdate);"),
                mismatch("hir-lambda-placement", "lirBlock.appendInstruction(hirLambda);"),
                mismatch("lir-lambda-placement", "builder.appendInstruction(block, lirLambda);"),
                mismatch("hir-append", "builder.appendInstruction(hirEntry, lirLiteral);"),
                mismatch("lir-iterator-add", "lirBlock.instructions().listIterator().add(hirLiteral);"),
                mismatch("hir-iterator-add", "hirBlock.instructions().listIterator().add(lirLiteral);"),
                mismatch("lir-instruction-read", "LirInstruction<Lir> lirInstruction = hirRead.next();"),
                mismatch("hir-instruction-read", "HirInstruction<Hir> hirInstruction = lirRead.next();"),
                mismatch("lir-terminator-phase", "lirExit.setTerminator(hirReturn);"),
                mismatch("hir-terminator-phase", "builder.setTerminator(hirExit, lirReturn);"),
                mismatch("lir-terminator-kind", "lirBlock.setTerminator(lirLiteral);"),
                mismatch("hir-terminator-kind", "builder.setTerminator(hirEntry, hirLiteral);"),
                mismatch("hir-owner-insert", "hir.insertInstruction(hirEntry, 1, lirLiteral);"),
                mismatch("hir-owner-replace", "hir.replaceInstruction(hirEntry, 0, lirLiteral);"),
                mismatch("hir-owner-terminator-kind", "hir.setTerminator(hirEntry, hirLiteral);"),
                mismatch("hir-owner-terminator-phase", "hir.setTerminator(hirExit, lirReturn);"),
                mismatch("lir-edge-slot", "GotoInsn<Lir> lirGoto = new GotoInsn<Lir>(hirEdge);"),
                mismatch("hir-edge-slot", "GotoInsn<Hir> hirGoto = new GotoInsn<Hir>(lirEdge);"),
                mismatch("hir-edge-arguments", "HirEdge hirEdge = new HirEdge(hirExit, lirSlots);"),
                mismatch("lir-result-slot", "LiteralIntInsn<Lir> lirLiteral = new LiteralIntInsn<Lir>(hirDef, 7L);"),
                mismatch("hir-result-slot", "LiteralIntInsn<Hir> hirLiteral = new LiteralIntInsn<Hir>(lirSlot, 7L);"),
                mismatch("lir-use-slot", "ReturnInsn<Lir> lirReturn = new ReturnInsn<Lir>(hirUse);"),
                mismatch("hir-use-slot", "ReturnInsn<Hir> hirReturn = new ReturnInsn<Hir>(lirSlot);"),
                mismatch("lir-projection", "List<Operand<Lir>> lirOperands = LirInstructionOps.operands(hirLiteral);"),
                mismatch("c-position", "body.setCurrentPosition(lirBlock, 0, hirLiteral);"),
                mismatch("c-generator-argument", "generator.generateCCode(helper, clazz, lir, lirBlock, 0, hirLiteral);"),
                mismatch("assign-placement", "builder.appendInstruction(hirEntry, assign);"),
                mismatch("await-placement", "builder.appendInstruction(hirEntry, await);"),
                mismatch("hir-copy-placement", "lirBlock.appendInstruction(copy);"),
                mismatch("hir-drop-placement", "lirBlock.appendInstruction(drop);"),
                mismatch("enum-key", "registered.put(customOpcode, resultId);"),
                Arguments.of("c-generator-bound", "static void acceptGenerator(CInsnGen<LiteralIntInsn<Hir>> generator) {}",
                        "compiler.err.not.within.bounds")
        );
    }

    private static Arguments mismatch(String marker, String replacement) {
        return Arguments.of(marker, replacement, INCOMPATIBLE_TYPE);
    }

    private static String productionClassPath() throws URISyntaxException {
        var paths = new LinkedHashSet<String>();
        for (var type : List.of(Instruction.class, HirFunction.class, LirBasicBlock.class,
                CBodyBuilder.class, CGenHelper.class, CInsnGen.class)) {
            var origin = type.getProtectionDomain().getCodeSource();
            assertNotNull(origin, () -> "No code source for " + type.getName());
            var path = Path.of(origin.getLocation().toURI());
            assertTrue(Files.exists(path), () -> "Missing code source for " + type.getName() + ": " + path);
            paths.add(path.toString());
        }
        return String.join(File.pathSeparator, paths);
    }

    private static Compilation compile(String source) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "A JDK with the Java 25 compiler is required");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var unit = new SimpleJavaFileObject(FIXTURE_URI, JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.CLASS_OUTPUT,
                    List.of(Files.createTempDirectory(outputRoot, "javac-")));
            var success = compiler.getTask(null, files, diagnostics, compilerOptions, null, List.of(unit)).call();
            return new Compilation(success, diagnostics.getDiagnostics());
        }
    }

    /// @param success     whether javac accepted the unit
    /// @param diagnostics the errors, warnings and notes reported by javac
    private record Compilation(boolean success, List<Diagnostic<? extends JavaFileObject>> diagnostics) {
        List<Diagnostic<? extends JavaFileObject>> errors() {
            return diagnostics.stream().filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR).toList();
        }

        List<Diagnostic<? extends JavaFileObject>> warnings() {
            return diagnostics.stream().filter(diagnostic -> switch (diagnostic.getKind()) {
                case WARNING, MANDATORY_WARNING -> true;
                default -> false;
            }).toList();
        }

        String summary() {
            return diagnostics.stream().map(diagnostic -> "%s at line %d [%s]: %s".formatted(
                    diagnostic.getKind(), diagnostic.getLineNumber(), diagnostic.getCode(),
                    diagnostic.getMessage(Locale.ROOT))).collect(Collectors.joining("\n"));
        }
    }
}
