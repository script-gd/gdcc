package gd.script.gdcc.hir.codec;

import gd.script.gdcc.exception.InvalidHirModuleException;
import gd.script.gdcc.hir.codec.HirXmlInput.Element;
import gd.script.gdcc.insn.HirOwnership;

import java.util.Arrays;

/// Checks structural XML without normalizing names, payloads, or child order.
final class HirXmlStructure {
    private HirXmlStructure() {
    }

    static void checkAttributes(Element element, String... allowed) {
        var names = Arrays.asList(allowed);
        for (var attribute : element.attributes().keySet()) {
            if (!names.contains(attribute)) {
                throw invalid(element, "unexpected attribute '" + attribute + "'");
            }
        }
    }

    static String requireAttribute(Element element, String name) {
        var value = element.attributes().get(name);
        if (value == null) {
            throw invalid(element, "missing attribute '" + name + "'");
        }
        return value;
    }

    static HirOwnership readOwnership(Element element) {
        var value = requireAttribute(element, "ownership");
        return switch (value) {
            case "trivial" -> HirOwnership.TRIVIAL;
            case "owned" -> HirOwnership.OWNED;
            case "borrowed" -> HirOwnership.BORROWED;
            default -> throw invalid(element, "invalid ownership '" + value + "'");
        };
    }

    /// Decodes a present free attribute without losing its XML position or the lexical failure.
    static String decodeFreeAttribute(Element element, String attribute, String rawValue) {
        try {
            return HirXmlLexemes.decodeFreeAttribute(rawValue);
        } catch (IllegalArgumentException ex) {
            throw new InvalidHirModuleException(position(element) + ": invalid attribute '"
                    + attribute + "': " + ex.getMessage(), ex);
        }
    }

    static void checkStructuralText(Element element) {
        var text = element.text();
        for (var i = 0; i < text.length(); i++) {
            switch (text.charAt(i)) {
                case ' ', '\t', '\r', '\n' -> {
                }
                default -> throw invalid(element, "non-whitespace text is not allowed here");
            }
        }
    }

    static InvalidHirModuleException invalid(Element element, String message) {
        return new InvalidHirModuleException(position(element) + ": " + message);
    }

    static String position(Element element) {
        var position = element.position();
        return "XML line " + position.line() + ", column " + position.column() + ", <" + element.name() + ">";
    }
}
