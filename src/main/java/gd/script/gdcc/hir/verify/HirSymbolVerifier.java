package gd.script.gdcc.hir.verify;

import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.Nullable;

/// Raw symbols must survive XML without using the escape rules for literal payloads.
public final class HirSymbolVerifier {
    private HirSymbolVerifier() {
    }

    public static boolean isWhitespace(int codePoint) {
        return StringUtil.isUnicodeWhitespace(codePoint);
    }

    public static boolean isInvalidXmlCharacter(int codePoint) {
        return !(codePoint == '\t' || codePoint == '\n' || codePoint == '\r'
                || (codePoint >= 0x20 && codePoint <= 0xD7FF)
                || (codePoint >= 0xE000 && codePoint <= 0xFFFD)
                || (codePoint >= 0x10000 && codePoint <= 0x10FFFF));
    }

    /// Type targets can contain ASCII spaces, for example in `Dictionary[int, String]`.
    public static void checkInstructionText(@Nullable String value, boolean allowTypeSpaces) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing instruction symbol or type");
        }
        for (var index = 0; index < value.length(); ) {
            var cp = value.codePointAt(index);
            if (isInvalidXmlCharacter(cp) || (isWhitespace(cp) && !(allowTypeSpaces && cp == ' '))) {
                throw new IllegalArgumentException("Unrepresentable instruction symbol or type character U+"
                        + Integer.toHexString(cp));
            }
            index += Character.charCount(cp);
        }
    }
}
