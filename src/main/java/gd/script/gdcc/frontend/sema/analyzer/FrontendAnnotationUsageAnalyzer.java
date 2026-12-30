package gd.script.gdcc.frontend.sema.analyzer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import dev.superice.gdparser.frontend.ast.AnnotationStatement;
import dev.superice.gdparser.frontend.ast.ClassDeclaration;
import dev.superice.gdparser.frontend.ast.DeclarationKind;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import dev.superice.gdparser.frontend.ast.SourceFile;
import dev.superice.gdparser.frontend.ast.Statement;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendDiagnostic;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.parse.FrontendParseRecovery;
import gd.script.gdcc.frontend.parse.FrontendSourceUnit;
import gd.script.gdcc.frontend.scope.ClassScope;
import gd.script.gdcc.frontend.sema.FrontendAnalysisData;
import gd.script.gdcc.frontend.sema.FrontendAstSideTable;
import gd.script.gdcc.frontend.sema.FrontendDeclaredTypeSupport;
import gd.script.gdcc.frontend.sema.FrontendGdAnnotation;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendExportAnnotationSupport;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendIconAnnotationSupport;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendIconAnnotationSupport.Evaluation;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.scope.PropertyDef;
import gd.script.gdcc.scope.Scope;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdColorType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdNodePathType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdPackedArrayType;
import gd.script.gdcc.type.GdStringType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.util.IdentityHashSet;

/// Diagnostics-only annotation placement validator for the currently supported subset.
///
/// For `@onready`, skeleton retains the annotation on the property and this analyzer validates
/// the placement rules (class `var` property, non-static, owner derived from `Node`, no
/// duplicates). Ready-time execution semantics are owned by the C backend, not this analyzer.
///
/// `@export` is retained by the skeleton for ClassDB usage metadata, but Godot rejects every
/// export annotation on a static variable (export registers per-instance storage, which a static
/// property never has). Parser-owned recoveries are kept separate from these semantic checks.
///
/// A relative `@icon` without a resource label is the only recoverable icon usage warning.
/// Class publication uses the same evaluator and never invents a base from the logical path.
public class FrontendAnnotationUsageAnalyzer {
    private static final @NotNull String ANNOTATION_USAGE_CATEGORY = "sema.annotation_usage";

    public void analyze(
            @NotNull ClassRegistry classRegistry,
            @NotNull FrontendAnalysisData analysisData,
            @NotNull DiagnosticManager diagnosticManager
    ) {
        Objects.requireNonNull(classRegistry, "classRegistry must not be null");
        Objects.requireNonNull(analysisData, "analysisData must not be null");
        Objects.requireNonNull(diagnosticManager, "diagnosticManager must not be null");

        var moduleSkeleton = analysisData.moduleSkeleton();

        var scopesByAst = analysisData.scopesByAst();
        for (var sourceClassRelation : moduleSkeleton.sourceClassRelations()) {
            var sourceFile = sourceClassRelation.unit().ast();
            if (!scopesByAst.containsKey(sourceFile)) {
                throw new IllegalStateException(
                        "Scope graph has not been published for source file: " + sourceClassRelation.unit().path()
                );
            }
        }

        for (var sourceClassRelation : moduleSkeleton.sourceClassRelations()) {
            new AnnotationUsageVisitor(
                    sourceClassRelation.unit(),
                    classRegistry,
                    analysisData,
                    scopesByAst,
                    diagnosticManager
            ).walkSourceFile(sourceClassRelation.unit().ast());
        }
    }

    private static final class AnnotationUsageVisitor {
        private final @NotNull Path sourcePath;
        private final @Nullable String scriptIconResPath;
        private final @NotNull ClassRegistry classRegistry;
        private final @NotNull FrontendAnalysisData analysisData;
        private final @NotNull FrontendAstSideTable<Scope> scopesByAst;
        private final @NotNull DiagnosticManager diagnosticManager;
        private final @NotNull Set<AnnotationStatement> handledDamagedSources = new IdentityHashSet<>();

