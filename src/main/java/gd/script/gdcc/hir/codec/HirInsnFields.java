package gd.script.gdcc.hir.codec;

import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.hir.codec.HirInsnForms.FieldCodec;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdProjection;
import gd.script.gdcc.hir.codec.HirInstructionCodec.IdResolution;
import gd.script.gdcc.hir.codec.HirLineCursor.Kind;
import gd.script.gdcc.hir.codec.HirLineCursor.Token;
import gd.script.gdcc.hir.verify.HirSymbolVerifier;
import gd.script.gdcc.insn.ConstructStandaloneCallableInsn;
import gd.script.gdcc.insn.Edge;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirUse;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Hir;
import gd.script.gdcc.insn.PropertyAccessMode;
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
    static final FieldCodec<PropertyAccessMode> PROPERTY_MODE = codec((mode, line, _) -> {
        if (mode == PropertyAccessMode.RAW) {
            line.token(HirXmlLexemes.quoted(PropertyAccessMode.RAW_TOKEN));
        }
    }, (cursor, _) -> {
        if (atPayloadEnd(cursor)) {
            return PropertyAccessMode.DEFAULT;
        }
        var token = takeField(cursor, Kind.QUOTED, "a quoted property access mode");
        if (!PropertyAccessMode.RAW_TOKEN.equals(token.text())) {
            throw cursor.error(token.column(), "Expected property access mode \"raw\"");
        }
        return PropertyAccessMode.RAW;
    });
    static final FieldCodec<String> TYPE_TARGET = codec((value, line, _) -> {
        HirSymbolVerifier.checkInstructionText(value, true);
        line.token(HirXmlLexemes.quoted(value));
    }, (cursor, _) -> readText(cursor, true, false, "a quoted type target"));
    static final FieldCodec<@Nullable String> OPTIONAL_HINT = codec((value, line, _) -> {
        if (value != null) {
            line.token(quotedSymbol(value));
        }
    }, (cursor, _) -> atPayloadEnd(cursor) ? null : readText(cursor, false, false, "a quoted array hint"));
    static final FieldCodec<@Nullable String> HINT_OR_DASH = codec((value, line, _) -> {
        if (value != null) {
            HirSymbolVerifier.checkInstructionText(value, false);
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
        if (!(value instanceof HirUse(var id, var mode))) {
            throw new IllegalArgumentException("Expected an SSA value use");
        }
        line.token(HirLineWriter.use(ids.valueId(id), mode));
    }, HirInsnFields::readUse);
    static final FieldCodec<@Nullable Use<Hir>> OPTIONAL_USE = codec((value, line, ids) -> {
        if (value != null) {
            USE.write(value, line, ids);
        }
    }, (cursor, ids) -> atPayloadEnd(cursor) ? null : readUse(cursor, ids));
    static final FieldCodec<List<Operand<Hir>>> USE_TAIL = codec((values, line, ids) -> {
        for (var value : values) {
            if (!(value instanceof HirUse(var id, var mode))) {
                throw new IllegalArgumentException("Expected an SSA value use in the operand tail");
            }
            line.token(HirLineWriter.use(ids.valueId(id), mode));
        }
    }, (cursor, ids) -> {
        var values = new ArrayList<Operand<Hir>>();
        while (!atPayloadEnd(cursor)) {
            values.add(readUse(cursor, ids));
        }
        return List.copyOf(values);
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
        var arguments = new ArrayList<String>(args.size());
        for (var argument : args) {
            arguments.add(HirLineWriter.use(ids.valueId(argument.id()), argument.mode()));
        }
        line.edge(ids.blockId(target), arguments);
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
                args.add(readUse(cursor, ids, argument));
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
        return readUse(cursor, ids, null);
    }

    private static HirUse readUse(HirLineCursor cursor, IdResolution ids, @Nullable String argument) {
        var expected = argument == null ? "an SSA value use" : "an SSA use for " + argument;
        var first = cursor.peek();
        var mode = first.kind() == Kind.BARE ? switch (first.text()) {
            case "consume" -> HirUse.Mode.CONSUME;
            case "take" -> HirUse.Mode.TAKE;
            default -> HirUse.Mode.PLAIN;
        } : HirUse.Mode.PLAIN;
        var kind = mode == HirUse.Mode.PLAIN ? Kind.DOLLAR_ID : Kind.BARE;
        var id = argument == null ? takeField(cursor, kind, expected) : takeCompact(cursor, kind, expected);
        if (mode != HirUse.Mode.PLAIN) {
            takeCompact(cursor, Kind.OPEN_BRACE, "'{' after " + first.text());
            id = takeCompact(cursor, Kind.DOLLAR_ID, expected);
            takeCompact(cursor, Kind.CLOSE_BRACE, "'}' after " + expected);
        }
        return new HirUse(ids.requireValue(id.text(), id.column(), argument == null ? "operand" : argument), mode);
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
                HirSymbolVerifier.checkInstructionText(token.text(), allowTypeSpaces);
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
        HirSymbolVerifier.checkInstructionText(value, false);
        return HirXmlLexemes.quoted(value);
    }
}
