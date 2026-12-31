@tool
extends Node

# Shared project operations, independent of either editor view. Interpreted orchestration
# owns editor-only deployment APIs and the launcher's asynchronous operations.
signal log_message(message: String)
signal state_changed
signal diagnostics_module_changed(module_id: String)
signal no_build_scripts(message: String)
signal missing_current_library(message: String)
signal just_clang_restart_required(message: String)

var build_timeout_msec := 600000
var cancel_timeout_msec := 120000

# Server error codes (the RPC exception mapping): -32001 turns compile-copy creation into
# delete-and-recopy; -32002 means the stale copy still has a live compile; -32601 detects a
# server too old to know module.copy.
const ERR_MODULE_ALREADY_EXISTS := -32001
const ERR_MODULE_BUSY := -32002
const ERR_METHOD_NOT_FOUND := -32601
# Build identities are project-scoped; diagnostics remain private to each editor process.
const COMPILE_MODULE_PREFIX := "gdcc_editor_compile_"
const ERR_MODULE_NOT_FOUND := -32000
const BUILD_EXTENSION_PATH := "res://bin/gdcc.gdextension"
const WEB_LIBRARY_KEY := "web.wasm32.nothreads.web_extensions"
# A shared descriptor can also contain targets that this compiler cannot build.
const PLATFORM_TAGS := ["windows", "linux", "macos", "android", "ios", "visionos", "web",
        "linuxbsd", "bsd", "freebsd", "netbsd", "openbsd"]
const ARCHITECTURE_TAGS := ["x86_64", "x86_32", "arm64", "arm32", "rv64", "ppc64", "wasm32", "loongarch64"]
const SETTING_LAUNCH_COMMAND := "gdcc/compilation_server/launch_command"
const SETTING_SERVER_HOST := "gdcc/compilation_server/host"
const SETTING_SERVER_PORT := "gdcc/compilation_server/port"
const SETTING_JUST_CLANG_PROCESSES := "gdcc/compilation_server/just_clang_processes"
const UNCONFIRMED_PROCESS_LIMIT := -1
const SETTING_OPTIMIZATION_LEVEL := "gdcc/build/optimization_level"
const SETTING_GODOT_VERSION := "gdcc/build/godot_version"
const GODOT_TARGETS := {"4.5.1": "V451", "4.8.0": "V480"}
const GODOT_MINIMUM := {"V451": "4.5", "V480": "4.8"}
const SETTING_TARGET_PLATFORM := "gdcc/build/target_platform"
# RPC names differ from Godot feature tags for ARM and RISC-V.
const TARGET_PLATFORMS := {
    "WINDOWS_X86_64": "windows.x86_64", "WINDOWS_AARCH64": "windows.arm64",
    "LINUX_X86_64": "linux.x86_64", "LINUX_AARCH64": "linux.arm64", "LINUX_RISCV64": "linux.rv64",
    "MACOS_X86_64": "macos.x86_64", "MACOS_AARCH64": "macos.arm64",
    "ANDROID_X86_64": "android.x86_64", "ANDROID_AARCH64": "android.arm64",
    "WEB_WASM32": "web.wasm32",
}
const SETTING_STRICT_MODE := "gdcc/build/strict_mode"
const SETTING_C_COMPILER_KIND := "gdcc/build/c_compiler_kind"
const WEB_COROUTINE_SETTINGS := {
    "gdcc/build/web_coro_stack_kib": {"field": "webCoroStackKiB", "default": 256, "min": 32},
    "gdcc/build/web_coro_asyncify_kib": {"field": "webCoroAsyncifyKiB", "default": 16, "min": 1},
}
const WEB_MAX_TOTAL_KIB := 4194302

var _client: GdccRpcClient
# Low-power busy reporting goes to the plugin's coordinator (the single writer of
# `OS.low_processor_usage_mode`); this node never touches the global flag itself.
var _report_busy: Callable
# Shared server launcher owned by the plugin; used to bring the service up before the first
# connection attempt when the user configured a launch command.
var _launcher: Node
# Resident editor service: the status area reads its diagnostics-channel
# snapshot, and the project RPC endpoint is sourced from it (the service follows the
# per-project `gdcc/compilation_server/*` settings — the single configuration source).
var _service: GdccEditorService

var diagnostics_module_id: String = ""
var last_build_time: int = 0
var last_compile_time: float = 0.0
var last_source_save_time: float = 0.0
var last_build_failed: bool = false
var server_version: String = "Not connected"
var _version_endpoint: Array = []
var _version_busy: bool = false
var available_c_compiler_kinds: Array[String] = []
var _compiler_warning: String = ""
var _server_refresh_msec: int = -5000
var _process_request: Dictionary = {}
var _process_update_pending := false
var _process_limit: int = 0
var _process_error: String = ""

# A timed-out compile can outlive the endpoint and build settings currently selected in the editor.
var _current_task: Dictionary = {}
var _current_task_id: int:
    get:
        return _current_task.get("taskId", -1)
# A copy keeps its task even after the Cancel button stops targeting it. A terminal snapshot
# may be visible before the server has released the copy for deletion.
var _owned_copies: Array = []
var _compile_owner_token: String = Crypto.new().generate_random_bytes(16).hex_encode()
var _busy_count: int = 0
var _build_in_progress: bool = false
var _pending_activation: Dictionary = {}
var _request_build_scan: Callable = EditorInterface.get_resource_filesystem().scan
var _request_build_reload: Callable = GDExtensionManager.reload_extension
var _filesystem_generation: int = 0
var _build_options: Dictionary = {"optimizationLevel": "DEBUG", "strictMode": false, "cCompilerKind": null,
        "godotVersion": godot_target(), "targetPlatform": target_platform()}


# Dependencies are injected before this shared node enters the editor tree.
func setup(client: GdccRpcClient, busy_reporter: Callable, launcher: Node, service: GdccEditorService) -> void:
    _client = client
    _report_busy = busy_reporter
    _launcher = launcher
    _service = service


func _ready() -> void:
    var saved_time: Variant = EditorInterface.get_editor_settings().get_project_metadata("gdcc", "last_build_time", 0)
    if saved_time is String:
        # Previously persisted local datetime strings have no offset; use the current local bias.
        if saved_time != "":
            var local_seconds := Time.get_unix_time_from_datetime_string(saved_time)
            if local_seconds > 0:
                last_build_time = local_seconds - int(Time.get_time_zone_from_system()["bias"]) * 60
                EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_build_time", last_build_time)
    else:
        last_build_time = int(saved_time)
    var settings := EditorInterface.get_editor_settings()
    last_compile_time = float(settings.get_project_metadata("gdcc", "last_compile_time", last_build_time))
    last_source_save_time = float(settings.get_project_metadata("gdcc", "last_source_save_time", 0.0))
    last_build_failed = bool(settings.get_project_metadata("gdcc", "last_build_failed", false))
    var status_timer := Timer.new()
    status_timer.wait_time = 1.0
    status_timer.autostart = true
    status_timer.timeout.connect(_refresh_diagnostics_module)
    status_timer.timeout.connect(_poll_build_activation)
    add_child(status_timer)
    EditorInterface.get_resource_filesystem().filesystem_changed.connect(_on_build_filesystem_changed)
    _refresh_diagnostics_module()


func can_start_action() -> bool:
    return _busy_count == 0 and _pending_activation.is_empty()


func is_building() -> bool:
    return _build_in_progress or not _pending_activation.is_empty()


func refresh_godot_target() -> void:
    # Resetting diagnostics would invalidate the source sync or a pending module.copy retry.
    if not _build_in_progress:
        _service.set_godot_target(godot_target())


func _refresh_diagnostics_module() -> void:
    _refresh_source_save_time()
    var module_id := "" if _service == null else _service.get_diag_module_id()
    if module_id != diagnostics_module_id:
        diagnostics_module_id = module_id
        diagnostics_module_changed.emit(module_id)
    if not is_server_connected() \
            or _version_endpoint != [_service.rpc_host(), _service.rpc_port()]:
        _version_endpoint.clear()
        server_version = "Not connected"
        available_c_compiler_kinds.clear()
        _compiler_warning = ""
    state_changed.emit()
    if is_server_connected() and not _version_busy \
            and (_version_endpoint.is_empty() or _process_request != _current_process_request() \
                    or Time.get_ticks_msec() - _server_refresh_msec >= 5000):
        refresh_server_version()


