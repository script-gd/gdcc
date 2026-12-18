package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Type test shared by HIR and LIR (GDScript `is` / `is not`).
///
/// Represents `$result = is_instance_of "<type_name>" $value`. [typeName] is the full compile-time
/// type text (builtin name, canonical object class, or parameterized container like `"Array[int]"`);
/// [value] is the ordinary typed value being tested (not forced to Variant).
/// HIR preserves unresolved target text and requires a result without proving its Boolean
/// type. LIR backend dispatch uses the value's static type and the target name.
///
/// @param <P>      the instruction phase
/// @param result   required in HIR, optional in the LIR representation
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
