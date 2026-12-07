package gd.script.gdcc.scope.resolver;

import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Function;

/// Shared type-text helpers used by metadata-driven scope resolvers.
///
/// Godot's extension metadata does not only expose canonical type names such as `String` or `Node`.
/// It also uses compatibility spellings like:
/// - `enum::Variant.Type`
/// - `bitfield::MethodFlags`
/// - `typedarray::PackedByteArray`
/// - `typeddictionary::String;int`
///
/// `typeddictionary::K;V` is a real exported spelling family in Godot's extension API dump. The
/// shared parser normalizes it into `GdDictionaryType`, but it only accepts flat leaf atoms on each
/// side. Nested typed containers remain rejected because Godot does not support nested generic
/// container declarations in this metadata surface.
///
/// Backend code used to normalize those spellings through `CGenHelper.parseExtensionType(...)`.
/// The normalization now lives in the neutral `scope` layer so shared member resolvers can reuse the
/// same rules without depending on backend-only helpers.
public final class ScopeTypeParsers {
    private ScopeTypeParsers() {
    }

    /// Comma-joined union property type metadata mappings (raw union string -> resolving
    /// class name), computed from the loaded `ExtensionAPI` at load time by
    /// `ExtensionUnionTypeMappings` and registered through
    /// [registerUnionTypeMetadataMappings]. Godot declares some engine properties with editor
    /// resource-picker hint strings (e.g. `CanvasItemMaterial,ShaderMaterial`); the runtime
    /// type is the nearest common ancestor, which the loader computes from the dump's own
    /// `inherits` chains. Looked up before every generic parsing rule.
    private static volatile @NotNull Map<String, String> unionTypeMetadataMappings = Map.of();

    /// Merges union-type mappings computed from a newly loaded `ExtensionAPI`. Idempotent for
    /// equal entries; a SAME union string resolving to a DIFFERENT class than a previously
    /// registered mapping indicates disagreeing API versions and fails the load
    /// (`IllegalStateException`) before any table state is mutated.
    public static synchronized void registerUnionTypeMetadataMappings(
            @NotNull Map<String, String> mappings
    ) {
        Objects.requireNonNull(mappings, "mappings must not be null");
        var merged = new LinkedHashMap<>(unionTypeMetadataMappings);
        for (var entry : mappings.entrySet()) {
            var existing = merged.putIfAbsent(entry.getKey(), entry.getValue());
            if (existing != null && !existing.equals(entry.getValue())) {
                throw new IllegalStateException(
                        "conflicting union type metadata mapping for '" + entry.getKey()
                                + "': previously resolved as '" + existing + "' but the newly loaded"
                                + " ExtensionAPI resolves it as '" + entry.getValue() + "'"
                );
            }
        }
        unionTypeMetadataMappings = Collections.unmodifiableMap(merged);
    }

    /// Parse a type string as it appears in extension metadata.
    ///
    /// Compatibility rules:
    /// - blank metadata means `void`
    /// - `enum::...` / `bitfield::...` collapse to `int`
    /// - `typedarray::T` becomes `Packed*Array` when `T` is packed, otherwise `Array[T]`
    /// - `typeddictionary::K;V` becomes `Dictionary[K, V]` when both leaves are flat atoms
    /// - all other names fall back to the existing compatibility parser in `ClassRegistry`
    public static @NotNull GdType parseExtensionTypeMetadata(@Nullable String rawTypeName,
                                                             @NotNull String typeUseSite) {
        return parseExtensionTypeMetadata(rawTypeName, typeUseSite, null);
    }

    /// Parse extension metadata with optional access to the active class registry.
    ///
    /// When a registry is available, class-like names and typedarray element types are resolved
    /// against the already indexed engine/GDCC classes instead of degrading into guessed object types.
    public static @NotNull GdType parseExtensionTypeMetadata(@Nullable String rawTypeName,
                                                             @NotNull String typeUseSite,
                                                             @Nullable ClassRegistry registry) {
        return parseExtensionTypeMetadata(rawTypeName, typeUseSite,
                registry == null ? ClassRegistry::tryParseTextType : registry::tryResolveDeclaredType, null);
    }

    /// Decodes an exact signature type using the caller's leaf facts, without property union hints,
    /// guessing classes, or accepting a normalized spelling in place of the metadata. The enum
    /// predicate verifies the exact declaration name and whether the encoding names a bitfield.
    public static @NotNull GdType parseExactExtensionTypeMetadata(
            @NotNull String rawTypeName, @NotNull String typeUseSite,
            @NotNull Function<String, @Nullable GdType> resolveLeaf,
            @NotNull BiPredicate<String, Boolean> matchesEnumDeclaration) {
        return parseExtensionTypeMetadata(rawTypeName, typeUseSite, resolveLeaf,
                Objects.requireNonNull(matchesEnumDeclaration, "matchesEnumDeclaration"));
    }

