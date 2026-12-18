package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static java.util.Objects.requireNonNull;

/// Materializes a `godot_Callable` for a compile-time known function with no instance receiver.
///
/// Utility names use an empty owner. GDCC/engine static names require a class owner.
/// The result is a destroyable builtin value created through `godot_callable_custom_create2`.
///
/// @param <P>          the instruction phase
/// @param result       the destination for the result, if present
/// @param kind         the callable dispatch kind
/// @param ownerName    the callable owner, empty for a utility
/// @param callableName the callable name
public record ConstructStandaloneCallableInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull StandaloneCallableKind kind,
        @NotNull String ownerName,
        @NotNull String callableName
) implements ConstructionInstruction<P>, HirInstruction<P> {

    public ConstructStandaloneCallableInsn {
        requireNonNull(kind, "kind must not be null");
        // HIR requires a definition; only LIR permits an absent destination.
        var hir = result instanceof HirDef;
        callableName = hir ? StringUtil.requireUnicodeNonBlank(callableName, "callableName")
                : StringUtil.requireNonBlank(callableName, "callableName");
        if (kind == StandaloneCallableKind.UTILITY) {
            if (!hir && ownerName.isBlank()) {
                ownerName = "";
            }
            if (!ownerName.isEmpty()) {
                throw new IllegalArgumentException(
                        "construct_standalone_callable utility owner must be empty, got '" + ownerName + "'"
                );
            }
        } else if (hir ? StringUtil.isUnicodeBlank(ownerName) : ownerName.isBlank()) {
            throw new IllegalArgumentException(
                    "construct_standalone_callable " + kind.token() + " owner must not be blank"
            );
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_STANDALONE_CALLABLE;
    }

    public static ConstructStandaloneCallableInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull StandaloneCallableKind kind,
            @NotNull String ownerName,
            @NotNull String callableName
    ) {
        return new ConstructStandaloneCallableInsn<>(
                LirSlot.ofNullableId(resultId),
                kind,
                ownerName,
                callableName
        );
    }
}
