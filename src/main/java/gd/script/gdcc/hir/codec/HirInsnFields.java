package gd.script.gdcc.hir.codec;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.hir.codec.HirInsnForms.FieldCodec;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdProjection;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdResolution;
import gd.script.gdcc.hir.codec.HirLineCursor.Kind;
import gd.script.gdcc.hir.codec.HirLineCursor.Token;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.StandaloneCallableKind;
import gd.script.gdcc.insn.Use;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/// Encodes and decodes individual typed instruction fields.
final class HirInsnFields {
    private static final Pattern DECIMAL_INTEGER = Pattern.compile("[+-]?[0-9]+");
    private static final Pattern DECIMAL_FLOAT =
            Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");

    private HirInsnFields() {
    }

    static final FieldCodec<Boolean> BOOL = codec((value, line, _) -> line.token(HirXmlLexemes.bool(value)),
            (cursor, _) -> {
                var token = takeField(cursor, Kind.BARE, "a boolean");
                return switch (token.text()) {
                    case "true" -> true;
                    case "false" -> false;
                    default -> throw cursor.error(token.column(), "Expected 'true' or 'false'");
                };
            });
    static final FieldCodec<Long> LONG = codec((value, line, _) -> line.token(HirXmlLexemes.integer(value)),
            (cursor, _) -> parseLong(takeField(cursor, Kind.BARE, "a decimal integer"), cursor));
    static final FieldCodec<Double> DOUBLE = codec((value, line, _) -> line.token(HirXmlLexemes.floating(value)),
            (cursor, _) -> parseDouble(takeField(cursor, Kind.BARE, "a decimal float"), cursor));
    static final FieldCodec<Integer> LINE_INT = codec((value, line, _) -> {
        if (value <= 0) {
            throw new IllegalArgumentException("Expected a positive line number, got " + value);
        }
        line.token(HirXmlLexemes.integer(value));
    }, (cursor, _) -> {
        var token = takeField(cursor, Kind.BARE, "a positive line number");
        var value = parseLong(token, cursor);
        if (value < 1 || value > Integer.MAX_VALUE) {
            throw cursor.error(token.column(), "Expected a positive 32-bit line number");
        }
        return (int) value;
    });
    static final FieldCodec<String> LITERAL_TEXT = codec((value, line, _) -> {
        if (value == null) {
            throw new IllegalArgumentException("Missing string literal payload");
        }
        line.token(HirXmlLexemes.quoted(value));
    }, (cursor, _) -> takeField(cursor, Kind.QUOTED, "a quoted string literal").text());
    static final FieldCodec<String> SYMBOL = codec((value, line, _) -> line.token(quotedSymbol(value)),
            (cursor, _) -> readText(cursor, false, false, "a quoted symbol"));
    static final FieldCodec<String> OBJECT_TARGET = SYMBOL;
    static final FieldCodec<String> STATIC_OWNER = SYMBOL;
    static final FieldCodec<String> TYPE_TARGET = codec((value, line, _) -> {
        checkText(value, true);
        line.token(HirXmlLexemes.quoted(value));
    }, (cursor, _) -> readText(cursor, true, false, "a quoted type target"));
    static final FieldCodec<@Nullable String> OPTIONAL_HINT = codec((value, line, _) -> {
        if (value != null) {
            line.token(quotedSymbol(value));
        }
    }, (cursor, _) -> atPayloadEnd(cursor) ? null : readText(cursor, false, false, "a quoted array hint"));
    static final FieldCodec<@Nullable String> HINT_OR_DASH = codec((value, line, _) -> {
        if (value != null) {
            checkText(value, false);
        }
        line.token(HirXmlLexemes.dictionaryHint(value));
    }, (cursor, _) -> {
        var next = cursor.peek();
        if (next.kind() == Kind.BARE && next.text().equals("-")) {
            takeField(cursor, Kind.BARE, "'-'");
            return null;
        }
        return readText(cursor, false, false, "a quoted dictionary hint or '-'");
    });
    static final FieldCodec<GodotOperator> OPERATOR =
            codec((value, line, _) -> line.token(HirXmlLexemes.quoted(value.name())),
                    (cursor, _) -> {
                        var token = takeField(cursor, Kind.QUOTED, "a quoted operator");
                        try {
                            return GodotOperator.valueOf(token.text());
                        } catch (IllegalArgumentException ex) {
                            throw cursor.error(token.column(), "Unknown operator '" + token.text() + "'");
                        }
                    });
    static final FieldCodec<StandaloneCallableKind> KIND =
            codec((value, line, _) -> line.token(HirXmlLexemes.quoted(value.token())),
                    (cursor, _) -> {
                        var token = takeField(cursor, Kind.QUOTED, "a quoted standalone callable kind");
                        try {
                            return StandaloneCallableKind.requireToken(token.text());
                        } catch (IllegalArgumentException ex) {
                            throw cursor.error(token.column(), ex.getMessage());
                        }
                    });
    static final FieldCodec<String> BINDING_OWNER = codec(
            (value, line, _) -> line.token("".equals(value) ? HirXmlLexemes.quoted(value) : quotedSymbol(value)),
            (cursor, _) -> readText(cursor, false, true, "a quoted standalone callable owner"));
    static final FieldCodec<Use<Hir>> USE = codec((value, line, ids) -> {
        if (!(value instanceof HirUse(var id))) {
            throw new IllegalArgumentException("Expected an SSA value use");
        }
        line.use(ids.valueId(id));
    }, HirInsnFields::readUse);
    static final FieldCodec<@Nullable Use<Hir>> OPTIONAL_USE = codec((value, line, ids) -> {
        if (value != null) {
            USE.write(value, line, ids);
        }
    }, (cursor, ids) -> atPayloadEnd(cursor) ? null : readUse(cursor, ids));
    static final FieldCodec<List<Operand<Hir>>> USE_TAIL = codec((values, line, ids) -> {
        for (var value : values) {
            if (!(value instanceof HirUse(var id))) {
                throw new IllegalArgumentException("Expected an SSA value use in the operand tail");
            }
            line.use(ids.valueId(id));
        }
    }, (cursor, ids) -> {
        var values = new ArrayList<Operand<Hir>>();
        while (!atPayloadEnd(cursor)) {
            values.add(readUse(cursor, ids));
        }
        return List.copyOf(values);
    });
    static final FieldCodec<List<Operand<Hir>>> ONE_USE_TAIL = codec((values, line, ids) -> {
        if (values.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one SSA argument");
        }
        USE_TAIL.write(values, line, ids);
    }, (cursor, ids) -> {
        if (atPayloadEnd(cursor)) {
            throw cursor.error(cursor.peek().column(), "Expected exactly one SSA argument");
        }
        var value = readUse(cursor, ids);
        if (!atPayloadEnd(cursor)) {
            throw cursor.error(cursor.peek().column(), "Expected exactly one SSA argument");
        }
        return List.of(value);
    });
    static final FieldCodec<Edge<Hir>> EDGE = edge("goto edge");
    static final FieldCodec<Edge<Hir>> TRUE_EDGE = edge("true edge");
    static final FieldCodec<Edge<Hir>> FALSE_EDGE = edge("false edge");

