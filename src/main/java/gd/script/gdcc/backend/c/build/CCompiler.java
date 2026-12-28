package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public interface CCompiler {
    CCompileResult compile(
            @NotNull Path projectDir,
            @NotNull List<Path> includeDirs,
            @NotNull List<Path> cFiles,
            @NotNull String outputBaseName,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform
    ) throws IOException;

    /// Symbol-stripping shape: backends that cannot strip (or never emit debug info) inherit this
    /// default, which ignores the flag.
    default CCompileResult compile(
            @NotNull Path projectDir,
            @NotNull List<Path> includeDirs,
            @NotNull List<Path> cFiles,
            @NotNull String outputBaseName,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform,
            boolean stripNativeSymbols
    ) throws IOException {
        return compile(projectDir, includeDirs, cFiles, outputBaseName, optimizationLevel, targetPlatform);
    }

    default CCompileResult compile(
            @NotNull Path projectDir,
            @NotNull List<Path> includeDirs,
            @NotNull List<Path> cFiles,
            @NotNull String outputBaseName,
            @NotNull COptimizationLevel optimizationLevel,
            @NotNull TargetPlatform targetPlatform,
            boolean stripNativeSymbols,
            boolean hasCoroutines,
            @Nullable WebCoroutineBudget webCoroutineBudget
    ) throws IOException {
        return compile(projectDir, includeDirs, cFiles, outputBaseName, optimizationLevel, targetPlatform, stripNativeSymbols);
    }
}
