package gd.script.gdcc.frontend.sema.analyzer.support;

import dev.superice.gdparser.frontend.ast.Expression;
import dev.superice.gdparser.frontend.ast.LiteralExpression;
import gd.script.gdcc.util.GodotPathUtil;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Shared by class publication and diagnostics. A missing resource base is recoverable;
/// malformed input must never become a warning merely because the caller omitted the label.
public final class FrontendIconAnnotationSupport {
    private FrontendIconAnnotationSupport() {
    }

    public sealed interface Evaluation {
        record Resolved(@NotNull String path) implements Evaluation {
        }

        record WithoutBase() implements Evaluation {
        }

        record Invalid(@NotNull String reason) implements Evaluation {
        }
    }

    public static @NotNull Evaluation evaluate(@NotNull List<Expression> arguments, @Nullable String scriptIconResPath) {
        if (arguments.size() != 1 || !(arguments.getFirst() instanceof LiteralExpression literal)
                || !literal.kind().equals("string")) {
            return new Evaluation.Invalid("@icon requires exactly one String literal");
        }
        String path;
        try {
            path = StringUtil.decodeGdStringLexeme(literal.sourceText());
        } catch (IllegalArgumentException _) {
            return new Evaluation.Invalid("@icon requires a valid String literal");
        }
        if (!GodotPathUtil.isTransportable(path)) {
            return new Evaluation.Invalid("@icon requires a non-empty path representable in XML and UTF-8 without NUL");
        }
        if (!GodotPathUtil.isAbsolute(path)) {
            var directory = GodotPathUtil.scriptDirectory(scriptIconResPath);
            if (directory == null) {
                return new Evaluation.WithoutBase();
            }
            path = directory + path;
        }
        var resolved = GodotPathUtil.simplify(path);
        if (!GodotPathUtil.isAbsolute(resolved)) {
            return new Evaluation.Invalid("@icon did not resolve to an absolute path");
        }
        return new Evaluation.Resolved(resolved);
    }
}
