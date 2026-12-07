package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GdInstruction;
import gd.script.gdcc.insn.Phase.Lir;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/// Populates a fresh Array or Dictionary from already-materialized element/key/value slots.
///
/// Text form: `$result = construct_container_literal $op0 $op1 ...`
/// Family is decided solely by the result variable type (`GdArrayType` vs `GdDictionaryType`):
/// - Array: elements are element0..elementN
/// - Dictionary: elements are key0/value0/key1/value1/... (count must be even at backend)
///
/// An empty element list is legal. This differs from `construct_array` and `construct_dictionary`.
///
/// @param <P>      the instruction phase
/// @param result   the destination for the result, if present
/// @param elements the ordered elements or alternating dictionary keys and values
public record ConstructContainerLiteralInsn<P extends Phase>(
        @Nullable Def<P> result,
        @NotNull List<Operand<P>> elements
) implements ConstructionInstruction<P>, HirInstruction<P> {

    public ConstructContainerLiteralInsn {
        elements = List.copyOf(Objects.requireNonNull(elements, "operands must not be null"));
        for (var index = 0; index < elements.size(); index++) {
            var operand = elements.get(index);
            if (!(operand instanceof Use<?>)) {
                throw new IllegalArgumentException(
                        "construct_container_literal operand[" + index + "] must be VariableOperand, got "
                                + operand.getClass().getSimpleName()
                );
            }
        }
    }

    @Override
    public GdInstruction opcode() {
        return GdInstruction.CONSTRUCT_CONTAINER_LITERAL;
    }

    public static ConstructContainerLiteralInsn<Lir> lir(
            @Nullable String resultId,
            @NotNull List<Operand<Lir>> operands
    ) {
        return new ConstructContainerLiteralInsn<>(LirSlot.ofNullableId(resultId), operands);
    }
}
