package gd.script.gdcc.frontend.sema;

import dev.superice.gdparser.frontend.ast.FunctionDeclaration;
import dev.superice.gdparser.frontend.ast.Node;
import dev.superice.gdparser.frontend.ast.PropertyAccessor;
import dev.superice.gdparser.frontend.ast.PropertyBlockAccessor;
import dev.superice.gdparser.frontend.ast.PropertyReferenceAccessor;
import dev.superice.gdparser.frontend.ast.VariableDeclaration;
import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.frontend.sema.analyzer.support.FrontendVariantBoundaryCompatibility;
import gd.script.gdcc.lir.LirClassDef;
import gd.script.gdcc.lir.LirFunctionDef;
import gd.script.gdcc.lir.LirParameterDef;
import gd.script.gdcc.lir.LirPropertyDef;
import gd.script.gdcc.scope.ClassRegistry;
import gd.script.gdcc.type.GdFloatType;
import gd.script.gdcc.type.GdIntType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;
import gd.script.gdcc.type.GdVoidType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/// Binds only properties admitted by the skeleton. In particular, parser recovery can retain a
/// seemingly valid reference on a rejected property; that reference must not start a lookup.
final class FrontendPropertyAccessorBinder {
    private final ClassRegistry registry;
    private final FrontendAnalysisData data;
    private final DiagnosticManager diagnostics;
    private final Set<String> instanceAccessorNames = new HashSet<>();
    private final IdentityHashMap<LirFunctionDef, AncestorMethods> directAncestors = new IdentityHashMap<>();

    FrontendPropertyAccessorBinder(@NotNull ClassRegistry registry, @NotNull FrontendAnalysisData data,
                                   @NotNull DiagnosticManager diagnostics) {
        this.registry = registry;
        this.data = data;
        this.diagnostics = diagnostics;
    }

    void bind(@NotNull List<FrontendSourceClassRelation> sources) {
        for (var source : sources) {
            for (var owner : source.allClassDefs()) {
                for (var property : owner.getProperties()) {
                    var origin = data.declarationOrigins().get(property);
                    var variable = (VariableDeclaration) origin.declarationNode();
                    if (!variable.accessors().isEmpty()) {
                        bindProperty(owner, property, variable, origin.sourcePath());
                    }
                }
            }
        }
        if (instanceAccessorNames.isEmpty()) {
            return;
        }

        // Source order is not inheritance order. Collect overrides against direct declarations
        // only, so a middle class processed first cannot duplicate a grandparent's bindings.
        var overrides = new ArrayList<FrontendPropertyAccessorBinding>();
        for (var source : sources) {
            for (var owner : source.allClassDefs()) {
                var candidatesByName = new LinkedHashMap<String, List<LirFunctionDef>>();
                for (var method : owner.getFunctions()) {
                    if (!method.isStatic() && instanceAccessorNames.contains(method.getName())) {
                        candidatesByName.computeIfAbsent(method.getName(), _ -> new ArrayList<>()).add(method);
                    }
                }
                for (var candidates : candidatesByName.values()) {
                    collectOverrides(owner, candidates, overrides);
                }
            }
        }
        overrides.forEach(data::recordAccessorImplementation);
    }

    private void bindProperty(@NotNull LirClassDef owner, @NotNull LirPropertyDef property,
                              @NotNull VariableDeclaration variable, @NotNull Path sourcePath) {
        FrontendPropertyAccessorBinding getter = null;
        FrontendPropertyAccessorBinding setter = null;
        for (var accessor : variable.accessors()) {
            var function = switch (accessor) {
                case PropertyBlockAccessor block -> inlineShell(property, block, sourcePath);
                case PropertyReferenceAccessor ref -> resolveReference(owner, ref, sourcePath);
            };
            if (function == null) {
                continue;
            }
            var error = signatureError(property, accessor.kind(), function);
            if (error != null) {
                report(sourcePath, accessor, error);
                continue;
            }
            if (!property.isStatic() && accessor instanceof PropertyReferenceAccessor) {
                instanceAccessorNames.add(function.getName());
                var ancestors = directAncestors.computeIfAbsent(function, _ -> ancestorMethods(owner, function.getName()));
                if (ancestors.ambiguousNearest()) {
                    // The override pass diagnoses the method once. Its references inherit
                    // that failure instead of publishing a binding descendants could use.
                    var method = data.declarationOrigins().get(function).declarationNode();
                    data.recordPropagatedFailureOrigin(accessor, method, null);
                    continue;
                }
            }
            var binding = new FrontendPropertyAccessorBinding(accessor, property, function);
            if (accessor.kind() == PropertyAccessor.Kind.GET) {
                property.setGetterFunc(function.getName());
                getter = binding;
            } else {
                property.setSetterFunc(function.getName());
                setter = binding;
            }
            data.recordPropertyAccessor(binding);
        }
        if (property.getType() instanceof GdVariantType
                && getter != null && getter.accessor() instanceof PropertyReferenceAccessor
                && setter != null && setter.accessor() instanceof PropertyReferenceAccessor) {
            var result = getter.function().getReturnType();
            var parameter = parameterType(setter.function());
            if (!compatiblePair(result, parameter)) {
                report(sourcePath, getter.accessor(),
                        "Getter with type \"%s\" cannot be used along with setter of type \"%s\"."
                                .formatted(result.getTypeName(), parameter.getTypeName()));
            }
        }
    }

