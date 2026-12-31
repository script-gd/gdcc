package gd.script.gdcc.backend.c.build.packedref;

import gd.script.gdcc.backend.c.build.EngineTest;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Dual-run golden comparison for the Packed*Array reference-semantics behavior contract
/// (semantics matrix + documented ABI exceptions).
///
/// The same `packed_ref_probes.gd` source runs once under the Godot interpreter and once
/// compiled by gdcc. Only the interpreter applies engine-specific overrides. The
/// golden file owns the payloads for both runs, while
/// {@link PackedRefSemanticsGoldenInventoryTest} anchors the case inventory
/// (names + order, Godot-independent) so coverage cannot silently shrink.
///
/// Gating: skipped via JUnit assumptions when `GODOT_BIN` is missing; the gdcc side is
/// additionally skipped when Zig is required but unavailable (the interpreter baseline still runs).
@EngineTest
public class PackedArrayReferenceSemanticsDualRunTest {

    @TempDir(cleanup = CleanupMode.ON_SUCCESS)
    private static Path workspace;

    private static PackedRefSemanticsDualRunHarness.DualRunResult dualRun;
    private static ProbeOutput golden;
    private static ProbeOutput interpreterGolden;

    @BeforeAll
    static void runBothSides() throws IOException, InterruptedException {
        var godotBinary = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        Assumptions.assumeTrue(
                godotBinary != null,
                "GODOT_BIN not found; skipping Packed*Array reference-semantics dual-run test"
        );
        golden = PackedRefSemanticsDualRunHarness.loadGolden();
        interpreterGolden = GodotGdextensionTestRunner.engineVersion().atLeast(4, 8)
                ? PackedRefSemanticsDualRunHarness.loadInterpreter48Golden() : golden;
        dualRun = new PackedRefSemanticsDualRunHarness(workspace).runBothSides(godotBinary);
    }

    /// The interpreter side must reproduce the full golden exactly — all cases, payloads and
    /// emission order. This re-validates the baseline on every run (engine version drift on
    /// the machine surfaces here rather than corrupting comparisons against the gdcc side).
    @Test
    void interpreterRunMatchesGolden() {
        var comparison = ProbeGoldenComparison.compare(dualRun.interpreterOutput(), interpreterGolden);
        assertTrue(
                comparison.matches(),
                () -> "Interpreter run diverges from golden.\n" + comparison.describe()
                        + "\nTranscript: " + workspace.resolve("transcripts").resolve("interpreter_stdout.txt")
        );
    }

    /// Compiled code keeps the shared baseline even when the interpreter changes its writeback behavior.
    @Test
    void gdccRunMatchesGolden() {
        Assumptions.assumeTrue(
                dualRun.gdccOutput() != null,
                "Zig required but unavailable; gdcc side was not built (interpreter baseline still validated)"
        );
        var comparison = ProbeGoldenComparison.compare(dualRun.gdccOutput(), golden);
        assertTrue(
                comparison.matches(),
                () -> "gdcc-compiled run diverges from golden.\n" + comparison.describe()
                        + "\nTranscript: " + workspace.resolve("transcripts").resolve("gdcc_stdout.txt")
        );
    }

    /// Per-case granularity in golden order: every case re-checks its interpreter payload
    /// against the golden and asserts gdcc-side payload equality.
    @TestFactory
    List<DynamicTest> perCaseGoldenAlignment() {
        return golden.caseNames().stream()
                .map(caseName -> DynamicTest.dynamicTest(
                        caseName,
                        () -> assertCaseAlignment(caseName)
                ))
                .toList();
    }

    private static void assertCaseAlignment(String caseName) {
        var expectedPayload = golden.requirePayload(caseName);
        assertEquals(
                interpreterGolden.requirePayload(caseName),
                dualRun.interpreterOutput().requirePayload(caseName),
                "Interpreter payload diverges from golden for case " + caseName
        );
        Assumptions.assumeTrue(
                dualRun.gdccOutput() != null,
                "Zig required but unavailable; gdcc side was not built (interpreter baseline still validated)"
        );
        var gdccOutput = dualRun.gdccOutput();
        assertTrue(
                gdccOutput.hasCase(caseName),
                () -> "gdcc-compiled run is missing case " + caseName + ".\ngdcc PROBE lines:\n"
                        + String.join("\n", gdccOutput.probeLines())
        );
        assertEquals(
                expectedPayload,
                gdccOutput.requirePayload(caseName),
                "gdcc-compiled payload diverges from golden for case " + caseName
        );
    }
}
