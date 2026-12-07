package gd.script.gdcc.type;

import gd.script.gdcc.scope.ParameterDef;
import gd.script.gdcc.scope.SignalDef;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/// Immutable value-side representation of a GDScript signal binding.
///
/// The type intentionally carries only the stable signature surface that shared scope lookup can
/// expose safely today:
/// - the ordered parameter types accepted by the signal
///
/// The owning declaration stays on `ScopeValue.declaration()` as a `SignalDef`, which keeps this
/// type object lightweight while still allowing callers to recover richer metadata when needed.
public record GdSignalType(
        @NotNull List<@NotNull GdType> parameterTypes
) implements GdMetaType {
    public GdSignalType {
        Objects.requireNonNull(parameterTypes, "parameterTypes");
        parameterTypes = List.copyOf(parameterTypes);
    }

    public GdSignalType() {
        this(List.of());
    }

    /// Builds a stable signal type view directly from signal metadata.
    public static @NotNull GdSignalType from(@NotNull SignalDef signal) {
        return from(signal, ParameterDef::getType);
    }

    /// Projects the ordered parameter types using a caller-supplied metadata decoder.
    public static @NotNull GdSignalType from(
            @NotNull SignalDef signal, @NotNull Function<ParameterDef, GdType> readParameterType) {
        Objects.requireNonNull(signal, "signal");
        return new GdSignalType(signal.getParameters().stream()
                .map(readParameterType)
                .toList());
    }

    @Override
    public @NotNull String getTypeName() {
        return "Signal";
    }

    @Override
    public boolean isNullable() {
        return false;
    }

    @Override
    public @NotNull GdExtensionTypeEnum getGdExtensionType() {
        return GdExtensionTypeEnum.SIGNAL;
    }
}
