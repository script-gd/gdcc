package gd.script.gdcc.backend.c.build;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;

/// Internal entry point. This process never initializes the GDCC compiler or pool.
final class JustClangWorkerMain {
    @SuppressWarnings("UnnecessaryModifier")
    public static void main(String[] args) throws IOException {
        var parent = ProcessHandle.current().parent().orElseThrow();
        if (parent.pid() != Long.parseLong(args[0])) {
            return;
        }
        // EOF alone cannot interrupt a native call if the host dies during compilation.
        parent.onExit().thenRun(() -> Runtime.getRuntime().halt(1));
        var out = new DataOutputStream(System.out);
        System.setOut(System.err);
        var in = new DataInputStream(System.in);
        var engine = JustClangEngine.open();
        out.writeInt(JustClangProtocol.READY);
        out.flush();
        for (long sequence = 1; ; sequence++) {
            JustClangProtocol.Request request;
            try {
                request = JustClangProtocol.read(in, sequence, JustClangProtocol.Request.class);
            } catch (EOFException closed) {
                return;
            }
            var result = request.execute(engine);
            JustClangProtocol.write(out, sequence, result);
            if (!result.canRunAgain()) {
                return;
            }
        }
    }
}