    private @NotNull LirFunctionDef inlineShell(@NotNull LirPropertyDef property, @NotNull PropertyBlockAccessor block,
                                               @NotNull Path sourcePath) {
        var prefix = switch (block.kind()) {
            case GET -> FrontendSyntheticPropertyHelperSupport.PROPERTY_GETTER_PREFIX;
            case SET -> FrontendSyntheticPropertyHelperSupport.PROPERTY_SETTER_PREFIX;
        };
        var function = new LirFunctionDef(prefix + property.getName());
        function.setStatic(property.isStatic());
        // Static storage has no ClassDB property. Publishing its inline helper would
        // occupy the registration name of a subclass's same-named instance accessor.
        function.setHidden(property.isStatic());
        if (block.parameter() == null) {
            function.setReturnType(property.getType());
        } else {
            function.addParameter(new LirParameterDef(block.parameter().name(), property.getType(), null, function));
        }
        data.declarationOrigins().put(function, new FrontendDeclarationOrigin(block, sourcePath));
        return function;
    }

    private @Nullable LirFunctionDef resolveReference(@NotNull LirClassDef owner, @NotNull PropertyReferenceAccessor ref,
                                                     @NotNull Path sourcePath) {
        var name = ref.target().name();
        var direction = ref.kind() == PropertyAccessor.Kind.GET ? "Getter" : "Setter";
        LirFunctionDef match = null;
        for (var method : owner.getFunctions()) {
            if (!method.getName().equals(name)) {
                continue;
            }
            // A property records a method name, not an overload index.
            if (match != null) {
                report(sourcePath, ref, "%s \"%s\" is ambiguous.".formatted(direction, name));
                return null;
            }
            match = method;
        }
        if (match == null) {
            report(sourcePath, ref, "%s \"%s\" not found.".formatted(direction, name));
        }
        return match;
    }

    private @Nullable String signatureError(@NotNull LirPropertyDef property, @NotNull PropertyAccessor.Kind kind,
                                            @NotNull LirFunctionDef function) {
        var getter = kind == PropertyAccessor.Kind.GET;
        var direction = getter ? "getter" : "setter";
        var name = function.getName();
        // An unannotated static constructor can otherwise look like a zero-argument Variant getter.
        if (property.isStatic() && function.isStatic() && name.equals("_static_init")) {
            return "Static constructor \"_static_init\" cannot be used as a property accessor.";
        }
        if (function.isVararg()) {
            return "Function \"%s\" cannot be used as %s because it is variadic.".formatted(name, direction);
        }
        if (function.getParameterCount() != (getter ? 0 : 1)) {
            return "Function \"%s\" cannot be used as %s because of its signature.".formatted(name, direction);
        }
        if (function.isStatic() != property.isStatic()) {
            return "Function \"%s\" and property \"%s\" must have the same staticness.".formatted(name, property.getName());
        }
        var type = getter ? function.getReturnType() : parameterType(function);
        if (getter && type instanceof GdVoidType) {
            return "Getter \"%s\" cannot return void.".formatted(name);
        }
        // For object declarations both ends must name the property class or a subtype. This is
        // deliberately not the setter's call direction, which may require a checked downcast.
        var declared = property.getType();
        var compatible = getter || type instanceof GdObjectType && declared instanceof GdObjectType
                ? accepts(type, declared)
                : accepts(declared, type);
        return compatible ? null : "Incompatible %s type \"%s\" for property \"%s\" of type \"%s\"."
                .formatted(direction, type.getTypeName(), property.getName(), declared.getTypeName());
    }

    private boolean compatiblePair(@NotNull GdType result, @NotNull GdType parameter) {
        // This tests agreement between declarations, not a conversion at a call site.
        // Only the object contract is directional: the setter may be more specific.
        if (result instanceof GdObjectType && parameter instanceof GdObjectType) {
            return registry.checkAssignable(parameter, result);
        }
        return accepts(result, parameter) || accepts(parameter, result);
    }

    private boolean accepts(@NotNull GdType from, @NotNull GdType to) {
        return from instanceof GdFloatType && to instanceof GdIntType
                || FrontendVariantBoundaryCompatibility.determineFrontendBoundaryDecision(registry, from, to).allows();
    }

