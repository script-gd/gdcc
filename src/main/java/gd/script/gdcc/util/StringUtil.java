package gd.script.gdcc.util;

import dev.superice.gdparser.frontend.ast.LiteralExpression;
import dev.superice.gdparser.frontend.ast.UnaryExpression;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public final class StringUtil {
    private static final Pattern ANSI_CSI_PATTERN = Pattern.compile("\\u001B\\[[0-9;?]*[A-Za-z]");

    private StringUtil() {
    }

    /// Deterministic MD5 digest. Only used where a stable fixed-size fingerprint of compiler
    /// internal data is required (never for security purposes).
    public static byte @NotNull [] md5(byte @NotNull [] input) {
        try {
            return MessageDigest.getInstance("MD5").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 MessageDigest is not available", e);
        }
    }

    /// Deterministic SHA-256 digest, used for content-addressed file naming (e.g. published
    /// libraries and project-identity derivation) where collision resistance is required.
    public static byte @NotNull [] sha256(byte @NotNull [] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest is not available", e);
        }
    }

    /// Uppercase hex of the first `count` bytes (fewer when the array is shorter).
    public static @NotNull String toHex(byte @NotNull [] bytes, int count) {
        var sb = new StringBuilder(count * 2);
        for (var i = 0; i < count && i < bytes.length; i++) {
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }

    public static boolean isUnicodeWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || codePoint == 0x85;
    }

    public static boolean isUnicodeBlank(@NotNull String value) {
        return value.codePoints().allMatch(StringUtil::isUnicodeWhitespace);
    }

    public static @NotNull String requireUnicodeNonBlank(@Nullable String value, @NotNull String fieldName) {
        return requireNonBlank(value, fieldName, StringUtil::isUnicodeBlank);
    }

    public static @NotNull String requireNonBlank(@Nullable String value, @NotNull String fieldName) {
        return requireNonBlank(value, fieldName, String::isBlank);
    }

    private static @NotNull String requireNonBlank(@Nullable String value, @NotNull String fieldName,
                                                   Predicate<String> isBlank) {
        var text = Objects.requireNonNull(value, fieldName + " must not be null");
        if (isBlank.test(text)) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return text;
    }

    public static @Nullable String requireNullableNonBlank(@Nullable String value, @NotNull String fieldName) {
        return value == null ? null : requireNonBlank(value, fieldName);
    }

    public static @NotNull String requireTrimmedNonBlank(@Nullable String value, @NotNull String fieldName) {
        var text = Objects.requireNonNull(value, fieldName + " must not be null").trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return text;
    }

    public static @NotNull String trimToEmpty(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    /// Removes ANSI escape sequences in CSI form (covering the SGR styling picocli emits) so
    /// assertions on captured CLI output stay stable across hosts: picocli renders styling on
    /// ANSI-capable terminals (e.g. Windows CI agents) but not on plain pipes, so tests must
    /// compare plain text. Not a general-purpose ANSI parser: OSC hyperlinks and other non-CSI
    /// sequences are intentionally out of scope.
    public static @NotNull String stripAnsi(@NotNull String text) {
        return ANSI_CSI_PATTERN.matcher(text).replaceAll("");
    }

    public static @Nullable String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        var trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /// Godot `String.capitalize()` port (core/string/ustring.cpp), kept behavior-identical so
    /// editor-facing texts (e.g. script-enum export hint_string entries) match the engine:
    /// compound words split at `aA` / `AAa` / `2Aa` / `2aa` / `A2`/`a2` boundaries, `_`, `-` and
    /// whitespace collapse into single spaces, everything lowercases, then each word uppercases
    /// its first letter — `STATE_IDLE` -> `State Idle`, `my_enum_value2` -> `My Enum Value 2`.
    /// GDScript identifiers may contain Unicode letters (the tokenizer follows UAX#31), so all
    /// classification runs on code points with Unicode case tables; digits stay ASCII-only,
    /// matching Godot `is_digit`.
    public static @NotNull String capitalize(@NotNull String text) {
        Objects.requireNonNull(text, "text must not be null");
        // Godot `strip_edges` drops edge code points <= 32, which differs from `String.strip()`'s
        // Unicode-whitespace set in both directions, so the port keeps its own edge scan.
        var words = stripGodotEdges(separateCompoundWords(text));
        var sb = new StringBuilder(words.length());
        for (var slice : words.split(" ")) {
            if (slice.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            var head = slice.codePointAt(0);
            sb.appendCodePoint(Character.toUpperCase(head)).append(slice, Character.charCount(head), slice.length());
        }
        return sb.toString();
    }

    /// Word-splitting half of `capitalize`: inserts a space at every compound-word boundary
    /// (Godot conditions a-d), then normalizes `_`/`-`/whitespace to spaces and lowercases.
    private static @NotNull String separateCompoundWords(@NotNull String text) {
        if (text.isEmpty()) {
            return text;
        }
        var cps = text.codePoints().toArray();
        var len = cps.length;
        var sb = new StringBuilder(len + 4);
        var start = 0;
        var prevUpper = Character.isUpperCase(cps[0]);
        var prevLower = Character.isLowerCase(cps[0]);
        var prevDigit = isAsciiDigit(cps[0]);
        for (var i = 1; i < len; i++) {
            var currUpper = Character.isUpperCase(cps[i]);
            var currLower = Character.isLowerCase(cps[i]);
            var currDigit = isAsciiDigit(cps[i]);
            var nextLower = i + 1 < len && Character.isLowerCase(cps[i + 1]);
            var boundary = (prevLower && currUpper)                         // aA
                    || ((prevUpper || prevDigit) && currUpper && nextLower) // AAa, 2Aa
                    || (prevDigit && currLower && nextLower)                // 2aa
                    || ((prevUpper || prevLower) && currDigit);             // A2, a2
            if (boundary) {
                appendCodePoints(sb, cps, start, i).append(' ');
                start = i;
            }
            prevUpper = currUpper;
            prevLower = currLower;
            prevDigit = currDigit;
        }
        appendCodePoints(sb, cps, start, len);
        // Separator replacement and lowercasing both run per code point (Godot iterates char32_t).
        var result = new StringBuilder(sb.length());
        for (var offset = 0; offset < sb.length(); ) {
            var cp = sb.codePointAt(offset);
            offset += Character.charCount(cp);
            if (cp == '_' || isGodotHyphen(cp) || isGodotWhitespace(cp)) {
                result.append(' ');
            } else {
                result.appendCodePoint(Character.toLowerCase(cp));
            }
        }
        return result.toString();
    }

    private static @NotNull StringBuilder appendCodePoints(
            @NotNull StringBuilder sb,
            int @NotNull [] codePoints,
            int from,
            int to
    ) {
        for (var i = from; i < to; i++) {
            sb.appendCodePoint(codePoints[i]);
        }
        return sb;
    }

    private static boolean isAsciiDigit(int codePoint) {
        return codePoint >= '0' && codePoint <= '9';
    }

    /// Exact `is_hyphen` from Godot `char_utils.h`: ASCII minus plus U+2010/U+2011.
    private static boolean isGodotHyphen(int codePoint) {
        return codePoint == '-' || codePoint == 0x2010 || codePoint == 0x2011;
    }

    /// Exact `strip_edges` semantics: edge code points <= 32 are removed (Godot does not use a
    /// Unicode whitespace table here).
    private static @NotNull String stripGodotEdges(@NotNull String text) {
        var start = 0;
        var end = text.length();
        while (start < end && text.codePointAt(start) <= 32) {
            start += Character.charCount(text.codePointAt(start));
        }
        while (end > start && text.codePointBefore(end) <= 32) {
            end -= Character.charCount(text.codePointBefore(end));
        }
        return text.substring(start, end);
    }

    /// Exact `is_whitespace` set from Godot `char_utils.h`: ASCII controls/space plus the
    /// Unicode space separators Godot recognizes (note 0x2000-0x200b range and NBSP inclusion).
    private static boolean isGodotWhitespace(int codePoint) {
        return codePoint == ' '
                || (codePoint >= 0x09 && codePoint <= 0x0d)
                || codePoint == 0x85
                || codePoint == 0xa0
                || codePoint == 0x1680
                || (codePoint >= 0x2000 && codePoint <= 0x200b)
                || codePoint == 0x2028
                || codePoint == 0x2029
                || codePoint == 0x202f
                || codePoint == 0x205f
                || codePoint == 0x3000;
    }

    public static @NotNull String normalizeIndentedSnippet(@NotNull String rawSnippet) {
        var normalized = rawSnippet.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (normalized.isEmpty()) {
            return rawSnippet.trim();
        }
        var lines = normalized.lines().toList();
        var commonIndent = Integer.MAX_VALUE;
        for (var line : lines) {
            if (line.isBlank()) {
                continue;
            }
            var indent = 0;
            while (indent < line.length() && Character.isWhitespace(line.charAt(indent))) {
                indent++;
            }
            commonIndent = Math.min(commonIndent, indent);
        }
        if (commonIndent == Integer.MAX_VALUE || commonIndent == 0) {
            return normalized;
        }
        var strippedLines = new ArrayList<String>(lines.size());
        for (var line : lines) {
            strippedLines.add(line.isBlank() ? "" : line.substring(Math.min(commonIndent, line.length())));
        }
        return String.join("\n", strippedLines);
    }

    public static @NotNull List<String> splitLines(@NotNull String text) {
        return text.lines().toList();
    }

    /// Tests the four ASCII characters used for GDScript whitespace. This works on both
    /// UTF-16 code units and UTF-8 bytes; callers decide whether a CR must be followed by LF.
    public static boolean isGdWhitespaceChar(int value) {
        return value == ' ' || value == '\t' || value == '\n' || value == '\r';
    }

    /// Skips space, tab, LF, and complete CRLF pairs in `[start, end)`. Stops at a lone CR;
    /// line continuations and comments are not whitespace for this scan.
    public static int skipGdWhitespace(@NotNull String text, int start, int end) {
        Objects.checkFromToIndex(start, end, text.length());
        var scan = start;
        while (scan < end) {
            var value = text.charAt(scan);
            if (!isGdWhitespaceChar(value) || (value == '\r' && !isCrLfAt(text, scan, end))) {
                break;
            }
            scan += value == '\r' ? 2 : 1;
        }
        return scan;
    }

    /// Starting in code, skips GDScript whitespace, backslash-LF/CRLF continuations and
    /// `#` comments in `[start, end)`. Returns the first other offset, or `end`.
    public static int skipGdTrivia(@NotNull String text, int start, int end) {
        var scan = start;
        while (true) {
            scan = skipGdWhitespace(text, scan, end);
            if (scan == end) {
                return end;
            }
            switch (text.charAt(scan)) {
                case '#' -> scan = skipGdLineComment(text, scan, end);
                case '\\' -> {
                    var lineBreak = scan + 1;
                    if (lineBreak == end) {
                        return scan;
                    }
                    var next = text.charAt(lineBreak);
                    if (next == '\n') {
                        scan = lineBreak + 1;
                    } else if (next == '\r' && isCrLfAt(text, lineBreak, end)) {
                        scan = lineBreak + 2;
                    } else {
                        return scan;
                    }
                }
                default -> {
                    return scan;
                }
            }
        }
    }

    /// Given a `#` already identified in code at `start`, returns the first LF in
    /// `[start, end)`, or `end` if the comment has no LF in that range. Does not consume LF.
    public static int skipGdLineComment(@NotNull String text, int start, int end) {
        var lineFeed = text.indexOf('\n', start, end);
        return lineFeed < 0 ? end : lineFeed;
    }

    private static boolean isCrLfAt(@NotNull String text, int carriageReturn, int end) {
        return carriageReturn + 1 < end && text.charAt(carriageReturn + 1) == '\n';
    }

    /// Parses a GDScript integer literal lexeme into its 64-bit value.
    ///
    /// Accepted shape: optional `0x`/`0b`/`0o` radix prefix (either case) plus ASCII digits with `_`
    /// separators. The sign is intentionally excluded from this contract — unary `+`/`-` is owned
    /// by `UnaryExpression` handling in the parser AST, so signed input returns null. Malformed or
    /// overflowing lexemes also return null instead of throwing, letting reduction-style callers
    /// treat failure as "not a constant" without exception plumbing. Underscores are only legal
    /// between two digits of the active radix, matching the Godot tokenizer: leading, trailing,
    /// doubled, or prefix-adjacent underscores are malformed.
    public static @Nullable Long parseGdIntegerLexeme(@NotNull String lexeme) {
        var decomposed = decomposeGdIntegerLexeme(lexeme);
        if (decomposed == null) {
            return null;
        }
        try {
            return Long.valueOf(decomposed.digits().replace("_", ""), decomposed.radix());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /// Parses a GDScript integer literal lexeme as an unsigned 64-bit magnitude under the same
    /// lexeme rules as `parseGdIntegerLexeme`. Values in `2^63 .. 2^64 - 1` produce the matching
    /// bit pattern as a negative `long` (e.g. `2^63` yields `Long.MIN_VALUE`); malformed lexemes
    /// return null. Callers decide whether an unsigned-only edge — like the `Long.MIN_VALUE`
    /// magnitude after `Unary(-)` — is legal.
    public static @Nullable Long parseGdUnsignedIntegerLexeme(@NotNull String lexeme) {
        var decomposed = decomposeGdIntegerLexeme(lexeme);
        if (decomposed == null) {
            return null;
        }
        try {
            return Long.parseUnsignedLong(decomposed.digits().replace("_", ""), decomposed.radix());
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /// Only the exact unsigned magnitude 2^63 can be consumed as `Long.MIN_VALUE`.
    public static boolean isGdLongMinMagnitudeLexeme(@NotNull String rawLexeme) {
        var magnitude = parseGdUnsignedIntegerLexeme(rawLexeme);
        return magnitude != null && magnitude == Long.MIN_VALUE;
    }

    /// An outer unary minus may consume 2^63 only when its operand is the integer literal itself.
    public static boolean isGdLongMinUnary(@NotNull UnaryExpression unaryExpression) {
        return "-".equals(unaryExpression.operator())
                && unaryExpression.operand() instanceof LiteralExpression literal
                && ("integer".equals(literal.kind())
                || ("number".equals(literal.kind()) && literal.sourceText().indexOf('.') < 0))
                && isGdLongMinMagnitudeLexeme(literal.sourceText());
    }

    /// Shared lexeme shape split: rejects signs, extracts the optional radix prefix, and applies
    /// the between-two-digits underscore rule. Returning the digits rather than a parsed value
    /// keeps signed and unsigned decoding behind one grammar.
    private static @Nullable GdIntegerLexeme decomposeGdIntegerLexeme(@NotNull String lexeme) {
        var text = Objects.requireNonNull(lexeme, "lexeme must not be null").trim();
        var radix = 10;
        var digits = text;
        if (digits.startsWith("0x") || digits.startsWith("0X")) {
            radix = 16;
            digits = digits.substring(2);
        } else if (digits.startsWith("0b") || digits.startsWith("0B")) {
            radix = 2;
            digits = digits.substring(2);
        } else if (digits.startsWith("0o") || digits.startsWith("0O")) {
            radix = 8;
            digits = digits.substring(2);
        }
        if (!isGdIntegerDigitSequence(digits, radix)) {
            return null;
        }
        return new GdIntegerLexeme(radix, digits);
    }

    /// Java's integer parsers accept a sign and non-ASCII digits. Validate the whole radix body
    /// before conversion so only ASCII digits separated by optional single underscores are accepted.
    private static boolean isGdIntegerDigitSequence(@NotNull String digits, int radix) {
        var needsDigit = true;
        for (var i = 0; i < digits.length(); i++) {
            var ch = digits.charAt(i);
            if (ch == '_' && !needsDigit) {
                needsDigit = true;
            } else if (isAsciiRadixDigit(ch, radix)) {
                needsDigit = false;
            } else {
                return false;
            }
        }
        return !needsDigit;
    }

    private static boolean isAsciiRadixDigit(char ch, int radix) {
        return (isDecimalDigit(ch) && ch - '0' < radix)
                || (radix == 16 && ((ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F')));
    }

    private record GdIntegerLexeme(int radix, @NotNull String digits) {
    }

    /// Parses a GDScript float literal lexeme into its IEEE-754 value.
    ///
    /// Accepted shape: decimal significand with optional fraction and optional `e`/`E` exponent
    /// (`1.5`, `.5`, `1.`, `1e10`, `1.5e-2`), plus `_` separators between decimal digits. The
    /// overall sign is excluded from this contract — unary `+`/`-` is owned by `UnaryExpression`
    /// — so a leading sign returns null; an exponent sign (`1e-2`) remains part of the lexeme.
    /// Malformed lexemes return null instead of throwing.
    public static @Nullable Double parseGdFloatLexeme(@NotNull String lexeme) {
        var text = Objects.requireNonNull(lexeme, "lexeme must not be null").trim();
        if (text.isEmpty() || text.charAt(0) == '+' || text.charAt(0) == '-') {
            return null;
        }
        if (!hasLegalFloatUnderscorePlacement(text) || !isGdFloatLexemeBody(text.replace("_", ""))) {
            return null;
        }
        try {
            return Double.parseDouble(text.replace("_", ""));
        } catch (NumberFormatException _) {
            return null;
        }
    }

    /// Check separators before stripping them for significand and exponent validation.
    private static boolean hasLegalFloatUnderscorePlacement(@NotNull String text) {
        for (var i = 0; i < text.length(); i++) {
            if (text.charAt(i) != '_') {
                continue;
            }
            if (i == 0 || i == text.length() - 1) {
                return false;
            }
            if (!isDecimalDigit(text.charAt(i - 1)) || !isDecimalDigit(text.charAt(i + 1))) {
                return false;
            }
        }
        return true;
    }

    /// Significand (decimal digits with optional fraction) plus optional exponent. The significand
    /// must contain at least one digit; exponent digits are required when `e`/`E` is present.
    private static boolean isGdFloatLexemeBody(@NotNull String body) {
        var index = 0;
        var seenDigit = false;
        while (index < body.length() && isDecimalDigit(body.charAt(index))) {
            seenDigit = true;
            index++;
        }
        if (index < body.length() && body.charAt(index) == '.') {
            index++;
            while (index < body.length() && isDecimalDigit(body.charAt(index))) {
                seenDigit = true;
                index++;
            }
        }
        if (!seenDigit) {
            return false;
        }
        if (index < body.length() && (body.charAt(index) == 'e' || body.charAt(index) == 'E')) {
            index++;
            if (index < body.length() && (body.charAt(index) == '+' || body.charAt(index) == '-')) {
                index++;
            }
            var exponentStart = index;
            while (index < body.length() && isDecimalDigit(body.charAt(index))) {
                index++;
            }
            if (index == exponentStart) {
                return false;
            }
        }
        return index == body.length();
    }

    private static boolean isDecimalDigit(char character) {
        return character >= '0' && character <= '9';
    }

    public static @NotNull String escapeStringLiteral(@NotNull String value) {
        var sb = new StringBuilder();
        for (var i = 0; i < value.length(); ) {
            var codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            switch (codePoint) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (codePoint >= 0x20 && codePoint <= 0x7E) {
                        sb.append((char) codePoint);
                    } else if (codePoint <= 0xFFFF) {
                        sb.append("\\u").append(String.format("%04X", codePoint));
                    } else {
                        sb.append("\\U").append(String.format("%08X", codePoint));
                    }
                }
            }
        }
        return sb.toString();
    }

    /// Escapes a file name for a C `#line "..."` operand. Unlike [escapeStringLiteral], non-ASCII
    /// characters are emitted raw: tcc's `#line` parser copies the operand bytes verbatim without
    /// decoding escapes, so octal/UCN spellings would become the literal file name there, while
    /// raw UTF-8 bytes pass through identically on every supported compiler (generated sources are
    /// UTF-8). `"` and `\` are still escaped for clang/zig; tcc keeps those backslashes verbatim,
    /// so file names containing them are not faithfully representable across both. A raw tab is
    /// legal inside the quoted operand on both, so it passes through as well. ASCII control
    /// characters other than tab are deliberately rejected by this helper (a newline would
    /// physically split the directive).
    public static @NotNull String escapeLineDirectiveFileName(@NotNull String value) {
        var sb = new StringBuilder();
        for (var i = 0; i < value.length(); i++) {
            var c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> {
                    if ((c < 0x20 && c != '\t') || c == 0x7F) {
                        throw new IllegalArgumentException(
                                "control character cannot appear in a #line file name: 0x" + Integer.toHexString(c));
                    }
                    sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    /// Escapes decoded string content for a C UTF-8 string literal (`u8"..."`):
    /// the input is encoded to UTF-8 first, then every byte outside the printable-ASCII safe
    /// set is emitted as a fixed three-digit octal escape (embedded NUL becomes `\000`). Only
    /// `"` and `\` keep dedicated escapes — no `\n`/`\t` spellings — so the fixed-width octal
    /// can never absorb a following digit, and the low-code-point `\\uXXXX` UCN forms that C
    /// forbids never appear. Unlike [escapeStringLiteral] the output is byte-oriented: the
    /// literal decodes to exactly the UTF-8 byte count callers hand to `*_and_len` APIs.
    public static @NotNull String escapeCUtf8BytesLiteral(@NotNull String decoded) {
        return escapeCUtf8Bytes(decoded.getBytes(StandardCharsets.UTF_8));
    }

    /// Byte-level companion of [escapeCUtf8BytesLiteral] for callers that already hold the
    /// UTF-8 bytes, keeping the literal text and any explicit byte-length argument derived
    /// from the same array.
    public static @NotNull String escapeCUtf8Bytes(byte @NotNull [] utf8Bytes) {
        var sb = new StringBuilder(utf8Bytes.length);
        for (var b : utf8Bytes) {
            switch (b) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                default -> {
                    var ub = Byte.toUnsignedInt(b);
                    if (ub >= 0x20 && ub <= 0x7E) {
                        sb.append((char) ub);
                    } else {
                        // Fixed three digits: C octal escapes stop after three anyway, so a
                        // trailing literal digit can never extend the escape (`"\0001"`).
                        sb.append('\\')
                                .append((char) ('0' + (ub >> 6)))
                                .append((char) ('0' + ((ub >> 3) & 7)))
                                .append((char) ('0' + (ub & 7)));
                    }
                }
            }
        }
        return sb.toString();
    }

    /// Escapes decoded string content for the LIR text format's quoted string operands.
    /// `\\`, `\"`, `\n`, `\r` and `\t` keep dedicated escapes; control characters without a
    /// named escape, the XML noncharacters U+FFFE/U+FFFF, and unpaired UTF-16 surrogates are
    /// emitted as fixed-width `\\uXXXX` so the output stays inside the XML 1.0 character set
    /// and survives embedding in DOM text nodes. Valid surrogate pairs and all other
    /// characters (including non-ASCII text) pass through raw.
    public static @NotNull String escapeLirStringLiteral(@NotNull String content) {
        var sb = new StringBuilder(content.length());
        for (var i = 0; i < content.length(); i++) {
            var c = content.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < content.length()
                            && Character.isLowSurrogate(content.charAt(i + 1))) {
                        // A valid pair encodes a supplementary code point — XML-legal raw text.
                        sb.append(c).append(content.charAt(++i));
                    } else if (isLirXmlUnsafeChar(c)) {
                        sb.append("\\u").append(String.format("%04X", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    /// Inverse of [escapeLirStringLiteral]. Only the escapes the LIR format may contain are
    /// accepted — `\n`, `\r`, `\t`, `\\`, `\"` and fixed four-hex-digit `\\uXXXX`. A truncated
    /// `\\u`, non-hex digits, any other escape letter, or a trailing lone backslash is a hard
    /// error: silently dropping the backslash would turn a serialized `\\u0000` into the
    /// literal text `u0000` instead of reporting the corruption.
    public static @NotNull String unescapeLirStringLiteral(@NotNull String content) {
        var out = new StringBuilder(content.length());
        for (var i = 0; i < content.length(); i++) {
            var c = content.charAt(i);
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (++i >= content.length()) {
                throw new IllegalArgumentException("truncated escape: lone trailing backslash");
            }
            switch (content.charAt(i)) {
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case '\\' -> out.append('\\');
                case '"' -> out.append('"');
                case 'u' -> {
                    if (i + 4 >= content.length()) {
                        throw new IllegalArgumentException("truncated \\uXXXX escape");
                    }
                    var hex = content.substring(i + 1, i + 5);
                    // `Integer.parseInt` would silently accept a leading sign or non-ASCII
                    // digits, so the four characters are verified before parsing.
                    for (var h = 0; h < hex.length(); h++) {
                        var digit = hex.charAt(h);
                        var isAsciiHex = (digit >= '0' && digit <= '9')
                                || (digit >= 'a' && digit <= 'f') || (digit >= 'A' && digit <= 'F');
                        if (!isAsciiHex) {
                            throw new IllegalArgumentException("malformed \\uXXXX escape: '" + hex + "'");
                        }
                    }
                    out.append((char) Integer.parseInt(hex, 16));
                    i += 4;
                }
                default -> throw new IllegalArgumentException(
                        "unsupported escape '\\" + content.charAt(i) + "'");
            }
        }
        return out.toString();
    }

    /// XML 1.0 cannot represent control characters (the named-escape trio was filtered
    /// earlier), surrogate code units, or U+FFFE/U+FFFF, so each becomes a textual `\\uXXXX`.
    private static boolean isLirXmlUnsafeChar(char c) {
        return c < 0x20 || (c >= 0x7F && c <= 0x9F) || (c >= 0xD800 && c <= 0xDFFF)
                || c == 0xFFFE || c == 0xFFFF;
    }

    /// Decodes a full GDScript source lexeme into the runtime payload stored by LIR.
    ///
    /// Ordinary strings, raw `r`-prefixed strings, and `&`-prefixed StringName literals accept
    /// both quote characters and single or triple delimiters. The returned payload has no delimiters.
    public static @NotNull String decodeGdStringLexeme(@NotNull String lexeme) {
        var text = Objects.requireNonNull(lexeme, "lexeme must not be null");
        var raw = text.startsWith("r");
        var quoteIndex = raw || text.startsWith("&") ? 1 : 0;
        if (text.length() - quoteIndex < 2 || isNotGdStringQuote(text.charAt(quoteIndex))) {
            throw invalidGdStringLexeme(text);
        }
        return decodeStringBody(text, quoteIndex, text.charAt(quoteIndex), raw, StringUtil::invalidGdStringLexeme);
    }

    /// The first unescaped closing delimiter must end the lexeme. To match the tokenizer, a
    /// non-raw backslash-CR pair skips the following code point for delimiting, even when it is
    /// not LF. Keep the original content so payload decoding can distinguish CR from CRLF.
    private static @NotNull String decodeStringBody(
            @NotNull String text,
            int quoteIndex,
            char quote,
            boolean raw,
            @NotNull Function<String, IllegalArgumentException> invalidLexemeFactory
    ) {
        var delimiterLength = hasTripleQuote(text, quoteIndex, quote) ? 3 : 1;
        var contentStart = quoteIndex + delimiterLength;
        var i = contentStart;
        while (i < text.length()) {
            var ch = text.charAt(i);
            if (ch == '\\') {
                if (++i == text.length()) {
                    break;
                }
                var escaped = text.codePointAt(i);
                if (raw) {
                    if (escaped == quote || escaped == '\\') {
                        i++;
                    }
                } else {
                    i += Character.charCount(escaped);
                    if (escaped == '\r' && i < text.length()) {
                        i += Character.charCount(text.codePointAt(i));
                    }
                }
            } else if (ch == quote && (delimiterLength == 1 || hasTripleQuote(text, i, quote))) {
                if (i + delimiterLength != text.length()) {
                    throw invalidLexemeFactory.apply(text);
                }
                return decodeStringContent(text.substring(contentStart, i), raw);
            } else {
                i++;
            }
        }
        throw invalidLexemeFactory.apply(text);
    }

    private static boolean isNotGdStringQuote(char ch) {
        return ch != '"' && ch != '\'';
    }

    private static boolean hasTripleQuote(@NotNull String text, int index, char quote) {
        return index <= text.length() - 3
                && text.charAt(index) == quote
                && text.charAt(index + 1) == quote
                && text.charAt(index + 2) == quote;
    }

    /// Raw string payloads are verbatim: the Godot tokenizer only treats `\<quote>` and `\\`
    /// specially for termination, and both pairs stay in the payload unchanged.
    private static @NotNull String decodeStringContent(@NotNull String content, boolean raw) {
        return raw ? content : unescapeQuoted(content);
    }

    /// Decodes a `^`-prefixed NodePath lexeme with single or triple delimiters of either quote.
    ///
    /// The returned payload never contains the leading `^` or the outer quotes. Malformed lexemes
    /// fail fast with `IllegalArgumentException`; producers that treat unreducible shapes as
    /// non-constant must catch and convert to their own miss sentinel.
    public static @NotNull String decodeNodePathLexeme(@NotNull String lexeme) {
        var text = Objects.requireNonNull(lexeme, "lexeme must not be null");
        if (text.length() < 3 || text.charAt(0) != '^' || isNotGdStringQuote(text.charAt(1))) {
            throw invalidGdNodePathLexeme(text);
        }
        return decodeStringBody(text, 1, text.charAt(1), false, StringUtil::invalidGdNodePathLexeme);
    }

    /// Decodes a `$...` / `%...` get-node source lexeme into the NodePath payload passed to the
    /// runtime `Node.get_node` call.
    ///
    /// Quoted forms (`$"..."` / `%"..."`) decode the quoted section; bare forms keep the path text
    /// as-is (including `/root/...` absolute paths). The `%` prefix is preserved so the runtime
    /// unique-name lookup stays distinguishable from a plain path.
    public static @NotNull String decodeGetNodePathLexeme(@NotNull String lexeme) {
        var text = Objects.requireNonNull(lexeme, "lexeme must not be null");
        if (text.length() < 2 || (text.charAt(0) != '$' && text.charAt(0) != '%')) {
            throw new IllegalArgumentException("Invalid GDScript get-node lexeme: " + lexeme);
        }
        if (text.charAt(1) != '"') {
            return text.charAt(0) == '$' ? text.substring(1) : text;
        }
        if (text.length() < 3 || text.charAt(text.length() - 1) != '"') {
            throw new IllegalArgumentException("Invalid GDScript get-node lexeme: " + lexeme);
        }
        var decoded = unescapeQuoted(text.substring(2, text.length() - 1));
        return text.charAt(0) == '%' ? "%" + decoded : decoded;
    }

    /// Decodes the escape sequences of a regular (non-raw) GDScript string payload.
    ///
    /// The accepted escape set matches the Godot 4.5.1 tokenizer: `a b f n r t v ' "` and `\`
    /// after a backslash, backslash-`u` with exactly 4 hex digits, backslash-`U` with exactly 6
    /// hex digits, and backslash-newline line continuation (contributes nothing). Escaped UTF-16
    /// lead surrogates must pair with a trail surrogate escape, combining into one code point.
    /// Unknown escapes, invalid hex digits, unpaired surrogates, and code points above U+10FFFF
    /// are all hard errors — Godot reports them instead of silently dropping the backslash.
    public static @NotNull String unescapeQuoted(@NotNull String content) {
        var out = new StringBuilder();
        var pendingLeadSurrogate = -1;
        for (var i = 0; i < content.length(); i++) {
            var ch = content.charAt(i);
            if (ch != '\\') {
                pendingLeadSurrogate = requireNoPendingLeadSurrogate(pendingLeadSurrogate);
                out.append(ch);
                continue;
            }
            if (i + 1 >= content.length()) {
                throw new IllegalArgumentException("Unterminated escape sequence in literal: lone trailing backslash");
            }
            var next = content.charAt(++i);
            switch (next) {
                case 'a' -> pendingLeadSurrogate = appendEscaped(out, '\u0007', pendingLeadSurrogate);
                case 'b' -> pendingLeadSurrogate = appendEscaped(out, '\b', pendingLeadSurrogate);
                case 'f' -> pendingLeadSurrogate = appendEscaped(out, '\f', pendingLeadSurrogate);
                case 'n' -> pendingLeadSurrogate = appendEscaped(out, '\n', pendingLeadSurrogate);
                case 'r' -> pendingLeadSurrogate = appendEscaped(out, '\r', pendingLeadSurrogate);
                case 't' -> pendingLeadSurrogate = appendEscaped(out, '\t', pendingLeadSurrogate);
                case 'v' -> pendingLeadSurrogate = appendEscaped(out, '\u000B', pendingLeadSurrogate);
                case '\'' -> pendingLeadSurrogate = appendEscaped(out, '\'', pendingLeadSurrogate);
                case '"' -> pendingLeadSurrogate = appendEscaped(out, '"', pendingLeadSurrogate);
                case '\\' -> pendingLeadSurrogate = appendEscaped(out, '\\', pendingLeadSurrogate);
                case 'u', 'U' -> {
                    var hexLength = next == 'u' ? 4 : 6;
                    if (i + hexLength >= content.length()) {
                        throw new IllegalArgumentException("Invalid unicode escape in literal: \\" + next);
                    }
                    var hex = content.substring(i + 1, i + 1 + hexLength);
                    int value;
                    try {
                        value = Integer.parseInt(hex, 16);
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException(
                                "Invalid hexadecimal digit in unicode escape sequence: \\" + next + hex,
                                exception
                        );
                    }
                    i += hexLength;
                    pendingLeadSurrogate = appendUnicodeEscape(out, value, pendingLeadSurrogate);
                }
                case '\n' -> // Backslash-newline line continuation contributes nothing to the payload.
                        pendingLeadSurrogate = requireNoPendingLeadSurrogate(pendingLeadSurrogate);
                case '\r' -> {
                    pendingLeadSurrogate = requireNoPendingLeadSurrogate(pendingLeadSurrogate);
                    if (i + 1 < content.length() && content.charAt(i + 1) == '\n') {
                        // Backslash-CRLF is a line continuation and contributes nothing.
                        i++;
                    } else {
                        // Godot keeps the backslash and drops the lone carriage return.
                        out.append('\\');
                    }
                }
                default -> throw new IllegalArgumentException("Invalid escape in literal: \\" + next);
            }
        }
        requireNoPendingLeadSurrogate(pendingLeadSurrogate);
        return out.toString();
    }

    /// Appends a simple ASCII escape value. A pending lead surrogate makes the sequence invalid
    /// because the surrogate never found its trail pair.
    private static int appendEscaped(@NotNull StringBuilder out, char value, int pendingLeadSurrogate) {
        requireNoPendingLeadSurrogate(pendingLeadSurrogate);
        out.append(value);
        return -1;
    }

    /// Appends a unicode escape value, combining UTF-16 lead/trail surrogate pairs into a
    /// single code point exactly like the Godot tokenizer does.
    private static int appendUnicodeEscape(@NotNull StringBuilder out, int value, int pendingLeadSurrogate) {
        if (value >= 0xD800 && value <= 0xDBFF) {
            if (pendingLeadSurrogate >= 0) {
                throw new IllegalArgumentException("Invalid UTF-16 sequence in literal: unpaired lead surrogate");
            }
            return value;
        }
        if (value >= 0xDC00 && value <= 0xDFFF) {
            if (pendingLeadSurrogate < 0) {
                throw new IllegalArgumentException("Invalid UTF-16 sequence in literal: unpaired trail surrogate");
            }
            out.appendCodePoint((pendingLeadSurrogate << 10) + value - ((0xD800 << 10) + 0xDC00 - 0x10000));
            return -1;
        }
        requireNoPendingLeadSurrogate(pendingLeadSurrogate);
        if (value > 0x10FFFF) {
            throw new IllegalArgumentException("Invalid unicode escape in literal: code point above U+10FFFF");
        }
        out.appendCodePoint(value);
        return -1;
    }

    private static int requireNoPendingLeadSurrogate(int pendingLeadSurrogate) {
        if (pendingLeadSurrogate >= 0) {
            throw new IllegalArgumentException("Invalid UTF-16 sequence in literal: unpaired lead surrogate");
        }
        return -1;
    }

    private static @NotNull IllegalArgumentException invalidGdStringLexeme(@NotNull String lexeme) {
        return new IllegalArgumentException("Invalid GDScript string lexeme: " + lexeme);
    }

    private static @NotNull IllegalArgumentException invalidGdNodePathLexeme(@NotNull String lexeme) {
        return new IllegalArgumentException("Invalid GDScript node path lexeme: " + lexeme);
    }
}