static func auto_godot_version() -> String:
    return "4.8.0" if Engine.get_version_info().hex >= 0x040800 else "4.5.1"


static func godot_target() -> String:
    var selected := str(ProjectSettings.get_setting(SETTING_GODOT_VERSION, "AUTO"))
    return GODOT_TARGETS.get(selected, GODOT_TARGETS[auto_godot_version()])


static func current_platform() -> String:
    var features := OS.get_name().to_lower() + "." + Engine.get_architecture_name()
    var platform: Variant = TARGET_PLATFORMS.find_key(features)
    return "" if platform == null else platform


static func target_platform() -> String:
    var selected := str(ProjectSettings.get_setting(SETTING_TARGET_PLATFORM, "AUTO"))
    return current_platform() if selected == "AUTO" else selected


static func platform_label(platform: String) -> String:
    var tags := str(TARGET_PLATFORMS[platform]).split(".")
    return ("macOS" if tags[0] == "macos" else tags[0].capitalize()) + " " + tags[1]


func _target_warning() -> String:
    if not TARGET_PLATFORMS.has(target_platform()):
        return tr("Invalid target platform.")
    var selected_version := str(ProjectSettings.get_setting(SETTING_GODOT_VERSION, "AUTO"))
    if selected_version != "AUTO" and not GODOT_TARGETS.has(selected_version):
        return tr("Invalid Godot target version.")
    if _target_rejected():
        return tr("Server rejected Godot 4.8.0.") + "\n" + tr("Update the server or select 4.5.1.")
    if selected_version == "4.8.0" and Engine.get_version_info().hex < 0x040800:
        return tr("Godot 4.8.0 builds require an editor running Godot 4.8 or later.")
    return ""


func build_warning() -> String:
    var warning := _target_warning()
    if warning != "":
        return warning
    if _service == null or not _service.is_diag_ready():
        return tr("Compilation server is not connected.")
    if _version_endpoint != [_service.rpc_host(), _service.rpc_port()]:
        return tr("Checking compilation backends...")
    var request := _current_process_request()
    # An in-flight increase may already be effective even if the user reverted the setting.
    if _process_update_pending or request != _process_request:
        return tr("Applying the JustClang process limit...")
    if not request.is_empty() and _process_error != "":
        return tr(_process_error)
    if _compiler_warning != "":
        return tr(_compiler_warning)
    if available_c_compiler_kinds.is_empty():
        return tr("No compilation backends are available.")
    var selected := str(ProjectSettings.get_setting(SETTING_C_COMPILER_KIND, "AUTO"))
    if selected != "AUTO" and selected not in available_c_compiler_kinds:
        return tr("Selected compilation backend is unavailable.")
    return ""


func _refresh_source_save_time() -> void:
    var saved_time: float = 0.0 if _service == null else _service.last_script_save_time()
    if saved_time > last_source_save_time:
        last_source_save_time = saved_time
        EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_source_save_time", saved_time)


func has_saved_changes() -> bool:
    return last_source_save_time > last_compile_time


func build_tooltip() -> String:
    var warning := _target_warning()
    if warning != "":
        return warning
    if _service == null or not _service.is_diag_ready():
        return tr("Cannot connect to the GDCC compilation server")
    if build_warning() != "":
        return tr("No compilation backend available")
    return tr("Compile GDCC scripts [last build failed]") if last_build_failed else tr("Compile GDCC scripts")


func server_version_text() -> String:
    if server_version == "Not connected" and _target_rejected():
        return tr("Connected")
    if server_version == "Unavailable: invalid server info":
        return tr("Unavailable: invalid server info")
    if server_version.begins_with("Unavailable: "):
        return tr("Unavailable: %s") % server_version.trim_prefix("Unavailable: ")
    if server_version.begins_with("Unknown ("):
        return tr("Unknown") + server_version.trim_prefix("Unknown")
    return tr(server_version)


func _set_last_build_failed(failed: bool) -> void:
    last_build_failed = failed
    EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_build_failed", failed)
    state_changed.emit()


func status_text() -> String:
    if _target_rejected():
        return _target_warning().replace("\n", " ")
    var status: Dictionary = {} if _service == null else _service.diag_channel_status()
    var last_round := int(status.get("last_round_msec", 0))
    var round_text := tr("Never") if last_round == 0 else relative_time_text(int((Time.get_ticks_msec() - last_round) / 1000.0))
    return tr("%s | Diagnostics: %s | Build: %s") \
            % [tr("Connected") if status.get("ready", false) else tr("Disconnected"), round_text, last_build_age_text()]


func _target_rejected() -> bool:
    return _service != null and _service.is_active() and _service.lifecycle().target_rejected()


func is_server_connected() -> bool:
    return _service != null and (_service.is_diag_ready() or _target_rejected())


func last_build_age_text() -> String:
    return tr("Never") if last_build_time <= 0 else relative_time_text(int(Time.get_unix_time_from_system()) - last_build_time)


# Both views use floored half-units, except 10-59 minutes which use whole minutes.
func relative_time_text(elapsed_seconds: int) -> String:
    var seconds := maxi(0, elapsed_seconds)
    if seconds < 60:
        return tr("%ds ago") % seconds
    var unit_seconds := 60
    var text_format := tr("%smin ago")
    if seconds >= 86400:
        unit_seconds = 86400
        text_format = tr("%sd ago")
    elif seconds >= 3600:
        unit_seconds = 3600
        text_format = tr("%sh ago")
    var count := int(seconds / float(unit_seconds))
    var half := ".5" if seconds % unit_seconds >= unit_seconds * 0.5 else ""
    if seconds >= 600 and seconds < 3600:
        half = ""
    return text_format % (str(count) + half)


func _exit_tree() -> void:
    _refresh_source_save_time()
    if is_building():
        _set_last_build_failed(true)
    var requests_in_flight := _busy_count > 0
    # GDScript has no try/finally: if the plugin is disabled mid-request, the pending
    # coroutines are dropped with this node and `_end_busy` never runs — drain the residual
    # count through the coordinator here or the editor would stay in full-speed mode.
    if _busy_count > 0:
        if _report_busy.is_valid():
            _report_busy.call(-_busy_count)
        _busy_count = 0
    if _version_busy:
        if _report_busy.is_valid():
            _report_busy.call(-1)
        _version_busy = false
    # A pending request can still mutate the copy after teardown. Keep its reservation until
    # the server stops rather than letting another editor acquire the same build directory.
    if requests_in_flight:
        return
    # The frame-pumped client has left the tree. Verify the server-side reservation before
    # bounded blocking cleanup: this endpoint may now belong to a restarted server.
    for entry in _owned_copies:
        var host := str(entry["host"])
        var port := int(entry["port"])
        var owner_id := str(entry["module_id"]) + "_owner"
        var owner := _call_rpc_blocking(host, port, "module.get", {"moduleId": owner_id})
        if not owner.has("result") or str(owner["result"]["moduleName"]) != _compile_owner_token:
            continue
        if entry["copy_created"]:
            var deleted := _call_rpc_blocking(host, port, "module.delete", {"moduleId": entry["module_id"]})
            if not deleted.has("result") and int(deleted.get("error", {}).get("code", 0)) != ERR_MODULE_NOT_FOUND:
                continue
        _call_rpc_blocking(host, port, "module.delete", {"moduleId": owner_id})
    _owned_copies.clear()


func _log(message: String, arguments: Array = []) -> void:
    var translated := tr(message)
    log_message.emit(translated if arguments.is_empty() else translated % arguments)


func _log_error(action: String, rpc: Dictionary) -> void:
    var error: Dictionary = rpc["error"]
    var message: String = error["message"]
    var data: Variant = error.get("data")
    if int(error["code"]) == -32602 and data is Dictionary and data.get("message") is String:
        message += ": " + data["message"]
    _log("%s failed [%s]: %s", [tr(action), error["code"], message])


