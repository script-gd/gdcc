package gd.script.gdcc.hir.verify;

import gd.script.gdcc.hir.HirInstructionFacts;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdVariantType;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/// Checks whether an already materialized value fits a declared call parameter without conversion.
final class HirCallValueCompatibility {
    private HirCallValueCompatibility() {
    }

    static boolean isCompatible(GdType actual, GdType expected, HirInstructionFacts facts) {
        if (actual == expected) {
            return true;
        }
        var pending = new ArrayDeque<TypePair>();
        var visited = new IdentityHashMap<GdType, Set<GdType>>();
        pending.push(new TypePair(actual, expected, false));
        while (!pending.isEmpty()) {
            var pair = pending.pop();
            var source = pair.source();
            var target = pair.target();
            if (source == target || (pair.containerMember() && target instanceof GdVariantType)) {
                continue;
            }
            if (!visited.computeIfAbsent(source, _ -> Collections.newSetFromMap(new IdentityHashMap<>(1))).add(target)) {
                continue;
            }
            if (source instanceof GdArrayType left && target instanceof GdArrayType right) {
                pending.push(new TypePair(left.getValueType(), right.getValueType(), true));
            } else if (source instanceof GdDictionaryType left && target instanceof GdDictionaryType right) {
                pending.push(new TypePair(left.getValueType(), right.getValueType(), true));
                pending.push(new TypePair(left.getKeyType(), right.getKeyType(), true));
            } else if (!HirTypeVerifier.sameValidatedType(source, target)
                    && !(source instanceof GdObjectType from && target instanceof GdObjectType to
                    && HirTypeInstructionVerifier.findObjectUpcastDistance(from, to, facts) >= 0)) {
                return false;
            }
        }
        return true;
    }

    /// @param source          the type of the already materialized value or member
    /// @param target          the expected type
    /// @param containerMember whether a Variant target can act as a container wildcard
    private record TypePair(GdType source, GdType target, boolean containerMember) {
    }
}
