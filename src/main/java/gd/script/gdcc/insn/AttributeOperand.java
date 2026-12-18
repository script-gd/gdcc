package gd.script.gdcc.insn;

import gd.script.gdcc.enums.GodotOperator;
import org.jetbrains.annotations.NotNull;

/// An operand encoded directly in an instruction rather than read from a variable or value.
///
/// @param <P> the instruction phase
public sealed interface AttributeOperand<P extends Phase> extends Operand<P>
        permits AttributeOperand.StringValue, AttributeOperand.IntValue, AttributeOperand.FloatValue,
        AttributeOperand.BooleanValue, AttributeOperand.OperatorValue {

    /// Carries a string without normalization.
    ///
    /// @param <P>   the instruction phase
    /// @param value the string payload
    record StringValue<P extends Phase>(@NotNull String value) implements AttributeOperand<P> {
    }

    /// A signed 64-bit attribute.
    ///
    /// @param <P>   the instruction phase
    /// @param value the integer payload
    record IntValue<P extends Phase>(long value) implements AttributeOperand<P> {
    }

    /// A double-precision attribute.
    ///
    /// @param <P>   the instruction phase
    /// @param value the floating-point payload
    record FloatValue<P extends Phase>(double value) implements AttributeOperand<P> {
    }

    /// A flag encoded directly in an instruction.
    ///
    /// @param <P>   the instruction phase
    /// @param value the flag
    record BooleanValue<P extends Phase>(boolean value) implements AttributeOperand<P> {
    }

    /// Carries an operator without converting it to a text token.
    ///
    /// @param <P>      the instruction phase
    /// @param operator the selected operator
    record OperatorValue<P extends Phase>(@NotNull GodotOperator operator) implements AttributeOperand<P> {
    }
}
