package gd.script.gdcc.hir.codec;

import gd.script.gdcc.type.*;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static gd.script.gdcc.type.PrimitiveSize.SIZE_32;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_64;
import static gd.script.gdcc.type.PrimitiveSize.SIZE_8;
import static java.util.Map.entry;

/// The exact, lossless type names of HIR XML v1, independent of display text and runtime ABI tags.
final class HirXmlLeafTypes {
    private static final Map<String, GdType> TYPES_BY_NAME = Map.ofEntries(
            entry("bool", GdBoolType.BOOL),
            entry("int", GdIntType.INT),
            entry("float", GdFloatType.FLOAT),
            entry("Nil", GdNilType.NIL),
            entry("Variant", GdVariantType.VARIANT),
            entry("void", GdVoidType.VOID),
            entry("RID", GdRidType.RID),
            entry("String", GdStringType.STRING),
            entry("StringName", GdStringNameType.STRING_NAME),
            entry("NodePath", GdNodePathType.NODE_PATH),
            entry("Color", GdColorType.COLOR),
            entry("AABB", GdAABBType.AABB),
            entry("Basis", GdBasisType.BASIS),
            entry("Plane", GdPlaneType.PLANE),
            entry("Quaternion", GdQuaternionType.QUATERNION),
            entry("Rect2", GdRect2Type.RECT2),
            entry("Rect2i", GdRect2iType.RECT2I),
            entry("Projection", GdProjectionType.PROJECTION),
            entry("Transform2D", GdTransform2DType.TRANSFORM2D),
            entry("Transform3D", GdTransform3DType.TRANSFORM3D),
            entry("Vector2", new GdFloatVectorType(2)),
            entry("Vector3", new GdFloatVectorType(3)),
            entry("Vector4", new GdFloatVectorType(4)),
            entry("Vector2i", new GdIntVectorType(2)),
            entry("Vector3i", new GdIntVectorType(3)),
            entry("Vector4i", new GdIntVectorType(4)),
            entry("PackedByteArray", new GdPackedNumericArrayType(SIZE_8, GdIntType.INT)),
            entry("PackedInt32Array", new GdPackedNumericArrayType(SIZE_32, GdIntType.INT)),
            entry("PackedInt64Array", new GdPackedNumericArrayType(SIZE_64, GdIntType.INT)),
            entry("PackedFloat32Array", new GdPackedNumericArrayType(SIZE_32, GdFloatType.FLOAT)),
            entry("PackedFloat64Array", new GdPackedNumericArrayType(SIZE_64, GdFloatType.FLOAT)),
            entry("PackedVector2Array", new GdPackedVectorArrayType(new GdFloatVectorType(2))),
            entry("PackedVector3Array", new GdPackedVectorArrayType(new GdFloatVectorType(3))),
            entry("PackedVector4Array", new GdPackedVectorArrayType(new GdFloatVectorType(4))),
            entry("PackedColorArray", new GdPackedVectorArrayType(GdColorType.COLOR)),
            entry("PackedStringArray", GdPackedStringArrayType.PACKED_STRING_ARRAY),
            entry("Array", new GdArrayType(GdVariantType.VARIANT)),
            entry("Dictionary", new GdDictionaryType(GdVariantType.VARIANT, GdVariantType.VARIANT)));

    private static final Map<Shape, String> NAMES_BY_SHAPE = TYPES_BY_NAME.entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(entry -> Objects.requireNonNull(shape(entry.getValue())),
                    Map.Entry::getKey));

    private HirXmlLeafTypes() {
    }

    static @Nullable String nameOf(GdType type) {
        var shape = shape(type);
        return shape == null ? null : NAMES_BY_SHAPE.get(shape);
    }

    /// Resolves only an exact leaf spelling; role checks such as where void is legal belong to the caller.
    static @Nullable GdType typeOf(String name) {
        return TYPES_BY_NAME.get(name);
    }

    private static @Nullable Shape shape(GdType type) {
        return switch (type) {
            case GdPureVectorType vector -> new Shape(type.getClass(), null, vector.getDimension());
            case GdPackedNumericArrayType(var size, var element) ->
                    size == null ? null : new Shape(type.getClass(), element.getClass(), size.toInt());
            case GdPackedVectorArrayType(var element) -> new Shape(type.getClass(), element.getClass(),
                    element instanceof GdPureVectorType vector ? vector.getDimension() : 0);
            case GdArrayType array when !array.isGenericArray() -> null;
            case GdDictionaryType dictionary when !dictionary.isGenericDictionary() -> null;
            default -> new Shape(type.getClass(), null, 0);
        };
    }

    /// @param family        the leaf's concrete type family
    /// @param elementFamily the packed element family, if applicable
    /// @param size          the vector dimension or packed numeric bit width, or zero when neither applies
    private record Shape(Class<? extends GdType> family, @Nullable Class<? extends GdType> elementFamily, int size) {
    }
}