# Busy bookkeeping for the editor-idle liveness mitigation; nesting-safe via a counter. The
# actual global flag write happens in the plugin's coordinator; this node only reports deltas
# and publishes state for both views. Action buttons are disabled while busy so re-entrant Build
# presses cannot race `_current_task_id`.
func _begin_busy() -> void:
    _busy_count += 1
    if _report_busy.is_valid():
        _report_busy.call(1)
    state_changed.emit()


func _end_busy() -> void:
    _busy_count = maxi(_busy_count - 1, 0)
    if _report_busy.is_valid():
        _report_busy.call(-1)
    state_changed.emit()


# Bounded RPC for teardown, where the frame-pumped client can no longer send. Failure keeps
# the reservation intact; an unknown response must never authorize deletion of another owner.
func _call_rpc_blocking(host: String, port: int, method: String, params: Dictionary) -> Dictionary:
    var http := HTTPClient.new()
    if http.connect_to_host(host, port) != OK:
        return {}
    var deadline := Time.get_ticks_msec() + 2000
    while http.get_status() == HTTPClient.STATUS_CONNECTING or http.get_status() == HTTPClient.STATUS_RESOLVING:
        http.poll()
        if Time.get_ticks_msec() >= deadline:
            return {}
        OS.delay_msec(10)
    if http.get_status() != HTTPClient.STATUS_CONNECTED:
        return {}
    var body := JSON.stringify({
        "jsonrpc": "2.0", "id": 1, "method": method, "params": params,
    })
    if http.request(HTTPClient.METHOD_POST, "/rpc", ["Content-Type: application/json"], body) != OK:
        return {}
    while http.get_status() == HTTPClient.STATUS_REQUESTING:
        http.poll()
        if Time.get_ticks_msec() >= deadline:
            return {}
        OS.delay_msec(10)
    if not http.has_response() or http.get_response_code() != 200:
        return {}
    var response := PackedByteArray()
    while http.get_status() == HTTPClient.STATUS_BODY:
        http.poll()
        response.append_array(http.read_response_body_chunk())
        if Time.get_ticks_msec() >= deadline:
            return {}
        OS.delay_msec(10)
    var parsed: Variant = JSON.parse_string(response.get_string_from_utf8())
    return parsed if parsed is Dictionary else {}


## Points the project RPC client at the service's effective endpoint — the single source the
## diagnostics channel follows (the per-project `gdcc/compilation_server/*` settings reach it through
## the plugin's settings-changed relay). Falls back to the raw configured pair only when the
## service is unavailable.
func _apply_endpoint() -> void:
    var endpoint := server_endpoint()
    _client.host = endpoint[0]
    _client.port = endpoint[1]


func server_endpoint() -> Array:
    if _service != null:
        return [_service.rpc_host(), _service.rpc_port()]
    return [str(ProjectSettings.get_setting(SETTING_SERVER_HOST, "127.0.0.1")).strip_edges(),
            int(ProjectSettings.get_setting(SETTING_SERVER_PORT, 6099))]


# Rebuild the diagnostics epoch before awaiting shutdown; no old reply may revive the old channel.
func restart_server(previous_endpoint: Array) -> int:
    if not can_start_action():
        return ERR_BUSY
    if _service == null or _launcher == null:
        return ERR_UNCONFIGURED
    _begin_busy()
    _service.retarget_rpc_endpoint(str(ProjectSettings.get_setting(SETTING_SERVER_HOST)),
            int(ProjectSettings.get_setting(SETTING_SERVER_PORT)))
    _apply_endpoint()
    var endpoint := server_endpoint()
    _version_endpoint.clear()
    _refresh_diagnostics_module()
    var stopped: int = await _launcher.stop_owned_async(str(previous_endpoint[0]), int(previous_endpoint[1]))
    if stopped != OK:
        _log("The previous compilation service could not be stopped (error %s); it remains tracked for editor shutdown.", [stopped])
    if server_endpoint() != endpoint:
        _end_busy()
        return ERR_BUSY
    var result: Array = await _launcher.ensure_running_async(endpoint[0], endpoint[1])
    _end_busy()
    return int(result[0]) if server_endpoint() == endpoint else ERR_BUSY


func ping() -> void:
    if not can_start_action():
        return
    _apply_endpoint()
    _begin_busy()
    var rpc: Dictionary = await _client.ping().completed
    _end_busy()
    if rpc["ok"]:
        _log("ping: %s", [rpc["result"]])
    else:
        _log_error("ping", rpc)


func create_module(module_id: String) -> void:
    if not can_start_action() or module_id.strip_edges().is_empty():
        return
    _apply_endpoint()
    module_id = module_id.strip_edges()
    _begin_busy()
    var rpc: Dictionary = await _client.create_module(module_id, module_id).completed
    _end_busy()
    if rpc["ok"]:
        _log("module created: %s", [module_id])
    else:
        _log_error("create module", rpc)


func analyze(module_id: String) -> void:
    if not can_start_action() or module_id.strip_edges().is_empty():
        return
    _apply_endpoint()
    module_id = module_id.strip_edges()
    _begin_busy()
    # Pass every argument explicitly: gdcc registers no ClassDB default values
    # so interpreted callers cannot omit them.
    var rpc: Dictionary = await _client.analyze(module_id, false).completed
    _end_busy()
    if not rpc["ok"]:
        _log_error("analyze", rpc)
        return
    var result: Dictionary = rpc["result"]
    _log("analyze outcome: %s", [result["outcome"]])
    # Wire shape: AnalysisResult.diagnostics is a snapshot record wrapping the list.
    var diagnostics: Array = result["diagnostics"]["diagnostics"]
    _log_diagnostics(diagnostics)
    if diagnostics.is_empty():
        _log("  no diagnostics")


func _log_diagnostics(diagnostics: Array) -> void:
    for diagnostic in diagnostics:
        var line: String = "  " + str(diagnostic["severity"]) + " [" + str(diagnostic["category"]) + "] " \
                + str(diagnostic["message"]) + " (" + str(diagnostic["sourcePath"]) + ")"
        if diagnostic.get("range", null) != null:
            line += " @ " + str(diagnostic["range"])
        log_message.emit(line)


# Godot's filename validation does not remove control characters, which Windows rejects.
func _project_filename(project_name: String) -> String:
    var validated := project_name.validate_filename()
    var safe := ""
    for index in range(validated.length()):
        var code := validated.unicode_at(index)
        safe += "_" if code < 32 or code == 127 else validated[index]
    return safe


# Stable across editor restarts, distinct for projects with equal or filename-colliding names.
func _compile_module_id(project_name: String) -> String:
    var identity := ProjectSettings.globalize_path("res://") + "\n" + project_name
    return COMPILE_MODULE_PREFIX + _project_filename(project_name).left(32) + "_" + identity.sha256_text().left(16)


func _owned_copy(module_id: String) -> Dictionary:
    for entry in _owned_copies:
        if entry["module_id"] == module_id and entry["host"] == _client.host and entry["port"] == _client.port:
            return entry
    return {}


