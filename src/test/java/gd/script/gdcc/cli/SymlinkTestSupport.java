package gd.script.gdcc.cli;

import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

final class SymlinkTestSupport {
    private SymlinkTestSupport() {
    }

    static void requireSymlinkSupport(Path tempDir) throws IOException {
        var probe = tempDir.resolve("symlink-probe");
        try {
            Files.createSymbolicLink(probe, tempDir);
        } catch (UnsupportedOperationException | AccessDeniedException e) {
            Assumptions.abort("Cannot create symbolic links: " + e);
        } catch (FileSystemException e) {
            // Windows reports missing SeCreateSymbolicLinkPrivilege as a localized filesystem error.
            if (!System.getProperty("os.name").startsWith("Windows")) {
                throw e;
            }
            Assumptions.abort("Cannot create symbolic links on this Windows host: " + e);
        }
        Files.delete(probe);
    }
}
