package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdExtensionTypeEnum;
import gd.script.gdcc.type.GdFloatVectorType;
import gd.script.gdcc.type.GdNilType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedVectorArrayType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.util.type.TypedContainerAbiSupport;
import org.jetbrains.annotations.Nullable;

import static gd.script.gdcc.hir.verify.HirTypeInstructionVerifier.hasKnownObjectChain;
import static gd.script.gdcc.util.type.TypedContainerAbiSupport.LeafSupport.ALLOWED;

/// Describes the Variant materialization routes for already validated HIR value types.
final class HirVariantTypeSupport {
    private HirVariantTypeSupport() {
    }

    /// Tests for a supported ordinary payload declaration, not a runtime match for that declaration.
    /// Variant is passed directly rather than packed or unpacked. Nil has dedicated canonical storage.
    static boolean supportsPayload(GdType type, HirInstructionFacts facts) {
        return switch (type) {
            case GdVariantType _ -> false;
            case GdNilType _ -> true;
            case GdObjectType object -> hasKnownObjectChain(object, facts);
            case GdArrayType _, GdDictionaryType _ -> supportsContainer(type, facts);
            default -> extensionType(type) != null;
        };
    }

    static boolean supportsContainer(GdType type, HirInstructionFacts facts) {
        return switch (type) {
            case GdArrayType array -> array.isGenericArray()
                    || TypedContainerAbiSupport.classifyArrayElementLeafWithObjectFacts(
                    array.getValueType(), object -> hasKnownObjectChain(object, facts)) == ALLOWED;
            case GdDictionaryType dictionary -> dictionary.isGenericDictionary()
                    || (TypedContainerAbiSupport.classifyDictionarySideLeafWithObjectFacts(
                    dictionary.getKeyType(), object -> hasKnownObjectChain(object, facts)) == ALLOWED
                    && TypedContainerAbiSupport.classifyDictionarySideLeafWithObjectFacts(
                    dictionary.getValueType(), object -> hasKnownObjectChain(object, facts)) == ALLOWED);
            default -> true;
        };
    }

    /// Uses structural Packed element information rather than the singleton-dependent legacy mapping.
    static @Nullable GdExtensionTypeEnum extensionType(GdType type) {
        if (type instanceof GdPackedVectorArrayType(var element)) {
            return switch (element) {
                case GdColorType _ -> GdExtensionTypeEnum.PACKED_COLOR_ARRAY;
                case GdFloatVectorType vector -> switch (vector.getDimension()) {
                    case 2 -> GdExtensionTypeEnum.PACKED_VECTOR2_ARRAY;
                    case 3 -> GdExtensionTypeEnum.PACKED_VECTOR3_ARRAY;
                    case 4 -> GdExtensionTypeEnum.PACKED_VECTOR4_ARRAY;
                    default -> null;
                };
                default -> null;
            };
        }
        return type.getGdExtensionType();
    }
}
