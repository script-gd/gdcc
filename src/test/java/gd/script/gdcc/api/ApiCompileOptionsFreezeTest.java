package gd.script.gdcc.api;

import gd.script.gdcc.backend.c.build.CBuildResult;
import gd.script.gdcc.backend.c.build.CCompilerKind;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.CProjectBuilder;
import gd.script.gdcc.backend.c.build.CProjectInfo;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.backend.c.gen.CCodegen;
import gd.script.gdcc.enums.GodotVersion;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Pins the options-freeze contract: a compile task consumes the `CompileOptions` snapshot frozen
/// at the start of its run, so a later `setCompileOptions` — even one issued while the task is
/// still holding the module gate — never alters the in-flight round. The frozen snapshot stays
/// observable through the finished task's result while the module's current options move on.
class ApiCompileOptionsFreezeTest {
    @ParameterizedTest
    @EnumSource(value = TargetPlatform.class, names = {"WEB_WASM32", "LINUX_X86_64"})
    void frozenBudgetReachesProjectAndModuleCopy(TargetPlatform target, @TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.blockingSuccess();
        var builder = new CProjectBuilder(compiler) {
            CProjectInfo built;

            @Override
            public CBuildResult buildProject(@NotNull CProjectInfo project, @NotNull CCodegen codegen) throws IOException {
                built = project;
                return super.buildProject(project, codegen);
            }
        };
        builder.setIgnoreSharedInclude(true);
        try (var api = ApiCompileTestSupport.newApi(builder)) {
            api.createModule("demo", "Freeze Demo");
            api.putFile("demo", "/src/demo.gd", "extends RefCounted\n");
            var web = target == TargetPlatform.WEB_WASM32;
            var initial = new CompileOptions(GodotVersion.V451, tempDir, COptimizationLevel.DEBUG, target, false,
                    "/out", null, null, web ? 320 : 31, 24);
            var updated = new CompileOptions(GodotVersion.V451, tempDir, COptimizationLevel.DEBUG, target, false,
                    "/out", null, null, 128, 8);
            api.setCompileOptions("demo", initial);
            api.copyModule("demo", "copy");
            var taskId = api.compile("demo");
            try {
                assertTrue(compiler.awaitEntered());
                var setter = Thread.ofVirtual().start(() -> api.setCompileOptions("demo", updated));
                compiler.release();
                ApiCompileTestSupport.awaitTask(api, taskId);
                setter.join(TimeUnit.SECONDS.toMillis(30));
            } finally {
                compiler.release();
            }
            var result = Objects.requireNonNull(api.getLastCompileResult("demo"));
            assertTrue(result.success());
            assertEquals(initial, result.compileOptions());
            assertEquals(initial, api.getCompileOptions("copy"));
            assertEquals(updated, api.getCompileOptions("demo"));
            assertEquals(web ? new WebCoroutineBudget(320, 24) : null, builder.built.getWebCoroutineBudget());
        }
    }

    @Test
    void optionChangeAfterFreezeDoesNotAffectTheInFlightCompile(@TempDir Path tempDir) throws Exception {
        var compiler = ApiCompileTestSupport.RecordingCompiler.blockingSuccess();
        var api = ApiCompileTestSupport.newApi(compiler);

        api.createModule("demo", "Freeze Demo");
        api.putFile("demo", "/src/demo.gd", "extends RefCounted\n");
        api.setCompileOptions("demo", new CompileOptions(
                GodotVersion.V451,
                tempDir.resolve("freeze-project"),
                COptimizationLevel.DEBUG,
                TargetPlatform.getNativePlatform(),
                false,
                CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT,
                CCompilerKind.TINY_CC
        ));

        var taskId = api.compile("demo");
        // The request is frozen when the runner starts, long before the native compiler runs, so
        // reaching the (latched) compiler proves the freeze already happened.
        assertTrue(compiler.awaitEntered(), "the compile must reach the native build stage");
        try {
            // The module gate is held for the whole in-flight compile: this mutation is issued
            // during the build but can only be applied after the frozen request was consumed.
            var setter = Thread.ofVirtual().start(() -> api.setCompileOptions("demo", new CompileOptions(
                    GodotVersion.V451,
                    tempDir.resolve("freeze-project"),
                    COptimizationLevel.DEBUG,
                    TargetPlatform.getNativePlatform(),
                    false,
                    CompileOptions.DEFAULT_OUTPUT_MOUNT_ROOT,
                    CCompilerKind.ZIG_CC
            )));
            compiler.release();
            ApiCompileTestSupport.awaitTask(api, taskId);
            setter.join(TimeUnit.SECONDS.toMillis(30));
        } finally {
            compiler.release();
        }

        var frozen = Objects.requireNonNull(api.getLastCompileResult("demo")).compileOptions();
        assertEquals(
                CCompilerKind.TINY_CC,
                frozen.cCompilerKind(),
                "the in-flight round kept the options frozen before the mutation"
        );
        assertEquals(
                CCompilerKind.ZIG_CC,
                api.getCompileOptions("demo").cCompilerKind(),
                "the module's current options reflect the later set"
        );
    }
}