# Creates (or refreshes) the compile copy of the diagnostics module and points the copy's
# build directory at its own `.godot/gdcc/<copy>/<endpoint>` host dir. Returns the copy's module id, or
# "" after logging why the build cannot proceed. `call_rpc` is used instead of typed
# wrappers because the installed compiled extension may predate them (the same reason the old
# auto setup avoided `get_compile_options`).
func _prepare_compile_copy(source_module_id: String, project_name: String) -> String:
    var copy_module_id := _compile_module_id(project_name)
    var owner_id := copy_module_id + "_owner"
    # A separate, never-compiled module reserves this id without waiting on the copy's gate.
    # Atomic module.create admits one editor; a server restart invalidates old local ownership.
    var claimed: Dictionary = await _client.create_module(owner_id, _compile_owner_token).completed
    var new_claim: bool = claimed["ok"]
    if not new_claim:
        if int(claimed["error"]["code"]) != ERR_MODULE_ALREADY_EXISTS:
            _log_error("reserve compile module", claimed)
            return ""
        var owner: Dictionary = await _client.call_rpc("module.get", {"moduleId": owner_id}).completed
        if not owner["ok"] or str(owner["result"]["moduleName"]) != _compile_owner_token:
            _log("build skipped: this project's compile module is owned by another editor; close that editor or restart the gdcc server after an abnormal exit")
            return ""
    var owned_entry := _owned_copy(copy_module_id)
    if owned_entry.is_empty():
        owned_entry = {"host": _client.host, "port": _client.port, "module_id": copy_module_id, "copy_created": false}
        _owned_copies.append(owned_entry)
    if new_claim:
        owned_entry["copy_created"] = false
        owned_entry.erase("task")
    var copy_params := {"sourceModuleId": source_module_id, "newModuleId": copy_module_id,
            "newModuleName": project_name}
    var copied: Dictionary = await _client.call_rpc("module.copy", copy_params).completed
    if not copied["ok"]:
        var code: int = int(copied["error"]["code"])
        if code == ERR_METHOD_NOT_FOUND:
            _log("compile failed: this gdcc server predates module.copy; upgrade the server")
            return ""
        if code == ERR_MODULE_ALREADY_EXISTS:
            if not owned_entry["copy_created"]:
                _log("build skipped: an unowned compile module already exists; restart the gdcc server to clear it")
                return ""
            # Replace only this owner's previous snapshot; never adopt a foreign crash remnant.
            var deleted: Dictionary = await _client.delete_module(copy_module_id).completed
            var stale: Dictionary = owned_entry.get("task", {})
            if not deleted["ok"] and int(deleted["error"]["code"]) == ERR_MODULE_BUSY \
                    and not stale.is_empty() and not stale.get("invalid", false):
                var cancel_deadline := Time.get_ticks_msec() + cancel_timeout_msec
                var canceled := await _cancel_owned_task(_client, stale)
                if canceled.is_empty():
                    return ""
                var terminal: bool = canceled["state"] in ["SUCCEEDED", "FAILED", "CANCELED"]
                while Time.get_ticks_msec() < cancel_deadline and not terminal:
                    var task_view: Dictionary = await _client.get_compile_task(stale["taskId"]).completed
                    if not task_view["ok"]:
                        _log_error("compile poll", task_view)
                        return ""
                    if not _check_task_identity(task_view["result"], stale):
                        return ""
                    terminal = str(task_view["result"]["state"]) in ["SUCCEEDED", "FAILED", "CANCELED"]
                    if not terminal:
                        await get_tree().create_timer(0.25).timeout
                while terminal and Time.get_ticks_msec() < cancel_deadline:
                    deleted = await _client.delete_module(copy_module_id).completed
                    if deleted["ok"] or int(deleted["error"]["code"]) != ERR_MODULE_BUSY:
                        break
                    await get_tree().create_timer(0.1).timeout
            if not deleted["ok"]:
                _log_error("delete stale compile copy", deleted)
                return ""
            owned_entry["copy_created"] = false
            owned_entry.erase("task")
            copied = await _client.call_rpc("module.copy", copy_params).completed
        if not copied["ok"]:
            _log_error("copy diagnostics module", copied)
            return ""
    # `_client.host/port` are stable for the whole flow: `_apply_endpoint` only runs from
    # busy-gated button handlers (disabled while this flow is in flight) and Cancel now uses
    # its own pinned client instead of mutating the shared one.
    owned_entry["copy_created"] = true
    owned_entry.erase("task")
    if str(copied["result"]["moduleName"]) != project_name:
        _log("build failed: the gdcc server does not support named module copies; upgrade the server")
        return ""
    # options.set replaces the whole snapshot, so fetch the full options.get shape and edit
    # only build settings. The diagnostics module's options must remain unchanged; the copy's
    # projectPath must be exclusive (server concurrency contract: no shared build dirs).
    var fetched: Dictionary = await _client.call_rpc("options.get", {"moduleId": copy_module_id}).completed
    if not fetched["ok"]:
        _log_error("get options", fetched)
        return ""
    var compile_options: Dictionary = fetched["result"]
    # Different servers have independent reservations and no cross-process build lock. Give
    # each endpoint a stable subdirectory, including when an old endpoint's task still runs.
    var endpoint := _client.host + "\n" + str(_client.port)
    var project_path: String = ProjectSettings.globalize_path(
            "res://.godot/gdcc/" + copy_module_id + "/" + endpoint.sha256_text().left(16))
    _build_options["projectPath"] = project_path
    for setting in WEB_COROUTINE_SETTINGS.values():
        compile_options.erase(setting["field"])
    compile_options.merge(_build_options, true)
    var applied: Dictionary = await _client.call_rpc(
            "options.set", {"moduleId": copy_module_id, "compileOptions": compile_options}).completed
    if not applied["ok"]:
        _log_error("set options", applied)
        return ""
    _log("compile copy ready: %s (projectPath: %s)", [copy_module_id, project_path])
    return copy_module_id


func _capture_web_settings(options: Dictionary) -> bool:
    for property in ProjectSettings.get_property_list():
        for key in WEB_COROUTINE_SETTINGS:
            if str(property["name"]).begins_with(key + "."):
                _log("build skipped: unsupported feature override %s", [property["name"]])
                return false
    var remaining := WEB_MAX_TOTAL_KIB
    for key in WEB_COROUTINE_SETTINGS:
        var setting: Dictionary = WEB_COROUTINE_SETTINGS[key]
        var size: Variant = ProjectSettings.get_setting(key, setting["default"])
        if not size is int:
            _log("build skipped: %s must be an integer in KiB", [key])
            return false
        if size < setting["min"]:
            _log("build skipped: %s must be at least %d KiB", [key, setting["min"]])
            return false
        if size > remaining:
            _log("build skipped: %s exceed the combined limit of %d KiB",
                    [", ".join(WEB_COROUTINE_SETTINGS.keys()), WEB_MAX_TOTAL_KIB])
            return false
        remaining -= size
        options[setting["field"]] = size
    return true


func _source_session_current(session: int) -> bool:
    # Reconnecting may recreate the same module id with an incomplete source mirror.
    if _service.is_diag_ready() and _service.lifecycle().session() == session:
        return true
    _log("build skipped: diagnostics channel is not ready yet")
    return false


func _check_current_library(target: String) -> bool:
    var config := ConfigFile.new()
    var target_key := _library_key(TARGET_PLATFORMS[target])
    # Use the same in-memory migration as deployment so a legacy mode entry selects the same library.
    if not _load_build_descriptor(config) or not _migrate_library_keys(config, target_key, {}):
        return false
    var host_key := OS.get_name().to_lower() + "." + Engine.get_architecture_name()
    var path: Variant = config.get_value("libraries", host_key, "")
    if path is String and FileAccess.file_exists(_resolve_library_path(path)):
        return true
    var message := tr("The library for the current platform is missing. Select Native and build once, then switch back and build the other platform.")
    log_message.emit(message)
    missing_current_library.emit(message)
    return false


