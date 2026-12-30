package gd.script.gdcc.insn;

/// Only an explicit RAW operand bypasses GDCC property accessors. The receiver slot and
/// enclosing function do not distinguish a bare field reference from a qualified access.
public enum PropertyAccessMode {
    DEFAULT,
    RAW;

    public static final String RAW_TOKEN = "raw";
}
