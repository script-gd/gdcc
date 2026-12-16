package gd.script.gdcc.hir.codec;

import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.Nullable;

/// Scans one physical instruction line without interpreting its opcode or fields.
final class HirLineCursor {
    enum Kind {
        BARE, QUOTED, DOLLAR_ID, EQUALS, OPEN_PAREN, CLOSE_PAREN, OPEN_BRACE, CLOSE_BRACE, COMMA, SEMICOLON, END
    }

    /// @param kind      lexical category
    /// @param text      decoded quote payload, wire ID without `$`, or the original token text
    /// @param column    one-based UTF-16 start column
    /// @param endColumn exclusive one-based UTF-16 end column
    record Token(Kind kind, String text, int column, int endColumn) {
    }

    private final String line;
    private final int physicalLine;
    private int offset;
    private int previousEndColumn = 1;
    private @Nullable Token lookahead;

    HirLineCursor(String line, int physicalLine) {
        this.line = line;
        this.physicalLine = physicalLine;
    }

    Token peek() {
        if (lookahead == null) {
            lookahead = scan();
        }
        return lookahead;
    }

    Token take() {
        var token = peek();
        lookahead = null;
        previousEndColumn = token.endColumn();
        return token;
    }

    /// The end column of the last consumed token, unaffected by lookahead.
    int previousEndColumn() {
        return previousEndColumn;
    }

    IllegalArgumentException error(int column, String message) {
        return new IllegalArgumentException("line " + physicalLine + ", column " + column + ": " + message);
    }

    static boolean isWireId(String text) {
        return invalidWireIdOffset(text) < 0;
    }

    private Token scan() {
        while (offset < line.length() && isSpace(line.charAt(offset))) {
            offset++;
        }
        var start = offset;
        if (start == line.length()) {
            return token(Kind.END, "", start);
        }
        return switch (line.charAt(offset++)) {
            case '"' -> scanQuoted(start);
            case '$' -> scanDollarId(start);
            case '=' -> token(Kind.EQUALS, "=", start);
            case '(' -> token(Kind.OPEN_PAREN, "(", start);
            case ')' -> token(Kind.CLOSE_PAREN, ")", start);
            case '{' -> token(Kind.OPEN_BRACE, "{", start);
            case '}' -> token(Kind.CLOSE_BRACE, "}", start);
            case ',' -> token(Kind.COMMA, ",", start);
            case ';' -> token(Kind.SEMICOLON, ";", start);
            default -> scanBare(start);
        };
    }

    private Token scanBare(int start) {
        while (offset < line.length()) {
            var ch = line.charAt(offset);
            if (isDelimiter(ch) || ch == '"' || ch == '$') {
                break;
            }
            offset++;
        }
        return token(Kind.BARE, line.substring(start, offset), start);
    }

    private Token scanDollarId(int start) {
        var idStart = offset;
        while (offset < line.length() && !isDelimiter(line.charAt(offset))) {
            offset++;
        }
        var id = line.substring(idStart, offset);
        var invalid = invalidWireIdOffset(id);
        if (invalid >= 0) {
            throw error(idStart + invalid + 1, id.isEmpty() ? "expected a wire ID after '$'" : "invalid wire ID '" + id + "'");
        }
        return token(Kind.DOLLAR_ID, id, start);
    }

    private Token scanQuoted(int start) {
        var payloadStart = offset;
        while (offset < line.length()) {
            var ch = line.charAt(offset++);
            if (ch == '"') {
                return token(Kind.QUOTED, decodeQuoted(payloadStart, offset - 1), start);
            }
            if (ch == '\\' && offset < line.length()) {
                offset++;
            }
        }
        decodeQuoted(payloadStart, offset);
        throw error(offset + 1, "unterminated quoted token");
    }

    private String decodeQuoted(int start, int end) {
        try {
            return StringUtil.unescapeLirStringLiteral(line.substring(start, end));
        } catch (IllegalArgumentException failure) {
            // Locate the bad escape only on failure, using the same decoder for each escape.
            for (var i = start; i < end; i++) {
                if (line.charAt(i) != '\\') {
                    continue;
                }
                var unicode = i + 1 < end && line.charAt(i + 1) == 'u';
                var escapeEnd = Math.min(end, i + (unicode ? 6 : 2));
                try {
                    StringUtil.unescapeLirStringLiteral(line.substring(i, escapeEnd));
                } catch (IllegalArgumentException escapeFailure) {
                    throw error(i + 1, escapeFailure.getMessage());
                }
                i = escapeEnd - 1;
            }
            throw error(start + 1, failure.getMessage());
        }
    }

    private Token token(Kind kind, String text, int start) {
        return new Token(kind, text, start + 1, offset + 1);
    }

    private static boolean isDelimiter(char ch) {
        return switch (ch) {
            case '=', '(', ')', '{', '}', ',', ';' -> true;
            default -> isSpace(ch);
        };
    }

    private static boolean isSpace(char ch) {
        return ch == ' ' || ch == '\t';
    }

    private static int invalidWireIdOffset(String text) {
        if (text.isEmpty()) {
            return 0;
        }
        var first = text.charAt(0);
        var digitsOnly = isAsciiDigit(first);
        if (!(digitsOnly || isIdStart(first))) {
            return 0;
        }
        for (var i = 1; i < text.length(); i++) {
            var ch = text.charAt(i);
            if (isAsciiDigit(ch) || !digitsOnly && isIdStart(ch)) {
                continue;
            }
            return i;
        }
        return -1;
    }

    private static boolean isIdStart(char ch) {
        return ch == '_' || ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z';
    }

    private static boolean isAsciiDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }
}