# Build snapshots the service's private diagnostics module, kept
# continuously in sync by the reconciler into a reserved, project-scoped copy, then compiles the
# copy. The diagnostics module never hosts a compile, so its module gate stays free for
# editor analysis traffic while the native build runs.
func build_project() -> void:
    if not can_start_action():
        return
    _apply_endpoint()
    if _service == null or not _service.is_diag_ready():
        _log("build skipped: diagnostics channel is not ready yet")
        return
    var warning := build_warning()
    if warning != "":
        _log("build skipped: %s", [warning])
        return
    # `_apply_endpoint` sources the client endpoint from the service itself, so the compile
    # copy always targets the server that owns the diagnostics module. Its separate reservation
    # prevents the -32001 replace path from touching another editor's build.
    var source_module_id: String = _service.get_diag_module_id()
    var source_session: int = _service.lifecycle().session()
    if source_module_id == "":
        _log("build skipped: diagnostics module id is not available yet")
        return
    var project_name := str(ProjectSettings.get_setting("application/config/name", "")).strip_edges()
    if project_name == "":
        _log("build skipped: set the project name in Project Settings (application/config/name)")
        return
    var level := str(ProjectSettings.get_setting(SETTING_OPTIMIZATION_LEVEL, "DEBUG"))
    var strict: Variant = ProjectSettings.get_setting(SETTING_STRICT_MODE, false)
    if level not in ["DEBUG", "RELEASE"] or not strict is bool:
        _log("build skipped: invalid gdcc/build project settings")
        return
    # Project settings can still change while the diagnostics channel is syncing.
    var kind := str(ProjectSettings.get_setting(SETTING_C_COMPILER_KIND, "AUTO"))
    _build_options = {"optimizationLevel": level, "strictMode": strict, "godotVersion": godot_target(),
            "targetPlatform": target_platform(), "cCompilerKind": null if kind == "AUTO" else kind}
    if _build_options["targetPlatform"] != current_platform() and not _check_current_library(_build_options["targetPlatform"]):
        return
    if _build_options["targetPlatform"] == "WEB_WASM32" and not _capture_web_settings(_build_options):
        _set_last_build_failed(true)
        return
    # Saves after this snapshot belong to the next build, even if this one finishes later.
    _refresh_source_save_time()
    var snapshot_time := Time.get_unix_time_from_system()
    _build_in_progress = true
    _current_task = {}
    _begin_busy()
    _service.request_build_sync()
    while _service.is_diag_ready() and not _service.build_sync_complete():
        await get_tree().process_frame
    # A skipped build must not clear the previous failure or advance the save watermark.
    if not _source_session_current(source_session):
        _release_build()
        return
    if _service.build_script_count() == 0:
        var message := tr("No scripts to compile. GDCC recognizes .gd3 files. Create a .gd3 script or rename a .gd script to .gd3.")
        if _service.has_excluded_scripts():
            message = tr("All .gd3 scripts are excluded. Check gdcc/sync/excluded_globs.")
        _release_build()
        log_message.emit(message)
        no_build_scripts.emit(message)
        return
    last_compile_time = snapshot_time
    EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_compile_time", last_compile_time)
    var module_id: String = await _prepare_compile_copy(source_module_id, project_name)
    if module_id == "" or not _source_session_current(source_session):
        _end_build(true)
        return
    var started: Dictionary = await _client.start_compile(module_id).completed
    if not started["ok"]:
        _end_build(true)
        _log_error("compile start", started)
        return
    var task_id := int(started["result"]["taskId"])
    var identity := {"taskId": task_id, "moduleId": module_id, "host": _client.host, "port": _client.port,
            "targetPlatform": _build_options["targetPlatform"], "projectPath": _build_options["projectPath"]}
    _current_task = identity
    var owned_entry := _owned_copy(module_id)
    owned_entry["task"] = identity
    _log("compile started: task %s", [task_id])
    # Wall-clock deadline polling on the task snapshot — the only progress channel that does
    # not block behind the module gate while the compile runs.
    var deadline_msec: int = Time.get_ticks_msec() + build_timeout_msec
    var last_progress_line: String = ""
    while Time.get_ticks_msec() < deadline_msec:
        var polled: Dictionary = await _client.get_compile_task(task_id).completed
        if not polled["ok"]:
            _end_build(true)
            _log_error("compile poll", polled)
            return
        var task: Dictionary = polled["result"]
        if not _check_task_identity(task, identity):
            _end_build(true)
            return
        var state: String = str(task["state"])
        var progress_line: String = state + " " + str(task["stage"]) + " " \
                + str(task["completedUnits"]) + "/" + str(task["totalUnits"])
        if progress_line != last_progress_line:
            last_progress_line = progress_line
            _log("task %s: %s", [task_id, progress_line])
        if state == "SUCCEEDED" or state == "FAILED" or state == "CANCELED":
            _log("task finished: createdAt=%s completedAt=%s", [task["createdAt"], task["completedAt"]])
            if task["result"] != null:
                _log("compile outcome: %s", [task["result"]["outcome"]])
            var failed := state == "FAILED"
            if failed and task["result"] != null:
                var result: Dictionary = task["result"]
                if result.get("failureMessage"):
                    log_message.emit(result["failureMessage"])
                _log_diagnostics(result.get("diagnostics", {}).get("diagnostics", []))
                if result.get("buildLog"):
                    log_message.emit(result["buildLog"])
            if state == "SUCCEEDED":
                # Deploy this task's frozen result, never a later module result or stale files.
                failed = not await _deploy_build_task(task, identity, project_name)
            if is_same(_current_task, identity):
                _current_task = {}
            _end_build(failed)
            return
        await get_tree().create_timer(0.25).timeout
    _end_build(true)
    # Cancel can still reach the timed-out task until the next build starts.
    _log("build poll timed out (task %s still running; press Cancel, or Build again to cancel and replace it)", [task_id])


func _check_task_identity(task: Dictionary, identity: Dictionary) -> bool:
    # Task numbers are local to a server process. Only the first matching poll can pin creation time.
    var created: String = task.get("createdAt", "")
    var matches: bool = not identity.get("invalid", false) and task.get("taskId") == identity["taskId"] \
            and task.get("moduleId") == identity["moduleId"] and created != "" \
            and created == identity.get("createdAt", created)
    if matches and task.get("state") == "SUCCEEDED" and task.get("result") != null:
        var options: Dictionary = task["result"].get("compileOptions", {})
        matches = options.get("targetPlatform") == identity["targetPlatform"] \
                and str(options.get("projectPath", "")).replace("\\", "/") == identity["projectPath"].replace("\\", "/")
    if matches:
        identity["createdAt"] = created
        return true
    identity["invalid"] = true
    if is_same(_current_task, identity):
        _current_task = {}
    _log("Compile task identity changed. The server may have restarted. Build again.")
    _set_last_build_failed(true)
    return false


func _deploy_build_task(task: Dictionary, identity: Dictionary, project_name: String) -> bool:
    if not _check_task_identity(task, identity) or task.get("result") == null:
        return false
    return await _deploy_build_result(task["result"], project_name)


func _end_build(failed: bool = false) -> void:
    if failed or _pending_activation.is_empty():
        _set_last_build_failed(failed)
    _release_build()


func _release_build() -> void:
    _build_in_progress = false
    refresh_godot_target()
    _end_busy()


func _load_build_descriptor(config: ConfigFile) -> bool:
    if FileAccess.file_exists(BUILD_EXTENSION_PATH):
        var loaded := config.load(BUILD_EXTENSION_PATH)
        var managed: Variant = config.get_value("configuration", "gdcc_managed", false)
        if loaded != OK or not managed is bool or not managed:
            _log("build deployment failed: refusing to overwrite an unmanaged or invalid %s", [BUILD_EXTENSION_PATH])
            return false
    var aliases_value: Variant = config.get_value("configuration", "gdcc_library_aliases", PackedStringArray())
    var owned_value: Variant = config.get_value("configuration", "gdcc_libraries", PackedStringArray())
    if not aliases_value is PackedStringArray or not owned_value is PackedStringArray:
        _log("build deployment failed: invalid library ownership/alias metadata in %s", [BUILD_EXTENSION_PATH])
        return false
    return true


# Godot resolves a relative library from the descriptor's directory, not from res://.
static func _resolve_library_path(path: String) -> String:
    var base := BUILD_EXTENSION_PATH.get_base_dir()
    var resource := path.begins_with("res://")
    var local := path.trim_prefix("res://").replace("\\", "/")
    if local.is_empty() or local.begins_with("/") or local.contains(":"):
        return ""
    var resolved := ("res://" + local if resource else base.path_join(local)).simplify_path()
    if not resolved.begins_with(base + "/"):
        return ""
    var root := DirAccess.open("res://")
    var part := ""
    for segment in resolved.trim_prefix("res://").split("/"):
        part = part.path_join(segment)
        if root.is_link(part):
            return ""
    return resolved


static func _library_key(features: String) -> String:
    return WEB_LIBRARY_KEY if features == "web.wasm32" else features


static func _canonical_library_key(key: String, tags: PackedStringArray) -> String:
    if key == WEB_LIBRARY_KEY:
        return key
    if tags.size() == 3 and tags[1] in ["debug", "release"] \
            and tags[0] in PLATFORM_TAGS and tags[2] in ARCHITECTURE_TAGS:
        return _library_key(tags[0] + "." + tags[2])
    if tags.size() == 2:
        if tags[0] in PLATFORM_TAGS and tags[1] in ARCHITECTURE_TAGS:
            return _library_key(key)
        if tags[1] in PLATFORM_TAGS and tags[0] in ARCHITECTURE_TAGS:
            return _library_key(tags[1] + "." + tags[0])
    return ""


