package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/// Builtin conversion for GDScript `as`, or an explicit same-family type declaration in HIR.
///
/// Text form: `$result = builtin_cast "<target_type_name>" $value`.
///
/// @param targetTypeName is opaque compile-time type text from `GdType.getTypeName()`
/// (e.g. `"int"`, `"Array[int]"`, `"Dictionary[String, int]"`); the parser does not re-resolve it.
/// @param result         is required. LIR uses other instructions for identity and Variant-target casts.
/// @param <P>            the instruction phase
/// @param value          the input value
public record BuiltinCastInsn<P extends Phase>(
        @NotNull Def<P> result,
        @NotNull String targetTypeName,
        @NotNull Use<P> value
) implements TypeInstruction<P>, HirInstruction<P> {

    public BuiltinCastInsn {
        Objects.requireNonNull(result, "resultId must not be null");
        if (result instanceof LirSlot(var resultId)) {
            Objects.requireNonNull(resultId, "resultId must not be null");
        }
        Objects.requireNonNull(targetTypeName, "targetTypeName must not be null");
        Objects.requireNonNull(value, "valueId must not be null");
        if (value instanceof LirSlot(var valueId)) {
            Objects.requireNonNull(valueId, "valueId must not be null");
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.BUILTIN_CAST;
    }

    public static BuiltinCastInsn<Lir> lir(
            @NotNull String resultId,
            @NotNull String targetTypeName,
            @NotNull String valueId
    ) {
        return new BuiltinCastInsn<>(new LirSlot(resultId), targetTypeName, new LirSlot(valueId));
    }
}
