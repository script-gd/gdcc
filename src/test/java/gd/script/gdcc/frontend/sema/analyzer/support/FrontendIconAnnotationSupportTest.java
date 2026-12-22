package gd.script.gdcc.frontend.sema.analyzer.support;

import dev.superice.gdparser.frontend.ast.LiteralExpression;
import dev.superice.gdparser.frontend.ast.Point;
import dev.superice.gdparser.frontend.ast.Range;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.parse.GdScriptParserService;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendIconAnnotationSupport.Evaluation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.List;

import static gd.script.gdcc.frontend.sema.analyzer.support.FrontendIconAnnotationSupport.evaluate;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class FrontendIconAnnotationSupportTest {
    private static final Range RANGE = new Range(0, 0, new Point(0, 0), new Point(0, 0));

    private static List<Arguments> paths() {
        return List.of(
                arguments("res://actors/hero.gd3", "\"../art/./hero.svg\"", "res://art/hero.svg"),
                arguments("res://hero.gd3", "r\"art\\hero.svg\"", "res://art/hero.svg"),
                arguments("res://a/b.gd3", "\"res://ui//角色 & 1.svg\"", "res://ui/角色 & 1.svg"),
                arguments("res://a/b.gd3", "\"\\\\u.svg\"", "\\u.svg"),
                arguments("res://a/b.gd3", "'../../x'", "res://../x"),
                arguments("res://a/b.gd3", "'x'", "res://a/x"),
                arguments("res://b/c/../b.gd3", "'x'", "res://b/x"),
                arguments("res://a/b.gd3", "''' x '''", "res://a/ x "),
                arguments("res://a/b.gd3", "\"\\u0061\\\"\\U01F600.svg\"", "res://a/a\"😀.svg"),
                arguments(null, "'uid://abc'", "uid://abc"),
                arguments(null, "'user://a/./b/../c'", "user://a/c"),
                arguments(null, "'D:/a//b/../c'", "D:/a/c"),
                arguments(null, "r'C:\\dir\\x'", "C:/dir/x"),
                arguments(null, "'//host/share/./x'", "//host/share/x"),
                arguments(null, "r'\\\\host\\share\\x'", "\\\\host/share/x"),
                arguments(null, "'/x/../../y'", "/../y")
        );
    }

    @ParameterizedTest
    @MethodSource("paths")
    void resolvesGodotPathsWithoutConsultingTheHost(String script, String lexeme, String expected) {
        assertEquals(new Evaluation.Resolved(expected), evaluate(List.of(literal(lexeme)), script));
    }

    @Test
    void onlyUsableResourceLabelsCanResolveRelativeIcons() {
        for (var label : List.of("", "res://", "res://dir/", "res://dir\\", "res://dir/.", "res://dir/..",
                "res://../file.gd", "res://x/../../file.gd", "res://a\0/file.gd", "res://\ud800/file.gd",
                "user://file.gd", "/src/file.gd", "vfs/module/file.gd")) {
            assertInstanceOf(Evaluation.WithoutBase.class, evaluate(List.of(literal("'x'")), label), label);
            assertEquals(new Evaluation.Resolved("res://x"), evaluate(List.of(literal("'res://x'")), label));
        }
        assertInstanceOf(Evaluation.WithoutBase.class, evaluate(List.of(literal("'x'")), null));
    }

    @Test
    void rejectsUnrepresentableValuesBeforeCheckingTheBaseOrSimplifying() {
        for (var lexeme : List.of("''", "'bad\\q'", "'unterminated", "'\\u0000x'", "'x\\a'", "'\udfff'",
                "'res://\uffff/../x'", "'res://\ufffe'", "'res://\ud800x'")) {
            assertInstanceOf(Evaluation.Invalid.class, evaluate(List.of(literal(lexeme)), null), lexeme);
        }
        assertInstanceOf(Evaluation.Invalid.class, evaluate(List.of(), null));
        assertInstanceOf(Evaluation.Invalid.class, evaluate(List.of(literal("'x'"), literal("'y'")), null));
        assertInstanceOf(Evaluation.Invalid.class,
                evaluate(List.of(new LiteralExpression("string_name", "&'x'", RANGE)), null));
    }

    @Test
    void attachingScriptIconResPathPreservesParserIdentityAndOldConstructorDefaults() {
        var parsed = new GdScriptParserService().parseUnit(Path.of("vfs", "m", "a.gd3"), "@icon(1)\n",
                new DiagnosticManager());
        var labeled = parsed.withScriptIconResPath("res://actors/a.gd3");
        assertNull(parsed.scriptIconResPath());
        assertEquals("res://actors/a.gd3", labeled.scriptIconResPath());
        assertSame(parsed.ast(), labeled.ast());
        assertSame(parsed.parseRecoveries().getFirst(), labeled.parseRecoveries().getFirst());
        assertEquals(parsed.path(), labeled.path());
        assertNull(labeled.withScriptIconResPath("/tmp/a.gd3").scriptIconResPath());
        var failed = new FrontendSourceUnit(parsed.path(), "", parsed.ast(), true);
        assertTrue(failed.withScriptIconResPath("res://a.gd3").parseFailed());
        var legacy = new FrontendSourceUnit(parsed.path(), parsed.source(), parsed.ast());
        assertEquals(new Evaluation.Resolved("uid://abc"),
                evaluate(List.of(literal("'uid://abc'")), legacy.scriptIconResPath()));
    }

    private static LiteralExpression literal(String lexeme) {
        return new LiteralExpression("string", lexeme, RANGE);
    }
}