static func _has_foreign_tag(tags: PackedStringArray, managed: String) -> bool:
    for tag in tags:
        if (tag in PLATFORM_TAGS and tag != managed.get_slice(".", 0)) \
                or (tag in ARCHITECTURE_TAGS and tag != managed.get_slice(".", 1)):
            return true
    return false


func _migrate_library_keys(config: ConfigFile, target_key: String, replaced: Dictionary) -> bool:
    if not config.has_section("libraries"):
        return true
    var canonical := {}
    var legacy := {}
    var managed := {target_key: true}
    var other := PackedStringArray()
    var preserved := {}
    var remove := PackedStringArray()
    for key in config.get_section_keys("libraries"):
        var tags := key.split(".")
        var normalized := _canonical_library_key(key, tags)
        var path: Variant = config.get_value("libraries", key)
        if normalized == "":
            other.append(key)
            continue
        var resolved := _resolve_library_path(path) if path is String else ""
        if resolved.is_empty():
            _log("build deployment failed: invalid library path for %s", [key])
            return false
        managed[normalized] = true
        if normalized == target_key:
            replaced[resolved] = true
            remove.append(key)
            continue
        preserved[resolved] = true
        if key != normalized:
            remove.append(key)
        if tags.size() == 3:
            if not legacy.has(normalized):
                legacy[normalized] = []
            legacy[normalized].append(path)
        elif canonical.has(normalized) and _resolve_library_path(canonical[normalized]) != resolved:
            _log("build deployment failed: conflicting libraries for %s", [normalized])
            return false
        elif key == normalized or not canonical.has(normalized):
            canonical[normalized] = path
    # Explicit target mappings take precedence over legacy modes, regardless of file order.
    for key in legacy:
        if not canonical.has(key):
            var paths: Array = legacy[key]
            if paths.size() > 1 and _resolve_library_path(paths[0]) != _resolve_library_path(paths[1]):
                _log("build deployment failed: conflicting libraries for %s", [key])
                return false
            canonical[key] = paths[0]
    for key in other:
        var tags := key.split(".")
        for target in managed:
            if tags.size() >= 2 and not _has_foreign_tag(tags, target):
                _log("build deployment failed: library key %s can shadow %s", [key, target])
                return false
    for key in remove:
        config.erase_section_key("libraries", key)
    for key in canonical:
        config.set_value("libraries", key, canonical[key])
    # A migrated mode entry may still be mapped by the editor even if the descriptor no longer names it.
    for path in preserved:
        replaced.erase(path)
    return true


# Buffered writes can report OK even if the filesystem truncates the file on close.
static func _write_verified(path: String, content: PackedByteArray) -> Error:
    var file := FileAccess.open(path, FileAccess.WRITE)
    if file == null:
        return FileAccess.get_open_error()
    var written := file.store_buffer(content)
    var error := file.get_error()
    file.close()
    if not written or error != OK or FileAccess.get_file_as_bytes(path) != content:
        return ERR_FILE_CANT_WRITE
    return OK


func _publish_build_files(source: String, library: String, expected_hash: String, config: ConfigFile) -> bool:
    var original := PackedByteArray()
    if FileAccess.file_exists(BUILD_EXTENSION_PATH):
        original = FileAccess.get_file_as_bytes(BUILD_EXTENSION_PATH)
        if original.is_empty():
            _log("build deployment failed: cannot publish library/metadata (error %s)", [ERR_FILE_CANT_READ])
            return false
    var content := config.encode_to_text().to_utf8_buffer()
    var prefix := BUILD_EXTENSION_PATH + ".%d.%d" % [OS.get_process_id(), Time.get_ticks_usec()]
    var library_temp := prefix + ".lib.tmp"
    var descriptor_temp := prefix + ".tmp"
    var copy := not FileAccess.file_exists(library)
    var error := OK
    if copy:
        error = DirAccess.copy_absolute(source, ProjectSettings.globalize_path(library_temp))
        if error == OK and FileAccess.get_sha256(library_temp) != expected_hash:
            error = ERR_FILE_CORRUPT
    elif FileAccess.get_sha256(library) != expected_hash:
        _log("build deployment failed: hash-named library has unexpected contents: %s", [library])
        return false
    if error == OK:
        error = _write_verified(descriptor_temp, content)
        if FileAccess.file_exists(descriptor_temp):
            var removed := DirAccess.remove_absolute(ProjectSettings.globalize_path(descriptor_temp))
            if removed != OK:
                error = removed
    if error == OK and copy:
        error = DirAccess.rename_absolute(ProjectSettings.globalize_path(library_temp), ProjectSettings.globalize_path(library))
    if error != OK:
        if copy and FileAccess.file_exists(library_temp):
            var removed := DirAccess.remove_absolute(ProjectSettings.globalize_path(library_temp))
            if removed != OK:
                error = removed
        _log("build deployment failed: cannot publish library/metadata (error %s)", [error])
        return false
    # Windows rename deletes the destination first. A failed in-place write may also prevent recovery.
    if _write_verified(BUILD_EXTENSION_PATH, content) != OK:
        if not original.is_empty():
            _write_verified(BUILD_EXTENSION_PATH, original)
        _log("build deployment failed: could not verify %s; the descriptor may need recovery", [BUILD_EXTENSION_PATH])
        return false
    return true


