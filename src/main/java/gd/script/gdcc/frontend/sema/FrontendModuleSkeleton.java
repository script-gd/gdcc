package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.frontend.FrontendClassNameContract;
import gd.script.gdcc.frontend.diagnostic.DiagnosticSnapshot;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.scope.ResolveRestriction;
import gd.script.gdcc.scope.Scope;
import gd.script.gdcc.scope.ScopeLookupResult;
import gd.script.gdcc.scope.ScopeTypeMeta;
import gd.script.gdcc.scope.ScopeTypeMetaKind;
import gd.script.gdcc.scope.resolver.ScopeTypeResolver;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// Class skeleton extraction result for one frontend module.
public record FrontendModuleSkeleton(
        @NotNull String moduleName,
        @NotNull List<FrontendSourceClassRelation> sourceClassRelations,
        @NotNull Map<String, String> topLevelCanonicalNameMap,
        @NotNull DiagnosticSnapshot diagnostics
) {
    public FrontendModuleSkeleton {
        Objects.requireNonNull(moduleName, "moduleName must not be null");
        sourceClassRelations = List.copyOf(Objects.requireNonNull(sourceClassRelations, "sourceClassRelations must not be null"));
        topLevelCanonicalNameMap = FrontendClassNameContract.freezeTopLevelCanonicalNameMap(Objects.requireNonNull(
                topLevelCanonicalNameMap,
                "topLevelCanonicalNameMap must not be null"
        ));
        Objects.requireNonNull(diagnostics, "diagnostics must not be null");
    }

    /// Returns every class skeleton contributed by the module, including nested classes.
    public @NotNull List<LirClassDef> allClassDefs() {
        var classDefs = new ArrayList<LirClassDef>();
        for (var relation : sourceClassRelations) {
            classDefs.addAll(relation.allClassDefs());
        }
        return List.copyOf(classDefs);
    }

    public @Nullable String findMappedTopLevelCanonicalName(@NotNull String sourceName) {
        return findMappedTopLevelCanonicalName(sourceName, topLevelCanonicalNameMap);
    }

    public @NotNull String remapTopLevelCanonicalName(@NotNull String sourceName) {
        return remapTopLevelCanonicalName(sourceName, topLevelCanonicalNameMap);
    }

    /// Frontend source-facing type lookup must preserve lexical wins. We therefore retry the
    /// mapped top-level canonical name only after the original source spelling misses.
    public @NotNull ScopeLookupResult<ScopeTypeMeta> resolveSourceFacingTypeMeta(
            @NotNull Scope scope,
            @NotNull String sourceName,
            @NotNull ResolveRestriction restriction
    ) {
        return resolveSourceFacingTypeMeta(scope, sourceName, restriction, topLevelCanonicalNameMap);
    }

    /// Strict declared-type positions share the same rule as type-meta lookup:
    /// lexical/source lookup first, mapped top-level canonical retry second.
    public @Nullable GdType tryResolveSourceFacingDeclaredType(
            @NotNull Scope scope,
            @NotNull String typeText
    ) {
        return tryResolveSourceFacingDeclaredType(scope, typeText, topLevelCanonicalNameMap);
    }

    public static @Nullable String findMappedTopLevelCanonicalName(
            @NotNull String sourceName,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        Objects.requireNonNull(sourceName, "sourceName must not be null");
        Objects.requireNonNull(topLevelCanonicalNameMap, "topLevelCanonicalNameMap must not be null");
        return topLevelCanonicalNameMap.get(sourceName);
    }

    public static @NotNull String remapTopLevelCanonicalName(
            @NotNull String sourceName,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        Objects.requireNonNull(sourceName, "sourceName must not be null");
        Objects.requireNonNull(topLevelCanonicalNameMap, "topLevelCanonicalNameMap must not be null");
        return topLevelCanonicalNameMap.getOrDefault(sourceName, sourceName);
    }

    public static @NotNull ScopeLookupResult<ScopeTypeMeta> resolveSourceFacingTypeMeta(
            @NotNull Scope scope,
            @NotNull String sourceName,
            @NotNull ResolveRestriction restriction,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(sourceName, "sourceName must not be null");
        Objects.requireNonNull(restriction, "restriction must not be null");
        Objects.requireNonNull(topLevelCanonicalNameMap, "topLevelCanonicalNameMap must not be null");

        var lexicalResult = scope.resolveTypeMeta(sourceName, restriction);
        if (lexicalResult.isFound()) {
            return lexicalResult;
        }
        return resolveMappedTypeMeta(scope, sourceName, restriction, topLevelCanonicalNameMap);
    }

    private static @NotNull ScopeLookupResult<ScopeTypeMeta> resolveMappedTypeMeta(
            @NotNull Scope scope,
            @NotNull String sourceName,
            @NotNull ResolveRestriction restriction,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        var mappedCanonicalName = findMappedTopLevelCanonicalName(sourceName, topLevelCanonicalNameMap);
        if (mappedCanonicalName == null) {
            return ScopeLookupResult.notFound();
        }
        // The mapping names a registered top-level script, not an engine class or a same-named inner class.
        for (var current = scope; current != null; current = current.getParentScope()) {
            var mapped = current.resolveTypeMetaHere(mappedCanonicalName, restriction);
            if (mapped.isFound() && mapped.requireValue().kind() == ScopeTypeMetaKind.GDCC_CLASS
                    && mappedCanonicalName.equals(mapped.requireValue().canonicalName())) {
                return mapped;
            }
        }
        return ScopeLookupResult.notFound();
    }

    public static @Nullable GdType tryResolveSourceFacingDeclaredType(
            @NotNull Scope scope,
            @NotNull String typeText,
            @NotNull Map<String, String> topLevelCanonicalNameMap
    ) {
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(typeText, "typeText must not be null");
        Objects.requireNonNull(topLevelCanonicalNameMap, "topLevelCanonicalNameMap must not be null");
        return ScopeTypeResolver.tryResolveDeclaredType(
                scope,
                typeText,
                (lookupScope, unresolvedTypeText) -> {
                    var mappedTypeMeta = resolveMappedTypeMeta(
                            lookupScope, unresolvedTypeText, ResolveRestriction.unrestricted(), topLevelCanonicalNameMap
                    ).allowedValueOrNull();
                    return mappedTypeMeta != null ? mappedTypeMeta.instanceType() : null;
                }
        );
    }

}
