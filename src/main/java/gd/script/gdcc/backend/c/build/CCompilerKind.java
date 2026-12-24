package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.NotNull;

/// The C toolchain backends a project build can dispatch to.
///
/// `JUSTCLANG` uses the bundled Clang and LLD in-process; `ZIG_CC` runs external `zig cc`.
/// Both can cross-compile. `TINY_CC` uses in-process libtcc for host-native builds only.
public enum CCompilerKind {
    JUSTCLANG,
    ZIG_CC,
    TINY_CC;

    /// Keep Debug and Release on the same toolchain. Selection depends on the requested target,
    /// not host availability: a missing installation must surface as an error, not a silent switch.
    public static @NotNull CCompilerKind defaultFor(@NotNull TargetPlatform targetPlatform) {
        return JustClangCompiler.supports(targetPlatform) ? JUSTCLANG : ZIG_CC;
    }
}
