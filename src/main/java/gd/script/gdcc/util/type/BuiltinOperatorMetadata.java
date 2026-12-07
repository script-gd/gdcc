package gd.script.gdcc.util.type;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.gdextension.ExtensionBuiltinClass;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/// Ordered lookup in a builtin owner's operator metadata, without source-language policy.
public final class BuiltinOperatorMetadata {
    private BuiltinOperatorMetadata() {
    }

    /// Metadata uses raw Array and Dictionary names, even for typed operands.
    public static @NotNull String operandName(@NotNull GdType type) {
        return switch (type) {
            case GdArrayType _ -> "Array";
            case GdDictionaryType _ -> "Dictionary";
            default -> type.getTypeName();
        };
    }

    /// Uses the first resolvable matching entry. A null right operand selects unary metadata.
    public static @Nullable GdType resolveFirstReturnType(
            @Nullable ExtensionBuiltinClass owner, @NotNull GodotOperator op, @Nullable GdType right,
            @NotNull Function<String, @Nullable GdType> resolveType) {
        return resolveReturnType(owner, op, right, resolveType, false);
    }

    /// Requires exactly one matching entry with a resolvable type. A null right operand selects
    /// unary metadata; an unknown operator name cannot match a known operator.
    public static @Nullable GdType resolveUniqueReturnType(
            @Nullable ExtensionBuiltinClass owner, @NotNull GodotOperator op, @Nullable GdType right,
            @NotNull Function<String, @Nullable GdType> resolveType) {
        return resolveReturnType(owner, op, right, resolveType, true);
    }

    private static @Nullable GdType resolveReturnType(
            @Nullable ExtensionBuiltinClass owner, @NotNull GodotOperator op, @Nullable GdType right,
            @NotNull Function<String, @Nullable GdType> resolveType, boolean requireUnique) {
        if (owner == null || (requireUnique && owner.operators() == null)) {
            return null;
        }
        var rightName = right == null ? "" : StringUtil.trimToEmpty(operandName(right));
        GdType result = null;
        for (var entry : owner.operators()) {
            if (entry == null || operator(entry, requireUnique) != op) {
                continue;
            }
            var metadataRight = StringUtil.trimToEmpty(entry.rightType());
            if (!rightName.equals(metadataRight) || (right != null && metadataRight.isEmpty())) {
                continue;
            }
            var name = StringUtil.trimToEmpty(entry.returnType());
            if (requireUnique) {
                if (result != null || name.isEmpty()) {
                    return null;
                }
                result = resolveType.apply(name);
                if (result == null) {
                    return null;
                }
            } else if (!name.isEmpty()) {
                var resolved = resolveType.apply(name);
                if (resolved != null) {
                    return resolved;
                }
            }
        }
        return result;
    }

    private static @Nullable GodotOperator operator(ExtensionBuiltinClass.ClassOperator entry, boolean requireUnique) {
        if (!requireUnique) {
            return entry.operator();
        }
        if (entry.name() == null) {
            return null;
        }
        try {
            return entry.operator();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }
}
