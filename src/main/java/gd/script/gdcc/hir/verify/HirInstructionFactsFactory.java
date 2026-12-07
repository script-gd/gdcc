package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.scope.ClassRegistry;
import org.jetbrains.annotations.NotNull;

/// Factory bridge for [HirInstructionFacts], without exposing the concrete registry view.
public final class HirInstructionFactsFactory {
    private HirInstructionFactsFactory() {
    }

    public static @NotNull HirInstructionFacts empty() {
        return ClassRegistryHirInstructionFacts.empty();
    }

    public static @NotNull HirInstructionFacts fromClassRegistry(@NotNull ClassRegistry registry) {
        return ClassRegistryHirInstructionFacts.fromClassRegistry(registry);
    }
}