func _deploy_build_result(result: Dictionary, project_name: String) -> bool:
    if str(result.get("outcome", "")) != "SUCCESS":
        _log("build deployment failed: compile result is not successful")
        return false
    # Open excluded addon tabs are admitted for diagnostics, but their native classes already
    # belong to the resident editor extension and must never be registered by a project build.
    for source_path in result["sourcePaths"]:
        if str(source_path).begins_with("res://addons/gdcc/"):
            _log("build deployment failed: editor addon sources are included; close those tabs or restore sync exclusions")
            return false
    var options: Dictionary = result["compileOptions"]
    var target := str(options["targetPlatform"])
    var library_extensions := {"windows": "dll", "linux": "so", "macos": "dylib",
            "android": "so", "web": "wasm"}
    if not TARGET_PLATFORMS.has(target):
        _log("build deployment failed: unsupported target %s", [options["targetPlatform"]])
        return false
    var target_parts := str(TARGET_PLATFORMS[target]).split(".")
    var platform := target_parts[0]
    var architecture := target_parts[1]
    var level := str(options["optimizationLevel"]).to_lower()
    if level not in ["debug", "release"]:
        _log("build deployment failed: unsupported optimization level %s", [level])
        return false
    var library_source := ""
    for artifact in result["artifacts"]:
        var path := str(artifact).replace("\\", "/")
        if path.get_extension().to_lower() == library_extensions[platform]:
            if library_source != "":
                _log("build deployment failed: compile result contains multiple libraries")
                return false
            library_source = path
    if library_source == "" or not FileAccess.file_exists(library_source):
        _log("build deployment failed: compiled library is not accessible on this editor's filesystem")
        return false
    var library_hash := FileAccess.get_sha256(library_source)
    if library_hash == "":
        _log("build deployment failed: cannot read compiled library")
        return false
    # A fresh path defeats dyld's same-path image cache and never overwrites a mapped library.
    var basename := _project_filename(project_name) + "_" + platform + "_" + level + "_" + architecture \
            + "-" + library_hash.left(16)
    if platform == "web":
        basename = basename.replace("#", "_").replace("?", "_").replace("%", "_")
        if basename.begins_with("godot."):
            basename = "gdcc_" + basename
    var library_path := "res://bin/" + ("" if platform == "windows" or platform == "web" else "lib") \
            + basename + "." + str(library_extensions[platform])
    var config := ConfigFile.new()
    if not _load_build_descriptor(config):
        return false
    config.set_value("configuration", "entry_symbol", "gdextension_entry")
    # A settings edit during compilation must not relabel the library that just finished.
    var previous_version: Variant = config.get_value("configuration", "compatibility_minimum", "")
    var version: String = GODOT_MINIMUM[options["godotVersion"]]
    config.set_value("configuration", "compatibility_minimum", version)
    config.set_value("configuration", "reloadable", true)
    config.set_value("configuration", "gdcc_managed", true)
    var library_key := _library_key(TARGET_PLATFORMS[target])
    var legacy_level := "debug" if OS.has_feature("debug") else "release"
    var legacy_active_key := platform + "." + legacy_level + "." + architecture
    var previous_active_library := _resolve_library_path(str(config.get_value("libraries", legacy_active_key,
            config.get_value("libraries", library_key, ""))))
    var replaced := {}
    if not _migrate_library_keys(config, library_key, replaced):
        return false
    config.set_value("libraries", library_key, library_path)
    if config.has_section_key("configuration", "gdcc_library_aliases"):
        config.erase_section_key("configuration", "gdcc_library_aliases")
    var owned_libraries: PackedStringArray = config.get_value("configuration", "gdcc_libraries", PackedStringArray())
    var retained_libraries := PackedStringArray()
    var obsolete_libraries := PackedStringArray()
    var referenced := {}
    var others := PackedStringArray()
    for key in config.get_section_keys("libraries"):
        var value: Variant = config.get_value("libraries", key)
        if value is String:
            var resolved := _resolve_library_path(value)
            referenced[resolved] = true
            if resolved != library_path:
                others.append(key)
    # An unresolved fallback may still refer to any owned library through a link or a host path.
    var can_cleanup := not referenced.has("")
    for owned_path in owned_libraries:
        var normalized := _resolve_library_path(owned_path)
        if not normalized.is_empty() and not retained_libraries.has(normalized) and FileAccess.file_exists(normalized):
            retained_libraries.append(normalized)
            # An earlier CLI publish can leave the resident library unreferenced until a native reload.
            if can_cleanup and not referenced.has(normalized) and (target == current_platform() or replaced.has(normalized)):
                obsolete_libraries.append(normalized)
    if not retained_libraries.has(library_path):
        retained_libraries.append(library_path)
    config.set_value("configuration", "gdcc_libraries", retained_libraries)
    var filesystem := EditorInterface.get_resource_filesystem()
    var scan_deadline := Time.get_ticks_msec() + 30000
    while filesystem.is_scanning() and Time.get_ticks_msec() < scan_deadline:
        await get_tree().process_frame
    if filesystem.is_scanning():
        _log("build deployment failed: editor filesystem scan did not finish")
        return false
    for destination in [BUILD_EXTENSION_PATH, library_path]:
        if _resolve_library_path(destination).is_empty():
            _log("build deployment failed: invalid library path for %s", [destination])
            return false
    var error := DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://bin"))
    if error != OK:
        _log("build deployment failed: cannot create bin (error %s)", [error])
        return false
    if not _publish_build_files(library_source, library_path, library_hash, config):
        return false
    _log("build deployed: %s (%s)", [library_path, BUILD_EXTENSION_PATH])
    if previous_version is String and previous_version != "" and previous_version != version and not others.is_empty():
        others.sort()
        _log("WARNING: compatibility_minimum changed from %s to %s. Rebuild these targets with Godot %s: %s.",
                [previous_version, version, version, ", ".join(others)])
    if target != current_platform():
        _log("build installed for %s; not the current editor target", [TARGET_PLATFORMS[target]])
        _finish_deployment(obsolete_libraries)
        return true
    _pending_activation = {"project_name": project_name,
            "reload": GDExtensionManager.is_extension_loaded(BUILD_EXTENSION_PATH) \
                    and previous_active_library != library_path,
            "obsolete": obsolete_libraries, "generation": _filesystem_generation,
            "deadline": Time.get_ticks_msec() + 30000}
    state_changed.emit()
    # Finish the compile coroutine before scanning: membership changes reload all GDScripts
    # and cancel their suspended executions. Godot, not the plugin, persists extension_list.cfg.
    _poll_build_activation.call_deferred()
    return true


func _poll_build_activation() -> void:
    if _pending_activation.is_empty():
        return
    if Time.get_ticks_msec() >= int(_pending_activation["deadline"]):
        _pending_activation.clear()
        _set_last_build_failed(true)
        _log("build activation pending: filesystem scan timed out; restart the editor to load the deployed extension")
        return
    # is_scanning() can turn false before the worker is joined. A rejected scan is retried
    # on the timer; only filesystem_changed confirms main-thread extension reconciliation.
    var filesystem := EditorInterface.get_resource_filesystem()
    if not filesystem.is_scanning():
        _request_build_scan.call()


func _on_build_filesystem_changed() -> void:
    _filesystem_generation += 1
    if _pending_activation.is_empty() or _filesystem_generation <= int(_pending_activation["generation"]):
        return
    var filesystem := EditorInterface.get_resource_filesystem()
    if filesystem.get_file_type(BUILD_EXTENSION_PATH) != "GDExtension":
        return
    var activation := _pending_activation
    _pending_activation = {}
    state_changed.emit()
    if not GDExtensionManager.is_extension_loaded(BUILD_EXTENSION_PATH):
        _set_last_build_failed(true)
        _log("build activation failed: Godot did not load the extension; check engine errors and restart the editor")
        return
    if activation["reload"]:
        var status: int = _request_build_reload.call(BUILD_EXTENSION_PATH)
        if status != GDExtensionManager.LOAD_STATUS_OK:
            _set_last_build_failed(true)
            _log("build activation failed: extension reload status %s; restart the editor", [status])
            return
    _log("build enabled: %s", [activation["project_name"]])
    _finish_deployment(activation["obsolete"])


func _finish_deployment(obsolete_libraries: PackedStringArray) -> void:
    last_build_time = int(Time.get_unix_time_from_system())
    EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_build_time", last_build_time)
    _set_last_build_failed(false)
    for obsolete in obsolete_libraries:
        if _resolve_library_path(obsolete).get_base_dir() == BUILD_EXTENSION_PATH.get_base_dir():
            var error := DirAccess.remove_absolute(ProjectSettings.globalize_path(str(obsolete)))
            if error != OK:
                _log("build cleanup deferred: %s (error %s)", [obsolete, error])


func _cancel_owned_task(client: GdccRpcClient, identity: Dictionary) -> Dictionary:
    var checked: Dictionary = await client.get_compile_task(identity["taskId"]).completed
    if not checked["ok"]:
        _log_error("cancel preflight", checked)
        return {}
    var task: Dictionary = checked["result"]
    if not _check_task_identity(task, identity):
        return {}
    if task["state"] in ["SUCCEEDED", "FAILED", "CANCELED"]:
        return task
    var canceled: Dictionary = await client.cancel_compile_task(identity["taskId"]).completed
    if not canceled["ok"]:
        _log_error("cancel", canceled)
        return {}
    return canceled["result"] if _check_task_identity(canceled["result"], identity) else {}


func cancel_build() -> void:
    if _current_task_id < 0:
        _log("cancel skipped: no compile task has been started from this project manager")
        return
    # Snapshot the identity locally: the compile poll may clear the shared field while this
    # coroutine is suspended, so the request and the log line must use the local copy.
    var identity := _current_task
    # Cancel must reach the server that owns the task WITHOUT mutating the shared client: the
    # client reads host/port when the queue sends (not when calls enqueue), so rewriting it
    # here could reroute an in-flight compile flow's later RPCs.
    var cancel_client := GdccRpcClient.new()
    add_child(cancel_client)
    cancel_client.host = identity["host"]
    cancel_client.port = identity["port"]
    _begin_busy()
    var task := await _cancel_owned_task(cancel_client, identity)
    cancel_client.queue_free()
    _end_busy()
    if not task.is_empty():
        var state: String = str(task["state"])
        _log("cancel requested: task %s state %s", [identity["taskId"], state])
        if (state == "SUCCEEDED" or state == "FAILED" or state == "CANCELED") \
                and is_same(_current_task, identity):
            _current_task = {}


