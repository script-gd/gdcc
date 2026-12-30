package gd.script.gdcc.frontend.lowering;

import gd.script.gdcc.frontend.sema.FrontendBindingKind;
import gd.script.gdcc.frontend.sema.FrontendMemberResolutionStatus;
import gd.script.gdcc.frontend.sema.FrontendReceiverKind;
import gd.script.gdcc.frontend.sema.FrontendResolvedMember;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.scope.ScopeOwnerKind;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdStringNameType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVectorType;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// Shared truth source for frontend subscript access families.
///
/// CFG publication, writable-route payload freezing, and body-lowering instruction emission must all
/// agree on whether one subscript route is `INDEXED`, `NAMED`, `KEYED`, or fully generic. Keeping
/// that choice here prevents the builder and body pass from slowly drifting into separate heuristics.
public final class FrontendSubscriptAccessSupport {
    private FrontendSubscriptAccessSupport() {
    }

    public static @NotNull AccessKind determineAccessKind(
            @NotNull GdType receiverType,
            @NotNull GdType keyType
    ) {
        Objects.requireNonNull(receiverType, "receiverType must not be null");
        Objects.requireNonNull(keyType, "keyType must not be null");
        if (keyType instanceof GdIntType && supportsIndexedSubscript(receiverType)) {
            return AccessKind.INDEXED;
        }
        if (keyType instanceof GdStringNameType && supportsNamedSubscript(receiverType)) {
            return AccessKind.NAMED;
        }
        if (!(keyType instanceof GdVariantType) && supportsKeyedSubscript(receiverType)) {
            return AccessKind.KEYED;
        }
        return AccessKind.GENERIC;
    }

    private static boolean supportsKeyedSubscript(@NotNull GdType receiverType) {
        return receiverType instanceof GdVariantType
                || receiverType instanceof GdDictionaryType
                || receiverType instanceof GdObjectType;
    }

    private static boolean supportsNamedSubscript(@NotNull GdType receiverType) {
        return receiverType instanceof GdVariantType
                || receiverType instanceof GdDictionaryType
                || receiverType instanceof GdObjectType
                || receiverType instanceof GdStringType
                || receiverType instanceof GdVectorType;
    }

    private static boolean supportsIndexedSubscript(@NotNull GdType receiverType) {
        return receiverType instanceof GdVariantType
                || receiverType instanceof GdArrayType
                || receiverType instanceof GdDictionaryType
                || receiverType instanceof GdStringType
                || receiverType instanceof GdVectorType
                || receiverType instanceof GdPackedArrayType;
    }

    /// A statically resolved script property must use property instructions even if its
    /// declared type is Variant. Otherwise a failed setter conversion during writeback
    /// would only exit the engine's adapter. The index operation still uses the value type.
    public static boolean isResolvedTypedInstanceContainerMember(@NotNull FrontendResolvedMember containerMember) {
        Objects.requireNonNull(containerMember, "containerMember must not be null");
        return containerMember.status() == FrontendMemberResolutionStatus.RESOLVED
                && containerMember.bindingKind() == FrontendBindingKind.PROPERTY
                && containerMember.receiverKind() == FrontendReceiverKind.INSTANCE
                && containerMember.ownerKind() == ScopeOwnerKind.GDCC
                && containerMember.declarationSite() instanceof PropertyDef propertyDef
                && !propertyDef.isStatic()
                && containerMember.resultType() != null;
    }

    /// Dynamic receivers and engine properties use named Variant access; static containers
    /// have their own storage route.
    public static boolean usesVariantNamedContainer(@Nullable FrontendResolvedMember member) {
        return member == null || member.bindingKind() == FrontendBindingKind.PROPERTY
                && !(member.declarationSite() instanceof PropertyDef property && property.isStatic())
                && !isResolvedTypedInstanceContainerMember(member);
    }

    public enum AccessKind {
        GENERIC,
        KEYED,
        NAMED,
        INDEXED
    }
}