    private static @NotNull GdType parameterType(@NotNull LirFunctionDef setter) {
        return setter.getParameters().getFirst().getType();
    }

    /// @param methods same-name instance methods, nearest declaring class first
    /// @param ambiguousNearest whether the nearest declaring class has more than one candidate
    private record AncestorMethods(@NotNull List<LirFunctionDef> methods, boolean ambiguousNearest) {
    }

    private @NotNull AncestorMethods ancestorMethods(@NotNull LirClassDef owner, @NotNull String name) {
        var methods = new ArrayList<LirFunctionDef>();
        var ambiguousNearest = false;
        for (var parent = registry.resolveSuperclass(owner); parent instanceof LirClassDef base;
             parent = registry.resolveSuperclass(base)) {
            var nearestLayer = methods.isEmpty();
            for (var candidate : base.getFunctions()) {
                // Static name conflicts already belong to the class member collision check.
                if (!candidate.isStatic() && candidate.getName().equals(name)) {
                    methods.add(candidate);
                }
            }
            if (nearestLayer && methods.size() > 1) {
                ambiguousNearest = true;
            }
        }
        return new AncestorMethods(List.copyOf(methods), ambiguousNearest);
    }

    private void collectOverrides(@NotNull LirClassDef owner, @NotNull List<LirFunctionDef> candidates,
                                  @NotNull List<FrontendPropertyAccessorBinding> overrides) {
        var method = candidates.getFirst();
        var direct = directAncestors.get(method);
        var ancestors = direct != null ? direct : ancestorMethods(owner, method.getName());
        if (ancestors.methods().isEmpty()) {
            return;
        }
        var inherited = new ArrayList<FrontendPropertyAccessorBinding>();
        for (var candidate : ancestors.methods()) {
            var origin = data.declarationOrigins().get(candidate);
            if (origin != null) {
                inherited.addAll(data.accessorsFor(origin.declarationNode()));
            }
        }
        // A subclass may first use an ordinary virtual method as an accessor. Unrelated
        // hierarchies can use the same name without participating in accessor dispatch.
        if (inherited.isEmpty() && direct == null) {
            return;
        }
        if (candidates.size() > 1 || ancestors.ambiguousNearest()) {
            var conflict = data.declarationOrigins().get(candidates.size() > 1 ? candidates.get(1) : method);
            report(conflict.sourcePath(), conflict.declarationNode(),
                    "Accessor override \"%s\" is ambiguous.".formatted(method.getName()));
            return;
        }
        var nearest = ancestors.methods().getFirst();
        var origin = data.declarationOrigins().get(method);
        var error = overrideError(method, nearest, inherited);
        if (error != null) {
            report(origin.sourcePath(), origin.declarationNode(), error);
            return;
        }
        // An inherited accessor diagnoses suspension on its own implementation. Only
        // an ordinary parent needs a separate check once coroutine propagation ends.
        if (inherited.isEmpty()) {
            data.recordOrdinaryParentOfAccessor(origin.declarationNode(), nearest);
        }
        for (var binding : inherited) {
            overrides.add(new FrontendPropertyAccessorBinding(binding.accessor(), binding.property(), method));
        }
    }

    private @Nullable String overrideError(@NotNull LirFunctionDef method, @NotNull LirFunctionDef parent,
                                           @NotNull List<FrontendPropertyAccessorBinding> inherited) {
        for (var binding : inherited) {
            var error = signatureError(binding.property(), binding.accessor().kind(), method);
            if (error != null) {
                return error;
            }
        }
        if (method.isVararg() != parent.isVararg()
                || method.getParameterCount() != parent.getParameterCount()
                || !method.getReturnType().equals(parent.getReturnType())
                || method.getParameterCount() == 1 && !parameterType(method).equals(parameterType(parent))) {
            return "Accessor override \"%s\" must match the parent signature.".formatted(method.getName());
        }
        // Default-value helpers are not populated until after skeleton construction. The nearest
        // implementation may introduce a default that the original declaration did not have.
        if (hasParameterDefault(parent) && !hasParameterDefault(method)) {
            return "Accessor override \"%s\" cannot remove a parameter default.".formatted(method.getName());
        }
        return null;
    }

    private boolean hasParameterDefault(@NotNull LirFunctionDef method) {
        var origin = data.declarationOrigins().get(method);
        return origin != null && origin.declarationNode() instanceof FunctionDeclaration declaration
                && !declaration.parameters().isEmpty() && declaration.parameters().getFirst().defaultValue() != null;
    }

    private void report(@NotNull Path sourcePath, @NotNull Node anchor, @NotNull String message) {
        diagnostics.error("sema.class_skeleton", message, sourcePath, FrontendRange.fromAstRange(anchor.range()));
    }
}
