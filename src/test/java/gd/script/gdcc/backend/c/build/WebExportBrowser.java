package gd.script.gdcc.backend.c.build;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/// One browser process per load so neither cached libraries nor previous console messages
/// can satisfy a later check. The static server only exposes the current export directory.
final class WebExportBrowser implements WebSocket.Listener {
    private static final Gson GSON = new Gson();
    private static final Pattern DEBUG_PORT = Pattern.compile("DevTools listening on ws://127\\.0\\.0\\.1:(\\d+)/");
    private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
    private final StringBuilder fragments = new StringBuilder();
    private final List<String> console = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private final List<String> requests = new ArrayList<>();
    private final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    private int sequence;
    private WebSocket socket;

    /// @param lines    browser console messages, including Godot stdout/stderr
    /// @param errors   network errors, exceptions, and error-level messages
    /// @param requests paths requested by the page
    record Run(List<String> lines, List<String> errors, List<String> requests) {
        void checkSuccess(String library, String engine, String mode) {
            assertTrue(errors.isEmpty(), this::toString);
            assertTrue(requests.contains("/" + library), this::toString);
            assertTrue(lines.contains("GDCC_ENGINE " + engine), this::toString);
            assertTrue(lines.contains("GDCC_MODE " + mode), this::toString);
            assertTrue(lines.contains("GDCC_WEB_PASS"), this::toString);
        }
    }

