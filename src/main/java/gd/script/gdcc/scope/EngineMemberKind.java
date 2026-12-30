package gd.script.gdcc.scope;

import gd.script.gdcc.gdextension.ExtensionGdClass;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;

/// ClassDB names exposed by the current target's engine API.
public enum EngineMemberKind {
    METHOD("non-virtual method"), PROPERTY("property"), SIGNAL("signal"), CONSTANT("constant"),
    ENUM("enum"), ENUM_VALUE("enum value");

    public final String label;

    EngineMemberKind(String label) {
        this.label = label;
    }

    /// Checks one declaring layer. Virtual methods leave the name available to overrides.
    public static @Nullable EngineMemberKind declaredOn(@NotNull ExtensionGdClass type, @NotNull String name) {
        if (type.methods().stream().anyMatch(m -> !m.isVirtual() && name.equals(m.name()))) {
            return METHOD;
        }
        return declaredNonMethod(type, name);
    }

    /// A named accessor must be reachable by name when registered with ClassDB. Engine method
    /// overrides have a separate contract; only non-method names require a registration alias.
    public static boolean hasNonMethodAncestor(@NotNull ClassRegistry registry, @NotNull ClassDef owner,
                                               @NotNull String name) {
        var visited = new HashSet<String>();
        for (var layer = registry.resolveSuperclass(owner); layer != null && visited.add(layer.getName());
             layer = registry.resolveSuperclass(layer)) {
            if (layer instanceof ExtensionGdClass type && declaredNonMethod(type, name) != null) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable EngineMemberKind declaredNonMethod(ExtensionGdClass type, String name) {
        if (type.properties().stream().anyMatch(p -> name.equals(p.name()))) {
            return PROPERTY;
        }
        if (type.signals().stream().anyMatch(s -> name.equals(s.name()))) {
            return SIGNAL;
        }
        if (type.constants().stream().anyMatch(c -> name.equals(c.name()))) {
            return CONSTANT;
        }
        // ClassDB registers enum values as integer constants, but the API dump lists them separately.
        for (var group : type.enums()) {
            if (name.equals(group.name())) {
                return ENUM;
            }
            if (group.values().stream().anyMatch(v -> name.equals(v.name()))) {
                return ENUM_VALUE;
            }
        }
        return null;
    }
}
