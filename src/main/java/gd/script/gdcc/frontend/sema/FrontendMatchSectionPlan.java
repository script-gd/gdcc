package gd.script.gdcc.frontend.sema;

import dev.superice.gdparser.frontend.ast.MatchSection;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// Structural classification of one match section (pattern list + optional guard + body).
///
/// Patterns keep source order; the comma-separated pattern list is OR-semantics at runtime but the
/// plan records each pattern separately instead of merging them.
///
/// @param section  the `MatchSection` AST node; scope and diagnostic anchor identity. Its
///                 `patterns/guard/body` share one `BlockScope(MATCH_SECTION_BODY)` object
/// @param patterns per-pattern plans in source order
/// @param hasGuard whether the section has a `when` guard expression
public record FrontendMatchSectionPlan(
        @NotNull MatchSection section,
        @NotNull List<FrontendMatchPatternPlan> patterns,
        boolean hasGuard
) {
    public FrontendMatchSectionPlan {
        Objects.requireNonNull(section, "section must not be null");
        patterns = List.copyOf(Objects.requireNonNull(patterns, "patterns must not be null"));
    }

    /// Only a top-level wildcard or binding matches every subject. A failing guard still
    /// continues to the next section, but never to another pattern in this section.
    public boolean isUnconditionalCatchAll() {
        return !hasGuard && firstCatchAllIndex() >= 0;
    }

    /// The complete list stays available for semantic checks, including unreachable patterns.
    public @NotNull List<FrontendMatchPatternPlan> reachablePatterns() {
        var index = firstCatchAllIndex();
        return index < 0 ? patterns : patterns.subList(0, index + 1);
    }

    private int firstCatchAllIndex() {
        for (var i = 0; i < patterns.size(); i++) {
            var route = patterns.get(i).route();
            if (route == FrontendMatchPatternRoute.WILDCARD || route == FrontendMatchPatternRoute.BINDING) {
                return i;
            }
        }
        return -1;
    }
}
