package gd.script.gdcc.hir.verify;

import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/// Renders validated types for mismatch diagnostics without duplicating shared subgraphs.
final class HirTypeDescription {
    private sealed interface Part {}

    private record Type(@NotNull GdType type) implements Part {}

    private record Text(String text) implements Part {}

    private static final class Anchor {
        private final int offset;
        private int reference;

        private Anchor(int offset) {
            this.offset = offset;
        }
    }

    private final ArrayDeque<Part> pending = new ArrayDeque<>();
    private final StringBuilder text = new StringBuilder();
    private final IdentityHashMap<GdType, Anchor> seen = new IdentityHashMap<>();
    private final List<Anchor> anchors = new ArrayList<>();
    private int references;

    private HirTypeDescription() {
    }

    static @NotNull String describe(@NotNull GdType type) {
        var description = new HirTypeDescription();
        description.pending.push(new Type(type));
        while (!description.pending.isEmpty()) {
            switch (description.pending.pop()) {
                case Type(var node) -> description.appendType(node);
                case Text(var literal) -> description.text.append(literal);
            }
        }
        return description.withReferences();
    }

    private void appendType(@NotNull GdType type) {
        switch (type) {
            case GdArrayType array -> {
                if (start(type, "Array[")) {
                    pending.push(new Text("]"));
                    pending.push(new Type(array.getValueType()));
                }
            }
            case GdDictionaryType dictionary -> {
                if (start(type, "Dictionary[")) {
                    pending.push(new Text("]"));
                    pending.push(new Type(dictionary.getValueType()));
                    pending.push(new Text(", "));
                    pending.push(new Type(dictionary.getKeyType()));
                }
            }
            case GdObjectType(var className) -> {
                if (start(type, "Object '")) {
                    text.append(className).append('\'');
                }
            }
            case GdSignalType(var parameters) -> {
                if (start(type, "Signal(parameters=")) {
                    pending.push(new Text(")"));
                    appendParameters(parameters);
                }
            }
            case GdCallableType callable -> {
                if (start(type, "Callable(arguments=")) {
                    pending.push(new Text(", native=" + callable.nativeCallable + ")"));
                    pending.push(new Type(callable.returnType));
                    pending.push(new Text(", return="));
                    appendParameters(callable.arguments);
                }
            }
            // The remaining names are leaves or Packed forms with scalar/vector elements.
            default -> text.append(type.getTypeName());
        }
    }

    private void appendParameters(@Nullable List<GdType> parameters) {
        if (parameters == null) {
            text.append("unknown");
            return;
        }
        text.append('[');
        pending.push(new Text("]"));
        for (var iterator = parameters.listIterator(parameters.size()); iterator.hasPrevious(); ) {
            pending.push(new Type(iterator.previous()));
            if (iterator.hasPrevious()) {
                pending.push(new Text(", "));
            }
        }
    }

    private boolean start(@NotNull GdType type, String prefix) {
        var anchor = seen.get(type);
        if (anchor == null) {
            var first = new Anchor(text.length());
            seen.put(type, first);
            anchors.add(first);
            text.append(prefix);
            return true;
        }
        if (anchor.reference == 0) {
            anchor.reference = ++references;
        }
        text.append('#').append(anchor.reference);
        return false;
    }

    private String withReferences() {
        if (references == 0) {
            return text.toString();
        }
        // Insert #n= once, at the first appearance of each reused type, copying the text in order.
        var result = new StringBuilder();
        var offset = 0;
        for (var anchor : anchors) {
            if (anchor.reference != 0) {
                result.append(text, offset, anchor.offset).append('#').append(anchor.reference).append('=');
                offset = anchor.offset;
            }
        }
        return result.append(text, offset, text.length()).toString();
    }
}
