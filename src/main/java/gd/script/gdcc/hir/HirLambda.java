package gd.script.gdcc.hir;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// The presence of this descriptor marks a lambda, even without captures or metadata.
///
/// @param captures the ordered fields supplied by a closure before its explicit arguments
/// @param meta     the original hot-reload identity, if available
public record HirLambda(@NotNull List<HirCapture> captures, @Nullable HirLambdaMeta meta) {
    public HirLambda {
        captures = List.copyOf(captures);
    }
}