    private static FieldCodec<Edge<Hir>> edge(String role) {
        return codec(HirInsnFields::writeEdge, (cursor, ids) -> readEdge(cursor, ids, role));
    }

    private static void writeEdge(Edge<Hir> value, HirLineWriter line, IdProjection ids) {
        if (!(value instanceof HirEdge(var target, var args))) {
            throw new IllegalArgumentException("Expected an HIR edge");
        }
        var argumentIds = new ArrayList<String>(args.size());
        for (var argument : args) {
            argumentIds.add(ids.valueId(argument.id()));
        }
        line.edge(ids.blockId(target), argumentIds);
    }

    private static HirEdge readEdge(HirLineCursor cursor, IdResolution ids, String role) {
        var target = takeField(cursor, Kind.BARE, "a " + role + " target");
        if (!HirLineCursor.isWireId(target.text())) {
            throw cursor.error(target.column(), "Invalid " + role + " block ID '" + target.text() + "'");
        }
        takeCompact(cursor, Kind.OPEN_PAREN, "'(' after the " + role + " target");
        var targetId = ids.requireBlock(target.text(), target.column(), role + " target");
        var args = new ArrayList<HirUse>();
        if (cursor.peek().kind() != Kind.CLOSE_PAREN) {
            while (true) {
                var argument = role + " argument " + (args.size() + 1);
                var use = takeCompact(cursor, Kind.DOLLAR_ID, "an SSA use for " + argument);
                args.add(new HirUse(ids.requireValue(use.text(), use.column(), argument)));
                if (cursor.peek().kind() != Kind.COMMA) {
                    break;
                }
                takeCompact(cursor, Kind.COMMA, "',' after the " + role + " argument");
            }
        }
        takeCompact(cursor, Kind.CLOSE_PAREN, "')' to close the " + role);
        return new HirEdge(targetId, args);
    }

    static void checkStandaloneOwner(StandaloneCallableKind kind, String owner) {
        if (kind == StandaloneCallableKind.UTILITY && !owner.isEmpty()) {
            throw new IllegalArgumentException("A utility standalone callable requires an empty owner");
        }
        if (kind != StandaloneCallableKind.UTILITY && owner.isEmpty()) {
            throw new IllegalArgumentException("A static standalone callable requires a nonempty owner");
        }
    }