        private AnnotationUsageVisitor(
                @NotNull FrontendSourceUnit unit,
                @NotNull ClassRegistry classRegistry,
                @NotNull FrontendAnalysisData analysisData,
                @NotNull FrontendAstSideTable<Scope> scopesByAst,
                @NotNull DiagnosticManager diagnosticManager
        ) {
            this.sourcePath = unit.path();
            this.scriptIconResPath = unit.scriptIconResPath();
            this.classRegistry = Objects.requireNonNull(classRegistry, "classRegistry must not be null");
            this.analysisData = Objects.requireNonNull(analysisData, "analysisData must not be null");
            this.scopesByAst = Objects.requireNonNull(scopesByAst, "scopesByAst must not be null");
            this.diagnosticManager = Objects.requireNonNull(diagnosticManager, "diagnosticManager must not be null");
        }

        private void walkSourceFile(@NotNull SourceFile sourceFile) {
            // The `SourceFile` container itself never passes through `walkNode`, so script-level
            // annotations attached to it (the only legal `@tool` and `@icon` placement) are validated here.
            validateToolUsage(sourceFile);
            validateIconUsage(sourceFile);
            walkClassContainer(sourceFile, sourceFile.statements());
        }

        private void walkClassContainer(@NotNull Node classOwner, @NotNull List<Statement> statements) {
            // Annotation usage no longer needs to cache per-container class context because each
            // supported property declaration already carries its owning `ClassScope`. This barrier
            // remains to fail fast if a published class container somehow lost its class scope.
            assertPublishedClassScope(classOwner);
            for (var statement : statements) {
                walkNode(statement);
            }
        }

        private void walkNode(@Nullable Node node) {
            // Never descend into or validate a damaged subtree root: its declaration facts (such
            // as the owning ClassScope) were never published, so placement checks would misreport
            // recovery artifacts as real violations (single-owner recovery rule).
            if (node == null) {
                return;
            }
            if (node instanceof VariableDeclaration variable && !variable.recoveryAnnotations().isEmpty()) {
                reportProjectedAnnotations(variable);
            }
            if (analysisData.skippedSubtreeRoots().containsKey(node)) {
                if (node instanceof AnnotationStatement annotation) {
                    reportDamagedSource(annotation, null);
                }
                return;
            }
            validateOnreadyUsage(node);
            validateExportUsage(node);
            validateToolUsage(node);
            validateIconUsage(node);
            if (node instanceof VariableDeclaration variable) {
                // Projected annotations were handled above. Accessor suites do not belong to the initializer.
                walkNode(variable.value());
                for (var accessor : variable.accessors()) {
                    if (accessor instanceof PropertyBlockAccessor block && scopesByAst.containsKey(block)) {
                        walkNode(block.body());
                    }
                }
                return;
            }
            if (node instanceof ClassDeclaration classDeclaration) {
                if (!scopesByAst.containsKey(classDeclaration)) {
                    return;
                }
                walkClassContainer(classDeclaration, classDeclaration.body().statements());
                return;
            }
            for (var child : node.getChildren()) {
                walkNode(child);
            }
        }

        private void validateOnreadyUsage(@NotNull Node annotatedNode) {
            var onreadyAnnotations = findAnnotationsByName(annotatedNode, "onready");
            if (onreadyAnnotations.isEmpty()) {
                return;
            }

            validateFirstOnreadyAnnotation(annotatedNode, onreadyAnnotations.getFirst());
            // Godot rejects every repeat of `@onready` on the same variable ("can only be used
            // once per variable"); the side table keeps all annotations so each repeat is
            // diagnosed at its own source range instead of hiding behind the first one.
            for (var duplicateIndex = 1; duplicateIndex < onreadyAnnotations.size(); duplicateIndex++) {
                reportInvalidUsage(
                        onreadyAnnotations.get(duplicateIndex),
                        "@onready can only be used once per variable"
                );
            }
        }

