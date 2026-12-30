package gd.script.gdcc.frontend.sema;

import dev.superice.gdparser.frontend.ast.PropertyAccessor;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirPropertyDef;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// One direction of a property as implemented by a particular callable. An override keeps the
/// original property and accessor AST but has its own function and declaration origin.
///
/// @param accessor original getter or setter syntax, including its direction
/// @param property storage owned by the declaring class
/// @param function actual implementation, including the detached shell for an inline body
public record FrontendPropertyAccessorBinding(
        @NotNull PropertyAccessor accessor,
        @NotNull LirPropertyDef property,
        @NotNull LirFunctionDef function
) {
    public FrontendPropertyAccessorBinding {
        Objects.requireNonNull(accessor, "accessor");
        Objects.requireNonNull(property, "property");
        Objects.requireNonNull(function, "function");
    }
}
