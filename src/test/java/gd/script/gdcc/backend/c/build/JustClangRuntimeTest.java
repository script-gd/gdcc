package gd.script.gdcc.backend.c.build;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JustClangRuntimeTest {
    @Test
    void rebindUpgradesCompatibleThunksAndRejectsMismatches(@TempDir Path dir) throws Exception {
        var execution = RuntimeProbeToolchain.clang().compileLinkAndRun(dir, "rebind",
                HrxSmokeProbeSources.FAKE_ENGINE + HrxSmokeProbeSources.REBIND_MISMATCH_PROBE,
                List.of(RuntimeProbeToolchain.GODOT_INCLUDE_DIR.resolve("godot_binding.c"),
                        RuntimeProbeToolchain.GDCC_INCLUDE_DIR.resolve("gdcc_hrx.c")),
                List.of("GDCC_HRX_TEST_HOOKS"));
        assertEquals(0, execution.exitCode(), execution::diagnostic);
        assertTrue(execution.output().contains("OK rebind"), execution::diagnostic);
    }
}