        private void validateFirstOnreadyAnnotation(
                @NotNull Node annotatedNode,
                @NotNull FrontendGdAnnotation onreadyAnnotation
        ) {
            if (!(annotatedNode instanceof VariableDeclaration variableDeclaration)
                    || variableDeclaration.kind() != DeclarationKind.VAR
                    || !(scopesByAst.get(variableDeclaration) instanceof ClassScope propertyScope)) {
                reportInvalidUsage(
                        onreadyAnnotation,
                        "@onready can only be used on class properties declared with 'var'"
                );
                return;
            }
            if (variableDeclaration.isStatic()) {
                reportInvalidUsage(
                        onreadyAnnotation,
                        "@onready cannot be used on static property '" + variableDeclaration.name() + "'"
                );
                return;
            }
            if (lacksNodeBase(propertyScope.getCurrentClass())) {
                reportInvalidUsage(
                        onreadyAnnotation,
                        "@onready property '" + variableDeclaration.name()
                                + "' requires an owner class that inherits from Node, but current class '"
                                + propertyScope.getCurrentClass().getName() + "' does not"
                );
            }
        }

        /// Export-family validation: placement (class `var` property only), staticness, argument
        /// structure (via the shared export helper), and property-type compatibility. Each
        /// annotation is checked independently and the first violated rule wins, so one bad
        /// annotation never cascades; multiple export annotations on one property deliberately
        /// coexist without a diagnostic (a documented difference from Godot's hard error).
        private void validateExportUsage(@NotNull Node annotatedNode) {
            for (var annotation : analysisData.annotationsByAst().getOrDefault(annotatedNode, List.of())) {
                if (hasUsableSource(annotation)
                        && FrontendExportAnnotationSupport.isExportFamilyAnnotation(annotation.name())) {
                    validateSingleExportAnnotation(annotatedNode, annotation);
                }
            }
        }

        /// A damaged source annotation never participates in placement or argument validation.
        private boolean hasUsableSource(@NotNull FrontendGdAnnotation annotation) {
            var sourceStatement = annotation.sourceStatement();
            if (sourceStatement == null || !analysisData.skippedSubtreeRoots().containsKey(sourceStatement)) {
                return true;
            }
            reportDamagedSource(sourceStatement, null);
            return false;
        }

        /// A discarded accessor suite projects its annotations onto the property. Index the
        /// property's annotation errors once so each projection only visits its own span.
        private void reportProjectedAnnotations(@NotNull VariableDeclaration property) {
            var projectedByStart = new TreeMap<Integer, List<FrontendParseRecovery>>();
            for (var recovery : analysisData.parseRecoveriesByOwner().getOrDefault(property, List.of())) {
                var range = recovery.range();
                if (FrontendErrorSubtreeAnalyzer.isNonExemptError(recovery)
                        && "variable.property".equals(recovery.facet()) && recovery.code().startsWith("parse.annotation.")
                        && range != null) {
                    projectedByStart.computeIfAbsent(range.startByte(), _ -> new ArrayList<>()).add(recovery);
                }
            }
            for (var annotation : property.recoveryAnnotations()) {
                reportDamagedSource(annotation, projectedByStart);
            }
        }

