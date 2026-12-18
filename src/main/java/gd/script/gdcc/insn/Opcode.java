package gd.script.gdcc.insn;

/// Stable identity of an instruction operation, independent of its operand layout.
public interface Opcode {
    /// Returns the canonical textual name of this opcode. Equal names do not imply equal opcode identities.
    String opcodeName();
}
