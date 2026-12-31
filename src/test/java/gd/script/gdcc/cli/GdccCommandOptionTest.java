package gd.script.gdcc.cli;

import gd.script.gdcc.util.GdccVersion;
import gd.script.gdcc.util.StringUtil;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GdccCommandOptionTest {
    @Test
    void commandExposesSourceFilesAndExpectedOptionAliases() {
        var spec = new Terminal().command().commandLine().getCommandSpec();
        assertEquals(1, spec.positionalParameters().size());
        assertEquals("files", spec.positionalParameters().getFirst().paramLabel());
        var optionFields = spec.options().stream()
                .filter(option -> !option.usageHelp() && !option.versionHelp())
                .flatMap(option -> Arrays.stream(option.names()))
                .toList();

        assertEquals(
                Set.of("-o", "--output", "--prefix", "--class-map", "--gde", "--opt", "--optimize", "--target",
                        "--web-coro-stack-kib", "--web-coro-asyncify-kib", "--backend", "--justclang-processes",
                        "--project", "-v", "--verbose"),
                Set.copyOf(optionFields)
        );
    }

    @Test
    void helpTextListsCliContractSurface() {
        var terminal = new Terminal();
        var exitCode = terminal.command().commandLine().execute("--help");

        assertEquals(0, exitCode);
        terminal.assertNoErr();

        var help = StringUtil.stripAnsi(terminal.outText());
        assertTrue(help.contains("files"), help);
        assertTrue(help.contains("-o, --output"), help);
        assertTrue(help.contains("Defaults to input filenames"), help);
        assertTrue(help.contains("--prefix"), help);
        assertTrue(help.contains("--class-map"), help);
        assertTrue(help.contains("--gde"), help);
        assertTrue(help.contains("--opt, --optimize"), help);
        assertTrue(help.contains("--target"), help);
        assertTrue(help.contains("--web-coro-stack-kib"), help);
        assertTrue(help.contains("--web-coro-asyncify-kib"), help);
        assertTrue(help.contains("--backend"), help);
        assertTrue(help.contains("--justclang-processes"), help);
        assertTrue(help.replaceAll("\\s+", " ").contains("Web requires justclang"), help);
        assertTrue(help.contains("--project"), help);
        assertTrue(help.contains("-v, --verbose"), help);
        assertTrue(help.contains("-V, --version"), help);
    }

    @Test
    void versionTextUsesBuildMetadataAndSkipsCompileTask() {
        var terminal = new Terminal();
        var exitCode = terminal.command().commandLine().execute("--version");

        assertEquals(0, exitCode);
        assertEquals(GdccVersion.displayText() + System.lineSeparator(), terminal.outText());
        terminal.assertNoErr();
        terminal.assertCommandBodyDidNotRun();
    }

    @Test
    void missingOutputOptionIsParsedAsDefaultOutputRequest() {
        var command = new Terminal().command();

        command.commandLine().parseArgs("src/player.gd", "src/enemy.gd");

        assertNull(command.output);
        assertEquals(List.of(Path.of("src/player.gd"), Path.of("src/enemy.gd")), command.files);
    }

    @Test
    void missingInputFilesFailBeforeCommandBodyRuns() {
        var terminal = new Terminal();
        var exitCode = terminal.command().commandLine().execute("-o", "build/demo");

        assertEquals(GdccCommand.EXIT_USAGE, exitCode);
        assertTrue(terminal.errText().contains("Missing required parameter"), terminal.errText());
        assertTrue(terminal.errText().contains("files"), terminal.errText());
        terminal.assertCommandBodyDidNotRun();
    }

    @Test
    void repeatableOptionsAndVerbosityCountAreParsed() {
        var command = new Terminal().command();

        command.commandLine().parseArgs(
                "-vv",
                "--class-map", "Player=RuntimePlayer",
                "--class-map", "Enemy=RuntimeEnemy",
                "--prefix", "Game_",
                "--gde", "4.5.1",
                "--opt", "release",
                "--target", "WEB_WASM32",
                "--project", "game/project.godot",
                "-o", "build/demo",
                "src/player.gd",
                "src/enemy.gd"
        );

        assertEquals(2, command.verbosityLevel());
        assertEquals(List.of("Player=RuntimePlayer", "Enemy=RuntimeEnemy"), command.classMaps);
        assertEquals("Game_", command.prefix);
        assertEquals("4.5.1", command.gde);
        assertEquals("release", command.opt);
        assertEquals("WEB_WASM32", command.target);
        assertEquals(Path.of("game/project.godot"), command.project);
        assertEquals(Path.of("build/demo"), command.output);
        assertEquals(List.of(Path.of("src/player.gd"), Path.of("src/enemy.gd")), command.files);
    }

    @Test
    void backendOptionIsAbsentByDefaultAndParsedWhenGiven() {
        var command = new Terminal().command();

        command.commandLine().parseArgs("src/player.gd");

        assertNull(command.backend);
        assertNull(command.justClangProcesses);

        command.commandLine().parseArgs("--backend", "tcc", "--justclang-processes", "4", "src/player.gd");

        assertEquals("tcc", command.backend);
        assertEquals(4, command.justClangProcesses);
    }

    @Test
    void invalidJustClangLimitsAreUsageErrorsBeforeCompilation() {
        for (var value : List.of("0", "-1", "1.5", "2147483648", "bad")) {
            var terminal = new Terminal();
            assertEquals(2, terminal.command().commandLine().execute("--justclang-processes", value, "src/player.gd"));
            assertTrue(terminal.errText().contains("--justclang-processes"), terminal::errText);
            terminal.assertCommandBodyDidNotRun();
        }
    }

    private static final class Terminal {
        private final StringWriter out = new StringWriter();
        private final StringWriter err = new StringWriter();

        GdccCommand command() {
            return new GdccCommand(
                    CliCompileTestSupport.newApi(CliCompileTestSupport.TestCompiler.succeeding()),
                    new PrintWriter(out, true),
                    new PrintWriter(err, true)
            );
        }

        String outText() {
            return out.toString();
        }

        String errText() {
            return err.toString();
        }

        void assertNoErr() {
            assertEquals("", errText());
        }

        void assertCommandBodyDidNotRun() {
            assertFalse(errText().contains("Compile failed:"), errText());
            assertFalse(outText().contains("Compiled module"), outText());
        }
    }
}