        private void reportDamagedSource(
                @NotNull AnnotationStatement source,
                @Nullable NavigableMap<Integer, List<FrontendParseRecovery>> projectedByStart
        ) {
            if (!analysisData.skippedSubtreeRoots().containsKey(source) || !handledDamagedSources.add(source)) {
                return;
            }
            var range = FrontendRange.fromAstRange(source.range());
            var buckets = analysisData.parseRecoveriesByOwner();
            var matching = new ArrayList<FrontendParseRecovery>();
            for (var recovery : buckets.getOrDefault(source, List.of())) {
                if (FrontendErrorSubtreeAnalyzer.isNonExemptError(recovery)
                        && ("annotation.arguments".equals(recovery.facet()) || "annotation.target".equals(recovery.facet()))) {
                    matching.add(recovery);
                }
            }
            if (projectedByStart != null && !projectedByStart.isEmpty() && range != null) {
                for (var sameStart : projectedByStart.subMap(range.startByte(), true, range.endByte(), true).values()) {
                    for (var recovery : sameStart) {
                        var recoveryRange = Objects.requireNonNull(recovery.range());
                        if (recoveryRange.endByte() <= range.endByte()) {
                            matching.add(recovery);
                        }
                    }
                }
            }
            var path = FrontendDiagnostic.sourcePathText(sourcePath);
            var uncovered = new ArrayList<FrontendParseRecovery>();
            for (var recovery : matching) {
                var covering = FrontendParseRecovery.findActiveCoveringDiagnostic(
                        recovery, analysisData, diagnosticManager, path);
                if (covering == null) {
                    uncovered.add(recovery);
                } else {
                    recovery.claimCoveringDiagnostic(analysisData, diagnosticManager, covering);
                }
            }
            if (matching.isEmpty() || !uncovered.isEmpty()) {
                var label = source.name() == null || source.name().isBlank() ? "annotation" : "@" + source.name();
                var fallback = FrontendDiagnostic.error(
                        ANNOTATION_USAGE_CATEGORY, "Invalid " + label + " syntax", path, range);
                diagnosticManager.report(fallback);
                for (var recovery : uncovered) {
                    analysisData.claimParseRecovery(recovery, fallback);
                }
            }
        }

        private void validateSingleExportAnnotation(@NotNull Node annotatedNode, @NotNull FrontendGdAnnotation annotation) {
            var name = annotation.name();
            if (!(annotatedNode instanceof VariableDeclaration variableDeclaration)
                    || variableDeclaration.kind() != DeclarationKind.VAR
                    || !(scopesByAst.get(variableDeclaration) instanceof ClassScope propertyScope)) {
                reportInvalidUsage(annotation, "@" + name + " can only be used on class properties declared with 'var'");
                return;
            }
            // Godot rejects every export annotation on a static variable (export registers
            // per-instance storage, which a static property never has).
            if (variableDeclaration.isStatic()) {
                reportInvalidUsage(annotation, "@" + name + " cannot be used on static property '" + variableDeclaration.name() + "'");
                return;
            }
            if (FrontendExportAnnotationSupport.evaluate(annotation) instanceof FrontendExportAnnotationSupport.Evaluation.Malformed(
                    var reason
            )) {
                reportInvalidUsage(annotation, reason);
                return;
            }
            var propertyDef = findClassProperty(propertyScope.getCurrentClass(), variableDeclaration.name().trim());
            if (propertyDef == null) {
                // The skeleton rejected this property subtree; the upstream diagnostic owns it.
                return;
            }
            switch (resolveEffectiveExportType(variableDeclaration, propertyDef)) {
                case EffectiveExportType.UpstreamBlocked _ -> {
                    // The initializer subtree already carries an upstream blocking diagnostic;
                    // stacking a determinability error on the same root cause would double-report.
                }
                case EffectiveExportType.VariantTyped _ -> {
                    // A legitimately Variant-typed property is exportable as Variant; Godot's
                    // default type check skips Variant, only the custom multiline check rejects it.
                    if (name.equals("export_multiline")) {
                        reportExportTypeMismatch(annotation, variableDeclaration.name(), GdVariantType.VARIANT, "String");
                    }
                }
                case EffectiveExportType.Undetermined _ -> {
                    // Godot rejects bare `@export` only when neither a type specifier nor an
                    // initializer exists ("type can't be inferred"); the default type check skips
                    // a still-undetermined Variant, only multiline's custom check fails here.
                    if (name.equals("export")) {
                        reportInvalidUsage(
                                annotation,
                                "@export requires a determinable property type, but '" + variableDeclaration.name()
                                        + "' has neither a type annotation nor an inferable initializer"
                        );
                    } else if (name.equals("export_multiline")) {
                        reportExportTypeMismatch(annotation, variableDeclaration.name(), GdVariantType.VARIANT, "String");
                    }
                }
                case EffectiveExportType.Determined determined ->
                        checkDeterminedExportType(annotation, variableDeclaration, propertyScope, determined.type());
            }
        }