    static ConstructStandaloneCallableInsn<Hir> constructStandaloneCallable(
            @Nullable HirDef result, StandaloneCallableKind kind, String owner, String callableName) {
        return new ConstructStandaloneCallableInsn<>(result, kind, owner, callableName);
    }

    private static HirUse readUse(HirLineCursor cursor, IdResolution ids) {
        var token = takeField(cursor, Kind.DOLLAR_ID, "an SSA value use");
        return new HirUse(ids.requireValue(token.text(), token.column(), "operand"));
    }

    private static Token takeField(HirLineCursor cursor, Kind kind, String expected) {
        var token = cursor.peek();
        if (token.kind() != kind) {
            throw cursor.error(token.column(), "Expected " + expected);
        }
        if (token.column() <= cursor.previousEndColumn()) {
            throw cursor.error(token.column(), "Expected a space or tab before " + expected);
        }
        return cursor.take();
    }

    private static Token takeCompact(HirLineCursor cursor, Kind kind, String expected) {
        var token = cursor.peek();
        if (token.kind() != kind) {
            throw cursor.error(token.column(), "Expected " + expected);
        }
        if (token.column() != cursor.previousEndColumn()) {
            throw cursor.error(token.column(), "Unexpected whitespace before " + expected);
        }
        return cursor.take();
    }

    private static boolean atPayloadEnd(HirLineCursor cursor) {
        var kind = cursor.peek().kind();
        return kind == Kind.SEMICOLON || kind == Kind.END;
    }

    private static String readText(HirLineCursor cursor, boolean allowTypeSpaces, boolean allowEmpty, String expected) {
        var token = takeField(cursor, Kind.QUOTED, expected);
        if (!allowEmpty || !token.text().isEmpty()) {
            try {
                checkText(token.text(), allowTypeSpaces);
            } catch (IllegalArgumentException ex) {
                throw cursor.error(token.column(), "Invalid text for " + expected + ": " + ex.getMessage());
            }
        }
        return token.text();
    }

    private static long parseLong(Token token, HirLineCursor cursor) {
        if (!DECIMAL_INTEGER.matcher(token.text()).matches()) {
            throw cursor.error(token.column(), "Expected a signed decimal integer");
        }
        try {
            return Long.parseLong(token.text());
        } catch (NumberFormatException ex) {
            throw cursor.error(token.column(), "Decimal integer is out of range");
        }
    }

    private static double parseDouble(Token token, HirLineCursor cursor) {
        var text = token.text();
        return switch (text) {
            case "NaN" -> Double.NaN;
            case "Infinity" -> Double.POSITIVE_INFINITY;
            case "-Infinity" -> Double.NEGATIVE_INFINITY;
            default -> {
                if (!DECIMAL_FLOAT.matcher(text).matches()) {
                    throw cursor.error(token.column(), "Expected a decimal float");
                }
                var number = Double.parseDouble(text);
                if (!Double.isFinite(number)) {
                    throw cursor.error(token.column(), "Decimal float is out of range");
                }
                yield number;
            }
        };
    }

    private interface FieldWriter<T> {
        void write(T value, HirLineWriter line, IdProjection ids);
    }

    private interface FieldReader<T> {
        T read(HirLineCursor cursor, IdResolution ids);
    }

    private static <T> FieldCodec<T> codec(FieldWriter<T> writer, FieldReader<T> reader) {
        return new FieldCodec<>() {
            @Override
            public void write(T value, HirLineWriter line, IdProjection ids) {
                writer.write(value, line, ids);
            }

            @Override
            public T read(HirLineCursor cursor, IdResolution ids) {
                return reader.read(cursor, ids);
            }
        };
    }

    private static String quotedSymbol(String value) {
        checkText(value, false);
        return HirXmlLexemes.quoted(value);
    }

    /// Checks raw symbolic text separately from freely escapable literal payloads.
    private static void checkText(@Nullable String value, boolean allowTypeSpaces) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing instruction symbol or type");
        }
        for (var index = 0; index < value.length(); ) {
            var cp = value.codePointAt(index);
            if (cp == ' ' && allowTypeSpaces) {
                index++;
                continue;
            }
            var isXmlCharacter = (cp >= 0x20 && cp <= 0xD7FF) || (cp >= 0xE000 && cp <= 0xFFFD)
                    || (cp >= 0x10000 && cp <= 0x10FFFF);
            if (!isXmlCharacter || Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x85) {
                throw new IllegalArgumentException("Unrepresentable instruction symbol or type character U+"
                        + Integer.toHexString(cp));
            }
            index += Character.charCount(cp);
        }
    }
}
