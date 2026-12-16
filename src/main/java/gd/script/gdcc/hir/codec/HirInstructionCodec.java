package gd.script.gdcc.hir.codec;

import gd.script.gdcc.hir.codec.HirLineCursor.Kind;
import gd.script.gdcc.hir.codec.HirLineCursor.Token;
import gd.script.gdcc.insn.HirDef;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;
import gd.script.gdcc.insn.HirFunctionDomain.ValueId;
import gd.script.gdcc.insn.HirInstruction;
import gd.script.gdcc.insn.Phase.Hir;

import java.util.ArrayList;
import java.util.List;

/// Maps one physical instruction line to or from a phase-qualified HIR instruction.
final class HirInstructionCodec {
    private static final HirInsnForms.Registry ROWS = createRows();

    private HirInstructionCodec() {
    }

    /// Projects identities in the current function to bare wire IDs, independently of display names.
    /// Each lookup returns a preassigned, non-null ID that conforms to the wire grammar,
    /// or throws if the identity has no mapping. Line assembly trusts that grammar.
    interface IdProjection {
        String valueId(ValueId id);

        String blockId(BlockId id);
    }

    /// Resolves exact wire IDs within the current function and reports missing or conflicting bindings.
    interface IdResolution {
        HirDef requireResult(String rawId, int column);

        ValueId requireValue(String rawId, int column, String role);

        BlockId requireBlock(String rawId, int column, String role);
    }

    /// Returns a complete line including its semicolon but no newline or XML escaping.
    static String writeLine(HirInstruction<Hir> instruction, IdProjection ids) {
        var opcode = instruction.opcode();
        var row = ROWS.byOpcode().get(opcode);
        if (row == null) {
            throw new IllegalArgumentException("No HIR instruction form for opcode '" + opcode.opcodeName() + "'");
        }
        return row.writeLine(instruction, ids);
    }

    /// Reads one nonblank physical line. The caller owns function-level ID binding and diagnostics.
    static HirInstruction<Hir> readLine(String line, int physicalLine, IdResolution ids) {
        var cursor = new HirLineCursor(line, physicalLine);
        var mnemonic = cursor.take();
        List<Token> results = List.of();
        if (mnemonic.kind() == Kind.DOLLAR_ID) {
            var prefix = new ArrayList<Token>();
            prefix.add(mnemonic);
            while (cursor.peek().kind() == Kind.COMMA) {
                cursor.take();
                var result = cursor.take();
                if (result.kind() != Kind.DOLLAR_ID) {
                    throw cursor.error(result.column(), "Expected a result ID after ','");
                }
                prefix.add(result);
            }
            var equals = cursor.take();
            if (equals.kind() != Kind.EQUALS) {
                throw cursor.error(equals.column(), "Expected '=' after the result ID");
            }
            results = prefix;
            mnemonic = cursor.take();
        }
        if (mnemonic.kind() != Kind.BARE) {
            throw cursor.error(mnemonic.column(), "Expected an HIR opcode");
        }
        var row = ROWS.byMnemonic().get(mnemonic.text());
        if (row == null) {
            throw cursor.error(mnemonic.column(), "Unknown or non-HIR opcode '" + mnemonic.text() + "'");
        }
        return row.readLine(results, mnemonic, cursor, ids);
    }

    private static HirInsnForms.Registry createRows() {
        var builder = new HirInsnForms.Builder();
        HirInsnCoreForms.register(builder);
        HirInsnMemberForms.register(builder);
        return builder.build();
    }
}
