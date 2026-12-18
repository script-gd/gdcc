package gd.script.gdcc.hir;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/// A module published after validation of its declarations and bodies.
///
/// Declaration lists and records are structurally immutable, not deep snapshots of
/// their shared type expressions. A pinned read keeps the bodies frozen only for the
/// duration of its callback; callers must keep shared types stable during the read.
public final class HirModule {
    private final String name;
    private final List<HirClass> classes;
    private final Map<String, HirClass> classesByName;
    private boolean readingValidated;

    HirModule(@NotNull String name, @NotNull List<HirClass> classes) {
        this.name = name;
        this.classes = List.copyOf(classes);
        var index = new HashMap<String, HirClass>();
        for (var declaration : this.classes) {
            index.put(declaration.name(), declaration);
        }
        classesByName = Map.copyOf(index);
    }

    public @NotNull String name() {
        return name;
    }

    public @NotNull List<HirClass> classes() {
        return classes;
    }

    /// Looks up a local class by its exact canonical name.
    public @Nullable HirClass findClass(@NotNull String canonicalName) {
        return classesByName.get(canonicalName);
    }

    /// Checks structural consistency and pins every body during a synchronous, non-reentrant read.
    public <T> T readValidated(@NotNull Function<? super HirModule, ? extends T> consumer) {
        if (readingValidated) {
            throw new IllegalStateException("Module '" + name + "' is already in a validated read");
        }
        Objects.requireNonNull(consumer, "consumer");
        readingValidated = true;
        try {
            return HirModuleBuilder.readValidated(this, consumer);
        } finally {
            readingValidated = false;
        }
    }
}
