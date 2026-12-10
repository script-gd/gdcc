package gd.script.gdcc.hir;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/// A signal declaration owned by its containing class.
///
/// @param name        the member name
/// @param annotations the direct annotations in declaration order
/// @param parameters  the named signal parameters in signature order
public record HirSignal(
        @NotNull String name,
        @NotNull List<HirAnnotation> annotations,
        @NotNull List<HirSignalParameter> parameters
) {
    public HirSignal {
        annotations = List.copyOf(annotations);
        parameters = List.copyOf(parameters);
    }
}
