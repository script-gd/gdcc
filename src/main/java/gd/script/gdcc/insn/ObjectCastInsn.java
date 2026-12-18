package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/// Runtime object class cast for GDScript `as` (Object / Variant / Nil source → object target).
///
/// Text form: `$result = object_cast "<class_name>" $value` (opcode text unchanged).
///
/// @param className must be the canonical / Godot-facing runtime name; parser stores it as opaque text.
/// @param value     is the source operand (source may be Object, Variant, or Nil).
/// @param result    is optional: null means validated no-op at the backend (no runtime cast).
/// @param <P>       the instruction phase
public record ObjectCastInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull String className,
        @NotNull Use<P> value
) implements TypeInstruction<P>, HirInstruction<P> {

    public ObjectCastInsn {
        Objects.requireNonNull(className, "className must not be null");
        Objects.requireNonNull(value, "valueId must not be null");
        if (value instanceof LirSlot(var valueId)) {
            Objects.requireNonNull(valueId, "valueId must not be null");
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.OBJECT_CAST;
    }

    public static ObjectCastInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull String className,
            @NotNull String valueId
    ) {
        return new ObjectCastInsn<>(LirSlot.ofNullableId(resultId), className, new LirSlot(valueId));
    }
}
