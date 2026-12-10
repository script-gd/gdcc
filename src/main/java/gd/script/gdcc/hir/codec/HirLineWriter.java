package gd.script.gdcc.hir.codec;

import java.util.List;
import java.util.StringJoiner;

/// Joins one instruction's already encoded tokens without XML escaping or a line ending.
final class HirLineWriter {
    private final StringBuilder text = new StringBuilder();

    void result(String id) {
        text.append('$').append(requireId(id)).append(" = ");
    }

    void opcode(String mnemonic) {
        text.append(mnemonic);
    }

    void token(String encoded) {
        text.append(' ').append(encoded);
    }

    void use(String id) {
        text.append(" $").append(requireId(id));
    }

    void edge(String target, List<String> arguments) {
        var edge = new StringJoiner(",", requireId(target) + "(", ")");
        for (var argument : arguments) {
            edge.add("$" + requireId(argument));
        }
        text.append(' ').append(edge);
    }

    String finish() {
        return text + ";";
    }

    private static String requireId(String id) {
        if (id == null) {
            throw new IllegalArgumentException("Cannot write a missing HIR wire ID");
        }
        return id;
    }
}
