package gd.script.gdcc.hir.verify;

import gd.script.gdcc.exception.InvalidHirFunctionException;
import gd.script.gdcc.hir.verify.HirFunctionVerifier.EdgeOccurrence;
import gd.script.gdcc.hir.verify.HirFunctionVerifier.EdgePosition;
import gd.script.gdcc.insn.HirEdge;
import gd.script.gdcc.insn.HirFunctionDomain.BlockId;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Lets model-package tests exercise verifier internals without exporting verifier result types.
public final class HirVerifierAssertions {
    private HirVerifierAssertions() {
    }

    public static void validateStructure(HirVerificationView view) {
        HirFunctionVerifier.validateStructure(view);
    }

    public static void assertEntryBranchOrder(
            HirVerificationView view, BlockId entry, BlockId target, HirEdge yes, HirEdge no
    ) {
        var structure = assertDoesNotThrow(() -> HirFunctionVerifier.validateStructure(view));
        var expectedBranches = List.of(
                new EdgeOccurrence(entry, EdgePosition.TRUE, yes),
                new EdgeOccurrence(entry, EdgePosition.FALSE, no));
        var outgoing = structure.edges().stream().filter(edge -> edge.senderId() == entry).toList();
        var incoming = structure.predecessors().get(target);
        assertEquals(expectedBranches, outgoing);
        assertEquals(expectedBranches, incoming);
        assertEquals(List.of(), structure.predecessors().get(entry));
    }

    public static void assertRejectsMissingValueType() {
        var missingRoot = assertThrows(InvalidHirFunctionException.class,
                () -> HirTypeVerifier.checkValueType(null, "direct value type"));
        assertTrue(missingRoot.getMessage().contains("direct value type"));
    }
}
