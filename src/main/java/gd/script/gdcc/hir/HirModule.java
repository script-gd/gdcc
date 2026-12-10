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
/// Declaration lists are read-only. Bodies keep their own lifecycle; consumers must
/// check that a body is still frozen and that the facts used to validate it remain valid.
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

    /// Revalidates this same module and runs a synchronous consumer while all bodies remain frozen.
    /// Callers serialize access and keep the type graph and facts unchanged through the callback.
    /// Recursive validated reads of this module are not allowed.
    public <T> T readValidated(@NotNull HirInstructionFacts facts,
                               @NotNull Function<? super HirModule, ? extends T> consumer) {
        if (readingValidated) {
            throw new IllegalStateException("Module '" + name + "' is already in a validated read");
        }
        Objects.requireNonNull(facts, "facts");
        Objects.requireNonNull(consumer, "consumer");
        readingValidated = true;
        try {
            return HirModuleBuilder.readValidated(this, facts, consumer);
        } finally {
            readingValidated = false;
        }
    }
}
