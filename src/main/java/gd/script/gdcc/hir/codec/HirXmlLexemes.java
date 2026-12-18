package gd.script.gdcc.hir.codec;

import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.Nullable;

/// Encodes and decodes v1 HIR payloads independently of XML entity escaping.
final class HirXmlLexemes {
    private HirXmlLexemes() {
    }

    /// Escapes a free attribute payload without surrounding quotes.
    static String freeAttribute(String value) {
        return StringUtil.escapeLirStringLiteral(value).replace(" ", "\\u0020");
    }

    /// Decodes a free attribute after XML has resolved entities and normalized whitespace.
    static String decodeFreeAttribute(String value) {
        for (var index = 0; index < value.length(); index++) {
            switch (value.charAt(index)) {
                case '\t', '\n', '\r', ' ' ->
                        throw new IllegalArgumentException("Unescaped XML whitespace in free attribute");
                default -> {
                }
            }
        }
        return StringUtil.unescapeLirStringLiteral(value);
    }

    /// Writes one quoted instruction token, preserving ordinary spaces within it.
    static String quoted(String value) {
        return '"' + StringUtil.escapeLirStringLiteral(value) + '"';
    }

    static String bool(boolean value) {
        return Boolean.toString(value);
    }

    static String integer(long value) {
        return Long.toString(value);
    }

    static String floating(double value) {
        return Double.toString(value);
    }

    /// Each dictionary hint slot is present on the wire, even when its value is absent.
    static String dictionaryHint(@Nullable String value) {
        return value == null ? "-" : quoted(value);
    }
}
