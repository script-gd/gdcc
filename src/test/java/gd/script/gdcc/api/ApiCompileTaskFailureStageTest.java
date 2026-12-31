package gd.script.gdcc.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiCompileTaskFailureStageTest {
    @Test
    void compileTaskPreservesCollectingSourcesStageForBrokenVirtualLinks(@TempDir Path tempDir) {
        var compiler = ApiCompileTestSupport.RecordingCompiler.succeeding();
        var api = ApiCompileTestSupport.newApi(compiler);

        api.createModule("demo", "Broken Link Stage Demo");
        api.setCompileOptions("demo", ApiCompileTestSupport.compileOptions(tempDir.resolve("broken-link-stage-project")));
        api.createLink("demo", "/src", VfsEntrySnapshot.LinkKind.VIRTUAL, "/missing");

        var failedTask = ApiCompileTestSupport.awaitTask(api, api.compile("demo"));
        var result = Objects.requireNonNull(failedTask.result());

        assertEquals(CompileTaskSnapshot.State.FAILED, failedTask.state());
        assertEquals(CompileTaskSnapshot.Stage.COLLECTING_SOURCES, failedTask.stage());
        assertEquals(CompileResult.Outcome.SOURCE_COLLECTION_FAILED, result.outcome());
        assertEquals(
                "Virtual link '/src' in module 'demo' points to missing path '/missing'",
                result.failureMessage()
        );
        assertTrue(result.diagnostics().isEmpty());
        assertTrue(result.outputLinks().isEmpty());
        assertEquals(0, failedTask.totalUnits());
        assertNull(failedTask.currentSourcePath());
        assertEquals(0, compiler.invocationCount());
    }
}
