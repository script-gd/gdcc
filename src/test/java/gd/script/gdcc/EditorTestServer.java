package gd.script.gdcc;

import java.io.IOException;
import java.util.Arrays;

/// The editor can crash before a descendant scan ever sees the spawned service.
/// Only the service launched by this fixture watches its editor, never an external server.
public final class EditorTestServer {
    private EditorTestServer() {
    }

    static void main(String[] args) {
        var editorPid = Long.parseLong(args[0]);
        var editor = ProcessHandle.current().parent();
        if (editor.isEmpty() || editor.get().pid() != editorPid) {
            return;
        }
        editor.get().onExit().thenRun(() -> System.exit(1));
        Main.main(Arrays.copyOfRange(args, 1, args.length));
    }

    public static final class CrashingEditor {
        static void main(String[] args) throws IOException {
            var child = new ProcessBuilder(args[0], "-cp", args[1], EditorTestServer.class.getName(),
                    Long.toString(ProcessHandle.current().pid()), "serve", "--host", "127.0.0.1", "--port", args[2])
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            System.out.println(child.pid());
            if (Boolean.parseBoolean(args[3])) {
                System.in.read();
            }
            System.exit(1);
        }
    }
}
