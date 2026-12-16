package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.verify.HirTypeVerifier;
import gd.script.gdcc.type.GdArrayType;
import gd.script.gdcc.type.GdCallableType;
import gd.script.gdcc.type.GdDictionaryType;
import gd.script.gdcc.type.GdObjectType;
import gd.script.gdcc.type.GdSignalType;
import gd.script.gdcc.type.GdType;
import gd.script.gdcc.type.GdccCoroStateType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/// Converts between HIR types and the canonical text of a v1 XML type attribute.
final class HirXmlTypeCodec {
    private static final String SEPARATOR = ", ";
    private static final String COROUTINE_STATE = "GdccCoroState";

    private HirXmlTypeCodec() {
    }

    /// Returns lossless type text before XML escaping.
    static @NotNull String encode(@NotNull GdType type, @NotNull String position) {
        return new Encoder().encode(type, new Position(null, position));
    }

    /// Parses type syntax without resolving names or checking its use in a declaration.
    static @NotNull GdType decode(@NotNull String attributeText, @NotNull String position) {
        return new Decoder(attributeText).decode(new Position(null, position));
    }

    /// The internal state is a standalone SSA value, not a declaration or container element type.
    static @NotNull String encodeDefinition(@NotNull GdType type, @NotNull String position) {
        return type instanceof GdccCoroStateType ? COROUTINE_STATE : encode(type, position);
    }

    static @NotNull GdType decodeDefinition(@NotNull String attributeText, @NotNull String position) {
        return COROUTINE_STATE.equals(attributeText) ? GdccCoroStateType.CORO_STATE : decode(attributeText, position);
    }

    private static boolean isReservedTypeName(String name) {
        return switch (name) {
            case "Callable", "Signal", COROUTINE_STATE -> true;
            default -> false;
        };
    }

    private static final class Encoder {
        private final StringBuilder text = new StringBuilder();
        private final ArrayDeque<Step> pending = new ArrayDeque<>();
        private final Set<GdType> active = Collections.newSetFromMap(new IdentityHashMap<>());

        private String encode(GdType type, Position position) {
            pending.push(new TypePart(type, position));
            while (!pending.isEmpty()) {
                switch (pending.pop()) {
                    case TypePart(var value, var at) -> appendType(value, at);
                    case Parameters(var iterator, var ordinal, var at) -> appendParameter(iterator, ordinal, at);
                    case FinishType(var value, var suffix) -> {
                        text.append(suffix);
                        active.remove(value);
                    }
                    case Text(var value) -> text.append(value);
                }
            }
            return text.toString();
        }

        private void appendType(@Nullable GdType type, Position position) {
            if (type == null) {
                throw position.invalid("missing type");
            }
            var leaf = HirXmlLeafTypes.nameOf(type);
            if (leaf != null) {
                text.append(leaf);
                return;
            }
            switch (type) {
                case GdObjectType(var name) -> {
                    if (!HirTypeVerifier.isClassName(name)) {
                        throw position.invalid("expected an exact canonical Object class name");
                    }
                    if (HirXmlLeafTypes.typeOf(name) != null || isReservedTypeName(name)) {
                        throw position.invalid("Object class name '" + name + "' conflicts with a HIR type name");
                    }
                    text.append(name);
                }
                case GdArrayType array -> {
                    enterType(type, "Array[", "]", position);
                    pending.push(new TypePart(array.getValueType(), position.child(" array element")));
                }
                case GdDictionaryType dictionary -> {
                    enterType(type, "Dictionary[", "]", position);
                    pending.push(new TypePart(dictionary.getValueType(), position.child(" dictionary value")));
                    pending.push(new Text(SEPARATOR));
                    pending.push(new TypePart(dictionary.getKeyType(), position.child(" dictionary key")));
                }
                case GdSignalType(var parameters) -> {
                    enterType(type, "Signal[", "]", position);
                    pending.push(new Parameters(parameters.iterator(), 1, position.child(" Signal")));
                }
                case GdCallableType callable -> {
                    enterType(type, "Callable[", callable.nativeCallable ? ", true]" : ", false]", position);
                    pending.push(new TypePart(callable.returnType, position.child(" Callable return")));
                    var arguments = callable.arguments;
                    if (arguments == null) {
                        text.append("unknown, ");
                    } else {
                        text.append('[');
                        pending.push(new Text("], "));
                        pending.push(new Parameters(arguments.iterator(), 1, position.child(" Callable")));
                    }
                }
                default ->
                        throw position.invalid("no lossless HIR XML representation for " + type.getClass().getSimpleName());
            }
        }

        private void enterType(GdType type, String prefix, String suffix, Position position) {
            if (!active.add(type)) {
                throw position.invalid("type graph contains a cycle");
            }
            text.append(prefix);
            pending.push(new FinishType(type, suffix));
        }

        private void appendParameter(Iterator<GdType> iterator, int ordinal, Position position) {
            if (!iterator.hasNext()) {
                return;
            }
            if (ordinal > 1) {
                text.append(SEPARATOR);
            }
            pending.push(new Parameters(iterator, ordinal + 1, position));
            pending.push(new TypePart(iterator.next(), position.child(" parameter " + ordinal)));
        }
    }

    private static final class Decoder {
        private final String text;
        private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
        private int cursor;
        private GdType type;

        private Decoder(String text) {
            this.text = text;
        }

        private GdType decode(Position position) {
            readThen(position, () -> {
                if (cursor != text.length()) {
                    throw invalid(position, cursor, "unexpected trailing type text");
                }
            });
            while (!pending.isEmpty()) {
                pending.pop().run();
            }
            return type;
        }

