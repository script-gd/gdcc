package gd.script.gdcc.hir;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.verify.HirTypeVerifier;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/// Optional candidate types associated with a published HIR module's current body generations.
/// Site membership, type graph shape and structural uniqueness are checked, not compatibility
/// with the declared type. Attachment is not proof that a candidate is a possible value.
public final class HirInferredTypeMetadata {
    private HirInferredTypeMetadata() {
    }

    /// Identifies a declaration or a defined SSA value, not a display name or a wire ID.
    public sealed interface Site permits Site.Property, Site.Parameter, Site.Value {
        /// @param owner the exact canonical class name
        /// @param name  the local property name
        record Property(@NotNull String owner, @NotNull String name) implements Site {
        }

        /// @param owner    the exact canonical class name
        /// @param function the local function name
        /// @param index    the zero-based declaration signature position, including any receiver
        record Parameter(@NotNull String owner, @NotNull String function, int index) implements Site {
        }

        /// @param owner    the exact canonical class name
        /// @param function the local function name
        /// @param id       the actual definition identity in this function
        record Value(@NotNull String owner, @NotNull String function, @NotNull ValueId id) implements Site {
        }
    }

    /// @param types nonempty, unmodifiable list of borrowed type references in submission order
    public record InferredSet(@NotNull List<GdType> types) {
        public InferredSet {
            types = List.copyOf(types);
            if (types.isEmpty()) {
                throw new IllegalArgumentException("Inferred types must not be empty");
            }
        }
    }

    /// Collects candidate sets while the module's bodies are pinned.
    /// The callback is synchronous and must leave the shared type graphs unchanged.
    public static @NotNull CandidateBatch collect(@NotNull HirModule module,
                                                  @NotNull Consumer<Collector> fill) {
        Objects.requireNonNull(fill, "fill");
        return module.readValidated(pinned -> {
            var state = captureSites(pinned);
            var collector = new Collector(state);
            try {
                fill.accept(collector);
                return new CandidateBatch(state);
            } finally {
                collector.close();
            }
        });
    }

    /// Attaches a collected batch once, provided the module still has the captured body generations.
    public static @NotNull Snapshot attach(@NotNull CandidateBatch batch) {
        Objects.requireNonNull(batch, "batch");
        return batch.module.readValidated(module -> {
            if (batch.consumed) {
                throw new IllegalStateException("Inferred type batch for module '" + module.name()
                        + "' was already attached");
            }
            checkGenerations(module, batch.generations);
            var snapshot = new Snapshot(batch);
            batch.consumed = true;
            return snapshot;
        });
    }

    /// Receives candidate lists for the duration of a single [#collect] callback.
    public static final class Collector {
        private @Nullable CollectionState state;

        private Collector(@NotNull CollectionState state) {
            this.state = state;
        }

        /// Returns the pinned module being annotated.
        public @NotNull HirModule module() {
            return requireActive().module();
        }

        /// Sets the candidates for a site. The list is copied; its type elements are borrowed.
        public void put(@NotNull Site site, @NotNull List<GdType> candidates) {
            var active = requireActive();
            Objects.requireNonNull(site, "site");
            if (!active.sites().contains(site)) {
                throw unknownSite(active.module(), site);
            }
            var position = sitePosition(active.module(), site);
            if (candidates.isEmpty()) {
                throw new IllegalArgumentException(position + ": inferred types must not be empty");
            }
            var inferred = new InferredSet(candidates);
            checkCandidateSet(inferred.types(), position);
            active.annotations().put(site, inferred);
        }

        private @NotNull CollectionState requireActive() {
            if (state == null) {
                throw new IllegalStateException("Inferred type collector is no longer active");
            }
            return state;
        }

        private void close() {
            state = null;
        }
    }

    /// A single-use collection of annotation data for the captured module and body generations.
    /// Discard the batch before changing shared type graphs.
    public static final class CandidateBatch {
        private final HirModule module;
        private final Map<HirFunction, Object> generations;
        private final Set<Site> sites;
        private final Map<Site, InferredSet> annotations;
        private boolean consumed;

        private CandidateBatch(CollectionState state) {
            module = state.module();
            generations = Map.copyOf(state.generations());
            sites = Set.copyOf(state.sites());
            annotations = Map.copyOf(state.annotations());
        }
    }