    Run load(Path chrome, Path profile, Path page, String probe) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> serve(exchange, page.getParent()));
        server.start();
        try {
            var builder = new ProcessBuilder(chrome.toString(), "--headless", "--disable-dev-shm-usage",
                    "--enable-unsafe-swiftshader", "--no-first-run", "--remote-debugging-port=0",
                    "--user-data-dir=" + profile, "about:blank").redirectErrorStream(true);
            builder.environment().put("HOME", profile.toString());
            var process = builder.start();
            try (var http = HttpClient.newHttpClient()) {
                var port = new CompletableFuture<Integer>();
                Thread.startVirtualThread(() -> {
                    var diagnostics = new StringBuilder();
                    try (var reader = process.inputReader()) {
                        for (String line; (line = reader.readLine()) != null; ) {
                            var match = DEBUG_PORT.matcher(line);
                            if (match.find()) {
                                port.complete(Integer.parseInt(match.group(1)));
                            }
                            if (!port.isDone()) {
                                diagnostics.append(line).append('\n');
                            }
                        }
                        port.completeExceptionally(new IOException(diagnostics.toString()));
                    } catch (IOException e) {
                        port.completeExceptionally(e);
                    }
                });
                // DevTools can start listening before Chromium publishes its first tab.
                var url = URI.create("http://127.0.0.1:" + port.get(10, TimeUnit.SECONDS) + "/json/new?about:blank");
                var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5))
                        .PUT(HttpRequest.BodyPublishers.noBody()).build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), response::body);
                var target = JsonParser.parseString(response.body()).getAsJsonObject();
                assertEquals("page", target.get("type").getAsString(), response::body);
                var ws = URI.create(target.get("webSocketDebuggerUrl").getAsString());
                socket = http.newWebSocketBuilder().buildAsync(ws, this).get(5, TimeUnit.SECONDS);
                try {
                    for (var domain : List.of("Page", "Network", "Runtime", "Log")) {
                        command(domain + ".enable", Map.of());
                    }
                    if (!probe.isEmpty()) {
                        command("Page.addScriptToEvaluateOnNewDocument", Map.of("source", probe));
                    }
                    command("Page.navigate", Map.of("url", "http://127.0.0.1:" + server.getAddress().getPort()
                            + "/" + page.getFileName()));
                    while (!finished()) {
                        event();
                    }
                    if (console.contains("GDCC_WEB_PASS") && probe.isEmpty()) {
                        inspectExtension();
                    }
                    return new Run(console, errors, requests);
                } finally {
                    socket.sendText("{\"id\":999,\"method\":\"Browser.close\"}", true).get(5, TimeUnit.SECONDS);
                    socket.abort();
                }
            } finally {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static void serve(HttpExchange exchange, Path directory) throws IOException {
        try (exchange) {
            var path = directory.resolve(exchange.getRequestURI().getPath().substring(1)).normalize();
            if (!path.getParent().equals(directory) || !Files.isRegularFile(path)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            var headers = exchange.getResponseHeaders();
            headers.set("Cross-Origin-Opener-Policy", "same-origin");
            headers.set("Cross-Origin-Embedder-Policy", "require-corp");
            var name = path.getFileName().toString();
            headers.set("Content-Type", name.endsWith(".wasm") ? "application/wasm"
                    : name.endsWith(".js") ? "text/javascript"
                      : name.endsWith(".html") ? "text/html; charset=utf-8"
                        : name.endsWith(".png") ? "image/png" : "application/octet-stream");
            exchange.sendResponseHeaders(200, Files.size(path));
            Files.copy(path, exchange.getResponseBody());
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        fragments.append(data);
        if (last) {
            events.add(fragments.toString());
            fragments.setLength(0);
        }
        webSocket.request(1);
        return null;
    }

    private void inspectExtension() throws Exception {
        // Inspect only after the game has already requested the extension itself.
        var libraries = requests.stream().filter(path -> path != null && path.matches(".*_wasm32-[a-f0-9]{16}\\.wasm"))
                .distinct().toList();
        assertEquals(1, libraries.size(), requests::toString);
        var expression = """
                WebAssembly.compileStreaming(fetch(%s)).then(module => {
                    const controls = WebAssembly.Module.exports(module).filter(e => e.name.startsWith("asyncify_"));
                    console.log("GDCC_ASYNCIFY " + controls.length);
                })
                """.formatted(GSON.toJson(libraries.getFirst()));
        command("Runtime.evaluate", Map.of("expression", expression, "awaitPromise", true));
    }

    private void command(String method, Map<String, ?> params) throws Exception {
        var command = GSON.toJson(Map.of("id", ++sequence, "method", method, "params", params));
        socket.sendText(command, true).get(5, TimeUnit.SECONDS);
        int id;
        do {
            id = event();
        } while (id != sequence);
    }

    private boolean finished() {
        return console.contains("GDCC_WEB_PASS") || console.contains("GDCC_NO_LIBRARY")
                || errors.stream().anyMatch(e -> e.contains("404") || e.contains("GDCC_WEB_FAIL")
                || e.contains("Web coroutine") || e.contains("Uncaught"));
    }

    private int event() throws InterruptedException {
        var text = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        assertNotNull(text, () -> "Chromium timed out: " + new Run(console, errors, requests));
        var event = JsonParser.parseString(text).getAsJsonObject();
        if (event.has("id")) {
            assertFalse(event.has("error"), text);
            assertFalse(event.getAsJsonObject("result").has("exceptionDetails"), text);
            return event.get("id").getAsInt();
        }
        var params = event.getAsJsonObject("params");
        switch (event.get("method").getAsString()) {
            case "Runtime.consoleAPICalled" -> {
                var args = new ArrayList<String>();
                for (var argument : params.getAsJsonArray("args")) {
                    JsonObject value = argument.getAsJsonObject();
                    args.add(value.has("value") && value.get("value").isJsonPrimitive()
                            ? value.get("value").getAsString() : value.toString());
                }
                var line = String.join(" ", args);
                console.add(line);
                if (params.get("type").getAsString().equals("error") || line.contains("ERROR:")) {
                    errors.add(line);
                }
            }
            case "Log.entryAdded" -> {
                var entry = params.getAsJsonObject("entry");
                if (entry.get("level").getAsString().equals("error")) {
                    errors.add(entry.get("text").getAsString());
                }
            }
            case "Runtime.exceptionThrown", "Network.loadingFailed" -> errors.add(params.toString());
            case "Network.requestWillBeSent" ->
                    requests.add(URI.create(params.getAsJsonObject("request").get("url").getAsString()).getPath());
            case "Network.responseReceived" -> {
                var response = params.getAsJsonObject("response");
                var status = response.get("status").getAsInt();
                if (status >= 400) {
                    errors.add(status + " " + response.get("url").getAsString());
                }
            }
        }
        return 0;
    }
}