        // Read one child and leave it in type for a continuation on the work stack, not the Java stack.
        private void readThen(Position position, Runnable next) {
            pending.push(next);
            pending.push(() -> readType(position));
        }

        private void readType(Position position) {
            var start = cursor;
            while (cursor < text.length()) {
                var codePoint = text.codePointAt(cursor);
                if (!Character.isUnicodeIdentifierPart(codePoint)) {
                    break;
                }
                cursor += Character.charCount(codePoint);
            }
            if (cursor == start) {
                throw invalid(position, start, "expected a type name");
            }
            var name = text.substring(start, cursor);
            if (take("[")) {
                switch (name) {
                    case "Array" -> readArray(position, start);
                    case "Dictionary" -> readDictionary(position, start);
                    case "Signal" -> {
                        var parameters = new ArrayList<GdType>();
                        readParameters(position.child(" Signal"), parameters, () -> type = new GdSignalType(parameters));
                    }
                    case "Callable" -> readCallable(position);
                    default -> throw invalid(position, start, "unknown bracketed type '" + name + "'");
                }
            } else {
                var leaf = HirXmlLeafTypes.typeOf(name);
                if (leaf != null) {
                    type = leaf;
                } else if (!isReservedTypeName(name) && HirTypeVerifier.isClassName(name)) {
                    type = new GdObjectType(name);
                } else {
                    throw invalid(position, start, "unknown type '" + name + "'");
                }
            }
        }

        private void readArray(Position position, int start) {
            var element = position.child(" array element");
            readThen(element, () -> {
                require("]", position);
                var array = new GdArrayType(type);
                if (array.isGenericArray()) {
                    throw invalid(position, start, "generic Array must use the bare 'Array' spelling");
                }
                type = array;
            });
        }

        private void readDictionary(Position position, int start) {
            var keyPosition = position.child(" dictionary key");
            readThen(keyPosition, () -> {
                var key = type;
                require(SEPARATOR, position);
                var valuePosition = position.child(" dictionary value");
                readThen(valuePosition, () -> {
                    require("]", position);
                    var dictionary = new GdDictionaryType(key, type);
                    if (dictionary.isGenericDictionary()) {
                        throw invalid(position, start, "generic Dictionary must use the bare 'Dictionary' spelling");
                    }
                    type = dictionary;
                });
            });
        }

        private void readCallable(Position position) {
            var argumentsPosition = position.child(" Callable arguments");
            if (take("unknown")) {
                readCallableReturn(position, null);
                return;
            }
            if (!take("[")) {
                throw invalid(argumentsPosition, cursor, "expected 'unknown' or a bracketed argument list");
            }
            var arguments = new ArrayList<GdType>();
            readParameters(position.child(" Callable"), arguments,
                    () -> readCallableReturn(position, List.copyOf(arguments)));
        }

        private void readCallableReturn(Position position, @Nullable List<GdType> arguments) {
            require(SEPARATOR, position.child(" Callable arguments"));
            readThen(position.child(" Callable return"), () -> {
                require(SEPARATOR, position);
                var callable = new GdCallableType();
                callable.arguments = arguments;
                callable.returnType = type;
                if (take("true")) {
                    callable.nativeCallable = true;
                } else if (!take("false")) {
                    throw invalid(position.child(" Callable native flag"), cursor, "expected 'true' or 'false'");
                }
                require("]", position);
                type = callable;
            });
        }

        private void readParameters(Position position, List<GdType> parameters, Runnable next) {
            if (take("]")) {
                pending.push(next);
            } else {
                readParameter(position, parameters, next);
            }
        }

        private void readParameter(Position position, List<GdType> parameters, Runnable next) {
            readThen(position.child(" parameter " + (parameters.size() + 1)), () -> {
                parameters.add(type);
                if (take("]")) {
                    pending.push(next);
                } else {
                    require(SEPARATOR, position);
                    readParameter(position, parameters, next);
                }
            });
        }

        private boolean take(String token) {
            if (!text.startsWith(token, cursor)) {
                return false;
            }
            cursor += token.length();
            return true;
        }

        private void require(String token, Position position) {
            if (!take(token)) {
                throw invalid(position, cursor, "expected '" + token + "'");
            }
        }

        private static InvalidHirModuleException invalid(Position position, int index, String reason) {
            return position.invalid("type string column " + (index + 1L) + ": " + reason);
        }
    }

    private sealed interface Step permits TypePart, Parameters, FinishType, Text {
    }

    /// @param type     the type carried by this position
    /// @param position the type's path for diagnostics
    private record TypePart(@Nullable GdType type, Position position) implements Step {
    }

    /// @param iterator the remaining parameter types in declaration order
    /// @param ordinal  the one-based position of the next parameter
    /// @param position the parameter list's path for diagnostics
    private record Parameters(Iterator<GdType> iterator, int ordinal, Position position) implements Step {
    }

    /// @param type   the active type whose last child has been written
    /// @param suffix the text that closes the type, including the Callable native flag when applicable
    private record FinishType(GdType type, String suffix) implements Step {
    }

    /// @param value the separator text to append
    private record Text(String value) implements Step {
    }

    /// @param parent the outer path, absent at the type root
    /// @param part   the local position to append in a diagnostic
    private record Position(@Nullable Position parent, String part) {
        private Position child(String part) {
            return new Position(this, part);
        }

        private InvalidHirModuleException invalid(String reason) {
            var parts = new ArrayDeque<String>();
            for (var at = this; at != null; at = at.parent) {
                parts.push(at.part);
            }
            return new InvalidHirModuleException(String.join("", parts) + ": " + reason);
        }
    }
}
