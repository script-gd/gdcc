package gd.script.gdcc.logger;

import gd.script.gdcc.util.StringUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Isolated("Captures the process-wide console streams")
class GdccSlf4jServiceProviderTest {

    @Test
    void shouldUseEmbeddedProviderAsDefault() {
        var logger = LoggerFactory.getLogger("gdcc.provider.test");
        assertInstanceOf(GdccLogger.class, logger);
    }

    @Test
    void shouldPrintWarnLineWithExpectedFormatAndColors() {
        GdccLogger.setPlainOutput(false);
        var outputBuffer = new ByteArrayOutputStream();
        var capture = new PrintStream(outputBuffer, true, StandardCharsets.UTF_8);
        var originalOut = System.out;

        try {
            System.setOut(capture);
            var logger = LoggerFactory.getLogger("gdcc.format.test");
            logger.warn("hello {}", "world");
        } finally {
            System.setOut(originalOut);
            capture.close();
        }

        var lines = outputBuffer.toString(StandardCharsets.UTF_8).lines()
                .filter(line -> !line.isBlank())
                .toList();
        var firstLine = lines.getFirst();
        var plainLine = StringUtil.stripAnsi(firstLine);

        assertTrue(Pattern.compile("^\\u001B\\[36m\\d{2}:\\d{2}:\\d{2}\\u001B\\[39m\\u001B\\[0m .*$").matcher(firstLine).matches());
        assertTrue(firstLine.contains("\u001B[33m[WARNING]\u001B[39m\u001B[0m"));
        assertTrue(firstLine.contains("\u001B[37m\u001B[2m[gdcc.format.test]\u001B[22m\u001B[39m\u001B[0m"));
        assertTrue(plainLine.matches("^\\d{2}:\\d{2}:\\d{2} \\[WARNING] \\[gdcc\\.format\\.test] hello world$"));
    }

    @Test
    void plainOutputModePrintsOnlyFormattedMessage() {
        var outputBuffer = new ByteArrayOutputStream();
        var capture = new PrintStream(outputBuffer, true, StandardCharsets.UTF_8);
        var originalOut = System.out;

        try {
            System.setOut(capture);
            GdccLogger.setPlainOutput(true);
            var logger = LoggerFactory.getLogger("gdcc.plain.test");
            logger.info("plain {}", "message");
        } finally {
            GdccLogger.setPlainOutput(false);
            System.setOut(originalOut);
            capture.close();
        }

        assertTrue(outputBuffer.toString(StandardCharsets.UTF_8).lines().toList().contains("plain message"));
    }

    @Test
    void plainOutputModeEscapesTextThatTheConsoleCharsetCannotRepresent() {
        var outputBuffer = new ByteArrayOutputStream();
        var capture = new PrintStream(outputBuffer, true, StandardCharsets.US_ASCII);
        var originalOut = System.out;

        try {
            System.setOut(capture);
            GdccLogger.setPlainOutput(true);
            var logger = LoggerFactory.getLogger("gdcc.ascii.plain.test");
            logger.info("plain {} {}", "中", "🙂");
        } finally {
            GdccLogger.setPlainOutput(false);
            System.setOut(originalOut);
            capture.close();
        }

        assertTrue(outputBuffer.toString(StandardCharsets.US_ASCII).lines().toList().contains("plain \\u4E2D \\U0001F642"));
    }
}
