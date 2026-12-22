package gd.script.gdcc.frontend.sema;

import dev.superice.gdparser.frontend.ast.AnnotationStatement;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import dev.superice.gdparser.frontend.gdscript.DiagnosticCodes;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.DiagnosticSnapshot;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnosticSeverity;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.parse.FrontendModule;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.gdextension.ExtensionApiLoader;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassRegistry;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendClassSkeletonAnnotationTest {
    @Test
    void scriptIconBelongsToTheFileRatherThanItsFirstInnerClass() throws Exception {
        var diagnostics = new DiagnosticManager();
        var data = FrontendAnalysisData.bootstrap();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "hero.gd3"), """
                # leading comment
                "Script documentation."
                @icon("res://hero.svg")
                @tool
                class Inner:
                    pass
                """, diagnostics);
        var result = new FrontendClassSkeletonBuilder().build(FrontendModule.singleUnit("test", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics, data);
        assertTrue(result.diagnostics().isEmpty(), () -> result.diagnostics().asList().toString());
        assertEquals(List.of("icon", "tool"), annotationNames(data.annotationsByAst().get(unit.ast())));
        var relation = result.sourceClassRelations().getFirst();
        assertTrue(relation.topLevelClassDef().isTool());
        assertEquals("res://hero.svg", relation.topLevelClassDef().getAnnotation("icon"));
        assertFalse(relation.innerClassRelations().getFirst().classDef().hasAnnotation("icon"));
    }

    @Test
    void iconsAreExplicitPerScriptAndNeverEnableToolMode() throws Exception {
        var diagnostics = new DiagnosticManager();
        var parser = new GdScriptParserService();
        var parent = parser.parseUnit(Path.of("vfs", "a.gd3"),
                        "@icon('../art/a.svg') class_name Hero\nextends Node\n", diagnostics)
                .withScriptIconResPath("res://actors/hero.gd3");
        var child = parser.parseUnit(Path.of("vfs", "b.gd3"), "class_name Boss\nextends Hero\n", diagnostics);
        var override = parser.parseUnit(Path.of("vfs", "c.gd3"),
                        "@tool\n@icon('b.svg')\nclass_name FinalBoss\nextends Boss\n", diagnostics)
                .withScriptIconResPath("res://bosses/final.gd3");
        var failed = new FrontendSourceUnit(Path.of("vfs", "failed.gd3"), "", parent.ast(), true);
        var data = FrontendAnalysisData.bootstrap();
        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test", List.of(child, override, parent, failed)),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics, data);
        assertTrue(result.diagnostics().isEmpty(), () -> result.diagnostics().asList().toString());
        var classes = topLevelClassDefs(result);
        assertEquals(3, classes.size());
        var hero = findClassByName(classes, "Hero");
        assertFalse(hero.isTool());
        assertEquals("res://art/a.svg", hero.getAnnotation("icon"));
        assertFalse(findClassByName(classes, "Boss").hasAnnotation("icon"));
        assertEquals("res://bosses/b.svg", findClassByName(classes, "FinalBoss").getAnnotation("icon"));
    }

    @Test
    void exportClosesTheScriptHeaderEvenWithoutAFollowingMember() throws Exception {
        var diagnostics = new DiagnosticManager();
        var data = FrontendAnalysisData.bootstrap();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "trailing.gd3"),
                "@export\n@icon(\"res://late.svg\")\n", diagnostics);
        var parsed = diagnostics.snapshot();
        var result = new FrontendClassSkeletonBuilder().build(FrontendModule.singleUnit("test", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics, data);
        var last = unit.ast().statements().getLast();
        assertEquals(List.of("icon"), annotationNames(data.annotationsByAst().get(last)));
        assertFalse(result.sourceClassRelations().getFirst().classDef().hasAnnotation("icon"));
        assertEquals(List.of(DiagnosticCodes.ANNOTATION_INVALID_LEVEL, DiagnosticCodes.ANNOTATION_DANGLING),
                parsed.asList().stream().map(FrontendDiagnostic::category).toList());
        assertEquals(parsed, result.diagnostics());
    }

    @Test
    void buildPreservesExportAndOnreadyPropertyAnnotationsFromLeadingAnnotations() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var classSkeletonBuilder = new FrontendClassSkeletonBuilder();
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "annotated_props.gd"), """
                class_name AnnotatedProps
                extends Node
                
                @export var hp: int = 1
                @onready var target = $Node
                var plain := 3
                """, diagnostics);

        var result = classSkeletonBuilder.build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "AnnotatedProps");
        var hpProperty = findPropertyByName(classDef, "hp");
        var targetProperty = findPropertyByName(classDef, "target");
        var plainProperty = findPropertyByName(classDef, "plain");
        var hpVariable = findVariableByName(unit, "hp");
        var targetVariable = findVariableByName(unit, "target");

        assertEquals(diagnostics.snapshot(), result.diagnostics());
        assertEquals("", hpProperty.getAnnotations().get("export"));
        assertFalse(hpProperty.getAnnotations().containsKey("onready"));
        assertEquals(List.of("export"), annotationNames(analysisData.annotationsByAst().get(hpVariable)));

        assertEquals("", targetProperty.getAnnotations().get("onready"));
        assertFalse(targetProperty.getAnnotations().containsKey("export"));
        assertEquals(List.of("onready"), annotationNames(analysisData.annotationsByAst().get(targetVariable)));

        assertTrue(plainProperty.getAnnotations().isEmpty());
    }

    @Test
    void buildIgnoresRegionAndUnrelatedAnnotationsForPropertyRetention() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var classSkeletonBuilder = new FrontendClassSkeletonBuilder();
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "ignored_annotations.gd"), """
                class_name IgnoredAnnotations
                extends Node
                
                @warning_ignore_start("unused_variable")
                var tmp := 1
                
                @warning_ignore_restore("unused_variable")
                var keep := 2
                
                @rpc("authority")
                func ping(value):
                    pass
                
                var after := 3
                """, diagnostics);

        var result = classSkeletonBuilder.build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "IgnoredAnnotations");

        assertEquals(diagnostics.snapshot(), result.diagnostics());
        assertTrue(findPropertyByName(classDef, "tmp").getAnnotations().isEmpty());
        assertTrue(findPropertyByName(classDef, "keep").getAnnotations().isEmpty());
        assertTrue(findPropertyByName(classDef, "after").getAnnotations().isEmpty());
    }

    @Test
    void buildReportsUnsupportedPropertyAnnotationsButKeepsThemInSharedAnalysisData() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var classSkeletonBuilder = new FrontendClassSkeletonBuilder();
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var path = Path.of("tmp", "unsupported_property_annotation.gd");
        var unit = parserService.parseUnit(path, """
                class_name UnsupportedPropertyAnnotation
                extends Node
                
                @warning_ignore("unused_variable")
                var hp := 1
                """, diagnostics);

        var result = classSkeletonBuilder.build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "UnsupportedPropertyAnnotation");
        var hpProperty = findPropertyByName(classDef, "hp");
        var hpVariable = findVariableByName(unit, "hp");

        assertTrue(hpProperty.getAnnotations().isEmpty());
        assertEquals(List.of("warning_ignore"), annotationNames(analysisData.annotationsByAst().get(hpVariable)));
        assertEquals(diagnostics.snapshot(), result.diagnostics());
        assertEquals(1, result.diagnostics().size());

        var diagnostic = result.diagnostics().getFirst();
        assertEquals(FrontendDiagnosticSeverity.ERROR, diagnostic.severity());
        assertEquals("sema.unsupported_annotation", diagnostic.category());
        assertTrue(diagnostic.message().contains("@warning_ignore"));
        assertTrue(diagnostic.message().contains("hp"));
        assertEquals(
                FrontendDiagnostic.sourcePathText(path),
                diagnostic.sourcePath()
        );
        assertNotNull(diagnostic.range());
    }

    /// A zero-argument `@tool` at the script top marks the whole script: mirroring Godot's
    /// `_prepare_compilation`, the flag propagates to every class compiled from the file, while
    /// only the top-level class records the `tool` class annotation for LIR roundtrip.
    @Test
    void buildMarksToolScriptOnTopLevelAndInnerClasses() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "tool_script.gd"), """
                @tool
                class_name ToolScript
                extends Node
                
                class Inner:
                    var x := 1
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var relation = result.sourceClassRelations().getFirst();
        var topLevel = relation.topLevelClassDef();
        var inner = relation.innerClassRelations().getFirst().classDef();

        assertTrue(topLevel.isTool());
        assertEquals("", topLevel.getAnnotation("tool"));
        assertTrue(inner.isTool());
        assertFalse(inner.hasAnnotation("tool"));
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(unit.ast())));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// Comments and a leading docstring are transparent trivia: a top-level `@tool` written after
    /// them still attaches to the `SourceFile` and marks the script.
    @Test
    void buildMarksToolScriptAfterLeadingCommentAndDocstring() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "tool_after_trivia.gd"), """
                # leading comment
                \"""Script documentation.\"""
                @tool
                class_name TriviaTool
                extends Node
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );

        assertTrue(result.sourceClassRelations().getFirst().topLevelClassDef().isTool());
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(unit.ast())));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// A mixed batch is classified per annotation instead of all-or-nothing: `@tool` before
    /// `@export var hp` still attaches to the `SourceFile` while `@export` attaches to the
    /// property.
    @Test
    void buildSplitsMixedToolAndExportBatch() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "mixed_batch.gd"), """
                @tool
                @export var hp: int
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();
        var hpVariable = findVariableByName(unit, "hp");

        assertTrue(classDef.isTool());
        assertEquals("", findPropertyByName(classDef, "hp").getAnnotations().get("export"));
        assertEquals(List.of("export"), annotationNames(analysisData.annotationsByAst().get(hpVariable)));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// A member-target annotation closes the owner preamble: `@tool` written after `@export` is
    /// no longer script-level, attaches to the member, and must not mark the class. The skeleton
    /// keeps it retention-only without echoing the parser's placement diagnostic.
    @Test
    void buildDoesNotMarkToolWrittenAfterMemberAnnotation() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "tool_after_export.gd"), """
                @export
                @tool
                var hp: int
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();
        var hpVariable = findVariableByName(unit, "hp");

        assertFalse(classDef.isTool());
        assertFalse(classDef.hasAnnotation("tool"));
        assertTrue(analysisData.annotationsByAst().getOrDefault(unit.ast(), List.of()).isEmpty());
        assertEquals(List.of("export", "tool"), annotationNames(analysisData.annotationsByAst().get(hpVariable)));
        assertEquals("", findPropertyByName(classDef, "hp").getAnnotations().get("export"));
        assertFalse(findPropertyByName(classDef, "hp").getAnnotations().containsKey("tool"));
        assertParserAnnotationDiagnostics(unit, parsed, result, invalidLevel("tool", "@tool"));
    }

    /// Class/root-compatible annotations do not close the owner preamble (Godot `parse_program`
    /// parity): `@tool` after `@abstract` or `@warning_ignore` is still script-level.
    @Test
    void buildMarksToolAfterClassRootCompatibleAnnotations() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var abstractUnit = parserService.parseUnit(Path.of("tmp", "abstract_tool.gd"), """
                @abstract
                @tool
                extends Node
                """, diagnostics);
        var warningUnit = parserService.parseUnit(Path.of("tmp", "warning_tool.gd"), """
                @warning_ignore("unused_variable")
                @tool
                extends Node
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(abstractUnit, warningUnit)),
                registry,
                diagnostics,
                analysisData
        );

        for (var relation : result.sourceClassRelations()) {
            assertTrue(relation.topLevelClassDef().isTool(), relation.canonicalName());
        }
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(abstractUnit.ast())));
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(warningUnit.ast())));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// `@tool` on an inner class remains attached to the `ClassDeclaration` for inspection.
    /// Neither class is marked as tool and the builder leaves the placement error to the parser.
    @Test
    void buildKeepsInnerClassToolAsRetentionOnly() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "inner_tool.gd"), """
                class_name InnerTool
                extends Node
                
                class Inner:
                    @tool
                    var x := 1
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var relation = result.sourceClassRelations().getFirst();
        var innerDeclaration = relation.innerClassRelations().getFirst().declaration();

        assertFalse(relation.topLevelClassDef().isTool());
        assertFalse(relation.innerClassRelations().getFirst().classDef().isTool());
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(innerDeclaration)));
        assertEquals("x", relation.innerClassRelations().getFirst().classDef().getProperties().getFirst().getName());
        assertParserAnnotationDiagnostics(unit, parsed, result, invalidLevel("tool", "@tool"));
    }

    /// A trailing `@tool` at the end of a non-empty list anchors on its own `AnnotationStatement`
    /// instead of being dropped or mis-attached to the `SourceFile` / previous statement.
    @Test
    void buildAnchorsTrailingToolOnItsOwnAnnotationStatement() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "trailing_tool.gd"), """
                class_name TrailingTool
                extends Node
                
                var hp := 1
                
                @tool
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();
        var hpVariable = findVariableByName(unit, "hp");
        var trailingAnnotationStatement = unit.ast().statements().stream()
                .filter(dev.superice.gdparser.frontend.ast.AnnotationStatement.class::isInstance)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Trailing annotation statement not found"));

        assertFalse(classDef.isTool());
        assertTrue(analysisData.annotationsByAst().getOrDefault(unit.ast(), List.of()).isEmpty());
        assertTrue(analysisData.annotationsByAst().getOrDefault(hpVariable, List.of()).isEmpty());
        assertEquals(
                List.of("tool"),
                annotationNames(analysisData.annotationsByAst().get(trailingAnnotationStatement))
        );
        assertParserAnnotationDiagnostics(unit, parsed, result, invalidLevel("tool", "@tool"));
        assertSame(trailingAnnotationStatement, unit.parseRecoveries().getFirst().owner());
    }

    /// `@tool` with arguments never marks the script, but a coexisting legal zero-argument `@tool`
    /// still does; the parser reports the malformed annotation.
    @Test
    void buildMarksToolWhenValidAndArgumentCarryingToolCoexist() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "mixed_tool.gd"), """
                @tool
                @tool(1)
                class_name MixedTool
                extends Node
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );

        assertTrue(result.sourceClassRelations().getFirst().topLevelClassDef().isTool());
        assertEquals(2, analysisData.annotationsByAst().get(unit.ast()).size());
        assertEquals(2, result.diagnostics().asList().size());
        assertEquals(2, result.diagnostics().asList().stream().map(FrontendDiagnostic::message).distinct().count());
        assertTrue(result.diagnostics().asList().stream().allMatch(d -> d.category().startsWith("parse.")));
        assertInstanceOf(AnnotationStatement.class, unit.parseRecoveries().getFirst().owner());
        assertTrue(analysisData.skippedSubtreeRoots().containsKey(unit.parseRecoveries().getFirst().owner()));
    }

    /// `@tool` / `@icon` mis-attached to a member are retention-only: no property metadata and no
    /// `sema.unsupported_annotation` (the parser reports each invalid placement).
    @Test
    void buildKeepsToolAndIconOnMemberAsRetentionOnly() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "member_tool_icon.gd"), """
                class_name MemberToolIcon
                extends Node
                
                var a := 0
                @tool
                @icon("res://icon.svg")
                var hp := 1
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();
        var hpVariable = findVariableByName(unit, "hp");

        assertFalse(classDef.isTool());
        assertTrue(findPropertyByName(classDef, "hp").getAnnotations().isEmpty());
        assertEquals(List.of("tool", "icon"), annotationNames(analysisData.annotationsByAst().get(hpVariable)));
        assertParserAnnotationDiagnostics(unit, parsed, result,
                invalidLevel("tool", "@tool"), invalidLevel("icon", "@icon(\"res://icon.svg\")"));
    }

    /// `@tool` with arguments alone never marks the script: the skeleton consumes only the
    /// zero-argument form, and preserves the parser's arity diagnostic.
    @Test
    void buildDoesNotMarkToolWithArgumentsOnly() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "tool_with_args_only.gd"), """
                @tool(1)
                class_name ToolWithArgsOnly
                extends Node
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();

        assertFalse(classDef.isTool());
        assertFalse(classDef.hasAnnotation("tool"));
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(unit.ast())));
        assertParserAnnotationDiagnostics(unit, parsed, result, new ExpectedAnnotationRecovery(
                "tool", "@tool(1)", DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN, "requires at most 0 arguments"));
    }

    /// When a list contains only `@export` + `@tool`, the member-target `@export` closes the
    /// preamble during the list-end flush, so `@tool` anchors on its own `AnnotationStatement`
    /// instead of the `SourceFile` (which would wrongly mark the script).
    @Test
    void buildAnchorsToolAfterExportAtListEndOnOwnStatement() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "export_then_tool_only.gd"), """
                @export
                @tool
                """, diagnostics);
        var parsed = diagnostics.snapshot();

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = result.sourceClassRelations().getFirst().topLevelClassDef();
        var statements = unit.ast().statements();

        assertFalse(classDef.isTool());
        assertFalse(classDef.hasAnnotation("tool"));
        assertTrue(analysisData.annotationsByAst().getOrDefault(unit.ast(), List.of()).isEmpty());
        assertEquals(2, statements.size());
        assertEquals(List.of("export"), annotationNames(analysisData.annotationsByAst().get(statements.get(0))));
        assertEquals(List.of("tool"), annotationNames(analysisData.annotationsByAst().get(statements.get(1))));
        assertParserAnnotationDiagnostics(unit, parsed, result, invalidLevel("tool", "@tool"),
                new ExpectedAnnotationRecovery("export", "@export", DiagnosticCodes.ANNOTATION_DANGLING,
                        "does not precede a valid target"));
        assertSame(statements.get(1), unit.parseRecoveries().getFirst().owner());
        assertSame(statements.get(0), unit.parseRecoveries().getLast().owner());
    }

    /// Well-formed export variants map to their Godot hint_string metadata during skeleton build.
    @Test
    void buildWritesExportVariantHintStringMetadata() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "export_variants.gd"), """
                class_name ExportVariants
                extends Node
                
                @export_range(0, 20, 0.5) var speed: float
                @export_enum("A", 'B') var choice: String
                @export_range(0, 1) var undetermined
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "ExportVariants");

        assertEquals("0,20,0.5", findPropertyByName(classDef, "speed").getAnnotations().get("export_range"));
        assertEquals("A,B", findPropertyByName(classDef, "choice").getAnnotations().get("export_enum"));
        // Undetermined Variant keeps its declared type and the hint_string only joins the
        // explicitly written arguments (no materialized default step).
        var undetermined = findPropertyByName(classDef, "undetermined");
        assertEquals("0,1", undetermined.getAnnotations().get("export_range"));
        assertEquals("Variant", undetermined.getType().getTypeName());
        assertTrue(result.diagnostics().isEmpty());
    }

    /// Bare `@export` on a script-enum-typed property earns the generated `Name:value`
    /// hint_string (Godot ENUM export parity): member names render through the Godot
    /// `capitalize` rules and keep their evaluated integer values in declaration order.
    @Test
    void buildGeneratesEnumHintStringForBareExportOnEnumTypedProperty() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "enum_export_props.gd"), """
                class_name EnumExportProps
                extends Node
                
                enum State { IDLE, JUMP = 5 }
                enum Direction { MOVE_LEFT, MOVE_RIGHT = 4 }
                enum Signed { NEG = -1, ZERO }
                
                @export var current: State
                @export var heading: Direction
                @export var flag: Signed
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "EnumExportProps");
        var current = findPropertyByName(classDef, "current");
        var heading = findPropertyByName(classDef, "heading");

        assertEquals("Idle:0,Jump:5", current.getAnnotations().get("export"));
        assertEquals("int", current.getType().getTypeName());
        // The hint rides the honest bare-export key only — no `export_enum` is synthesized.
        assertFalse(current.getAnnotations().containsKey("export_enum"));
        assertEquals("Move Left:0,Move Right:4", heading.getAnnotations().get("export"));
        // Negative member values keep their sign in the hint_string.
        assertEquals("Neg:-1,Zero:0", findPropertyByName(classDef, "flag").getAnnotations().get("export"));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// The generated hint never leaks outside the bare-export + enum-type shape: plain int keeps
    /// the empty encoding, and a failed enum publishes no type-meta so the Variant fallback
    /// stays hint-free while its existing diagnostics remain untouched.
    @Test
    void buildKeepsBareExportEncodingForNonEnumOrFailedEnumTypes() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "enum_export_negative.gd"), """
                class_name EnumExportNegative
                extends Node
                
                enum Broken { A = SOME_UNDEFINED }
                
                @export var plain: int
                @export var fallback: Broken
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "EnumExportNegative");
        var fallback = findPropertyByName(classDef, "fallback");

        assertEquals("", findPropertyByName(classDef, "plain").getAnnotations().get("export"));
        assertEquals("", fallback.getAnnotations().get("export"));
        assertEquals("Variant", fallback.getType().getTypeName());
        assertFalse(result.diagnostics().isEmpty());
    }

    /// Declared-type shapes that never name a `GDCC_ENUM` type-meta keep the empty bare-export
    /// encoding: `:=` inference, `Array[State]` containers, and qualified `Other.State` type
    /// annotations (cross-class type annotation is not in the enum support surface — only
    /// value-side access is — so the property falls back to Variant with its usual warning).
    @Test
    void buildKeepsBareExportEncodingForNonEnumDeclaredTypeShapes() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "enum_export_shapes.gd"), """
                class_name EnumExportShapes
                extends Node
                
                enum State { IDLE }
                
                class Other:
                    enum Inner { A }
                
                @export var inferred := State.IDLE
                @export var many: Array[State]
                @export var qualified: Other.Inner
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "EnumExportShapes");
        var many = findPropertyByName(classDef, "many");
        var qualified = findPropertyByName(classDef, "qualified");

        assertEquals("", findPropertyByName(classDef, "inferred").getAnnotations().get("export"));
        assertEquals("", many.getAnnotations().get("export"));
        assertEquals("Array[int]", many.getType().getTypeName());
        assertEquals("", qualified.getAnnotations().get("export"));
        assertEquals("Variant", qualified.getType().getTypeName());
    }

    /// Explicit export variants keep owning their metadata on enum-typed properties, and a bare
    /// `@export` stacked next to a variant does not receive the generated enum hint.
    @Test
    void buildLeavesExplicitExportVariantsUntouchedOnEnumTypedProperty() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "enum_export_variants.gd"), """
                class_name EnumExportVariants
                extends Node
                
                enum State { IDLE, JUMP = 5 }
                
                @export_range(0, 10) var ranged: State
                @export_enum("A", "B") var named: State
                @export @export_range(0, 10) var stacked: State
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "EnumExportVariants");
        var stacked = findPropertyByName(classDef, "stacked");

        var ranged = findPropertyByName(classDef, "ranged");
        assertEquals("0,10", ranged.getAnnotations().get("export_range"));
        assertFalse(ranged.getAnnotations().containsKey("export"));
        assertEquals("A,B", findPropertyByName(classDef, "named").getAnnotations().get("export_enum"));
        assertEquals("", stacked.getAnnotations().get("export"));
        assertEquals("0,10", stacked.getAnnotations().get("export_range"));
        assertTrue(result.diagnostics().isEmpty());
    }

    /// Malformed export arguments stay retention-only during skeleton build: no metadata, no
    /// diagnostic (the usage analyzer owns argument diagnostics).
    @Test
    void buildRetainsMalformedExportArgumentsWithoutDiagnostics() throws Exception {
        var parserService = new GdScriptParserService();
        var registry = new ClassRegistry(ExtensionApiLoader.loadDefault());
        var diagnostics = new DiagnosticManager();
        var analysisData = FrontendAnalysisData.bootstrap();
        var unit = parserService.parseUnit(Path.of("tmp", "malformed_export.gd"), """
                class_name MalformedExport
                extends Node
                
                @export_range(0)
                var speed: float
                """, diagnostics);

        var result = new FrontendClassSkeletonBuilder().build(
                new FrontendModule("test_module", List.of(unit)),
                registry,
                diagnostics,
                analysisData
        );
        var classDef = findClassByName(topLevelClassDefs(result), "MalformedExport");
        var speedVariable = findVariableByName(unit, "speed");

        assertTrue(findPropertyByName(classDef, "speed").getAnnotations().isEmpty());
        assertEquals(List.of("export_range"), annotationNames(analysisData.annotationsByAst().get(speedVariable)));
        assertTrue(result.diagnostics().isEmpty());
    }

    @Test
    void missingToolCloserDoesNotTurnAnEmptyRecoveredArgumentListIntoToolMetadata() throws Exception {
        var diagnostics = new DiagnosticManager();
        var unit = new GdScriptParserService().parseUnit(Path.of("tmp", "recovered_tool.gd"), """
                @tool(
                func ping():
                    pass
                """, diagnostics);
        var expected = diagnostics.snapshot().asList();
        assertEquals(1, expected.size());
        assertEquals(DiagnosticCodes.MISSING_CLOSER_ANNOTATION, expected.getFirst().category());
        var annotation = assertInstanceOf(AnnotationStatement.class, unit.parseRecoveries().getFirst().owner());
        assertTrue(annotation.arguments().isEmpty());
        var data = FrontendAnalysisData.bootstrap();
        var result = new FrontendClassSkeletonBuilder().build(
                FrontendModule.singleUnit("test", unit),
                new ClassRegistry(ExtensionApiLoader.loadDefault()), diagnostics, data);
        assertFalse(result.sourceClassRelations().getFirst().classDef().isTool());
        assertTrue(data.skippedSubtreeRoots().containsKey(annotation));
        assertEquals(expected, diagnostics.snapshot().asList());
    }

    private static ExpectedAnnotationRecovery invalidLevel(String name, String text) {
        return new ExpectedAnnotationRecovery(name, text, DiagnosticCodes.ANNOTATION_INVALID_LEVEL,
                "must be at the top of the script");
    }

    private static void assertParserAnnotationDiagnostics(
            FrontendSourceUnit unit,
            DiagnosticSnapshot parsed,
            FrontendModuleSkeleton result,
            ExpectedAnnotationRecovery... expectedRecoveries
    ) {
        assertEquals(parsed, result.diagnostics());
        assertEquals(expectedRecoveries.length, parsed.size());
        assertEquals(expectedRecoveries.length, unit.parseRecoveries().size());
        for (var index = 0; index < expectedRecoveries.length; index++) {
            var expected = expectedRecoveries[index];
            var recovery = unit.parseRecoveries().get(index);
            var annotation = assertInstanceOf(AnnotationStatement.class, recovery.owner());
            var range = FrontendRange.fromAstRange(annotation.range());
            assertEquals(expected.name(), annotation.name());
            assertEquals(expected.text(), unit.source().substring(range.startByte(), range.endByte()));
            assertEquals("annotation.target", recovery.facet());
            assertEquals(expected.code(), recovery.code());
            assertEquals(range, recovery.range());
            assertTrue(recovery.message().contains(expected.messageFragment()));
            assertEquals(FrontendDiagnostic.error(expected.code(), recovery.message(),
                    FrontendDiagnostic.sourcePathText(unit.path()), range), parsed.asList().get(index));
        }
    }

    private record ExpectedAnnotationRecovery(String name, String text, String code, String messageFragment) {
    }

    private LirClassDef findClassByName(List<LirClassDef> classDefs, String className) {
        return classDefs.stream()
                .filter(classDef -> classDef.getName().equals(className))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Class not found: " + className));
    }

    private List<LirClassDef> topLevelClassDefs(FrontendModuleSkeleton result) {
        return result.sourceClassRelations().stream()
                .map(FrontendSourceClassRelation::topLevelClassDef)
                .toList();
    }

    private LirPropertyDef findPropertyByName(LirClassDef classDef, String propertyName) {
        return classDef.getProperties().stream()
                .filter(propertyDef -> propertyDef.getName().equals(propertyName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Property not found: " + propertyName));
    }

    private VariableDeclaration findVariableByName(FrontendSourceUnit unit, String variableName) {
        return unit.ast().statements().stream()
                .filter(VariableDeclaration.class::isInstance)
                .map(VariableDeclaration.class::cast)
                .filter(variableDeclaration -> variableDeclaration.name().equals(variableName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Variable not found: " + variableName));
    }

    private List<String> annotationNames(@Nullable List<FrontendGdAnnotation> annotations) {
        assertNotNull(annotations);
        return annotations.stream().map(FrontendGdAnnotation::name).toList();
    }
}
