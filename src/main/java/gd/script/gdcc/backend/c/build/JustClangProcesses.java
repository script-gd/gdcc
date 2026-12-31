package gd.script.gdcc.backend.c.build;

import org.jetbrains.annotations.Nullable;

/// Maximum concurrent JustClang engines in this JVM, including an in-process call
/// still finishing after a change from one to several processes.
public final class JustClangProcesses {
    private static final String PROPERTY = "gdcc.justclang.processes";
    private static final String ENVIRONMENT = "GDCC_JUSTCLANG_PROCESSES";

    private JustClangProcesses() {
    }

    /// Returns the effective limit. A null request reads the default on first use and
    /// queries the current value thereafter. Only a restart can reduce the limit.
    public static int configureProcesses(@Nullable Integer requested) {
        return JustClangSession.PROCESS.configure(requested);
    }

    public static int requireValid(int requested) {
        if (requested < 1) {
            throw new IllegalArgumentException("JustClang process count must be a positive integer");
        }
        return requested;
    }

    static int defaultLimit() {
        var property = System.getProperty(PROPERTY);
        var value = property != null ? property : System.getenv(ENVIRONMENT);
        if (value == null) {
            return 1;
        }
        try {
            return requireValid(Integer.parseInt(value));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException((property != null ? PROPERTY : ENVIRONMENT)
                    + " must be a positive integer (1..2147483647)", e);
        }
    }
}
