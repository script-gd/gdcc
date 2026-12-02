package gd.script.gdcc.insn;

/// Allocates opaque SSA value and block identities for one function.
/// Domains and their handles have reference identity, independent of display names.
public final class HirFunctionDomain {
    private HirFunctionDomain() {
    }

    /// Creates an independent function domain.
    public static HirFunctionDomain create() {
        return new HirFunctionDomain();
    }

    /// Allocates a fresh value identity in this domain.
    public ValueId allocateValue() {
        return new ValueId(this);
    }

    /// Allocates a fresh block identity in this domain.
    public BlockId allocateBlock() {
        return new BlockId(this);
    }

    /// Tests whether this domain allocated the given value identity.
    public boolean owns(ValueId id) {
        return id != null && id.owner == this;
    }

    /// Tests whether this domain allocated the given block identity.
    public boolean owns(BlockId id) {
        return id != null && id.owner == this;
    }

    /// Identity shared by the definition and uses of one SSA value.
    public static final class ValueId {
        private final HirFunctionDomain owner;

        private ValueId(HirFunctionDomain owner) {
            this.owner = owner;
        }
    }

    /// Identity shared by a block and the edges that target it.
    public static final class BlockId {
        private final HirFunctionDomain owner;

        private BlockId(HirFunctionDomain owner) {
            this.owner = owner;
        }
    }
}