    private static @NotNull GdType parseExtensionTypeMetadata(
            @Nullable String rawTypeName, @NotNull String typeUseSite,
            @NotNull Function<String, @Nullable GdType> resolveLeaf,
            @Nullable BiPredicate<String, Boolean> matchesEnumDeclaration) {
        var exact = matchesEnumDeclaration != null;
        if (exact && (rawTypeName == null || rawTypeName.isBlank() || !rawTypeName.equals(rawTypeName.strip())
                || rawTypeName.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isIdentifierIgnorable(c)))) {
            throw unsupportedTypeMetadata(rawTypeName, typeUseSite);
        }
        if (rawTypeName == null || rawTypeName.isBlank()) {
            return GdVoidType.VOID;
        }
        var normalized = exact ? rawTypeName : rawTypeName.trim();
        // Comma-joined union property metadata (e.g. `CanvasItemMaterial,ShaderMaterial`)
        // resolves through the load-time NCA mapping before any generic rule applies.
        if (!exact) {
            normalized = unionTypeMetadataMappings.getOrDefault(normalized, normalized);
        }
        if (normalized.startsWith("enum::") || normalized.startsWith("bitfield::")) {
            if (matchesEnumDeclaration != null) {
                var name = normalized.substring(normalized.indexOf("::") + 2);
                if (!isQualifiedMetadataName(name) || !matchesEnumDeclaration.test(name, normalized.startsWith("bitfield::"))) {
                    throw unsupportedTypeMetadata(rawTypeName, typeUseSite);
                }
            }
            return GdIntType.INT;
        }
        if (normalized.startsWith("typedarray::")) {
            var elementTypeName = normalized.substring("typedarray::".length());
            if (!exact) {
                elementTypeName = elementTypeName.trim();
            }
            if (elementTypeName.isBlank()) {
                throw new IllegalArgumentException(
                        typeUseSite + " has malformed typedarray metadata: '" + rawTypeName + "'"
                );
            }
            // Godot's `typedarray::T` metadata models a single element type, not an arbitrary
            // nested container expression. Reject bracketed forms up front so malformed metadata
            // like `typedarray::Array[]` does not silently degrade into `Array[Object]`.
            if (elementTypeName.contains("[") || elementTypeName.contains("]")
                    || exact && (elementTypeName.startsWith("typedarray::") || elementTypeName.startsWith("typeddictionary::"))) {
                throw unsupportedTypeMetadata(rawTypeName, typeUseSite);
            }
            var elementType = parseExtensionTypeMetadata(elementTypeName, typeUseSite, resolveLeaf, matchesEnumDeclaration);
            if (exact && elementType instanceof GdVoidType) {
                throw unsupportedTypeMetadata(rawTypeName, typeUseSite);
            }
            if (elementType instanceof GdPackedArrayType) {
                return elementType;
            }
            return new GdArrayType(elementType);
        }
        if (normalized.startsWith("typeddictionary::")) {
            return parseTypedDictionaryMetadata(normalized, rawTypeName, typeUseSite, resolveLeaf, matchesEnumDeclaration);
        }
        var parsed = resolveLeaf.apply(normalized);
        if (parsed == null) {
            throw unsupportedTypeMetadata(rawTypeName, typeUseSite);
        }
        return parsed;
    }

    private static boolean isQualifiedMetadataName(String name) {
        for (var part : name.split("\\.", -1)) {
            if (!part.equals(part.strip()) || !ClassRegistry.isLegalGodotIdentifier(part)) {
                return false;
            }
        }
        return true;
    }

    private static IllegalArgumentException unsupportedTypeMetadata(@Nullable String rawTypeName, String typeUseSite) {
        return new IllegalArgumentException(typeUseSite + " has unsupported type metadata: '" + rawTypeName + "'");
    }

    private static @NotNull GdType parseTypedDictionaryMetadata(@NotNull String normalized,
                                                                @NotNull String rawTypeName,
                                                                @NotNull String typeUseSite,
                                                                Function<String, @Nullable GdType> resolveLeaf,
                                                                @Nullable BiPredicate<String, Boolean> matchesEnumDeclaration) {
        var leafText = normalized.substring("typeddictionary::".length());
        var separatorIndex = leafText.indexOf(';');
        if (separatorIndex < 0 || separatorIndex != leafText.lastIndexOf(';')) {
            throw new IllegalArgumentException(
                    typeUseSite + " has malformed typeddictionary metadata: '" + rawTypeName + "'"
            );
        }
        var keyTypeText = leafText.substring(0, separatorIndex);
        var valueTypeText = leafText.substring(separatorIndex + 1);
        if (matchesEnumDeclaration == null) {
            keyTypeText = keyTypeText.trim();
            valueTypeText = valueTypeText.trim();
        }
        if (keyTypeText.isEmpty() || valueTypeText.isEmpty()) {
            throw new IllegalArgumentException(
                    typeUseSite + " has malformed typeddictionary metadata: '" + rawTypeName + "'"
            );
        }
        return new GdDictionaryType(
                parseTypedDictionaryLeafMetadata(keyTypeText, typeUseSite + " key leaf", resolveLeaf, matchesEnumDeclaration),
                parseTypedDictionaryLeafMetadata(valueTypeText, typeUseSite + " value leaf", resolveLeaf, matchesEnumDeclaration)
        );
    }

    private static @NotNull GdType parseTypedDictionaryLeafMetadata(@NotNull String rawLeafTypeName,
                                                                    @NotNull String typeUseSite,
                                                                    Function<String, @Nullable GdType> resolveLeaf,
                                                                    @Nullable BiPredicate<String, Boolean> matchesEnumDeclaration) {
        if (rawLeafTypeName.startsWith("typedarray::")
                || rawLeafTypeName.startsWith("typeddictionary::")
                || ScopeTypeTextSupport.looksStructuredTypeText(rawLeafTypeName)) {
            throw unsupportedTypeMetadata(rawLeafTypeName, typeUseSite);
        }
        var parsedLeaf = parseExtensionTypeMetadata(rawLeafTypeName, typeUseSite, resolveLeaf, matchesEnumDeclaration);
        if (parsedLeaf == GdVoidType.VOID) {
            throw unsupportedTypeMetadata(rawLeafTypeName, typeUseSite);
        }
        return parsedLeaf;
    }
}