        /// Type-compatibility rules per variant. Container-typed properties are deliberately
        /// rejected for every variant (Godot's element-peel encoding is out of scope), while
        /// bare `export` stays unrestricted. The default-check family (range/flags/layer
        /// flags/exp_easing) accepts `int` and `float` interchangeably, matching Godot.
        private void checkDeterminedExportType(
                @NotNull FrontendGdAnnotation annotation,
                @NotNull VariableDeclaration variableDeclaration,
                @NotNull ClassScope propertyScope,
                @NotNull GdType type
        ) {
            var name = annotation.name();
            var propertyName = variableDeclaration.name();
            var container = type instanceof GdArrayType
                    || type instanceof GdDictionaryType
                    || type instanceof GdPackedArrayType;
            if (container && !name.equals("export")) {
                reportExportTypeMismatch(annotation, propertyName, type, allowedExportTypesText(name));
                return;
            }
            switch (name) {
                case "export" -> validateBareExportType(annotation, propertyName, propertyScope, type);
                case "export_enum" -> checkExportType(
                        annotation, propertyName, type,
                        type instanceof GdIntType || type instanceof GdStringType
                );
                case "export_range", "export_flags", "export_flags_2d_render", "export_flags_2d_physics",
                     "export_flags_2d_navigation", "export_flags_3d_render", "export_flags_3d_physics",
                     "export_flags_3d_navigation", "export_flags_avoidance", "export_exp_easing" -> checkExportType(
                        annotation, propertyName, type,
                        type instanceof GdIntType || type instanceof GdFloatType
                );
                case "export_file", "export_file_path", "export_dir", "export_global_file",
                     "export_global_dir", "export_multiline", "export_placeholder" -> checkExportType(
                        annotation, propertyName, type,
                        type instanceof GdStringType
                );
                case "export_color_no_alpha" -> checkExportType(
                        annotation, propertyName, type,
                        type instanceof GdColorType
                );
                case "export_node_path" -> checkExportType(
                        annotation, propertyName, type,
                        type instanceof GdNodePathType
                );
                default -> {
                }
            }
        }

        /// Bare `export` Object-family rules: only Resource- or Node-derived objects are
        /// exportable, and exporting a Node type additionally requires a Node-derived owner class
        /// (Godot parity — the editor would otherwise attach an unplaceable node reference).
        private void validateBareExportType(
                @NotNull FrontendGdAnnotation annotation,
                @NotNull String propertyName,
                @NotNull ClassScope propertyScope,
                @NotNull GdType type
        ) {
            if (!(type instanceof GdObjectType objectType)) {
                return;
            }
            var nodeDerived = classRegistry.checkAssignable(objectType, new GdObjectType("Node"));
            var resourceDerived = classRegistry.checkAssignable(objectType, new GdObjectType("Resource"));
            if (!nodeDerived && !resourceDerived) {
                reportInvalidUsage(
                        annotation,
                        "@export can only export built-in, Resource, Node, or enum types, but '"
                                + propertyName + "' is " + type.getTypeName()
                );
                return;
            }
            if (nodeDerived && lacksNodeBase(propertyScope.getCurrentClass())) {
                reportInvalidUsage(
                        annotation,
                        "@export of Node type is only supported in Node-derived classes, but '"
                                + propertyName + "' is declared in '" + propertyScope.getCurrentClass().getName() + "'"
                );
            }
        }

