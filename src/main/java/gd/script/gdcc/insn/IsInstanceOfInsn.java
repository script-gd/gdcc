package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Unified type-test LIR instruction (GDScript `is` / `is not`).
///
/// Represents `$result = is_instance_of "<type_name>" $value`. [typeName] is the full compile-time
/// type text (builtin name, canonical object class, or parameterized container like `"Array[int]"`);
/// [value] is the ordinary typed value being tested (not forced to Variant).
/// Backend dispatches by value static type + type name; see the frontend type-test implementation
/// contract.
///
/// @param <P>      the instruction phase
/// @param result   the destination for the result, if present
/// @param typeName the compile-time type text
/// @param value    the input value
public record IsInstanceOfInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String typeName,
        @NotNull Use<P> value
) implements TypeInstruction<P>, HirInstruction<P> {

    public IsInstanceOfInsn {
        Objects.requireNonNull(typeName, "typeName must not be null");
        Objects.requireNonNull(value, "valueId must not be null");
        if (value instanceof LirSlot(var valueId)) {
            Objects.requireNonNull(valueId, "valueId must not be null");
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.IS_INSTANCE_OF;
    }

    public static IsInstanceOfInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String typeName,
            @NotNull String valueId
    ) {
        return new IsInstanceOfInsn<>(LirSlot.ofNullableId(resultId), typeName, new LirSlot(valueId));
    }
}
