package gd.script.gdcc.frontend.sema.analyzer.support;

import dev.superice.gdparser.frontend.ast.Parameter;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import gd.script.gdcc.frontend.sema.FrontendAnalysisData;
import gd.script.gdcc.frontend.sema.FrontendPropertyAccessorBinding;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/// Inline suites have no function declaration or type annotations of their own. Preserve the
/// parser's parameter identity for scope and slot lookups, and take types from the skeleton.
public final class FrontendInlineAccessorSupport {
    private FrontendInlineAccessorSupport() {
    }

    public static @NotNull List<Parameter> parameters(@NotNull PropertyBlockAccessor accessor) {
        return accessor.parameter() == null ? List.of() : List.of(accessor.parameter());
    }

    public static @NotNull FrontendPropertyAccessorBinding requireBinding(
            @NotNull FrontendAnalysisData data,
            @NotNull PropertyBlockAccessor accessor
    ) {
        return Objects.requireNonNull(data.propertyAccessor(accessor), "Inline accessor has no skeleton binding");
    }

    public static @NotNull String description(@NotNull PropertyBlockAccessor accessor) {
        return switch (accessor.kind()) {
            case GET -> "inline getter";
            case SET -> "inline setter";
        };
    }
}