    /// Attached candidates. Callers must invalidate this snapshot before changing shared types.
    public static final class Snapshot {
        private final HirModule module;
        private final Map<HirFunction, Object> generations;
        private final Set<Site> sites;
        private final Map<Site, InferredSet> annotations;
        private boolean invalidated;

        private Snapshot(CandidateBatch batch) {
            module = batch.module;
            generations = batch.generations;
            annotations = batch.annotations;
            sites = batch.sites;
        }

        /// Returns the base module without its candidate annotations.
        public @NotNull HirModule module() {
            return module;
        }

        /// Returns null for an unannotated site. An invalid site is not an unknown candidate set.
        public @Nullable InferredSet find(@NotNull Site site) {
            checkCurrent();
            Objects.requireNonNull(site, "site");
            if (!sites.contains(site)) {
                throw unknownSite(module, site);
            }
            return annotations.get(site);
        }

        /// Permanently invalidates this snapshot. Previously returned types remain borrowed references.
        public void invalidate() {
            invalidated = true;
        }

        private void checkCurrent() {
            if (invalidated) {
                throw new IllegalStateException("Inferred types for module '" + module.name() + "' are invalidated");
            }
            checkGenerations(module, generations);
        }
    }

    /// Captures site membership from the currently pinned and validated module view.
    private static CollectionState captureSites(HirModule module) {
        var sites = new HashSet<Site>();
        var generations = new IdentityHashMap<HirFunction, Object>();
        for (var owner : module.classes()) {
            for (var property : owner.properties()) {
                sites.add(new Site.Property(owner.name(), property.name()));
            }
            for (var function : owner.functions()) {
                for (var index = 0; index < function.parameters().size(); index++) {
                    var site = new Site.Parameter(owner.name(), function.name(), index);
                    sites.add(site);
                }
                var body = function.body();
                if (body == null) {
                    continue;
                }
                generations.put(body, body.generationToken());
                for (var block : body.blocks()) {
                    for (var def : block.parameters()) {
                        sites.add(new Site.Value(owner.name(), function.name(), def.id()));
                    }
                    for (var instruction : block.instructions()) {
                        for (var result : instruction.results()) {
                            var def = (HirDef) result;
                            sites.add(new Site.Value(owner.name(), function.name(), def.id()));
                        }
                    }
                }
            }
        }
        return new CollectionState(module, sites, generations, new HashMap<>());
    }

    private static void checkCandidateSet(List<GdType> candidates, String position) {
        for (var index = 0; index < candidates.size(); index++) {
            var candidate = candidates.get(index);
            var at = position + ", candidate " + (index + 1);
            try {
                HirTypeVerifier.checkShape(candidate, at);
            } catch (InvalidHirFunctionException failure) {
                throw new IllegalArgumentException(failure.getMessage(), failure);
            }
            for (var previous = 0; previous < index; previous++) {
                if (HirTypeVerifier.sameShape(candidates.get(previous), candidate)) {
                    throw new IllegalArgumentException(at + ": duplicate inferred type");
                }
            }
        }
    }

    private static void checkGenerations(HirModule module, Map<HirFunction, Object> generations) {
        for (var entry : generations.entrySet()) {
            var body = entry.getKey();
            if (body.generationToken() != entry.getValue()) {
                throw new IllegalStateException("Stale inferred types for module '" + module.name()
                        + "' after function '" + body.name() + "' was thawed");
            }
        }
    }

    private static IllegalArgumentException unknownSite(HirModule module, Site site) {
        return new IllegalArgumentException(sitePosition(module, site) + ": unknown inferred type site");
    }

    private static String sitePosition(HirModule module, Site site) {
        var prefix = "Module '" + module.name() + "', class ";
        return switch (site) {
            case Site.Property(var owner, var name) -> prefix + "'" + owner + "', property '" + name + "'";
            case Site.Parameter(var owner, var function, var index) ->
                    prefix + "'" + owner + "', function '" + function + "', signature parameter index " + index;
            case Site.Value(var owner, var function, _) ->
                    prefix + "'" + owner + "', function '" + function + "', SSA value";
        };
    }

    private record CollectionState(HirModule module, Set<Site> sites,
                                   Map<HirFunction, Object> generations, Map<Site, InferredSet> annotations) {
    }
}