# Plugin-load entry point (called once after this node enters the tree): ensures
# the compile service is reachable (launching it first when a launch command is configured),
# then announces the service's private diagnostics module to its views.
# Build copies that module on demand, so no additional diagnostics module is created here.
# Failures are only logged; the toolbar disables Build until the channel and backends are ready.
func auto_setup_module() -> void:
    _apply_endpoint()
    if _launcher != null:
        _begin_busy()
        var ensure_result: Array = await _launcher.ensure_running_async(_client.host, _client.port)
        _end_busy()
        if int(ensure_result[0]) != OK:
            _log("compile service not reachable and could not be launched (error %s); continuing with passive connection", [ensure_result[0]])
    # The diagnostics module is created asynchronously by the service lifecycle; wait briefly
    # so the output can announce the actual diagnostics module.
    var deadline_msec: int = Time.get_ticks_msec() + 10000
    while Time.get_ticks_msec() < deadline_msec:
        if _service != null:
            var diag_module_id: String = _service.get_diag_module_id()
            if diag_module_id != "":
                _refresh_diagnostics_module()
                _log("inspecting diagnostics module: %s", [diag_module_id])
                return
        await get_tree().create_timer(0.5).timeout
    _log("diagnostics module not announced yet; waiting for automatic synchronization")


## Server metadata uses its own client so menu queries cannot retarget a live build.
func refresh_server_version() -> void:
    if _version_busy or not is_server_connected():
        return
    var endpoint := [_service.rpc_host(), _service.rpc_port()]
    if endpoint != _version_endpoint:
        server_version = "Not connected"
        available_c_compiler_kinds.clear()
        state_changed.emit()
    var version_client := GdccRpcClient.new()
    add_child(version_client)
    version_client.host = endpoint[0]
    version_client.port = endpoint[1]
    _version_busy = true
    _server_refresh_msec = Time.get_ticks_msec()
    if _report_busy.is_valid():
        _report_busy.call(1)
    # Script reload cancels suspended awaits; name-bound signal callbacks keep the flight live.
    version_client.call_rpc("server.info", {}).completed.connect(
            Callable(self, "_on_server_info_received").bind(version_client, endpoint), CONNECT_ONE_SHOT)


func _on_server_info_received(response: Dictionary, version_client: GdccRpcClient, endpoint: Array) -> void:
    var request := _current_process_request()
    if is_server_connected() and endpoint == server_endpoint() \
            and (request != _process_request or _process_error != ""):
        if _process_request.get("endpoint") != endpoint or _process_request.get("session") != _service.lifecycle().session():
            _process_limit = 0
        if request.is_empty():
            # Only a lost update warrants a readback. An initial empty setting must work with older servers.
            if _process_limit == UNCONFIRMED_PROCESS_LIMIT:
                _process_update_pending = true
                version_client.call_rpc("server.configureJustClangProcesses", {}).completed.connect(
                        Callable(self, "_on_process_limit_received").bind(_process_request, response, version_client, true), CONNECT_ONE_SHOT)
                return
            if _process_limit > 1:
                _notify_restart(tr("The current JustClang process limit is %d. If the inherited limit differs, restart the GDCC compilation server to apply it.") % _process_limit)
            _process_request = {}
            _process_limit = 0
            _process_error = ""
        elif request.limit < 1:
            if request != _process_request:
                _process_error = "JustClang processes must be an integer from 1 to 2147483647 or blank."
                _log(_process_error)
            _process_request = request
        else:
            _process_update_pending = true
            version_client.call_rpc("server.configureJustClangProcesses", {"maxProcesses": request.limit}).completed.connect(
                    Callable(self, "_on_process_limit_received").bind(request, response, version_client), CONNECT_ONE_SHOT)
            return
    _query_compiler_kinds(response, version_client, endpoint)


# Keep this out of module options: one server owns the pool, including across module copies.
func _current_process_request() -> Dictionary:
    var raw: Variant = ProjectSettings.get_setting(SETTING_JUST_CLANG_PROCESSES, "")
    if _service == null or (raw is String and raw.is_empty()):
        return {}
    var text := str(raw)
    var count := -1
    if (raw is String or raw is int) and text.is_valid_int() and not text.begins_with("-"):
        var digits := text.trim_prefix("+").lstrip("0")
        if not digits.is_empty() and digits.length() <= 10:
            count = digits.to_int()
    if count < 1 or count > 2147483647:
        count = -1
    return {"endpoint": server_endpoint(), "session": _service.lifecycle().session(), "limit": count}


func _on_process_limit_received(reply: Dictionary, request: Dictionary, response: Dictionary,
        version_client: GdccRpcClient, readback: bool = false) -> void:
    _process_update_pending = false
    if is_server_connected() and request.endpoint == server_endpoint() and request.session == _service.lifecycle().session():
        var actual: Variant = reply.get("result")
        var valid: bool = (actual is int or actual is float) and actual >= 1 and actual <= 2147483647 and actual == int(actual)
        if readback:
            # Settle the readback even on failure; never ask again for this cleared setting.
            _process_limit = int(actual) if valid else 0
            if not valid and _current_process_request().is_empty():
                _notify_restart(tr("The JustClang process limit may have changed. Restart the GDCC compilation server to ensure the inherited limit is applied."))
            _on_server_info_received(response, version_client, request.endpoint)
            return
        var repeated := _process_request == request
        _process_request = request
        _process_error = ""
        if not reply["ok"]:
            # A transport or malformed-response error does not mean the server rejected the change.
            if reply["error"]["code"] in [-2, -3, -4]:
                _process_limit = UNCONFIRMED_PROCESS_LIMIT
            _process_error = "Could not apply the JustClang process limit. Check the server version and connection."
            if not repeated:
                _log_error("configure JustClang processes", reply)
        elif not valid or actual < request.limit:
            _process_limit = UNCONFIRMED_PROCESS_LIMIT
            _process_error = "Invalid JustClang process limit returned by the server."
            if not repeated:
                _log(_process_error)
        else:
            _process_limit = int(actual)
            if _process_limit > request.limit and request == _current_process_request():
                _notify_restart(tr("The JustClang process limit is still %d. Restart the GDCC compilation server to lower it to %d.") \
                        % [_process_limit, request.limit])
        if request != _current_process_request():
            _on_server_info_received(response, version_client, request.endpoint)
            return
    _query_compiler_kinds(response, version_client, request.endpoint)


func _notify_restart(message: String) -> void:
    log_message.emit(message)
    just_clang_restart_required.emit(message)


func _query_compiler_kinds(response: Dictionary, version_client: GdccRpcClient, endpoint: Array) -> void:
    version_client.call_rpc("server.availableCCompilerKinds", {}).completed.connect(
            Callable(self, "_on_compiler_kinds_received").bind(version_client, endpoint, response), CONNECT_ONE_SHOT)


func _on_compiler_kinds_received(compilers: Dictionary, version_client: GdccRpcClient,
        endpoint: Array, response: Dictionary) -> void:
    version_client.queue_free()
    _version_busy = false
    if _report_busy.is_valid():
        _report_busy.call(-1)
    if not is_server_connected() \
            or endpoint != [_service.rpc_host(), _service.rpc_port()]:
        _version_endpoint.clear()
        server_version = "Not connected"
        available_c_compiler_kinds.clear()
        _compiler_warning = ""
        state_changed.emit()
        return
    _version_endpoint = endpoint
    if response["ok"] and response["result"] is Dictionary:
        var info: Dictionary = response["result"]
        server_version = str(info.get("version", "Unknown")) + " (" \
                + str(info.get("branch", "")) + " " + str(info.get("commit", "")) + ")"
    elif response["ok"]:
        server_version = "Unavailable: invalid server info"
    else:
        server_version = "Unavailable: " + str(response["error"]["message"])
    available_c_compiler_kinds.clear()
    _compiler_warning = ""
    if not compilers["ok"]:
        _compiler_warning = "Could not query compilation backends."
    elif not compilers["result"] is Array:
        _compiler_warning = "Invalid compilation backend response."
    else:
        for kind in compilers["result"]:
            if not kind is String or kind.is_empty() or kind == "AUTO":
                available_c_compiler_kinds.clear()
                _compiler_warning = "Invalid compilation backend response."
                break
            if kind not in available_c_compiler_kinds:
                available_c_compiler_kinds.append(kind)
    state_changed.emit()
