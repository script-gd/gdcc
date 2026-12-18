package gd.script.gdcc.insn;

/// Opcode identities for operations that have no LIR instruction shape.
public enum HirOpcode implements Opcode {
    AWAIT_SIGNAL("await_signal"),
    AWAIT_COROUTINE("await_coroutine"),
    COPY_VALUE("copy_value"),
    DROP_VALUE("drop_value"),
    DYN_CALL_METHOD("dyn_call_method"),
    VARIANT_TYPE_REQUIRES_WRITEBACK("variant_type_requires_writeback"),
    WITH_PROPERTY("with_property");

    private final String mnemonic;

    HirOpcode(String mnemonic) {
        this.mnemonic = mnemonic;
    }

    @Override
    public String opcodeName() {
        return mnemonic;
    }
}
