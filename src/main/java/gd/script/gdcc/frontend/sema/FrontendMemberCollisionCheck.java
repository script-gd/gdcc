package gd.script.gdcc.frontend.sema;

import gd.script.gdcc.frontend.diagnostic.DiagnosticManager;
import gd.script.gdcc.frontend.diagnostic.FrontendRange;
import gd.script.gdcc.gdextension.ExtensionGdClass;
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

    private enum EngineKind {
        METHOD("non-virtual method"), PROPERTY("property"), SIGNAL("signal"), CONSTANT("constant"),
        ENUM("enum"), ENUM_VALUE("enum value");

        final String label;

        EngineKind(String label) {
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
        var current = owner;
        while (current != null && visited.add(current.getName())) {
            var conflict = conflictKind(current, current == owner, name, kind);
            if (conflict != null) {
                diagnostics.error("sema.class_skeleton", "The " + kind.label + " '" + owner.getName() + "." + name
                                + "' conflicts with " + conflict.label + " '" + current.getName() + "." + name + "'",
                        origin.sourcePath(), FrontendRange.fromAstRange(origin.declarationNode().range()));
                return;
            }
            var parent = registry.resolveSuperclass(current);
            if (parent instanceof ExtensionGdClass engine) {
                if (registry.godotVersion().uniqueClassMemberNames) {
                    checkEngineMember(owner, name, kind, origin, registry, diagnostics, engine);
                }
                return;
            }
            current = parent;
        }
    }

    private static void checkEngineMember(ClassDef owner, String name, Kind kind, FrontendDeclarationOrigin origin,
                                          ClassRegistry registry, DiagnosticManager diagnostics, ExtensionGdClass engine) {
        // Inspect each declaring layer, not the derived type: the diagnostic must identify
        // the actual owner even when several script and engine classes lie in between.
        for (ClassDef layer = engine; layer instanceof ExtensionGdClass type; layer = registry.resolveSuperclass(type)) {
            var occupied = engineMemberKind(type, name);
            if (occupied == null) {
                continue;
            }
            var message = "The " + kind.label + " '" + owner.getName() + "." + name
                    + "' conflicts with engine " + occupied.label + " '" + type.name() + "." + name + "'";
            var range = FrontendRange.fromAstRange(origin.declarationNode().range());
            if ((kind == Kind.METHOD || kind == Kind.STATIC_METHOD) && occupied != EngineKind.METHOD) {
                diagnostics.warning("sema.class_skeleton", message
                        + "; direct calls work, but Godot cannot look up this method by name", origin.sourcePath(), range);
            } else {
                diagnostics.error("sema.class_skeleton", message, origin.sourcePath(), range);
            }
            return;
        }
    }

    private static @Nullable EngineKind engineMemberKind(ExtensionGdClass type, String name) {
        if (type.methods().stream().anyMatch(m -> !m.isVirtual() && name.equals(m.name()))) {
            return EngineKind.METHOD;
        }
        if (type.properties().stream().anyMatch(p -> name.equals(p.name()))) {
            return EngineKind.PROPERTY;
        }
        if (type.signals().stream().anyMatch(s -> name.equals(s.name()))) {
            return EngineKind.SIGNAL;
        }
        if (type.constants().stream().anyMatch(c -> name.equals(c.name()))) {
            return EngineKind.CONSTANT;
        }
        // ClassDB registers enum values as integer constants, but the API dump lists them separately.
        for (var group : type.enums()) {
            if (name.equals(group.name())) {
                return EngineKind.ENUM;
            }
            if (group.values().stream().anyMatch(v -> name.equals(v.name()))) {
                return EngineKind.ENUM_VALUE;
            }
        }
        return null;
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
