package gd.script.gdcc.hir.codec;

import gd.script.gdcc.insn.HirUse;

import java.util.List;
import java.util.StringJoiner;

/// Joins one instruction's already encoded tokens without XML escaping or a line ending.
final class HirLineWriter {
    private final StringBuilder text = new StringBuilder();

    void results(List<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        var prefix = new StringJoiner(", ", "", " = ");
        for (var id : ids) {
            prefix.add("$" + requireId(id));
        }
        text.append(prefix);
    }

    void opcode(String mnemonic) {
        text.append(mnemonic);
    }

    void token(String encoded) {
        text.append(' ').append(encoded);
    }

    static String use(String id, HirUse.Mode mode) {
        var value = "$" + requireId(id);
        return switch (mode) {
            case PLAIN -> value;
            case CONSUME -> "consume{" + value + "}";
            case TAKE -> "take{" + value + "}";
        };
    }

    void edge(String target, List<String> arguments) {
        token(requireId(target) + "(" + String.join(",", arguments) + ")");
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
