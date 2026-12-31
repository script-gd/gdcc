package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertTrue;

public final class GodotProjectFixture {
    private GodotProjectFixture() {
    }

    static GodotGdextensionTestRunner.GodotRunResult runSingleNode(
            Path parent, GodotVersion target, CBuildResult build, String nodeName, String nodeType, String script
    ) throws IOException, InterruptedException {
        return run(parent, new GodotGdextensionTestRunner.ProjectSetup(
                build.artifacts(),
                List.of(new GodotGdextensionTestRunner.SceneNodeSpec(nodeName, nodeType, ".", Map.of())),
                new GodotGdextensionTestRunner.TestScriptSpec(script)
        ), target);
    }

    public static CCompilerKind nativeCompiler() {
        return nativeCompiler(TargetPlatform.getNativePlatform());
    }

    static CCompilerKind nativeCompiler(TargetPlatform host) {
        // Windows ARM64 is a cross target but not a supported host for native engine tests.
        return host == TargetPlatform.WINDOWS_AARCH64 ? CCompilerKind.ZIG_CC : CCompilerKind.defaultFor(host);
    }

    public static boolean nativeCompilerAvailable() {
        if (nativeCompiler() == CCompilerKind.ZIG_CC) {
            return ZigUtil.findZig() != null;
        }
        assertTrue(JustClangCompiler.isAvailable(), "Bundled JustClang unavailable");
        return true;
    }

    public static void requireNativeCompiler() {
        Assumptions.assumeTrue(nativeCompilerAvailable(), "Zig required on this host");
    }

    public static void requireJustClang() {
        Assumptions.assumeTrue(nativeCompiler() == CCompilerKind.JUSTCLANG, "Unsupported native JustClang host");
        assertTrue(JustClangCompiler.isAvailable(), "Bundled JustClang unavailable");
    }

    // Godot needs a port number before it starts. Keep these out of the usual ephemeral
    // range used by the in-process RPC servers and never recycle one during a test JVM.
    private static int nextPort = ThreadLocalRandom.current().nextInt(12000, 20000);

    public static synchronized int editorPort() throws IOException {
        while (nextPort < 30000) {
            var candidate = nextPort++;
            try (var socket = new ServerSocket()) {
                socket.bind(new InetSocketAddress("127.0.0.1", candidate));
                return candidate;
            } catch (BindException ignored) {
                // Another test JVM or local service already owns this port.
            }
        }
        throw new IOException("No free loopback editor port");
    }

    /// Remember the launcher's children while they are still attached. A crashing editor
    /// can orphan an owned compiler server before the test observes its exit status.
    public static boolean waitForEditor(Process editor, Duration timeout) throws InterruptedException {
        var children = new HashSet<ProcessHandle>();
        var deadline = System.nanoTime() + timeout.toNanos();
        try {
            do {
                editor.descendants().forEach(children::add);
                var remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return !editor.isAlive();
                }
                if (editor.waitFor(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS)) {
                    return true;
                }
            } while (true);
        } finally {
            if (editor.isAlive()) {
                editor.descendants().forEach(children::add);
                editor.destroyForcibly();
            }
            for (var child : children) {
                if (child.isAlive()) {
                    child.destroyForcibly();
                }
            }
            if (!editor.waitFor(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Editor did not terminate: " + editor.pid());
            }
            for (var child : children) {
                if (child.isAlive()) {
                    try {
                        child.onExit().get(5, TimeUnit.SECONDS);
                    } catch (ExecutionException | TimeoutException e) {
                        throw new AssertionError("Editor child did not terminate: " + child.pid(), e);
                    }
                }
            }
        }
    }

    public static void isolateUser(ProcessBuilder builder, Path home) throws IOException {
        var directory = Files.createDirectories(home.toAbsolutePath()).toString();
        for (var key : List.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
                "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME")) {
            builder.environment().put(key, directory);
        }
        builder.environment().remove("GODOT_EDITOR_CONFIG_DIR");
        builder.environment().remove("GODOT_EDITOR_DATA_DIR");
        builder.environment().remove("GODOT_EDITOR_CACHE_DIR");
    }

    public static GodotGdextensionTestRunner.GodotRunResult run(
            Path parent, GodotGdextensionTestRunner.ProjectSetup setup, GodotVersion target
    ) throws IOException, InterruptedException {
        try (var runner = new GodotGdextensionTestRunner(create(parent))) {
            runner.prepareProject(setup, target);
            return runner.runWithCompleteOutput(GodotGdextensionTestRunner.defaultRunOptions(true));
        }
    }

    public static Path create(Path parent) throws IOException {
        var project = Files.createTempDirectory(parent, "godot-project-");
        // The checked-out project can contain generated extensions or scenes from another process.
        var fixture = Path.of("test_project");
        for (var name : List.of("project.godot", "root.gd", "root.gd.uid", "icon.svg", "icon.svg.import")) {
            var source = fixture.resolve(name);
            if (name.equals("project.godot") || name.equals("root.gd") || Files.isRegularFile(source)) {
                Files.copy(source, project.resolve(name));
            }
        }
        return project;
    }
}
