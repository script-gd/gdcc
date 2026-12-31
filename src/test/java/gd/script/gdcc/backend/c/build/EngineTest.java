package gd.script.gdcc.backend.c.build;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/// Opts an isolated engine suite, including its dynamic tests, into the shared JUnit pool.
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(EngineTestExtension.class)
public @interface EngineTest {
}

final class EngineTestExtension implements BeforeAllCallback {
    @Override
    public void beforeAll(ExtensionContext context) {
        var limit = context.getConfigurationParameter("junit.jupiter.execution.parallel.config.fixed.parallelism")
                .map(Integer::parseInt).orElse(8);
        // Only this test JVM opts in. CLI and editor subprocesses must retain their own defaults.
        JustClangProcesses.configureProcesses(limit);
    }
}
