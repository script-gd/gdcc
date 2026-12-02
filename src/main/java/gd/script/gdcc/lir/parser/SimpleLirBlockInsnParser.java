package gd.script.gdcc.lir.parser;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.enums.GodotOperator;
import gd.script.gdcc.exception.LirInsnParsingException;
import gd.script.gdcc.insn.AttributeOperand.BooleanValue;
import gd.script.gdcc.insn.AttributeOperand.FloatValue;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.AttributeOperand.OperatorValue;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

/// Simple LIR text parser for basic-block instruction lists.
public final class SimpleLirBlockInsnParser implements LirBlockInsnParser {

    // opcode -> enum map for O(1) lookup
    private static final Map<String, GdInstruction> OPCODE_MAP;

    static {
        var m = new HashMap<String, GdInstruction>();
        for (var gi : GdInstruction.values()) m.put(gi.opcode(), gi);
        OPCODE_MAP = Map.copyOf(m);
    }

    @Override
    public @NotNull List<LirInstruction<Lir>> parse(@NotNull Reader reader) {
        try (var br = new BufferedReader(reader)) {
            var out = new ArrayList<LirInstruction<Lir>>();
            String line;
            int lineNo = 0;
            while ((line = br.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty()) continue;
                try {
                    var insn = parseLine(line, lineNo);
                    out.add(insn);
                } catch (LirInsnParsingException e) {
                    throw e;
                } catch (Exception e) {
                    throw new LirInsnParsingException(lineNo, 1, line, e.getMessage() == null ? e.toString() : e.getMessage());
                }
            }
            return out;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @NotNull
    private static LirInstruction<Lir> parseLine(@NotNull String line, int lineNo) {
        var tr = new Tokenizer(line, lineNo);
        tr.skipWhitespace();

        String resultId = null;
        if (tr.peek() == '$') {
            tr.consume();
            var id = tr.consumeWhile(Character::isJavaIdentifierPart);
            if (id.isEmpty()) {
                throw new LirInsnParsingException(lineNo, tr.column(), line, "Expected variable id after '$'");
            }
            resultId = id;
            tr.skipWhitespace();
            if (tr.peek() != '=') {
                throw new LirInsnParsingException(lineNo, tr.column(), line, "Expected '=' after result id");
            }
            tr.consume(); // '='
            tr.skipWhitespace();
        }

        int opcodeCol = tr.column();
        var opcode = tr.consumeWhile(c -> !Character.isWhitespace(c) && c != ';');
        if (opcode.isEmpty()) {
            throw new LirInsnParsingException(lineNo, tr.column(), line, "Missing opcode");
        }

        // collect operand tokens until ';' or end
        var tokens = new ArrayList<Token>();
        while (true) {
            tr.skipWhitespace();
            if (tr.eof() || tr.peek() == ';') break;
            var t = tr.nextToken();
            if (t == null) break;
            tokens.add(t);
        }

        // optional semicolon
        tr.skipWhitespace();
        if (!tr.eof() && tr.peek() == ';') {
            tr.consume();
        }

        // find instruction using map
        var instr = OPCODE_MAP.get(opcode);
        if (instr == null) {
            throw new LirInsnParsingException(lineNo, 1 + line.indexOf(opcode), line, "Unknown opcode: " + opcode);
        }

        // validate operand count
        if (tokens.size() < instr.minOperands() || tokens.size() > instr.maxOperands()) {
            throw new LirInsnParsingException(lineNo, tr.column(), line,
                    "Invalid operand count for '" + opcode + "' (got " + tokens.size() + ", expected " + instr.minOperands() + ".." + instr.maxOperands() + ")");
        }

        // map tokens to Operand
        var outOperands = new ArrayList<Operand<Lir>>();
        var pattern = instr.operandKinds();
        boolean hasVarargs = false;
        int fixedCount = pattern.size();
        GdInstruction.OperandKind varargElemKind = GdInstruction.OperandKind.GENERIC; // default
        if (!pattern.isEmpty() && pattern.getLast() == GdInstruction.OperandKind.VARARGS) {
            hasVarargs = true;
            fixedCount = Math.max(0, pattern.size() - 1);
            // determine element kind by inspecting the last fixed kind and special-case opcodes
            if (fixedCount > 0) {
                var lastFixed = pattern.get(fixedCount - 1);
                if (lastFixed == GdInstruction.OperandKind.VARIABLE) {
                    varargElemKind = GdInstruction.OperandKind.VARIABLE;
                } else if (lastFixed == GdInstruction.OperandKind.STRING) {
                    // In some instructions (call-like, construct_lambda) the varargs are variables
                    switch (instr) {
                        case CALL_GLOBAL, CALL_INTRINSIC, CONSTRUCT_LAMBDA, CALL_STATIC_METHOD ->
                                varargElemKind = GdInstruction.OperandKind.VARIABLE;
                    }
                }
                // otherwise keep GENERIC
            } else if (instr == GdInstruction.CONSTRUCT_CONTAINER_LITERAL) {
                // Pattern is pure VARARGS; operands must all be variables (empty list legal).
                varargElemKind = GdInstruction.OperandKind.VARIABLE;
            }
        }

        for (int i = 0; i < tokens.size(); i++) {
            var token = tokens.get(i);
            GdInstruction.OperandKind expected;
            if (i < fixedCount) {
                expected = pattern.get(i);
            } else if (hasVarargs) {
                expected = varargElemKind;
            } else {
                throw new LirInsnParsingException(lineNo, token.column, line, "Too many operands");
            }

            var operand = mapTokenToOperand(expected, token, lineNo, line);
            outOperands.add(operand);
        }

        var parsed = new ParsedLirInstruction(resultId, instr, List.copyOf(outOperands), lineNo, opcodeCol, line);
        return parsed.toConcrete();
    }

    private static Operand<Lir> mapTokenToOperand(GdInstruction.OperandKind expected, Token token, int lineNo, String line) {
        try {
            switch (expected) {
                case VARIABLE -> {
                    if (token.kind != TokenKind.VARIABLE) {
                        throw new LirInsnParsingException(lineNo, token.column, line, "Expected variable operand (e.g. $0)");
                    }
                    return new LirSlot(token.text);
                }
                case STRING -> {
                    if (token.kind != TokenKind.STRING) {
                        throw new LirInsnParsingException(lineNo, token.column, line, "Expected string operand (quoted)");
                    }
                    return new StringValue<>(token.text);
                }
                case INT -> {
                    if (token.kind == TokenKind.INT) {
                        return new IntValue<>(Long.parseLong(token.text));
                    }
                    throw new LirInsnParsingException(lineNo, token.column, line, "Expected integer operand");
                }
                case FLOAT -> {
                    if (token.kind == TokenKind.FLOAT) {
                        // Keep full double precision: float payloads (including constant
                        // component literals) round-trip through Java `double` semantics.
                        return new FloatValue<>(Double.parseDouble(token.text));
                    }
                    if (token.kind == TokenKind.INT) {
                        // Integer text feeding a float operand stays on the historical path;
                        // the double-precision widening only covers FLOAT tokens.
                        return new FloatValue<>(Float.parseFloat(token.text));
                    }
                    throw new LirInsnParsingException(lineNo, token.column, line, "Expected float operand");
                }
                case OPERATOR -> {
                    if (token.kind != TokenKind.STRING) {
                        throw new LirInsnParsingException(lineNo, token.column, line, "Expected operator name as quoted string");
                    }
                    var name = token.text;
                    try {
                        var op = GodotOperator.valueOf(name);
                        return new OperatorValue<>(op);
                    } catch (IllegalArgumentException e) {
                        throw new LirInsnParsingException(lineNo, token.column, line, "Unknown operator: " + name);
                    }
                }
                case LABEL -> {
                    if (token.kind == TokenKind.IDENT || token.kind == TokenKind.INT) {
                        return new LirEdge(token.text);
                    }
                    throw new LirInsnParsingException(lineNo, token.column, line, "Expected label identifier");
                }
                case BOOL -> {
                    if (token.kind == TokenKind.BOOL) {
                        return new BooleanValue<>(Boolean.parseBoolean(token.text));
                    }
                    throw new LirInsnParsingException(lineNo, token.column, line, "Expected boolean literal 'true' or 'false'");
                }
                case GENERIC -> {
                    // accept several kinds; map based on token kind
                    return switch (token.kind) {
                        case VARIABLE -> new LirSlot(token.text);
                        case STRING -> new StringValue<>(token.text);
                        case INT -> new IntValue<>(Long.parseLong(token.text));
                        case FLOAT -> new FloatValue<>(Double.parseDouble(token.text));
                        case BOOL -> new BooleanValue<>(Boolean.parseBoolean(token.text));
                        case IDENT -> new LirEdge(token.text);
                    };
                }
                default ->
                        throw new LirInsnParsingException(lineNo, token.column, line, "Unsupported operand kind: " + expected);
            }
        } catch (NumberFormatException e) {
            throw new LirInsnParsingException(lineNo, token.column, line, "Invalid numeric literal: " + token.text);
        }
    }


    // Simple tokenizer
    private static final class Tokenizer {
        private final String s;
        private final int lineNo;
        private int pos = 0;
        private int col = 1;

        Tokenizer(String s, int lineNo) {
            this.s = s;
            this.lineNo = lineNo;
        }

        char peek() {
            if (pos >= s.length()) return '\0';
            return s.charAt(pos);
        }

        boolean eof() {
            return pos >= s.length();
        }

        void consume() {
            if (!eof()) {
                pos++;
                col++;
            }
        }

        int column() {
            return col;
        }

        void skipWhitespace() {
            while (!eof() && Character.isWhitespace(peek())) consume();
        }

        String consumeWhile(java.util.function.IntPredicate pred) {
            var sb = new StringBuilder();
            while (!eof()) {
                var c = peek();
                if (!pred.test(c)) break;
                sb.append(c);
                consume();
            }
            return sb.toString();
        }

        Token nextToken() {
            skipWhitespace();
            if (eof()) return null;
            int tokenCol = col;
            char c = peek();
            if (c == '$') {
                consume();
                var id = consumeWhile(Character::isJavaIdentifierPart);
                return new Token(TokenKind.VARIABLE, id, tokenCol);
            } else if (c == '"') {
                consume();
                // Collect the raw escaped content first so the closing quote is found with
                // correct `\\` pairing (`"a\\"` ends the token, `"a\"` does not). The strict
                // [StringUtil#unescapeLirStringLiteral] decode then rejects unknown/truncated
                // escapes instead of silently dropping their backslashes.
                var raw = new StringBuilder();
                var escaped = false;
                var closed = false;
                while (!eof()) {
                    var ch = peek();
                    consume();
                    if (escaped) {
                        raw.append('\\').append(ch);
                        escaped = false;
                    } else if (ch == '\\') {
                        escaped = true;
                    } else if (ch == '"') {
                        closed = true;
                        break;
                    } else {
                        raw.append(ch);
                    }
                }
                if (!closed) {
                    throw new LirInsnParsingException(lineNo, tokenCol, s, "Unterminated string literal");
                }
                final String decoded;
                try {
                    decoded = StringUtil.unescapeLirStringLiteral(raw.toString());
                } catch (IllegalArgumentException e) {
                    throw new LirInsnParsingException(lineNo, tokenCol, s, e.getMessage());
                }
                return new Token(TokenKind.STRING, decoded, tokenCol);
            } else {
                // unquoted token
                var txt = consumeWhile(c2 -> !Character.isWhitespace(c2) && c2 != ';');
                // classify
                if (txt.equals("true") || txt.equals("false")) {
                    return new Token(TokenKind.BOOL, txt, tokenCol);
                }
                // integer or float
                if (txt.matches("[+-]?\\d+")) {
                    return new Token(TokenKind.INT, txt, tokenCol);
                }
                if (txt.matches("[+-]?\\d*\\.\\d+([eE][+-]?\\d+)?") || txt.matches("[+-]?\\d+[eE][+-]?\\d+")) {
                    return new Token(TokenKind.FLOAT, txt, tokenCol);
                }
                // Non-finite canonical spellings (`NaN`, `Infinity`, `-Infinity` — the only
                // forms the serializer emits) plus the accepted `INF` / `NAN` input aliases.
                // Alias tokens carry the canonical parseable spelling so downstream operand
                // mapping sees exactly one form, and these words can never be labels/idents.
                var nonFinite = switch (txt) {
                    case "NaN", "NAN" -> "NaN";
                    case "Infinity", "INF" -> "Infinity";
                    case "-Infinity", "-INF" -> "-Infinity";
                    default -> null;
                };
                if (nonFinite != null) {
                    return new Token(TokenKind.FLOAT, nonFinite, tokenCol);
                }
                // identifier/label
                return new Token(TokenKind.IDENT, txt, tokenCol);
            }
        }
    }

    private record Token(TokenKind kind, String text, int column) {
    }

    private enum TokenKind {
        VARIABLE,
        STRING,
        INT,
        FLOAT,
        BOOL,
        IDENT
    }
}