        private void checkExportType(
                @NotNull FrontendGdAnnotation annotation,
                @NotNull String propertyName,
                @NotNull GdType type,
                boolean compatible
        ) {
            if (!compatible) {
                reportExportTypeMismatch(annotation, propertyName, type, allowedExportTypesText(annotation.name()));
            }
        }

        private void reportExportTypeMismatch(
                @NotNull FrontendGdAnnotation annotation,
                @NotNull String propertyName,
                @NotNull GdType type,
                @NotNull String allowedTypesText
        ) {
            reportInvalidUsage(
                    annotation,
                    "@" + annotation.name() + " can only be used on properties of type " + allowedTypesText
                            + ", but '" + propertyName + "' is " + type.getTypeName()
            );
        }

        /// The allowed-type text shown in mismatch diagnostics, phrased after Godot's accepted
        /// sets (the int/float interchangeability of the default-check family is not repeated in
        /// the wording).
        private @NotNull String allowedExportTypesText(@NotNull String name) {
            return switch (name) {
                case "export_range" -> "int or float";
                case "export_enum" -> "int, String, or Variant";
                case "export_flags", "export_flags_2d_render", "export_flags_2d_physics",
                     "export_flags_2d_navigation", "export_flags_3d_render", "export_flags_3d_physics",
                     "export_flags_3d_navigation", "export_flags_avoidance" -> "int";
                case "export_exp_easing" -> "float";
                case "export_color_no_alpha" -> "Color";
                case "export_node_path" -> "NodePath";
                default -> "String";
            };
        }

        /// Effective export type after applying the type-fact source rules: an explicitly
        /// declared non-Variant type wins; otherwise the initializer's published expression type
        /// provides the fallback (this analyzer runs after expression typing).
        private @NotNull EffectiveExportType resolveEffectiveExportType(
                @NotNull VariableDeclaration variableDeclaration,
                @NotNull PropertyDef propertyDef
        ) {
            var declaredType = propertyDef.getType();
            if (!(declaredType instanceof GdVariantType)) {
                return new EffectiveExportType.Determined(declaredType);
            }
            var initializer = variableDeclaration.value();
            if (initializer == null) {
                // An explicit `: Variant` annotation is itself a determinate (Variant) export
                // type; only a declaration without any type information fails determinability.
                var typeRef = variableDeclaration.type();
                return typeRef != null && !FrontendDeclaredTypeSupport.isInferredTypeRef(typeRef)
                        ? new EffectiveExportType.VariantTyped()
                        : new EffectiveExportType.Undetermined();
            }
            var fact = Objects.requireNonNull(
                    analysisData.expressionTypes().get(initializer),
                    "Property initializer expression type has not been published yet"
            );
            return switch (fact.status()) {
                case RESOLVED -> fact.publishedType() instanceof GdVariantType
                        ? new EffectiveExportType.VariantTyped()
                        : new EffectiveExportType.Determined(Objects.requireNonNull(fact.publishedType()));
                case DYNAMIC -> new EffectiveExportType.VariantTyped();
                case BLOCKED, DEFERRED, FAILED, UNSUPPORTED -> new EffectiveExportType.UpstreamBlocked();
            };
        }

        private @Nullable PropertyDef findClassProperty(@NotNull ClassDef classDef, @NotNull String propertyName) {
            return classDef.getProperties().stream()
                    .filter(property -> property.getName().equals(propertyName))
                    .findFirst()
                    .orElse(null);
        }

        private sealed interface EffectiveExportType {
            /// A concrete non-Variant type; full per-variant compatibility checks apply.
            record Determined(@NotNull GdType type) implements EffectiveExportType {
            }

            /// Legitimately Variant-typed (explicit `: Variant` annotation or an initializer
            /// that only infers Variant): exportable as Variant; the default type check and
            /// `export_enum` skip Variant, only the custom multiline check rejects it.
            record VariantTyped() implements EffectiveExportType {
            }

