package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.scope.ClassDef;
import gd.script.gdcc.scope.ClassRegistry;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;

/// ClassDB has one inherited namespace. Diagnose collisions without withdrawing the
/// declaration: navigation and body analysis still need the child's own symbol.
final class FrontendMemberCollisionCheck {
    private enum Kind {
        METHOD("instance method"), STATIC_METHOD("static method"), PROPERTY("instance property"), SIGNAL("signal");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private FrontendMemberCollisionCheck() {
    }

    static void check(@NotNull List<FrontendSourceClassRelation> sources, @NotNull ClassRegistry registry,
                      @NotNull FrontendAnalysisData data, @NotNull DiagnosticManager diagnostics) {
        for (var source : sources) {
            for (var owner : source.allClassDefs()) {
                for (var method : owner.getFunctions()) {
                    if (!method.isHidden() && !method.isLambda() && !method.getName().equals("_init")) {
                        checkMember(owner, method.getName(), method.isStatic() ? Kind.STATIC_METHOD : Kind.METHOD,
                                data.declarationOrigins().get(method), registry, diagnostics);
                    }
                }
                for (var property : owner.getProperties()) {
                    if (!property.isStatic()) {
                        checkMember(owner, property.getName(), Kind.PROPERTY,
                                data.declarationOrigins().get(property), registry, diagnostics);
                    }
                }
                for (var signal : owner.getSignals()) {
                    checkMember(owner, signal.getName(), Kind.SIGNAL,
                            data.declarationOrigins().get(signal), registry, diagnostics);
                }
            }
        }
    }

    private static void checkMember(ClassDef owner, String name, Kind kind, FrontendDeclarationOrigin origin,
                                    ClassRegistry registry, DiagnosticManager diagnostics) {
        // Only methods own same-class cross-kind diagnostics, independent of declaration order.
        var visited = new HashSet<String>();
        for (var current = owner; current != null && visited.add(current.getName());
             current = registry.findGdccClass(current.getSuperName())) {
            var conflict = conflictKind(current, current == owner, name, kind);
            if (conflict != null) {
                diagnostics.error("sema.class_skeleton", "The " + kind.label + " '" + owner.getName() + "." + name
                                + "' conflicts with " + conflict.label + " '" + current.getName() + "." + name + "'",
                        origin.sourcePath(), FrontendRange.fromAstRange(origin.declarationNode().range()));
                return;
            }
        }
    }

    private static @Nullable Kind conflictKind(ClassDef current, boolean sameClass, String name, Kind kind) {
        if (sameClass && (kind == Kind.PROPERTY || kind == Kind.SIGNAL)) {
            return null;
        }
        for (var property : current.getProperties()) {
            if (!property.isStatic() && property.getName().equals(name)) {
                return Kind.PROPERTY;
            }
        }
        if (kind != Kind.SIGNAL && current.getSignals().stream().anyMatch(s -> s.getName().equals(name))) {
            return Kind.SIGNAL;
        }
        if (!sameClass) {
            for (var method : current.getFunctions()) {
                if (!method.getName().equals(name) || method.isHidden() || method.isLambda() || name.equals("_init")) {
                    continue;
                }
                if (!method.isStatic() && kind == Kind.METHOD) {
                    continue;
                }
                // Each class owns a separate static initializer; it is not a static override.
                if (method.isStatic() && kind == Kind.STATIC_METHOD && name.equals("_static_init")) {
                    continue;
                }
                return method.isStatic() ? Kind.STATIC_METHOD : Kind.METHOD;
            }
        }
        return null;
    }
}
