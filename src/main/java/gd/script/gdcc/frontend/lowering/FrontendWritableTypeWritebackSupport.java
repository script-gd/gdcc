package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdCompilerType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdPrimitiveType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// Shared truth source for which statically known carrier families still need reverse writeback.
///
/// The contract comes from `doc/gdcc_type_system.md` and is consumed by assignment lowering,
/// mutating-receiver writeback, and runtime-gated routes:
/// - shared/reference carriers (`Array`, `Dictionary`, `Object`, primitive slots) do not write back
/// - value-semantic builtin carriers do write back
/// - `Variant` currently returns `true` here because the static shortcut only skips families already
///   proven shared; the runtime helper refines the unknown branch later
///
/// Packed arrays share identity except when a known engine property returns a detached copy.
/// In that case a subscript assignment persists the copy; a method call does not.
public final class FrontendWritableTypeWritebackSupport {
    /// Which writable route is asking for a reverse-commit decision. The family matrix alone cannot
    /// answer for Packed*Array anymore, so every call site must declare its route.
    public enum WritebackRouteProvenance {
        /// Bare direct-slot root: terminal snapshot commit, and whether a written parameter needs
        /// its own copy. Packed snapshot temps are Variant holder copies sharing identity with the
        /// source slot, so a post-call self-assign would be redundant.
        DIRECT_SLOT,
        /// Bare static property route: whether the terminal leaf must be promoted into a commit
        /// step. Packed static storage shares identity with the loaded value, so no promotion is
        /// needed.
        STATIC_PROPERTY,
        /// Engine getters return detached Packed copies. Method calls discard them,
        /// whereas assignments to known engine properties use {@link #GENERIC}.
        ENGINE_PROPERTY_CALL,
        /// Shared storage must not be rebound to an old snapshot after RHS side effects.
        SCRIPT_PROPERTY,
        CONTAINER_ELEMENT,
        DYNAMIC_PROPERTY,
        /// Assignment to a statically identified engine property, e.g. poly.polygon[0].
        GENERIC
    }

    private FrontendWritableTypeWritebackSupport() {
    }

    public static boolean requiresReverseCommitForCarrierType(
            @NotNull GdType carrierType,
            @NotNull WritebackRouteProvenance provenance
    ) {
        Objects.requireNonNull(provenance, "provenance must not be null");
        return switch (Objects.requireNonNull(carrierType, "carrierType must not be null")) {
            case GdCompilerType _ -> throw new IllegalArgumentException(
                    "compiler-only type leaked into frontend writeback analysis: " + carrierType.getTypeName()
            );
            // Packed*Array must be answered before the shared-family rule: it is Variant-backed
            // (identity-shared), so whether it writes back depends on the route.
            case GdPackedArrayType _ -> provenance == WritebackRouteProvenance.GENERIC;
            case GdPrimitiveType _, GdObjectType _, GdArrayType _, GdDictionaryType _ -> false;
            default -> true;
        };
    }

    /// Whether a mutating call on a bare direct-slot receiver that stayed on the temp-snapshot
    /// surface still needs the terminal `DIRECT_SLOT` commit step. This publishing decision is
    /// deliberately narrower than the family matrix: Packed*Array is the sole exemption because
    /// its snapshot shares identity with the source slot, while every other family gets the
    /// step (a redundant self-assign for shared carriers).
    public static boolean requiresDirectSlotSnapshotCommit(@NotNull GdType carrierType) {
        return switch (Objects.requireNonNull(carrierType, "carrierType must not be null")) {
            case GdCompilerType _ -> throw new IllegalArgumentException(
                    "compiler-only type leaked into frontend writeback analysis: " + carrierType.getTypeName()
            );
            case GdPackedArrayType _ -> false;
            default -> true;
        };
    }
}
