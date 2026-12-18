package gd.script.gdcc.insn;

/// The resource responsibility of a HIR definition, independent of its type.
public enum HirOwnership {
    TRIVIAL, OWNED, BORROWED
}
