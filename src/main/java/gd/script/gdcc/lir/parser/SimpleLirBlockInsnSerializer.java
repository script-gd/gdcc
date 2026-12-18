package gd.script.gdcc.lir.parser;


import gd.script.gdcc.enums.LifecycleProvenance;
import gd.script.gdcc.exception.LirInsnSerializationException;
import gd.script.gdcc.insn.AttributeOperand.BooleanValue;
import gd.script.gdcc.insn.AttributeOperand.FloatValue;
import gd.script.gdcc.insn.AttributeOperand.IntValue;
import gd.script.gdcc.insn.AttributeOperand.OperatorValue;
import gd.script.gdcc.insn.AttributeOperand.StringValue;
import gd.script.gdcc.insn.LifecycleInstruction;
import gd.script.gdcc.insn.LirEdge;
import gd.script.gdcc.insn.LirInstruction;
import gd.script.gdcc.insn.LirSlot;
import gd.script.gdcc.insn.Operand;
import gd.script.gdcc.insn.Phase.Lir;
import gd.script.gdcc.insn.VarargOperand;
import gd.script.gdcc.lir.LirInstructionOps;
import gd.script.gdcc.util.StringUtil;

import java.io.IOException;
import java.io.Writer;
import java.util.List;

import org.jetbrains.annotations.NotNull;

/// Simple text-based serializer for LIR basic-block instruction lists.
public final class SimpleLirBlockInsnSerializer implements LirBlockInsnSerializer {
    @Override
    public void serialize(@NotNull List<LirInstruction<Lir>> insnList, @NotNull Writer writer) throws IOException {
        for (int i = 0; i < insnList.size(); i++) {
            var insn = insnList.get(i);
            try {
                var sb = new StringBuilder();

                // optional result
                var resultId = LirInstructionOps.resultId(insn);
                if (resultId != null) {
                    sb.append('$').append(resultId).append(" = ");
                }

                // opcode (textual form from enum)
                sb.append(insn.opcode().opcode());

                // operands
                for (var op : LirInstructionOps.operands(insn)) {
                    sb.append(' ');
                    appendOperand(sb, op);
                }
                appendLifecycleProvenance(sb, insn);

                sb.append(';');
                writer.write(sb.toString());
                writer.write('\n');
            } catch (LirInsnSerializationException e) {
                throw e; // rethrow
            } catch (Exception e) {
                throw new LirInsnSerializationException(i, insn, e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
    }

    private static void appendOperand(StringBuilder sb, Operand<Lir> op) {
        switch (op) {
            case LirSlot(var id) -> sb.append('$').append(id);
            case LirEdge(var label) -> sb.append(label);
            case StringValue(var value) -> sb.append('"').append(StringUtil.escapeLirStringLiteral(value)).append('"');
            case IntValue(var value) -> sb.append(value);
            // Canonical float output is Java `Double.toString`: `NaN`, `Infinity`,
            // `-Infinity`, `-0.0`, and float-shaped integers like `1.0` — the parser
            // round-trips all of these as FLOAT tokens.
            case FloatValue(var value) -> sb.append(value);
            case BooleanValue(var value) -> sb.append(value);
            case OperatorValue(var operator) -> sb.append('"').append(operator.name()).append('"');
            case VarargOperand(var values) -> {
                var first = true;
                for (var inner : values) {
                    if (!first) sb.append(' ');
                    appendOperand(sb, inner);
                    first = false;
                }
            }
        }
    }

    private static void appendLifecycleProvenance(@NotNull StringBuilder sb, @NotNull LirInstruction<Lir> insn) {
        if (!(insn instanceof LifecycleInstruction<Lir> lifecycleInstruction)) {
            return;
        }
        var provenance = lifecycleInstruction.getProvenance();
        if (provenance == LifecycleProvenance.UNKNOWN) {
            return;
        }
        sb.append(' ').append('"').append(provenance.name()).append('"');
    }
}
