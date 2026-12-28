package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// Per-coroutine allocation for the single-threaded wasm32 runtime.
///
/// @param stackKiB    C stack, including calls into the engine
/// @param asyncifyKiB storage for the suspended Wasm frames
public record WebCoroutineBudget(int stackKiB, int asyncifyKiB) {
    public static final String STACK_SETTING = "gdcc/build/web_coro_stack_kib";
    public static final String ASYNCIFY_SETTING = "gdcc/build/web_coro_asyncify_kib";
    public static final int MIN_STACK_KIB = 32;
    public static final int MIN_ASYNCIFY_KIB = 1;
    // Aligned mco_coro, context, storage, initial alignment slack and two guard bands.
    private static final long OVERHEAD_BYTES = 80 + 16 + 1024 + 16 + 2 * 16;
    public static final long MAX_TOTAL_KIB = (0xffff_ffffL - OVERHEAD_BYTES) / 1024;
    public static final WebCoroutineBudget DEFAULT = new WebCoroutineBudget(256, 16);

    public WebCoroutineBudget {
        if (stackKiB < MIN_STACK_KIB) {
            throw new IllegalArgumentException("webCoroStackKiB (" + STACK_SETTING + ") is " + stackKiB
                    + " KiB; minimum is " + MIN_STACK_KIB + " KiB");
        }
        if (asyncifyKiB < MIN_ASYNCIFY_KIB) {
            throw new IllegalArgumentException("webCoroAsyncifyKiB (" + ASYNCIFY_SETTING + ") is " + asyncifyKiB
                    + " KiB; minimum is " + MIN_ASYNCIFY_KIB + " KiB");
        }
        if ((long) stackKiB + asyncifyKiB > MAX_TOTAL_KIB) {
            throw new IllegalArgumentException("webCoroStackKiB (" + STACK_SETTING + ") " + stackKiB
                    + " KiB and webCoroAsyncifyKiB (" + ASYNCIFY_SETTING + ") " + asyncifyKiB
                    + " KiB exceed the wasm32 combined limit of " + MAX_TOTAL_KIB + " KiB");
        }
    }

    public static @NotNull WebCoroutineBudget resolve(@Nullable Integer stackKiB, @Nullable Integer asyncifyKiB) {
        return new WebCoroutineBudget(stackKiB == null ? DEFAULT.stackKiB : stackKiB,
                asyncifyKiB == null ? DEFAULT.asyncifyKiB : asyncifyKiB);
    }

    @NotNull List<String> compileFlags() {
        return List.of("-DGDCC_WEB_CORO_STACK_BYTES=" + stackKiB * 1024L + "u",
                "-DGDCC_WEB_CORO_ASYNCIFY_BYTES=" + asyncifyKiB * 1024L + "u");
    }
}
