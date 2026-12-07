package gd.script.gdcc.scope.resolver;

import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/// Shared ranking operations for already applicable overloads. Callers decide applicability
/// and which preferences belong to their dispatch route.
public final class ScopeOverloadSelection {
    private ScopeOverloadSelection() {
    }

    public static <T> @NotNull List<T> nearestOwner(@NotNull List<T> candidates,
                                                    @NotNull ToIntFunction<T> distance) {
        var nearest = candidates.stream().mapToInt(distance).min().orElse(0);
        return candidates.stream().filter(candidate -> distance.applyAsInt(candidate) == nearest).toList();
    }

    public static <T> @NotNull List<T> prefer(@NotNull List<T> candidates, @NotNull Predicate<T> preferred) {
        var pool = candidates.stream().filter(preferred).toList();
        return pool.isEmpty() ? candidates : pool;
    }

    /// Returns the sole undominated candidate. Equal declarations remain distinct candidates.
    public static <T> @Nullable T uniqueMostSpecific(@NotNull List<T> candidates,
                                                     @NotNull BiPredicate<T, T> moreSpecific) {
        T selected = null;
        for (var candidate : candidates) {
            var dominated = false;
            for (var other : candidates) {
                if (candidate != other && moreSpecific.test(other, candidate)) {
                    dominated = true;
                    break;
                }
            }
            if (dominated) {
                continue;
            }
            if (selected != null) {
                return null;
            }
            selected = candidate;
        }
        return selected;
    }

    /// Compares the worst rank, then total rank, then per-position preference. A null parameter
    /// represents an argument outside the fixed prefix. Sum uses long to accommodate large ranks.
    public static boolean isStrictlyMoreSpecific(
            @NotNull List<GdType> actualTypes,
            @NotNull IntFunction<@Nullable GdType> candidateParameter,
            @NotNull IntFunction<@Nullable GdType> baselineParameter,
            @NotNull ScopeMethodResolver.ParameterCompatibilityRank rank
    ) {
        var candidateMin = Integer.MAX_VALUE;
        var baselineMin = Integer.MAX_VALUE;
        long candidateSum = 0;
        long baselineSum = 0;
        var strictlyBetter = false;
        var strictlyWorse = false;
        for (var index = 0; index < actualTypes.size(); index++) {
            var actual = actualTypes.get(index);
            var candidate = candidateParameter.apply(index);
            var baseline = baselineParameter.apply(index);
            int preference;
            if (candidate == null) {
                preference = baseline == null ? 0 : -1;
            } else if (baseline == null) {
                preference = 1;
            } else {
                preference = Integer.compare(rank.rank(index, actual, candidate), rank.rank(index, actual, baseline));
            }
            var candidateRank = candidate == null ? 0 : rank.rank(index, actual, candidate);
            var baselineRank = baseline == null ? 0 : rank.rank(index, actual, baseline);
            candidateMin = Math.min(candidateMin, candidateRank);
            baselineMin = Math.min(baselineMin, baselineRank);
            candidateSum += candidateRank;
            baselineSum += baselineRank;
            strictlyBetter |= preference > 0;
            strictlyWorse |= preference < 0;
        }
        if (candidateMin != baselineMin) {
            return candidateMin > baselineMin;
        }
        if (candidateSum != baselineSum) {
            return candidateSum > baselineSum;
        }
        return strictlyBetter && !strictlyWorse;
    }
}
