package gd.script.gdcc.rpc;

import com.google.gson.JsonObject;
import gd.script.gdcc.api.API;
import gd.script.gdcc.api.CompileOptions;
import gd.script.gdcc.exception.ApiModuleBusyException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/// Real module/copy RPCs, with switchable poll replies and an independent control port for restarting the server.
final class EditorTaskIdentityFixture implements AutoCloseable {
    private final API first = new API();
    private final API second = new API();
    private final AtomicInteger cancels = new AtomicInteger();
    private final AtomicInteger polls = new AtomicInteger();
    private final AtomicInteger deletions = new AtomicInteger();
    private final AtomicInteger replacements = new AtomicInteger();
    private final AtomicInteger starts = new AtomicInteger();
    private volatile JsonRpcServer server;
    private volatile String scenario = "success";
    private volatile String module;

    EditorTaskIdentityFixture() throws IOException {
        server = start(first, 0);
    }

    int port() {
        return server.port();
    }

    int cancelCount() {
        return cancels.get();
    }

    JsonRpcServer control() throws IOException {
        var controls = new LinkedHashMap<String, JsonRpcMethodRegistry.RpcHandler>();
        controls.put("test.stats", (_, _, _) -> Map.of(
                "deletes", deletions.get(), "replacements", replacements.get(), "starts", starts.get()));
        controls.put("test.scenario", (_, _, params) -> {
            scenario = params.get("name").getAsString();
            polls.set(0);
            deletions.set(0);
            starts.set(0);
            if (!scenario.equals("restart")) {
                return cancels.get();
            }
            int port = server.port();
            server.close();
            try {
                server = start(second, port);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            second.createModule("other-project", "Other");
            second.putFile("other-project", "/other.gd3", "extends Node\n");
            return second.compile("other-project");
        });
        var registry = new JsonRpcMethodRegistry(controls);
        return JsonRpcServer.start(new JsonRpcDispatcher(first, new RpcJsonCodec(), registry),
                "127.0.0.1", 0, JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES);
    }

    private JsonRpcServer start(API service, int port) throws IOException {
        var normal = JsonRpcMethodRegistry.create(RpcServerShutdown.systemExit());
        var methods = new LinkedHashMap<String, JsonRpcMethodRegistry.RpcHandler>();
        for (var key : List.of("server.ping", "server.info", "server.availableCCompilerKinds", "module.create",
                "module.get", "module.copy", "vfs.putFile", "vfs.deletePath", "options.get", "options.set", "analyze.run")) {
            methods.put(key, Objects.requireNonNull(normal.find(key)));
        }
        methods.put("module.delete", (api, codec, params) -> {
            if (params.get("moduleId").getAsString().equals(module)) {
                int attempt = deletions.incrementAndGet();
                if (scenario.equals("return") || scenario.equals("stalled") || (scenario.equals("draining") && attempt <= 3)) {
                    throw new ApiModuleBusyException("copy not released yet");
                }
                if (scenario.equals("denied")) {
                    throw new IllegalArgumentException("delete refused");
                }
            }
            if ("stale".equals(scenario)) {
                throw new ApiModuleBusyException("previous compile still running");
            }
            return Objects.requireNonNull(normal.find("module.delete")).invoke(api, codec, params);
        });
        methods.put("compile.start", (api, _, params) -> {
            starts.incrementAndGet();
            module = params.get("moduleId").getAsString();
            return new JsonRpcMethodRegistry.CompileStartResult("real".equals(scenario) ? api.compile(module) : 70);
        });
        methods.put("compile.cancel", (api, _, params) -> {
            if (scenario.equals("return") && params.get("taskId").getAsLong() == 70) {
                replacements.incrementAndGet();
                scenario = "success";
                return cancelSnapshot("CANCELED");
            }
            if ("queued".equals(scenario)) {
                scenario = "canceled";
                return cancelSnapshot("CANCELED");
            }
            cancels.incrementAndGet();
            return api.cancelCompileTask(params.get("taskId").getAsLong());
        });
        methods.put("compile.getTask", (api, codec, params) -> {
            switch (scenario) {
                case "return", "timeout" -> {
                    return cancelSnapshot("RUNNING");
                }
                case "queued", "canceled" -> {
                    return cancelSnapshot(scenario.equals("queued") ? "QUEUED" : "CANCELED");
                }
                case "unavailable" -> throw new IllegalArgumentException("poll unavailable");
            }
            var id = params.get("taskId").getAsLong();
            if (id != 70) {
                return api.getCompileTask(id);
            }
            var reply = new JsonObject();
            reply.addProperty("taskId", scenario.equals("taskId") ? 71 : id);
            reply.addProperty("moduleId", List.of("moduleId", "stale").contains(scenario) ? "other-project" : module);
            boolean changedTime = scenario.equals("createdAt") && polls.incrementAndGet() > 1;
            reply.addProperty("createdAt", changedTime ? "2026-01-01T00:00:00.000002Z" : "2026-01-01T00:00:00.000001Z");
            var running = scenario.equals("stale") || (scenario.equals("createdAt") && !changedTime);
            reply.addProperty("state", running ? "RUNNING" : "SUCCEEDED");
            reply.addProperty("stage", "BUILDING_NATIVE");
            reply.addProperty("completedUnits", 0);
            reply.addProperty("totalUnits", 1);
            reply.addProperty("completedAt", "");
            if (!reply.get("state").getAsString().equals("RUNNING")) {
                var options = codec.toJsonTree(api.getCompileOptions(module)).getAsJsonObject();
                if (scenario.equals("projectPath")) {
                    options.addProperty("projectPath", "/other-project");
                }
                if (scenario.equals("targetPlatform")) {
                    options.addProperty("targetPlatform", "ANDROID_AARCH64");
                }
                reply.add("result", codec.toJsonTree(Map.of("outcome", "SUCCESS", "compileOptions", options,
                        "sourcePaths", List.of(), "artifacts", List.of("res://foreign.so", "res://foreign.wasm"))));
            }
            return reply;
        });
        return JsonRpcServer.start(new JsonRpcDispatcher(service, new RpcJsonCodec(), new JsonRpcMethodRegistry(methods)),
                "127.0.0.1", port, JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES);
    }

    private JsonObject cancelSnapshot(String state) {
        var task = new JsonObject();
        task.addProperty("moduleId", module);
        task.addProperty("taskId", 70);
        task.addProperty("createdAt", "2026-01-01T00:00:00.123456Z");
        task.addProperty("state", state);
        task.addProperty("stage", switch (state) {
            case "QUEUED" -> "QUEUED";
            case "RUNNING" -> "BUILDING_NATIVE";
            default -> "FINISHED";
        });
        task.addProperty("completedUnits", 0);
        task.addProperty("totalUnits", 0);
        if (state.equals("CANCELED")) {
            task.addProperty("completedAt", "2026-01-01T00:00:00.234567Z");
            // A queued compile canceled before freezing its inputs has default, not project, options.
            task.add("result", new RpcJsonCodec().toJsonTree(Map.of("outcome", "CANCELED", "compileOptions", CompileOptions.defaults())));
        }
        return task;
    }

    @Override
    public void close() {
        server.close();
        second.close();
        first.close();
    }
}