            /// Nothing determines the type (no type annotation, no `:=`, no initializer): bare
            /// export and multiline fail; other variants skip (Godot default-check parity).
            record Undetermined() implements EffectiveExportType {
            }

            /// The initializer subtree already carries an upstream blocking diagnostic;
            /// determinability diagnostics are suppressed to keep single-owner reporting.
            record UpstreamBlocked() implements EffectiveExportType {
            }
        }

        /// `@tool` is script-level in Godot (`AnnotationInfo::SCRIPT`): only the zero-argument
        /// form attached to the top-level `SourceFile` is legal. Inner classes, members, and
        /// trailing anchors are rejected to match Godot, which reports `@tool` outside the script
        /// top as an error instead of a per-class marker. When one annotation violates both rules
        /// the placement error takes precedence and arity is not double-reported.
        private void validateToolUsage(@NotNull Node annotatedNode) {
            for (var toolAnnotation : findAnnotationsByName(annotatedNode, "tool")) {
                if (!(annotatedNode instanceof SourceFile)) {
                    reportInvalidUsage(
                            toolAnnotation,
                            "@tool can only be used at the top of the script, before \"extends\" and \"class_name\""
                    );
                    continue;
                }
                if (!toolAnnotation.arguments().isEmpty()) {
                    reportInvalidUsage(toolAnnotation, "@tool does not accept any arguments");
                }
            }
        }

        private void validateIconUsage(@NotNull Node annotatedNode) {
            var icons = findAnnotationsByName(annotatedNode, "icon");
            for (var index = 0; index < icons.size(); index++) {
                var icon = icons.get(index);
                if (!(annotatedNode instanceof SourceFile)) {
                    reportInvalidUsage(icon,
                            "@icon can only be used at the top of the script, before \"extends\" and \"class_name\"");
                } else if (index != 0) {
                    reportInvalidUsage(icon, "@icon can only be used once per script");
                } else {
                    switch (FrontendIconAnnotationSupport.evaluate(icon.arguments(), scriptIconResPath)) {
                        case Evaluation.Invalid(var reason) -> reportInvalidUsage(icon, reason);
                        case Evaluation.WithoutBase _ -> diagnosticManager.warning(
                                "sema.icon_path_without_base",
                                "Skipping relative @icon without a script resource path. Use a res:// icon path, "
                                        + "compile project.godot, or provide a res:// displayPath.",
                                sourcePath, icon.range());
                        case Evaluation.Resolved _ -> {
                        }
                    }
                }
            }
        }

        private boolean lacksNodeBase(@NotNull ClassDef classDef) {
            Objects.requireNonNull(classDef, "classDef must not be null");
            return !classRegistry.checkAssignable(
                    new GdObjectType(classDef.getName()),
                    new GdObjectType("Node")
            );
        }

        private void reportInvalidUsage(
                @NotNull FrontendGdAnnotation annotation,
                @NotNull String message
        ) {
            Objects.requireNonNull(annotation, "annotation must not be null");
            Objects.requireNonNull(message, "message must not be null");
            diagnosticManager.error(
                    ANNOTATION_USAGE_CATEGORY,
                    message,
                    sourcePath,
                    annotation.range()
            );
        }

        private @NotNull List<FrontendGdAnnotation> findAnnotationsByName(@NotNull Node annotatedNode, @NotNull String name) {
            return analysisData.annotationsByAst().getOrDefault(annotatedNode, List.of()).stream()
                    .filter(annotation -> annotation.name().equals(name))
                    .filter(this::hasUsableSource)
                    .toList();
        }

        private void assertPublishedClassScope(@NotNull Node classOwner) {
            var publishedScope = scopesByAst.get(Objects.requireNonNull(classOwner, "classOwner must not be null"));
            if (publishedScope instanceof ClassScope) {
                return;
            }
            throw new IllegalStateException("Class scope has not been published for node: " + classOwner.getClass().getSimpleName());
        }
    }
}
