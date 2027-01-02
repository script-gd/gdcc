package gd.script.gdcc.rpc;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.sun.net.httpserver.HttpServer;
import gd.script.gdcc.EditorTestServer;
import gd.script.gdcc.api.API;
import gd.script.gdcc.api.ApiCompileTestSupport;
import gd.script.gdcc.api.CompileResult;
import gd.script.gdcc.api.CompileTaskSnapshot;
import gd.script.gdcc.api.task.CompileTaskHooks;
import gd.script.gdcc.backend.c.build.COptimizationLevel;
import gd.script.gdcc.backend.c.build.CProjectBuilder;
import gd.script.gdcc.backend.c.build.EngineTest;
import gd.script.gdcc.backend.c.build.GdextensionMetadataFile;
import gd.script.gdcc.backend.c.build.GodotGdextensionTestRunner;
import gd.script.gdcc.backend.c.build.GodotProjectFixture;
import gd.script.gdcc.backend.c.build.TargetPlatform;
import gd.script.gdcc.backend.c.build.WebCoroutineBudget;
import gd.script.gdcc.backend.c.build.ZigUtil;
import gd.script.gdcc.cli.GdccCommand;
import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Engine acceptance of the .gd3 editor integration, gated on JustClang +
/// `GODOT_BIN`. Unlike the bootstrap/probe tests (`-s` script mode), these cases run a real
/// headless EDITOR (`--headless --editor`), because the feature under test is editor
/// integration: the addon project copy is launched with both the real `gdcc` plugin and an
/// injected test-only driver plugin (`addons/gdcc_test_driver`, interpreted GDScript, never
/// shipped) enabled; the driver asserts and prints one `GD3_TEST_RESULT: ` summary line.
///
/// Cases:
/// - `language`: language registered as GD3; ResourceLoader load round-trip (source, language
///   identity, header parse); ResourceSaver round-trip; `_reload` from disk; worker-thread
///   `load_threaded_*` path (the loader thread-purity constraint); `_validate` answers valid; a
///   disable/enable cycle keeps the resident language instance identical.
/// - `launch`: cold start without a service auto-spawns `gdcc serve` via the configured
///   launch command (placeholders substituted by the launcher); disabling the plugin then
///   gracefully stops exactly that owned process (port closes).
/// - `launch_bad`: a launch command pointing at a nonexistent executable reports the error
///   and never crashes the editor (negative path). The failure report is platform-dependent
///   (Godot 4.5 `OS.create_process`): on Windows CreateProcessW rejects the executable
///   synchronously, the binding returns -1 and the launcher prints "OS.create_process
///   failed"; on Unix-likes fork() already succeeded, the child only fails at execvp()
///   (the engine prints "Could not create child process" and SIGKILLs it), so the launcher
///   instead reports the spawned process's early exit. Both paths are accepted; "no service
///   listening" and "editor alive" stay mandatory via the driver's step sequence.
/// - `launch_none`: no launch command and no service keeps the historical passive behavior —
///   connection fails, nothing is spawned (negative path).
///
/// Editor settings are user-global, so every case redirects the child process's config dirs
/// (`APPDATA` / `XDG_CONFIG_HOME` / `HOME`) into the case directory — the test never pollutes
/// the developer's real editor settings.
@Tag("editor_addon")
@EngineTest
class EditorAddonScriptLanguageEngineTest {
    private static final GodotVersion TARGET = GdScriptUnitTestCompileRunner.requireTestTarget();

    private static final Path ADDON_PROJECT_DIR = Path.of("src/editor_addon");
    @TempDir
    private static Path addonBuildRoot;
    @TempDir
    private Path caseRoot;
    private static final String RESULT_MARKER = "GD3_TEST_RESULT: ";
    /// Pure fallback so a broken driver still terminates the editor reasonably fast; healthy
    /// cases quit through the driver long before this frame count.
    private static final int QUIT_AFTER_FRAMES = 30000;
    private static final long PROCESS_TIMEOUT_MINUTES = 10;

    private static final Map<String, List<String>> EXPECTED_STEPS = Map.ofEntries(
            Map.entry("language", List.of(
                    "config", "language_registered", "language_identity", "load_roundtrip",
                    "script_icon", "language_menus", "script_icon_refresh", "language_menus_refresh",
                    "save_roundtrip", "save_bad_path", "reload_from_disk", "threaded_load",
                    "validate_valid_true", "create_script_valid", "template_default", "template_substitutions",
                    "template_identifier", "native_script_create", "header_scan_edges",
                    "disabled_safe", "disabled_language_menus", "reenabled_same_instance", "reenabled_language_menus")),
            Map.entry("launch", List.of(
                    "config", "configure", "relaunched", "server_up", "server_stopped_on_disable")),
            Map.entry("launch_replace", List.of("config", "configure", "relaunched", "server_up",
                    "replacement_ready", "previous_owner_policy", "server_stopped_on_disable", "previous_endpoint_after_disable")),
            Map.entry("launch_bad", List.of("config", "configure", "relaunched", "no_server_started", "editor_alive")),
            Map.entry("launch_none", List.of("config", "relaunched", "passive_no_server", "editor_alive")),
            // Reproduction of the manual-testing crash: the Create Resource dialog instantiates
            // a ClassDB GdccScript (no language setup) and pushes it to the inspector/editor.
            Map.entry("create_resource", List.of(
                    "config", "classdb_instantiate", "property_list", "save", "edit_resource",
                    "disabled_create_safe", "survived")),
            // LSP connection lifecycle (backoff retry across the editor-boot window
            // where the GDScript language server does not listen yet, then drop/reconnect
            // cycles — endpoint steering forces a disconnect, and a plugin disable/enable
            // cycle exercises stop/start re-handshake. Note: the server's runtime restart on
            // `use_thread` changes is driven by NOTIFICATION_EDITOR_SETTINGS_CHANGED, which
            // is emitted only by C++ UI flows and is not reachable from script, so an actual
            // server-side restart cannot be triggered by the driver.
            Map.entry("lsp_connect", List.of(
                    "config", "lsp_endpoint", "lsp_ready", "reconnect_drop",
                    "reconnect_attempts", "reconnect_recover", "plugin_cycle_reconnect",
                    "blocking_safe_after_cycle", "thread_reprobe_clears_flag", "survived")),
            // `_validate` diagnostic merge — degraded path, error/clean/warning
            // samples with exact line anchoring, non-BMP column accounting (R11), and the
            // uninstalled-service safe answer.
            Map.entry("lsp_validate", List.of(
                    "config", "lsp_endpoint_closed", "validate_degraded", "lsp_endpoint",
                    "lsp_ready", "validate_error", "validate_clean", "validate_warning",
                    "validate_cjk_columns", "disabled_validate_safe", "survived")),
            Map.entry("lsp_outline", List.of(
                    "config", "outline_mapping", "lsp_endpoint_closed", "outline_degraded",
                    "lsp_endpoint", "lsp_ready", "outline_functions", "outline_flag",
                    "outline_async_cache", "outline_stale", "outline_timeout", "outline_empty_cache",
                    "outline_non_threaded", "outline_eviction", "outline_error", "outline_empty", "editor_outline",
                    "outline_navigation", "outline_unsaved", "outline_reconnect", "outline_disabled", "survived")),
            // publishDiagnostics carry no version, so attribution must follow the
            // per-URI generation FIFO (g1 sent, g2 sent, then g1's notification must still
            // bind to g1); plus a blocking request/response round-trip.
            Map.entry("lsp_fifo", List.of(
                    "config", "lsp_endpoint", "lsp_ready", "fifo_open_change",
                    "fifo_g1_diagnostics", "fifo_g2_diagnostics", "fifo_timeout_realign",
                    "blocking_request", "survived")),
            // Runtime enable flips `use_thread` too late — the
            // server already started main-thread-polled and a programmatic set_setting
            // cannot restart it. The session must refuse inline waits (no 150ms
            // starvation per validate) while diagnostics still surface asynchronously.
            Map.entry("lsp_runtime_enable", List.of(
                    "config", "lsp_port_set", "editor_ready", "plugin_enabled", "lsp_ready",
                    "blocking_refused", "async_diagnostics_surface", "async_outline_surfaces", "survived")),
            // gdcc diagnostics channel — merge into `_validate` (path-extends
            // error + lowering warning/error pair), displayPath keying for same-basename
            // files, stale-visible retention across an edit and LSP-error suppression
            // negatives, fix-then-clear round, busy coordination, -32001 stale-module
            // rebuild, delete/rename reconciliation with server-side VFS proof, and the
            // ensure_server_hook outage path with recovery.
            Map.entry("gdcc_diag", List.of(
                    "config", "service_ready", "busy_probe_connected", "fixtures_written",
                    "analysis_ready", "validate_gdcc_error", "validate_lowering_pair",
                    "display_path_keying", "stale_version_still_visible",
                    "lsp_error_suppresses_gdcc", "fix_clears_after_round", "busy_drained",
                    "stale_module_rebuild", "delete_reconciles", "rename_reconciles",
                    "deletion_triggers_reanalysis", "delete_with_dirty_buffer",
                    "hook_invoked_on_outage", "hook_ok_ping_fail_capped",
                    "stale_hook_answer_dropped", "recovered_after_hook",
                    "hook_pending_uninstall_recovers", "survived")),
            // Build compiles an isolated snapshot, deploys it and enables the extension;
            // rebuilding replaces both the snapshot and live native behavior.
            Map.entry("library_merge", List.of("config", "publish_locations", "library_merge", "quiet_publication")),
            Map.entry("publish_short_write", List.of("config", "first_install", "short_write", "retry")),
            Map.entry("task_identity", List.of("config", "snapshot_mismatch", "deployment_mismatch", "queued_cancel",
                    "endpoint_roundtrip", "terminal_busy", "bounded_delete", "delete_error",
                    "failed_cancel_check", "stale_cancel_check", "real_restart")),
            Map.entry("platform_build", List.of("config", "platform_ready", "web_first_blocked", "invalid_descriptor_refused",
                    "native_entry_required", "native_file_required", "host_first", "indirect_references", "web_options", "web_budget_rejected",
                    "web_invalid_settings", "legacy_host", "web_deployed", "external_scan",
                    "web_backend_failure", "other_deployed", "host_reloaded", "deferred_cleanup", "cli_web", "plugin_after_cli", "cli_native",
                    "web_after_cli_native", "platform_diagnostics")),
            Map.entry("dock_compile", List.of(
                    "config", "service_ready", "fixture_written", "broken_fixture_removed",
                    "fixture_synced", "fixed_compile_identity", "unowned_copy_preserved",
                    "foreign_owner_preserved",
                    "build_target", "copy_created", "diag_alive_during_compile",
                    "compile_succeeded", "project_module_name", "library_deployed",
                    "extension_enabled", "extension_list_persisted", "invalid_deployment_preserves_build",
                    "invalid_metadata_preserves_build", "version_warning", "optimization_selection_replaces_current_target",
                    "fixture_resynced", "compile_failure_visible", "recompile_replaces_copy", "fixed_build_paths", "rebuilt_extension_enabled",
                    "diag_still_responsive", "server_build_paths_isolated", "compile_owner_released",
                    "new_session_reuses_identity", "no_scripts", "empty_module_idle", "excluded_scripts", "opened_exclusion",
                    "closed_exclusion", "created_disk", "rapid_disk", "mixed_editors", "unsaved", "saved",
                    "undo_save", "uploaded_buffer", "discard_uploaded", "discard_pending", "background_disk",
                    "poll_timeout", "delayed_cancel_rebuild", "survived")),
            Map.entry("build_toolbar", List.of(
                    "config", "shared_manager", "toolbar_position", "dock_layout", "dock_minimum_rows", "popup_first_open_size", "popup_reopen_size", "menu_focus",
                    "menu_contents", "saved_changes_marker", "save_failure_unchanged", "build_failure_status",
                    "relative_time_units", "relative_time_refresh", "server_version",
                    "backend_options", "platform_options", "platform_width", "warning_width", "platform_saved",
                    "native_dismissed", "native_reselected", "platform_invalid",
                    "backend_selection", "backend_unavailable", "backend_query_failure",
                    "version_endpoint_isolation", "backend_disconnected", "backend_reconnected",
                    "localization_chinese", "localization_tooltip", "localization_english_fallback",
                    "project_options", "output_clear", "shared_busy", "build_spinner", "save_during_build",
                    "spinner_pending_activation", "activation_failure_state", "spinner_idle",
                    "settings_navigation", "manual_server_settings", "editor_setup_menu", "settings_localization", "settings_locale_aliases", "settings_translation_restore", "settings_english_fallback",
                    "disabled_cleanup", "reenabled_shared_manager", "launch_command_migration",
                    "server_endpoint_migration", "server_settings_precedence")),
            // `_complete_code` — degraded answers (client not READY / no sentinel /
            // disabled service), white-box pins of the kind table and the insert-text
            // precedence (the server's emitted kind set is not controllable, so the mapping
            // contract is anchored directly), keyword + member completion through the real
            // GDScript LSP with the seven mandatory option keys, the CJK caret anchor (R11
            // residual: text follows the caret, so a UTF-16/byte miscount loses the member
            // context), a per-generation FIFO attribution check on a completion-synced URI
            // (the completion traffic's queued generations must not desync the diagnostic
            // binding), and a post-disable/enable `_validate` sanity check.
            Map.entry("lsp_completion", List.of(
                    "config", "lsp_endpoint_closed", "complete_degraded", "lsp_endpoint",
                    "lsp_ready", "kind_mapping", "insert_text_priority", "call_hint_mapping",
                    "complete_keywords", "complete_empty_context", "complete_member",
                    "complete_call_hint", "complete_cjk", "complete_no_sentinel",
                    "fifo_survives_completion", "complete_disabled_safe",
                    "validate_still_healthy", "survived")),
            // Diagnostic visibility — the signal-triggered revalidation after a
            // background merge (current-tab + version gated, popup-deferred, ordering-pinned
            // against the idle beat), the version-advance and same-version-remerge
            // positive/negative pair, the non-current-tab drop, the dock status area, and
            // endpoint single-sourcing with live retarget across a plugin toggle.
            Map.entry("legacy_target", List.of("config", "target_rejected", "target_recovered")),
            Map.entry("godot_target", List.of("config", "auto_target", "persisted_target", "old_api",
                    "analysis_switch", "new_api", "target_build", "create_switch", "unchanged_source",
                    "uninstall_after_switch", "survived")),
            Map.entry("diag_revalidate", List.of(
                    "config", "service_ready", "fixtures_written", "analysis_ready",
                    "editor_opened", "signal_revalidates", "same_version_remerge_quiet",
                    "new_version_same_diag_fires", "non_current_tab_dropped",
                    "popup_deferral", "endpoint_retarget_closed", "endpoint_retarget_recover",
                    "endpoint_persists_after_toggle", "status_area", "survived")),
            // Compile-time `_gdcc_get_metadata_<class>` readback through ClassDB
            // (incl. the nested class and the cache-isolation rule), the class_name erasure
            // admission matrix and rewrite/mapping shapes (whitebox), then end-to-end on a
            // per-case compiled fixture: no `hides a native class` pseudo-error, gdcc
            // diagnostics still flow after an edit, and an extension-reload decision flip
            // re-syncs + revalidates the current document.
            Map.entry("class_name_erasure", List.of(
                    "config", "service_ready", "lsp_ready", "metadata_readback",
                    "metadata_inner_and_cache", "admission_matrix", "rewrite_forms",
                    "analysis_ready", "validate_no_hides_error", "outline_erased", "editor_opened", "lookup_named_erased",
                    "decision_flip", "edit_shows_gdcc_not_hides",
                    "flip_to_no_erasure", "flip_back_to_erasure", "self_type_filter_matrix",
                    "self_type_error_filtered", "real_type_error_kept", "survived")),
            // LSP workspace mirror — project `.gd3` files reach the server's parse
            // cache only via client didOpen (its disk scan indexes `.gd` only). Anchors:
            // nothing is mirrored while the channel is down (negative), the initial replay
            // lands server-side (documentSymbol proof), an unsaved editor buffer wins over
            // disk text, disk-side edits refresh, deletion didCloses, `_validate` keeps its
            // bounded budget during a bulk sync, and a reconnect replays the whole set.
            Map.entry("lsp_workspace", List.of(
                    "config", "fixtures_written", "lsp_endpoint_closed", "mirror_waits_for_ready",
                    "lsp_endpoint", "lsp_ready", "mirror_initial_sync", "mirror_buffer_wins",
                    "mirror_disk_refresh", "mirror_delete_close", "mirror_tombstone_recreated",
                    "validate_budget_during_bulk", "mirror_reconnect_replay", "survived")),
            // `_lookup_code` — degraded answers for the negative paths (client not
            // READY, unknown symbol, disabled service), white-box pins of the hover/
            // definition payload mapping and the URI round-trip, then end-to-end through
            // the real GDScript LSP: same-file hover+definition (LOCAL_VARIABLE type,
            // 1-based location, no `script` key for same-file), cross-file definition via
            // the workspace mirror (`script` resource + provider path), the
            // code-point caret anchor (CJK before the sentinel), and the sentinel-less
            // whole-word fallback.
            Map.entry("lsp_lookup", List.of(
                    "config", "fixtures_written", "lsp_endpoint_closed", "lookup_degraded",
                    "lsp_endpoint", "lsp_ready", "lookup_whitebox", "lookup_markup",
                    "lookup_classification", "lookup_class_names", "lookup_local_method",
                    "lookup_cross_file", "lookup_class_name_gap", "lookup_cjk",
                    "lookup_unknown_symbol", "lookup_no_sentinel_fallback",
                    "lookup_disabled_safe", "survived")),
            // Sync exclusions: `gdcc/sync/excluded_globs` — the default set keeps the
            // addon's own .gd3 files out of the diagnostics module AND the LSP workspace
            // mirror, an excluded file OPEN in an editor tab is temporarily included
            // (admitted via notify, evicted after the tab closes), and a settings edit
            // reconciles live in BOTH directions (through the plugin's
            // ProjectSettings.settings_changed wiring — the driver never sends a manual
            // filesystem notify for those steps). The probe is mirrored on the LSP before
            // exclusion, so the exclude step also proves the mirror close path cannot
            // bounce close→sync forever (that loop would freeze the frame pump and starve
            // every poll below).
            Map.entry("sync_exclusions", List.of(
                    "config", "service_ready", "default_excludes_addon",
                    "excluded_open_tab_admitted", "excluded_open_kept_across_reconcile",
                    "excluded_simulated_admitted", "excluded_simulated_dropped",
                    "custom_file_synced", "probe_mirrored_lsp",
                    "settings_change_excludes", "mirror_closes_excluded",
                    "buffer_only_uploaded", "buffer_only_excluded", "buffer_only_reincluded",
                    "reinclude_resyncs", "recovery_setup", "recovery_excluded_kept",
                    "recovery_module_rebuilt", "recovery_reuploaded", "survived")),
            Map.entry("lookup_suspended", List.of(
                    "config", "service_ready", "lsp_ready", "lookup_helpers", "editor_opened",
                    "lookup_version_gate", "outline_keeps_path", "lookup_keeps_path", "save_on_original_path", "survived")),
            // `_auto_indent_code` — verbatim mirror of the 4.5 GDScript reference
            // algorithm (whitespace-stack nesting, blank/comment passthrough, the dedent
            // quirk, the from_line gate, the spaces-indent setting, and the pathological
            // from>to early break). Exact-output anchors computed by hand from the C++
            // reference; needs no LSP.
            Map.entry("auto_indent", List.of(
                    "config", "indent_tabs_basic", "indent_blank_comment_preserved",
                    "indent_dedent_stack_quirk", "indent_from_line_gate",
                    "indent_spaces_setting", "indent_inverted_range", "survived")),
            // `.gd3` syntax highlighting — the registered GDScript-parity
            // highlighter is auto-selected for a newly opened .gd3 tab (the ScriptEditor
            // language-name match), per-column colors track the editor theme settings across
            // annotations/type hints/members/strings/regions (incl. a cross-line string and
            // a comment marker), a settings rewrite re-colors live, and a plain .gd tab keeps
            // the native GDScript highlighter.
            Map.entry("syntax_highlighter", List.of(
                    "config", "fixture_written", "editor_opened", "highlighter_selected",
                    "member_scan", "colors_match", "settings_recolor",
                    "relay_keeps_settled_tab", "gd_untouched", "survived"))
    );

    /// Interpreted driver plugin (gdcc feature limits do not apply to it). Every mode records
    /// ordered steps; the Java side requires the exact expected sequence, all `ok`, so an
    /// early bail-out fails loudly instead of silently skipping assertions. The source exceeds
    /// the 64KB class-file limit for one string literal, so it is assembled from method
    /// results — method calls are not compile-time constant expressions, so javac emits a
    /// runtime concat instead of folding the parts back into a single oversized constant.
    private static final String DRIVER_PLUGIN = driverPluginCore() + driverPluginLifecycle() + driverPluginCompletion()
            + driverPluginRevalidate() + driverPluginTarget() + driverPluginBuildToolbar() + driverPluginBuild() + driverPluginClassMetadata() + driverPluginWorkspace()
            + driverPluginLookup() + driverPluginExclusions() + driverPluginSyntaxHighlighter() + driverPluginOutline();

    private static String driverPluginCore() {
        return """
                @tool
                extends EditorPlugin
                
                var _steps: Array = []
                var _config: Dictionary = {}
                
                func _enter_tree() -> void:
                    _run()
                
                func _step(step: String, ok: bool, detail: String = "") -> void:
                    _steps.append({"step": step, "ok": ok, "detail": detail})
                    print("GD3_TEST_STEP: " + step + " ok=" + str(ok) + (" " + detail if detail != "" else ""))
                
                func _finish() -> void:
                    print("GD3_TEST_RESULT: " + JSON.stringify({"steps": _steps}))
                    get_tree().quit()
                
                func _write_text_file(path: String, content: String) -> void:
                    var f := FileAccess.open(path, FileAccess.WRITE)
                    f.store_string(content)
                    f.close()
                
                func _find_gd3_language() -> ScriptLanguage:
                    var i := 0
                    while i < Engine.get_script_language_count():
                        var candidate: ScriptLanguage = Engine.get_script_language(i)
                        # `_get_name` is bound only on ScriptLanguageExtension (the GDVIRTUAL glue),
                        # not on the base ScriptLanguage — guard before calling or the loop dies on
                        # the engine's own GDScript language entry.
                        if candidate != null and candidate is ScriptLanguageExtension \\
                                and candidate._get_name() == "GD3":
                            return candidate
                        i += 1
                    return null
                
                func _service() -> Node:
                    return get_tree().root.get_node_or_null("GdccEditorService")
                
                func _script_language_menus_match(registered: bool) -> bool:
                    var found := 0
                    for dialog in get_tree().root.find_children("*", "ScriptCreateDialog", true, false):
                        for menu in dialog.find_children("*", "OptionButton", true, false):
                            if menu.item_count == 0 or menu.get_item_text(0) != "GDScript":
                                continue
                            found += 1
                            if menu.item_count != Engine.get_script_language_count():
                                return false
                            var gd3_count := 0
                            for index in range(menu.item_count):
                                if menu.get_item_text(index) == "GD3":
                                    gd3_count += 1
                                    if menu.is_item_disabled(index) != (Engine.get_version_info().hex <= 0x040600):
                                        return false
                            if gd3_count != (1 if registered else 0):
                                return false
                            var selected: int = menu.get_selected()
                            if selected < 0 or selected >= menu.item_count or menu.is_item_disabled(selected):
                                return false
                            if menu.get_item_text(selected) != "GDScript":
                                return false
                    return found > 1
                
                # Points the editor's GDScript language server AND our client at the test's free
                # port. Runs before the editor finishes booting, so the server (which starts
                # listening only after editor-ready) picks up the port; the service's
                # repeat-install contract writes the endpoint back into the LSP client.
                func _configure_lsp_port(port: int) -> bool:
                    var settings := EditorInterface.get_editor_settings()
                    settings.set_setting("network/language_server/remote_host", "127.0.0.1")
                    settings.set_setting("network/language_server/remote_port", port)
                    var service := _service()
                    if service == null:
                        return false
                    return service.install(EditorInterface, "127.0.0.1", port, "127.0.0.1", int(_config["passive_port"])) == OK
                
                # Steers ONLY the client endpoint (repeat install writes endpoints back); the
                # server's listen port is untouched. Used to aim the client at a closed port
                # for the degraded-path probe while the server still boots onto the real one.
                func _steer_lsp_client(port: int) -> bool:
                    var service := _service()
                    if service == null:
                        return false
                    return service.install(EditorInterface, "127.0.0.1", port, "127.0.0.1", int(_config["passive_port"])) == OK
                
                # `min_epoch` proves a fresh handshake happened (reconnect), not just a steady
                # READY state left over from before a server restart.
                func _wait_lsp_ready(timeout_sec: float, min_epoch: int = 1) -> bool:
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        var service := _service()
                        if service != null and service.is_lsp_ready():
                            var client = service.get_lsp_client()
                            if client != null and client.get_ready_epoch() >= min_epoch:
                                return true
                        await get_tree().process_frame
                    return false
                
                func _port_open(host: String, port: int) -> bool:
                    var peer := StreamPeerTCP.new()
                    if peer.connect_to_host(host, port) != OK:
                        return false
                    var open := false
                    var deadline := Time.get_ticks_msec() + 1500
                    while Time.get_ticks_msec() < deadline:
                        peer.poll()
                        var status := peer.get_status()
                        if status == StreamPeerTCP.STATUS_CONNECTED:
                            open = true
                            break
                        if status != StreamPeerTCP.STATUS_CONNECTING:
                            break
                        await get_tree().process_frame
                    peer.disconnect_from_host()
                    return open
                
                # Disabling the gdcc plugin runs its `_exit_tree`, whose last step shuts down a
                # spawned server; used by the launch mode so every exit path stops what it started.
                func _ensure_gdcc_disabled() -> void:
                    if EditorInterface.is_plugin_enabled("gdcc"):
                        EditorInterface.set_plugin_enabled("gdcc", false)
                        await get_tree().process_frame
                        await get_tree().process_frame
                
                func _run() -> void:
                    # Headless Godot 4.8 defaults to 64x64. Use an editor-sized viewport for hit testing.
                    get_tree().root.size = Vector2i(1440, 900)
                    # Let the editor settle; the gdcc plugin's `_enter_tree` already ran (plugin
                    # load order follows the enabled list, gdcc first).
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var config_file := FileAccess.open("res://gd3_test_config.json", FileAccess.READ)
                    if config_file == null:
                        _step("config", false, "missing gd3_test_config.json")
                        _finish()
                        return
                    var parsed: Variant = JSON.parse_string(config_file.get_as_text())
                    if typeof(parsed) != TYPE_DICTIONARY:
                        _step("config", false, "config is not a JSON object")
                        _finish()
                        return
                    _config = parsed
                    _step("config", true)
                    var mode := str(_config.get("mode", ""))
                    if mode in ["dock_compile", "godot_target", "platform_build"]:
                        # The harness is pathless so Godot's normal extension-membership script
                        # reload does not cancel it. All shipped addon scripts retain their paths.
                        get_script().resource_path = ""
                    if mode == "language":
                        await _run_language_mode()
                    elif mode == "launch" or mode == "launch_replace":
                        await _run_launch_mode()
                    elif mode == "launch_bad":
                        await _run_launch_bad_mode()
                    elif mode == "launch_none":
                        await _run_launch_none_mode()
                    elif mode == "create_resource":
                        await _run_create_resource_mode()
                    elif mode == "lsp_connect":
                        await _run_lsp_connect_mode()
                    elif mode == "lsp_validate":
                        await _run_lsp_validate_mode()
                    elif mode == "lsp_outline":
                        await _run_lsp_outline_mode()
                    elif mode == "lsp_fifo":
                        await _run_lsp_fifo_mode()
                    elif mode == "lsp_runtime_enable":
                        await _run_lsp_runtime_enable_mode()
                    elif mode == "gdcc_diag":
                        await _run_gdcc_diag_mode()
                    elif mode == "dock_compile":
                        await _run_dock_compile_mode()
                    elif mode == "library_merge":
                        await _run_library_merge()
                    elif mode == "publish_short_write":
                        await _run_publish_short_write()
                    elif mode == "task_identity":
                        await _run_task_identity()
                    elif mode == "platform_build":
                        await _run_platform_build()
                    elif mode == "build_toolbar":
                        await _run_build_toolbar_mode()
                    elif mode == "lsp_completion":
                        await _run_lsp_completion_mode()
                    elif mode == "godot_target":
                        await _run_target_mode()
                    elif mode == "legacy_target":
                        await _run_legacy_target_mode()
                    elif mode == "diag_revalidate":
                        await _run_diag_revalidate_mode()
                    elif mode == "class_name_erasure":
                        await _run_class_name_erasure_mode()
                    elif mode == "lsp_workspace":
                        await _run_lsp_workspace_mode()
                    elif mode == "lsp_lookup":
                        await _run_lsp_lookup_mode()
                    elif mode == "lookup_suspended":
                        await _run_lookup_suspended_mode()
                    elif mode == "sync_exclusions":
                        await _run_sync_exclusions_mode()
                    elif mode == "auto_indent":
                        _run_auto_indent_mode()
                    elif mode == "syntax_highlighter":
                        await _run_syntax_highlighter_mode()
                    else:
                        _step("mode", false, "unknown mode " + mode)
                    _finish()
                
                func _run_language_mode() -> void:
                    var lang := _find_gd3_language()
                    _step("language_registered", lang != null)
                    if lang == null:
                        return
                    var identity_ok: bool = lang._get_extension() == "gd3" and lang._get_type() == "GdccScript"
                    var recognized: PackedStringArray = lang._get_recognized_extensions()
                    identity_ok = identity_ok and recognized.size() == 1 and recognized[0] == "gd3"
                    _step("language_identity", identity_ok, str(recognized))
                
                    var sample_path := "res://gd3_phase1_sample.gd3"
                    var source := "@tool\\nclass_name Gd3Phase1Sample\\nextends RefCounted\\n"
                    _write_text_file(sample_path, source)
                    var res: Resource = ResourceLoader.load(sample_path)
                    var load_ok: bool = res != null
                    if load_ok:
                        load_ok = load_ok and res._get_language() == lang
                        load_ok = load_ok and res._get_source_code() == source
                        load_ok = load_ok and res._is_valid()
                        load_ok = load_ok and res._get_global_name() == &"Gd3Phase1Sample"
                        load_ok = load_ok and res._get_instance_base_type() == &"RefCounted"
                        load_ok = load_ok and not res._can_instantiate()
                        load_ok = load_ok and res._get_class_icon_path() == "res://addons/gdcc/gdcc_script.svg"
                    _step("load_roundtrip", load_ok)
                    if not load_ok:
                        return
                    var icon_theme := EditorInterface.get_editor_theme()
                    var icon_ok := icon_theme.has_icon("GdccScript", "EditorIcons")
                    var script_icon := icon_theme.get_icon("GdccScript", "EditorIcons")
                    icon_ok = icon_ok and script_icon.get_size() == Vector2(16, 16)
                    var icon_image := script_icon.get_image()
                    var has_visible_pixel := false
                    for y in range(icon_image.get_height()):
                        for x in range(icon_image.get_width()):
                            var pixel := icon_image.get_pixel(x, y)
                            has_visible_pixel = has_visible_pixel or pixel.a > 0.0
                            icon_ok = icon_ok and is_equal_approx(pixel.r, pixel.g) and is_equal_approx(pixel.g, pixel.b)
                    _step("script_icon", icon_ok and has_visible_pixel)
                    _step("language_menus", _script_language_menus_match(true))
                    # Also cover dialogs created after the language has already registered.
                    var late_dialog: ScriptCreateDialog = ClassDB.instantiate("ScriptCreateDialog")
                    get_tree().root.add_child(late_dialog)
                    icon_theme.clear_icon("GdccScript", "EditorIcons")
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("script_icon_refresh", EditorInterface.get_editor_theme().get_icon("GdccScript", "EditorIcons") == script_icon)
                    _step("language_menus_refresh", _script_language_menus_match(true))
                
                    var updated := source + "\\n# edited in memory\\n"
                    res._set_source_code(updated)
                    var save_err := ResourceSaver.save(res, sample_path, 0)
                    var save_ok: bool = save_err == OK and FileAccess.get_file_as_string(sample_path) == updated
                    _step("save_roundtrip", save_ok, "err=" + str(save_err))
                
                    # Negative: saving into a nonexistent directory must surface an error, never a
                    # false OK (the saver reports write/open failures through its Error return).
                    var bad_save_err: int = ResourceSaver.save(res, "res://no_such_dir/deep/probe.gd3", 0)
                    _step("save_bad_path", bad_save_err != OK, "err=" + str(bad_save_err))
                
                    var on_disk := source + "\\n# external edit\\n"
                    _write_text_file(sample_path, on_disk)
                    var reload_err: int = res._reload(false)
                    _step("reload_from_disk", reload_err == OK and res._get_source_code() == on_disk,
                            "err=" + str(reload_err))
                
                    # Worker-thread load path: `_load` must be a pure load (no service/cache/Node
                    # access), otherwise this races or deadlocks.
                    var threaded_path := "res://gd3_phase1_threaded.gd3"
                    _write_text_file(threaded_path, source)
                    var threaded_ok := ResourceLoader.load_threaded_request(threaded_path, "", false, 1) == OK
                    if threaded_ok:
                        var deadline := Time.get_ticks_msec() + 30000
                        var status := ResourceLoader.load_threaded_get_status(threaded_path, [])
                        while status == ResourceLoader.THREAD_LOAD_IN_PROGRESS and Time.get_ticks_msec() < deadline:
                            await get_tree().process_frame
                            status = ResourceLoader.load_threaded_get_status(threaded_path, [])
                        threaded_ok = status == ResourceLoader.THREAD_LOAD_LOADED
                        if threaded_ok:
                            var threaded_res: Resource = ResourceLoader.load_threaded_get(threaded_path)
                            threaded_ok = threaded_res != null and threaded_res._get_source_code() == source
                    _step("threaded_load", threaded_ok)
                
                    var validation: Dictionary = lang._validate("extends RefCounted\\n", sample_path, true, true, true, true)
                    _step("validate_valid_true", validation.get("valid", false) == true, str(validation))
                
                    # The editor's create-then-edit path: a fresh script carrying source is valid.
                    var fresh: Variant = lang._create_script()
                    var create_ok: bool = fresh != null
                    if create_ok:
                        fresh._set_source_code("extends RefCounted\\n")
                        create_ok = fresh._is_valid() \\
                                and fresh._get_source_code() == "extends RefCounted\\n" \\
                                and not fresh._can_instantiate() \\
                                and fresh._get_language() == lang
                    _step("create_script_valid", create_ok)
                
                    var default_script: Script = lang._make_template("", "template_default_probe", "Node")
                    var default_ok: bool = default_script != null and default_script is GdccScript
                    if default_ok:
                        default_ok = default_script._get_language() == lang and default_script._is_valid() \\
                                and default_script._get_source_code() == "class_name TemplateDefaultProbe\\nextends Node\\n" \\
                                and default_script._get_instance_base_type() == &"Node" \\
                                and default_script._get_global_name() == &"TemplateDefaultProbe"
                        var template_path := "res://template_default_probe.gd3"
                        default_ok = default_ok and ResourceSaver.save(default_script, template_path) == OK \\
                                and FileAccess.get_file_as_string(template_path) == "class_name TemplateDefaultProbe\\nextends Node\\n"
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(template_path))
                    _step("template_default", default_ok)
                    var editor_settings := EditorInterface.get_editor_settings()
                    var saved_indent_type: int = editor_settings.get_setting("text_editor/behavior/indent/type")
                    var saved_indent_size: int = editor_settings.get_setting("text_editor/behavior/indent/size")
                    editor_settings.set_setting("text_editor/behavior/indent/type", 1)
                    editor_settings.set_setting("text_editor/behavior/indent/size", 2)
                    var template := "class_name _CLASS_\\nextends _BASE_\\n\\nvar _CLASS_SNAKE_CASE_: int = 1\\n\\nfunc value() -> int:\\n_TS_return _CLASS_SNAKE_CASE_\\n"
                    var template_script: Script = lang._make_template(template, "template_probe", "Node3D")
                    editor_settings.set_setting("text_editor/behavior/indent/type", saved_indent_type)
                    editor_settings.set_setting("text_editor/behavior/indent/size", saved_indent_size)
                    var template_ok: bool = template_script != null and template_script is GdccScript
                    if template_ok:
                        template_ok = template_script != default_script and template_script._get_language() == lang \\
                                and template_script._get_source_code() == "class_name TemplateProbe\\nextends Node3D\\n\\nvar template_probe: int = 1\\n\\nfunc value() -> int:\\n  return template_probe\\n" \\
                                and template_script._get_instance_base_type() == &"Node3D" \\
                                and template_script._get_global_name() == &"TemplateProbe" \\
                                and template_script._is_valid()
                    _step("template_substitutions", template_ok)
                    var identifier_script: Script = lang._make_template("class_name _CLASS_\\nextends _BASE_\\n\\nvar _CLASS_SNAKE_CASE_: int = 1\\n", "9 bad!", "Node")
                    var identifier_ok: bool = identifier_script != null and identifier_script is GdccScript
                    if identifier_ok:
                        identifier_ok = identifier_script._get_source_code() == "class_name _9Bad_\\nextends Node\\n\\nvar _9_bad_: int = 1\\n" \\
                                and identifier_script._get_global_name() == &"_9Bad_"
                    _step("template_identifier", identifier_ok)
                    # Exercise the real native handler, not just the exposed virtual method.
                    var native_ok := true
                    if Engine.get_version_info().hex > 0x040600:
                        var native_path := "res://native_create_probe.gd3"
                        var created: Array[Script] = []
                        late_dialog.script_created.connect(func(script: Script) -> void: created.append(script))
                        late_dialog.config("Node", native_path, false, false)
                        var selected_gd3 := false
                        for menu in late_dialog.find_children("*", "OptionButton", true, false):
                            if menu.item_count == 0 or menu.get_item_text(0) != "GDScript":
                                continue
                            for index in range(menu.item_count):
                                if menu.get_item_text(index) == "GD3" and not menu.is_item_disabled(index):
                                    menu.select(index)
                                    menu.item_selected.emit(index)
                                    selected_gd3 = true
                        late_dialog.popup_centered()
                        await get_tree().process_frame
                        await get_tree().process_frame
                        native_ok = selected_gd3 and not late_dialog.get_ok_button().disabled
                        if native_ok:
                            late_dialog.get_ok_button().pressed.emit()
                            native_ok = created.size() == 1 and FileAccess.file_exists(native_path)
                        if native_ok:
                            var native_script: Script = created[0]
                            native_ok = native_script is GdccScript and native_script._get_language() == lang \\
                                    and native_script.get_path() == native_path \\
                                    and native_script._get_source_code() == "class_name NativeCreateProbe\\nextends Node\\n" \\
                                    and native_script._get_global_name() == &"NativeCreateProbe" \\
                                    and FileAccess.get_file_as_string(native_path) == "class_name NativeCreateProbe\\nextends Node\\n"
                        late_dialog.hide()
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(native_path))
                    _step("native_script_create", native_ok)
                    # Header scan edges: tab separators and an indented (inner-scope / invalid)
                    # `extends` line must not perturb the top-level header.
                    var edge_path := "res://gd3_phase1_edges.gd3"
                    _write_text_file(edge_path, "@tool\\nclass_name\\tGd3Phase1Edges\\nextends\\tRefCounted\\n    extends Node\\n")
                    var edge_res: Resource = ResourceLoader.load(edge_path, "", 0)
                    var edge_ok: bool = edge_res != null \\
                            and edge_res._get_global_name() == &"Gd3Phase1Edges" \\
                            and edge_res._get_instance_base_type() == &"RefCounted"
                    if edge_res != null:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(edge_path))
                    # Same-line `class_name X extends Y` with mixed tab/space separators.
                    var mixed_path := "res://gd3_phase1_mixed.gd3"
                    _write_text_file(mixed_path, "@tool\\nclass_name\\tGd3Phase1Mixed\\textends Node\\n")
                    var mixed_res: Resource = ResourceLoader.load(mixed_path, "", 0)
                    edge_ok = edge_ok and mixed_res != null \\
                            and mixed_res._get_global_name() == &"Gd3Phase1Mixed" \\
                            and mixed_res._get_instance_base_type() == &"Node"
                    if mixed_res != null:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(mixed_path))
                    _step("header_scan_edges", edge_ok)
                    # Disable with the loaded script alive: the language unregisters, but the
                    # resident instance must stay valid and keep answering `_validate`.
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var gone := _find_gd3_language() == null
                    var still_valid: bool = res._get_language() == lang \\
                            and lang._validate("extends RefCounted\\n", sample_path, true, true, true, true).get("valid", false) == true
                    _step("disabled_safe", gone and still_valid and not EditorInterface.get_editor_theme().has_icon("GdccScript", "EditorIcons"))
                    late_dialog.config("Node", "res://language_menu_probe.gd", false, false)
                    _step("disabled_language_menus", _script_language_menus_match(false))
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var relang := _find_gd3_language()
                    _step("reenabled_same_instance", relang != null and relang == lang
                            and EditorInterface.get_editor_theme().has_icon("GdccScript", "EditorIcons")
                            and EditorInterface.get_editor_theme().get_icon("GdccScript", "EditorIcons").get_size() == Vector2(16, 16))
                    _step("reenabled_language_menus", _script_language_menus_match(true))
                    late_dialog.free()
                
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(sample_path))
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(threaded_path))
                """;
    }

    private static String driverPluginLifecycle() {
        return """
                
                func _run_launch_mode() -> void:
                    var port := int(_config["port"])
                    # The project settings drive which port the launcher targets; steering them
                    # to the test's free port keeps the case hermetic (a real service on the
                    # default port would otherwise be adopted as an external server and break
                    # the spawn assertions).
                    ProjectSettings.set_setting("gdcc/compilation_server/host", "127.0.0.1")
                    ProjectSettings.set_setting("gdcc/compilation_server/port", port)
                    var launch_command := str(_config["launch_command"]).replace("{editor_pid}", str(OS.get_process_id()))
                    ProjectSettings.set_setting("gdcc/compilation_server/launch_command", launch_command)
                    _step("configure", true)
                    # Re-enable so the plugin startup path runs with the command configured; the
                    # dock's auto-setup consults the launcher, which spawns the service.
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    _step("relaunched", true)
                    var client := GdccRpcClient.new()
                    add_child(client)
                    client.host = "127.0.0.1"
                    client.port = port
                    var up := false
                    var deadline := Time.get_ticks_msec() + 45000
                    while Time.get_ticks_msec() < deadline and not up:
                        var pong: Dictionary = await client.ping().completed
                        up = pong.get("ok", false) and str(pong.get("result", "")) == "pong"
                        if not up:
                            await get_tree().create_timer(0.5).timeout
                    _step("server_up", up)
                    if not up:
                        await _ensure_gdcc_disabled()
                        return
                    var previous_port := port
                    if str(_config.get("mode", "")) == "launch_replace":
                        var manager: Node = _find_gdcc_dock()._manager
                        var launcher: Node = manager.get_parent().get("_launcher")
                        var old_record: Dictionary = launcher._find_spawned("127.0.0.1", port)
                        var ready_deadline := Time.get_ticks_msec() + 15000
                        while (not manager.is_server_connected() or not manager.can_start_action()) and Time.get_ticks_msec() < ready_deadline:
                            await get_tree().process_frame
                        var was_connected: bool = manager.is_server_connected()
                        var reservation := TCPServer.new()
                        reservation.listen(0, "127.0.0.1")
                        port = reservation.get_local_port()
                        ProjectSettings.set_setting("gdcc/compilation_server/port", port)
                        ProjectSettings.set_setting("gdcc/compilation_server/launch_command",
                                launch_command.replace(" -cp ", " -Dgdcc.setup.replacement=true -cp "))
                        reservation.stop()
                        var restart_error: int = await manager.restart_server(["127.0.0.1", previous_port])
                        ready_deadline = Time.get_ticks_msec() + 15000
                        while not manager.is_server_connected() and Time.get_ticks_msec() < ready_deadline:
                            await get_tree().process_frame
                        client.port = port
                        var pong: Dictionary = await client.ping().completed
                        var new_record: Dictionary = launcher._find_spawned("127.0.0.1", port)
                        _step("replacement_ready", was_connected and restart_error == OK and manager.is_server_connected()
                                and pong.get("ok", false) and not new_record.is_empty()
                                and new_record.get("pid", -1) != old_record.get("pid", -1)
                                and manager.server_endpoint() == ["127.0.0.1", port], str(new_record))
                        var external := bool(_config.get("external", false))
                        ready_deadline = Time.get_ticks_msec() + 15000
                        while not external and await _port_open("127.0.0.1", previous_port) and Time.get_ticks_msec() < ready_deadline:
                            await get_tree().process_frame
                        _step("previous_owner_policy", (await _port_open("127.0.0.1", previous_port)) == external
                                and launcher._find_spawned("127.0.0.1", previous_port).is_empty())
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    var down := false
                    var down_deadline := Time.get_ticks_msec() + 45000
                    while Time.get_ticks_msec() < down_deadline and not down:
                        down = not await _port_open("127.0.0.1", port)
                        if not down:
                            await get_tree().create_timer(0.5).timeout
                    _step("server_stopped_on_disable", down)
                    if str(_config.get("mode", "")) == "launch_replace":
                        _step("previous_endpoint_after_disable", (await _port_open("127.0.0.1", previous_port)) == bool(_config.get("external", false)))
                    client.queue_free()
                
                func _run_launch_bad_mode() -> void:
                    TranslationServer.set_locale("en")
                    var port := int(_config["port"])
                    ProjectSettings.set_setting("gdcc/compilation_server/host", "127.0.0.1")
                    ProjectSettings.set_setting("gdcc/compilation_server/port", port)
                    ProjectSettings.set_setting("gdcc/compilation_server/launch_command", str(_config["launch_command"]))
                    _step("configure", true)
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    _step("relaunched", true)
                    # Give the launcher a moment to attempt the spawn and report the failure; the
                    # launcher's own log line is asserted from the Java side. Which line appears
                    # is platform-dependent: Windows refuses the spawn synchronously
                    # ("OS.create_process failed"), while on Unix-likes fork() succeeds and the
                    # child dies in execvp() (engine: "Could not create child process"), so the
                    # launcher reports the early exit ("exited before accepting connections").
                    await get_tree().create_timer(3.0).timeout
                    var open := await _port_open("127.0.0.1", port)
                    _step("no_server_started", not open)
                    _step("editor_alive", true)
                
                func _run_launch_none_mode() -> void:
                    var port := int(_config["port"])
                    ProjectSettings.set_setting("gdcc/compilation_server/host", "127.0.0.1")
                    ProjectSettings.set_setting("gdcc/compilation_server/port", port)
                    ProjectSettings.set_setting("gdcc/compilation_server/launch_command", "")
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    _step("relaunched", true)
                    await get_tree().create_timer(2.0).timeout
                    var open := await _port_open("127.0.0.1", port)
                    _step("passive_no_server", not open)
                    _step("editor_alive", true)
                
                # Mimics the Create Resource dialog path (create_dialog.cpp ->
                # InspectorDock::_resource_created): ClassDB instantiation of the script class
                # WITHOUT the language factory (so `setup()` never ran and `_language` is null),
                # object property enumeration, a save, and pushing the resource to the editor.
                func _run_create_resource_mode() -> void:
                    var res: Resource = ClassDB.instantiate("GdccScript") as Resource
                    _step("classdb_instantiate", res != null)
                    if res == null:
                        return
                    # EditorData::instantiate_object_properties enumerates the property list.
                    var props: Array = res.get_property_list()
                    _step("property_list", props.size() > 0, "props=" + str(props.size()))
                    var probe_path := "res://gd3_create_dialog_probe.gd3"
                    var save_err: int = ResourceSaver.save(res, probe_path, 0)
                    _step("save", save_err == OK, "err=" + str(save_err))
                    # InspectorDock pushes the new resource into the editor (inspector + script
                    # editor paths); the debugger-active editor also queries the language early.
                    EditorInterface.edit_resource(res)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("edit_resource", true)
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(probe_path))
                    # Disabled state: the language is unregistered, but the resident instance must
                    # still answer `_get_language` so editor paths never see null.
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var res2: Resource = ClassDB.instantiate("GdccScript") as Resource
                    var lang_ok := false
                    if res2 != null:
                        EditorInterface.edit_resource(res2)
                        await get_tree().process_frame
                        await get_tree().process_frame
                        var lang2: ScriptLanguage = res2._get_language()
                        lang_ok = lang2 != null and lang2._get_name() == "GD3"
                    _step("disabled_create_safe", lang_ok)
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("survived", true)
                
                # LSP connection lifecycle: the plugin loads long before the GDScript language
                # server starts listening (editor-ready), so the client's capped backoff retry
                # must absorb the startup window. Reconnect resilience is then exercised via an
                # endpoint-steering drop and a plugin disable/enable cycle; a server-side restart
                # triggered by settings changes cannot be driven from script (the engine reacts
                # only to NOTIFICATION_EDITOR_SETTINGS_CHANGED, emitted by C++ UI flows).
                func _run_lsp_connect_mode() -> void:
                    var port := int(_config["lsp_port"])
                    var closed_port := int(_config["closed_port"])
                    _step("lsp_endpoint", _configure_lsp_port(port))
                    var service := _service()
                    if service == null:
                        _step("lsp_ready", false, "no GdccEditorService")
                        return
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                    var epoch: int = service.get_lsp_client().get_ready_epoch()
                    # Forced drop: steering the client at a closed port severs the READY link.
                    _steer_lsp_client(closed_port)
                    var dropped := false
                    var drop_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < drop_deadline and not dropped:
                        dropped = not service.is_lsp_ready()
                        await get_tree().process_frame
                    _step("reconnect_drop", dropped)
                    # Prove the backoff actually retried the dead endpoint: wait for a real
                    # connect failure to be recorded ("endpoint changed" from the steering
                    # disconnect itself does not count).
                    var saw_retry_failure := false
                    var retry_deadline := Time.get_ticks_msec() + 8000
                    while Time.get_ticks_msec() < retry_deadline and not saw_retry_failure:
                        saw_retry_failure = service.get_lsp_client().get_last_error().begins_with("connect")
                        await get_tree().process_frame
                    _step("reconnect_attempts", saw_retry_failure, service.get_lsp_client().get_last_error())
                    # Back to the real endpoint: backoff must redial and re-handshake.
                    _steer_lsp_client(port)
                    _step("reconnect_recover", await _wait_lsp_ready(45.0, epoch + 1))
                    var epoch2: int = service.get_lsp_client().get_ready_epoch()
                    # Plugin disable/enable: uninstall stops the client, install restarts it —
                    # a full reconnect through the production lifecycle path.
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    _step("plugin_cycle_reconnect", await _wait_lsp_ready(45.0, epoch2 + 1))
                    # Thread mode was primed at boot (server not yet listening when the plugin
                    # flipped the setting), so a disable/enable cycle must NOT mislatch the
                    # session blocking-unsafe — inline waits keep working against the threaded
                    # server.
                    _step("blocking_safe_after_cycle",
                            service.lsp_sync_and_wait("res://gd3_probe_cycle.gd3", "extends Node\\n", 5000))
                    # Behavioral re-probe: a manually raised unsafe flag on a genuinely threaded
                    # server must be cleared by a successful bounded probe (a main-thread-polled
                    # server cannot answer inline waits — it gets no frames while we spin).
                    service.lsp_blocking_unsafe = true
                    var reprobe_ok: bool = service.lsp_sync_and_wait("res://gd3_probe_cycle.gd3", "extends Node\\n", 5000)
                    _step("thread_reprobe_clears_flag", reprobe_ok and not service.lsp_blocking_unsafe,
                            "flag=" + str(service.lsp_blocking_unsafe))
                    _step("survived", true)
                
                # `_validate` diagnostic merge (sync/wait plus degrade shapes). Retried
                # calls absorb a slow first publish; assertions always run on the final content.
                func _run_lsp_validate_mode() -> void:
                    var lang := _find_gd3_language()
                    if lang == null:
                        _step("lsp_endpoint_closed", false, "GD3 language not registered")
                        return
                    # The server's eventual listen port must land in EditorSettings BEFORE the
                    # server starts (editor-ready); only the client is steered to a closed port
                    # for the degraded probe, where `_validate` must answer the safe shape.
                    var port := int(_config["lsp_port"])
                    var closed_port := int(_config["closed_port"])
                    _step("lsp_endpoint_closed", _configure_lsp_port(port) and _steer_lsp_client(closed_port))
                    await get_tree().create_timer(0.5).timeout
                    var deg_path := "res://gd3_lsp_error.gd3"
                    var deg: Dictionary = lang._validate("extends Node\\nfunc broken( -> void:\\n    pass\\n", deg_path, true, true, true, true)
                    var deg_errors: Array = deg.get("errors", [])
                    _step("validate_degraded", deg.get("valid", false) == true and deg_errors.is_empty(), str(deg))
                
                    _step("lsp_endpoint", _steer_lsp_client(port))
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                
                    var err_path := "res://gd3_lsp_error.gd3"
                    var err_source := "extends Node\\n\\nfunc broken( -> void:\\n    pass\\n"
                    _write_text_file(err_path, err_source)
                    var error_result := await _validate_until_errors(lang, err_source, err_path)
                    var err_errors: Array = error_result.get("errors", [])
                    var err_ok: bool = error_result.get("valid", true) == false and not err_errors.is_empty()
                    var first_line := -1
                    for e in err_errors:
                        if not (e is Dictionary):
                            err_ok = false
                            continue
                        # Every error must carry the current file's res:// path, otherwise the
                        # editor would file it under "dependency script errors".
                        if str(e.get("path", "")) != err_path \\
                                or not e.has("line") or not e.has("column") or not e.has("message"):
                            err_ok = false
                    if not err_errors.is_empty():
                        first_line = int(err_errors[0].get("line", -1))
                    # The unclosed parameter list reports "Expected ')'..." at the `->` (line 3).
                    _step("validate_error", err_ok and first_line == 3, str(error_result))
                
                    var clean_path := "res://gd3_lsp_clean.gd3"
                    var clean_source := "extends Node\\n\\nfunc get_value() -> int:\\n    return 1\\n"
                    _write_text_file(clean_path, clean_source)
                    # Anchor "the server actually parsed THIS generation": only a successful
                    # bounded wait proves the diagnostics below are fresh — an empty cache read
                    # before the first publish would otherwise look identical to "clean".
                    var clean_service := _service()
                    var clean_synced: bool = clean_service.lsp_sync_and_wait(clean_path, clean_source, 15000)
                    var clean_result: Dictionary = lang._validate(clean_source, clean_path, true, true, true, true)
                    var clean_errors: Array = clean_result.get("errors", [])
                    _step("validate_clean", clean_synced and clean_result.get("valid", false) == true and clean_errors.is_empty(),
                            "synced=" + str(clean_synced) + " " + str(clean_result))
                
                    var warn_path := "res://gd3_lsp_warn.gd3"
                    var warn_source := "extends Node\\n\\nfunc f() -> void:\\n    var unused = 1\\n"
                    _write_text_file(warn_path, warn_source)
                    var warn_result := await _validate_until_warnings(lang, warn_source, warn_path)
                    var warns: Array = warn_result.get("warnings", [])
                    var warn_ok := not warns.is_empty()
                    warn_ok = warn_ok and warn_result.get("valid", false) == true
                    if not warns.is_empty():
                        var w: Dictionary = warns[0]
                        # Missing keys are silently dropped by the engine — pin all five down.
                        for key in ["start_line", "end_line", "code", "string_code", "message"]:
                            if not w.has(key):
                                warn_ok = false
                        warn_ok = warn_ok and int(w.get("start_line", -1)) == 4 \\
                                and int(w.get("end_line", -1)) == 4 \\
                                and int(w.get("code", -1)) == 0 \\
                                and str(w.get("string_code", "")) == "GDSCRIPT_LSP"
                    _step("validate_warning", warn_ok, str(warn_result))
                
                    # Godot 4.5/4.6 anchor errors at the first non-whitespace character.
                    # In 4.7, PR #114185 reports the real token column; raw string offsets
                    # still count code points, so the quote after the emoji is column 19,
                    # not UTF-16 column 20 or UTF-8 byte column 22.
                    var cjk_path := "res://gd3_lsp_cjk.gd3"
                    var cjk_source := "extends Node\\nfunc f() -> void:\\n    var s = \\"🙂\\" + \\"abc\\n"
                    _write_text_file(cjk_path, cjk_source)
                    var cjk_result := await _validate_until_errors(lang, cjk_source, cjk_path)
                    var cjk_errors: Array = cjk_result.get("errors", [])
                    var cjk_ok := false
                    var cjk_detail := str(cjk_errors)
                    var cjk_column := 19 if Engine.get_version_info().hex >= 0x040700 else 5
                    for e in cjk_errors:
                        if e is Dictionary and str(e.get("message", "")).contains("Unterminated string"):
                            cjk_detail = str(e)
                            cjk_ok = int(e.get("line", -1)) == 3 and int(e.get("column", -1)) == cjk_column
                    _step("validate_cjk_columns", cjk_ok, cjk_detail)
                
                    for p in [err_path, clean_path, warn_path, cjk_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                
                    # Disabled state: the service is UNINSTALLED and the resident language must
                    # still answer the safe valid:true shape (UNINSTALLED entry-point contract).
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var resident: ScriptLanguage = _service().get_language_instance()
                    var dis: Dictionary = resident._validate("extends Node\\n", "res://x.gd3", true, true, true, true)
                    var dis_errors: Array = dis.get("errors", [])
                    _step("disabled_validate_safe", dis.get("valid", false) == true and dis_errors.is_empty(), str(dis))
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("survived", true)
                
                # Diagnostics carry no version field, so attribution must follow the per-URI
                # generation FIFO: g1 and g2 are sent back-to-back, then g1's notification must
                # still bind to g1 (v1's error), not to whichever text is newest.
                func _run_lsp_fifo_mode() -> void:
                    var port := int(_config["lsp_port"])
                    _step("lsp_endpoint", _configure_lsp_port(port))
                    if not await _wait_lsp_ready(45.0):
                        _step("lsp_ready", false, "timeout")
                        return
                    _step("lsp_ready", true)
                    var lsp = _service().get_lsp_client()
                    var uri: String = lsp.path_to_uri(ProjectSettings.globalize_path("res://gd3_lsp_fifo.gd3"))
                    var v1 := "extends Node\\nvar x = = 1\\n"
                    var v2 := "extends Node\\nvar x = 1\\n"
                    var g1: int = lsp.open_document(uri, v1)
                    var g2: int = lsp.change_document(uri, v2)
                    _step("fifo_open_change", g1 > 0 and g2 == g1 + 1, "g1=" + str(g1) + " g2=" + str(g2))
                    # Both notifications may arrive batched in one read; attribution is proven
                    # through the retained per-generation bindings, not the latest cache.
                    var got1: bool = lsp.wait_diagnostics(uri, g1, 15000)
                    var d1: Array = lsp.get_diagnostics_for_generation(uri, g1)
                    var g1_ok: bool = got1 and lsp.has_diagnostics_for_generation(uri, g1)
                    if g1_ok:
                        var has_line2_error := false
                        for d in d1:
                            if d is Dictionary and int(d.get("severity", 0)) == 1:
                                var r: Dictionary = d.get("range", {})
                                var s: Dictionary = r.get("start", {})
                                if int(s.get("line", -1)) == 1:
                                    has_line2_error = true
                        g1_ok = has_line2_error
                    _step("fifo_g1_diagnostics", g1_ok, str(d1))
                    var got2: bool = lsp.wait_diagnostics(uri, g2, 15000)
                    var d2: Array = lsp.get_diagnostics_for_generation(uri, g2)
                    var g2_ok: bool = got2 and lsp.has_diagnostics_for_generation(uri, g2)
                    if g2_ok:
                        for d in d2:
                            if d is Dictionary and int(d.get("severity", 0)) == 1:
                                g2_ok = false
                        # The latest cache must hold g2's (empty) diagnostics once both landed.
                        if not lsp.get_diagnostics(uri).is_empty():
                            g2_ok = false
                    _step("fifo_g2_diagnostics", g2_ok, str(d2))
                    # Regression (review): a timed-out wait must NOT clear the pending queue —
                    # clearing would let the late g3 answer bind to the next generation sent
                    # after the clear. Forced zero-budget timeout; the FIFO must self-realign:
                    # late v3 → g3 (error), v4 → g4 (clean), never crossed.
                    var v3 := "extends Node\\nvar y = = 2\\n"
                    var v4 := "extends Node\\nvar y = 2\\n"
                    var g3: int = lsp.change_document(uri, v3)
                    lsp.wait_diagnostics(uri, g3, 0)
                    var g4: int = lsp.change_document(uri, v4)
                    var got4: bool = lsp.wait_diagnostics(uri, g4, 15000)
                    var realign_ok: bool = got4 \\
                            and lsp.has_diagnostics_for_generation(uri, g3) \\
                            and lsp.has_diagnostics_for_generation(uri, g4)
                    if realign_ok:
                        var late3: Array = lsp.get_diagnostics_for_generation(uri, g3)
                        var late4: Array = lsp.get_diagnostics_for_generation(uri, g4)
                        var late3_has_error := false
                        for d in late3:
                            if d is Dictionary and int(d.get("severity", 0)) == 1:
                                late3_has_error = true
                        for d in late4:
                            if d is Dictionary and int(d.get("severity", 0)) == 1:
                                realign_ok = false
                        realign_ok = realign_ok and late3_has_error
                    _step("fifo_timeout_realign", realign_ok,
                            "g3=" + str(lsp.get_diagnostics_for_generation(uri, g3))
                            + " g4=" + str(lsp.get_diagnostics_for_generation(uri, g4)))
                    # Blocking request/response round-trip on the same connection.
                    var resp: Dictionary = lsp.request_blocking("textDocument/documentSymbol", {"textDocument": {"uri": uri}}, 10000)
                    _step("blocking_request", resp.get("ok", false) == true, str(resp))
                    lsp.close_document(uri)
                    _step("survived", true)
                
                # Runtime-enable path (gdcc disabled at boot): the language server starts with
                # thread mode OFF and a programmatic `set_setting` cannot restart it (the
                # settings-changed notification is C++-only). The plugin must mark the
                # session blocking-unsafe: inline waits refused, sync still sent, diagnostics
                # surface asynchronously on editor beats.
                func _run_lsp_runtime_enable_mode() -> void:
                    var port := int(_config["lsp_port"])
                    var settings := EditorInterface.get_editor_settings()
                    settings.set_setting("network/language_server/remote_host", "127.0.0.1")
                    settings.set_setting("network/language_server/remote_port", port)
                    _step("lsp_port_set", true)
                    var fs := EditorInterface.get_resource_filesystem()
                    var ready_deadline := Time.get_ticks_msec() + 60000
                    while fs.is_scanning() and Time.get_ticks_msec() < ready_deadline:
                        await get_tree().process_frame
                    # The engine's server (unmanaged by the disabled plugin) starts in non-thread
                    # mode; the harness also pins its port via --lsp-port. Generous poll window —
                    # server start can lag the filesystem scan by a beat.
                    var server_up := false
                    var up_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < up_deadline and not server_up:
                        server_up = await _port_open("127.0.0.1", port)
                    _step("editor_ready", not fs.is_scanning() and server_up)
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var service := _service()
                    _step("plugin_enabled", service != null and service.is_active())
                    if service == null:
                        return
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                    var rt_path := "res://gd3_lsp_runtime.gd3"
                    var rt_source := "extends Node\\n\\nfunc broken( -> void:\\n    pass\\n"
                    _write_text_file(rt_path, rt_source)
                    # The session must be marked blocking-unsafe AND the refusal must be fast
                    # (an unmarked gate would burn the full budget starving the main-thread
                    # server, then also return false).
                    var wait_start := Time.get_ticks_msec()
                    var wait_refused: bool = not service.lsp_sync_and_wait(rt_path, rt_source, 2000)
                    var wait_elapsed := Time.get_ticks_msec() - wait_start
                    _step("blocking_refused", service.lsp_blocking_unsafe and wait_refused
                            and service.is_lsp_ready() and wait_elapsed < 1000,
                            "flag=" + str(service.lsp_blocking_unsafe) + " elapsed_ms=" + str(wait_elapsed))
                    var lang := _find_gd3_language()
                    var async_result := await _validate_until_errors(lang, rt_source, rt_path)
                    var async_errors: Array = async_result.get("errors", [])
                    _step("async_diagnostics_surface", not async_errors.is_empty(), str(async_result))
                    var outline_src := "extends Node\\nfunc async_outline() -> void:\\n    pass\\n"
                    service.notify_source_changed(rt_path, outline_src)
                    var functions: PackedStringArray = service.outline_functions(rt_path, outline_src)
                    var outline_deadline := Time.get_ticks_msec() + 15000
                    while functions != PackedStringArray(["async_outline:2"]) and Time.get_ticks_msec() < outline_deadline:
                        await get_tree().process_frame
                        functions = service.outline_functions(rt_path, outline_src)
                    _step("async_outline_surfaces", service.lsp_blocking_unsafe and functions == PackedStringArray(["async_outline:2"]), str(functions))
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(rt_path))
                    _step("survived", true)
                
                func _validate_until_errors(lang: ScriptLanguage, source: String, path: String) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 15000
                    var result: Dictionary = lang._validate(source, path, true, true, true, true)
                    var errors: Array = result.get("errors", [])
                    while errors.is_empty() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                        result = lang._validate(source, path, true, true, true, true)
                        errors = result.get("errors", [])
                    return result
                
                func _validate_until_warnings(lang: ScriptLanguage, source: String, path: String) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 15000
                    var result: Dictionary = lang._validate(source, path, true, true, true, true)
                    var warnings: Array = result.get("warnings", [])
                    while warnings.is_empty() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                        result = lang._validate(source, path, true, true, true, true)
                        warnings = result.get("warnings", [])
                    return result
                
                # ---------------- gdcc diagnostics channel ----------------
                # The fixtures' exact frontend diagnostics are pinned Java-side by
                # EditorAddonDiagnosticsFixtureTest; here we assert the addon's mapping,
                # version gating, suppression rules, and module/reconcile lifecycle.
                
                var _busy_log: Array = []
                var _hook_calls: int = 0
                
                func _on_diag_busy(delta: int) -> void:
                    _busy_log.append(delta)
                
                # Stand-in for the launcher hook: records the invocation and reports failure so
                # the service backs off instead of looping hot.
                func _record_ensure_hook(_hook_host: String, _hook_port: int, on_ready: Callable) -> void:
                    _hook_calls += 1
                    on_ready.call(ERR_CANT_CONNECT, false)
                
                # Hook variant whose probe always "succeeds" — used against the blackhole
                # endpoint (TCP accepts, RPC always 500) to exercise the hook-OK/ping-fail cycle.
                func _record_ensure_ok_hook(_hook_host: String, _hook_port: int, on_ready: Callable) -> void:
                    _hook_calls += 1
                    on_ready.call(OK, false)
                
                # Hook variant that never answers on its own: the driver fires the recorded
                # replies manually to control stale-answer timing across retargets (review
                # finding: a superseded hook's late answer must not touch the new window).
                var _deferred_replies: Array = []
                
                func _record_ensure_defer_hook(_hook_host: String, _hook_port: int, on_ready: Callable) -> void:
                    _hook_calls += 1
                    _deferred_replies.append(on_ready)
                
                # Fresh-round wait: the cache serves STALE entries by design now (they stay
                # visible until the fresh round replaces them), so a non-empty read alone
                # cannot prove the requested version landed — require freshness AND items.
                func _wait_diag_items(service: Node, path: String, version: int, timeout_sec: float) -> bool:
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        if service.is_diag_version_current(path, version) \
                                and not service.gdcc_diagnostics_for(path, version).is_empty():
                            return true
                        await get_tree().process_frame
                    return false
                
                func _wait_diag_current(service: Node, path: String, version: int, timeout_sec: float) -> bool:
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        if service.is_diag_version_current(path, version):
                            return true
                        await get_tree().process_frame
                    return false
                
                func _wait_diag_ready(service: Node, timeout_sec: float) -> bool:
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        if service.is_diag_ready():
                            return true
                        await get_tree().process_frame
                    return false
                
                func _run_gdcc_diag_mode() -> void:
                    var service := _service()
                    var lang := _find_gd3_language()
                    if service == null or lang == null:
                        _step("service_ready", false, "GdccEditorService or GD3 language missing")
                        return
                    var lsp_port := int(_config["lsp_port"])
                    var rpc_port := int(_config["rpc_port"])
                    # HTTP 500 blackhole (fails fast) for the hook-outage step.
                    var blackhole_port := int(_config["blackhole_port"])
                    # Repeat-install retargets both endpoints onto the test-owned servers.
                    _step("service_ready", service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK)
                    service.busy_delta.connect(_on_diag_busy)
                    _step("busy_probe_connected", true)
                
                    var base_path := "res://diag_base.gd"
                    var child_path := "res://diag_path_child.gd3"
                    var child_src := "class_name DiagPathChild\\nextends \\"res://diag_base.gd\\"\\n"
                    var lowering_path := "res://diag_lowering.gd3"
                    var lowering_src := "class_name DiagLowering\\nextends Node\\n\\n@warning_ignore_start(\\"get_node_default_without_onready\\")\\nvar camera: Node = $Camera3D\\n@warning_ignore_restore(\\"get_node_default_without_onready\\")\\n"
                    var dup_a_path := "res://dup_a/same.gd3"
                    var dup_a_src := "class_name DupA\\nextends \\"res://diag_base.gd\\"\\n"
                    var dup_b_path := "res://dup_b/same.gd3"
                    var dup_b_src := "class_name DupB\\nextends \\"res://diag_base.gd\\"\\n"
                    var gone_path := "res://diag_gone.gd3"
                    var gone_src := "class_name DiagGone\\nextends \\"res://diag_base.gd\\"\\n"
                    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://dup_a"))
                    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://dup_b"))
                    _write_text_file(base_path, "extends Node\\n")
                    _write_text_file(child_path, child_src)
                    _write_text_file(lowering_path, lowering_src)
                    _write_text_file(dup_a_path, dup_a_src)
                    _write_text_file(dup_b_path, dup_b_src)
                    _write_text_file(gone_path, gone_src)
                    # Deterministic reconcile trigger (the editor's own filesystem signal may
                    # coalesce onto the same path; both entries are equivalent).
                    service.notify_filesystem_changed()
                    _step("fixtures_written", true)
                
                    # One initial round mirrors every fixture (each at content version 1) and
                    # analyzes the module: all five fixtures must carry diagnostics.
                    var ready_ok: bool = await _wait_diag_ready(service, 45.0)
                    ready_ok = ready_ok and await _wait_diag_items(service, child_path, 1, 60.0)
                    ready_ok = ready_ok and await _wait_diag_items(service, lowering_path, 1, 60.0)
                    ready_ok = ready_ok and await _wait_diag_items(service, dup_a_path, 1, 60.0)
                    ready_ok = ready_ok and await _wait_diag_items(service, dup_b_path, 1, 60.0)
                    ready_ok = ready_ok and await _wait_diag_items(service, gone_path, 1, 60.0)
                    _step("analysis_ready", ready_ok)
                
                    # gdcc-only error surfaces on the next validation beat. The retry absorbs the
                    # editor's async filesystem scan (the LSP may briefly miss diag_base.gd);
                    # only a state where EVERY error carries the gdcc prefix is accepted, which
                    # simultaneously proves the LSP stayed silent on legal path-extends.
                    var child_result := {}
                    var child_ok := false
                    var child_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < child_deadline and not child_ok:
                        child_result = lang._validate(child_src, child_path, true, true, true, true)
                        var child_errors: Array = child_result.get("errors", [])
                        child_ok = child_errors.size() == 1 and child_result.get("valid", true) == false
                        if child_ok:
                            var ce: Dictionary = child_errors[0]
                            child_ok = str(ce.get("message", "")).begins_with("[gdcc sema.class_skeleton]") \
                                    and int(ce.get("line", -1)) == 1 \
                                    and str(ce.get("path", "")) == child_path \
                                    and str(ce.get("message", "")).contains("DiagPathChild")
                        if not child_ok:
                            await get_tree().process_frame
                    _step("validate_gdcc_error", child_ok, str(child_result))
                
                    # includeLowering=true surfaces the compile-only error AND the deferred
                    # warning as a pair on the same 1-based anchor (line 5, column 20).
                    var lower_result: Dictionary = lang._validate(lowering_src, lowering_path, true, true, true, true)
                    var lower_errors: Array = lower_result.get("errors", [])
                    var lower_warnings: Array = lower_result.get("warnings", [])
                    var lower_ok: bool = lower_result.get("valid", true) == false
                    var error_found := false
                    for e in lower_errors:
                        if str(e.get("message", "")).begins_with("[gdcc sema.compile_check]") \
                                and int(e.get("line", -1)) == 5 and int(e.get("column", -1)) == 20:
                            error_found = true
                    lower_ok = lower_ok and error_found
                    var warning_found := false
                    for w in lower_warnings:
                        var five_keys := true
                        for key in ["start_line", "end_line", "code", "string_code", "message"]:
                            if not w.has(key):
                                five_keys = false
                        if five_keys and str(w.get("string_code", "")) == "sema.deferred_expression_resolution" \
                                and int(w.get("start_line", -1)) == 5 and int(w.get("end_line", -1)) == 5 \
                                and int(w.get("code", -1)) == 0 \
                                and str(w.get("message", "")).begins_with("[gdcc sema.deferred_expression_resolution]"):
                            warning_found = true
                    _step("validate_lowering_pair", lower_ok and warning_found, str(lower_result))
                
                    # Same-basename files: diagnostics key by displayPath, never by basename.
                    var dup_a_items: Array = service.gdcc_diagnostics_for(dup_a_path, 1)
                    var dup_b_items: Array = service.gdcc_diagnostics_for(dup_b_path, 1)
                    var keying_ok: bool = dup_a_items.size() == 1 and dup_b_items.size() == 1
                    if keying_ok:
                        var a_msg := str(dup_a_items[0].get("message", ""))
                        var b_msg := str(dup_b_items[0].get("message", ""))
                        keying_ok = a_msg.contains("DupA") and not a_msg.contains("DupB") \
                                and b_msg.contains("DupB") and not b_msg.contains("DupA")
                    _step("display_path_keying", keying_ok,
                            "a=" + str(dup_a_items.size()) + " b=" + str(dup_b_items.size()))
                
                    # Stale-visible contract: the edit bumps the version
                    # instantly, but the previous round's gdcc error must STAY visible — the
                    # editor replaces displayed markers wholesale on every validation beat, so
                    # a version-gated empty read would blank the gutter for the whole
                    # debounce+analysis window and leave the user fixing code blind. The
                    # fresh v2 round then replaces the entry (same diagnostic: comment edit).
                    var edited_src := child_src + "# touched\\n"
                    var stale_result: Dictionary = lang._validate(edited_src, child_path, true, true, true, true)
                    var stale_errors: Array = stale_result.get("errors", [])
                    var stale_visible := false
                    for e in stale_errors:
                        if str(e.get("message", "")).begins_with("[gdcc sema.class_skeleton]"):
                            stale_visible = true
                    var v2_fresh: bool = await _wait_diag_current(service, child_path, 2, 60.0)
                    _step("stale_version_still_visible",
                            stale_visible and stale_result.get("valid", true) == false and v2_fresh,
                            str(stale_result) + " v2_fresh=" + str(v2_fresh))
                
                    # LSP errors suppress gdcc diagnostics even with a fresh cache: the broken
                    # text is analyzed by gdcc too (parse error cached at v3), yet only the LSP
                    # entries may surface. The non-empty cache assertion pins that gdcc
                    # diagnostics DID exist at this version — a vacuously-clean cache would not
                    # prove suppression.
                    var broken_src := "class_name DiagPathChild\\nextends Node\\nfunc broken( -> void:\\n    pass\\n"
                    lang._validate(broken_src, child_path, true, true, true, true)
                    var broken_cached: bool = await _wait_diag_current(service, child_path, 3, 60.0)
                    var broken_fresh: Array = service.gdcc_diagnostics_for(child_path, 3)
                    var broken_result: Dictionary = lang._validate(broken_src, child_path, true, true, true, true)
                    var broken_errors: Array = broken_result.get("errors", [])
                    var suppress_ok: bool = broken_cached and not broken_fresh.is_empty() \
                            and not broken_errors.is_empty()
                    for e in broken_errors:
                        if str(e.get("message", "")).begins_with("[gdcc"):
                            suppress_ok = false
                    _step("lsp_error_suppresses_gdcc", suppress_ok,
                            "cached=" + str(broken_cached) + " fresh=" + str(broken_fresh.size())
                            + " " + str(broken_result))
                
                    # Fixing the source clears the diagnostic after the next round (the cache is
                    # REPLACED per round, so a resolved error must not linger).
                    var fixed_src := "class_name DiagPathChild\\nextends Node\\n"
                    lang._validate(fixed_src, child_path, true, true, true, true)
                    var fixed_cached: bool = await _wait_diag_current(service, child_path, 4, 60.0)
                    var fixed_result: Dictionary = lang._validate(fixed_src, child_path, true, true, true, true)
                    var fixed_errors: Array = fixed_result.get("errors", [])
                    _step("fix_clears_after_round",
                            fixed_cached and fixed_result.get("valid", false) == true and fixed_errors.is_empty(),
                            "cached=" + str(fixed_cached) + " " + str(fixed_result))
                
                    # Low-power coordination: the recorder connected mid-hold (install already
                    # held busy), so the log may start with a dangling -1 — assert observed
                    # raises, observed drains, and an idle (drained) final state instead of
                    # exact balance.
                    var busy_ups := 0
                    var busy_downs := 0
                    for delta in _busy_log:
                        if int(delta) > 0:
                            busy_ups += 1
                        else:
                            busy_downs += 1
                    _step("busy_drained", busy_ups > 0 and busy_downs > 0
                            and int(_busy_log[_busy_log.size() - 1]) == -1, str(_busy_log))
                
                    # -32001 stale-module rebuild: plant a same-id remnant while the service is
                    # uninstalled, then re-install — the create must delete+recreate and resume.
                    # The proof of a FRESH post-rebuild round is a version bump: the remnant
                    # carried no files, and the retained pre-uninstall cache (version 1) must not
                    # satisfy a version-2 wait.
                    service.uninstall()
                    var remnant: Dictionary = await service._rpc_client \
                            .create_module(service.get_diag_module_id(), "Stale Remnant").completed
                    var remnant_ok: bool = remnant.get("ok", false) == true
                    var reinstall_ok: bool = service.install(
                            EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK
                    var rebuild_ok: bool = remnant_ok and reinstall_ok and await _wait_diag_ready(service, 45.0)
                    var lowering_v2 := lowering_src + "# rebuilt\\n"
                    lang._validate(lowering_v2, lowering_path, true, true, true, true)
                    rebuild_ok = rebuild_ok and await _wait_diag_items(service, lowering_path, 2, 60.0)
                    _step("stale_module_rebuild", rebuild_ok,
                            "remnant=" + str(remnant_ok) + " reinstall=" + str(reinstall_ok))
                
                    # Deletion: the mirror drops the path locally AND server-side.
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(gone_path))
                    service.notify_filesystem_changed()
                    var delete_ok := false
                    var delete_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < delete_deadline and not delete_ok:
                        if not service.is_diag_version_current(gone_path, 1):
                            var gone_read: Dictionary = await service._rpc_client \
                                    .read_file(service.get_diag_module_id(), "/src/diag_gone.gd3").completed
                            if gone_read.get("ok", true) == false:
                                var gone_err: Dictionary = gone_read.get("error", {})
                                delete_ok = int(gone_err.get("code", 0)) == -32005
                        if not delete_ok:
                            await get_tree().process_frame
                    _step("delete_reconciles", delete_ok)
                
                    # Cross-directory rename: the old path's diagnostics vanish (locally AND
                    # server-side) and the new path acquires its own round (version 1) with the
                    # same compile-check error.
                    var renamed_path := "res://diag_lowering_renamed.gd3"
                    DirAccess.rename_absolute(ProjectSettings.globalize_path(lowering_path),
                            ProjectSettings.globalize_path(renamed_path))
                    service.notify_filesystem_changed()
                    var renamed_read: Dictionary = await _read_text_file(renamed_path)
                    var rename_ok: bool = renamed_read.get("ok", false) == true
                    rename_ok = rename_ok and await _wait_diag_items(service, renamed_path, 1, 60.0)
                    rename_ok = rename_ok and not service.is_diag_version_current(lowering_path, 1)
                    var old_read: Dictionary = await service._rpc_client \
                            .read_file(service.get_diag_module_id(), "/src/diag_lowering.gd3").completed
                    var old_gone: bool = old_read.get("ok", true) == false
                    if old_gone:
                        old_gone = int((old_read.get("error", {}) as Dictionary).get("code", 0)) == -32005
                    _step("rename_reconciles", rename_ok and old_gone,
                            "rename=" + str(rename_ok) + " old_vfs_gone=" + str(old_gone))
                
                    # Deletion triggers a whole-module re-round even with nothing dirty:
                    # the consumer is clean while the provider exists and must
                    # gain an error once the provider's class_name vanishes from the module.
                    var provider_path := "res://diag_provider.gd3"
                    var provider_src := "class_name DiagProvider\\nextends Node\\n"
                    var consumer_path := "res://diag_consumer.gd3"
                    var consumer_src := "class_name DiagConsumer\\nextends DiagProvider\\n"
                    _write_text_file(provider_path, provider_src)
                    _write_text_file(consumer_path, consumer_src)
                    service.notify_filesystem_changed()
                    var dep_ok: bool = await _wait_diag_current(service, consumer_path, 1, 60.0)
                    dep_ok = dep_ok and service.gdcc_diagnostics_for(consumer_path, 1).is_empty()
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(provider_path))
                    service.notify_filesystem_changed()
                    var broke := false
                    var dep_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < dep_deadline and not broke:
                        var consumer_items: Array = service.gdcc_diagnostics_for(consumer_path, 1)
                        for item in consumer_items:
                            if str(item.get("message", "")).contains("DiagProvider"):
                                broke = true
                        if not broke:
                            await get_tree().process_frame
                    _step("deletion_triggers_reanalysis", dep_ok and broke,
                            "clean_before=" + str(dep_ok) + " broke_after=" + str(broke))
                
                    # Tombstone rule: deleting a file whose buffer is dirty must
                    # NOT let the still-open tab resurrect it — `notify_source_changed` refuses
                    # the path while it is absent from disk. The v1 wait first makes the file
                    # mirrored and disk-known, so the deletion is distinguishable from an
                    # unsaved buffer-only script (those stay analyzable).
                    var dirty_del_path := "res://diag_dirty_deleted.gd3"
                    var saved_src := "class_name DiagDirtyDeleted\\nextends Node\\n"
                    var unsaved_src := saved_src + "# unsaved\\n"
                    _write_text_file(dirty_del_path, saved_src)
                    service.notify_filesystem_changed()
                    var dirty_v1_ok: bool = await _wait_diag_current(service, dirty_del_path, 1, 60.0)
                    lang._validate(saved_src, dirty_del_path, true, true, true, true)
                    lang._validate(unsaved_src, dirty_del_path, true, true, true, true)
                    # Prove the deletion really happened with a dirty buffer pending: the unsaved
                    # edit must have bumped the content version to 2 (same-text notify is a no-op
                    # that returns the existing version).
                    var dirty_probe: int = service.notify_source_changed(dirty_del_path, unsaved_src)
                    dirty_v1_ok = dirty_v1_ok and dirty_probe == 2
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(dirty_del_path))
                    service.notify_filesystem_changed()
                    var tombstoned := false
                    var tomb_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < tomb_deadline and not tombstoned:
                        if service.notify_source_changed(dirty_del_path, unsaved_src) == -1:
                            var ghost_read: Dictionary = await service._rpc_client \
                                    .read_file(service.get_diag_module_id(),
                                            "/src/diag_dirty_deleted.gd3").completed
                            var ghost_gone: bool = ghost_read.get("ok", true) == false
                            if ghost_gone:
                                ghost_gone = int((ghost_read.get("error", {}) as Dictionary)
                                        .get("code", 0)) == -32005
                            tombstoned = ghost_gone
                        if not tombstoned:
                            await get_tree().process_frame
                    _step("delete_with_dirty_buffer", dirty_v1_ok and tombstoned,
                            "v1=" + str(dirty_v1_ok))
                
                    # Outage path: pointing the service at the blackhole endpoint (HTTP 500,
                    # fails fast) must route through ensure_server_hook (recorded here);
                    # restoring the real endpoint recovers.
                    var old_hook: Callable = service.ensure_server_hook
                    _hook_calls = 0
                    service.ensure_server_hook = _record_ensure_hook
                    var hook_probe := "readback_valid=" + str(service.ensure_server_hook.is_valid()) \
                            + " readback_self=" + str(service.ensure_server_hook.get_object() == self) \
                            + " inflight=" + str(service._lifecycle._hook_inflight)
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", blackhole_port)
                    var hook_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < hook_deadline and _hook_calls == 0:
                        await get_tree().process_frame
                    _step("hook_invoked_on_outage", _hook_calls > 0,
                            "calls=" + str(_hook_calls) + " " + hook_probe
                            + " stage=" + str(service._lifecycle._setup_stage))
                    # Bounded degradation: an endpoint that accepts TCP (hook
                    # keeps answering OK) but always fails RPC must hit the setup-failure cap
                    # and release busy — the editor must not be pinned awake by a dead endpoint.
                    _hook_calls = 0
                    service.ensure_server_hook = _record_ensure_ok_hook
                    var busy_mark: int = _busy_log.size()
                    var cap_deadline := Time.get_ticks_msec() + 90000
                    var capped := false
                    while Time.get_ticks_msec() < cap_deadline and not capped:
                        await get_tree().process_frame
                        if service._lifecycle._setup_concluded:
                            for i in range(busy_mark, _busy_log.size()):
                                if int(_busy_log[i]) == -1:
                                    capped = true
                    _step("hook_ok_ping_fail_capped", capped,
                            "concluded=" + str(service._lifecycle._setup_concluded)
                            + " calls=" + str(_hook_calls))
                    # Stale hook answers must not be consumed as the newer window's answer:
                    # retarget while window 1's deferred hook is pending, then
                    # answer it late. The single-outstanding design holds window 2's hook until
                    # the stale answer lands; a wrongly-applied stale OK would set the heartbeat
                    # deadline (reset zeroed it) and suppress window 2's hook entirely.
                    _hook_calls = 0
                    _deferred_replies.clear()
                    service.ensure_server_hook = _record_ensure_defer_hook
                    # Window 1's endpoint must differ from BOTH the blackhole and the real RPC
                    # port (an unchanged endpoint skips the channel reset entirely).
                    var window1_port: int = blackhole_port + 1
                    if window1_port == rpc_port:
                        window1_port = blackhole_port + 2
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", window1_port)
                    var defer_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < defer_deadline and _deferred_replies.size() < 1:
                        await get_tree().process_frame
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port)
                    var stale_left_no_trace := false
                    if _deferred_replies.size() >= 1:
                        var stale_reply: Callable = _deferred_replies[0]
                        stale_reply.call(OK, false)
                        # Same-frame check: a wrongly-applied stale OK would have set the
                        # heartbeat deadline to now.
                        stale_left_no_trace = service._lifecycle._next_heartbeat_msec == 0
                    defer_deadline = Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < defer_deadline and _deferred_replies.size() < 2:
                        await get_tree().process_frame
                    var stale_recovered := false
                    if _deferred_replies.size() >= 2:
                        var live_reply: Callable = _deferred_replies[1]
                        live_reply.call(OK, false)
                        stale_recovered = await _wait_diag_ready(service, 45.0)
                    _step("stale_hook_answer_dropped", stale_recovered and stale_left_no_trace,
                            "replies=" + str(_deferred_replies.size())
                            + " no_trace=" + str(stale_left_no_trace))
                    service.ensure_server_hook = old_hook
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port)
                    var recovered_ok: bool = await _wait_diag_ready(service, 45.0)
                    # Ready alone only proves module.create: require a full post-recovery
                    # analysis round on a mirrored path.
                    recovered_ok = recovered_ok and await _wait_diag_items(service, renamed_path, 1, 60.0)
                    _step("recovered_after_hook", recovered_ok)
                
                    # A hook left pending across uninstall must not poison the attribution
                    # counters: teardown synthesizes the missing completion, so
                    # the next session's hook answer applies instead of being dropped as stale.
                    _hook_calls = 0
                    _deferred_replies.clear()
                    service.ensure_server_hook = _record_ensure_defer_hook
                    var pending_port: int = blackhole_port + 1
                    if pending_port == rpc_port:
                        pending_port = blackhole_port + 2
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", pending_port)
                    var pending_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < pending_deadline and _deferred_replies.size() < 1:
                        await get_tree().process_frame
                    # Uninstall with the hook still pending; the deferred reply is NEVER fired
                    # (simulates a launcher teardown dropping its waiter without a callback).
                    service.uninstall()
                    service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port)
                    # The new window's hook waits out the outstanding one's abandonment
                    # (HOOK_TIMEOUT_MSEC = 30s in the lifecycle) before firing.
                    pending_deadline = Time.get_ticks_msec() + 75000
                    while Time.get_ticks_msec() < pending_deadline and _deferred_replies.size() < 2:
                        await get_tree().process_frame
                    var pending_recovered := false
                    if _deferred_replies.size() >= 2:
                        var new_reply: Callable = _deferred_replies[1]
                        new_reply.call(OK, false)
                        pending_recovered = await _wait_diag_ready(service, 45.0)
                    service.ensure_server_hook = old_hook
                    _step("hook_pending_uninstall_recovers", pending_recovered,
                            "replies=" + str(_deferred_replies.size()))
                
                    for p in [base_path, child_path, renamed_path, dup_a_path, dup_b_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                    DirAccess.remove_absolute(ProjectSettings.globalize_path("res://dup_a"))
                    DirAccess.remove_absolute(ProjectSettings.globalize_path("res://dup_b"))
                    _step("survived", true)
                
                func _read_text_file(path: String) -> Dictionary:
                    if not FileAccess.file_exists(path):
                        return {"ok": false}
                    return {"ok": true, "text": FileAccess.get_file_as_string(path)}
                """;
    }

    /// Completion modes. Kept in a separate text block only because of the 64KB
    /// literal limit — the concatenation must reproduce one continuous GDScript source, so
    /// this block starts with the blank line that separated the sections pre-split.
    private static String driverPluginCompletion() {
        return """
                
                # ---------------- code completion ----------------
                
                # The exact safe shape of every `_complete_code` failure path: all four
                # mandatory keys present, result ERR_UNAVAILABLE, empty options.
                func _is_degraded_completion(result: Dictionary) -> bool:
                    var options: Variant = result.get("options", null)
                    return result.get("result", -1) == ERR_UNAVAILABLE \
                            and result.get("force", true) == false \
                            and str(result.get("call_hint", "x")) == "" \
                            and options is Array and (options as Array).is_empty()
                
                # Retries absorb the server's first parse of a freshly synced document and an
                # occasional 400ms budget timeout (which disconnects + re-handshakes per the
                # blocking contract); assertions always run on the final answer.
                func _complete_until_options(lang: ScriptLanguage, code: String, path: String) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 30000
                    var result: Dictionary = lang._complete_code(code, path, null)
                    var options: Array = result.get("options", [])
                    while options.is_empty() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                        result = lang._complete_code(code, path, null)
                        options = result.get("options", [])
                    return result
                
                func _complete_until_call_hint(lang: ScriptLanguage, code: String, path: String) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 30000
                    var result: Dictionary = lang._complete_code(code, path, null)
                    while str(result.get("call_hint", "")) == "" and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                        result = lang._complete_code(code, path, null)
                    return result
                
                func _options_include(options: Array, display: String) -> bool:
                    for opt in options:
                        if opt is Dictionary and str(opt.get("display", "")) == display:
                            return true
                    return false
                
                func _run_lsp_completion_mode() -> void:
                    var lang := _find_gd3_language()
                    if lang == null:
                        _step("lsp_endpoint_closed", false, "GD3 language not registered")
                        return
                    var port := int(_config["lsp_port"])
                    var closed_port := int(_config["closed_port"])
                    var sentinel := String.chr(0xFFFF)
                    _step("lsp_endpoint_closed", _configure_lsp_port(port) and _steer_lsp_client(closed_port))
                    await get_tree().create_timer(0.5).timeout
                    # Client not READY: the facade must refuse synchronously with the degraded
                    # shape (no blocking spin against a dead endpoint).
                    var deg: Dictionary = lang._complete_code("extends Node\\n\\n" + sentinel, "res://gd3_complete.gd3", null)
                    _step("complete_degraded", _is_degraded_completion(deg), str(deg))
                
                    _step("lsp_endpoint", _steer_lsp_client(port))
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                
                    # Probe the final options, including kinds the live server rarely emits.
                    var kinds := {7: 0, 2: 1, 3: 1, 4: 1, 23: 2, 6: 3, 5: 3, 10: 4, 13: 5, 21: 6, 20: 6, 12: 6, 15: 7, 17: 8, 19: 8, 1: 9, 0: 9, 99: 9}
                    var kind_ok := true
                    for kind in kinds:
                        var mapped: Array = lang._completion_options([{"label": "symbol", "kind": kind}])
                        kind_ok = kind_ok and mapped.size() == 1 and mapped[0].kind == kinds[kind]
                    _step("kind_mapping", kind_ok)
                    var insertions: Array = lang._completion_options({"items": [
                        {"label": "lab", "textEdit": {"newText": "te"}, "insertText": "it"},
                        {"label": "lab", "textEdit": {"newText": ""}, "insertText": "it"},
                        {"label": "lab", "insertText": "it"},
                        {"label": "lab"},
                        {"label": "lab", "insertText": ""},
                    ]})
                    _step("insert_text_priority", insertions.map(func(item): return item.insert_text) == ["te", "it", "it", "lab", "lab"])
                
                    # SignatureHelp mapping: the active signature is selected, the complete
                    # active parameter span (including type/default) is wrapped in the editor's
                    # 0xFFFF pair, nested defaults cannot split the parameter list early, and a
                    # malformed result degrades to no hint.
                    var hint_source := {
                        "signatures": [
                            {"label": "func ignored(a: int) -> void"},
                            {"label": "func target(first: String, second: Callable = Callable(), third: Array[int] = []) -> void"},
                        ],
                        "activeSignature": 1,
                        "activeParameter": 1,
                    }
                    var expected_hint := "func target(first: String, " + sentinel \\
                            + "second: Callable = Callable()" + sentinel \\
                            + ", third: Array[int] = []) -> void"
                    var hint_ok: bool = lang._completion_call_hint(hint_source) == expected_hint
                    hint_ok = hint_ok and lang._completion_call_hint({"signatures": []}) == ""
                    hint_ok = hint_ok and lang._completion_call_hint({"signatures": [{}], "activeParameter": 2}) == ""
                    _step("call_hint_mapping", hint_ok)
                
                    # Class-body keyword completion behind an identifier prefix: an empty line
                    # yields COMPLETION_NONE (no token sits at the cursor, so the parser never
                    # assigns a context) and legitimately zero options — keywords are offered
                    # only in an identifier context (verified engine behavior). Every option must carry the seven mandatory keys (a
                    # missing key makes the engine drop the option silently; `matches`
                    # stays optional per `op.has("matches")` in script_language_extension.h)
                    # with contract-relevant types pinned (`font_color` Color, location 1024).
                    var body_path := "res://gd3_complete_body.gd3"
                    var body_code := "extends Node\\n\\nf" + sentinel + "\\n"
                    var body_result := await _complete_until_options(lang, body_code, body_path)
                    var body_options: Array = body_result.get("options", [])
                    var shape_ok := not body_options.is_empty()
                    for opt in body_options:
                        if not (opt is Dictionary):
                            shape_ok = false
                            continue
                        for key in ["kind", "display", "insert_text", "font_color", "icon", "default_value", "location"]:
                            if not opt.has(key):
                                shape_ok = false
                        var opt_kind: int = int(opt.get("kind", -1))
                        if opt_kind < 0 or opt_kind > 9:
                            shape_ok = false
                        if not (opt.get("font_color") is Color):
                            shape_ok = false
                        if int(opt.get("location", -1)) != 1024:
                            shape_ok = false
                    _step("complete_keywords",
                            body_result.get("result", -1) == OK and shape_ok \\
                                    and _options_include(body_options, "func"),
                            "options=" + str(body_options.size()) + " shape=" + str(shape_ok))
                
                    # Boundary pair to the degraded negatives: a context-free position (bare
                    # empty line) answers OK with an EMPTY option list — a legitimate empty
                    # result must not collapse into the degraded ERR_UNAVAILABLE shape.
                    var empty_result: Dictionary = lang._complete_code("extends Node\\n\\n" + sentinel + "\\n", body_path, null)
                    var empty_options: Array = empty_result.get("options", [])
                    _step("complete_empty_context",
                            empty_result.get("result", -1) == OK and empty_options.is_empty(), str(empty_result))
                
                    # Member completion after `v.` on an inferred Vector2 local.
                    var member_path := "res://gd3_complete_member.gd3"
                    var member_code := "extends Node\\n\\nfunc f() -> void:\\n    var v := Vector2()\\n    v." + sentinel + "\\n"
                    var member_result := await _complete_until_options(lang, member_code, member_path)
                    var member_options: Array = member_result.get("options", [])
                    _step("complete_member",
                            member_result.get("result", -1) == OK and _options_include(member_options, "x"),
                            "options=" + str(member_options.size()))
                
                    # A real call site through `textDocument/signatureHelp`: the second
                    # argument's full type/default span is highlighted in the returned hint.
                    var hint_path := "res://gd3_complete_hint.gd3"
                    var hint_code := "extends Node\\n\\nfunc greet(name: String, count: int = 2) -> void:\\n    pass\\n\\n" \\
                            + "func f() -> void:\\n    greet(\\"n\\", " + sentinel + ")\\n"
                    var hint_result := await _complete_until_call_hint(lang, hint_code, hint_path)
                    var expected_live_hint := "func greet(name: String, " + sentinel \\
                            + "count: int = 2" + sentinel + ") -> void"
                    _step("complete_call_hint",
                            hint_result.get("result", -1) == OK \\
                                    and str(hint_result.get("call_hint", "")) == expected_live_hint,
                            str(hint_result.get("call_hint", "")))
                
                    # R11 residual anchor: an emoji sits BEFORE the caret on the same line and
                    # `x` follows it — a UTF-16/byte miscount would push the server-side
                    # sentinel past the `v.` member context and `y` would vanish from the
                    # options (code points are the only correct unit end to end).
                    var cjk_path := "res://gd3_complete_cjk.gd3"
                    var cjk_code := "extends Node\\n\\nfunc f() -> void:\\n    var v := Vector2()\\n    var s := \\"🙂\\" + v." + sentinel + "x\\n"
                    var cjk_result := await _complete_until_options(lang, cjk_code, cjk_path)
                    var cjk_options: Array = cjk_result.get("options", [])
                    _step("complete_cjk",
                            cjk_result.get("result", -1) == OK and _options_include(cjk_options, "y"),
                            "options=" + str(cjk_options.size()))
                
                    # No sentinel in the text: the editor contract is violated, answer degraded.
                    var no_sentinel: Dictionary = lang._complete_code("extends Node\\n", body_path, null)
                    _step("complete_no_sentinel", _is_degraded_completion(no_sentinel), str(no_sentinel))
                
                    # FIFO health on the URI the completion path synced repeatedly (retries
                    # left generations queued, some possibly unanswered): a fresh ERROR sync
                    # must bind to its OWN generation — the watermark wait pops the queued
                    # completion generations first, and the per-generation history must hold
                    # the error diagnostics for exactly this generation. The error sits at
                    # 0-based line 5, a line no earlier document version of this URI used:
                    # severity alone could collide with the stray-`f` error of the completion
                    # sample, so the line is asserted too.
                    var lsp = _service().get_lsp_client()
                    var fifo_uri: String = lsp.path_to_uri(ProjectSettings.globalize_path(body_path))
                    var fifo_source := "extends Node\\n\\n\\n\\n\\nfunc broken( -> void:\\n    pass\\n"
                    var fg: int = lsp.sync_document(fifo_uri, fifo_source)
                    var fifo_ok := fg > 0
                    if fifo_ok:
                        fifo_ok = lsp.wait_diagnostics(fifo_uri, fg, 15000)
                    if fifo_ok:
                        var bound: Array = lsp.get_diagnostics_for_generation(fifo_uri, fg)
                        var saw_error := false
                        for d in bound:
                            if d is Dictionary and int(d.get("severity", 0)) == 1:
                                var d_range: Dictionary = d.get("range", {})
                                var d_start: Dictionary = d_range.get("start", {})
                                if int(d_start.get("line", -1)) == 5:
                                    saw_error = true
                        fifo_ok = saw_error
                    _step("fifo_survives_completion", fifo_ok, "gen=" + str(fg))
                
                    # Disabled plugin: the resident language instance must keep answering the
                    # safe degraded shape (UNINSTALLED entry-point contract).
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var resident: ScriptLanguage = _service().get_language_instance()
                    var dis: Dictionary = resident._complete_code("extends Node\\n" + sentinel, body_path, null)
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("complete_disabled_safe", _is_degraded_completion(dis), str(dis))
                
                    # Post-cycle sanity: the language-level `_validate` still surfaces LSP
                    # errors on a fresh URI after a disable/enable that followed completion
                    # traffic (the cycle itself disconnects and re-handshakes the client; the
                    # retry window absorbs the reconnect).
                    var health_path := "res://gd3_complete_health.gd3"
                    var health_source := "extends Node\\n\\nfunc broken( -> void:\\n    pass\\n"
                    _write_text_file(health_path, health_source)
                    var health_lang := _find_gd3_language()
                    var health_ok := false
                    if health_lang != null:
                        var health_result := await _validate_until_errors(health_lang, health_source, health_path)
                        health_ok = not (health_result.get("errors", []) as Array).is_empty()
                    _step("validate_still_healthy", health_ok)
                
                    for p in [body_path, member_path, hint_path, cjk_path, health_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                    _step("survived", true)
                """;
    }

    /// Diagnostic-visibility mode. Kept in a separate text block only because of
    /// the 64KB literal limit — the concatenation must reproduce one continuous GDScript
    /// source, so this block starts with the blank line that separated the sections.
    private static String driverPluginRevalidate() {
        return """
                
                # ---------------- diagnostic visibility ----------------
                
                # Observation anchor: the language's guard-passing `_validate` invocation count.
                # The acceptance chain is "merge → pump → plugin relay → ScriptTextEditor
                # ._validate_script → language._validate", so a post-merge counter advance with
                # no driver-side validation call IS the revalidation. (Editor-signal-level
                # observation via CodeTextEditor.validate_script connections proved unreliable
                # for relay-originated emissions in this nested context; the counter reads the
                # production effect directly.)
                func _lang_validate_count() -> int:
                    var l := _find_gd3_language()
                    if l == null:
                        return -1
                    return l.validate_call_count()
                
                func _wait_validate_advance(baseline: int, max_frames: int) -> bool:
                    var frames := 0
                    while _lang_validate_count() <= baseline and frames < max_frames:
                        await get_tree().process_frame
                        frames += 1
                    return _lang_validate_count() > baseline
                
                # The editor idle beat (one-shot per text change: 1.5s clean / 0.5s once errors
                # are displayed — `set_error_count` switches the cadence, 4.5 code_editor.cpp)
                # also advances the counter. The windows stay unambiguous per direction:
                # errors-present changes have their idle (0.5s) strictly before the merge
                # (≥0.8s debounce), so a detection-time baseline is post-idle; the clean→error
                # step instead settles PAST the 1.5s idle first (its beat lands after the merge
                # otherwise and would false-pass the window), letting that idle validation push
                # the version itself.
                var _last_text_change_msec: int = 0
                
                func _settle_past_idle() -> void:
                    var deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() - _last_text_change_msec < 1800 \\
                            and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                
                # Locates the gdcc plugin's dock: editor plugins are siblings of this driver
                # under the same parent, and the gdcc plugin keeps the dock in `_dock`.
                func _find_gdcc_dock() -> Variant:
                    var parent := get_parent()
                    if parent == null:
                        return null
                    for sib in parent.get_children():
                        if sib == self or not (sib is EditorPlugin):
                            continue
                        var sib_script: Script = sib.get_script()
                        if sib_script != null and str(sib_script.resource_path).ends_with("addons/gdcc/plugin.gd"):
                            return sib.get("_dock")
                    return null
                
                """;
    }

    private static String driverPluginTarget() {
        return """
                
                func _wait_target(service: Node, target: String, path: String, version: int) -> bool:
                    var deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < deadline:
                        if service.godot_target() == target and service.is_diag_ready() \\
                                and service.is_diag_version_current(path, version):
                            var reply: Dictionary = await service.rpc_client().get_compile_options(service.get_diag_module_id()).completed
                            return reply["ok"] and reply["result"]["godotVersion"] == target
                        await get_tree().process_frame
                    return false
                
                func _wait_target_marker(edit: CodeEdit, expected: bool) -> bool:
                    var deadline := Time.get_ticks_msec() + 8000
                    while Time.get_ticks_msec() < deadline:
                        if (edit.get_line_background_color(3).a > 0.0) == expected:
                            return true
                        await get_tree().process_frame
                    return false
                
                func _run_legacy_target_mode() -> void:
                    var service := _service()
                    var dock: Variant = _find_gdcc_dock()
                    var manager: Variant = dock._manager
                    var plugin: Variant = manager.get_parent()
                    var toolbar: Variant = plugin._build_toolbar
                    TranslationServer.get_or_add_domain(plugin.TRANSLATION_DOMAIN).set_locale_override("en")
                    if Engine.get_version_info().hex < 0x040800:
                        toolbar._godot_version.item_selected.emit(2)
                    service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", int(_config["rpc_port"]))
                    var deadline := Time.get_ticks_msec() + 15000
                    while not toolbar._version_label.text.contains("0.0.3") and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    toolbar._open_menu()
                    dock._refresh_status()
                    var warning: String = toolbar._warning_label.text
                    _step("target_rejected", not service.is_diag_ready() and service.godot_target() == "V480" \\
                            and toolbar._build_button.disabled and toolbar._warning_row.visible \\
                            and warning.contains("4.8.0") and warning.contains("4.5.1") and warning.contains("Update") \\
                            and toolbar._build_button.tooltip_text == warning and dock._status_label.text.contains("4.8.0") \\
                            and toolbar._version_label.text.contains("0.0.3") and not toolbar._godot_version.disabled,
                            str([service.diag_channel_status(), toolbar._build_button.tooltip_text, warning, dock._status_label.text]))
                    toolbar._godot_version.item_selected.emit(1)
                    deadline = Time.get_ticks_msec() + 15000
                    while toolbar._build_button.disabled and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    _step("target_recovered", service.is_diag_ready() and service.godot_target() == "V451" \\
                            and not toolbar._build_button.disabled and not toolbar._warning_row.visible \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts", toolbar._build_button.tooltip_text)
                    toolbar._popup.hide()
                
                func _run_target_mode() -> void:
                    var service := _service()
                    var manager: Variant = _find_gdcc_dock()._manager
                    var plugin: Variant = manager.get_parent()
                    var toolbar: Variant = plugin._build_toolbar
                    var selector: OptionButton = toolbar._godot_version
                    var modern: bool = Engine.get_version_info().hex >= 0x040800
                    var setting := "gdcc/build/godot_version"
                    var path := "res://target_probe.gd3"
                    var source := "class_name TargetProbe\\nextends Node\\nfunc reciprocal(v: Vector2) -> Vector2:\\n    return v.inverse()\\n"
                    _write_text_file(path, source)
                    # The 4.5 GDScript server independently rejects inverse(), regardless of
                    # gdcc's target. Isolate the gdcc marker there; keep both services on 4.8.
                    var lsp := int(_config["lsp_port"] if modern else _config["closed_port"])
                    service.install(EditorInterface, "127.0.0.1", lsp, "127.0.0.1", int(_config["rpc_port"]))
                    service.notify_filesystem_changed()
                    var edit := await _open_in_script_editor(path)
                    var auto_ready := await _wait_target(service, "V480" if modern else "V451", path, 1)
                    _step("auto_target", auto_ready and edit != null and selector.selected == 0 \\
                            and selector.text.contains("4.8.0" if modern else "4.5.1"), selector.text)
                    if not auto_ready or edit == null:
                        return
                    selector.item_selected.emit(1)
                    var config := ConfigFile.new()
                    _step("persisted_target", config.load("res://project.godot") == OK \\
                            and config.get_value("gdcc", "build/godot_version", "") == "4.5.1")
                    var old_ready := await _wait_target(service, "V451", path, 1)
                    _step("old_api", old_ready and await _wait_target_marker(edit, true) \\
                            and str(service.gdcc_diagnostics_for(path, 1)).contains("inverse"), str(service.gdcc_diagnostics_for(path, 1)))
                
                    # A full round needs no uploads. Switch after enqueueing analyze, before
                    # the serialized HTTP client can deliver it. The ping fences that reply.
                    service.scheduler().request_full_reanalysis()
                    var deadline := Time.get_ticks_msec() + 5000
                    while not service.scheduler().flight_active() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var analyzing: bool = service.scheduler().flight_active()
                    selector.item_selected.emit(2)
                    plugin._on_project_settings_changed()
                    await service.rpc_client().ping().completed
                    _step("analysis_switch", analyzing and not service.is_diag_version_current(path, 1))
                    var new_ready := await _wait_target(service, "V480", path, 1)
                    _step("new_api", new_ready and service.gdcc_diagnostics_for(path, 1).is_empty() \\
                            and await _wait_target_marker(edit, false),
                            str([new_ready, service.gdcc_diagnostics_for(path, 1), service.lsp_diagnostics_for(path), edit.get_line_background_color(3)]))
                
                    deadline = Time.get_ticks_msec() + 15000
                    while (not manager.can_start_action() or not manager.is_server_connected() \\
                            or (modern and manager.build_warning() != "")) and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var warnings: Array = []
                    manager.log_message.connect(func(message: String): warnings.append(message))
                    # The native settings window remains editable while Build waits for source sync.
                    if modern:
                        ProjectSettings.set_setting.call_deferred(setting, "4.5.1")
                    await manager.build_project()
                    var descriptor := ConfigFile.new()
                    if modern:
                        deadline = Time.get_ticks_msec() + 20000
                        while manager.is_building() and Time.get_ticks_msec() < deadline:
                            await get_tree().process_frame
                        _step("target_build", not manager.last_build_failed and ClassDB.class_exists("TargetProbe") \\
                                and descriptor.load("res://bin/gdcc.gdextension") == OK \\
                                and descriptor.get_value("configuration", "compatibility_minimum") == "4.8", str(warnings))
                    else:
                        _step("target_build", str(warnings).contains("4.8") and toolbar._build_button.tooltip_text.contains("4.8") \\
                                and not DirAccess.dir_exists_absolute("res://bin") \\
                                and not DirAccess.dir_exists_absolute("res://.godot/gdcc"), str(warnings))
                
                    # Pause the reply to a successful create on the server. The independent
                    # control client can release it while the diagnostics client is blocked.
                    var control := GdccRpcClient.new()
                    add_child(control)
                    control.host = "127.0.0.1"
                    control.port = int(_config["rpc_port"])
                    var applied: bool = not modern or await _wait_target(service, "V451", path, 1)
                    var intermediate := "4.8.0" if modern else "4.5.1"
                    var restored := "4.5.1" if modern else "4.8.0"
                    await control.call_rpc("test.arm", {}).completed
                    ProjectSettings.set_setting(setting, intermediate)
                    var held: Dictionary = await control.call_rpc("test.created", {}).completed
                    ProjectSettings.set_setting(setting, restored)
                    plugin._on_project_settings_changed()
                    await control.call_rpc("test.release", {}).completed
                    var ready := await _wait_target(service, "V451" if modern else "V480", path, 1)
                    var trace: Dictionary = await control.call_rpc("test.trace", {}).completed
                    _step("create_switch", applied and held.get("result") == true and ready \\
                            and trace.get("result") == ["module.create", "module.delete", "module.create"], str(trace))
                    _step("unchanged_source", edit.text == source and FileAccess.get_file_as_string(path) == source \\
                            and service.registry().live_version(path) == 1)
                    var module_id: String = service.get_diag_module_id()
                    ProjectSettings.set_setting(setting, intermediate)
                    plugin._on_project_settings_changed()
                    service.uninstall()
                    var remaining: Dictionary = await service.rpc_client().call_rpc("module.get", {"moduleId": module_id}).completed
                    _step("uninstall_after_switch", not remaining["ok"] and remaining["error"]["code"] == -32000, str(remaining))
                    control.queue_free()
                    _step("survived", true)
                
                """;
    }

    private static String driverPluginBuildToolbar() {
        return """
                func _project_settings_labels(toolbar: Variant) -> Dictionary:
                    var labels: Dictionary = {}
                    var items: Array = [toolbar._settings_sections.get_root()]
                    while not items.is_empty():
                        var item: TreeItem = items.pop_back()
                        if item != null:
                            labels[str(item.get_metadata(0))] = item.get_text(0)
                            items.append_array(item.get_children())
                    for property in toolbar._settings_dialog.find_children("*", "EditorProperty", true, false):
                        labels[str(property.get_edited_property()).get_file()] = property.label
                    return labels
                
                func _select_project_settings_section(toolbar: Variant, section: String) -> bool:
                    var items: Array = [toolbar._settings_sections.get_root()]
                    while not items.is_empty():
                        var item: TreeItem = items.pop_back()
                        if item != null:
                            if str(item.get_metadata(0)) == section:
                                item.select(0)
                                toolbar._settings_sections.item_selected.emit()
                                return true
                            items.append_array(item.get_children())
                    return false
                
                # Verify the shared editor views against the real title bar and settings dialog.
                func _run_build_toolbar_mode() -> void:
                    var dock: Variant = _find_gdcc_dock()
                    if dock == null:
                        _step("shared_manager", false, "dock missing")
                        return
                    var manager: Variant = dock._manager
                    var plugin: Variant = manager.get_parent()
                    var toolbar: Variant = plugin.get("_build_toolbar")
                    var translation_domain := TranslationServer.get_or_add_domain(plugin.TRANSLATION_DOMAIN)
                    translation_domain.set_locale_override("en")
                    toolbar._refresh_state()
                    dock._refresh_status()
                    _step("shared_manager", toolbar != null and toolbar._manager == manager \\
                            and manager.name == "GdccProjectManager" and manager.is_inside_tree())
                    if toolbar == null:
                        return
                    var title_bar: Node = toolbar.get_parent()
                    var run_bar: Node = null
                    for child in title_bar.get_children():
                        if child.is_class("EditorRunBar"):
                            run_bar = child
                    _step("toolbar_position", run_bar != null and toolbar.get_index() + 1 == run_bar.get_index())
                    plugin._show_build_log()
                    var layout_service := _service()
                    layout_service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", int(_config["rpc_port"]))
                    for _i in range(400):
                        if manager.is_server_connected():
                            break
                        await get_tree().create_timer(0.05).timeout
                    dock._refresh_status()
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var status_rect: Rect2 = dock._status_label.get_global_rect()
                    var clear_rect: Rect2 = dock._clear_button.get_global_rect()
                    var log_rect: Rect2 = dock._log_output.get_global_rect()
                    _step("dock_layout", dock._status_label.visible and dock._clear_button.visible \\
                            and status_rect.end.x <= clear_rect.position.x and dock._clear_button.icon != null \\
                            and status_rect.end.y <= log_rect.position.y and clear_rect.end.y <= log_rect.position.y \\
                            and not dock._disconnected.visible and dock._log_output.visible \\
                            and dock._status_label.autowrap_mode == TextServer.AUTOWRAP_OFF \\
                            and not dock._status_label.text.contains("\\n") and not dock._log_output.editable \\
                            and dock._log_output.size_flags_vertical == Control.SIZE_EXPAND_FILL \\
                            and abs(log_rect.end.y - dock.get_global_rect().end.y) <= 1.0)
                    var previous_log: String = dock._log_output.text
                    dock._log_output.text = ("wide log ".repeat(300) + "\\n").repeat(6)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var minimum_rows: bool = dock._log_output.get_visible_line_count() >= 6 \\
                            and dock._log_output.get_h_scroll_bar().visible \\
                            and dock._log_output.custom_minimum_size.y \\
                            - dock._log_output.get_theme_stylebox("normal").get_minimum_size().y \\
                            - dock._log_output.get_h_scroll_bar().get_combined_minimum_size().y \\
                            >= 6 * dock._log_output.get_line_height()
                    var initial_minimum: float = dock._log_output.custom_minimum_size.y
                    var font_size: int = dock._log_output.get_theme_font_size("font_size")
                    dock._log_output.add_theme_font_size_override("font_size", font_size + 8)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    minimum_rows = minimum_rows and dock._log_output.get_visible_line_count() >= 6 \\
                            and dock._log_output.custom_minimum_size.y > initial_minimum
                    dock._log_output.remove_theme_font_size_override("font_size")
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("dock_minimum_rows", minimum_rows and dock._log_output.get_visible_line_count() >= 6 \\
                            and dock._log_output.custom_minimum_size.y == initial_minimum)
                    dock._log_output.text = previous_log
                    var service := _service()
                    service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", int(_config["rpc_port"]))
                    var ready_deadline := Time.get_ticks_msec() + 20000
                    while (not manager.can_start_action() or manager.build_warning() != "") and Time.get_ticks_msec() < ready_deadline:
                        await get_tree().process_frame
                    # A fresh hidden popup must size correctly before any container layout pass.
                    var cold_toolbar: Variant = toolbar.get_script().new()
                    cold_toolbar.setup(manager)
                    add_child(cold_toolbar)
                    var popup_content: Control = cold_toolbar._version_label.get_parent().get_parent()
                    var first_content_height: float = popup_content.get_combined_minimum_size().y
                    var first_size: Vector2i = cold_toolbar._popup.get_contents_minimum_size()
                    cold_toolbar._popup.popup(Rect2i(Vector2i.ZERO, first_size))
                    var opened_content_height: float = popup_content.size.y
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var settled_content_height: float = popup_content.get_combined_minimum_size().y
                    # Window dimensions include shadows only while visible; measure the content instead.
                    _step("popup_first_open_size", abs(first_content_height - settled_content_height) <= 1 \\
                            and abs(opened_content_height - settled_content_height) <= 1 \\
                            and abs(popup_content.size.y - settled_content_height) <= 1,
                            "first=" + str(first_content_height) + " opened=" + str(opened_content_height) \\
                            + " settled=" + str(settled_content_height) + " actual=" + str(popup_content.size.y))
                    cold_toolbar._popup.hide()
                    var reopened_min: Vector2i = cold_toolbar._popup.get_contents_minimum_size()
                    cold_toolbar._popup.popup(Rect2i(Vector2i.ZERO, reopened_min))
                    await get_tree().process_frame
                    _step("popup_reopen_size", abs(popup_content.size.y - settled_content_height) <= 1,
                            str([first_size, reopened_min, cold_toolbar._popup.size, cold_toolbar._popup.get_contents_minimum_size(),
                            settled_content_height, popup_content.size, popup_content.get_combined_minimum_size()]))
                    cold_toolbar._popup.hide()
                    cold_toolbar.free()
                    var button_viewport: Viewport = toolbar._menu_button.get_viewport()
                    var click_position: Vector2 = toolbar._menu_button.get_global_rect().get_center()
                    var motion := InputEventMouseMotion.new()
                    motion.position = click_position
                    button_viewport.push_input(motion, true)
                    for pressed in [true, false]:
                        var click := InputEventMouseButton.new()
                        click.button_index = MOUSE_BUTTON_LEFT
                        click.position = click_position
                        click.pressed = pressed
                        button_viewport.push_input(click, true)
                    var mouse_opened: bool = toolbar._popup.visible
                    toolbar._popup.hide()
                    _step("menu_focus", mouse_opened and toolbar._menu_button.focus_mode == Control.FOCUS_ACCESSIBILITY \\
                            and not toolbar._menu_button.has_focus() and toolbar._build_button.focus_mode == Control.FOCUS_ACCESSIBILITY)
                    # Drain the mouse-open popup's deferred hide before reopening it.
                    await get_tree().process_frame
                    toolbar._menu_button.pressed.emit()
                    _step("menu_contents", toolbar._popup.visible and toolbar._build_button.text == "Build" \\
                            and toolbar._build_button.icon != null and toolbar._menu_button.icon != null \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts" \\
                            and not toolbar._last_failure_label.visible \\
                            and toolbar._settings_button.size_flags_horizontal == Control.SIZE_EXPAND_FILL \\
                            and toolbar._last_build_label.text.contains("Last successful build") \\
                            and toolbar._popup.theme == EditorInterface.get_editor_theme())
                    var saved_script := GdccScript.new()
                    saved_script._set_source_code("extends RefCounted\\n")
                    manager._refresh_diagnostics_module()
                    var save_marker_ok: bool = toolbar._build_button.text == "Build"
                    var save_error: int = ResourceSaver.save(saved_script, "res://gdcc_build_status.gd3", 0)
                    var save_deadline := Time.get_ticks_msec() + 3000
                    while toolbar._build_button.text != "Build*" and Time.get_ticks_msec() < save_deadline:
                        await get_tree().process_frame
                    save_marker_ok = save_marker_ok and save_error == OK and toolbar._build_button.text == "Build*" \\
                            and manager.last_source_save_time > manager.last_compile_time
                    manager.last_compile_time = manager.last_source_save_time
                    manager.state_changed.emit()
                    save_marker_ok = save_marker_ok and toolbar._build_button.text == "Build"
                    manager.last_compile_time -= 0.001
                    manager.state_changed.emit()
                    save_marker_ok = save_marker_ok and toolbar._build_button.text == "Build*"
                    _step("saved_changes_marker", save_marker_ok)
                    var last_save: float = service.last_script_save_time()
                    var bad_save: int = ResourceSaver.save(saved_script, "res://no_such_dir/status.gd3", 0)
                    var unrelated := GDScript.new()
                    unrelated.source_code = "extends RefCounted\\n"
                    var unrelated_save: int = ResourceSaver.save(unrelated, "res://gdcc_unrelated.gd", 0)
                    _step("save_failure_unchanged", bad_save != OK and unrelated_save == OK \\
                            and service.last_script_save_time() == last_save)
                    manager._set_last_build_failed(true)
                    var failed_status: bool = toolbar._build_button.text == "Build*" \\
                            and toolbar._build_button.icon == toolbar.get_theme_icon("StatusError", "EditorIcons") \\
                            and toolbar._build_button.icon_alignment == HORIZONTAL_ALIGNMENT_RIGHT \\
                            and toolbar._last_failure_label.visible and toolbar._last_failure_label.text == "Last build failed" \\
                            and toolbar._last_failure_label.get_theme_color("font_color") == toolbar.get_theme_color("error_color", "Editor") \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts [last build failed]"
                    manager._set_last_build_failed(false)
                    manager.last_compile_time = last_save
                    manager.state_changed.emit()
                    _step("build_failure_status", failed_status and not toolbar._last_failure_label.visible \\
                            and toolbar._build_button.text == "Build" \\
                            and toolbar._build_button.icon_alignment == HORIZONTAL_ALIGNMENT_LEFT \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts")
                    var relative_units := true
                    for sample in [[-1, "0s ago"], [0, "0s ago"], [59, "59s ago"],
                            [60, "1min ago"], [89, "1min ago"], [90, "1.5min ago"],
                            [599, "9.5min ago"], [600, "10min ago"], [659, "10min ago"],
                            [660, "11min ago"], [3599, "59min ago"], [3600, "1h ago"],
                            [5399, "1h ago"], [5400, "1.5h ago"], [86399, "23.5h ago"],
                            [86400, "1d ago"], [129599, "1d ago"], [129600, "1.5d ago"],
                            [172800, "2d ago"], [216000, "2.5d ago"]]:
                        relative_units = relative_units and manager.relative_time_text(sample[0]) == sample[1]
                    _step("relative_time_units", relative_units)
                    var saved_build_time: int = manager.last_build_time
                    manager.last_build_time = 0
                    manager.state_changed.emit()
                    var relative_refresh: bool = dock._status_label.text.contains("Build: Never") \\
                            and toolbar._last_build_label.text == "Last successful build: Never"
                    manager.last_build_time = int(Time.get_unix_time_from_system()) + 90
                    manager.state_changed.emit()
                    relative_refresh = relative_refresh and dock._status_label.text.contains("Build: 0s ago") \\
                            and toolbar._last_build_label.text == "Last successful build: 0s ago"
                    manager.last_build_time = int(Time.get_unix_time_from_system()) - 89
                    manager.state_changed.emit()
                    relative_refresh = relative_refresh and dock._status_label.text.contains("Build: 1min ago") \\
                            and toolbar._last_build_label.text == "Last successful build: 1min ago"
                    # No state signal: both visible views must age on their timers while idle.
                    await get_tree().create_timer(2.2).timeout
                    _step("relative_time_refresh", relative_refresh and toolbar._popup.visible \\
                            and dock._status_label.text.contains("Build: 1.5min ago") \\
                            and toolbar._last_build_label.text == "Last successful build: 1.5min ago")
                    manager.last_build_time = saved_build_time
                    manager.state_changed.emit()
                    var version_deadline := Time.get_ticks_msec() + 15000
                    while manager.server_version == "Not connected" and Time.get_ticks_msec() < version_deadline:
                        await get_tree().process_frame
                    _step("server_version", not manager.server_version.begins_with("Unavailable") \\
                            and manager.server_version != "Not connected" and toolbar._version_label.text.contains(manager.server_version), manager.server_version)
                    var probe := GdccRpcClient.new()
                    add_child(probe)
                    probe.host = "127.0.0.1"
                    probe.port = int(_config["rpc_port"])
                    var available: Dictionary = await probe.call_rpc("server.availableCCompilerKinds", {}).completed
                    var backend_options: bool = available["ok"] and manager.available_c_compiler_kinds == available["result"] \\
                            and toolbar._backend.item_count == available["result"].size() + 1 \\
                            and toolbar._backend.get_item_text(0) == "Auto" and toolbar._backend.selected == 0 \\
                            and toolbar._backend.get_item_metadata(0) == "AUTO" and not toolbar._warning_row.visible \\
                            and not toolbar._build_button.disabled
                    for index in range(1, toolbar._backend.item_count):
                        backend_options = backend_options and toolbar._backend.get_item_metadata(index) == available["result"][index - 1]
                        var labels := {"JUSTCLANG": "Clang (Builtin)", "TINY_CC": "TinyCC (Builtin)", "ZIG_CC": "Zig"}
                        backend_options = backend_options and toolbar._backend.get_item_text(index) == labels[available["result"][index - 1]]
                    _step("backend_options", backend_options, str(available))
                    await _check_platform_selector(toolbar, manager)
                    probe.queue_free()
                    toolbar._backend.item_selected.emit(1)
                    var selected_config := ConfigFile.new()
                    var chosen: String = toolbar._backend.get_item_metadata(1)
                    var selection_saved: bool = selected_config.load("res://project.godot") == OK \\
                            and selected_config.get_value("gdcc", "build/c_compiler_kind", "") == chosen \\
                            and ProjectSettings.get_setting("gdcc/build/c_compiler_kind") == chosen
                    toolbar._backend.item_selected.emit(0)
                    await get_tree().process_frame
                    _step("backend_selection", selection_saved and toolbar._backend.selected == 0 \\
                            and ProjectSettings.get_setting("gdcc/build/c_compiler_kind") == "AUTO")
                    var saved_kinds: Array = manager.available_c_compiler_kinds.duplicate()
                    manager._set_last_build_failed(true)
                    manager.available_c_compiler_kinds.clear()
                    manager.state_changed.emit()
                    var no_backend: bool = toolbar._build_button.disabled and toolbar._backend.disabled \\
                            and toolbar._build_button.tooltip_text == "No compilation backend available" \\
                            and toolbar._backend.item_count == 1 and toolbar._warning_row.visible \\
                            and toolbar._warning_label.text == "No compilation backends are available." \\
                            and toolbar._warning_icon.get_global_rect().end.x <= toolbar._warning_label.get_global_rect().position.x \\
                            and toolbar._warning_icon.texture != null \\
                            and toolbar._warning_label.get_theme_color("font_color") \\
                            == toolbar.get_theme_color("warning_color", "Editor")
                    toolbar._build_button.pressed.emit()
                    _step("backend_unavailable", no_backend and manager._current_task_id == -1 and manager._busy_count == 0)
                    manager.available_c_compiler_kinds.assign(saved_kinds)
                    manager._compiler_warning = "Could not query compilation backends."
                    manager.state_changed.emit()
                    _step("backend_query_failure", toolbar._warning_row.visible and toolbar._build_button.disabled \\
                            and toolbar._build_button.tooltip_text == "No compilation backend available" \\
                            and toolbar._warning_label.text == manager._compiler_warning)
                    manager._compiler_warning = ""
                    manager.state_changed.emit()
                    version_deadline = Time.get_ticks_msec() + 15000
                    while (manager._version_busy or not service.is_diag_ready()) and Time.get_ticks_msec() < version_deadline:
                        await get_tree().process_frame
                    var build_endpoint := [manager._client.host, manager._client.port]
                    manager.refresh_server_version()
                    var version_inflight: bool = manager._version_busy
                    var reload_error: int = manager.get_script().reload(true)
                    service.retarget_rpc_endpoint("127.0.0.1", int(_config["closed_port"]))
                    # Drive the real status tick rather than race its one-second timer.
                    manager._refresh_diagnostics_module()
                    version_deadline = Time.get_ticks_msec() + 15000
                    while manager._version_busy and Time.get_ticks_msec() < version_deadline:
                        await get_tree().process_frame
                    _step("version_endpoint_isolation", reload_error == OK and version_inflight and not manager._version_busy \\
                            and manager.server_version == "Not connected" \\
                            and toolbar._version_label.text == "GDCC: Not connected" \\
                            and [manager._client.host, manager._client.port] == build_endpoint,
                            "inflight=" + str(version_inflight) + " reload_error=" + str(reload_error) \\
                            + " version=" + manager.server_version)
                    _step("backend_disconnected", toolbar._build_button.disabled and toolbar._warning_row.visible \\
                            and toolbar._build_button.tooltip_text == "Cannot connect to the GDCC compilation server" \\
                            and toolbar._warning_label.text == "Compilation server is not connected." \\
                            and manager.available_c_compiler_kinds.is_empty())
                    manager._set_last_build_failed(false)
                    service.retarget_rpc_endpoint("127.0.0.1", int(_config["rpc_port"]))
                    # Channel recovery may need the lifecycle's 30s hook timeout plus a retry.
                    var reconnected_ready: bool = await _wait_diag_ready(service, 45.0)
                    manager._refresh_diagnostics_module()
                    ready_deadline = Time.get_ticks_msec() + 20000
                    while manager.build_warning() != "" and Time.get_ticks_msec() < ready_deadline:
                        await get_tree().process_frame
                    _step("backend_reconnected", reconnected_ready and manager.build_warning() == "" \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts" \\
                            and not toolbar._build_button.disabled and not toolbar._warning_row.visible \\
                            and manager.available_c_compiler_kinds == saved_kinds,
                            "ready=" + str(reconnected_ready) + " warning=" + manager.build_warning() \\
                            + " channel=" + str(service.diag_channel_status()) \\
                            + " metadata_busy=" + str(manager._version_busy) \\
                            + " metadata_endpoint=" + str(manager._version_endpoint) \\
                            + " metadata_age_ms=" + str(Time.get_ticks_msec() - manager._server_refresh_msec) \\
                            + " action_busy=" + str(manager._busy_count))
                    var game_locale := TranslationServer.get_locale()
                    var editor_domain := TranslationServer.get_or_add_domain(&"godot.editor")
                    var editor_build: String = editor_domain.translate("Build")
                    translation_domain.set_locale_override("zh_CN")
                    toolbar.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    dock.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    manager._set_last_build_failed(true)
                    var chinese_ok: bool = toolbar._build_button.text == "构建" \\
                            and toolbar._build_button.tooltip_text == "编译gdcc脚本[上次编译出错]" \\
                            and toolbar._last_failure_label.atr(toolbar._last_failure_label.text) == "上次构建失败" \\
                            and toolbar._settings_button.atr(toolbar._settings_button.text) == "GDCC 项目设置" \\
                            and toolbar._backend.atr(toolbar._backend.get_item_text(0)) == "自动" \\
                            and toolbar._backend.atr("Clang (Builtin)") == "Clang（内置）" \\
                            and toolbar._backend.atr("TinyCC (Builtin)") == "TinyCC（内置）" \\
                            and toolbar._backend.atr(toolbar._backend.tooltip_text).contains("内置 Clang") \\
                            and toolbar._optimization.atr(toolbar._optimization.get_item_text(0)) == "调试" \\
                            and toolbar._optimization.atr(toolbar._optimization.get_item_text(1)) == "发布" \\
                            and toolbar._strict_mode.atr(toolbar._strict_mode.text) == "严格模式" \\
                            and dock._clear_button.atr(dock._clear_button.tooltip_text) == "清空 GDCC 输出" \\
                            and dock._status_label.text.contains("诊断：") \\
                            and toolbar._last_build_label.text.begins_with("上次成功构建：") \\
                            and toolbar._godot_version.get_item_text(0) == ("自动（4.8.0）" if Engine.get_version_info().hex >= 0x040800 else "自动（4.5.1）") \\
                            and toolbar._target_platform.get_item_text(0) == "Native (%s %s)" % [OS.get_name(), Engine.get_architecture_name()] \\
                            and manager.relative_time_text(90) == "1.5分钟前" \\
                            and manager.relative_time_text(5400) == "1.5小时前" \\
                            and manager.relative_time_text(129600) == "1.5天前" \\
                            and toolbar._popup.get_translation_domain() == plugin.TRANSLATION_DOMAIN \\
                            and service.get_translation_domain() == plugin.TRANSLATION_DOMAIN
                    var raw_version: String = manager.server_version
                    manager.server_version = "Unknown (raw-branch deadbeef)"
                    chinese_ok = chinese_ok and manager.server_version_text() == "未知 (raw-branch deadbeef)"
                    manager.server_version = "Unavailable: raw message 50%"
                    chinese_ok = chinese_ok and manager.server_version_text() == "不可用：raw message 50%"
                    manager.server_version = raw_version
                    manager._log("module created: %s", ["raw: 50%"])
                    manager._log_error("compile start", {"error": {"code": -1, "message": "raw message 50%"}})
                    chinese_ok = chinese_ok and dock._log_output.text.contains("模块已创建：raw: 50%") \\
                            and dock._log_output.text.contains("启动编译失败 [-1]：raw message 50%")
                    manager._compiler_warning = "Could not query compilation backends."
                    manager.state_changed.emit()
                    chinese_ok = chinese_ok and toolbar._warning_label.text == "无法查询编译后端。" \\
                            and toolbar._build_button.tooltip_text == "无可用编译后端"
                    manager._compiler_warning = ""
                    manager.available_c_compiler_kinds.clear()
                    manager.state_changed.emit()
                    chinese_ok = chinese_ok and toolbar._warning_label.text == "无可用编译后端。"
                    manager.available_c_compiler_kinds.assign(saved_kinds)
                    manager._service = null
                    manager.state_changed.emit()
                    chinese_ok = chinese_ok and toolbar._build_button.tooltip_text == "无法连接gdcc编译服务器"
                    manager._service = service
                    manager._set_last_build_failed(false)
                    chinese_ok = chinese_ok and toolbar._build_button.tooltip_text == "编译gdcc脚本"
                    manager._build_in_progress = true
                    manager.state_changed.emit()
                    chinese_ok = chinese_ok and toolbar._build_button.text.begins_with("正在构建 ")
                    manager._build_in_progress = false
                    manager.state_changed.emit()
                    _step("localization_chinese", chinese_ok, toolbar._build_button.tooltip_text + " | " + dock._status_label.text)
                    toolbar._popup.hide()
                    plugin._show_build_log()
                    await get_tree().process_frame
                    var hover := InputEventMouseMotion.new()
                    hover.position = dock._clear_button.get_global_rect().get_center()
                    dock._clear_button.get_viewport().push_input(hover, true)
                    var tooltip_label: Label = null
                    var tooltip_deadline := Time.get_ticks_msec() + 3000
                    while tooltip_label == null and Time.get_ticks_msec() < tooltip_deadline:
                        for child in dock._clear_button.get_children():
                            if child is PopupPanel:
                                var labels: Array = child.find_children("*", "Label", true, false)
                                if not labels.is_empty():
                                    tooltip_label = labels[0]
                        await get_tree().process_frame
                    _step("localization_tooltip", tooltip_label != null and tooltip_label.can_auto_translate() \\
                            and tooltip_label.get_translation_domain() == plugin.TRANSLATION_DOMAIN \\
                            and tooltip_label.atr(tooltip_label.text) == "清空 GDCC 输出")
                    translation_domain.set_locale_override("fr")
                    toolbar.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    dock.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("localization_english_fallback", toolbar._build_button.text == "Build" \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts" \\
                            and toolbar._last_build_label.text.begins_with("Last successful build: ") \\
                            and toolbar._settings_button.atr(toolbar._settings_button.text) == "GDCC Project Settings" \\
                            and TranslationServer.get_locale() == game_locale and editor_domain.translate("Build") == editor_build)
                    translation_domain.set_locale_override("en")
                    toolbar._optimization.item_selected.emit(1)
                    toolbar._strict_mode.toggled.emit(true)
                    await get_tree().process_frame
                    var config := ConfigFile.new()
                    _step("project_options", config.load("res://project.godot") == OK \\
                            and ProjectSettings.get_setting("gdcc/build/optimization_level") == "RELEASE" \\
                            and config.get_value("gdcc", "build/optimization_level", "") == "RELEASE" \\
                            and ProjectSettings.get_setting("gdcc/build/strict_mode") == true)
                    manager._begin_busy()
                    var disabled: bool = toolbar._build_button.disabled and toolbar._optimization.disabled and toolbar._backend.disabled
                    disabled = disabled and toolbar._target_platform.disabled
                    toolbar._target_platform.item_selected.emit(_platform_index(toolbar, "WEB_WASM32"))
                    toolbar._optimization.item_selected.emit(0)
                    toolbar._backend.item_selected.emit(1)
                    toolbar._build_button.pressed.emit()
                    disabled = disabled and manager._busy_count == 1 and manager._current_task_id == -1 \\
                            and ProjectSettings.get_setting("gdcc/build/target_platform") == "AUTO" \\
                            and ProjectSettings.get_setting("gdcc/build/optimization_level") == "RELEASE" \\
                            and ProjectSettings.get_setting("gdcc/build/c_compiler_kind") == "AUTO"
                    manager.log_message.emit("output before clear")
                    dock._clear_button.pressed.emit()
                    var cleared: bool = dock._log_output.text == "" and not dock._clear_button.disabled \\
                            and manager._busy_count == 1 and toolbar._build_button.disabled
                    manager.log_message.emit("output after clear")
                    _step("output_clear", cleared and dock._log_output.text == "output after clear\\n")
                    manager._end_busy()
                    manager._pending_activation = {"deadline": Time.get_ticks_msec() + 10000}
                    manager.state_changed.emit()
                    disabled = disabled and toolbar._build_button.disabled and toolbar._target_platform.disabled and not manager.can_start_action()
                    manager._pending_activation.clear()
                    manager.state_changed.emit()
                    _step("shared_busy", disabled and not toolbar._build_button.disabled \\
                            and toolbar._build_button.text == "Build" and not toolbar.is_processing())
                    var spinner_codes := [0x280b, 0x2819, 0x2839, 0x2838, 0x283c, 0x2834, 0x2826, 0x2827, 0x2807, 0x280f]
                    manager._build_in_progress = true
                    manager._begin_busy()
                    var spinner_ok: bool = manager.is_building() and toolbar.is_processing() \\
                            and toolbar._build_button.text == "Building " + String.chr(spinner_codes[0])
                    toolbar._spinner_last_msec = Time.get_ticks_msec() + 1000
                    toolbar._process(0.0)
                    spinner_ok = spinner_ok and toolbar._spinner_index == 0
                    for index in range(1, 11):
                        toolbar._spinner_last_msec = Time.get_ticks_msec() - 1000
                        toolbar._process(0.0)
                        spinner_ok = spinner_ok and toolbar._build_button.text == "Building " + String.chr(spinner_codes[index % 10])
                    _step("build_spinner", spinner_ok)
                    saved_script._set_source_code("extends RefCounted\\n# saved during build\\n")
                    var during_save: int = ResourceSaver.save(saved_script, "res://gdcc_build_status.gd3", 0)
                    manager._refresh_diagnostics_module()
                    last_save = service.last_script_save_time()
                    _step("save_during_build", during_save == OK and manager.has_saved_changes() \\
                            and toolbar._build_button.text.begins_with("Building "))
                    manager._set_last_build_failed(true)
                    manager._pending_activation = {"deadline": Time.get_ticks_msec() + 10000}
                    manager._end_build()
                    _step("spinner_pending_activation", manager.is_building() and toolbar.is_processing() \\
                            and manager.last_build_failed \\
                            and toolbar._build_button.disabled and toolbar._build_button.text.begins_with("Building "))
                    manager._pending_activation["deadline"] = Time.get_ticks_msec() - 1
                    manager._poll_build_activation()
                    _step("activation_failure_state", manager.last_build_failed and toolbar._last_failure_label.visible \\
                            and EditorInterface.get_editor_settings().get_project_metadata("gdcc", "last_build_failed", false) \\
                            and toolbar._build_button.icon == toolbar.get_theme_icon("StatusError", "EditorIcons"))
                    _step("spinner_idle", not manager.is_building() and not toolbar.is_processing() \\
                            and toolbar._build_button.text == "Build*")
                    manager._set_last_build_failed(false)
                    manager.last_compile_time = last_save
                    manager.state_changed.emit()
                    toolbar._settings_button.pressed.emit()
                    await get_tree().process_frame
                    _step("settings_navigation", not toolbar._popup.visible and is_instance_valid(toolbar._settings_dialog) \\
                            and toolbar._settings_dialog.visible and toolbar._settings_filter != null \\
                            and toolbar._settings_filter.text == "gdcc" and toolbar._settings_sections != null \\
                            and toolbar._settings_sections.get_selected() != null \\
                            and toolbar._settings_sections.get_selected().get_metadata(0) == "gdcc/build")
                    dock.settings_requested.emit()
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("manual_server_settings", toolbar._settings_sections.get_selected().get_metadata(0) == "gdcc/compilation_server")
                    toolbar._settings_dialog.hide()
                    var setup_menu: PopupMenu = plugin._editor_setup_menu
                    var setup_menu_id: int = plugin.SETUP_MENU_ID
                    var menu_index := setup_menu.get_item_index(setup_menu_id)
                    var menu_count := setup_menu.item_count
                    setup_menu.remove_item(menu_index)
                    setup_menu.about_to_popup.emit()
                    plugin._ensure_editor_setup_menu()
                    dock._setup_dialog = dock.SetupDialogScript.new()
                    dock._setup_dialog.setup(manager)
                    dock.add_child(dock._setup_dialog)
                    # Hold initialization so opening the real window cannot contact GitHub.
                    dock._setup_dialog._busy = true
                    setup_menu.id_pressed.emit(setup_menu_id)
                    await get_tree().process_frame
                    var setup_instance: int = dock._setup_dialog.get_instance_id()
                    setup_menu.id_pressed.emit(setup_menu_id)
                    _step("editor_setup_menu", setup_menu.name == &"Editor" and setup_menu.item_count == menu_count \\
                            and setup_menu.get_item_index(setup_menu_id) >= 0 and dock._setup_dialog.visible \\
                            and dock._setup_dialog.get_instance_id() == setup_instance)
                    dock._setup_dialog.hide()
                    dock._setup_dialog._busy = false
                    toolbar._open_project_settings()
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var property_domain := TranslationServer.get_or_add_domain(&"godot.properties")
                    var property_domain_id: int = property_domain.get_instance_id()
                    var property_locale: String = property_domain.get_locale_override()
                    property_domain.set_locale_override("zh_CN")
                    var host_translation: String = property_domain.translate("Host")
                    get_tree().root.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var settings_labels: Dictionary = _project_settings_labels(toolbar)
                    var localized_settings: bool = settings_labels.get("gdcc/build") == "构建" \\
                            and not settings_labels.has("gdcc/server") \\
                            and settings_labels.get("gdcc/compilation_server") == "编译服务器" \\
                            and settings_labels.get("optimization_level") == "优化级别" \\
                            and settings_labels.get("target_platform") == "目标平台" \\
                            and settings_labels.get("web_coro_stack_kib") == "Web 协程 C 栈（KiB）" \\
                            and settings_labels.get("web_coro_asyncify_kib") == "Web 协程 Asyncify 缓冲区（KiB）" \\
                            and settings_labels.get("strict_mode") == "严格模式" \\
                            and settings_labels.get("c_compiler_kind") == "C 编译器类型"
                    for section in ["gdcc/compilation_server", "gdcc/sync"]:
                        localized_settings = _select_project_settings_section(toolbar, section) and localized_settings
                        await get_tree().process_frame
                        await get_tree().process_frame
                        settings_labels.merge(_project_settings_labels(toolbar), true)
                    localized_settings = localized_settings and settings_labels.get("launch_command") == "启动命令" \\
                            and settings_labels.get("excluded_globs") == "排除匹配模式" \\
                            and settings_labels.get("host") == host_translation \\
                            and property_domain.translate("Host") == host_translation \\
                            and ProjectSettings.get_setting("gdcc/build/optimization_level") == "RELEASE" \\
                            and ProjectSettings.get_setting("gdcc/build/c_compiler_kind") == "AUTO" \\
                            and ProjectSettings.get_setting("gdcc/build/strict_mode") == true
                    _step("settings_localization", localized_settings, str(settings_labels))
                    property_domain.set_locale_override("zh_Hans")
                    get_tree().root.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var alias_labels: Dictionary = _project_settings_labels(toolbar)
                    _step("settings_locale_aliases", TranslationServer.compare_locales("zh_CN", "zh_Hans") == 10 \\
                            and alias_labels.get("gdcc/build") == "构建" \\
                            and alias_labels.get("gdcc/compilation_server") == "编译服务器" \\
                            and alias_labels.get("excluded_globs") == "排除匹配模式", str(alias_labels))
                    property_domain.set_locale_override("zh_CN")
                    property_domain.remove_translation(plugin.CHINESE_SETTINGS_TRANSLATION)
                    var removed_translation: bool = property_domain.translate("Excluded Globs") == "Excluded Globs"
                    get_tree().root.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("settings_translation_restore", removed_translation \\
                            and property_domain.translate("Excluded Globs") == "排除匹配模式" \\
                            and _project_settings_labels(toolbar).get("excluded_globs") == "排除匹配模式")
                    property_domain.set_locale_override("en")
                    get_tree().root.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var english_labels: Dictionary = _project_settings_labels(toolbar)
                    _step("settings_english_fallback", english_labels.get("gdcc/build") == "Build" \\
                            and english_labels.get("gdcc/compilation_server") == "Compilation Server" \\
                            and english_labels.get("excluded_globs") == "Excluded Globs", str(english_labels))
                    property_domain.set_locale_override(property_locale)
                    get_tree().root.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                    if is_instance_valid(toolbar._settings_dialog):
                        toolbar._settings_dialog.hide()
                    # Existing installations persisted offset-free local datetime text.
                    var persisted_time := int(Time.get_unix_time_from_system()) - 5400
                    var legacy_time := Time.get_datetime_string_from_unix_time(persisted_time \\
                            + int(Time.get_time_zone_from_system()["bias"]) * 60).replace("T", " ")
                    EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_build_time", legacy_time)
                    EditorInterface.get_editor_settings().set_project_metadata("gdcc", "last_compile_time", manager.last_compile_time)
                    # Disabling midway through activation must not persist a successful result.
                    manager._pending_activation = {"deadline": Time.get_ticks_msec() + 10000}
                    var old_manager_id: int = manager.get_instance_id()
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    var leftover := false
                    for child in title_bar.get_children():
                        leftover = leftover or child.name == "GdccBuildToolbar"
                    _step("disabled_cleanup", not leftover and not is_instance_valid(manager) and not is_instance_valid(toolbar) \\
                            and not TranslationServer.has_domain(&"gdcc.editor") \\
                            and setup_menu.get_item_index(setup_menu_id) == -1 \\
                            and TranslationServer.has_domain(&"godot.properties") \\
                            and TranslationServer.get_or_add_domain(&"godot.properties").get_instance_id() == property_domain_id \\
                            and property_domain.translate("Excluded Globs") == "Excluded Globs")
                    ProjectSettings.set_setting("gdcc/server/host", "127.0.0.1")
                    ProjectSettings.set_setting("gdcc/server/port", int(_config["rpc_port"]))
                    ProjectSettings.set_setting("gdcc/compilation_server/host", null)
                    ProjectSettings.set_setting("gdcc/compilation_server/port", null)
                    ProjectSettings.set_setting("gdcc/compilation_server/launch_command", null)
                    var legacy_command := "gdcc serve --host {host} --port {port}"
                    ProjectSettings.set_setting("gdcc/server/launch_command", legacy_command)
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    var next_dock: Variant = _find_gdcc_dock()
                    var next_manager: Variant = next_dock._manager if next_dock != null else null
                    var next_toolbar: Variant = next_manager.get_parent().get("_build_toolbar") if next_manager != null else null
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    next_toolbar._refresh_state()
                    _step("reenabled_shared_manager", next_manager != null and next_toolbar != null \\
                            and next_toolbar._manager == next_manager and next_manager.get_instance_id() != old_manager_id \\
                            and next_manager.last_build_time == persisted_time \\
                            and next_manager.last_build_failed and next_toolbar._last_failure_label.visible \\
                            and setup_menu.get_item_index(setup_menu_id) >= 0 \\
                            and property_domain.get_instance_id() == property_domain_id \\
                            and next_manager.last_source_save_time == last_save and not next_manager.has_saved_changes() \\
                            and EditorInterface.get_editor_settings().get_project_metadata("gdcc", "last_build_time", 0) == persisted_time \\
                            and next_toolbar._last_build_label.text == "Last successful build: 1.5h ago")
                    _step("launch_command_migration", ProjectSettings.get_setting("gdcc/compilation_server/launch_command", "") == legacy_command \\
                            and not ProjectSettings.has_setting("gdcc/server/launch_command") \\
                            and next_manager.get_parent().get("_launcher")._read_launch_command() == legacy_command)
                    _step("server_endpoint_migration", next_manager.server_endpoint() == ["127.0.0.1", int(_config["rpc_port"])] \\
                            and ProjectSettings.get_setting("gdcc/compilation_server/host") == "127.0.0.1" \\
                            and ProjectSettings.get_setting("gdcc/compilation_server/port") == int(_config["rpc_port"]) \\
                            and not ProjectSettings.has_setting("gdcc/server/host") \\
                            and not ProjectSettings.has_setting("gdcc/server/port"))
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    ProjectSettings.set_setting("gdcc/server/host", "legacy.invalid")
                    ProjectSettings.set_setting("gdcc/server/port", 1)
                    ProjectSettings.set_setting("gdcc/server/launch_command", "legacy-command")
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    var canonical_plugin: Variant = _find_gdcc_dock()._manager.get_parent()
                    _step("server_settings_precedence", canonical_plugin._read_server_endpoint() == ["127.0.0.1", int(_config["rpc_port"])] \\
                            and ProjectSettings.get_setting("gdcc/compilation_server/launch_command") == legacy_command \\
                            and not ProjectSettings.has_setting("gdcc/server/host") \\
                            and not ProjectSettings.has_setting("gdcc/server/port") \\
                            and not ProjectSettings.has_setting("gdcc/server/launch_command"))
                
                """;
    }

    private static String driverPluginBuild() {
        return driverPluginWebSettings() + driverPluginPlatformBuild() + driverPluginDesktopBuild();
    }

    private static String driverPluginPlatformBuild() {
        return """
                const PLATFORM_DESCRIPTOR := "res://bin/gdcc.gdextension"
                const PLATFORM_SETTING := "gdcc/build/target_platform"
                const WEB_KEY := "web.wasm32.nothreads.web_extensions"
                var _installed_targets := {}
                var _platform_build_dir := ""
                var _scan_requests := 0
                var _reload_requests := 0

                func _switch_task_endpoint(service, manager, port: int) -> bool:
                    service.uninstall()
                    service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", port)
                    if not await _wait_diag_ready(service, 45.0):
                        return false
                    var deadline := Time.get_ticks_msec() + 15000
                    while manager.build_warning() != "" and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    return service.rpc_port() == port and manager.build_warning() == ""

                func _run_task_identity() -> void:
                    var dock: Variant = _find_gdcc_dock()
                    var manager: Variant = dock._manager
                    var service := _service()
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", int(_config["rpc_port"]))
                    var control := GdccRpcClient.new()
                    add_child(control)
                    control.host = "127.0.0.1"
                    control.port = int(_config["control_port"])
                    if not await _wait_diag_ready(service, 45.0):
                        return
                    var deadline := Time.get_ticks_msec() + 15000
                    while manager.build_warning() != "" and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://bin"))
                    _write_text_file("res://bin/native.so", "resident")
                    _write_text_file("res://foreign.so", "foreign")
                    _write_text_file("res://foreign.wasm", "foreign")
                    var descriptor := ConfigFile.new()
                    descriptor.set_value("configuration", "gdcc_managed", true)
                    descriptor.set_value("libraries", manager.TARGET_PLATFORMS[_config["host"]], "res://bin/native.so")
                    ProjectSettings.set_setting(PLATFORM_SETTING, "WEB_WASM32")
                    var failures := []
                    for fault in ["taskId", "moduleId", "createdAt", "targetPlatform", "projectPath"]:
                        descriptor.save(PLATFORM_DESCRIPTOR)
                        var original := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                        var initial: int = dock._log_output.text.length()
                        await control.call_rpc("test.scenario", {"name": fault}).completed
                        await manager.build_project()
                        if not manager.last_build_failed or manager._current_task_id != -1 \\
                                or FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) != original \\
                                or not dock._log_output.text.substr(initial).contains("server may have restarted"):
                            failures.append(fault)
                    _step("snapshot_mismatch", failures.is_empty(), str(failures) + dock._log_output.text)
                    var expected := {"taskId": 70, "moduleId": "ours", "createdAt": "2026-01-01T00:00:00.123Z",
                            "targetPlatform": "WEB_WASM32", "projectPath": "/ours"}
                    var task := expected.duplicate()
                    task["state"] = "SUCCEEDED"
                    task["result"] = {"outcome": "SUCCESS", "sourcePaths": [], "artifacts": ["res://foreign.wasm"],
                            "compileOptions": {"targetPlatform": "WEB_WASM32", "godotVersion": "V451",
                            "optimizationLevel": "DEBUG", "projectPath": "/elsewhere"}}
                    var before := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    var installed: bool = await manager._deploy_build_task(task, expected, "ours")
                    _step("deployment_mismatch", not installed and before == FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR))
                    var start: int = dock._log_output.text.length()
                    await control.call_rpc("test.scenario", {"name": "queued"}).completed
                    manager.build_project()
                    deadline = Time.get_ticks_msec() + 15000
                    while manager.is_building() and not dock._log_output.text.substr(start).contains("QUEUED") and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    await manager.cancel_build()
                    while manager.is_building() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var canceled_log: String = dock._log_output.text.substr(start)
                    _step("queued_cancel", not manager.is_building() and not manager.last_build_failed and manager._current_task_id == -1 \\
                            and canceled_log.contains("compile outcome: CANCELED") and not canceled_log.contains("restarted"), canceled_log)
                    await control.call_rpc("test.scenario", {"name": "timeout"}).completed
                    manager.build_timeout_msec = 750
                    await manager.build_project()
                    var first_timeout: bool = manager.last_build_failed and manager._current_task_id == 70
                    manager.build_timeout_msec = 15000
                    manager.cancel_timeout_msec = 5000
                    var switched := await _switch_task_endpoint(service, manager, int(_config["other_rpc_port"]))
                    await manager.build_project()
                    var second_ok: bool = not manager.last_build_failed and manager._current_task_id == -1
                    await manager.cancel_build()
                    var returned := await _switch_task_endpoint(service, manager, int(_config["rpc_port"]))
                    await control.call_rpc("test.scenario", {"name": "return"}).completed
                    await manager.build_project()
                    var stats: Dictionary = (await control.call_rpc("test.stats", {}).completed)["result"]
                    _step("endpoint_roundtrip", first_timeout and switched and second_ok and returned and not manager.last_build_failed \\
                            and stats["replacements"] == 1 and stats["starts"] == 1 and manager._current_task_id == -1,
                            str([first_timeout, switched, second_ok, returned, stats]) + dock._log_output.text)
                    await control.call_rpc("test.scenario", {"name": "success"}).completed
                    await manager.build_project()
                    await control.call_rpc("test.scenario", {"name": "draining"}).completed
                    await manager.build_project()
                    stats = (await control.call_rpc("test.stats", {}).completed)["result"]
                    _step("terminal_busy", stats["deletes"] == 4 and stats["starts"] == 1 and not manager.last_build_failed, str(stats))
                    await control.call_rpc("test.scenario", {"name": "stalled"}).completed
                    manager.cancel_timeout_msec = 800
                    var started_at := Time.get_ticks_msec()
                    await manager.build_project()
                    stats = (await control.call_rpc("test.stats", {}).completed)["result"]
                    _step("bounded_delete", manager.last_build_failed and stats["deletes"] > 1 and stats["starts"] == 0 \\
                            and Time.get_ticks_msec() - started_at < 5000, str(stats))
                    await control.call_rpc("test.scenario", {"name": "denied"}).completed
                    await manager.build_project()
                    stats = (await control.call_rpc("test.stats", {}).completed)["result"]
                    _step("delete_error", manager.last_build_failed and stats["deletes"] == 1 and stats["starts"] == 0, str(stats))
                    manager.build_timeout_msec = 0
                    await control.call_rpc("test.scenario", {"name": "unavailable"}).completed
                    await manager.build_project()
                    await manager.cancel_build()
                    var count: Dictionary = await control.call_rpc("test.scenario", {"name": "stale"}).completed
                    _step("failed_cancel_check", count["ok"] and count["result"] == 0 and dock._log_output.text.contains("poll unavailable"))
                    await manager.build_project()
                    count = await control.call_rpc("test.scenario", {"name": "real"}).completed
                    _step("stale_cancel_check", count["ok"] and count["result"] == 0 and manager.last_build_failed \\
                            and manager._current_task_id == -1, dock._log_output.text)
                    await manager.build_project()
                    var first: Dictionary = await manager._client.get_compile_task(1).completed
                    var same: Dictionary = await manager._client.get_compile_task(1).completed
                    var restarted: Dictionary = await control.call_rpc("test.scenario", {"name": "restart"}).completed
                    var second: Dictionary = await manager._client.get_compile_task(1).completed
                    await manager.cancel_build()
                    count = await control.call_rpc("test.scenario", {"name": "done"}).completed
                    _step("real_restart", first["ok"] and same["ok"] and restarted["ok"] and restarted["result"] == 1 and second["ok"] \\
                            and first["result"]["moduleId"] != second["result"]["moduleId"] \\
                            and first["result"]["createdAt"] == same["result"]["createdAt"] \\
                            and first["result"]["createdAt"] != second["result"]["createdAt"] \\
                            and count["ok"] and count["result"] == 0 and manager._current_task_id == -1, dock._log_output.text)
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR))
                    control.queue_free()

                func _check_publish_locations(manager, result: Dictionary, messages: Array) -> void:
                    var root := DirAccess.open("res://")
                    var failures := []
                    var bin := ProjectSettings.globalize_path("res://bin")
                    var descriptor := ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR)
                    var target := ProjectSettings.globalize_path("res://.godot/link-target")
                    if OS.get_name() != "Windows":
                        root.make_dir(target)
                        _write_text_file(target.path_join("marker"), "untouched")
                        var linked := root.create_link(target, bin) == OK and root.is_link(bin)
                        var installed: bool = await manager._deploy_build_result(result, "Location")
                        if not linked or installed or DirAccess.get_files_at(target) != PackedStringArray(["marker"]) \\
                                or FileAccess.get_file_as_string(target.path_join("marker")) != "untouched" \\
                                or not str(messages).contains("invalid library path"):
                            failures.append("bin link: " + str([linked, installed, DirAccess.get_files_at(target), messages]))
                        root.remove(bin)
                    var first: bool = await manager._deploy_build_result(result, "Location")
                    var config := ConfigFile.new()
                    if not first or config.load(PLATFORM_DESCRIPTOR) != OK:
                        failures.append("first publish: " + str(messages))
                    elif OS.get_name() != "Windows":
                        var library := ProjectSettings.globalize_path(str(config.get_value("libraries", WEB_KEY)))
                        var saved := target.path_join("saved.cfg")
                        root.rename(descriptor, saved)
                        root.remove(library)
                        for path in [descriptor, library]:
                            var source := saved if path == descriptor else ProjectSettings.globalize_path("res://fixture.wasm")
                            var original := FileAccess.get_file_as_bytes(source)
                            var linked := root.create_link(source, path) == OK and root.is_link(path)
                            messages.clear()
                            var installed: bool = await manager._deploy_build_result(result, "Location")
                            if not linked or installed or not root.is_link(path) or FileAccess.get_file_as_bytes(source) != original \\
                                    or not messages.has("build deployment failed: invalid library path for " + ProjectSettings.localize_path(path)) \\
                                    or DirAccess.get_files_at(bin) != PackedStringArray([path.get_file()]):
                                failures.append(path.get_file() + ": " + str([linked, installed, DirAccess.get_files_at(bin), messages]))
                            root.remove(path)
                            if path == descriptor and FileAccess.file_exists(library):
                                root.remove(library)
                    _step("publish_locations", failures.is_empty(), str(failures))

                func _limit_file_size(limit: String) -> int:
                    return OS.execute("/usr/bin/prlimit", PackedStringArray(["--pid", str(OS.get_process_id()),
                            "--fsize=" + limit + ":unlimited"]))

                func _run_publish_short_write() -> void:
                    var manager: Variant = _find_gdcc_dock()._manager
                    var messages := []
                    manager.log_message.connect(func(message): messages.append(message))
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    var host: String = manager.TARGET_PLATFORMS[manager.current_platform()]
                    var initial := "res://bin/libinitial.so"
                    var source := "res://.godot/fixture.wasm"
                    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://bin"))
                    _write_text_file(initial, "native")
                    var descriptor := ConfigFile.new()
                    descriptor.set_value("configuration", "gdcc_managed", true)
                    descriptor.set_value("configuration", "compatibility_minimum", _config["minimum"])
                    descriptor.set_value("configuration", "gdcc_libraries", PackedStringArray([initial]))
                    descriptor.set_value("libraries", host, initial)
                    descriptor.save(PLATFORM_DESCRIPTOR)
                    var result := {"outcome": "SUCCESS", "sourcePaths": [], "artifacts": [source],
                            "compileOptions": {"targetPlatform": "WEB_WASM32", "godotVersion": _config["version"],
                                    "optimizationLevel": "DEBUG"}}
                    _write_text_file(source, "first")
                    var first: bool = await manager._deploy_build_result(result, "Probe")
                    descriptor.clear()
                    var loaded := descriptor.load(PLATFORM_DESCRIPTOR)
                    var previous: String = descriptor.get_value("libraries", WEB_KEY, "")
                    var original := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    var files := DirAccess.get_files_at("res://bin")
                    _step("first_install", first and loaded == OK and FileAccess.get_file_as_string(previous) == "first" \\
                            and original.size() > 128 and original.size() < 1024, str(messages))
                    # Only one output exceeds the limit, so a descriptor failure cannot mask a bad library copy.
                    var large_library: bool = _config["part"] == "library"
                    var payload := "W".repeat(4096) if large_library else "second"
                    _write_text_file(source, payload)
                    messages.clear()
                    var limited := _limit_file_size("1024" if large_library else "128")
                    var installed: bool = await manager._deploy_build_result(result, "Probe")
                    var restored := _limit_file_size("unlimited")
                    var after := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    descriptor.clear()
                    loaded = descriptor.load(PLATFORM_DESCRIPTOR)
                    var kept := FileAccess.file_exists(previous) and FileAccess.get_file_as_string(previous) == "first"
                    _step("short_write", limited == 0 and restored == 0 and not installed and kept and original == after \\
                            and loaded == OK and descriptor.get_value("libraries", host, "") == initial \\
                            and descriptor.get_value("libraries", WEB_KEY, "") == previous \\
                            and FileAccess.get_file_as_string(initial) == "native" and files == DirAccess.get_files_at("res://bin") \\
                            and str(messages).contains("build deployment failed") and not str(messages).contains("build installed") \\
                            and not str(messages).contains("build deployed"), \\
                            str([limited, restored, installed, kept, original.size(), after.size(), loaded, messages]))
                    messages.clear()
                    var retry: bool = await manager._deploy_build_result(result, "Probe")
                    descriptor.clear()
                    loaded = descriptor.load(PLATFORM_DESCRIPTOR)
                    var current: String = descriptor.get_value("libraries", WEB_KEY, "")
                    _step("retry", retry and loaded == OK and FileAccess.get_file_as_string(current) == payload \\
                            and not FileAccess.file_exists(previous) and FileAccess.get_file_as_string(initial) == "native" \\
                            and DirAccess.get_files_at("res://bin").size() == files.size(), str(messages))
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR))

                func _run_library_merge() -> void:
                    var manager: Variant = _find_gdcc_dock()._manager
                    var failures := []
                    var source := "res://fixture.wasm"
                    _write_text_file(source, "new")
                    var result := {"outcome": "SUCCESS", "sourcePaths": [], "artifacts": [source],
                            "compileOptions": {"targetPlatform": "WEB_WASM32", "godotVersion": "V451", "optimizationLevel": "DEBUG"}}
                    var messages := []
                    manager.log_message.connect(func(message): messages.append(message))
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    await _check_publish_locations(manager, result, messages)
                    _write_text_file("res://fixture.so", "new")
                    for sample in _config["samples"]:
                        var android: bool = sample.has("android")
                        var target := "ANDROID_X86_64" if android else "WEB_WASM32"
                        var published := "android.x86_64" if android else WEB_KEY
                        result["compileOptions"]["targetPlatform"] = target
                        result["artifacts"] = ["res://fixture.so" if android else source]
                        var config := ConfigFile.new()
                        if sample["name"] == "sameFile":
                            DirAccess.remove_absolute(ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR))
                            await manager._deploy_build_result(result, sample["name"])
                            config.load(PLATFORM_DESCRIPTOR)
                            var relative: String = config.get_value("libraries", WEB_KEY).get_file()
                            sample["entries"]["web_extensions"] = relative
                            sample["keep"]["web_extensions"] = relative
                            config.clear()
                        messages.clear()
                        var owned := PackedStringArray(["res://bin/a.so", "res://bin/b.so", "res://bin/old.wasm", "res://bin/other.wasm"])
                        for path in owned:
                            _write_text_file(path, "old")
                        config.set_value("configuration", "gdcc_managed", true)
                        config.set_value("configuration", "compatibility_minimum", "4.8")
                        config.set_value("configuration", "gdcc_libraries", PackedStringArray([sample["owner"]]) if sample.has("owner") else owned)
                        for key in sample["entries"]:
                            config.set_value("libraries", key, sample["entries"][key])
                        config.save(PLATFORM_DESCRIPTOR)
                        var before := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                        var files := DirAccess.get_files_at("res://bin")
                        var allowed: bool = sample.has("keep")
                        var checked: bool = manager._check_current_library(target)
                        if checked != allowed or FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) != before:
                            failures.append(sample["name"] + ": check")
                        var installed: bool = await manager._deploy_build_result(result, sample["name"])
                        if installed != allowed:
                            failures.append(sample["name"] + ": deployment")
                        if not allowed:
                            if FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) != before or files != DirAccess.get_files_at("res://bin"):
                                failures.append(sample["name"] + ": modified")
                        else:
                            config.clear()
                            var expected: Dictionary = sample["keep"]
                            if config.load(PLATFORM_DESCRIPTOR) != OK or config.get_section_keys("libraries").size() != expected.size() + 1 \\
                                    or FileAccess.get_file_as_string(config.get_value("libraries", published, "")) != "new":
                                failures.append(sample["name"] + ": keys")
                            for key in expected:
                                if config.get_value("libraries", key, "") != expected[key]:
                                    failures.append(sample["name"] + ": " + key)
                            if sample.has("warn"):
                                sample["warn"].sort()
                                var warning := "WARNING: compatibility_minimum changed from 4.8 to 4.5. Rebuild these targets with Godot 4.5: "
                                if not messages.has(warning + ", ".join(sample["warn"]) + "."):
                                    failures.append(sample["name"] + ": warning " + str(messages))
                        for path in owned:
                            if FileAccess.file_exists(path) == sample.get("remove", []).has(path.get_file()):
                                failures.append(sample["name"] + ": cleanup " + path)
                    _step("library_merge", failures.is_empty(), str(failures))
                    messages.clear()
                    var quiet := true
                    var prior_web := ""
                    for variation in ["missing", "same", "only", "failure"]:
                        var descriptor := ConfigFile.new()
                        descriptor.set_value("configuration", "gdcc_managed", true)
                        if variation != "missing":
                            descriptor.set_value("configuration", "compatibility_minimum", "4.5" if variation == "same" else "4.8")
                        if variation != "only":
                            descriptor.set_value("libraries", "linux.x86_64", "res://bin/a.so")
                        descriptor.set_value("libraries", "web.wasm32", "res://bin/old.wasm")
                        descriptor.save(PLATFORM_DESCRIPTOR)
                        if variation == "failure":
                            _write_text_file(prior_web, "unexpected")
                        var published: bool = await manager._deploy_build_result(result, "quiet")
                        quiet = quiet and published == (variation != "failure")
                        if variation == "only":
                            descriptor.clear()
                            descriptor.load(PLATFORM_DESCRIPTOR)
                            prior_web = descriptor.get_value("libraries", WEB_KEY, "")
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR))
                    _step("quiet_publication", quiet and not str(messages).contains("compatibility_minimum changed"), str(messages))

                func _check_platform_libraries(updated: String) -> bool:
                    var descriptor := ConfigFile.new()
                    if descriptor.load(PLATFORM_DESCRIPTOR) != OK:
                        return false
                    var owned: PackedStringArray = descriptor.get_value("configuration", "gdcc_libraries", PackedStringArray())
                    var latest := str(descriptor.get_value("libraries", updated, ""))
                    if not latest.begins_with("res://bin/") or _installed_targets.get(updated, "") == latest:
                        return false
                    _installed_targets[updated] = latest
                    for key in _installed_targets:
                        var expected: String = _installed_targets[key]
                        if descriptor.get_value("libraries", key, "") != expected or not owned.has(expected) or not FileAccess.file_exists(expected):
                            return false
                    print("GDCC_PLATFORM_LIBRARIES: ", _installed_targets, " owned=", owned)
                    return descriptor.get_section_keys("libraries").size() == _installed_targets.size()

                func _build_platform(manager, toolbar, client, target: String, key: String, native: bool) -> bool:
                    var selector: OptionButton = toolbar._target_platform
                    var index := _platform_index(toolbar, "AUTO" if native else target)
                    if index < 0 or selector.disabled:
                        return false
                    selector.item_selected.emit(index)
                    _scan_requests = 0
                    _reload_requests = 0
                    var reload_expected := native and _installed_targets.has(key)
                    manager.last_build_time = 0
                    toolbar._build_button.pressed.emit()
                    if target == "WEB_WASM32":
                        # Mutations immediately after the click must not affect the pending copy.
                        ProjectSettings.set_setting(PLATFORM_SETTING, "AUTO")
                        ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 31)
                        ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 1.5)
                    var deadline := Time.get_ticks_msec() + 90000
                    while manager.is_building() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var name := str(ProjectSettings.get_setting("application/config/name"))
                    var reply: Dictionary = await client.get_last_compile_result(manager._compile_module_id(name)).completed
                    if not reply["ok"] or reply["result"] == null:
                        return false
                    var result: Dictionary = reply["result"]
                    var options: Dictionary = result["compileOptions"]
                    if _platform_build_dir == "":
                        _platform_build_dir = str(options["projectPath"])
                    print("GDCC_PLATFORM_BUILD: ", target, " actual=", options["targetPlatform"], " scans=", _scan_requests, " reloads=", _reload_requests,
                            " artifacts=", result["artifacts"], " ", result["buildLog"])
                    if target == "WEB_WASM32" and (options.get("webCoroStackKiB") != 320 or options.get("webCoroAsyncifyKiB") != 24):
                        return false
                    return reply["result"]["outcome"] == "SUCCESS" and options["targetPlatform"] == target \\
                            and options["projectPath"] == _platform_build_dir and (_scan_requests > 0) == native \\
                            and (_reload_requests > 0) == reload_expected \\
                            and not manager.last_build_failed and not manager.is_building() and manager.last_build_time > 0 \\
                            and _check_platform_libraries(key)

                func _check_platform_prerequisites(manager, toolbar, dock, host_key: String) -> bool:
                    var notice: AcceptDialog
                    for child in toolbar.get_children():
                        if child is AcceptDialog:
                            notice = child
                    var selector: OptionButton = toolbar._target_platform
                    selector.item_selected.emit(_platform_index(toolbar, "WEB_WASM32"))
                    manager._set_last_build_failed(true)
                    var previous: float = manager.last_compile_time
                    var no_file: bool = not FileAccess.file_exists(PLATFORM_DESCRIPTOR) and not toolbar._build_button.disabled
                    toolbar._build_button.pressed.emit()
                    var stopped: bool = no_file and not manager.is_building() and manager.last_build_failed \\
                            and manager.last_compile_time == previous and manager._current_task_id == -1 \\
                            and not FileAccess.file_exists(PLATFORM_DESCRIPTOR) and notice.visible \\
                            and notice.dialog_text.contains("Select Native and build once") \\
                            and dock._log_output.text.contains(notice.dialog_text)
                    _step("web_first_blocked", stopped, dock._log_output.text)
                    if not stopped:
                        return false
                    notice.hide()
                    DirAccess.make_dir_recursive_absolute(ProjectSettings.globalize_path("res://bin"))
                    var config := ConfigFile.new()
                    config.set_value("configuration", "gdcc_managed", false)
                    config.save(PLATFORM_DESCRIPTOR)
                    var original := FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    toolbar._build_button.pressed.emit()
                    var refused: bool = not notice.visible and not manager.is_building() \\
                            and FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) == original \\
                            and dock._log_output.text.contains("refusing to overwrite an unmanaged or invalid")
                    config.set_value("configuration", "gdcc_managed", true)
                    config.set_value("configuration", "gdcc_libraries", "broken")
                    config.save(PLATFORM_DESCRIPTOR)
                    original = FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    toolbar._build_button.pressed.emit()
                    _step("invalid_descriptor_refused", refused and not notice.visible and not manager.is_building() \\
                            and FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) == original \\
                            and dock._log_output.text.contains("invalid library ownership/alias metadata"), dock._log_output.text)
                    config.erase_section_key("configuration", "gdcc_libraries")
                    config.set_value("libraries", WEB_KEY, "res://bin/web-only.wasm")
                    config.save(PLATFORM_DESCRIPTOR)
                    original = FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    manager._set_last_build_failed(false)
                    selector.item_selected.emit(_platform_index(toolbar, _config["other"]))
                    toolbar._build_button.pressed.emit()
                    _step("native_entry_required", notice.visible and not manager.is_building() and not manager.last_build_failed \\
                            and FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) == original)
                    notice.hide()
                    var path := "res://bin/deleted-library.so"
                    _write_text_file(path, "removed")
                    config.set_value("libraries", host_key, path)
                    config.save(PLATFORM_DESCRIPTOR)
                    original = FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR)
                    var deleted := DirAccess.remove_absolute(ProjectSettings.globalize_path(path)) == OK
                    selector.item_selected.emit(_platform_index(toolbar, "WEB_WASM32"))
                    toolbar._build_button.pressed.emit()
                    _step("native_file_required", deleted and notice.visible and not manager.is_building() and not manager.last_build_failed \\
                            and manager.last_compile_time == previous and manager._current_task_id == -1 \\
                            and FileAccess.get_file_as_bytes(PLATFORM_DESCRIPTOR) == original, dock._log_output.text)
                    notice.hide()
                    return DirAccess.remove_absolute(ProjectSettings.globalize_path(PLATFORM_DESCRIPTOR)) == OK

                func _use_legacy_native_key(host_key: String) -> bool:
                    var config := ConfigFile.new()
                    if config.load(PLATFORM_DESCRIPTOR) != OK:
                        return false
                    var legacy := host_key.replace(".", ".debug.")
                    config.set_value("libraries", legacy, config.get_value("libraries", host_key))
                    config.erase_section_key("libraries", host_key)
                    return config.save(PLATFORM_DESCRIPTOR) == OK

                func _check_indirect_references(manager, deferred: Array) -> String:
                    var fixture := "res://.godot/replacement.wasm"
                    _write_text_file(fixture, "replacement")
                    var result := {"outcome": "SUCCESS", "sourcePaths": [], "artifacts": [fixture],
                            "compileOptions": {"targetPlatform": "WEB_WASM32", "godotVersion": manager.godot_target(), "optimizationLevel": "DEBUG"}}
                    var failures := []
                    var published := ""
                    var root := DirAccess.open("res://")
                    for kind in ["link", "absolute"]:
                        if kind == "link" and OS.get_name() == "Windows":
                            continue
                        var config := ConfigFile.new()
                        config.load(PLATFORM_DESCRIPTOR)
                        var old: String = "res://bin/old-" + kind + ".wasm"
                        var other: String = "res://bin/other-" + kind + ".wasm"
                        var fallback := ProjectSettings.globalize_path(old)
                        var owned: PackedStringArray = config.get_value("configuration", "gdcc_libraries")
                        for path in [old, other]:
                            _write_text_file(path, "old")
                            owned.append(path)
                            deferred.append(path)
                        if kind == "link":
                            if root.create_link(fallback, ProjectSettings.globalize_path("res://bin/stable.wasm")) != OK:
                                failures.append("link setup")
                            fallback = "stable.wasm"
                        config.set_value("configuration", "gdcc_libraries", owned)
                        config.set_value("libraries", WEB_KEY, old)
                        config.set_value("libraries", "web.debug.wasm32", other)
                        config.set_value("libraries", "web_extensions", fallback)
                        config.save(PLATFORM_DESCRIPTOR)
                        var installed: bool = await manager._deploy_build_result(result, "Fallback")
                        config.clear()
                        config.load(PLATFORM_DESCRIPTOR)
                        published = config.get_value("libraries", WEB_KEY, "")
                        owned = config.get_value("configuration", "gdcc_libraries")
                        if not installed or published == old or config.get_value("libraries", "web_extensions") != fallback:
                            failures.append(kind + ": deployment")
                        for path in [old, other]:
                            if not FileAccess.file_exists(path) or not owned.has(path):
                                failures.append(kind + ": " + path + " exists=" + str(FileAccess.file_exists(path)) + " owned=" + str(owned.has(path)))
                        config.erase_section_key("libraries", "web_extensions")
                        config.save(PLATFORM_DESCRIPTOR)
                        if kind == "link":
                            root.remove("bin/stable.wasm")
                    _step("indirect_references", failures.is_empty(), str(failures))
                    return published

                func _run_platform_build() -> void:
                    var service := _service()
                    var dock: Variant = _find_gdcc_dock()
                    var manager: Variant = dock._manager
                    var toolbar: Variant = manager.get_parent()._build_toolbar
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    service.install(EditorInterface, "127.0.0.1", int(_config["lsp_port"]), "127.0.0.1", int(_config["rpc_port"]))
                    var client := GdccRpcClient.new()
                    add_child(client)
                    client.host = "127.0.0.1"
                    client.port = int(_config["rpc_port"])
                    var connected := await _wait_diag_ready(service, 45.0)
                    var deadline := Time.get_ticks_msec() + 15000
                    while manager.build_warning() != "" and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var diag_id: String = service.get_diag_module_id()
                    var diagnostics: Dictionary = await client.get_compile_options(diag_id).completed
                    _step("platform_ready", connected and diagnostics["ok"] and manager.build_warning() == "", dock._log_output.text)
                    var scan: Callable = manager._request_build_scan
                    var reload: Callable = manager._request_build_reload
                    manager._request_build_scan = func():
                        _scan_requests += 1
                        scan.call()
                    manager._request_build_reload = func(path: String):
                        _reload_requests += 1
                        return reload.call(path)
                    var host: String = _config["host"]
                    var host_key := OS.get_name().to_lower() + "." + Engine.get_architecture_name()
                    if not _check_platform_prerequisites(manager, toolbar, dock, host_key):
                        return
                    var built := await _build_platform(manager, toolbar, client, host, host_key, true)
                    var probe: Variant = ClassDB.instantiate("PlatformProbe") if ClassDB.class_exists("PlatformProbe") else null
                    _step("host_first", built and probe != null and int(probe.value()) == 1, dock._log_output.text)
                    if not built or probe == null:
                        return
                    var deferred := []
                    var direct := await _check_indirect_references(manager, deferred)
                    await _check_web_settings(manager, dock)
                    _step("legacy_host", _use_legacy_native_key(host_key))
                    ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 320)
                    ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 24)
                    var web := await _build_platform(manager, toolbar, client, "WEB_WASM32", WEB_KEY, false)
                    _step("web_deployed", web and not FileAccess.file_exists(direct) \\
                            and dock._log_output.text.contains("build installed for web.wasm32; not the current editor target"),
                            dock._log_output.text)
                    if not web:
                        return
                    var generation: int = manager._filesystem_generation
                    var filesystem := EditorInterface.get_resource_filesystem()
                    filesystem.scan()
                    deadline = Time.get_ticks_msec() + 30000
                    while manager._filesystem_generation == generation and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var loaded := GDExtensionManager.is_extension_loaded(PLATFORM_DESCRIPTOR)
                    _step("external_scan", manager._filesystem_generation > generation and loaded and int(probe.value()) == 1)
                    var original := FileAccess.get_file_as_string(PLATFORM_DESCRIPTOR)
                    ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 256)
                    ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 16)
                    ProjectSettings.set_setting(PLATFORM_SETTING, "WEB_WASM32")
                    ProjectSettings.set_setting("gdcc/build/c_compiler_kind", "ZIG_CC")
                    await manager.build_project()
                    _step("web_backend_failure", manager.last_build_failed and dock._log_output.text.contains("Web targets require the JustClang backend") \\
                            and FileAccess.get_file_as_string(PLATFORM_DESCRIPTOR) == original, dock._log_output.text)
                    ProjectSettings.set_setting("gdcc/build/c_compiler_kind", "AUTO")
                    var other: String = _config["other"]
                    var other_key: String = _config["other_key"]
                    var foreign := await _build_platform(manager, toolbar, client, other, other_key, false)
                    _step("other_deployed", foreign and dock._log_output.text.contains("build installed for %s; not the current editor target" % other_key) \\
                            and int(probe.value()) == 1, dock._log_output.text)
                    var path := "res://platform_probe.gd3"
                    _write_text_file(path, FileAccess.get_file_as_string(path).replace("return 1", "return 2"))
                    service.notify_filesystem_changed()
                    var retained := deferred.all(func(file): return FileAccess.file_exists(file))
                    var rebuilt := await _build_platform(manager, toolbar, client, host, host_key, true)
                    _step("host_reloaded", rebuilt and int(probe.value()) == 2, dock._log_output.text)
                    _step("deferred_cleanup", retained and rebuilt and not deferred.any(func(file): return FileAccess.file_exists(file)))
                    var control := GdccRpcClient.new()
                    add_child(control)
                    control.host = "127.0.0.1"
                    control.port = int(_config["cli_port"])
                    control.request_timeout = 90.0
                    var published: Dictionary = await control.call_rpc("test.publishWeb", {}).completed
                    _step("cli_web", published["ok"] and published["result"] == 0 and _check_platform_libraries(WEB_KEY), str(published))
                    var again := await _build_platform(manager, toolbar, client, other, other_key, false)
                    _step("plugin_after_cli", again and int(probe.value()) == 2, dock._log_output.text)
                    var resident: String = _installed_targets[host_key]
                    var old_web: String = _installed_targets[WEB_KEY]
                    published = await control.call_rpc("test.publishNative", {}).completed
                    control.queue_free()
                    _step("cli_native", published["ok"] and published["result"] == 0 and _check_platform_libraries(host_key)
                            and FileAccess.file_exists(resident), str(published))
                    ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 320)
                    ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 24)
                    var next_web := await _build_platform(manager, toolbar, client, "WEB_WASM32", WEB_KEY, false)
                    _step("web_after_cli_native", next_web and FileAccess.file_exists(resident)
                            and not FileAccess.file_exists(old_web) and int(probe.value()) == 2, dock._log_output.text)
                    var analyzed: Dictionary = await client.analyze(diag_id, false).completed
                    var current: Dictionary = await client.get_compile_options(diag_id).completed
                    _step("platform_diagnostics", service.get_diag_module_id() == diag_id and current["ok"] \\
                            and current["result"] == diagnostics["result"] and analyzed["ok"] and analyzed["result"]["outcome"] == "COMPLETED")
                    probe.free()
                    client.queue_free()

                """;
    }

    private static String driverPluginWebSettings() {
        return """
                func _platform_index(toolbar, platform: String) -> int:
                    var selector: OptionButton = toolbar._target_platform
                    for i in selector.item_count:
                        if selector.get_item_metadata(i) == platform:
                            return i
                    return -1

                func _check_warning_width(toolbar, manager, content: Control, limit: float) -> void:
                    var domain := TranslationServer.get_or_add_domain(&"gdcc.editor")
                    var label: Label = toolbar._warning_label
                    var warning := "Godot 4.8.0 builds require an editor running Godot 4.8 or later."
                    var widths := []
                    var fits := true
                    for locale in ["en", "zh_CN"]:
                        domain.set_locale_override(locale)
                        toolbar.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)
                        for show in [false, true, false]:
                            # 4.8 accepts both targets, so exercise the same translated warning from the backend channel.
                            if Engine.get_version_info().hex >= 0x040800:
                                manager._compiler_warning = warning if show else ""
                            else:
                                ProjectSettings.set_setting("gdcc/build/godot_version", "4.8.0" if show else "AUTO")
                            toolbar._refresh_state()
                            # Applying AUTO reconnects diagnostics after the deferred settings notification.
                            for frame in 4:
                                await get_tree().process_frame
                            if not show:
                                var deadline := Time.get_ticks_msec() + 30000
                                while (manager.build_warning() != "" or toolbar._warning_row.visible) and Time.get_ticks_msec() < deadline:
                                    await get_tree().process_frame
                                await get_tree().process_frame
                            widths.append([locale, show, content.size.x, content.get_combined_minimum_size().x, label.size,
                                    label.get_line_count(), label.get_visible_line_count(), label.text, toolbar._popup.visible,
                                    toolbar._warning_row.visible, label.text == domain.translate(warning)])
                            fits = fits and toolbar._popup.visible and toolbar._warning_row.visible == show \\
                                    and absf(content.size.x - limit) <= 1.0 and content.get_combined_minimum_size().x <= limit + 1.0
                            if show:
                                fits = fits and label.text == domain.translate(warning) and label.get_line_count() >= 2 \\
                                        and label.get_visible_line_count() == label.get_line_count()
                    _step("warning_width", fits, str(widths))
                    domain.set_locale_override("en")
                    toolbar.propagate_notification(NOTIFICATION_TRANSLATION_CHANGED)

                func _check_native_reselection(toolbar, selector: OptionButton, setting: String) -> void:
                    var menu := selector.get_popup()
                    var choices := []
                    menu.index_pressed.connect(func(index): choices.append(index))
                    var saved := ConfigFile.new()
                    var seeded: bool = ProjectSettings.save() == OK and saved.load("res://project.godot") == OK \\
                            and saved.get_value("gdcc", "build/target_platform", "") == _config["host"]
                    for choose in [false, true]:
                        if not toolbar._popup.visible:
                            toolbar._open_menu()
                        await get_tree().process_frame
                        selector.show_popup()
                        await get_tree().process_frame
                        var opened := menu.visible and selector.selected == 0
                        if choose:
                            # Headless windows do not route keyboard focus. Have the open PopupMenu activate its own item.
                            var enter := InputEventKey.new()
                            enter.keycode = KEY_ENTER
                            enter.pressed = true
                            menu.set_item_accelerator(0, KEY_ENTER)
                            menu.activate_item_by_event(enter)
                            menu.set_item_accelerator(0, KEY_NONE)
                        else:
                            menu.hide()
                        await get_tree().process_frame
                        await get_tree().process_frame
                        saved.clear()
                        var loaded := saved.load("res://project.godot") == OK
                        # ProjectSettings.save() omits values equal to their registered initial value.
                        var disk: String = saved.get_value("gdcc", "build/target_platform", "AUTO")
                        var expected: String = "AUTO" if choose else _config["host"]
                        var selected := choices == [0] if choose else choices.is_empty()
                        _step("native_reselected" if choose else "native_dismissed",
                                seeded and opened and not menu.visible and selected and loaded and disk == expected \\
                                and ProjectSettings.get_setting(setting) == expected and selector.selected == 0,
                                str([seeded, opened, menu.visible, choices, disk, ProjectSettings.get_setting(setting)]))
                    toolbar._popup.hide()

                func _check_platform_selector(toolbar, manager) -> void:
                    var setting := "gdcc/build/target_platform"
                    var selector: OptionButton = toolbar._target_platform
                    var expected: Array = _config["platforms"].duplicate()
                    expected.erase(_config["host"])
                    var values := []
                    var labels := []
                    for index in selector.item_count:
                        values.append(selector.get_item_metadata(index))
                        labels.append(selector.get_item_text(index))
                    var first := "Native (%s %s)" % [OS.get_name(), Engine.get_architecture_name()]
                    _step("platform_options", values == ["AUTO"] + expected and selector.selected == 0 and not selector.disabled \\
                            and labels[0] == first and manager.target_platform() == _config["host"] \\
                            and ProjectSettings.get_setting(setting) == "AUTO", str([values, labels]))
                    var content: Control = selector.get_parent().get_parent()
                    var limit := 300.0 * EditorInterface.get_editor_scale()
                    toolbar._popup.hide()
                    await get_tree().process_frame
                    toolbar._open_menu()
                    var widths := []
                    var fits := true
                    for index in selector.item_count:
                        ProjectSettings.set_setting(setting, values[index])
                        toolbar._refresh_state()
                        await get_tree().process_frame
                        var width := content.get_combined_minimum_size().x
                        widths.append([width, content.size.x, toolbar._popup.visible, selector.selected])
                        fits = fits and toolbar._popup.visible and selector.selected == index and width <= limit + 1 \\
                                and absf(content.size.x - limit) <= 1
                    var long_label := "Platform with an unusually long architecture name"
                    selector.set_item_text(1, long_label)
                    ProjectSettings.set_setting(setting, values[1])
                    toolbar._refresh_state()
                    await get_tree().process_frame
                    _step("platform_width", fits and content.get_combined_minimum_size().x <= limit + 1 and absf(content.size.x - limit) <= 1 \\
                            and selector.clip_text and selector.tooltip_text == long_label, str([widths, selector.tooltip_text]))
                    selector.set_item_text(1, labels[1])
                    ProjectSettings.set_setting(setting, "AUTO")
                    await _check_warning_width(toolbar, manager, content, limit)
                    toolbar._popup.hide()
                    var web := _platform_index(toolbar, "WEB_WASM32")
                    selector.item_selected.emit(web)
                    var saved := ConfigFile.new()
                    _step("platform_saved", web > 0 and selector.selected == web and selector.text == "Web wasm32" \\
                            and saved.load("res://project.godot") == OK and saved.get_value("gdcc", "build/target_platform") == "WEB_WASM32", selector.text)
                    ProjectSettings.set_setting(setting, _config["host"])
                    toolbar._refresh_state()
                    var explicit_host: bool = selector.selected == 0 and selector.text == first and not toolbar._build_button.disabled
                    await _check_native_reselection(toolbar, selector, setting)
                    ProjectSettings.set_setting(setting, "INVALID")
                    toolbar._refresh_state()
                    var invalid: bool = selector.selected == -1 and toolbar._build_button.disabled and not selector.disabled \\
                            and toolbar._warning_row.visible and toolbar._warning_label.text == "Invalid target platform."
                    selector.item_selected.emit(0)
                    _step("platform_invalid", explicit_host and invalid and not toolbar._build_button.disabled \\
                            and selector.selected == 0 and ProjectSettings.get_setting(setting) == "AUTO")

                func _check_web_settings(manager, dock) -> void:
                    var stack := "gdcc/build/web_coro_stack_kib"
                    var buffer := "gdcc/build/web_coro_asyncify_kib"
                    var previous: float = manager.last_compile_time
                    ProjectSettings.set_setting("gdcc/build/target_platform", "WEB_WASM32")
                    var mismatches := []
                    for sample in _config["budgets"]:
                        if sample["defaults"]:
                            if ProjectSettings.get_setting(stack) != sample["stack"] or ProjectSettings.get_setting(buffer) != sample["buffer"]:
                                mismatches.append("defaults")
                        else:
                            ProjectSettings.set_setting(stack, int(sample["stack"]))
                            ProjectSettings.set_setting(buffer, int(sample["buffer"]))
                        var options := {}
                        var accepted: bool = manager._capture_web_settings(options)
                        if accepted != sample["accepted"] or (accepted and (options.get("webCoroStackKiB") != sample["stack"] \\
                                or options.get("webCoroAsyncifyKiB") != sample["buffer"])):
                            mismatches.append(sample)
                    _step("web_options", mismatches.is_empty(), str(mismatches))
                    var initial: int = dock._log_output.text.length()
                    ProjectSettings.set_setting(buffer, 16)
                    ProjectSettings.set_setting(stack, 31)
                    await manager.build_project()
                    var log: String = dock._log_output.text.substr(initial)
                    _step("web_budget_rejected", manager.last_compile_time == previous and manager.last_build_failed \\
                            and manager._current_task_id == -1 and not log.contains("compile started:") \\
                            and log.contains(stack) and log.contains("32 KiB"), log)
                    ProjectSettings.set_setting(stack, 320)
                    ProjectSettings.set_setting(buffer, 1.5)
                    await manager.build_project()
                    ProjectSettings.set_setting(buffer, 4194302)
                    await manager.build_project()
                    ProjectSettings.set_setting(buffer, 24)
                    ProjectSettings.set_setting(stack + ".web", 512)
                    await manager.build_project()
                    ProjectSettings.clear(stack + ".web")
                    log = dock._log_output.text.substr(initial)
                    _step("web_invalid_settings", log.contains(buffer + " must be an integer") and log.contains("4194302 KiB") \\
                            and log.contains(stack + ".web") and not log.contains("compile started:") and manager.last_compile_time == previous, log)
                    ProjectSettings.set_setting("gdcc/build/target_platform", "AUTO")

                """;
    }

    private static String driverPluginDesktopBuild() {
        return """
                # Build snapshots diagnostics without holding its gate during native compilation,
                # then deploys and loads the resulting extension through the real editor APIs.
                func _run_dock_compile_mode() -> void:
                    var service := _service()
                    var dock: Variant = _find_gdcc_dock()
                    var manager: Variant = dock._manager if dock != null else null
                    var toolbar: Variant = manager.get_parent().get("_build_toolbar") if manager != null else null
                    if service == null or dock == null:
                        _step("service_ready", false, "GdccEditorService or dock missing")
                        return
                    var auto_target := "V480" if Engine.get_version_info().hex >= 0x040800 else "V451"
                    var selection := "AUTO" if _config["version"] == auto_target else str(_config["build_version"])
                    if selection != "AUTO":
                        ProjectSettings.set_setting("gdcc/build/godot_version", selection)
                        manager.refresh_godot_target()
                    TranslationServer.get_or_add_domain(&"gdcc.editor").set_locale_override("en")
                    toolbar._refresh_state()
                    dock._refresh_status()
                    var lsp_port := int(_config["lsp_port"])
                    var rpc_port := int(_config["rpc_port"])
                    _step("service_ready", service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK)
                
                    var fixture_path := "res://compile_probe.gd3"
                    var fixture_src := "class_name DockCompileProbe\\nextends Node\\nfunc build_value() -> int:\\n    return 1\\n"
                    _write_text_file(fixture_path, fixture_src)
                    service.notify_filesystem_changed()
                    _step("fixture_written", true)
                
                    # Driver-owned client: observes sync/copy/compile state straight from the
                    # server, independent of the dock's own client.
                    var client := GdccRpcClient.new()
                    add_child(client)
                    client.host = "127.0.0.1"
                    client.port = rpc_port
                
                    var ready_ok: bool = await _wait_diag_ready(service, 45.0)
                    var diag_module_id: String = service.get_diag_module_id()
                
                    # The addon project ships res://src/test2.gd3 — a deliberately broken
                    # sample (parameterized _init, bare print()) whose frontend errors would
                    # block any whole-workspace compile. Remove it from this case's copy and
                    # wait for the delete to reconcile into the server VFS. The delete can
                    # race the INITIAL sync wave (the file may be uploaded only after we
                    # removed it from disk), so first wait for the file to appear, then for
                    # the delete to land.
                    var present := false
                    var present_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < present_deadline and not present:
                        var before: Dictionary = await client.read_file(diag_module_id, "/src/src/test2.gd3").completed
                        present = before["ok"]
                        if not present:
                            await get_tree().create_timer(0.2).timeout
                    DirAccess.remove_absolute(ProjectSettings.globalize_path("res://src/test2.gd3"))
                    service.notify_filesystem_changed()
                    var removed := false
                    var remove_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < remove_deadline and not removed:
                        var stale: Dictionary = await client.read_file(diag_module_id, "/src/src/test2.gd3").completed
                        removed = not stale["ok"]
                        if not removed:
                            await get_tree().create_timer(0.2).timeout
                    _step("broken_fixture_removed", present and removed)
                    if not (present and removed):
                        return
                
                    # res://compile_probe.gd3 mirrors to /src/compile_probe.gd3 (service VFS
                    # mapping contract); poll until the content round-trips verbatim.
                    var synced := false
                    var sync_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < sync_deadline and not synced:
                        var read: Dictionary = await client.read_file(diag_module_id, "/src/compile_probe.gd3").completed
                        synced = read["ok"] and str(read["result"]) == fixture_src
                        if not synced:
                            await get_tree().create_timer(0.2).timeout
                    _step("fixture_synced", ready_ok and synced)
                    if not (ready_ok and synced):
                        return
                
                    # Change the name AFTER diagnostics setup: Build must name the new copy,
                    # not inherit the diagnostics module's display name.
                    var project_name := 'Dock "Game"' + String.chr(10) + "Project"
                    ProjectSettings.set_setting("application/config/name", project_name)
                    manager._apply_endpoint()
                    var diag_options: Dictionary = await client.call_rpc("options.get", {"moduleId": diag_module_id}).completed
                    var inherited_options: Dictionary = diag_options["result"]
                    inherited_options["cCompilerKind"] = "ZIG_CC"
                    await client.call_rpc("options.set", {"moduleId": diag_module_id, "compileOptions": inherited_options}).completed
                    var copy_module_id: String = manager._compile_module_id(project_name)
                    var identity := ProjectSettings.globalize_path("res://") + "\\n" + project_name
                    _step("fixed_compile_identity", copy_module_id == "gdcc_editor_compile_" \\
                            + project_name.replace("\\n", "_").validate_filename().left(32) + "_" + identity.sha256_text().left(16) \\
                            and manager._compile_module_id("Dock/Game") != manager._compile_module_id("Dock:Game") \\
                            and manager._project_filename("Dock" + String.chr(1) + String.chr(31) + String.chr(127)) == "Dock___")
                
                    # An existing copy with no reservation is not evidence of our ownership.
                    await client.create_module(copy_module_id, "foreign copy").completed
                    await client.put_file(copy_module_id, "/keep.txt", "foreign source", "keep.txt", "").completed
                    var unowned_id: String = await manager._prepare_compile_copy(diag_module_id, project_name)
                    var kept: Dictionary = await client.read_file(copy_module_id, "/keep.txt").completed
                    var unowned_owner: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id + "_owner"}).completed
                    manager._exit_tree()
                    var unowned_released: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id + "_owner"}).completed
                    var kept_after_cleanup: Dictionary = await client.read_file(copy_module_id, "/keep.txt").completed
                    _step("unowned_copy_preserved", unowned_id == "" and kept["ok"] and str(kept["result"]) == "foreign source" \\
                            and unowned_owner["ok"] and str(unowned_owner["result"]["moduleName"]) == manager._compile_owner_token \\
                            and not unowned_released["ok"] and int(unowned_released["error"]["code"]) == -32000 \\
                            and kept_after_cleanup["ok"] and str(kept_after_cleanup["result"]) == "foreign source" \\
                            and dock._log_output.text.contains("an unowned compile module already exists"))
                    await client.delete_module(copy_module_id).completed
                
                    # A reused endpoint/local record must not authorize touching a new owner.
                    await client.create_module(copy_module_id + "_owner", "foreign owner").completed
                    await client.create_module(copy_module_id, "foreign copy").completed
                    manager._owned_copies.append({"host": client.host, "port": client.port,
                            "module_id": copy_module_id, "copy_created": true})
                    var foreign_id: String = await manager._prepare_compile_copy(diag_module_id, project_name)
                    manager._exit_tree()
                    var foreign_owner: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id + "_owner"}).completed
                    var foreign_copy: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id}).completed
                    _step("foreign_owner_preserved", foreign_id == "" and foreign_owner["ok"] \\
                            and str(foreign_owner["result"]["moduleName"]) == "foreign owner" \\
                            and foreign_copy["ok"] and str(foreign_copy["result"]["moduleName"]) == "foreign copy" \\
                            and dock._log_output.text.contains("owned by another editor"))
                    await client.delete_module(copy_module_id).completed
                    await client.delete_module(copy_module_id + "_owner").completed
                    # Neither stale Web options copied from diagnostics nor invalid project settings belong in a desktop request.
                    inherited_options["targetPlatform"] = "WEB_WASM32"
                    inherited_options["webCoroStackKiB"] = 512
                    inherited_options["webCoroAsyncifyKiB"] = 48
                    await client.set_compile_options(diag_module_id, inherited_options).completed
                    ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 31)
                    ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 1.5)
                    # Press the title bar's real Build button: its RPC endpoint is sourced from
                    # the service (installed on the test ports above), so no pointing is needed.
                    var compile_button: Button = toolbar._build_button if toolbar != null else null
                    if compile_button == null:
                        _step("copy_created", false, "Build button not found in the title bar")
                        return
                    var selected := str(ProjectSettings.get_setting("gdcc/build/godot_version", "AUTO"))
                    _step("build_target", selected == selection and service.godot_target() == _config["version"], \\
                            selected + " -> " + service.godot_target())
                    compile_button.pressed.emit()
                    # module.get would block server-side behind the copy's compile (the
                    # module gate is held for the whole native build); module.list is the
                    # gate-free channel for observing the registration.
                    var copy_seen := false
                    var copy_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < copy_deadline and not copy_seen:
                        var listed: Dictionary = await client.call_rpc("module.list", {}).completed
                        if listed["ok"]:
                            for entry in listed["result"]:
                                if str(entry["moduleId"]) == copy_module_id:
                                    copy_seen = true
                        if not copy_seen:
                            await get_tree().create_timer(0.2).timeout
                    _step("copy_created", copy_seen)
                    if not copy_seen:
                        print("DOCK LOG:\\n" + dock._log_output.text)
                        return
                
                    # The test server holds the first task at native build until this probe
                    # releases it, so even a warm TinyCC build cannot outrun the assertion.
                    var task_deadline := Time.get_ticks_msec() + 30000
                    while int(manager._current_task_id) <= 0 and Time.get_ticks_msec() < task_deadline:
                        await get_tree().process_frame
                    var first_task: int = int(manager._current_task_id)
                    var native_build_held := false
                    while first_task > 0 and Time.get_ticks_msec() < task_deadline and not native_build_held:
                        var running: Dictionary = await client.get_compile_task(first_task).completed
                        native_build_held = running["ok"] and str(running["result"]["state"]) == "RUNNING" \\
                                and str(running["result"]["stage"]) == "BUILDING_NATIVE"
                        if not native_build_held:
                            await get_tree().process_frame
                    # Settings changed after the click must not leak into the in-flight snapshot.
                    ProjectSettings.set_setting("gdcc/build/optimization_level", "RELEASE")
                    ProjectSettings.set_setting("gdcc/build/strict_mode", true)
                    ProjectSettings.set_setting("gdcc/build/c_compiler_kind", "ZIG_CC")
                    var analyze_start := Time.get_ticks_msec()
                    var analyzed: Dictionary = await client.analyze(diag_module_id, false).completed
                    var analyze_elapsed := Time.get_ticks_msec() - analyze_start
                    # Strong anchor: the analyze answered while the copy's compile was still in
                    # flight. A regression that made compile hold the DIAGNOSTICS module gate
                    # would let analyze return only after the compile finished (terminal here).
                    var task_view: Dictionary = await client.get_compile_task(first_task).completed
                    var task_state := str(task_view["result"]["state"]) if task_view["ok"] else "?"
                    var diag_alive: bool = native_build_held and analyzed["ok"] \
                            and str(analyzed["result"]["outcome"]) == "COMPLETED" \
                            and task_state == "RUNNING" \\
                            and manager.is_building() and toolbar.is_processing() and toolbar._build_button.text.begins_with("Building ")
                    var release_client := GdccRpcClient.new()
                    add_child(release_client)
                    release_client.host = "127.0.0.1"
                    release_client.port = int(_config["compile_release_port"])
                    var compile_released: Dictionary = await release_client.call_rpc("test.releaseCompile", {}).completed
                    release_client.queue_free()
                    _step("diag_alive_during_compile", diag_alive and compile_released["ok"],
                            "task_state=" + task_state + " elapsed_ms=" + str(analyze_elapsed))
                
                    var last_result := {}
                    var succeeded := false
                    var result_deadline := Time.get_ticks_msec() + 240000
                    while Time.get_ticks_msec() < result_deadline and not succeeded:
                        var polled: Dictionary = await client.get_last_compile_result(copy_module_id).completed
                        if polled["ok"] and polled["result"] != null:
                            last_result = polled["result"]
                            succeeded = str(last_result.get("outcome", "")) == "SUCCESS"
                        if not succeeded:
                            await get_tree().create_timer(0.5).timeout
                    # The same project identity gets one reusable directory per server endpoint.
                    var endpoint := client.host + "\\n" + str(client.port)
                    var build_dir: String = ProjectSettings.globalize_path(
                            "res://.godot/gdcc/" + copy_module_id + "/" + endpoint.sha256_text().left(16))
                    succeeded = succeeded and DirAccess.dir_exists_absolute(build_dir) \
                            and (DirAccess.get_directories_at(build_dir).size() \
                            + DirAccess.get_files_at(build_dir).size()) > 0
                    succeeded = succeeded and last_result["compileOptions"]["godotVersion"] == _config["version"] \\
                            and last_result["compileOptions"]["optimizationLevel"] == "DEBUG" \\
                            and last_result["compileOptions"]["strictMode"] == false \\
                            and last_result["compileOptions"]["cCompilerKind"] == null \\
                            and last_result["compileOptions"]["targetPlatform"] == _config["host"] \\
                            and not last_result["compileOptions"].has("webCoroStackKiB") \\
                            and not last_result["compileOptions"].has("webCoroAsyncifyKiB")
                    ProjectSettings.set_setting("gdcc/build/optimization_level", "DEBUG")
                    ProjectSettings.set_setting("gdcc/build/strict_mode", false)
                    _step("compile_succeeded", succeeded, str(last_result))
                    if not succeeded:
                        print("DOCK LOG:\\n" + dock._log_output.text)
                        return
                
                    var idle_deadline := Time.get_ticks_msec() + 30000
                    while compile_button.disabled and Time.get_ticks_msec() < idle_deadline:
                        await get_tree().process_frame
                    var copy_snapshot: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id}).completed
                    _step("project_module_name", copy_snapshot["ok"] and str(copy_snapshot["result"]["moduleName"]) == project_name)
                    var extension_path := "res://bin/gdcc.gdextension"
                    var metadata := ConfigFile.new()
                    var metadata_ok := metadata.load(extension_path) == OK
                    var library_path := ""
                    if metadata_ok:
                        var feature_key := OS.get_name().to_lower() + "." + Engine.get_architecture_name()
                        library_path = str(metadata.get_value("libraries", feature_key, ""))
                        metadata_ok = metadata.get_value("configuration", "entry_symbol", "") == "gdextension_entry" \\
                                and metadata.get_value("configuration", "compatibility_minimum", "") == _config["minimum"] \\
                                and metadata.get_value("configuration", "reloadable", false) == true \\
                                and metadata.get_section_keys("libraries") == PackedStringArray([feature_key]) \\
                                and not metadata.has_section_key("configuration", "gdcc_library_aliases")
                    var source_library := ""
                    for artifact in last_result["artifacts"]:
                        if str(artifact).get_extension() in ["dll", "so", "dylib"]:
                            source_library = str(artifact)
                    var deployed_ok := metadata_ok and library_path.begins_with("res://bin/") \\
                            and library_path.get_file().contains(project_name.replace("\\n", "_").validate_filename()) \\
                            and library_path.get_basename().ends_with("-" + FileAccess.get_sha256(source_library).left(16)) \\
                            and FileAccess.file_exists(library_path) and source_library != "" \\
                            and FileAccess.get_md5(library_path) == FileAccess.get_md5(source_library)
                    _step("library_deployed", deployed_ok, dock._log_output.text)
                    if not deployed_ok:
                        return
                    var enabled := GDExtensionManager.is_extension_loaded(extension_path) and ClassDB.class_exists("DockCompileProbe")
                    var probe: Variant = ClassDB.instantiate("DockCompileProbe") if enabled else null
                    # The independently refreshed labels may trail the current clock by a second.
                    var seconds_age := RegEx.create_from_string("^[0-9]+s ago$")
                    _step("extension_enabled", enabled and probe != null and int(probe.build_value()) == 1 \\
                            and manager.last_build_time > 0 \\
                            and EditorInterface.get_editor_settings().get_project_metadata("gdcc", "last_build_time", 0) == manager.last_build_time \\
                            and seconds_age.search(toolbar._last_build_label.text.trim_prefix("Last successful build: ")) != null \\
                            and seconds_age.search(dock._status_label.text.get_slice(" | Build: ", 1)) != null)
                    if not enabled or probe == null:
                        return
                    _step("extension_list_persisted", FileAccess.get_file_as_string("res://.godot/extension_list.cfg").split("\\n").has(extension_path))
                    var metadata_md5 := FileAccess.get_md5(extension_path)
                    var library_md5 := FileAccess.get_md5(library_path)
                    var invalid_result: Dictionary = last_result.duplicate(true)
                    invalid_result["artifacts"] = []
                    var empty_rejected: bool = not await manager._deploy_build_result(invalid_result, project_name)
                    invalid_result["artifacts"] = [source_library + ".missing." + source_library.get_extension()]
                    var missing_rejected: bool = not await manager._deploy_build_result(invalid_result, project_name)
                    invalid_result["outcome"] = "FAILURE"
                    var failed_rejected: bool = not await manager._deploy_build_result(invalid_result, project_name)
                    invalid_result = last_result.duplicate(true)
                    invalid_result["sourcePaths"] = ["res://addons/gdcc/gdcc_script.gd3"]
                    var addon_rejected: bool = not await manager._deploy_build_result(invalid_result, project_name)
                    _step("invalid_deployment_preserves_build", empty_rejected and missing_rejected and failed_rejected and addon_rejected \\
                            and FileAccess.get_md5(extension_path) == metadata_md5 \\
                            and FileAccess.get_md5(library_path) == library_md5 and int(probe.build_value()) == 1)
                
                    var invalid_metadata_ok := true
                    for key in ["gdcc_library_aliases", "gdcc_libraries", "gdcc_managed"]:
                        var malformed := ConfigFile.new()
                        invalid_metadata_ok = invalid_metadata_ok and malformed.load(extension_path) == OK
                        malformed.set_value("configuration", key, "invalid")
                        invalid_metadata_ok = invalid_metadata_ok and malformed.save(extension_path) == OK
                        var malformed_md5 := FileAccess.get_md5(extension_path)
                        var before_files := DirAccess.get_files_at("res://bin")
                        before_files.sort()
                        var rejected: bool = not await manager._deploy_build_result(last_result, project_name)
                        var after_files := DirAccess.get_files_at("res://bin")
                        after_files.sort()
                        invalid_metadata_ok = invalid_metadata_ok and rejected and before_files == after_files \\
                                and FileAccess.get_md5(extension_path) == malformed_md5 \\
                                and FileAccess.get_md5(library_path) == library_md5
                        invalid_metadata_ok = invalid_metadata_ok and metadata.save(extension_path) == OK
                    _step("invalid_metadata_preserves_build", invalid_metadata_ok, dock._log_output.text)
                
                    # Ownership records cannot authorize deletion outside the direct bin directory.
                    var external_path := "res://foreign_build.keep"
                    _write_text_file(external_path, "project-owned file")
                    var recorded_libraries: PackedStringArray = metadata.get_value("configuration", "gdcc_libraries")
                    recorded_libraries.append(external_path)
                    recorded_libraries.append("res://bin/../foreign_build.keep")
                    metadata.set_value("configuration", "gdcc_libraries", recorded_libraries)
                    metadata.save(extension_path)
                
                    # Seed the old descriptor format: even a real debug entry must not shadow Release.
                    var library_key := OS.get_name().to_lower() + "." + Engine.get_architecture_name()
                    var debug_key := OS.get_name().to_lower() + ".debug." + Engine.get_architecture_name()
                    var release_key := OS.get_name().to_lower() + ".release." + Engine.get_architecture_name()
                    metadata.erase_section_key("libraries", library_key)
                    metadata.set_value("libraries", debug_key, library_path)
                    metadata.set_value("libraries", release_key, library_path)
                    metadata.set_value("libraries", "android.x86_64", "res://bin/foreign_generic.so")
                    metadata.set_value("libraries", "android.debug.x86_64", "res://bin/foreign_debug.so")
                    metadata.set_value("libraries", "android.release.x86_64", "res://bin/foreign_release.so")
                    metadata.set_value("libraries", "android.debug.arm64", "res://bin/foreign_debug_arm64.so")
                    metadata.set_value("libraries", "android.release.arm64", "res://bin/foreign_debug_arm64.so")
                    metadata.set_value("libraries", "web.release.wasm32", "res://bin/foreign_release.wasm")
                    metadata.set_value("configuration", "gdcc_library_aliases", PackedStringArray([release_key]))
                    metadata.save(extension_path)
                    var web_key := "web.wasm32.nothreads.web_extensions"
                    var release_result: Dictionary = last_result.duplicate(true)
                    release_result["compileOptions"]["optimizationLevel"] = "RELEASE"
                    release_result["compileOptions"]["godotVersion"] = "V451"
                    var release_installed: bool = await manager._deploy_build_result(release_result, project_name)
                    var activation_deadline := Time.get_ticks_msec() + 30000
                    while not manager._pending_activation.is_empty() and Time.get_ticks_msec() < activation_deadline:
                        await get_tree().process_frame
                    var variants := ConfigFile.new()
                    var variants_ok := release_installed and variants.load(extension_path) == OK
                    var release_library := str(variants.get_value("libraries", library_key, ""))
                    variants_ok = variants_ok and release_library != library_path and FileAccess.file_exists(release_library) \\
                            and release_library.get_file().contains("_release_") \\
                            and not variants.has_section_key("libraries", debug_key) \\
                            and not variants.has_section_key("libraries", release_key) \\
                            and not variants.has_section_key("configuration", "gdcc_library_aliases") \\
                            and variants.get_section_keys("libraries").size() == 4 \\
                            and str(variants.get_value("libraries", "android.x86_64", "")) == "res://bin/foreign_generic.so" \\
                            and str(variants.get_value("libraries", "android.arm64", "")) == "res://bin/foreign_debug_arm64.so" \\
                            and str(variants.get_value("libraries", web_key, "")) == "res://bin/foreign_release.wasm"
                    for key in variants.get_section_keys("libraries"):
                        variants_ok = variants_ok and (key == web_key or key.split(".").size() == 2)
                    variants.set_value("libraries", "web.wasm32", "res://bin/old.wasm")
                    variants_ok = variants_ok and variants.save(extension_path) == OK
                    var web_source := "res://.godot/gdcc/web.wasm"
                    _write_text_file(web_source, "Web deployment fixture")
                    var web_result: Dictionary = last_result.duplicate(true)
                    web_result["compileOptions"]["targetPlatform"] = "WEB_WASM32"
                    web_result["compileOptions"]["godotVersion"] = "V480"
                    web_result["artifacts"] = [ProjectSettings.globalize_path(web_source)]
                    var warning_start: int = dock._log_output.text.length()
                    var web_installed: bool = await manager._deploy_build_result(web_result, "godot.Jam#2?%")
                    activation_deadline = Time.get_ticks_msec() + 30000
                    while not manager._pending_activation.is_empty() and Time.get_ticks_msec() < activation_deadline:
                        await get_tree().process_frame
                    # ConfigFile.load merges keys, so discard the seeded broad key before checking the file on disk.
                    variants.clear()
                    variants_ok = variants_ok and web_installed and variants.load(extension_path) == OK
                    var web_path := str(variants.get_value("libraries", web_key, ""))
                    variants_ok = variants_ok and web_path.begins_with("res://bin/gdcc_godot.Jam_2___web_debug_wasm32-") \\
                            and web_path.ends_with(".wasm") and FileAccess.file_exists(web_path) \\
                            and not variants.has_section_key("libraries", "web.wasm32") \\
                            and not variants.has_section_key("libraries", "web.release.wasm32")
                    var warning := "WARNING: compatibility_minimum changed from "
                    var up := warning + "4.5 to 4.8. Rebuild these targets with Godot 4.8: android.arm64, android.x86_64, " + library_key
                    var down := warning + "4.8 to 4.5. Rebuild these targets with Godot 4.5: android.arm64, android.x86_64, " + web_key
                    var debug_result: Dictionary = last_result.duplicate(true)
                    debug_result["compileOptions"]["godotVersion"] = "V451"
                    var debug_installed: bool = await manager._deploy_build_result(debug_result, project_name)
                    activation_deadline = Time.get_ticks_msec() + 30000
                    while not manager._pending_activation.is_empty() and Time.get_ticks_msec() < activation_deadline:
                        await get_tree().process_frame
                    variants.clear()
                    variants_ok = variants_ok and debug_installed and variants.load(extension_path) == OK \\
                            and str(variants.get_value("libraries", library_key, "")) == library_path \\
                            and not variants.has_section_key("libraries", release_key) \\
                            and str(variants.get_value("libraries", "android.x86_64", "")) == "res://bin/foreign_generic.so" \\
                            and str(variants.get_value("libraries", web_key, "")) == web_path \\
                            and FileAccess.get_file_as_string(web_path) == "Web deployment fixture" \\
                            and FileAccess.get_file_as_string(external_path) == "project-owned file"
                    var version_messages: String = dock._log_output.text.substr(warning_start)
                    _step("version_warning", version_messages.contains(up) and version_messages.contains(down) and version_messages.count(warning) == 2, version_messages)
                    _step("optimization_selection_replaces_current_target", variants_ok, dock._log_output.text)
                
                    # Rebuild through the real UI after a sync: both the new copy's source and
                    # a live instance's behavior must change, not just a comment or file timestamp.
                    var updated_src := fixture_src.replace("return 1", "return 2")
                    _write_text_file(fixture_path, updated_src)
                    service.notify_filesystem_changed()
                    var resynced := false
                    var resync_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < resync_deadline and not resynced:
                        var reread: Dictionary = await client.read_file(diag_module_id, "/src/compile_probe.gd3").completed
                        resynced = reread["ok"] and str(reread["result"]) == updated_src
                        if not resynced:
                            await get_tree().create_timer(0.2).timeout
                    _step("fixture_resynced", not compile_button.disabled and resynced)
                    if not resynced:
                        return
                    # A real compile error must be visible without losing the installed build.
                    var broken_src: String = updated_src.replace("return 2", "return missing_build_symbol")
                    _write_text_file(fixture_path, broken_src)
                    await manager.build_project()
                    _step("compile_failure_visible", dock._log_output.text.contains("compile_probe.gd3") \\
                            and dock._log_output.text.contains("missing_build_symbol") and manager.last_build_failed \\
                            and toolbar._build_button.text == "Build" \\
                            and not manager.is_building() and toolbar._last_failure_label.visible \\
                            and toolbar._build_button.icon == toolbar.get_theme_icon("StatusError", "EditorIcons") \\
                            and toolbar._build_button.icon_alignment == HORIZONTAL_ALIGNMENT_RIGHT \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts [last build failed]" \\
                            and GDExtensionManager.is_extension_loaded(extension_path) and int(probe.build_value()) == 1,
                            dock._log_output.text)
                    _write_text_file(fixture_path, updated_src)
                    # A real Release build must replace the Debug DLL used by this debug editor.
                    ProjectSettings.set_setting("gdcc/build/optimization_level", "RELEASE")
                    toolbar._build_button.pressed.emit()
                    ProjectSettings.set_setting("gdcc/build/c_compiler_kind", "AUTO")
                    # Waiting for the new task id first pins the ordering: anything observed
                    # afterwards belongs to the re-copied module, never to the pre-delete one.
                    var second_task: int = -1
                    var second_start_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < second_start_deadline and second_task < 0:
                        var current: int = int(manager._current_task_id)
                        if current > first_task:
                            second_task = current
                        await get_tree().process_frame
                    var second_ok: bool = second_task > 0
                    var second_deadline := Time.get_ticks_msec() + 240000
                    var second_success := false
                    var second_result := {}
                    while Time.get_ticks_msec() < second_deadline and not second_success:
                        var polled2: Dictionary = await client.get_last_compile_result(copy_module_id).completed
                        if polled2["ok"] and polled2["result"] != null:
                            second_result = polled2["result"]
                            second_success = str(polled2["result"].get("outcome", "")) == "SUCCESS"
                        if not second_success:
                            await get_tree().create_timer(0.5).timeout
                    # Post-success content check (read_file blocks behind the copy's module
                    # gate while the compile runs, so it only answers afterwards): the
                    # re-created copy must carry the UPDATED source. With a stale-copy reuse
                    # bug the old content would survive; with a skipped recopy the id would
                    # still hold the pre-edit bytes.
                    var fresh_copy := false
                    if second_success:
                        var copy_read: Dictionary = await client.read_file(copy_module_id, "/src/compile_probe.gd3").completed
                        fresh_copy = copy_read["ok"] and str(copy_read["result"]) == updated_src
                    _step("recompile_replaces_copy", second_ok and fresh_copy and second_success,
                            "first_task=" + str(first_task) + " second_task=" + str(second_task)
                            + " fresh_copy=" + str(fresh_copy))
                    if not (second_ok and fresh_copy and second_success):
                        print("DOCK LOG:\\n" + dock._log_output.text)
                        return
                
                    _step("fixed_build_paths", str(second_result["compileOptions"]["projectPath"]).replace("\\\\", "/") == build_dir \\
                            and second_result["compileOptions"]["optimizationLevel"] == "RELEASE" \\
                            and second_result["compileOptions"]["cCompilerKind"] == "ZIG_CC")
                
                    idle_deadline = Time.get_ticks_msec() + 30000
                    while compile_button.disabled and Time.get_ticks_msec() < idle_deadline:
                        await get_tree().process_frame
                    variants.clear()
                    variants_ok = variants.load(extension_path) == OK \\
                            and str(variants.get_value("libraries", library_key, "")).get_file().contains("_release_") \\
                            and not variants.has_section_key("libraries", debug_key) \\
                            and not variants.has_section_key("libraries", release_key) \\
                            and str(variants.get_value("libraries", "android.x86_64", "")) == "res://bin/foreign_generic.so" \\
                            and str(variants.get_value("libraries", "android.arm64", "")) == "res://bin/foreign_debug_arm64.so" \\
                            and str(variants.get_value("libraries", web_key, "")) == web_path \\
                            and FileAccess.get_file_as_string(web_path) == "Web deployment fixture"
                    _step("rebuilt_extension_enabled", not compile_button.disabled \\
                            and not manager.last_build_failed and not toolbar._last_failure_label.visible \\
                            and toolbar._build_button.tooltip_text == "Compile GDCC scripts" \\
                            and GDExtensionManager.is_extension_loaded(extension_path) \\
                            and int(probe.build_value()) == 2 and variants_ok and not manager.is_building() \\
                            and toolbar._build_button.text == "Build" and not toolbar.is_processing(), dock._log_output.text)
                    if probe != null:
                        probe.free()
                
                    var final_analyze: Dictionary = await client.analyze(diag_module_id, false).completed
                    diag_options = await client.call_rpc("options.get", {"moduleId": diag_module_id}).completed
                    _step("diag_still_responsive", final_analyze["ok"]
                            and str(final_analyze["result"]["outcome"]) == "COMPLETED" \\
                            and diag_options["ok"] and diag_options["result"]["cCompilerKind"] == "ZIG_CC" \\
                            and diag_options["result"]["targetPlatform"] == "WEB_WASM32" \\
                            and diag_options["result"].get("webCoroStackKiB") == 512 \\
                            and diag_options["result"].get("webCoroAsyncifyKiB") == 48)
                
                    # Independent server reservations must not let two builders share C/objects.
                    var other_client := GdccRpcClient.new()
                    add_child(other_client)
                    other_client.host = client.host
                    other_client.port = int(_config["other_rpc_port"])
                    await other_client.create_module(diag_module_id, "other diagnostics").completed
                    var other_dock: Variant = manager.get_script().new()
                    other_dock._client = other_client
                    var other_id: String = await other_dock._prepare_compile_copy(diag_module_id, project_name)
                    var other_options: Dictionary = await other_client.call_rpc("options.get", {"moduleId": other_id}).completed
                    var original_owner: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id + "_owner"}).completed
                    var other_endpoint := other_client.host + "\\n" + str(other_client.port)
                    var other_dir: String = ProjectSettings.globalize_path(
                            "res://.godot/gdcc/" + copy_module_id + "/" + other_endpoint.sha256_text().left(16))
                    _step("server_build_paths_isolated", other_id == copy_module_id and other_options["ok"] \\
                            and str(other_options["result"]["projectPath"]).replace("\\\\", "/") == other_dir \\
                            and other_dir != build_dir and original_owner["ok"] \\
                            and str(original_owner["result"]["moduleName"]) == manager._compile_owner_token)
                    other_dock._exit_tree()
                    other_dock.free()
                    await other_client.delete_module(diag_module_id).completed
                    other_client.queue_free()
                    manager._exit_tree()
                    var released: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id + "_owner"}).completed
                    var deleted_copy: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_module_id}).completed
                    _step("compile_owner_released", not released["ok"] and int(released["error"]["code"]) == -32000 \\
                            and not deleted_copy["ok"] and int(deleted_copy["error"]["code"]) == -32000)
                
                    # A different diagnostics session and dock still resolve to the same disk identity.
                    var next_diag_id := diag_module_id + "_next_session"
                    await client.call_rpc("module.copy", {"sourceModuleId": diag_module_id, "newModuleId": next_diag_id}).completed
                    var next_dock: Variant = manager.get_script().new()
                    next_dock._client = client
                    var reused_id: String = await next_dock._prepare_compile_copy(next_diag_id, project_name)
                    var reused_options: Dictionary = await client.call_rpc("options.get", {"moduleId": reused_id}).completed
                    _step("new_session_reuses_identity", reused_id == copy_module_id and reused_options["ok"] \\
                            and str(reused_options["result"]["projectPath"]).replace("\\\\", "/") == build_dir)
                    next_dock._exit_tree()
                    next_dock.free()
                    await client.delete_module(next_diag_id).completed
                    await _build_inputs(manager, toolbar, service, client, fixture_path, fixture_src, extension_path)
                    _step("survived", true)
                
                func _script_action(action: String) -> bool:
                    var editor := EditorInterface.get_script_editor()
                    for menu in editor.find_children("*", "PopupMenu", true, false):
                        for idx in menu.item_count:
                            if menu.get_item_text(idx) == action:
                                menu.id_pressed.emit(menu.get_item_id(idx))
                                return true
                    return false
                
                func _build_value(manager: Node, expected: int) -> bool:
                    await manager.build_project()
                    var deadline := Time.get_ticks_msec() + 20000
                    while manager.is_building() and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                    var instance: Object = ClassDB.instantiate("DockCompileProbe")
                    var value: int = instance.call("build_value")
                    instance.free()
                    return not manager.last_build_failed and not manager.is_building() and value == expected
                
                func _build_inputs(manager: Node, toolbar: Node, service: Node, client: Node, path: String, src: String, extension: String) -> void:
                    ProjectSettings.set_setting("gdcc/build/c_compiler_kind", "AUTO")
                    ProjectSettings.set_setting("gdcc/build/optimization_level", "DEBUG")
                    ProjectSettings.set_setting("gdcc/build/strict_mode", false)
                    var module_id: String = service.get_diag_module_id()
                    var warnings: Array = []
                    manager.no_build_scripts.connect(func(message: String) -> void: warnings.append(message))
                    var notice: AcceptDialog
                    for child in toolbar.get_children():
                        if child is AcceptDialog:
                            notice = child
                    manager._set_last_build_failed(true)
                    var previous: float = manager.last_compile_time
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(path))
                    var start := Time.get_ticks_msec()
                    await manager.build_project()
                    var copy_id: String = manager._compile_module_id(ProjectSettings.get_setting("application/config/name"))
                    var absent: Dictionary = await client.call_rpc("module.get", {"moduleId": copy_id}).completed
                    _step("no_scripts", Time.get_ticks_msec() - start < 5000 and warnings.size() == 1 and notice.visible
                            and notice.dialog_text.contains("rename") and manager.last_compile_time == previous
                            and manager.last_build_failed and not absent["ok"] and GDExtensionManager.is_extension_loaded(extension), str(warnings))
                    notice.hide()
                    var last_round: int = service.diag_channel_status()["last_round_msec"]
                    # Allow the normal debounce to elapse. Neither a successful empty analysis
                    # nor a failed one waiting for retry may follow the skipped build.
                    await get_tree().create_timer(2.0).timeout
                    var status: Dictionary = service.diag_channel_status()
                    _step("empty_module_idle", status["ready"] and status["last_failure"] == ""
                            and status["last_round_msec"] == last_round and not service.scheduler().busy_wanted(), str(status))
                    _write_text_file(path, src)
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING, PackedStringArray(["addons/gdcc/*", "compile_probe.gd3"]))
                    await manager.build_project()
                    _step("excluded_scripts", warnings.size() == 2 and notice.visible and notice.dialog_text.contains("excluded_globs"))
                    notice.hide()
                    var edit := await _open_in_script_editor(path)
                    _step("opened_exclusion", edit != null and await _build_value(manager, 1))
                    EditorInterface.get_file_system_dock().file_removed.emit(path)
                    await manager.build_project()
                    _step("closed_exclusion", warnings.size() == 3 and notice.visible and notice.dialog_text.contains("excluded_globs"))
                    notice.hide()
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING, service.default_excluded_globs())
                    _write_text_file(path, src.replace("return 1", "return 3"))
                    _step("created_disk", await _build_value(manager, 3))
                    _write_text_file(path, src.replace("return 1", "return 4"))
                    service.notify_filesystem_changed()
                    var deadline := Time.get_ticks_msec() + 5000
                    var pending := false
                    while not pending and Time.get_ticks_msec() < deadline:
                        var read: Dictionary = await client.read_file(module_id, "/src/compile_probe.gd3").completed
                        pending = read["ok"] and str(read["result"]).contains("return 4") and service.registry().is_dirty(path)
                    _write_text_file(path, src.replace("return 1", "return 5"))
                    _step("rapid_disk", pending and await _build_value(manager, 5))
                    var editor := EditorInterface.get_script_editor()
                    # JSON opens in the text editor without depending on the file dialog's parent.
                    _write_text_file("res://aaa_notes.json", "{}")
                    EditorInterface.edit_resource(ResourceLoader.load("res://aaa_notes.json"))
                    await get_tree().process_frame
                    edit = await _open_in_script_editor(path)
                    var tabs := editor.get_open_script_editors()
                    if tabs.size() == 2 and tabs[1].get_class() == "TextEditor":
                        tabs[1].get_parent().move_child(tabs[1], 0)
                        tabs = editor.get_open_script_editors()
                    _step("mixed_editors", tabs.size() >= 2 and tabs[0].get_class() == "TextEditor" and edit != null, str(tabs))
                    if edit == null:
                        return
                    # Use Godot's default tab indentation so Save doesn't add an extra undo step.
                    edit.select_all()
                    edit.insert_text_at_caret(src.replace("    return 1", "\\treturn 6"))
                    _step("unsaved", await _build_value(manager, 6))
                    edit.begin_complex_operation()
                    edit.set_line(3, "\\treturn 7")
                    edit.end_complex_operation()
                    var saved := _script_action("Save")
                    _step("saved", saved and FileAccess.get_file_as_string(path).contains("return 7") and await _build_value(manager, 7))
                    edit.undo()
                    _step("undo_save", edit.text.contains("return 6") and await _build_value(manager, 6), edit.text)
                    ProjectSettings.set_setting("gdcc/build/optimization_level", "RELEASE")
                    _step("uploaded_buffer", await _build_value(manager, 6))
                    EditorInterface.get_file_system_dock().file_removed.emit(path)
                    _step("discard_uploaded", await _build_value(manager, 7))
                    edit = await _open_in_script_editor(path)
                    edit.select_all()
                    edit.insert_text_at_caret(src.replace("return 1", "return 8"))
                    EditorInterface.get_file_system_dock().file_removed.emit(path)
                    _step("discard_pending", await _build_value(manager, 7))
                    edit = await _open_in_script_editor(path)
                    await _open_in_script_editor("res://src/test.gd")
                    _write_text_file(path, src.replace("return 1", "return 9"))
                    ProjectSettings.set_setting("gdcc/build/godot_version", "4.5.1")
                    manager.get_parent()._on_project_settings_changed()
                    var switch_deadline := Time.get_ticks_msec() + 30000
                    while (not service.is_diag_ready() or manager.build_warning() != "") and Time.get_ticks_msec() < switch_deadline:
                        await get_tree().process_frame
                    var old_target := ConfigFile.new()
                    _step("background_disk", service.is_path_open_in_editor(path) and await _build_value(manager, 9) \\
                            and old_target.load(extension) == OK and old_target.get_value("configuration", "compatibility_minimum") == "4.5")
                    var control := GdccRpcClient.new()
                    add_child(control)
                    control.host = "127.0.0.1"
                    control.port = int(_config["compile_release_port"])
                    await control.call_rpc("test.holdUntilCancel", {}).completed
                    control.queue_free()
                    manager.build_timeout_msec = 1000
                    ProjectSettings.set_setting("gdcc/build/target_platform", "WEB_WASM32")
                    ProjectSettings.set_setting("gdcc/build/web_coro_stack_kib", 256)
                    ProjectSettings.set_setting("gdcc/build/web_coro_asyncify_kib", 16)
                    await manager.build_project()
                    var delayed_id: int = manager._current_task_id
                    _step("poll_timeout", manager.last_build_failed and delayed_id > 0)
                    manager.build_timeout_msec = 60000
                    manager.cancel_timeout_msec = 10000
                    ProjectSettings.set_setting("gdcc/build/target_platform", "AUTO")
                    _write_text_file(path, src.replace("return 1", "return 10"))
                    var rebuilt := await _build_value(manager, 10)
                    var old: Dictionary = await client.get_compile_task(delayed_id).completed
                    _step("delayed_cancel_rebuild", rebuilt and old["ok"] and old["result"]["state"] == "CANCELED")
                
                func _run_diag_revalidate_mode() -> void:
                    TranslationServer.set_locale("en")
                    var service := _service()
                    var lang := _find_gd3_language()
                    if service == null or lang == null:
                        _step("service_ready", false, "GdccEditorService or GD3 language missing")
                        return
                    var lsp_port := int(_config["lsp_port"])
                    var rpc_port := int(_config["rpc_port"])
                    var closed_port := int(_config["closed_port"])
                    _step("service_ready", service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK)
                
                    var base_path := "res://rv_base.gd"
                    var target_path := "res://rv_target.gd3"
                    var other_path := "res://rv_other.gd3"
                    var clean_src := "class_name RvTarget\\nextends Node\\n"
                    # Same gdcc-only diagnostic family as `gdcc_diag` (path-based extends of a
                    # .gd): legal GDScript (the LSP stays silent), rejected by gdcc.
                    var err_src := "class_name RvTarget\\nextends \\"res://rv_base.gd\\"\\n"
                    _write_text_file(base_path, "extends Node\\n")
                    _write_text_file(target_path, clean_src)
                    _write_text_file(other_path, "class_name RvOther\\nextends Node\\n")
                    service.notify_filesystem_changed()
                    _step("fixtures_written", true)
                
                    # Clean round: both fixtures analyzed at version 1 (clean rounds serve EMPTY
                    # diagnostics, so the merge is observed via the version-freshness probe).
                    var analysis_ok: bool = await _wait_diag_ready(service, 45.0)
                    analysis_ok = analysis_ok and await _wait_diag_current(service, target_path, 1, 60.0)
                    analysis_ok = analysis_ok and await _wait_diag_current(service, other_path, 1, 60.0)
                    _step("analysis_ready", analysis_ok)
                
                    # Open the target in the script editor — revalidation only ever fires on the
                    # CURRENT tab. The enable-validation on open sees the clean v1 buffer (== the
                    # reconciled registry text), so it creates no new version and no merge.
                    # 4.5: get_base_editor() IS the CodeEdit (the validate_script signal lives on
                    # its CodeTextEditor parent; the plugin's relay resolves that wrapper).
                    EditorInterface.set_main_screen_editor("Script")
                    var target_res: Resource = ResourceLoader.load(target_path)
                    if target_res != null:
                        EditorInterface.edit_resource(target_res)
                    var code_edit: CodeEdit = null
                    var probe := "res=" + str(target_res != null)
                    var open_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < open_deadline and code_edit == null:
                        await get_tree().process_frame
                        var se := EditorInterface.get_script_editor()
                        var cur := se.get_current_editor()
                        var cur_script := se.get_current_script()
                        if cur != null and cur_script != null and cur_script.resource_path == target_path:
                            var candidate: Control = cur.get_base_editor()
                            probe = "cand=" + str(candidate != null)
                            if candidate is CodeEdit:
                                code_edit = candidate as CodeEdit
                    _step("editor_opened", code_edit != null, probe)
                
                    # set_text models the user's edit. The counter baseline must be read only
                    # AFTER the editor's own idle beat for that change has landed: in the
                    # clean→error direction the idle delay is 1.5s (set_error_count switches to
                    # the 0.5s with-errors cadence only once errors are displayed, 4.5
                    # code_editor.cpp:1733-1737) while the analysis debounce is 0.8s, so the
                    # merge can land BEFORE the idle — a post-merge counter window would then
                    # pass on the idle beat alone. Settling first also lets
                    # the idle validation itself push version 2 (no driver-side push needed).
                    if code_edit != null:
                        code_edit.set_text(err_src)
                        _last_text_change_msec = Time.get_ticks_msec()
                    await _settle_past_idle()
                    var pushed_v2: bool = service.registry().live_version(target_path) == 2
                    var merged: bool = pushed_v2 and await _wait_diag_current(service, target_path, 2, 60.0)
                    var fired := false
                    if merged:
                        fired = await _wait_validate_advance(_lang_validate_count(), 45)
                    # Content anchor (driver-side, after the signal): the v2 cache serves the
                    # gdcc error that the signal-triggered validation displayed.
                    var shown_result: Dictionary = lang._validate(err_src, target_path, true, true, true, true)
                    var gdcc_shown := false
                    for e in shown_result.get("errors", []):
                        if str(e.get("message", "")).begins_with("[gdcc sema.class_skeleton]"):
                            gdcc_shown = true
                    _step("signal_revalidates", merged and fired and gdcc_shown,
                            "merged=" + str(merged) + " fired=" + str(fired)
                            + " shown=" + str(gdcc_shown))
                
                    # Same-version re-merge must NOT revalidate: nothing became newly readable.
                    # Settle past the previous change's idle beat first so only the relay could
                    # move the counter in this window.
                    await _settle_past_idle()
                    var round_before: int = service.scheduler().last_round_msec()
                    var quiet_baseline := _lang_validate_count()
                    service.scheduler().request_full_reanalysis()
                    var reround := false
                    var reround_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < reround_deadline and not reround:
                        reround = service.scheduler().last_round_msec() != round_before
                        await get_tree().process_frame
                    var quiet_frames := 0
                    while quiet_frames < 30:
                        await get_tree().process_frame
                        quiet_frames += 1
                    _step("same_version_remerge_quiet", reround
                            and _lang_validate_count() == quiet_baseline,
                            "reround=" + str(reround))
                
                    # Version advance with an UNCHANGED diagnostic payload must revalidate
                    # (a pre-merge validation of v3 necessarily read an empty cache).
                    var err_src_v3 := err_src + "# same diagnostic, new version\\n"
                    if code_edit != null:
                        code_edit.set_text(err_src_v3)
                        _last_text_change_msec = Time.get_ticks_msec()
                    lang._validate(err_src_v3, target_path, true, true, true, true)
                    var merged_v3: bool = await _wait_diag_current(service, target_path, 3, 60.0)
                    var fired_v3 := false
                    if merged_v3:
                        fired_v3 = await _wait_validate_advance(_lang_validate_count(), 45)
                    _step("new_version_same_diag_fires", merged_v3 and fired_v3,
                            "merged=" + str(merged_v3) + " fired=" + str(fired_v3))
                
                    # A merge covering a NON-current path must not revalidate anything (only the
                    # current tab's script is revalidated): rv_target stays the current tab
                    # while rv_other gets a fresh background version. (Driving this through a
                    # tab switch would be self-defeating: leaving a dirty tab makes the editor
                    # re-validate its buffer, which bumps the registry and confuses versions.)
                    # No text change happens here, so no idle beat can interfere.
                    var baseline_vs := _lang_validate_count()
                    var v_other: int = service.notify_source_changed(other_path,
                            "class_name RvOther\\nextends Node\\n# background round\\n")
                    var merged_other: bool = v_other > 0 \\
                            and await _wait_diag_current(service, other_path, v_other, 60.0)
                    var drop_frames := 0
                    while drop_frames < 30:
                        await get_tree().process_frame
                        drop_frames += 1
                    _step("non_current_tab_dropped", merged_other
                            and _lang_validate_count() == baseline_vs,
                            "merged=" + str(merged_other))
                
                    # Popup deferral (rv_target is still the current tab). The buffer is set to
                    # the SAME text the new registry version records, so the re-sent validation
                    # displays the merged diagnostics instead of reading an empty cache (review
                    # finding). The caret must sit on a word base matching the probe option: the
                    # filter cancels the popup outright when the completion base is empty (4.5
                    # code_edit.cpp `_filter_code_completion_candidates_impl`) and drops options
                    # that are not subsequence matches of the base.
                    var popup_src := err_src + "# popup deferred\\n"
                    if code_edit != null:
                        code_edit.set_text(popup_src)
                        _last_text_change_msec = Time.get_ticks_msec()
                    lang._validate(popup_src, target_path, true, true, true, true)
                    var v_popup: int = service.registry().live_version(target_path)
                    var popup_ok := false
                    if code_edit != null:
                        code_edit.set_caret_line(0)
                        code_edit.set_caret_column("class_name RvTarget".length())
                        code_edit.add_code_completion_option(9, "RvTargetProbe", "RvTargetProbe", Color(1, 1, 1))
                        code_edit.update_code_completion_options(true)
                        popup_ok = not code_edit.get_code_completion_options().is_empty()
                    var merged_popup := false
                    if popup_ok and v_popup > 0:
                        merged_popup = await _wait_diag_current(service, target_path, v_popup, 60.0)
                    # The merge landed while the popup is open: the relay must defer, so the
                    # counter stays flat through this window.
                    var defer_baseline := _lang_validate_count()
                    var defer_frames := 0
                    while defer_frames < 30:
                        await get_tree().process_frame
                        defer_frames += 1
                    var deferred: bool = _lang_validate_count() == defer_baseline
                    var resent := false
                    if deferred and code_edit != null:
                        code_edit.cancel_code_completion()
                        resent = await _wait_validate_advance(defer_baseline, 60)
                    # Content anchor: the re-sent validation's cache version equals the buffer
                    # version, so the deferred diagnostics are actually displayable.
                    var popup_shown := false
                    if resent:
                        var popup_result: Dictionary = lang._validate(popup_src, target_path, true, true, true, true)
                        for e in popup_result.get("errors", []):
                            if str(e.get("message", "")).begins_with("[gdcc sema.class_skeleton]"):
                                popup_shown = true
                    _step("popup_deferral", popup_ok and merged_popup and deferred and resent
                            and popup_shown,
                            "popup=" + str(popup_ok) + " merged=" + str(merged_popup)
                            + " deferred=" + str(deferred) + " resent=" + str(resent)
                            + " shown=" + str(popup_shown))
                
                    # Endpoint retarget through the PROJECT-SETTINGS path (item 3): the
                    # settings-changed relay in plugin.gd is the real production entry point;
                    # a dead endpoint must reset the channel and surface a failure reason, a
                    # live one must recover READY.
                    var dock: Variant = _find_gdcc_dock()
                    # Baseline: pin the configured endpoint to the live test server first — the
                    # explicit install above bypassed the settings, and production never lets
                    # configured/effective diverge. The relay no-ops an unchanged retarget.
                    ProjectSettings.set_setting("gdcc/compilation_server/host", "127.0.0.1")
                    ProjectSettings.set_setting("gdcc/compilation_server/port", rpc_port)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    # The settings-changed emission is deferred (per-frame coalesced): poll a
                    # few frames for the relay to land the retarget on the dead endpoint.
                    ProjectSettings.set_setting("gdcc/compilation_server/port", closed_port)
                    var closed_ok := false
                    var retarget_deadline := Time.get_ticks_msec() + 10000
                    while Time.get_ticks_msec() < retarget_deadline and not closed_ok:
                        closed_ok = service.rpc_port() == closed_port
                        if not closed_ok:
                            await get_tree().process_frame
                    closed_ok = closed_ok \\
                            and int(ProjectSettings.get_setting("gdcc/compilation_server/port")) == closed_port
                    var failure_seen := false
                    var fail_deadline := Time.get_ticks_msec() + 20000
                    while closed_ok and Time.get_ticks_msec() < fail_deadline and not failure_seen:
                        var st: Dictionary = service.diag_channel_status()
                        if str(st.get("last_failure", "")) != "" and not service.is_diag_ready():
                            failure_seen = true
                        await get_tree().process_frame
                    var status_closed := false
                    var status_deadline := Time.get_ticks_msec() + 8000
                    while failure_seen and dock != null and Time.get_ticks_msec() < status_deadline and not status_closed:
                        var closed_text: String = dock.get("_status_label").text
                        status_closed = closed_text.begins_with("Disconnected | Diagnostics: ") \\
                                and closed_text.contains(" | Build: ") and not closed_text.contains("\\n")
                        await get_tree().process_frame
                    _step("endpoint_retarget_closed", closed_ok and failure_seen and status_closed,
                            "retargeted=" + str(closed_ok) + " failure=" + str(failure_seen)
                            + " status=" + str(status_closed))
                
                    ProjectSettings.set_setting("gdcc/compilation_server/port", rpc_port)
                    var recover_deadline := Time.get_ticks_msec() + 10000
                    while Time.get_ticks_msec() < recover_deadline and service.rpc_port() != rpc_port:
                        await get_tree().process_frame
                    var recovered: bool = service.rpc_port() == rpc_port and await _wait_diag_ready(service, 45.0)
                    var status_ready := false
                    var ready_text_deadline := Time.get_ticks_msec() + 8000
                    while recovered and dock != null and Time.get_ticks_msec() < ready_text_deadline and not status_ready:
                        var ready_text: String = dock.get("_status_label").text
                        status_ready = ready_text.begins_with("Connected | Diagnostics: ")
                        await get_tree().process_frame
                    _step("endpoint_retarget_recover", recovered and status_ready,
                            "recovered=" + str(recovered) + " status=" + str(status_ready))
                
                    # Single-sourcing across a plugin cycle (item 3): install() must read the
                    # configured ProjectSettings pair, so the re-enabled plugin lands on the same
                    # endpoint without any settings rewrite.
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var service2 := _service()
                    var persisted := false
                    if service2 != null:
                        persisted = service2.rpc_port() == rpc_port
                    var ready_after: bool = persisted and await _wait_diag_ready(service2, 45.0)
                    _step("endpoint_persists_after_toggle", ready_after,
                            "port=" + (str(service2.rpc_port()) if service2 != null else "n/a"))
                
                    # The dock is recreated by the re-enable: re-locate it and confirm the
                    # status row reflects the recovered channel (connected + a
                    # completed analysis round).
                    var dock2: Variant = _find_gdcc_dock()
                    var status_final := false
                    var final_deadline := Time.get_ticks_msec() + 60000
                    while dock2 != null and Time.get_ticks_msec() < final_deadline and not status_final:
                        var final_text: String = dock2.get("_status_label").text
                        var st2: Dictionary = service2.diag_channel_status()
                        status_final = final_text.begins_with("Connected | Diagnostics: ") \\
                                and not final_text.contains("Diagnostics: Never") and final_text.contains("ago | Build: ") \\
                                and int(st2.get("last_round_msec", 0)) > 0
                        await get_tree().process_frame
                    _step("status_area", dock2 != null and status_final)
                
                    for p in [base_path, target_path, other_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                    _step("survived", true)
                """;
    }

    /// Class metadata + class_name erasure mode. Separate text block for the
    /// 64KB literal limit, same as the completion/revalidate chunks.
    private static String driverPluginClassMetadata() {
        return """
                
                # ---------------- class metadata + class_name erasure ----------------
                
                func _run_class_name_erasure_mode() -> void:
                    var service := _service()
                    var lang := _find_gd3_language()
                    if service == null or lang == null:
                        _step("service_ready", false, "GdccEditorService or GD3 language missing")
                        return
                    var lsp_port := int(_config["lsp_port"])
                    var rpc_port := int(_config["rpc_port"])
                    _step("service_ready", service.install(EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK)
                    _step("lsp_ready", await _wait_lsp_ready(30.0))
                
                    var subject_path := "res://src/phase7_subject.gd3"
                    var subject_src := "class_name Gd3Phase7Subject\\nextends Node\\n\\nclass Inner extends RefCounted:\\n    pass\\n" \\
                            + "\\nfunc outline_erased() -> void:\\n    pass\\n"
                    var subject_abs := ProjectSettings.globalize_path(subject_path)
                
                    # --- Metadata readback through ClassDB (the runtime consumption
                    # contract): the compiled fixture class answers `_gdcc_get_metadata_<class>` with the
                    # exact source facts the compile was fed. ---
                    var meta_ok: bool = ClassDB.class_exists("Gd3Phase7Subject") \\
                            and ClassDB.class_get_api_type("Gd3Phase7Subject") == 2 \\
                            and ClassDB.class_has_method("Gd3Phase7Subject", "_gdcc_get_metadata_Gd3Phase7Subject")
                    var meta: Variant = null
                    if meta_ok:
                        meta = ClassDB.class_call_static("Gd3Phase7Subject", "_gdcc_get_metadata_Gd3Phase7Subject")
                    var gdcc: Dictionary = {}
                    if meta is Dictionary:
                        gdcc = meta.get("gdcc", {})
                    if meta is Dictionary and not gdcc.is_empty():
                        meta_ok = meta_ok and int(gdcc.get("format", -1)) == 1 \\
                                and str(gdcc.get("source_res_path", "")) == subject_path \\
                                and str(gdcc.get("source_path", "")) == subject_abs \\
                                and str(gdcc.get("source_name", "")) == "Gd3Phase7Subject" \\
                                and str(gdcc.get("module", "")) == "Gd3 Phase7 Fixture" \\
                                and str(gdcc.get("compiled_at", "")) != "" \\
                                and str(gdcc.get("version", "")) != ""
                    else:
                        meta_ok = false
                    _step("metadata_readback", meta_ok, str(gdcc))
                
                    # Nested class metadata (canonical registration name, dotted source name) and
                    # cache isolation: mutating one returned Dictionary must not leak into the
                    # next call's answer (the C side returns a deep copy of its parse cache).
                    var inner_meta: Variant = ClassDB.class_call_static("Gd3Phase7Subject__sub__Inner", "_gdcc_get_metadata_Gd3Phase7Subject__sub__Inner")
                    var inner_ok: bool = inner_meta is Dictionary \\
                            and str(inner_meta.get("gdcc", {}).get("source_name", "")) == "Gd3Phase7Subject.Inner" \\
                            and str(inner_meta.get("gdcc", {}).get("source_res_path", "")) == subject_path
                    if meta is Dictionary:
                        meta["gdcc"]["injected"] = true
                        var again: Variant = ClassDB.class_call_static("Gd3Phase7Subject", "_gdcc_get_metadata_Gd3Phase7Subject")
                        inner_ok = inner_ok and again is Dictionary and not again.get("gdcc", {}).has("injected")
                    _step("metadata_inner_and_cache", inner_ok)
                
                    # --- Erasure admission matrix (whitebox on lsp_safe_text): only the exact
                    # provenance match erases; every other shape stays identical text. ---
                    var matrix_ok := true
                    var v_positive: Dictionary = service.lsp_safe_text(subject_path, subject_src)
                    matrix_ok = matrix_ok and v_positive.get("erased", false) == true \\
                            and not str(v_positive["text"]).contains("class_name")
                    var v_wrong_path: Dictionary = service.lsp_safe_text("res://src/elsewhere.gd3", subject_src)
                    matrix_ok = matrix_ok and v_wrong_path.get("erased", true) == false \\
                            and str(v_wrong_path["text"]) == subject_src
                    var v_core: Dictionary = service.lsp_safe_text(subject_path, "class_name Node\\nextends RefCounted\\n")
                    matrix_ok = matrix_ok and v_core.get("erased", true) == false
                    var v_uncompiled: Dictionary = service.lsp_safe_text(subject_path, "class_name Gd3NoSuchClass9001\\nextends Node\\n")
                    matrix_ok = matrix_ok and v_uncompiled.get("erased", true) == false
                    var v_bad_base: Dictionary = service.lsp_safe_text(subject_path, "class_name Gd3Phase7Subject\\nextends RefCounted\\n")
                    matrix_ok = matrix_ok and v_bad_base.get("erased", true) == false
                    var v_no_provenance: Dictionary = service.lsp_safe_text(subject_path, "class_name GdccScriptLanguage\\nextends ScriptLanguageExtension\\n")
                    matrix_ok = matrix_ok and v_no_provenance.get("erased", true) == false
                    var v_no_header: Dictionary = service.lsp_safe_text(subject_path, "extends Node\\n")
                    matrix_ok = matrix_ok and v_no_header.get("erased", true) == false \\
                            and str(v_no_header["text"]) == "extends Node\\n"
                    for level in ["Mid", "Leaf"]:
                        var child: String = "Gd3Phase7" + level
                        var base: String = "Gd3Phase7Subject" if level == "Mid" else "Gd3Phase7Mid"
                        var child_path: String = "res://src/phase7_" + level.to_lower() + ".gd3"
                        var child_src: String = "class_name " + child + "\\nextends " + base + "\\n"
                        var child_meta: Dictionary = ClassDB.class_call_static(child, "_gdcc_get_metadata_" + child)
                        matrix_ok = matrix_ok and child_meta.gdcc.source_path == ProjectSettings.globalize_path(child_path) \\
                            and service.lsp_safe_text(child_path, child_src).erased \\
                            and not service.lsp_safe_text(subject_path, child_src).erased
                    # Coroutine states are real extension classes without source metadata.
                    var state := "_gdcc_coro_state_Gd3Phase7Leaf__coro__pause"
                    matrix_ok = matrix_ok and ClassDB.class_exists(state) and ClassDB.class_get_api_type(state) == 2 \\
                        and not ClassDB.class_has_method(state, "_gdcc_get_metadata_" + state) \\
                        and not service.lsp_safe_text(subject_path, "class_name " + state + "\\nextends RefCounted\\n").erased
                    _step("admission_matrix", matrix_ok)
                
                    # --- Rewrite forms, bidirectional mapping (code points), and scanner traps. ---
                    var forms_ok := true
                    var f_blank_lines: PackedStringArray = str(v_positive["text"]).split("\\n")
                    forms_ok = forms_ok and f_blank_lines.size() == subject_src.split("\\n").size() \\
                            and f_blank_lines[0] == " ".repeat("class_name Gd3Phase7Subject".length()) \\
                            and int(v_positive["erase_line"]) == 0 and int(v_positive["removed_prefix"]) == 0
                    var same_src := "class_name Gd3Phase7Subject extends Node\\npass\\n"
                    var f_same: Dictionary = service.lsp_safe_text(subject_path, same_src)
                    var f_same_lines: PackedStringArray = str(f_same["text"]).split("\\n")
                    forms_ok = forms_ok and f_same.get("erased", false) == true \\
                            and f_same_lines[0] == "extends Node" and f_same_lines[1] == "pass" \\
                            and int(f_same["erase_line"]) == 0 and int(f_same["removed_prefix"]) == 28
                    var fwd: Dictionary = service.lsp_safe_forward_position(f_same, 0, 30)
                    forms_ok = forms_ok and int(fwd["line"]) == 0 and int(fwd["character"]) == 2
                    forms_ok = forms_ok and service.lsp_safe_reverse_column(f_same, 0, 2) == 30
                    forms_ok = forms_ok and service.lsp_safe_reverse_column(f_same, 1, 3) == 3
                    var fwd_other: Dictionary = service.lsp_safe_forward_position(f_same, 1, 4)
                    forms_ok = forms_ok and int(fwd_other["line"]) == 1 and int(fwd_other["character"]) == 4
                    # CJK text before the header: the scan and the rewrite count code points, so the
                    # erased line index and content must be unaffected by multibyte characters.
                    var cjk_src := "var a = \\"中文\\"\\nclass_name Gd3Phase7Subject extends Node\\n"
                    var f_cjk: Dictionary = service.lsp_safe_text(subject_path, cjk_src)
                    forms_ok = forms_ok and f_cjk.get("erased", false) == true \\
                            and int(f_cjk["erase_line"]) == 1 \\
                            and str(f_cjk["text"]).split("\\n")[1] == "extends Node"
                    # Traps (R25): comment lines, multiline-string content, and indented headers
                    # must never match.
                    var t_comment: Dictionary = service.lsp_safe_text(subject_path, "# class_name Gd3Phase7Subject\\nextends Node\\n")
                    forms_ok = forms_ok and t_comment.get("erased", true) == false
                    var dq := String.chr(34)
                    var dq3 := dq + dq + dq
                    var t_string: Dictionary = service.lsp_safe_text(subject_path,
                            "var s = " + dq3 + "\\nclass_name Gd3Phase7Subject\\n" + dq3 + "\\nextends Node\\n")
                    forms_ok = forms_ok and t_string.get("erased", true) == false
                    var t_indent: Dictionary = service.lsp_safe_text(subject_path, "  class_name Gd3Phase7Subject\\nextends Node\\n")
                    forms_ok = forms_ok and t_indent.get("erased", true) == false
                    # Comment tail must not inject a same-line base: the real base
                    # comes from the next line, and the erase uses the zero-drift blank form.
                    var t_tail: Dictionary = service.lsp_safe_text(subject_path,
                            "class_name Gd3Phase7Subject # extends RefCounted\\nextends Node\\n")
                    var t_tail_lines: PackedStringArray = str(t_tail["text"]).split("\\n")
                    forms_ok = forms_ok and t_tail.get("erased", false) == true \\
                            and t_tail_lines[0] == " ".repeat("class_name Gd3Phase7Subject # extends RefCounted".length()) \\
                            and t_tail_lines[1] == "extends Node" \\
                            and int(t_tail["removed_prefix"]) == 0
                    # The icon string must not inject a base either (`extends` inside the quoted
                    # path is string content, never the header clause).
                    var t_icon: Dictionary = service.lsp_safe_text(subject_path,
                            "class_name Gd3Phase7Subject, \\"res://extends_x.png\\"\\nextends Node\\n")
                    forms_ok = forms_ok and t_icon.get("erased", false) == true \\
                            and int(t_icon["removed_prefix"]) == 0
                    # Adversarial multiline sequence: a triple-quote run held in a
                    # comment must not arm the string state; the class_name INSIDE the real string
                    # is not a declaration.
                    var t_adv: Dictionary = service.lsp_safe_text(subject_path,
                            "var a = \\"x\\" # " + dq3 + "\\nvar s = " + dq3 + "\\nclass_name Gd3Phase7Subject\\n" + dq3 + "\\nextends Node\\n")
                    forms_ok = forms_ok and t_adv.get("erased", true) == false
                    # Triple-SINGLE-quote multiline strings (the 4.5 tokenizer accepts both quote
                    # chars) must protect content the same way.
                    var sq3 := String.chr(39) + String.chr(39) + String.chr(39)
                    var t_single3: Dictionary = service.lsp_safe_text(subject_path,
                            "var s = " + sq3 + "\\nclass_name Gd3Phase7Subject\\n" + sq3 + "\\nextends Node\\n")
                    forms_ok = forms_ok and t_single3.get("erased", true) == false
                    # An escaped first quote must not close the multiline string early: the
                    # class_name below stays string content.
                    var t_esc: Dictionary = service.lsp_safe_text(subject_path,
                            "var s = " + dq3 + "\\n" + "\\\\" + dq3 + "\\nclass_name Gd3Phase7Subject\\n" + dq3 + "\\nextends Node\\n")
                    forms_ok = forms_ok and t_esc.get("erased", true) == false
                    # An explicit but base-less `extends` (mid-edit / comment-only tail) must fail
                    # admission rather than fall back to the implicit RefCounted default — anchored
                    # on the fixture's RefCounted inner class (where the default WOULD match).
                    var t_empty_base: Dictionary = service.lsp_safe_text(subject_path,
                            "class_name Gd3Phase7Subject__sub__Inner\\nextends # mid-edit\\n")
                    forms_ok = forms_ok and t_empty_base.get("erased", true) == false
                    var t_inner_ok: Dictionary = service.lsp_safe_text(subject_path,
                            "class_name Gd3Phase7Subject__sub__Inner\\nextends RefCounted\\n")
                    forms_ok = forms_ok and t_inner_ok.get("erased", false) == true
                    # `extends ,` (no resolvable token) must fail admission too — never fall back to
                    # the implicit RefCounted default on an explicit-but-empty clause.
                    var t_empty_token: Dictionary = service.lsp_safe_text(subject_path,
                            "class_name Gd3Phase7Subject__sub__Inner\\nextends ,\\n")
                    forms_ok = forms_ok and t_empty_token.get("erased", true) == false
                    # Regular (non-triple) strings may also span physical lines (4.5 tokenizer has
                    # no newline terminator; r_strings.gd) — raw and plain forms alike keep string
                    # content protected.
                    var t_raw_span: Dictionary = service.lsp_safe_text(subject_path,
                            "extends Node\\nvar s = r" + dq + "hello\\nclass_name Gd3Phase7Subject\\n" + dq + "\\n")
                    forms_ok = forms_ok and t_raw_span.get("erased", true) == false
                    var t_plain_span: Dictionary = service.lsp_safe_text(subject_path,
                            "extends Node\\nvar s = " + dq + "hello\\nclass_name Gd3Phase7Subject\\n" + dq + "\\n")
                    forms_ok = forms_ok and t_plain_span.get("erased", true) == false
                    _step("rewrite_forms", forms_ok)
                
                    # --- E2E: with the extension loaded, editing the source must no longer raise
                    # the `hides a native class` pseudo-error, while gdcc diagnostics still flow. ---
                    service.notify_filesystem_changed()
                    var diag_ok: bool = await _wait_diag_ready(service, 45.0)
                    diag_ok = diag_ok and await _wait_diag_current(service, subject_path, 1, 60.0)
                    _step("analysis_ready", diag_ok)
                
                    var clean_result: Dictionary = lang._validate(subject_src, subject_path, true, true, true, true)
                    var clean_ok: bool = clean_result.get("valid", false) == true
                    for e in clean_result.get("errors", []):
                        if str(e.get("message", "")).contains("hides a native class"):
                            clean_ok = false
                    _step("validate_no_hides_error", clean_ok, str(clean_result))
                    clean_result = await _validate_until_outline(lang, subject_src, subject_path, PackedStringArray(["outline_erased:7"]))
                    var erased_functions: PackedStringArray = clean_result.get("functions", PackedStringArray())
                    _step("outline_erased", erased_functions == PackedStringArray(["outline_erased:7"]), str(clean_result))
                
                    # Open the subject tab: the decision flip only re-syncs the CURRENT document.
                    EditorInterface.set_main_screen_editor("Script")
                    var subject_res: Resource = ResourceLoader.load(subject_path)
                    if subject_res != null:
                        EditorInterface.edit_resource(subject_res)
                    var code_edit: CodeEdit = null
                    var open_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < open_deadline and code_edit == null:
                        await get_tree().process_frame
                        var se := EditorInterface.get_script_editor()
                        var cur := se.get_current_editor()
                        var cur_script := se.get_current_script()
                        if cur != null and cur_script != null and cur_script.resource_path == subject_path:
                            var candidate: Control = cur.get_base_editor()
                            if candidate is CodeEdit:
                                code_edit = candidate as CodeEdit
                    _step("editor_opened", code_edit != null)
                
                    # The outline's erased root is a filename, but lookup/docs must still
                    # use the source class_name and keep navigation in the script editor.
                    var lookup = service.lookup()
                    var named_erased_ok: bool = lookup._script_doc_name(subject_path, subject_src) == "Gd3Phase7Subject"
                    if Engine.get_version_info().hex >= 0x040600 and code_edit != null:
                        var inner_code: String = subject_src.replace("class Inner", "class " + String.chr(0xFFFF) + "Inner")
                        var inner_lookup: Dictionary = await _lookup_until_ok(lang, inner_code, "Inner", subject_path)
                        named_erased_ok = named_erased_ok \\
                                and inner_lookup.get("class_name") == "Gd3Phase7Subject.Inner" \\
                                and subject_res._get_doc_class_name() == &"Gd3Phase7Subject"
                        # Simulate help regeneration replacing equal-content script docs.
                        var native_docs: Array[Dictionary] = []
                        for doc in subject_res._get_documentation():
                            var native_doc: Dictionary = doc.duplicate(true)
                            native_doc["is_script_doc"] = false
                            native_docs.append(native_doc)
                        var carrier: GdccScript = GdccScript.new()
                        carrier.set_lookup_documentation(native_docs, subject_src)
                        EditorInterface.get_script_editor().update_docs_from_script(carrier)
                        code_edit.emit_signal("symbol_lookup", "Inner", 3, 8)
                        await get_tree().process_frame
                        named_erased_ok = named_erased_ok \\
                                and EditorInterface.get_script_editor().get_current_script() == subject_res \\
                                and subject_res.resource_path == subject_path
                    _step("lookup_named_erased", named_erased_ok)
                
                    # Decision flip: the signal must clear the memoized admissions, RE-SYNC the
                    # current document (anchored by the LSP document version advancing), and fire a
                    # revalidation (validate counter advances with no driver-side edit).
                    var frames := 0
                    while frames < 5:
                        await get_tree().process_frame
                        frames += 1
                    var memo_before: int = service.erasure_memo_size()
                    var count_before := _lang_validate_count()
                    var lsp_client: GdccLspClient = service.get_lsp_client()
                    var subject_uri: String = lsp_client.path_to_uri(ProjectSettings.globalize_path(subject_path))
                    var doc_version_before: int = lsp_client.document_version_for(subject_uri)
                    GDExtensionManager.emit_signal("extensions_reloaded")
                    var memo_after: int = service.erasure_memo_size()
                    var doc_version_after: int = lsp_client.document_version_for(subject_uri)
                    var flip_fired: bool = await _wait_validate_advance(count_before, 45)
                    _step("decision_flip",
                            memo_after < memo_before and doc_version_after > doc_version_before and flip_fired,
                            "memo %d -> %d, doc v%d -> v%d, fired=%s" % [
                                    memo_before, memo_after, doc_version_before, doc_version_after,
                                    str(flip_fired)])
                
                    # Edit the source: the erased view keeps the LSP silent, and the gdcc-only
                    # diagnostic pair (same family as the gdcc_diag lowering fixture) surfaces.
                    # The edit MUST go through the real editor buffer: an open tab is re-validated
                    # by the editor itself with the BUFFER text, so a driver-side `_validate` with
                    # divergent text would be rolled back by the next editor-driven validation
                    # (version churn starves the merge — the revalidate mode drives set_text too).
                    var edited_src := "class_name Gd3Phase7Subject\\nextends Node\\n\\n@warning_ignore_start(\\"get_node_default_without_onready\\")\\nvar camera: Node = $Camera3D\\n@warning_ignore_restore(\\"get_node_default_without_onready\\")\\n"
                    if code_edit != null:
                        code_edit.set_text(edited_src)
                        _last_text_change_msec = Time.get_ticks_msec()
                    # The editor's own idle validation of the open tab pushes the registry version.
                    await _settle_past_idle()
                    var edit_version: int = service.registry().live_version(subject_path)
                    var edit_merged: bool = edit_version == 2 \\
                            and await _wait_diag_current(service, subject_path, edit_version, 60.0)
                    var edit_result: Dictionary = lang._validate(edited_src, subject_path, true, true, true, true)
                    var pair_ok: bool = edit_merged and edit_result.get("valid", true) == false
                    var saw_compile_error := false
                    for e in edit_result.get("errors", []):
                        var msg := str(e.get("message", ""))
                        if msg.begins_with("[gdcc sema.compile_check]") \\
                                and int(e.get("line", -1)) == 5 and int(e.get("column", -1)) == 20:
                            saw_compile_error = true
                        if msg.contains("hides a native class"):
                            pair_ok = false
                    _step("edit_shows_gdcc_not_hides", pair_ok and saw_compile_error,
                            str(edit_result) + " v=" + str(edit_version) + " merged=" + str(edit_merged))
                
                    # Real admission flip in BOTH directions (memo clearing alone
                    # proves nothing): unloading the fixture extension removes the compiled class,
                    # so erasure must switch OFF; loading it back switches erasure ON again. The
                    # fixture carries `reloadable = true` exactly to allow this (it registers no
                    # ScriptLanguage, so the anti-reload rule does not apply). Both directions also
                    # assert the CURRENT document's re-sync via its LSP document version.
                    var fixture_ext := "res://addons/gdcc_phase7_fixture/gdcc_phase7_fixture.gdextension"
                    var v_before_unload: int = lsp_client.document_version_for(subject_uri)
                    var unload_err: int = GDExtensionManager.unload_extension(fixture_ext)
                    # The post-unload re-sync is deferred to the next frame (the unloading signal
                    # fires before the class set changes).
                    var resynced_off := false
                    var off_frames := 0
                    while off_frames < 30 and not resynced_off:
                        await get_tree().process_frame
                        off_frames += 1
                        resynced_off = lsp_client.document_version_for(subject_uri) > v_before_unload
                    var flip_off: Dictionary = service.lsp_safe_text(subject_path, subject_src)
                    # Content anchor: the version advance alone could hide a wrong
                    # re-sent text — the post-unload resync must have delivered the RAW buffer text
                    # (erasure off), the post-load resync the erased view of it.
                    var raw_sent_ok: bool = lsp_client.debug_sent_text(subject_uri) == edited_src
                    _step("flip_to_no_erasure",
                            unload_err == OK and resynced_off and raw_sent_ok
                            and flip_off.get("erased", true) == false
                            and not ClassDB.class_exists("Gd3Phase7Subject"),
                            "unload err=" + str(unload_err) + " resynced=" + str(resynced_off)
                            + " raw_sent=" + str(raw_sent_ok))
                    var v_before_load: int = lsp_client.document_version_for(subject_uri)
                    var load_err: int = GDExtensionManager.load_extension(fixture_ext)
                    # The settled hook re-syncs synchronously inside the load call.
                    var v_after_load: int = lsp_client.document_version_for(subject_uri)
                    var expected_erased: String = " ".repeat("class_name Gd3Phase7Subject".length()) \\
                            + edited_src.substr("class_name Gd3Phase7Subject".length())
                    var erased_sent_ok: bool = lsp_client.debug_sent_text(subject_uri) == expected_erased
                    var flip_on: Dictionary = service.lsp_safe_text(subject_path, subject_src)
                    _step("flip_back_to_erasure",
                            load_err == OK and v_after_load > v_before_load and erased_sent_ok
                            and flip_on.get("erased", false) == true
                            and ClassDB.class_exists("Gd3Phase7Subject"),
                            "load err=" + str(load_err) + " resynced=" + str(v_after_load > v_before_load)
                            + " erased_sent=" + str(erased_sent_ok))
                    # Type aliases are filtered only after the same-file erasure admission.
                    var type_view: Dictionary = service.lsp_safe_text(subject_path, subject_src)
                    var alias_messages: Array = [
                        'Cannot assign a value of type %s to variable "a" with specified type Gd3Phase7Subject.' % subject_path,
                        'Cannot assign a value of type %s to parameter "other" with specified type Gd3Phase7Subject.' % subject_path,
                        'Value of type "%s" cannot be assigned to a variable of type "Gd3Phase7Subject".' % subject_path,
                        'Value of type "Gd3Phase7Subject" cannot be assigned to a variable of type "%s".' % subject_path,
                        'Cannot return value of type "%s" because the function return type is "Gd3Phase7Subject".' % subject_path,
                        'Invalid argument for "receive()" function: argument 1 should be "Gd3Phase7Subject" but is "%s".' % subject_path,
                    ]
                    var filter_ok: bool = type_view.get("class_name") == "Gd3Phase7Subject"
                    for message in alias_messages:
                        filter_ok = filter_ok and lang._is_lsp_erased_class_type_error(message, subject_path, type_view)
                        filter_ok = filter_ok and not lang._is_lsp_erased_class_type_error(message, subject_path, v_wrong_path)
                    var real_messages: Array = [
                        'Cannot assign a value of type int to variable "a" with specified type Gd3Phase7Subject.',
                        'Cannot assign a value of type %s to variable "a" with specified type RefCounted.' % subject_path,
                        'Cannot assign a value of type %s to variable "a" with specified type Gd3Phase7Subject__sub__Inner.' % subject_path,
                        'Cannot assign a value of type %s to variable "a" with specified type Array[Gd3Phase7Subject].' % subject_path,
                        'Cannot assign a value of type res://src/another.gd3 to variable "a" with specified type Gd3Phase7Subject.',
                        'Invalid argument for "receive()" function: argument 1 should be "RefCounted" but is "%s".' % subject_path,
                        'Cannot return value of type "%s" because the function return type is "int".' % subject_path,
                        'Class "Gd3Phase7Subject" hides a native class.',
                    ]
                    for message in real_messages:
                        filter_ok = filter_ok and not lang._is_lsp_erased_class_type_error(message, subject_path, type_view)
                    _step("self_type_filter_matrix", filter_ok)
                
                    var self_src: String = subject_src + "\\nfunc self_usage() -> void:\\n    var a: Gd3Phase7Subject = self\\n"
                    if code_edit != null:
                        code_edit.set_text(self_src)
                    var self_result: Dictionary = {}
                    var saw_proxy_error := false
                    for attempt in range(5):
                        self_result = lang._validate(self_src, subject_path, false, true, true, false)
                        for diagnostic in service.lsp_diagnostics_for(subject_path):
                            saw_proxy_error = saw_proxy_error or str(diagnostic.get("message", "")) == alias_messages[0]
                        if saw_proxy_error:
                            break
                    var self_filtered: bool = saw_proxy_error
                    var gdcc_kept := false
                    for error in self_result.get("errors", []):
                        var error_message: String = str(error.get("message", ""))
                        self_filtered = self_filtered and not error_message.begins_with("Cannot assign a value of type ")
                        gdcc_kept = gdcc_kept or error_message.begins_with("[gdcc ")
                    _step("self_type_error_filtered", self_filtered and gdcc_kept, str(self_result))
                
                    var wrong_src: String = self_src.replace("= self", "= 42")
                    if code_edit != null:
                        code_edit.set_text(wrong_src)
                    var wrong_result: Dictionary = {}
                    var kept_real_error := false
                    var leaked_gdcc := false
                    for attempt in range(5):
                        wrong_result = lang._validate(wrong_src, subject_path, false, true, true, false)
                        for error in wrong_result.get("errors", []):
                            var error_message: String = str(error.get("message", ""))
                            kept_real_error = kept_real_error or error_message == real_messages[0]
                            leaked_gdcc = leaked_gdcc or error_message.begins_with("[gdcc ")
                        if kept_real_error:
                            break
                        leaked_gdcc = false
                    _step("real_type_error_kept", kept_real_error and not leaked_gdcc
                            and wrong_result.get("valid", true) == false, str(wrong_result))
                    _step("survived", true)
                """;
    }

    /// LSP workspace mirror mode. Kept in a separate text block only because of
    /// the 64KB literal limit — the concatenation must reproduce one continuous GDScript
    /// source, so this block starts with the blank line that separated the sections.
    private static String driverPluginWorkspace() {
        return """
                
                # ---------------- LSP workspace mirror ----------------
                
                # Flattens the (possibly nested) DocumentSymbol tree into a name list — the
                # server-side proof that a `.gd3` entered its parse cache (the server's own
                # disk scan indexes only `.gd`, so a parseable `.gd3` must have come from a
                # client didOpen).
                func _collect_symbol_names(value: Variant, out: Array) -> void:
                    if not (value is Array):
                        return
                    for item in value:
                        if item is Dictionary:
                            out.append(str(item.get("name", "")))
                            _collect_symbol_names(item.get("children", []), out)
                
                # Bounded poll: the exact text last synced for `uri` contains `marker`.
                func _wait_mirror_sent(uri: String, marker: String, timeout_sec: float) -> bool:
                    var client = _service().get_lsp_client()
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        if client.document_version_for(uri) >= 0 \\
                                and client.debug_sent_text(uri).find(marker) >= 0:
                            return true
                        await get_tree().process_frame
                    return false
                
                # Bounded poll for the server-side parse proof via documentSymbol.
                func _wait_doc_symbol(uri: String, symbol_name: String, timeout_sec: float) -> bool:
                    var client = _service().get_lsp_client()
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        var response: Dictionary = client.request_blocking(
                                "textDocument/documentSymbol", {"textDocument": {"uri": uri}}, 2000)
                        if response.get("ok") == true:
                            var names: Array = []
                            _collect_symbol_names(response.get("result"), names)
                            if names.has(symbol_name):
                                return true
                        await get_tree().process_frame
                    return false
                
                # Bounded poll: the server's own publishDiagnostics for `uri` contains a
                # message naming `needle` — the strongest "parsed AND unresolved" proof for a
                # document with intentional resolution errors (its analyzer's own error
                # text). documentSymbol cannot serve here: the 4.5 server answers symbols
                # only for documents whose analysis SUCCEEDED.
                func _wait_diag_naming(uri: String, needle: String, timeout_sec: float) -> bool:
                    var client = _service().get_lsp_client()
                    var deadline := Time.get_ticks_msec() + int(timeout_sec * 1000.0)
                    while Time.get_ticks_msec() < deadline:
                        for d in client.get_diagnostics(uri):
                            if d is Dictionary and str(d.get("message", "")).find(needle) >= 0:
                                return true
                        await get_tree().process_frame
                    return false
                
                func _run_lsp_workspace_mode() -> void:
                    var lang := _find_gd3_language()
                    var port := int(_config["lsp_port"])
                    var closed_port := int(_config["closed_port"])
                    var service := _service()
                    if lang == null or service == null:
                        _step("fixtures_written", false, "language or service missing")
                        return
                    var provider_path := "res://gd3_ws_provider.gd3"
                    var refresh_path := "res://gd3_ws_refresh.gd3"
                    var provider_src := "extends RefCounted\\n\\nfunc mirror_probe_method() -> int:\\n    return 1\\n"
                    var refresh_v1 := "extends RefCounted\\n\\nfunc disk_method_v1() -> int:\\n    return 1\\n"
                    _write_text_file(provider_path, provider_src)
                    _write_text_file(refresh_path, refresh_v1)
                    _step("fixtures_written",
                            FileAccess.get_file_as_string(provider_path) == provider_src \\
                                    and FileAccess.get_file_as_string(refresh_path) == refresh_v1)
                
                    var client = service.get_lsp_client()
                    var provider_uri: String = client.path_to_uri(ProjectSettings.globalize_path(provider_path))
                    var refresh_uri: String = client.path_to_uri(ProjectSettings.globalize_path(refresh_path))
                    _step("lsp_endpoint_closed", _configure_lsp_port(port) and _steer_lsp_client(closed_port))
                    await get_tree().create_timer(0.5).timeout
                    # Negative: with the client steered at a dead port the mirror must hold
                    # back — nothing is didOpen'd while the channel is not READY.
                    _step("mirror_waits_for_ready",
                            client.document_version_for(provider_uri) == -1 \\
                                    and client.document_version_for(refresh_uri) == -1)
                
                    _step("lsp_endpoint", _steer_lsp_client(port))
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                
                    # The server cannot read `.gd3` from disk: a documentSymbol answer naming
                    # the provider's method proves the didOpen mirror landed server-side; the
                    # client-side sent-text probe pins WHICH text was mirrored.
                    _step("mirror_initial_sync",
                            await _wait_mirror_sent(provider_uri, "mirror_probe_method", 15.0) \\
                                    and await _wait_doc_symbol(provider_uri, "mirror_probe_method", 15.0))
                
                    # The editor-buffer rule: an unsaved buffer
                    # registered through the same `notify_source_changed` `_validate` uses must
                    # replace the mirrored text even though the disk file never changed.
                    var buffer_src := "extends RefCounted\\n\\nfunc mirror_probe_method_v2_buffer() -> int:\\n    return 2\\n"
                    service.notify_source_changed(provider_path, buffer_src)
                    _step("mirror_buffer_wins",
                            await _wait_mirror_sent(provider_uri, "mirror_probe_method_v2_buffer", 15.0))
                
                    # Disk-side change on a path no buffer ever touched: the event-driven scan
                    # refreshes the mirror (the new method becomes visible server-side).
                    var refresh_v2 := "extends RefCounted\\n\\nfunc disk_method_v2() -> int:\\n    return 2\\n"
                    _write_text_file(refresh_path, refresh_v2)
                    service.notify_filesystem_changed()
                    _step("mirror_disk_refresh", await _wait_doc_symbol(refresh_uri, "disk_method_v2", 15.0))
                
                    # Deletion: the mirror didCloses the document (client open-state drops).
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(refresh_path))
                    service.notify_filesystem_changed()
                    var closed_ok := false
                    var close_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < close_deadline:
                        if client.document_version_for(refresh_uri) == -1:
                            closed_ok = true
                            break
                        await get_tree().process_frame
                    _step("mirror_delete_close", closed_ok)
                
                    # Tombstone + recreate interlock: simulate the
                    # reconciler's tombstone mark on a path that EXISTS on disk again (the
                    # module-gated tombstone lift cannot run while the diagnostics module is
                    # absent — exactly the state of this case). The mirror must treat the
                    # file as a normal mirrored path: a close→sync conversion every frame
                    # would advance the LSP document version on every frame.
                    var churn_path := "res://gd3_ws_churn.gd3"
                    _write_text_file(churn_path, "extends RefCounted\\n\\nfunc churn_probe() -> int:\\n    return 1\\n")
                    service.notify_filesystem_changed()
                    var churn_uri: String = client.path_to_uri(ProjectSettings.globalize_path(churn_path))
                    var churn_synced: bool = await _wait_mirror_sent(churn_uri, "churn_probe", 15.0)
                    service.registry().tombstone(churn_path)
                    # Let any immediate conversion settle, then sample the document version
                    # over a 30-frame quiet window: it must not advance at all.
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var churn_v0: int = client.document_version_for(churn_uri)
                    var churn_frames := 0
                    while churn_frames < 30:
                        await get_tree().process_frame
                        churn_frames += 1
                    _step("mirror_tombstone_recreated",
                            churn_synced and churn_v0 > 0 \\
                                    and client.document_version_for(churn_uri) == churn_v0,
                            "v0=%d v1=%d" % [churn_v0, client.document_version_for(churn_uri)])
                
                    # Bulk sync must not starve `_validate`: queue 40
                    # fresh files (5 drain frames at 8 ops/frame), then keep validating an
                    # error sample until the mirror's queue is EMPTY. The loop measures calls
                    # across the whole drain (a blocking validate call pauses the frame pump,
                    # so the drain advances exactly one frame between two calls — later calls
                    # are provably mid-bulk, pinned by `budget_overlap`). The per-call bound
                    # is 400ms: the client's hard 150ms inline-wait watermark plus
                    # scheduling/parse slack. Afterwards every one of the 40 URIs must be
                    # mirrored (no sampling — DirAccess order is not a completion witness),
                    # and the error must still bind to line 3: the flood of unrelated
                    # publishDiagnostics must not desync the per-generation FIFO.
                    var bulk_paths: Array = []
                    for i in 40:
                        var bulk_path := "res://gd3_ws_bulk_%02d.gd3" % i
                        _write_text_file(bulk_path,
                                "extends RefCounted\\n\\nfunc bulk_method_%d() -> int:\\n    return %d\\n" % [i, i])
                        bulk_paths.append(bulk_path)
                    service.notify_filesystem_changed()
                    await get_tree().process_frame
                    var err_path := "res://gd3_ws_validate.gd3"
                    var err_src := "extends Node\\n\\nfunc broken( -> void:\\n    pass\\n"
                    var mirror = service.workspace_mirror()
                    var budget_found := false
                    var budget_max_elapsed := 0
                    var budget_overlap := false
                    var budget_errors: Array = []
                    var budget_deadline := Time.get_ticks_msec() + 20000
                    while Time.get_ticks_msec() < budget_deadline \\
                            and (not budget_found or mirror.busy_wanted() or not budget_overlap):
                        var validate_start := Time.get_ticks_msec()
                        var validate_result: Dictionary = lang._validate(
                                err_src, err_path, false, true, true, false)
                        var validate_elapsed := Time.get_ticks_msec() - validate_start
                        if validate_elapsed > budget_max_elapsed:
                            budget_max_elapsed = validate_elapsed
                        if mirror.busy_wanted():
                            budget_overlap = true
                        budget_errors = validate_result.get("errors", [])
                        if not budget_errors.is_empty():
                            budget_found = true
                        await get_tree().process_frame
                    var bulk_all_mirrored := true
                    for p in bulk_paths:
                        var bulk_uri: String = client.path_to_uri(
                                ProjectSettings.globalize_path(str(p)))
                        if client.document_version_for(bulk_uri) < 0:
                            bulk_all_mirrored = false
                            break
                    _step("validate_budget_during_bulk",
                            budget_found and budget_max_elapsed < 400 and budget_overlap \\
                                    and bulk_all_mirrored \\
                                    and int((budget_errors[0] as Dictionary).get("line", 0)) == 3,
                            "max_elapsed=%d overlap=" % budget_max_elapsed + str(budget_overlap))
                
                    # Reconnect replay: server-side documents die with the connection, so after
                    # a forced drop + re-handshake the whole set re-opens — including the
                    # provider with its BUFFER text (the registry truth survives the drop).
                    var epoch_before: int = client.get_ready_epoch()
                    _steer_lsp_client(closed_port)
                    await get_tree().create_timer(0.5).timeout
                    _steer_lsp_client(port)
                    var replay_ready: bool = await _wait_lsp_ready(45.0, epoch_before + 1)
                    var replay_ok: bool = replay_ready \\
                            and await _wait_mirror_sent(provider_uri, "mirror_probe_method_v2_buffer", 20.0) \\
                            and await _wait_doc_symbol(provider_uri, "mirror_probe_method_v2_buffer", 20.0)
                    _step("mirror_reconnect_replay", replay_ok, "ready=" + str(replay_ready))
                
                    for p in bulk_paths + [provider_path, err_path, churn_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                    _step("survived", true)
                """;
    }

    /// `_lookup_code` mode. Kept in a separate text block only because of the
    /// 64KB literal limit — the concatenation must reproduce one continuous GDScript
    /// source, so this block starts with the blank line that separated the sections.
    private static String driverPluginLookup() {
        return """
                
                # ---------------- symbol lookup ----------------
                
                # The exact safe shape of every `_lookup_code` failure path: result
                # ERR_UNAVAILABLE with the `type` key present (the engine answers
                # ERR_UNAVAILABLE itself when either key is missing).
                func _is_degraded_lookup(result: Dictionary) -> bool:
                    return int(result.get("result", -1)) == ERR_UNAVAILABLE and result.has("type")
                
                # Retries absorb the server's first parse of a freshly synced document and an
                # occasional budget timeout (which disconnects + re-handshakes per the
                # blocking contract); assertions always run on the final answer. Only positive
                # cases use this — a genuinely unknown symbol would spin the full window.
                func _lookup_until_ok(lang: ScriptLanguage, code: String, symbol: String, path: String) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 30000
                    var result: Dictionary = lang._lookup_code(code, symbol, path, null)
                    while int(result.get("result", -1)) != OK and Time.get_ticks_msec() < deadline:
                        await get_tree().process_frame
                        result = lang._lookup_code(code, symbol, path, null)
                    return result
                
                func _run_lsp_lookup_mode() -> void:
                    var lang := _find_gd3_language()
                    var port := int(_config["lsp_port"])
                    var closed_port := int(_config["closed_port"])
                    var service := _service()
                    if lang == null or service == null:
                        _step("fixtures_written", false, "language or service missing")
                        return
                    var lookup = service.lookup()
                    var sentinel := String.chr(0xFFFF)
                    var provider_path := "res://gd3_lookup_provider.gd3"
                    var consumer_path := "res://gd3_lookup_consumer.gd3"
                    var classy_path := "res://gd3_lookup_classy.gd3"
                    # Path-based extends (NOT class_name): the 4.5 server resolves global
                    # class names through the engine's ScriptServer table — which never lists
                    # `.gd3` classes (that registration is the deferred Stage C
                    # `_get_global_class_name` feature) — while an extends PATH resolves
                    # through the parser's own dependency loading, which the workspace mirror's
                    # didOpen feeds.
                    var provider_src := "extends RefCounted\\n\\nfunc provider_probe() -> int:\\n    return 7\\n"
                    var consumer_src := "extends \\"res://gd3_lookup_provider.gd3\\"\\n\\n" \\
                            + "func probe_local_method() -> int:\\n    return 42\\n\\n" \\
                            + "func use_site() -> void:\\n    var v: int = probe_local_method()\\n" \\
                            + "    var w: int = provider_probe()\\n"
                    var classy_src := "class_name Gd3LookupClassy\\nextends RefCounted\\n\\n" \\
                            + "func classy_probe() -> void:\\n    pass\\n"
                    _write_text_file(provider_path, provider_src)
                    _write_text_file(consumer_path, consumer_src)
                    _write_text_file(classy_path, classy_src)
                    _step("fixtures_written",
                            FileAccess.get_file_as_string(provider_path) == provider_src \\
                                    and FileAccess.get_file_as_string(consumer_path) == consumer_src \\
                                    and FileAccess.get_file_as_string(classy_path) == classy_src)
                
                    var client = service.get_lsp_client()
                    var provider_uri: String = client.path_to_uri(ProjectSettings.globalize_path(provider_path))
                    _step("lsp_endpoint_closed", _configure_lsp_port(port) and _steer_lsp_client(closed_port))
                    await get_tree().create_timer(0.5).timeout
                    # Client not READY: the facade must refuse synchronously with the degraded
                    # shape (no blocking spin against a dead endpoint).
                    var deg: Dictionary = lang._lookup_code(
                            "extends Node\\n\\n" + sentinel + "probe", "probe", consumer_path, null)
                    _step("lookup_degraded", _is_degraded_lookup(deg), str(deg))
                
                    _step("lsp_endpoint", _steer_lsp_client(port))
                    _step("lsp_ready", await _wait_lsp_ready(45.0))
                
                    # White-box pins: the server decides WHICH payloads it emits, so the
                    # mapping contracts are anchored directly (hover text extraction across
                    # MarkupContent / legacy MarkedString forms; first-usable-Location across
                    # bare / array / LocationLink forms; the URI dialect round-trip).
                    var wb_ok: bool = lookup._lookup_hover_text(
                            {"contents": {"kind": "markdown", "value": "doc text"}}) == "doc text"
                    wb_ok = wb_ok and lookup._lookup_hover_text({"contents": "legacy"}) == "legacy"
                    wb_ok = wb_ok and lookup._lookup_hover_text({"contents": [{"value": "a"}, "b"]}) == "a\\nb"
                    wb_ok = wb_ok and lookup._lookup_hover_text(null) == "" and lookup._lookup_hover_text({}) == ""
                    wb_ok = wb_ok and str(lookup._lookup_definition_location(
                            [{"uri": "file:///x.gd3", "range": {"start": {"line": 1}}}]).get("uri", "")) == "file:///x.gd3"
                    wb_ok = wb_ok and str(lookup._lookup_definition_location(
                            {"uri": "file:///y.gd3", "range": {}}).get("uri", "")) == "file:///y.gd3"
                    wb_ok = wb_ok and str(lookup._lookup_definition_location(
                            [{"targetUri": "file:///z.gd3", "targetSelectionRange": {}}]).get("uri", "")) == "file:///z.gd3"
                    wb_ok = wb_ok and lookup._lookup_definition_location(null).is_empty() \\
                            and lookup._lookup_definition_location([]).is_empty() \\
                            and lookup._lookup_definition_location([{"uri": "", "range": {}}]).is_empty()
                    wb_ok = wb_ok and service.lsp_path_from_uri(
                            client.path_to_uri(ProjectSettings.globalize_path(provider_path))) == provider_path
                    wb_ok = wb_ok and service.lsp_path_from_uri("https://example.com/x") == ""
                    # Sentinel-less fallback finder: whole-word boundary, comment-tail skip,
                    # and the suffix-collision negative.
                    wb_ok = wb_ok and lookup._find_word_position(
                            "func probe_local_method() -> int:\\n", "probe_local_method") == 5
                    wb_ok = wb_ok and lookup._find_word_position(
                            "# probe_local_method\\nprobe_local_method", "probe_local_method") == 21
                    wb_ok = wb_ok and lookup._find_word_position("probe_local_methodx", "probe_local_method") == -1
                    _step("lookup_whitebox", wb_ok)
                
                    # Markdown is converted to Godot documentation BBCode; plaintext
                    # brackets and code content cannot become accidental markup.
                    var md_ok: bool = lookup._lookup_hover_text({"contents": {"kind": "markdown",
                            "value": "**bold** *italic* __under__ ~~gone~~ `Array[int]`"}}) \\
                            == "[b]bold[/b] [i]italic[/i] [u]under[/u] [s]gone[/s] [code]Array[int][/code]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"kind": "plaintext",
                            "value": "[b]not bold[/b]"}}) == "[lb]b[rb]not bold[lb]/b[rb]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"kind": "markdown",
                            "value": "Defined in [x.gd3](file:///x.gd3) [web](https://example.com/a(b))"}}) \\
                            == "Defined in x.gd3 [url=https://example.com/a(b)]web[/url]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"kind": "markdown",
                            "value": "\\tvar snake_case: int\\n\\n```gdscript\\nvar x = [1, 2]\\n```"}}) \\
                            == "[code]var snake_case: int[/code]\\n\\n[codeblock]var x = [1, 2][/codeblock]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"kind": "markdown",
                            "value": "snake_case **unclosed [Node]"}}) == "snake_case **unclosed [lb]Node[rb]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"language": "gdscript",
                            "value": "[/codeblock][b]literal[/b]"}}) \\
                            == "[codeblock][/codeblock][lb]/codeblock[rb][codeblock][b]literal[/b][/codeblock]"
                    md_ok = md_ok and lookup._lookup_hover_text({"contents": {"kind": "markdown",
                            "value": "Example:\\n\\n\\tif true:\\n\\t    print(1)\\n\\t\\n\\tprint(2)"}}) \\
                            == "Example:\\n\\n[codeblock]if true:\\n    print(1)\\n\\nprint(2)[/codeblock]"
                    _step("lookup_markup", md_ok)
                
                    # Native symbols use original engine docs. The script outline excludes
                    # locals, so a same-named local cannot be mistaken for a class member.
                    var typed_path := "res://gd3_lookup_typed.gd3"
                    var typed_src := "extends Node2D\\n\\n## Member [b]documentation[/b].\\nvar member_value: int = 1\\n" \\
                            + "const MEMBER_CONST = 2\\nsignal changed(value: int)\\nenum Choice { FIRST, SECOND }\\n" \\
                            + "class Inner:\\n    var inner_value: int\\n\\n## Method [i]documentation[/i].\\n" \\
                            + "func typed_probe(argument: int) -> void:\\n    var local_value: int = argument\\n" \\
                            + "    const LOCAL_CONST = 3\\n    print(local_value, LOCAL_CONST, member_value, MEMBER_CONST, Choice.FIRST)\\n" \\
                            + "    changed.emit(1)\\n    var item: Inner = Inner.new()\\n    print(item.inner_value)\\n" \\
                            + "    typed_probe(1)\\n    print(Vector2.ZERO, Node, abs(-1), PI, position, get_name(), tree_entered)\\n" \\
                            + "\\nfunc shadow() -> void:\\n    var member_value: int = 5\\n    print(member_value)\\n"
                    _write_text_file(typed_path, typed_src)
                    client.sync_document(service.lsp_uri_for(typed_path), typed_src)
                    var typed_parsed: bool = await _wait_doc_symbol(service.lsp_uri_for(typed_path), "typed_probe", 20.0)
                    var typed_ok: bool = typed_parsed
                    var checks := [
                        ["Vector2", 1, "Vector2"], ["Node", 1, "Node"],
                        ["abs", 4, "@GlobalScope"], ["PI", 2, "@GDScript"],
                        ["position", 3, "Node2D"], ["get_name", 4, "Node"],
                        ["member_value", 10, ""], ["MEMBER_CONST", 2, ""], ["tree_entered", 5, "Node"],
                        ["changed", 5, ""], ["Choice", 6, ""], ["FIRST", 2, ""],
                        ["Inner", 1, ""], ["inner_value", 3, ""], ["typed_probe", 4, ""],
                        ["local_value", 10, ""], ["LOCAL_CONST", 9, ""], ["argument", 10, ""],
                    ]
                    var typed_details := ""
                    for check in checks:
                        var word: String = check[0]
                        var at: int = typed_src.rfind(word)
                        var query := typed_src.substr(0, at) + sentinel + typed_src.substr(at)
                        var answer: Dictionary = await _lookup_until_ok(lang, query, word, typed_path)
                        var correct: bool = int(answer.get("type", -1)) == check[1]
                        if check[2] != "":
                            correct = correct and str(answer.get("class_name", "")) == check[2]
                        typed_ok = typed_ok and correct
                        if not correct:
                            typed_details += word + "=" + str(answer) + " "
                    var typed_resource: Script = ResourceLoader.load(typed_path)
                    var member_query: String = typed_src.replace("var member_value: int = 1", "var " + sentinel + "member_value: int = 1")
                    var member_answer: Dictionary = await _lookup_until_ok(lang, member_query, "member_value", typed_path)
                    typed_ok = typed_ok and int(member_answer.get("type", -1)) == 3
                    var typed_docs: Array = typed_resource._get_documentation()
                    typed_ok = typed_ok and typed_docs.size() == 2 \\
                            and typed_resource._get_doc_class_name() == StringName("\\"gd3_lookup_typed.gd3\\"")
                    var member_doc_ok := false
                    var method_doc_ok := false
                    var signal_doc_ok := false
                    for doc in typed_docs:
                        for member in doc.get("properties", []):
                            if member.get("name") == "member_value":
                                member_doc_ok = str(member.get("description", "")).contains("[b]documentation[/b]")
                        for method in doc.get("methods", []):
                            if method.get("name") == "typed_probe":
                                method_doc_ok = method.get("return_type") == "void" \\
                                        and method.get("arguments", []) == [{"name": "argument", "type": "int"}] \\
                                        and str(method.get("description", "")).contains("[i]documentation[/i]")
                        for signal_doc in doc.get("signals", []):
                            if signal_doc.get("name") == "changed":
                                signal_doc_ok = signal_doc.get("arguments", []) == [{"name": "value"}]
                    typed_ok = typed_ok and _is_degraded_lookup(lookup._native_method_fallback(
                            "func f():\\n    other.get_name()", "get_name", 24, typed_path))
                    var collision_code := "extends Node\\nfunc get_name() -> String:\\n    return \\"script\\"\\nfunc f():\\n    get_name()"
                    typed_ok = typed_ok and _is_degraded_lookup(lookup._native_method_fallback(
                            collision_code, "get_name", collision_code.rfind("get_name"), typed_path))
                    var native_hover_only: Dictionary = lookup._lookup_result(typed_path, {
                        "hover": {"contents": {"kind": "markdown", "value": "\\t<Native> class Node extends Object\\n\\nDocumentation"}},
                        "definition_ok": false,
                    })
                    typed_ok = typed_ok and int(native_hover_only.get("result", -1)) == OK \\
                            and int(native_hover_only.get("type", -1)) == 1 \\
                            and native_hover_only.get("class_name") == "Node"
                    for special in [9, 25, 7]:
                        var special_result: Dictionary = lookup._lookup_result(typed_path, {
                            "hover": {"contents": "documentation"},
                            "native": {"native_class": "Control", "kind": special, "name": "entry",
                                    "detail": "<Theme> var Control.entry" if special == 7 else "signature"},
                        })
                        typed_ok = typed_ok and int(special_result.get("type", -1)) == 1
                    var navigation_only: Dictionary = lookup._lookup_result(typed_path, {
                        "hover": {"contents": {"kind": "markdown", "value": "\\tfunc typed_probe(argument: int) -> void"}},
                        "definition": {"uri": service.lsp_uri_for(typed_path), "range": {"start": {"line": 11}}},
                    })
                    typed_ok = typed_ok and int(navigation_only.get("result", -1)) == OK \\
                            and int(navigation_only.get("type", -1)) == 0 \\
                            and int(navigation_only.get("location", -1)) == 12
                    var pending_source: String = typed_src + "# new editor buffer\\n"
                    service.publish_lookup_documentation(typed_resource, typed_docs, pending_source)
                    service.notify_source_changed(typed_path, pending_source)
                    typed_ok = typed_ok and typed_resource.published_lookup_documentation().size() == 2
                    typed_resource.set_source_code(pending_source)
                    typed_ok = typed_ok and typed_resource._get_documentation().size() == 2
                    typed_resource.set_source_code(pending_source + "# documentation invalidated\\n")
                    typed_ok = typed_ok and typed_resource._get_documentation().is_empty() \\
                            and typed_resource.published_lookup_documentation().size() == 2
                    service.notify_source_changed(typed_path, typed_resource.get_source_code())
                    typed_ok = typed_ok and typed_resource.published_lookup_documentation().is_empty()
                    _step("lookup_classification", typed_ok and member_doc_ok and method_doc_ok and signal_doc_ok, typed_details)
                
                    # Named scripts use their source class_name, including nested owners
                    # and inherited members reached through a different script path.
                    var named_path := "res://gd3_lookup_named.gd3"
                    var named_src := "class_name Gd3LookupNamed\\nextends RefCounted\\nvar time: float = 0.0\\n" \\
                            + "class Inner:\\n    var nested_value: int = 0\\n" \\
                            + "func use_it() -> void:\\n    var inner := Inner.new()\\n    print(time, inner.nested_value)\\n"
                    var named_caller_path := "res://gd3_lookup_named_caller.gd3"
                    var named_caller_src := "class_name Gd3LookupNamedCaller\\nextends \\"res://gd3_lookup_named.gd3\\"\\n" \\
                            + "func use_it() -> void:\\n    print(time)\\n"
                    _write_text_file(named_path, named_src)
                    _write_text_file(named_caller_path, named_caller_src)
                    client.sync_document(service.lsp_uri_for(named_path), named_src)
                    var names_ok: bool = await _wait_doc_symbol(service.lsp_uri_for(named_path), "time", 20.0)
                    var named_answer: Dictionary = await _lookup_until_ok(lang,
                            named_src.replace("print(time", "print(" + sentinel + "time"), "time", named_path)
                    var inner_answer: Dictionary = await _lookup_until_ok(lang,
                            named_src.replace("inner.nested_value", "inner." + sentinel + "nested_value"), "nested_value", named_path)
                    var inherited_answer: Dictionary = await _lookup_until_ok(lang,
                            named_caller_src.replace("print(time", "print(" + sentinel + "time"), "time", named_caller_path)
                    var named_resource: Script = ResourceLoader.load(named_path)
                    names_ok = names_ok and named_answer.get("class_name") == "Gd3LookupNamed" \\
                            and inner_answer.get("class_name") == "Gd3LookupNamed.Inner" \\
                            and inherited_answer.get("class_name") == "Gd3LookupNamed" \\
                            and inherited_answer.get("script_path") == named_path \\
                            and inherited_answer.get("script") == named_resource \\
                            and named_resource._get_doc_class_name() == &"Gd3LookupNamed"
                    var renamed_src: String = named_src.replace("class_name Gd3LookupNamed", "class_name Gd3LookupRenamed")
                    var renamed_answer: Dictionary = await _lookup_until_ok(lang,
                            renamed_src.replace("print(time", "print(" + sentinel + "time"), "time", named_path)
                    names_ok = names_ok and renamed_answer.get("class_name") == "Gd3LookupRenamed" \\
                            and named_resource._get_doc_class_name() == &"Gd3LookupRenamed"
                    # Rename only the provider buffer: neither the disk nor its cached
                    # Script source is updated, so a cross-file query must use the registry.
                    var registry_version: int = service.notify_source_changed(named_path, renamed_src)
                    var renamed_uri: String = service.lsp_uri_for(named_path)
                    client.sync_document(renamed_uri, renamed_src)
                    names_ok = names_ok and registry_version > 0 \\
                            and await _wait_doc_symbol(renamed_uri, "Gd3LookupRenamed", 20.0)
                    var inherited_renamed: Dictionary = await _lookup_until_ok(lang,
                            named_caller_src.replace("print(time", "print(" + sentinel + "time"), "time", named_caller_path)
                    names_ok = names_ok and inherited_renamed.get("class_name") == "Gd3LookupRenamed" \\
                            and inherited_renamed.get("script") == named_resource \\
                            and named_resource._get_doc_class_name() == &"Gd3LookupRenamed" \\
                            and named_resource.get_source_code() == named_src \\
                            and FileAccess.get_file_as_string(named_path) == named_src
                    _step("lookup_class_names", names_ok,
                            str(named_answer) + " inner=" + str(inner_answer) + " inherited=" + str(inherited_answer) \\
                                    + " renamed=" + str(renamed_answer) + " inherited_renamed=" + str(inherited_renamed))
                
                    # Same-file lookup: the sentinel sits at the CALL site of a local method;
                    # the definition points at its declaration line (0-based line 2 → engine
                    # location 3) and stays inside the current tab (no `script` key).
                    var call_code: String = consumer_src.replace("var v: int = probe_local_method()",
                            "var v: int = " + sentinel + "probe_local_method()")
                    var local_result: Dictionary = await _lookup_until_ok(
                            lang, call_code, "probe_local_method", consumer_path)
                    _step("lookup_local_method",
                            int(local_result.get("result", -1)) == OK \\
                                    and int(local_result.get("type", -1)) == 4 \\
                                    and str(local_result.get("description", "")) != "" \\
                                    and str(local_result.get("script_path", "")) == consumer_path \\
                                    and int(local_result.get("location", -1)) == 3 \\
                                    and not local_result.has("script"),
                            str(local_result))
                
                    # Cross-file lookup: the inherited method resolves through the path-based
                    # extends, whose dependency parse the workspace mirror's didOpen feeds (wait
                    # for the provider's server-side parse first). The definition must carry
                    # the provider's Script resource + path + the 1-based def line (0-based
                    # line 2 → 3), or Ctrl+click could never leave the current tab.
                    var mirror_ok: bool = await _wait_doc_symbol(provider_uri, "provider_probe", 20.0)
                    var cross_code: String = consumer_src.replace("var w: int = provider_probe()",
                            "var w: int = " + sentinel + "provider_probe()")
                    var cross_result: Dictionary = await _lookup_until_ok(
                            lang, cross_code, "provider_probe", consumer_path)
                    _step("lookup_cross_file",
                            mirror_ok and int(cross_result.get("result", -1)) == OK \\
                                    and str(cross_result.get("script_path", "")) == provider_path \\
                                    and int(cross_result.get("location", -1)) == 3 \\
                                    and cross_result.get("script") is Script,
                            "mirror=" + str(mirror_ok) + " " + str(cross_result))
                
                    # Documented Stage C gap (negative): a cross-file `class_name` reference
                    # canNOT resolve in 4.5 — the server's global-class resolution reads the
                    # engine ScriptServer table, which never lists `.gd3` classes until the
                    # deferred `_get_global_class_name` stage. Three-part anchor (review
                    # findings): (1) BOTH documents must be server-side parsed first —
                    # otherwise "not in the workspace yet" would masquerade as the Stage C
                    # boundary; (2) the raw channel must answer with BOTH legs succeeded
                    # (`definition_ok`) and EMPTY results — pinning "the server resolved
                    # nothing" instead of any infra failure; (3) the language maps exactly
                    # that answer to the degraded shape.
                    var classy_use_path := "res://gd3_lookup_classy_use.gd3"
                    var classy_uri: String = client.path_to_uri(ProjectSettings.globalize_path(classy_path))
                    var classy_parsed: bool = await _wait_doc_symbol(classy_uri, "classy_probe", 20.0)
                    var gap_clean := "extends Node\\n\\nfunc f() -> void:\\n    var c := Gd3LookupClassy.new()\\n"
                    var gap_response: Dictionary = service.request_lookup(classy_use_path, gap_clean, 3, 14)
                    var gap_use_uri: String = client.path_to_uri(ProjectSettings.globalize_path(classy_use_path))
                    # The consumer's parse + non-resolution proof is the server's OWN analyzer
                    # error naming the class (documentSymbol refuses error-carrying docs).
                    var gap_use_flagged: bool = await _wait_diag_naming(gap_use_uri, "Gd3LookupClassy", 15.0)
                    var gap_server_empty: bool = gap_response.get("ok") == true \\
                            and gap_response.get("definition_ok") == true \\
                            and lookup._lookup_hover_text(gap_response.get("hover")) == "" \\
                            and lookup._lookup_definition_location(gap_response.get("definition")).is_empty()
                    var classy_use_code := "extends Node\\n\\nfunc f() -> void:\\n    var c := " \\
                            + sentinel + "Gd3LookupClassy.new()\\n"
                    var gap_result: Dictionary = lang._lookup_code(
                            classy_use_code, "Gd3LookupClassy", classy_use_path, null)
                    # White-box mapping pin: the VERIFIED raw answer itself
                    # must map to the degraded shape — otherwise a second end-to-end call
                    # degrading for infra reasons could pass with a broken `_lookup_result`.
                    _step("lookup_class_name_gap",
                            classy_parsed and gap_use_flagged and gap_server_empty \\
                                    and _is_degraded_lookup(lookup._lookup_result(classy_use_path, gap_response)) \\
                                    and _is_degraded_lookup(gap_result),
                            "provider=" + str(classy_parsed) + " flagged=" + str(gap_use_flagged) \\
                                    + " server_empty=" + str(gap_server_empty))
                
                    # Code-point caret anchor (R11 residual): an emoji sits BEFORE the sentinel
                    # on the same line — a UTF-16/byte miscount shifts the request position and
                    # the lookup stops resolving.
                    var cjk_path := "res://gd3_lookup_cjk.gd3"
                    var cjk_code := "extends Node\\n\\nfunc cjk_probe() -> int:\\n    return 1\\n\\n" \\
                            + "func use_it() -> void:\\n    var s := \\"🙂\\" + str(" + sentinel + "cjk_probe())\\n"
                    _write_text_file(cjk_path, cjk_code.replace(sentinel, ""))
                    var cjk_result: Dictionary = await _lookup_until_ok(lang, cjk_code, "cjk_probe", cjk_path)
                    _step("lookup_cjk", int(cjk_result.get("result", -1)) == OK, str(cjk_result))
                
                    # Negative (three-part): an unknown symbol must degrade —
                    # but first prove (1) the document is parsed AND the symbol genuinely
                    # unresolved — the server's own analyzer error naming the identifier
                    # (documentSymbol refuses error-carrying docs) — and (2) the raw channel
                    # answered with BOTH legs succeeded (`definition_ok`) and EMPTY results;
                    # (3) then the language-level degrade is asserted.
                    var unknown_path := "res://gd3_lookup_unknown.gd3"
                    var unknown_clean := "extends Node\\n\\nfunc f() -> void:\\n    zz_no_such_symbol_zz()\\n"
                    var unknown_response: Dictionary = service.request_lookup(
                            unknown_path, unknown_clean, 3, 4)
                    var unknown_uri: String = client.path_to_uri(ProjectSettings.globalize_path(unknown_path))
                    var unknown_flagged: bool = await _wait_diag_naming(unknown_uri, "zz_no_such_symbol_zz", 15.0)
                    var unknown_server_empty: bool = unknown_response.get("ok") == true \\
                            and unknown_response.get("definition_ok") == true \\
                            and lookup._lookup_hover_text(unknown_response.get("hover")) == "" \\
                            and lookup._lookup_definition_location(unknown_response.get("definition")).is_empty()
                    var unknown_code := "extends Node\\n\\nfunc f() -> void:\\n    " \\
                            + sentinel + "zz_no_such_symbol_zz()\\n"
                    var unknown_result: Dictionary = lang._lookup_code(
                            unknown_code, "zz_no_such_symbol_zz", unknown_path, null)
                    # White-box mapping pin: the VERIFIED raw answer itself
                    # must map to the degraded shape — a second end-to-end call degrading
                    # for infra reasons could otherwise pass with a broken `_lookup_result`.
                    _step("lookup_unknown_symbol",
                            unknown_flagged and unknown_server_empty \\
                                    and _is_degraded_lookup(lookup._lookup_result(unknown_path, unknown_response)) \\
                                    and _is_degraded_lookup(unknown_result),
                            "flagged=" + str(unknown_flagged) + " server_empty=" + str(unknown_server_empty))
                
                    # Sentinel-less input (not an editor path): the whole-word fallback finds
                    # the declaration occurrence and the lookup still resolves.
                    var fallback_result: Dictionary = await _lookup_until_ok(
                            lang, consumer_src, "probe_local_method", consumer_path)
                    _step("lookup_no_sentinel_fallback", int(fallback_result.get("result", -1)) == OK,
                            str(fallback_result))
                
                    # Disabled plugin: the resident language instance must keep answering the
                    # safe degraded shape (UNINSTALLED entry-point contract).
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var resident: ScriptLanguage = _service().get_language_instance()
                    var dis: Dictionary = resident._lookup_code(
                            "extends Node\\n" + sentinel + "probe", "probe", consumer_path, null)
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    _step("lookup_disabled_safe", _is_degraded_lookup(dis), str(dis))
                
                    for p in [provider_path, consumer_path, classy_path, classy_use_path, cjk_path, unknown_path, typed_path, named_path, named_caller_path]:
                        DirAccess.remove_absolute(ProjectSettings.globalize_path(p))
                    _step("survived", true)
                
                # Exercise the version gate and actual editor symbol signals while LSP is READY.
                func _run_lookup_suspended_mode() -> void:
                    var lang := _find_gd3_language()
                    var service := _service()
                    if lang == null or service == null:
                        _step("service_ready", false, "language or service missing")
                        return
                    var port := int(_config["lsp_port"])
                    _step("service_ready", _configure_lsp_port(port))
                    var ready: bool = await _wait_lsp_ready(45.0)
                    _step("lsp_ready", ready)
                    if not ready:
                        return
                
                    var lookup = service.lookup()
                    var hover_only: Dictionary = lookup._lookup_result("res://src/gd3_lookup_suspended.gd3",
                            {"hover": {"contents": {"kind": "markdown", "value": "doc text"}},
                             "native": {"native_class": "Node", "kind": 5, "name": "Node"}})
                    _step("lookup_helpers", lookup._lookup_hover_text({"contents": ["a", {"value": "b"}]}) == "a\\nb" \\
                            and str(lookup._lookup_definition_location(
                                    [{"targetUri": "file:///x.gd3", "targetSelectionRange": {}}]).get("uri", "")) \\
                                    == "file:///x.gd3" \\
                            and lookup._find_word_position("# probe\\nprobe", "probe") == 8 \\
                            and int(hover_only.get("result", -1)) == OK \\
                            and str(hover_only.get("description", "")) == "doc text" \\
                            and _is_degraded_lookup(lookup._lookup_result("res://src/gd3_lookup_suspended.gd3", {})))
                
                    var path := "res://src/gd3_lookup_suspended.gd3"
                    EditorInterface.set_main_screen_editor("Script")
                    var script: Resource = ResourceLoader.load(path)
                    if script != null:
                        EditorInterface.edit_resource(script)
                    var editor := EditorInterface.get_script_editor()
                    var code_edit: CodeEdit = null
                    var deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < deadline and code_edit == null:
                        await get_tree().process_frame
                        var current := editor.get_current_editor()
                        if current != null and editor.get_current_script() == script:
                            var candidate: Control = current.get_base_editor()
                            if candidate is CodeEdit:
                                code_edit = candidate as CodeEdit
                    _step("editor_opened", code_edit != null and script != null \\
                            and script.resource_path == path)
                    if code_edit == null or script == null:
                        return
                
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var client = service.get_lsp_client()
                    var uri: String = service.lsp_uri_for(path)
                    var version_before: int = client.document_version_for(uri)
                    var lookup_enabled: bool = Engine.get_version_info().hex >= 0x040600
                    var result: Dictionary = lang._lookup_code(code_edit.get_text(), "rotating_speed", path, null)
                    if lookup_enabled:
                        result = await _lookup_until_ok(lang, code_edit.get_text(), "rotating_speed", path)
                    var gate_ok: bool = int(result.get("result", -1)) == OK \\
                            and client.document_version_for(uri) > version_before
                    if not lookup_enabled:
                        var raw: Dictionary = service.request_lookup(path, code_edit.get_text(), 5, 30)
                        gate_ok = _is_degraded_lookup(result) and raw.get("ok") == false \\
                                and client.document_version_for(uri) == version_before
                    _step("lookup_version_gate", version_before > 0 and gate_ok,
                            str(result) + " version=" + str(version_before))
                
                    var outline: Dictionary = await _validate_until_outline(lang, code_edit.get_text(), path, PackedStringArray(["_process:5"]))
                    _step("outline_keeps_path", outline.get("functions") == PackedStringArray(["_process:5"]) and script.resource_path == path \\
                            and ResourceLoader.get_cached_ref(path) == script, str(outline))
                
                    var line: int = 5
                    var column: int = code_edit.get_line(line).find("rotating_speed") + 2
                    var version_before_signals: int = client.document_version_for(uri)
                    var requests_before_signals: int = client._next_id
                    code_edit.emit_signal("symbol_validate", "rotating_speed")
                    code_edit.emit_signal("symbol_hovered", "rotating_speed", line, column)
                    code_edit.emit_signal("symbol_lookup", "rotating_speed", line, column)
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var cached: Resource = ResourceLoader.get_cached_ref(path)
                    _step("lookup_keeps_path", column > 1 and script.resource_path == path \\
                            and cached == script and editor.get_current_script() == script \\
                            and (client.document_version_for(uri) > version_before_signals if lookup_enabled \\
                                    else client._next_id == requests_before_signals),
                            "path=" + script.resource_path + " cached=" + str(cached == script) \\
                            + " current=" + str(editor.get_current_script() == script) \\
                            + " column=" + str(column) + " version=" + str(version_before_signals) \\
                            + "/" + str(client.document_version_for(uri)))
                
                    var edited: String = code_edit.get_text() + "# edited after lookup\\n"
                    code_edit.set_text(edited)
                    script.set_source_code(edited)
                    var path_before_save: String = script.resource_path
                    var save_error: int = ResourceSaver.save(script, path, 0)
                    _step("save_on_original_path", save_error == OK \\
                            and FileAccess.get_file_as_string(path) == edited \\
                            and path_before_save == path and script.resource_path == path,
                            "err=" + str(save_error) + " path_before=" + path_before_save)
                    _step("survived", true)
                
                # ---------------- auto indent ----------------
                
                # Exact-output anchors for the verbatim mirror of the 4.5
                # `GDScriptLanguage::auto_indent_code` reference: nesting comes from the
                # leading-whitespace stack, never from colons/brackets.
                func _run_auto_indent_mode() -> void:
                    var lang := _find_gd3_language()
                    var service := _service()
                    if lang == null or service == null:
                        _step("indent_tabs_basic", false, "language or service missing")
                        return
                    var tabs_in := "extends Node\\nfunc f() -> void:\\n    pass\\n        pass\\n"
                    _step("indent_tabs_basic",
                            lang._auto_indent_code(tabs_in, 0, 3) \\
                                    == "extends Node\\nfunc f() -> void:\\n\\tpass\\n\\t\\tpass\\n" \\
                                    and service.editor_indent_unit() == "\\t",
                            lang._auto_indent_code(tabs_in, 0, 3))
                
                    # Blank/comment lines pass through byte-identical and never create a stack
                    # level — the comment's own 4 spaces must NOT deepen following lines, and
                    # the dedent to 4 spaces with an empty stack lands at depth 0.
                    var comment_in := "a:\\n    # keep me\\n        b\\n\\n    c\\n"
                    _step("indent_blank_comment_preserved",
                            lang._auto_indent_code(comment_in, 0, 4) == "a:\\n    # keep me\\n\\tb\\n\\nc\\n",
                            lang._auto_indent_code(comment_in, 0, 4))
                
                    # The engine's documented quirk ("not right but gets the job done"): a
                    # dedent landing BETWEEN two stack widths (6 vs [4, 8]) becomes its own
                    # new level — depth 2, not 1.
                    var quirk_in := "a:\\n    b\\n        c\\n      d\\n"
                    _step("indent_dedent_stack_quirk",
                            lang._auto_indent_code(quirk_in, 0, 3) == "a:\\n\\tb\\n\\t\\tc\\n\\t\\td\\n",
                            lang._auto_indent_code(quirk_in, 0, 3))
                
                    # Lines before from_line keep their (mis-indented) text but still feed the
                    # stack; only from_line onward is rewritten.
                    var gate_in := "      a:\\nb\\n        c\\n"
                    _step("indent_from_line_gate",
                            lang._auto_indent_code(gate_in, 2, 2) == "      a:\\nb\\n\\tc\\n",
                            lang._auto_indent_code(gate_in, 2, 2))
                
                    # Spaces mode mirrors `GDScriptLanguage::_get_indentation`: the unit is
                    # `indent/size` spaces when `indent/type` selects Spaces.
                    var settings := EditorInterface.get_editor_settings()
                    settings.set_setting("text_editor/behavior/indent/type", 1)
                    settings.set_setting("text_editor/behavior/indent/size", 2)
                    var spaces_in := "a:\\n    b\\n"
                    var spaces_ok: bool = service.editor_indent_unit() == "  " \\
                            and lang._auto_indent_code(spaces_in, 0, 1) == "a:\\n  b\\n"
                    settings.set_setting("text_editor/behavior/indent/type", 0)
                    spaces_ok = spaces_ok and service.editor_indent_unit() == "\\t"
                    _step("indent_spaces_setting", spaces_ok)
                
                    # Engine quirk (negative): from_line > to_line hits the early break —
                    # the output equals the input byte-for-byte.
                    var inverted_in := "    a\\n    b\\n    c\\n    d\\n"
                    _step("indent_inverted_range",
                            lang._auto_indent_code(inverted_in, 3, 1) == inverted_in,
                            lang._auto_indent_code(inverted_in, 3, 1))
                    _step("survived", true)
                """;
    }

    /// Sync exclusion globs. Separate block only for the 64KB literal
    /// limit — the concatenation must keep one continuous GDScript source.
    private static String driverPluginExclusions() {
        return """
                
                # ---------------- sync exclusion globs ----------------
                
                func _run_sync_exclusions_mode() -> void:
                    var service := _service()
                    if service == null:
                        _step("service_ready", false, "GdccEditorService missing")
                        return
                    var lsp_port := int(_config["lsp_port"])
                    var rpc_port := int(_config["rpc_port"])
                    # Point the editor's GDScript language server at the test port BEFORE it
                    # starts listening (same ordering as the lsp_* cases), then repeat-install
                    # retargets both client endpoints. The LSP side must be LIVE in this mode:
                    # the exclusion anchors include workspace-mirror behavior.
                    var settings := EditorInterface.get_editor_settings()
                    settings.set_setting("network/language_server/remote_host", "127.0.0.1")
                    settings.set_setting("network/language_server/remote_port", lsp_port)
                    var install_ok: bool = service.install(
                            EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK
                    var lsp_ok: bool = await _wait_lsp_ready(45.0)
                    _step("service_ready", install_ok and lsp_ok,
                            "install=" + str(install_ok) + " lsp=" + str(lsp_ok))
                    if not (install_ok and lsp_ok):
                        return
                
                    # Driver-owned RPC client: observes the module VFS straight from the server.
                    var client := GdccRpcClient.new()
                    add_child(client)
                    client.host = "127.0.0.1"
                    client.port = rpc_port
                    var lsp_client = service.get_lsp_client()
                
                    var ready_ok: bool = await _wait_diag_ready(service, 45.0)
                    var module_id: String = service.get_diag_module_id()
                    var control_path := "res://src/test2.gd3"
                    var addon_path := "res://addons/gdcc/gdcc_diag_cache.gd3"
                    var control_uri: String = service.lsp_uri_for(control_path)
                    var addon_uri: String = service.lsp_uri_for(addon_path)
                
                    # Positive controls FIRST — every absence anchor below is vacuous until the
                    # initial reconciliation AND the mirror's initial replay demonstrably ran:
                    # the project's own (non-excluded) src/test2.gd3 must appear in the module
                    # VFS and on the LSP server. Then the addon's own scripts (default glob
                    # `addons/gdcc/*`) must be absent from BOTH channels.
                    var control := false
                    var control_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < control_deadline and not control:
                        var control_read: Dictionary = await client.read_file(
                                module_id, "/src/src/test2.gd3").completed
                        control = control_read["ok"] \\
                                and int(lsp_client.document_version_for(control_uri)) >= 0
                        if not control:
                            await get_tree().create_timer(0.2).timeout
                    var addon_read: Dictionary = await client.read_file(
                            module_id, "/src/addons/gdcc/gdcc_diag_cache.gd3").completed
                    var addon_absent: bool = not addon_read["ok"] \\
                            and int((addon_read.get("error", {}) as Dictionary).get("code", 0)) == -32005 \\
                            and int(lsp_client.document_version_for(addon_uri)) < 0
                    _step("default_excludes_addon", ready_ok and control and addon_absent,
                            "control=" + str(control) + " addon_absent=" + str(addon_absent))
                    if not (ready_ok and control and addon_absent):
                        return
                
                    # The open-tab anchors use a SELF-CONTAINED excluded fixture: admitting a
                    # file that references types absent from the module trips a known frontend
                    # lowering limitation (see UnresolvedTypeLoweringReproTest) that is out of
                    # this feature's scope, so the fixture must not reference foreign types.
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            PackedStringArray(["addons/gdcc/*", "excluded_ui"]))
                    var ui_path := "res://excluded_ui/open_me.gd3"
                    var ui_src := "class_name ExcludedOpenMe\\nextends Node\\n\\nfunc ping() -> int:\\n    return 1\\n"
                    DirAccess.make_dir_recursive_absolute(
                            ProjectSettings.globalize_path("res://excluded_ui"))
                    _write_text_file(ui_path, ui_src)
                    service.notify_filesystem_changed()
                
                    # Temporary inclusion with a REAL open tab: opening the excluded file lets
                    # the editor's own `_validate` admit it (no driver notify) — the registry
                    # tracks it and the next flight uploads the real content.
                    EditorInterface.set_main_screen_editor("Script")
                    var ui_res: Resource = ResourceLoader.load(ui_path)
                    if ui_res != null:
                        EditorInterface.edit_resource(ui_res)
                    var tab_open := false
                    var tab_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < tab_deadline and not tab_open:
                        tab_open = service.is_path_open_in_editor(ui_path)
                        if not tab_open:
                            await get_tree().process_frame
                    # The editor's idle validation beat admits the path into the registry.
                    var admitted := false
                    var admit_deadline := Time.get_ticks_msec() + 30000
                    while Time.get_ticks_msec() < admit_deadline and not admitted:
                        admitted = service.registry().has(ui_path)
                        if not admitted:
                            await get_tree().process_frame
                    # Hurry the flight past the 800ms debounce so the upload lands well
                    # before any later reconcile could evict.
                    service.registry().expire_debounce()
                    var ui_uploaded := false
                    var ui_up_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < ui_up_deadline and not ui_uploaded:
                        var ui_up_read: Dictionary = await client.read_file(
                                module_id, "/src/excluded_ui/open_me.gd3").completed
                        ui_uploaded = ui_up_read["ok"] and str(ui_up_read["result"]) == ui_src
                        if not ui_uploaded:
                            await get_tree().create_timer(0.2).timeout
                    _step("excluded_open_tab_admitted", tab_open and admitted and ui_uploaded,
                            "tab=" + str(tab_open) + " admitted=" + str(admitted)
                            + " uploaded=" + str(ui_uploaded))
                    if not (tab_open and admitted and ui_uploaded):
                        return
                
                    # Keep-while-open: a full reconcile runs (proven by the canary's upload)
                    # and the excluded file with an open tab must survive it in BOTH the
                    # registry and the server VFS.
                    _write_text_file("res://excl_canary.gd3",
                            "class_name ExclCanary\\nextends Node\\n")
                    service.notify_filesystem_changed()
                    var canary := false
                    var canary_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < canary_deadline and not canary:
                        var canary_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_canary.gd3").completed
                        canary = canary_read["ok"]
                        if not canary:
                            await get_tree().create_timer(0.2).timeout
                    var kept := false
                    if canary:
                        var kept_read: Dictionary = await client.read_file(
                                module_id, "/src/excluded_ui/open_me.gd3").completed
                        kept = kept_read["ok"] and service.registry().has(ui_path)
                    _step("excluded_open_kept_across_reconcile", canary and kept,
                            "canary=" + str(canary) + " kept=" + str(kept))
                    if not (canary and kept):
                        return
                
                    # Simulated admission WITHOUT a tab (driver notify only): the throttled
                    # closed-tab check is the ONLY possible reconcile trigger in this window
                    # (no manual filesystem/settings notify), so the eviction can only come
                    # from it. The channel session is pinned across the window (review
                    # finding): an outage+recovery would ALSO evict the path (recovery
                    # reconcile) while clearing the failure text — a session bump is the only
                    # trace that survives recovery, so without the pin the anchor could pass
                    # with the throttled check removed. NOTE on ordering: an
                    # excluded path that no tab ever held may legitimately be evicted BEFORE
                    # its first upload — upload-vs-evict ordering is intentionally NOT
                    # asserted (the server-side delete of PREVIOUSLY uploaded content is
                    # pinned deterministically by `settings_change_excludes`/
                    # `buffer_only_excluded` instead). The content is self-contained for the
                    # same known-limitation reason as above.
                    var sim_path := "res://excluded_ui/simulated.gd3"
                    var sim_src := "class_name ExcludedSimulated\\nextends Node\\n"
                    var sim_session: int = service.lifecycle().session()
                    var sim_version: int = service.notify_source_changed(sim_path, sim_src)
                    var sim_admitted: bool = sim_version == 1 and service.registry().has(sim_path)
                    _step("excluded_simulated_admitted", sim_admitted,
                            "version=" + str(sim_version))
                    if not sim_admitted:
                        return
                    var sim_dropped := false
                    var sim_drop_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < sim_drop_deadline and not sim_dropped:
                        sim_dropped = not service.registry().has(sim_path)
                        if sim_dropped:
                            var sim_gone: Dictionary = await client.read_file(
                                    module_id, "/src/excluded_ui/simulated.gd3").completed
                            sim_dropped = not sim_gone["ok"] \\
                                    and int((sim_gone.get("error", {}) as Dictionary).get("code", 0)) == -32005
                        if not sim_dropped:
                            await get_tree().create_timer(0.2).timeout
                    var sim_same_session: bool = service.lifecycle().session() == sim_session
                    _step("excluded_simulated_dropped", sim_dropped and sim_same_session,
                            "dropped=" + str(sim_dropped) + " same_session=" + str(sim_same_session))
                    if not (sim_dropped and sim_same_session):
                        return
                
                    # Custom folder exclusion via the wildcard-free directory form: the file
                    # syncs under the default set first...
                    DirAccess.make_dir_recursive_absolute(
                            ProjectSettings.globalize_path("res://excl_probe"))
                    var probe_path := "res://excl_probe/visible.gd3"
                    var probe_src := "class_name ExclProbe\\nextends Node\\n"
                    _write_text_file(probe_path, probe_src)
                    service.notify_filesystem_changed()
                    var synced := false
                    var sync_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < sync_deadline and not synced:
                        var probe_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_probe/visible.gd3").completed
                        synced = probe_read["ok"]
                        if not synced:
                            await get_tree().create_timer(0.2).timeout
                    _step("custom_file_synced", synced)
                    if not synced:
                        return
                
                    # ...and reaches the LSP workspace mirror (didOpen). This anchor doubles
                    # as the loop guard for the exclusion below: with the close→sync bounce
                    # bug the drain never returns, the frame pump freezes, and every poll
                    # after the settings edit would starve.
                    var probe_uri: String = service.lsp_uri_for(probe_path)
                    var mirrored := false
                    var mirror_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < mirror_deadline and not mirrored:
                        mirrored = int(lsp_client.document_version_for(probe_uri)) >= 0
                        if not mirrored:
                            await get_tree().create_timer(0.2).timeout
                    _step("probe_mirrored_lsp", mirrored)
                    if not mirrored:
                        return
                
                    # A settings edit alone (NO manual filesystem notify — the plugin's
                    # ProjectSettings.settings_changed wiring must trigger the reconcile)
                    # removes the file server-side.
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            PackedStringArray(["addons/gdcc/*", "excl_probe"]))
                    var excluded := false
                    var exclude_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < exclude_deadline and not excluded:
                        var gone_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_probe/visible.gd3").completed
                        excluded = not gone_read["ok"] \\
                                and int((gone_read.get("error", {}) as Dictionary).get("code", 0)) == -32005
                        if not excluded:
                            await get_tree().create_timer(0.2).timeout
                    _step("settings_change_excludes", excluded)
                    if not excluded:
                        return
                
                    # The mirror closes the excluded document (client-side bookkeeping; the
                    # 4.5 server's didClose is intentionally a no-op server-side).
                    var lsp_closed := false
                    var close_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < close_deadline and not lsp_closed:
                        lsp_closed = int(lsp_client.document_version_for(probe_uri)) < 0
                        if not lsp_closed:
                            await get_tree().create_timer(0.2).timeout
                    _step("mirror_closes_excluded", lsp_closed)
                    if not lsp_closed:
                        return
                
                    # Buffer-only source (never on disk): accepted and uploaded under the
                    # current set...
                    var buf_path := "res://excl_buf/unsaved.gd3"
                    var buf_src := "class_name ExclBuf\\nextends Node\\n"
                    var buf_version: int = service.notify_source_changed(buf_path, buf_src)
                    var buf_uploaded := false
                    var buf_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < buf_deadline and not buf_uploaded:
                        var buf_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_buf/unsaved.gd3").completed
                        buf_uploaded = buf_read["ok"]
                        if not buf_uploaded:
                            await get_tree().create_timer(0.2).timeout
                    _step("buffer_only_uploaded", buf_version == 1 and buf_uploaded,
                            "version=" + str(buf_version) + " uploaded=" + str(buf_uploaded))
                    if not (buf_version == 1 and buf_uploaded):
                        return
                
                    # ...excluded: explicit exclusion must bypass the buffer-preservation rule
                    # and remove it server-side (still no manual filesystem notify)...
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            PackedStringArray(["addons/gdcc/*", "excl_probe", "excl_buf"]))
                    var buf_gone := false
                    var buf_gone_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < buf_gone_deadline and not buf_gone:
                        var buf_gone_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_buf/unsaved.gd3").completed
                        buf_gone = not buf_gone_read["ok"] \\
                                and int((buf_gone_read.get("error", {}) as Dictionary).get("code", 0)) == -32005
                        if not buf_gone:
                            await get_tree().create_timer(0.2).timeout
                    _step("buffer_only_excluded", buf_gone)
                    if not buf_gone:
                        return
                
                    # ...and re-includable WITHOUT hitting disk: the exclusion removal must not
                    # have tombstoned the buffer-only path (a tombstone lifts only via a disk
                    # file, which would permanently refuse this never-saved buffer).
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            PackedStringArray(["addons/gdcc/*", "excl_probe"]))
                    var buf_re_version: int = service.notify_source_changed(buf_path, buf_src)
                    var buf_back := false
                    var buf_back_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < buf_back_deadline and not buf_back:
                        var buf_back_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_buf/unsaved.gd3").completed
                        buf_back = buf_back_read["ok"]
                        if not buf_back:
                            await get_tree().create_timer(0.2).timeout
                    _step("buffer_only_reincluded", buf_re_version == 1 and buf_back,
                            "version=" + str(buf_re_version) + " back=" + str(buf_back))
                    if not (buf_re_version == 1 and buf_back):
                        return
                
                    # Back to the default set: the on-disk probe is re-scanned, its tombstone
                    # lifted, and the file re-uploaded.
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            service.default_excluded_globs())
                    var restored := false
                    var restore_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < restore_deadline and not restored:
                        var back_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_probe/visible.gd3").completed
                        restored = back_read["ok"]
                        if not restored:
                            await get_tree().create_timer(0.2).timeout
                    _step("reinclude_resyncs", restored)
                    if not restored:
                        return
                
                    # Recovery regression (disk-known temporary inclusion): a synced file
                    # that becomes excluded while a tab holds it must survive the exclusion
                    # reconcile AND be re-uploaded + re-analyzed after a module rebuild —
                    # WITHOUT any further edit (the recovery loop guards on `vanished`, not
                    # `is_disk_known`, or this path would be skipped forever).
                    DirAccess.make_dir_recursive_absolute(
                            ProjectSettings.globalize_path("res://excl_recovery"))
                    DirAccess.make_dir_recursive_absolute(
                            ProjectSettings.globalize_path("res://excl_recovery2"))
                    var rec_path := "res://excl_recovery/on_disk.gd3"
                    var rec_src := "class_name ExclRecovery\\nextends Node\\n"
                    _write_text_file(rec_path, rec_src)
                    _write_text_file("res://excl_recovery2/victim.gd3",
                            "class_name ExclVictim\\nextends Node\\n")
                    service.notify_filesystem_changed()
                    var rec_synced := false
                    var rec_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < rec_deadline and not rec_synced:
                        var rec_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_recovery/on_disk.gd3").completed
                        var victim_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_recovery2/victim.gd3").completed
                        rec_synced = rec_read["ok"] and victim_read["ok"]
                        if not rec_synced:
                            await get_tree().create_timer(0.2).timeout
                    var rec_res: Resource = ResourceLoader.load(rec_path)
                    if rec_res != null:
                        EditorInterface.edit_resource(rec_res)
                    var rec_tab := false
                    var rec_tab_deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < rec_tab_deadline and not rec_tab:
                        rec_tab = service.is_path_open_in_editor(rec_path)
                        if not rec_tab:
                            await get_tree().process_frame
                    _step("recovery_setup", rec_synced and rec_tab,
                            "synced=" + str(rec_synced) + " tab=" + str(rec_tab))
                    if not (rec_synced and rec_tab):
                        return
                
                    # Excluding both dirs: the victim (no tab) is evicted — proving the
                    # reconcile ran — while the open-tab file is KEPT.
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING,
                            PackedStringArray(["addons/gdcc/*", "excl_recovery", "excl_recovery2"]))
                    var victim_gone := false
                    var victim_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < victim_deadline and not victim_gone:
                        var victim_gone_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_recovery2/victim.gd3").completed
                        victim_gone = not victim_gone_read["ok"] \\
                                and int((victim_gone_read.get("error", {}) as Dictionary).get("code", 0)) == -32005
                        if not victim_gone:
                            await get_tree().create_timer(0.2).timeout
                    var rec_kept := false
                    if victim_gone:
                        var kept_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_recovery/on_disk.gd3").completed
                        rec_kept = kept_read["ok"] and service.registry().has(rec_path)
                    _step("recovery_excluded_kept", victim_gone and rec_kept,
                            "victim_gone=" + str(victim_gone) + " kept=" + str(rec_kept))
                    if not (victim_gone and rec_kept):
                        return
                
                    # Module rebuild (same pattern as gdcc_diag's stale_module_rebuild): the
                    # kept file is disk-known, so ONLY the `vanished`-guarded recovery loop
                    # re-marks it dirty; without that guard it never comes back.
                    service.uninstall()
                    var reinstall2_ok: bool = service.install(
                            EditorInterface, "127.0.0.1", lsp_port, "127.0.0.1", rpc_port) == OK
                    var rebuilt: bool = reinstall2_ok and await _wait_diag_ready(service, 45.0)
                    _step("recovery_module_rebuilt", rebuilt, "reinstall=" + str(reinstall2_ok))
                    if not rebuilt:
                        return
                    var rec_back := false
                    var rec_back_deadline := Time.get_ticks_msec() + 60000
                    while Time.get_ticks_msec() < rec_back_deadline and not rec_back:
                        var rec_back_read: Dictionary = await client.read_file(
                                module_id, "/src/excl_recovery/on_disk.gd3").completed
                        # The cache was cleared by the rebuild, so a CURRENT version-1 read
                        # proves a fresh upload+analysis round landed — no edit happened.
                        rec_back = rec_back_read["ok"] \\
                                and str(rec_back_read["result"]) == rec_src \\
                                and service.is_diag_version_current(rec_path, 1)
                        if not rec_back:
                            await get_tree().create_timer(0.2).timeout
                    _step("recovery_reuploaded", rec_back)
                    _step("survived", true)
                """;
    }

    private static String driverPluginSyntaxHighlighter() {
        return """
                
                # ---------------- .gd3 syntax highlighter ----------------
                
                # Last color change at or before `col` in the highlighter's per-line map; the
                # invalid-color sentinel makes a missing entry fail the comparison loudly.
                func _hl_color_at(hl: Object, line: int, col: int) -> Color:
                    var line_map: Dictionary = hl.get_line_syntax_highlighting(line)
                    var best := -1
                    var found := Color(-1.0, -1.0, -1.0, -1.0)
                    for key in line_map.keys():
                        var k := int(key)
                        if k <= col and k > best:
                            best = k
                            var entry: Variant = line_map[key]
                            if entry is Dictionary:
                                var c: Variant = entry.get("color", found)
                                if c is Color:
                                    found = c
                    return found
                
                func _open_in_script_editor(path: String) -> CodeEdit:
                    EditorInterface.set_main_screen_editor("Script")
                    var res: Resource = ResourceLoader.load(path)
                    if res != null:
                        EditorInterface.edit_resource(res)
                    var code_edit: CodeEdit = null
                    var deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < deadline and code_edit == null:
                        await get_tree().process_frame
                        var se := EditorInterface.get_script_editor()
                        var cur := se.get_current_editor()
                        var cur_script := se.get_current_script()
                        if cur != null and cur_script != null and cur_script.resource_path == path:
                            var candidate: Control = cur.get_base_editor()
                            if candidate is CodeEdit:
                                code_edit = candidate as CodeEdit
                    return code_edit
                
                func _run_syntax_highlighter_mode() -> void:
                    var es := EditorInterface.get_editor_settings()
                    # The marker word comes from the live settings list so the case does not
                    # depend on the default marker set.
                    var marker := "TODO"
                    var marker_list := str(es.get_setting(
                            "text_editor/theme/highlighting/comment_markers/critical_list")).split(",", false)
                    if marker_list.size() > 0 and marker_list[0] != "":
                        marker = marker_list[0]
                    var src := "@tool\\n"
                    src += "extends Node2D\\n"
                    src += "enum State {IDLE, RUN}\\n"
                    src += "const SPEED: int = 10\\n"
                    src += "var hp: float = 0.5\\n"
                    src += "# " + marker + ": sample\\n"
                    src += "func _ready() -> void:\\n"
                    src += "    print(\\"hp=\\", hp)\\n"
                    src += "    position = Vector2.ZERO\\n"
                    src += "    var doc := \\"\\"\\"\\n"
                    src += "    multi\\n"
                    src += "    line\\"\\"\\"\\n"
                    src += "    var raw := r\\"raw\\\\n\\"\\n"
                    # Even in a raw string, a backslash-quote pair is content. Only the last
                    # quote closes the string, so later declarations must reach the member map.
                    src += "const RAW_PATH := r\\"foo\\\\\\"\\"\\n"
                    src += "var tail_anchor := 1\\n"
                    src += "func tail_use() -> int:\\n"
                    src += "    return tail_anchor\\n"
                    var target_path := "res://hl_sample.gd3"
                    _write_text_file(target_path, src)
                    _step("fixture_written", true)
                    var code_edit := await _open_in_script_editor(target_path)
                    _step("editor_opened", code_edit != null)
                    if code_edit == null:
                        return
                    # The tab opened AFTER plugin enable, so this is the native auto-selection
                    # path (template `_create()` + language-name match), not the plugin's
                    # manual assignment for pre-opened tabs. The highlighter is an interpreted
                    # script (no global class name), so identity is the script resource.
                    var hl: Object = code_edit.syntax_highlighter
                    var hl_script: Resource = load("res://addons/gdcc/gdcc_syntax_highlighter.gd")
                    var selected: bool = hl is EditorSyntaxHighlighter \\
                            and hl.get_script() == hl_script \\
                            and hl._get_supported_languages().has("GD3")
                    _step("highlighter_selected", selected,
                            "class=" + (hl.get_class() if hl != null else "null"))
                    if not selected:
                        return
                    # Rebuild against the live buffer (the member-scan source) before probing.
                    # `tail_anchor` membership anchors the raw-string scanner regression: a
                    # scanner that treats the raw backslash as an escape never reaches the
                    # declaration (white-box, unaffected by the line highlighter's native
                    # open-region quirk).
                    hl.update_cache()
                    var members_ok: bool = hl.member_keyword_count() > 0 \\
                            and hl.debug_has_member("tail_anchor")
                    _step("member_scan", members_ok,
                            "members=" + str(hl.member_keyword_count())
                            + " tail=" + str(hl.debug_has_member("tail_anchor")))
                    var color_checks: Array = [
                        [0, 0, "text_editor/theme/highlighting/gdscript/annotation_color"],
                        [1, 0, "text_editor/theme/highlighting/keyword_color"],
                        [1, 8, "text_editor/theme/highlighting/engine_type_color"],
                        [2, 5, "text_editor/theme/highlighting/member_variable_color"],
                        [2, 12, "text_editor/theme/highlighting/member_variable_color"],
                        [3, 0, "text_editor/theme/highlighting/keyword_color"],
                        [3, 6, "text_editor/theme/highlighting/member_variable_color"],
                        [3, 13, "text_editor/theme/highlighting/base_type_color"],
                        [3, 19, "text_editor/theme/highlighting/number_color"],
                        [4, 8, "text_editor/theme/highlighting/base_type_color"],
                        [5, 0, "text_editor/theme/highlighting/comment_color"],
                        [5, 2, "text_editor/theme/highlighting/comment_markers/critical_color"],
                        [6, 5, "text_editor/theme/highlighting/gdscript/function_definition_color"],
                        [6, 17, "text_editor/theme/highlighting/base_type_color"],
                        [7, 4, "text_editor/theme/highlighting/gdscript/global_function_color"],
                        [7, 10, "text_editor/theme/highlighting/string_color"],
                        [7, 17, "text_editor/theme/highlighting/member_variable_color"],
                        [8, 4, "text_editor/theme/highlighting/member_variable_color"],
                        [8, 15, "text_editor/theme/highlighting/base_type_color"],
                        [8, 23, "text_editor/theme/highlighting/member_variable_color"],
                        [9, 15, "text_editor/theme/highlighting/string_color"],
                        [10, 0, "text_editor/theme/highlighting/string_color"],
                        [12, 15, "text_editor/theme/highlighting/string_color"],
                        [12, 20, "text_editor/theme/highlighting/string_color"],
                        # The raw string ends on line 13, before the member use on line 16.
                        [16, 11, "text_editor/theme/highlighting/member_variable_color"],
                    ]
                    var mismatches := ""
                    for check in color_checks:
                        var expected: Color = es.get_setting(str(check[2]))
                        var got := _hl_color_at(hl, int(check[0]), int(check[1]))
                        if got != expected:
                            mismatches += "L%d:%d got=%s want=%s " % [
                                int(check[0]), int(check[1]), str(got), str(expected)]
                    _step("colors_match", mismatches == "", mismatches)
                    # Live re-color: a theme-settings rewrite + update_cache must move the
                    # annotation color of line 0.
                    var probe_color := Color(0.123, 0.456, 0.789)
                    es.set_setting("text_editor/theme/highlighting/gdscript/annotation_color", probe_color)
                    hl.update_cache()
                    _step("settings_recolor", _hl_color_at(hl, 0, 0) == probe_color)
                    # Settle-once protection: after the tab is settled (ours assigned and the
                    # CodeEdit recorded), a later `editor_script_changed` relay must NOT
                    # re-assign over a deliberate user pick — simulated by swapping in the
                    # native GDScript highlighter (registered, script-instantiable). NOTE the
                    # coverage boundary: the settle record exists by the time the driver can
                    # act, and BOTH the settle-once short-circuit and the fallback-class gate
                    # would leave the pick in place, so this step anchors the user-visible
                    # outcome (a deliberate pick survives the relay) without distinguishing
                    # the two mechanisms; the fallback-class gate itself and the state-restore
                    # correction are anchored by GUI verification, because the built-in
                    # Standard/Plain Text instances are not constructible from script.
                    code_edit.syntax_highlighter = GDScriptSyntaxHighlighter.new()
                    var script_editor := EditorInterface.get_script_editor()
                    script_editor.emit_signal("editor_script_changed", load(target_path))
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var kept: bool = code_edit.syntax_highlighter != null \\
                            and code_edit.syntax_highlighter.get_script() != hl_script \\
                            and code_edit.syntax_highlighter.get_class() == "GDScriptSyntaxHighlighter"
                    _step("relay_keeps_settled_tab", kept)
                    # A plain .gd tab must keep the native GDScript highlighter. Let the
                    # previous `edit_resource` settle first: re-entering the script-editor tab
                    # creation in the same frame hits "Parent node is busy setting up
                    # children" inside the editor's open flow.
                    await get_tree().process_frame
                    await get_tree().process_frame
                    var gd_path := "res://hl_sample_plain.gd"
                    _write_text_file(gd_path, "extends Node\\n")
                    var gd_edit := await _open_in_script_editor(gd_path)
                    var gd_hl: Object = null
                    if gd_edit != null:
                        gd_hl = gd_edit.syntax_highlighter
                    var untouched: bool = gd_hl != null and gd_hl.get_script() != hl_script \\
                            and gd_hl.get_class() == "GDScriptSyntaxHighlighter"
                    _step("gd_untouched", untouched)
                    _step("survived", true)
                """;
    }

    private static final String DRIVER_MANIFEST = """
            [plugin]
            
            name="GDCC Test Driver"
            description="Test-only driver for the gdcc editor integration engine tests."
            author="gdcc"
            version="0.0.0"
            script="driver_plugin.gd"
            """;

    /// Compiled once per JVM: every case installs the same native addon library.
    private static CompileResult compiledAddon;

    @Test
    void languageSkeletonWorksInRealEditor() throws Exception {
        var output = runCase("language", new JsonObject());
        assertFalse(output.contains("at: set_item_icon (scene/gui/popup_menu.cpp:"),
                () -> "Editor refreshed a stale script language menu:\n" + output);
        assertFalse(output.contains("[0] _exit_tree (res://addons/gdcc/plugin.gd:"),
                () -> "Editor plugin teardown emitted an error:\n" + output);
    }

    @Test
    void launcherSpawnsAndStopsOwnedServer() throws Exception {
        var port = GodotProjectFixture.editorPort();
        var config = launchConfig();
        config.addProperty("port", port);
        runCase("launch", config);
    }

    @Test
    void configurationReplacesOwnedLauncherAndRebuildsDiagnostics() throws Exception {
        var config = launchConfig();
        config.addProperty("port", GodotProjectFixture.editorPort());
        var output = runCase("launch_replace", config);
        assertFalse(output.contains("ERROR:"), output);
    }

    @Test
    void configurationStartsNewLauncherWithoutStoppingExternalServer() throws Exception {
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            var config = launchConfig();
            config.addProperty("port", server.port());
            config.addProperty("external", true);
            var output = runCase("launch_replace", config);
            assertFalse(output.contains("ERROR:"), output);
        }
    }

    private static String javaBin() {
        return Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java")
                .toString();
    }

    private static String serverClassPath() throws URISyntaxException {
        var jar = System.getProperty("gdcc.test.jar");
        if (jar == null) {
            return System.getProperty("java.class.path");
        }
        var classes = Path.of(EditorTestServer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return jar + File.pathSeparator + classes;
    }

    private static JsonObject launchConfig() throws URISyntaxException {
        var config = new JsonObject();
        config.addProperty("launch_command", "\"" + javaBin() + "\" -cp \"" + serverClassPath() + "\" "
                + EditorTestServer.class.getName() + " {editor_pid} serve --host {host} --port {port}");
        return config;
    }

    private static Process startCrashingEditor(int port, boolean waitForCrash) throws Exception {
        var classPath = serverClassPath();
        return new ProcessBuilder(javaBin(), "-cp", classPath, EditorTestServer.CrashingEditor.class.getName(),
                javaBin(), classPath, Integer.toString(port), Boolean.toString(waitForCrash))
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    @Test
    void spawnedServerExitsEvenIfEditorCrashesImmediately() throws Exception {
        var editor = startCrashingEditor(GodotProjectFixture.editorPort(), false);
        try {
            assertTrue(editor.waitFor(15, TimeUnit.SECONDS));
            assertEquals(1, editor.exitValue());
            var server = ProcessHandle.of(Long.parseLong(editor.inputReader().readLine()));
            if (server.isPresent()) {
                var child = server.get();
                try {
                    child.onExit().get(15, TimeUnit.SECONDS);
                } finally {
                    if (child.isAlive()) {
                        child.destroyForcibly();
                    }
                }
            }
        } finally {
            editor.destroyForcibly();
        }
    }

    @Test
    @Timeout(90)
    void listeningServerExitsWhenEditorCrashesAfterPing() throws Exception {
        var port = GodotProjectFixture.editorPort();
        var editor = startCrashingEditor(port, true);
        try {
            var child = ProcessHandle.of(Long.parseLong(editor.inputReader().readLine())).orElseThrow();
            try {
                var rpc = new RpcHttpTestClient(URI.create("http://127.0.0.1:" + port + "/rpc"));
                var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
                var ready = false;
                while (child.isAlive() && System.nanoTime() < deadline) {
                    try {
                        assertEquals("pong", rpc.callForResult("server.ping", null).getAsString());
                        ready = true;
                        break;
                    } catch (IOException _) {
                        Thread.sleep(100);
                    }
                }
                assertTrue(ready, "Packaged server did not answer server.ping");
                assertTrue(editor.isAlive() && child.isAlive());

                // Kill only the editor. The server must observe its death without a shutdown RPC.
                editor.destroyForcibly();
                assertTrue(editor.waitFor(15, TimeUnit.SECONDS));
                child.onExit().get(15, TimeUnit.SECONDS);
                assertFalse(child.isAlive());
                try (var socket = new Socket()) {
                    assertThrows(ConnectException.class,
                            () -> socket.connect(new InetSocketAddress("127.0.0.1", port), 3000));
                }
            } finally {
                if (child.isAlive()) {
                    child.destroyForcibly();
                    child.onExit().get(10, TimeUnit.SECONDS);
                }
            }
        } finally {
            editor.destroyForcibly();
            assertTrue(editor.waitFor(10, TimeUnit.SECONDS));
        }
    }

    /// A nonexistent launch executable must be reported without crashing the editor. The
    /// report is platform-dependent (Godot 4.5 `OS.create_process`): on Windows
    /// CreateProcessW fails synchronously, the binding returns -1 and the launcher prints
    /// "OS.create_process failed"; on Unix-likes fork() succeeds and the missing program
    /// only fails at the child's execvp() (engine: "Could not create child process"), so the
    /// launcher instead reports that the spawned process "exited before accepting
    /// connections". Either launcher report satisfies the assertion; "no service listening"
    /// and "editor alive" remain enforced by the driver's step sequence.
    @Test
    void launcherReportsMissingExecutableWithoutCrashing() throws Exception {
        var config = new JsonObject();
        config.addProperty("port", GodotProjectFixture.editorPort());
        config.addProperty("launch_command", "gdcc-definitely-missing-binary-xyz serve --port {port}");
        var output = runCase("launch_bad", config);
        var spawnRefused = output.contains("OS.create_process failed");
        var childExitedEarly = output.contains("exited before accepting connections");
        assertTrue(output.contains("GDCC server launcher") && (spawnRefused || childExitedEarly),
                () -> "expected the launcher's spawn-failure report in the editor output:\n" + output);
    }

    @Test
    void launcherWithoutCommandKeepsPassiveFailure() throws Exception {
        var config = new JsonObject();
        config.addProperty("port", GodotProjectFixture.editorPort());
        runCase("launch_none", config);
    }

    /// Manual-testing regression: creating a GdccScript through the editor's Create Resource
    /// dialog crashed the editor (signal 11). The dialog ClassDB-instantiates the class
    /// directly (no language factory, so no `setup()`), enumerates the property list, saves,
    /// and pushes it into the editor. This case replays that sequence and requires the editor
    /// to survive.
    @Test
    void createResourceDialogMimicDoesNotCrash() throws Exception {
        runCase("create_resource", new JsonObject());
    }

    /// Acceptance: the LSP client reaches READY through its backoff retry on a fresh
    /// editor boot (plugin loads before the server listens), and reconnects after a forced
    /// drop and after a plugin disable/enable cycle.
    @Test
    void lspConnectsWithRetryAndReconnectsAfterDrops() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_connect", config);
    }

    /// Acceptance: `_validate` merges GDScript LSP diagnostics — error/clean/warning
    /// samples with exact line anchoring and mandatory `path`, non-BMP column accounting,
    /// plus the degraded (no server) and uninstalled-service safe answers.
    @Test
    void lspDiagnosticsDriveValidate() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_validate", config);
    }

    /// Acceptance: `publishDiagnostics` carries no version, so two generations sent
    /// back-to-back must be attributed to their notifications strictly FIFO.
    @Test
    void lspDiagnosticsFollowGenerationFifo() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        runCase("lsp_fifo", config);
    }

    /// Acceptance: enabling the plugin at runtime flips `use_thread` too late
    /// for the already-running server (settings-changed notification is C++-only). Inline
    /// waits must be refused for the session while diagnostics still arrive asynchronously.
    @Test
    void lspRuntimeEnableRefusesBlockingButKeepsAsyncDiagnostics() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("gdcc_enabled_at_boot", false);
        runCase("lsp_runtime_enable", config);
    }

    /// Acceptance: the gdcc diagnostics channel end-to-end — version-gated merge
    /// into `_validate`, displayPath keying, suppression negatives, fix-then-clear, busy
    /// coordination, stale-module (-32001) rebuild, delete/rename reconciliation, and the
    /// ensure_server_hook outage path. Runs against a real in-process gdcc RPC server; the
    /// GDScript LSP rides the CLI-pinned `--lsp-port`.
    @Test
    void gdccDiagnosticsMergeIntoValidate() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        // The hook-outage step needs an RPC endpoint that fails FAST: a closed port leaves
        // Godot's HTTPRequest hanging for the full 30s request timeout, while an HTTP 500
        // answer completes immediately as a transport failure. This blackhole server is not
        // a gdcc RPC server — it just refuses deterministically.
        var blackhole = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        blackhole.createContext("/rpc", exchange -> {
            exchange.sendResponseHeaders(500, 0);
            exchange.close();
        });
        blackhole.start();
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            config.addProperty("blackhole_port", blackhole.getAddress().getPort());
            runCase("gdcc_diag", config);
        } finally {
            blackhole.stop(0);
        }
    }

    /// The dock Build button copies the auto-synced diagnostics module using the project name,
    /// via `module.copy`, compiles the copy with a real native build into its own
    /// `.godot/gdcc/<copy>/<endpoint>` directory, keeps the diagnostics module gate responsive
    /// mid-compile, deploys into `bin`, persists the extension list and replaces live native
    /// behavior on the second press using a Release DLL inside the debug editor. Legacy mode
    /// entries migrate to one OS.arch entry; invalid results leave the installed build intact. Uses a real
    /// pair of in-process gdcc RPC servers to verify directory isolation across endpoints
    /// (zig-gated through `runCase`).
    @Test
    void dockCompileCopiesDiagnosticsModule() throws Exception {
        var config = new JsonObject();
        config.addProperty("build_version", TARGET.version);
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        // Two real native builds run inside the editor; the default frame budget would cut the
        // editor off mid-compile (the wall-clock process timeout remains the backstop).
        config.addProperty("quit_after", 500000);
        var releaseCompile = new CountDownLatch(1);
        var held = new AtomicBoolean();
        var waitForCancel = new AtomicBoolean();
        var interrupted = new AtomicBoolean();
        var hooks = CompileTaskHooks.afterSnapshotUpdate(snapshot -> {
            if (snapshot.stage() == CompileTaskSnapshot.Stage.BUILDING_NATIVE && waitForCancel.compareAndSet(true, false)) {
                try {
                    Thread.sleep(20_000);
                } catch (InterruptedException _) {
                    // Model a native link that only returns to the cancellation checkpoint later.
                    interrupted.set(true);
                    try {
                        Thread.sleep(750);
                    } catch (InterruptedException _) {
                    }
                    Thread.currentThread().interrupt();
                }
                return;
            }
            if (snapshot.stage() != CompileTaskSnapshot.Stage.BUILDING_NATIVE || !held.compareAndSet(false, true)) {
                return;
            }
            try {
                assertTrue(releaseCompile.await(30, TimeUnit.SECONDS), "diagnostics probe did not release the compile");
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while holding the compile for the diagnostics probe", exception);
            }
        });
        var releaseRegistry = new JsonRpcMethodRegistry(Map.of("test.releaseCompile", (_, _, _) -> {
            releaseCompile.countDown();
            return null;
        }, "test.holdUntilCancel", (_, _, _) -> {
            waitForCancel.set(true);
            return null;
        }));
        try (var api = ApiCompileTestSupport.newApi(new CProjectBuilder(), hooks, Clock.systemUTC(),
                Duration.ofMinutes(30), Duration.ofMinutes(1));
             var otherApi = new API();
             var server = JsonRpcServer.start(new JsonRpcDispatcher(api), "127.0.0.1", 0,
                     JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES);
             var otherServer = JsonRpcServer.start(new JsonRpcDispatcher(otherApi), "127.0.0.1", 0,
                     JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES);
             var releaseServer = JsonRpcServer.start(new JsonRpcDispatcher(api, new RpcJsonCodec(), releaseRegistry),
                     "127.0.0.1", 0,
                     JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            config.addProperty("other_rpc_port", otherServer.port());
            config.addProperty("compile_release_port", releaseServer.port());
            try {
                runCase("dock_compile", config);
                assertTrue(held.get(), "the diagnostics probe must overlap a running native build");
                assertTrue(interrupted.get(), "the replacement must cancel an active task");
            } finally {
                releaseCompile.countDown();
            }
        }
    }

    @Test
    void legacyServerRejectingGodot48ExplainsHowToRecover() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        var normal = JsonRpcMethodRegistry.create(RpcServerShutdown.systemExit());
        var methods = new LinkedHashMap<String, JsonRpcMethodRegistry.RpcHandler>();
        methods.put("server.info", (_, _, _) -> new JsonRpcMethodRegistry.ServerInfo("0.0.3", "legacy", "test", 100));
        for (var method : List.of("server.ping", "server.availableCCompilerKinds",
                "module.create", "module.delete", "vfs.putFile", "vfs.deletePath", "analyze.run")) {
            methods.put(method, Objects.requireNonNull(normal.find(method)));
        }
        var setOptions = Objects.requireNonNull(normal.find("options.set"));
        methods.put("options.set", (api, codec, params) -> {
            if (params.getAsJsonObject("compileOptions").get("godotVersion").getAsString().equals("V480")) {
                throw new JsonSyntaxException("Unknown GodotVersion value 'V480'");
            }
            return setOptions.invoke(api, codec, params);
        });
        try (var api = new API();
             var server = JsonRpcServer.start(new JsonRpcDispatcher(api, new RpcJsonCodec(), new JsonRpcMethodRegistry(methods)),
                     "127.0.0.1", 0, JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            runCase("legacy_target", config);
        }
    }

    @Test
    void targetSwitchRevalidatesTheOpenTabAndBuildsForTheSelectedApi() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        var created = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var trace = new ConcurrentLinkedQueue<String>();
        var normal = JsonRpcMethodRegistry.create(RpcServerShutdown.systemExit());
        var methods = new LinkedHashMap<String, JsonRpcMethodRegistry.RpcHandler>();
        for (var method : List.of("server.ping", "server.info", "server.availableCCompilerKinds", "module.create",
                "module.get", "module.list", "module.delete", "module.copy", "vfs.putFile", "vfs.deletePath",
                "options.get", "options.set", "compile.start", "compile.getTask", "compile.cancel", "analyze.run")) {
            var handler = Objects.requireNonNull(normal.find(method));
            methods.put(method, (api, codec, params) -> {
                if (created.getCount() == 0 && (method.equals("module.create") || method.equals("module.delete"))) {
                    trace.add(method);
                }
                var result = handler.invoke(api, codec, params);
                if (method.equals("module.create") && armed.compareAndSet(true, false)) {
                    created.countDown();
                    assertTrue(awaitGate(release), "target switch did not release module.create");
                }
                return result;
            });
        }
        methods.put("test.arm", (_, _, _) -> armed.compareAndSet(false, true));
        methods.put("test.created", (_, _, _) -> awaitGate(created));
        methods.put("test.release", (_, _, _) -> {
            release.countDown();
            return null;
        });
        methods.put("test.trace", (_, _, _) -> List.copyOf(trace));
        try (var api = new API();
             var server = JsonRpcServer.start(new JsonRpcDispatcher(api, new RpcJsonCodec(), new JsonRpcMethodRegistry(methods)), "127.0.0.1", 0,
                     JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            try {
                runCase("godot_target", config);
            } finally {
                release.countDown();
            }
        }
    }

    private static boolean awaitGate(CountDownLatch gate) {
        try {
            return gate.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void rejectsMismatchedTasksAfterRestart() throws Exception {
        try (var fixture = new EditorTaskIdentityFixture(); var control = fixture.control();
             var other = new EditorTaskIdentityFixture()) {
            var config = new JsonObject();
            config.addProperty("rpc_port", fixture.port());
            config.addProperty("other_rpc_port", other.port());
            config.addProperty("control_port", control.port());
            config.addProperty("lsp_port", GodotProjectFixture.editorPort());
            runCase("task_identity", config);
            assertEquals(0, fixture.cancelCount());
            assertEquals(0, other.cancelCount());
        }
    }

    @Test
    void matchesCliPublication() throws Exception {
        var host = TargetPlatform.getNativePlatform();
        var samples = Files.readString(Path.of("src/test/resources/editor_library_merge.json"))
                .replace("OS", host.godotPlatformFeature()).replace("ARCH", host.godotArchitectureFeature());
        var config = new JsonObject();
        config.add("samples", JsonParser.parseString(samples));
        runCase("library_merge", config);
    }

    @ParameterizedTest
    @ValueSource(strings = {"descriptor", "library"})
    @EnabledOnOs(value = OS.LINUX, disabledReason = "Injects short writes with Linux prlimit and SIGXFSZ")
    void rejectsShortWritesDuringPublication(String part) throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/prlimit")), "Requires util-linux prlimit");
        var config = new JsonObject();
        config.addProperty("part", part);
        runCase("publish_short_write", config);
    }

    private static JsonObject budgetSample(Integer stack, Integer buffer) {
        var sample = new JsonObject();
        sample.addProperty("defaults", stack == null && buffer == null);
        try {
            var budget = WebCoroutineBudget.resolve(stack, buffer);
            sample.addProperty("stack", budget.stackKiB());
            sample.addProperty("buffer", budget.asyncifyKiB());
            sample.addProperty("accepted", true);
        } catch (IllegalArgumentException _) {
            sample.addProperty("stack", stack);
            sample.addProperty("buffer", buffer);
            sample.addProperty("accepted", false);
        }
        return sample;
    }

    @Test
    void switchesPlatformsAndPublishesWithCli() throws Exception {
        var config = new JsonObject();
        var stack = WebCoroutineBudget.MIN_STACK_KIB;
        var buffer = WebCoroutineBudget.MIN_ASYNCIFY_KIB;
        var max = Math.toIntExact(WebCoroutineBudget.MAX_TOTAL_KIB);
        var budgets = new JsonArray();
        budgets.add(budgetSample(null, null));
        budgets.add(budgetSample(stack, buffer));
        budgets.add(budgetSample(stack - 1, buffer));
        budgets.add(budgetSample(stack, WebCoroutineBudget.MIN_ASYNCIFY_KIB - 1));
        budgets.add(budgetSample(max - buffer, buffer));
        budgets.add(budgetSample(max - buffer + 1, buffer));
        budgets.add(budgetSample(stack, max - stack));
        budgets.add(budgetSample(stack, max - stack + 1));
        config.add("budgets", budgets);
        var other = TargetPlatform.getNativePlatform() == TargetPlatform.LINUX_X86_64
                ? TargetPlatform.LINUX_AARCH64 : TargetPlatform.LINUX_X86_64;
        config.addProperty("other", other.name());
        config.addProperty("other_key", other.godotPlatformFeature() + "." + other.godotArchitectureFeature());
        config.addProperty("quit_after", 120000);
        var godot = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        Assumptions.assumeTrue(godot != null);
        var version = TARGET.version;
        var project = caseRoot.resolve("platform_build/project/project.godot").toAbsolutePath().toString();
        var registry = new JsonRpcMethodRegistry(Map.of(
                "test.publishWeb", (_, _, _) -> new GdccCommand().commandLine().execute("--target", "web-wasm32", "--gde", version, project),
                "test.publishNative", (_, _, _) -> new GdccCommand().commandLine().execute("--gde", version, project)));
        try (var api = new API();
             var server = JsonRpcServer.start(new JsonRpcDispatcher(api), "127.0.0.1", 0, JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES);
             var cli = JsonRpcServer.start(new JsonRpcDispatcher(api, new RpcJsonCodec(), registry),
                     "127.0.0.1", 0, JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            config.addProperty("cli_port", cli.port());
            config.addProperty("lsp_port", GodotProjectFixture.editorPort());
            var output = runCase("platform_build", config);
            assertFalse(output.contains("No GDExtension library found"), output);
        }
    }

    /// Both editor views share one project node; the real title bar, popup, project settings
    /// navigation, option persistence and disable/enable lifecycle are checked inside Godot.
    @Test
    void buildToolbarSharesProjectManagerAndNavigatesSettings() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            config.addProperty("closed_port", GodotProjectFixture.editorPort());
            runCase("build_toolbar", config);
        }
    }

    /// Acceptance: the `gdcc/sync/excluded_globs` project setting keeps the
    /// addon's own `.gd3` files out of the diagnostics module by default, refuses to track
    /// excluded open buffers, and reconciles live in both directions when the setting
    /// changes (through the plugin's ProjectSettings.settings_changed wiring). Runs against
    /// a real in-process gdcc RPC server.
    @Test
    void syncExclusionsKeepAddonFilesOutOfModule() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            runCase("sync_exclusions", config);
        }
    }

    /// Acceptance: `_complete_code` end-to-end — degraded answers for
    /// the negative paths (client not READY, no sentinel, disabled service), white-box pins
    /// of the kind mapping and insert-text precedence, signature-help mapping plus a real
    /// call-site hint through the GDScript LSP, keyword/member completion with the seven
    /// mandatory option keys, the code-point caret
    /// anchor (CJK before the caret, text after it), a per-generation FIFO attribution check
    /// on a completion-synced URI, and a post-cycle `_validate` sanity check.
    @Test
    void lspCompletionMapsOptionsAndDegradesSafely() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_completion", config);
    }

    /// Acceptance: signal-triggered revalidation surfaces
    /// background analysis results with no user input (ordering-pinned against the editor
    /// idle beat, version-gated, popup-deferred, current-tab-gated), the dock status area
    /// reflects the channel state, and the endpoint is single-sourced through
    /// ProjectSettings with live retarget. Runs against a real in-process gdcc RPC server;
    /// `closed_port` is a guaranteed-dead endpoint for the retarget failure path.
    @Test
    void diagRevalidationSurfacesAfterAnalysis() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            runCase("diag_revalidate", config);
        }
    }

    /// Acceptance: every compiled class answers `_gdcc_get_metadata_<class>`
    /// through ClassDB with its provenance (source paths, dotted source name, module, version),
    /// and the LSP sync view erases `class_name` exactly when the ClassDB class proves to be
    /// compiled from the file being edited — killing the unsuppressible `hides a native class`
    /// pseudo-error without touching the disk text or the gdcc analysis input. The case runs
    /// against a real in-process gdcc RPC server and a per-case compiled fixture extension
    /// (whose `source_path` must point into the case project copy, so the once-per-suite addon
    /// build cannot provide it).
    @Test
    void classNameErasureSuppressesHidesNativeClass() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        try (var server = JsonRpcServer.start(new JsonRpcDispatcher(new API()), "127.0.0.1", 0,
                JsonRpcServer.DEFAULT_MAX_REQUEST_BYTES)) {
            config.addProperty("rpc_port", server.port());
            runCase("class_name_erasure", config);
        }
    }

    /// Acceptance: the LSP workspace mirror didOpens the whole
    /// project `.gd3` set after every LSP (re)connect — with the class_name-erasure view transform
    /// and the editor-buffer-wins rule — follows disk and buffer changes, didCloses
    /// deletions, and never starves `_validate`'s bounded inline wait during bulk sync.
    /// `closed_port` is a guaranteed-dead endpoint for the not-READY negative and the
    /// forced reconnect.
    @Test
    void lspWorkspaceMirrorSyncsProjectGd3Set() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_workspace", config);
    }

    private static String driverPluginOutline() {
        return """
                
                var _outline_refreshes: int = 0
                
                func _on_outline_refresh(_path: String, _version: int) -> void:
                    _outline_refreshes += 1
                
                func _validate_until_outline(lang: ScriptLanguage, source: String, path: String, expected: PackedStringArray) -> Dictionary:
                    var deadline := Time.get_ticks_msec() + 15000
                    var answer: Dictionary = lang._validate(source, path, true, true, true, false)
                    while Time.get_ticks_msec() < deadline and answer.get("functions") != expected:
                        await get_tree().process_frame
                        answer = lang._validate(source, path, true, true, true, false)
                    return answer
                
                # No frame or socket pump runs during these probes. Real replies stay in
                # the socket while controlled responses test delayed/out-of-order completion.
                func _exercise_outline_cache() -> void:
                    var service := _service()
                    var outline = service.outline()
                    var client = service.get_lsp_client()
                    var path := "res://gd3_outline_cache_probe.gd3"
                    var old := "extends RefCounted\\nfunc old() -> void:\\n    pass\\n"
                    var fresh := old.replace("old", "fresh")
                    service.notify_source_changed(path, old)
                    var before: int = client._next_id
                    var started := Time.get_ticks_msec()
                    var first: PackedStringArray = service.outline_functions(path, old)
                    var read_elapsed := Time.get_ticks_msec() - started
                    var read_only: bool = client._next_id == before
                    outline.service_tick(Time.get_ticks_msec())
                    var id: int = outline._entries[path]["request"]
                    var warm: PackedStringArray = service.outline_functions(path, old)
                    _step("outline_async_cache", first.is_empty() and warm.is_empty() and read_only \\
                            and read_elapsed < 100 and id >= 0 and client._next_id == before + 1,
                            "cache_read_ms=" + str(read_elapsed))
                    client._handle_message({"id": id, "result": [{"kind": 5, "name": "Root", "children": [
                        {"kind": 6, "name": "old", "range": {"start": {"line": 1}}}]}]})
                    service.notify_source_changed(path, fresh)
                    outline.service_tick(Time.get_ticks_msec())
                    var new_id: int = outline._entries[path]["request"]
                    var stale_dropped: bool = not client._pending.has(id) and new_id > id \\
                            and service.outline_functions(path, fresh).is_empty()
                    client._handle_message({"id": new_id, "result": [{"kind": 5, "name": "Root", "children": [
                        {"kind": 6, "name": "fresh", "range": {"start": {"line": 1}}}]}]})
                    outline.service_tick(Time.get_ticks_msec())
                    before = client._next_id
                    for i in 3:
                        service.outline_functions(path, fresh)
                        outline.service_tick(Time.get_ticks_msec())
                    _step("outline_stale", stale_dropped and client._next_id == before \\
                            and service.outline_functions(path, fresh) == PackedStringArray(["fresh:2"]))
                
                    var timed := fresh + "# timeout\\n"
                    service.notify_source_changed(path, timed)
                    service.outline_functions(path, timed)
                    outline.service_tick(Time.get_ticks_msec())
                    id = outline._entries[path]["request"]
                    var epoch: int = client.get_ready_epoch()
                    client._pending[id]["deadline"] = 0
                    outline.service_tick(Time.get_ticks_msec())
                    client._handle_message({"id": id, "result": []})
                    before = client._next_id
                    outline.service_tick(Time.get_ticks_msec())
                    _step("outline_timeout", client.is_ready() and client.get_ready_epoch() == epoch \\
                            and not client._pending.has(id) and client._next_id == before \\
                            and service.outline_functions(path, timed) == PackedStringArray(["fresh:2"]))
                
                    var empty := "extends RefCounted\\n"
                    service.notify_source_changed(path, empty)
                    service.outline_functions(path, empty)
                    outline.service_tick(Time.get_ticks_msec())
                    id = outline._entries[path]["request"]
                    client._handle_message({"id": id, "result": []})
                    outline.service_tick(Time.get_ticks_msec())
                    before = client._next_id
                    outline.service_tick(Time.get_ticks_msec())
                    _step("outline_empty_cache", outline._entries[path]["current"] \\
                            and service.outline_functions(path, empty).is_empty() and client._next_id == before)
                
                    service.lsp_blocking_unsafe = true
                    service.notify_source_changed(path, old)
                    service.outline_functions(path, old)
                    outline.service_tick(Time.get_ticks_msec())
                    service.lsp_blocking_unsafe = false
                    id = outline._entries[path]["request"]
                    _step("outline_non_threaded", id >= 0 and client._pending.has(id))
                    service.registry().tombstone(path)
                    outline.service_tick(Time.get_ticks_msec())
                    var evicted: bool = not outline._entries.has(path) and not client._pending.has(id)
                    var disk_path := "res://gd3_outline_deleted_probe.gd3"
                    _write_text_file(disk_path, empty)
                    service.notify_source_changed(disk_path, empty)
                    service.outline_functions(disk_path, empty)
                    outline.service_tick(Time.get_ticks_msec())
                    var disk_id: int = outline._entries[disk_path]["request"]
                    DirAccess.remove_absolute(ProjectSettings.globalize_path(disk_path))
                    outline.service_tick(Time.get_ticks_msec())
                    evicted = evicted and not outline._entries.has(disk_path) and not client._pending.has(disk_id)
                    var excluded_path := "res://gd3_outline_excluded_probe.gd3"
                    service.notify_source_changed(excluded_path, empty)
                    service.outline_functions(excluded_path, empty)
                    outline.service_tick(Time.get_ticks_msec())
                    var exclusions: PackedStringArray = service.excluded_globs()
                    var with_probe := PackedStringArray(exclusions)
                    with_probe.append("gd3_outline_excluded_probe.gd3")
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING, with_probe)
                    outline.service_tick(Time.get_ticks_msec())
                    _step("outline_eviction", evicted and not outline._entries.has(excluded_path))
                    ProjectSettings.set_setting(service.EXCLUDED_GLOBS_SETTING, exclusions)
                
                # Match the real Members Overview by both its labels and goto-line metadata.
                func _outline_items(parent: TreeItem, prefix: String, items: Dictionary) -> void:
                    for item in parent.get_children():
                        var name: String = prefix + item.get_text(0)
                        if item.get_child_count() > 0:
                            _outline_items(item, name + ".", items)
                        elif item.get_metadata(0) is int:
                            items[name + ":" + str(item.get_metadata(0) + 1)] = item
                
                func _find_outline_list(node: Node, entries: PackedStringArray) -> Variant:
                    if Engine.get_version_info().hex >= 0x040800:
                        if node is Tree and node.get_root() != null:
                            var items := {}
                            _outline_items(node.get_root(), "", items)
                            if items.size() == entries.size() and items.has_all(Array(entries)):
                                return items[entries[-1]]
                    elif node is ItemList and node.item_count == entries.size():
                        var matches := true
                        for entry in entries:
                            var found := false
                            for i in node.item_count:
                                if node.get_item_text(i) == entry.get_slice(":", 0) \\
                                        and node.get_item_metadata(i) == int(entry.get_slice(":", 1)) - 1:
                                    found = true
                            matches = matches and found
                        if matches:
                            return node as ItemList
                    for child in node.get_children():
                        var found: Variant = _find_outline_list(child, entries)
                        if found != null:
                            return found
                    return null
                
                func _wait_outline_list(entries: PackedStringArray) -> Variant:
                    var deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < deadline:
                        var found: Variant = _find_outline_list(EditorInterface.get_script_editor(), entries)
                        if found != null:
                            return found
                        await get_tree().process_frame
                    return null
                
                func _run_lsp_outline_mode() -> void:
                    var lang := _find_gd3_language()
                    var service := _service()
                    var sample := [{"kind": 5, "name": "Root", "children": [
                        {"kind": 6, "name": "top", "range": {"start": {"line": 2}}, "children": [
                            {"kind": 12, "name": "lambda", "range": {"start": {"line": 3}}}]},
                        {"kind": 5, "name": "Inner", "children": [
                            {"kind": 12, "name": "static_method", "range": {"start": {"line": 8}}},
                            {"kind": 5, "name": "Deep", "children": [
                                {"kind": 6, "name": "deep", "range": {"start": {"line": 12}}}]}]},
                        {"kind": 7, "name": "property", "children": [
                            {"kind": 6, "name": "getter", "range": {"start": {"line": 15}}}]},
                        {"kind": 24, "name": "signal"}, {"kind": 14, "name": "constant"},
                        {"kind": 6, "name": "missing_range"}, {"kind": 6, "name": "bad_start", "range": {}},
                        {"kind": 6, "name": "negative", "range": {"start": {"line": -1}}},
                        {"kind": 6, "name": "bad:name", "range": {"start": {"line": 1}}},
                        {"kind": 12, "name": "", "range": {"start": {"line": 1}}}, null]}]
                    var mapped: PackedStringArray = lang._outline_functions(sample)
                    _step("outline_mapping", mapped == PackedStringArray(["top:3", "Inner.static_method:9", "Inner.Deep.deep:13"]) \\
                            and lang._outline_functions(null).is_empty() and lang._outline_functions([null]).is_empty(), str(mapped))
                
                    var path := "res://gd3_lsp_outline.gd3"
                    var source := "class_name Gd3OutlineSample extends RefCounted\\n" \\
                            + "signal changed\\nconst LABEL: int = 1\\n" \\
                            + "var stored: int = 1:\\n    get:\\n        return 1\\n" \\
                            + "var _callable: Callable = func(value: int) -> int: return value\\n" \\
                            + "@warning_ignore(\\"unused_variable\\")\\n" \\
                            + "func outline_top() -> int:\\n    var local: Callable = func() -> int: return 1\\n    local.call()\\n    return 1\\n" \\
                            + "static func outline_static() -> void:\\n    pass\\n" \\
                            + "class Inner:\\n    func same_name() -> void:\\n        pass\\n" \\
                            + "    class Deep:\\n        func deep() -> void:\\n            pass\\n" \\
                            + "func same_name() -> void:\\n    pass\\n"
                    _write_text_file(path, source)
                    var lines := source.split("\\n")
                    var expected := PackedStringArray([
                        "outline_top:" + str(lines.find("func outline_top() -> int:") + 1),
                        "outline_static:" + str(lines.find("static func outline_static() -> void:") + 1),
                        "Inner.same_name:" + str(lines.find("    func same_name() -> void:") + 1),
                        "Inner.Deep.deep:" + str(lines.find("        func deep() -> void:") + 1),
                        "same_name:" + str(lines.find("func same_name() -> void:") + 1)])
                    var port := int(_config["lsp_port"])
                    _step("lsp_endpoint_closed", _configure_lsp_port(port) and _steer_lsp_client(int(_config["closed_port"])))
                    await get_tree().create_timer(0.5).timeout
                    var degraded: Dictionary = lang._validate(source, path, true, true, true, false)
                    _step("outline_degraded", degraded.get("valid") == true \\
                            and degraded.get("functions") is PackedStringArray and degraded["functions"].is_empty(), str(degraded))
                    _step("lsp_endpoint", _steer_lsp_client(port))
                    var ready: bool = await _wait_lsp_ready(45.0)
                    _step("lsp_ready", ready)
                    if not ready:
                        return
                
                    var answer: Dictionary = {}
                    var max_elapsed := 0
                    var deadline := Time.get_ticks_msec() + 15000
                    while Time.get_ticks_msec() < deadline:
                        var started := Time.get_ticks_msec()
                        answer = lang._validate(source, path, true, true, true, false)
                        max_elapsed = maxi(max_elapsed, Time.get_ticks_msec() - started)
                        if answer.get("valid") == true and answer.get("functions") == expected:
                            break
                        await get_tree().process_frame
                    _step("outline_functions", answer.get("valid") == true and answer.get("functions") == expected \\
                            and max_elapsed < 400, str(answer) + " max_elapsed=" + str(max_elapsed))
                
                    var client = service.get_lsp_client()
                    var requests_before: int = client._next_id
                    var no_functions: Dictionary = lang._validate(source, path, false, true, true, false)
                    _step("outline_flag", no_functions.get("functions").is_empty() \\
                            and client._next_id == requests_before, str(no_functions))
                    _exercise_outline_cache()
                    var broken: Dictionary = await _validate_until_errors(lang,
                            "extends RefCounted\\nfunc broken( -> void:\\n    pass\\n", "res://gd3_outline_error.gd3")
                    _step("outline_error", broken.get("valid") == false and not broken.get("errors", []).is_empty(), str(broken))
                    var empty: Dictionary = lang._validate("extends RefCounted\\n", "res://gd3_outline_empty.gd3", true, true, true, false)
                    _step("outline_empty", empty.get("valid") == true and empty.get("functions").is_empty(), str(empty))
                
                    var code_edit: CodeEdit = await _open_in_script_editor(path)
                    service.outline_revalidation_requested.connect(_on_outline_refresh)
                    var overview: Variant = await _wait_outline_list(expected)
                    _step("editor_outline", code_edit != null and overview != null)
                    if code_edit == null or overview == null:
                        return
                    var jump_line: int
                    if overview is TreeItem:
                        jump_line = overview.get_metadata(0)
                        overview.select(0)
                    else:
                        var last: int = overview.item_count - 1
                        jump_line = overview.get_item_metadata(last)
                        overview.emit_signal("item_selected", last)
                    await get_tree().process_frame
                    _step("outline_navigation", code_edit.get_caret_line() == jump_line,
                            "caret=" + str(code_edit.get_caret_line()))
                    var edited := source.replace("outline_top", "outline_edited")
                    var edited_entries := PackedStringArray(expected)
                    edited_entries[0] = expected[0].replace("outline_top", "outline_edited")
                    var refreshes_before := _outline_refreshes
                    code_edit.set_text(edited)
                    var updated: Variant = await _wait_outline_list(edited_entries)
                    _step("outline_unsaved", updated != null and _outline_refreshes > refreshes_before \\
                            and not service.is_diag_ready() and FileAccess.get_file_as_string(path) == source \\
                            and EditorInterface.get_script_editor().get_current_script().resource_path == path)
                
                    var epoch_before: int = client.get_ready_epoch()
                    _steer_lsp_client(int(_config["closed_port"]))
                    await get_tree().process_frame
                    var cleared: bool = service.outline_functions(path, edited).is_empty()
                    _steer_lsp_client(port)
                    var reconnected: bool = await _wait_lsp_ready(45.0, epoch_before + 1)
                    var cache_deadline := Time.get_ticks_msec() + 15000
                    while reconnected and Time.get_ticks_msec() < cache_deadline \\
                            and not service.outline()._entries[path].get("current", false):
                        await get_tree().process_frame
                    _step("outline_reconnect", cleared and reconnected \\
                            and service.outline()._entries[path].get("current", false) \\
                            and await _wait_outline_list(edited_entries) != null)
                
                    EditorInterface.set_plugin_enabled("gdcc", false)
                    await get_tree().process_frame
                    var resident: ScriptLanguage = service.get_language_instance()
                    var disabled: Dictionary = resident._validate(source, path, true, true, true, false)
                    _step("outline_disabled", disabled.get("valid") == true and disabled.get("functions").is_empty() \\
                            and service.outline()._entries.is_empty(), str(disabled))
                    EditorInterface.set_plugin_enabled("gdcc", true)
                    await get_tree().process_frame
                    _step("survived", true)
                """;
    }

    @Test
    void lspOutlinePopulatesEditorMembers() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_outline", config);
    }

    /// Acceptance: hover/definition proxied to
    /// the GDScript LSP — degraded answers for the negative paths (client not READY,
    /// unknown symbol, disabled service), white-box pins of the payload mapping and URI
    /// round-trip, same-file and cross-file (workspace-mirror-backed) lookups with the
    /// LOCAL_VARIABLE type / 1-based location / Script-resource navigation contract, the
    /// code-point caret anchor, and the sentinel-less fallback.
    @Test
    void lspLookupProxiesHoverAndDefinition() throws Exception {
        var version = GodotGdextensionTestRunner.engineVersion();
        Assumptions.assumeTrue(version.atLeast(4, 6), "LSP lookup requires Godot >= 4.6.0: " + version);
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        config.addProperty("closed_port", GodotProjectFixture.editorPort());
        runCase("lsp_lookup", config);
    }

    /// Lookup is enabled only on Godot >= 4.6.0; real editor symbol signals must not
    /// detach an open .gd3 script from its path or prevent saving it on either branch.
    @Test
    void lookupVersionGateKeepsScriptPathAndSaveWorking() throws Exception {
        var config = new JsonObject();
        config.addProperty("lsp_port", GodotProjectFixture.editorPort());
        runCase("lookup_suspended", config);
    }

    /// Acceptance: exact-output anchors for
    /// the verbatim mirror of the 4.5 GDScript reference algorithm — whitespace-stack
    /// nesting, blank/comment passthrough without stack effect, the dedent-between-widths
    /// quirk, the from_line gate, the spaces-indent editor setting, and the pathological
    /// from>to early break. No LSP involved.
    @Test
    void autoIndentMirrorsGdScriptReferenceAlgorithm() throws Exception {
        runCase("auto_indent", new JsonObject());
    }

    /// Acceptance: `.gd3` syntax highlighting. The plugin registers a
    /// GDScript-parity `EditorSyntaxHighlighter` template whose supported language is "GD3";
    /// a newly opened `.gd3` tab auto-selects it (language-name match), per-column colors for
    /// annotations, type hints, members (base-class ClassDB entries AND the script's own
    /// buffer-scanned declarations), strings (incl. cross-line and raw forms), comment
    /// markers and numbers track the editor theme settings, a settings rewrite re-colors
    /// live, and a `.gd` tab keeps the native GDScript highlighter. No LSP involved.
    @Test
    void syntaxHighlighterAppliesToGd3Editors() throws Exception {
        runCase("syntax_highlighter", new JsonObject());
    }

    private String runCase(String caseName, JsonObject config) throws Exception {
        GodotProjectFixture.requireJustClang();
        if (caseName.equals("dock_compile") || caseName.equals("class_name_erasure")) {
            Assumptions.assumeTrue(TargetPlatform.getNativePlatform() != TargetPlatform.WINDOWS_AARCH64,
                    "Zig 0.15.2 cannot link __clear_cache on Windows ARM64");
            Assumptions.assumeTrue(ZigUtil.findZig() != null, "Zig not found; skipping script language engine test");
        }
        var godotBinary = GodotGdextensionTestRunner.findGodotBinaryFromEnv();
        if (godotBinary == null) {
            Assumptions.abort("GODOT_BIN not found; skipping script language engine test");
            return "";
        }
        if (!EXPECTED_STEPS.containsKey(caseName)) {
            throw new IllegalArgumentException("Unknown case: " + caseName);
        }

        var compileResult = compileAddonOnce();
        assertEquals(CompileResult.Outcome.SUCCESS, compileResult.outcome(),
                () -> "addon module native build failed: " + compileResult.failureMessage()
                        + "\nbuild log:\n" + compileResult.buildLog());

        var caseDir = caseRoot.resolve(caseName);
        var projectDir = caseDir.resolve("project");
        EditorAddonProjectInstaller.copyProject(ADDON_PROJECT_DIR, projectDir);
        var platformCase = caseName.equals("platform_build") || caseName.equals("task_identity");
        if (caseName.equals("dock_compile") || caseName.equals("godot_target") || platformCase) {
            // Match the shipped addon: its compiled sources must not count as excluded user scripts.
            for (var file : EditorAddonProjectInstaller.listAddonSources()) {
                Files.delete(projectDir.resolve(ADDON_PROJECT_DIR.relativize(file)));
            }
        }
        if (platformCase) {
            Files.delete(projectDir.resolve("src/test2.gd3"));
            Files.writeString(projectDir.resolve("platform_probe.gd3"), """
                    class_name PlatformProbe
                    extends Node
                    func value() -> int:
                        return 1
                    """);
        }
        // Install over the in-place path so the copy contains exactly one .gdextension (the
        // committed-source one is stale); the editor's own scan and the written extension list
        // agree on it.
        EditorAddonProjectInstaller.installExtension(
                projectDir, EditorAddonProjectInstaller.EXTENSION_SUB_DIR, compileResult.artifacts(),
                EditorAddonProjectInstaller.EXTENSION_FILE_NAME,
                COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform(), true, TARGET);
        if (caseName.equals("class_name_erasure")) {
            installPhase7Fixture(projectDir, caseDir);
        }
        if (caseName.equals("lookup_suspended")) {
            Files.writeString(projectDir.resolve("src/gd3_lookup_suspended.gd3"), """
                    extends Node3D
                    
                    @export var rotating_speed: float = 30.0
                    
                    func _process(delta: float) -> void:
                        rotation_degrees.y += rotating_speed * delta
                    """);
        }

        // Test-only driver plugin (never part of the shipped addon).
        var driverDir = projectDir.resolve("addons/gdcc_test_driver");
        Files.createDirectories(driverDir);
        Files.writeString(driverDir.resolve("plugin.cfg"), DRIVER_MANIFEST);
        Files.writeString(driverDir.resolve("driver_plugin.gd"), DRIVER_PLUGIN);
        var passivePort = GodotProjectFixture.editorPort();
        config.addProperty("passive_port", passivePort);
        config.addProperty("mode", caseName);
        if (caseName.equals("dock_compile") || caseName.equals("publish_short_write")) {
            config.addProperty("version", TARGET.name());
            config.addProperty("minimum", TARGET.compatibilityMinimum);
        }
        config.addProperty("host", TargetPlatform.getNativePlatform().name());
        var platforms = new JsonArray();
        for (var platform : TargetPlatform.values()) {
            platforms.add(platform.name());
        }
        config.add("platforms", platforms);
        Files.writeString(projectDir.resolve("gd3_test_config.json"), config.toString());
        // `gdcc_enabled_at_boot=false` keeps the gdcc plugin disabled through editor startup
        // (runtime-enable cases); the driver remains enabled so it can flip it on later.
        var enableGdccAtBoot = !config.has("gdcc_enabled_at_boot")
                || config.get("gdcc_enabled_at_boot").getAsBoolean();
        prepareProjectSettings(projectDir, enableGdccAtBoot, platformCase, passivePort);

        var lspPort = config.has("lsp_port") ? config.get("lsp_port").getAsInt() : GodotProjectFixture.editorPort();
        // Cases driving real native builds inside the editor (the dock compile case) need a
        // much larger quit-after frame budget than interactive-speed cases; the 10-minute
        // process timeout stays the actual backstop.
        var quitAfter = config.has("quit_after") ? config.get("quit_after").getAsInt() : QUIT_AFTER_FRAMES;
        var output = runEditor(godotBinary, projectDir, caseDir, lspPort, quitAfter, caseName.equals("publish_short_write"));
        var summary = extractSummary(output);
        assertDriverStepsOk(caseName, summary, output);
        return output;
    }

    @AfterAll
    static void releaseCompiledAddon() {
        compiledAddon = null;
    }

    private static synchronized CompileResult compileAddonOnce() throws IOException {
        if (compiledAddon == null) {
            compiledAddon = EditorAddonProjectInstaller.compileClientLibrary(
                    addonBuildRoot.resolve("addon-build"), TargetPlatform.getNativePlatform(), TARGET);
        }
        return compiledAddon;
    }

    /// Class-metadata/erasure fixture: compiles `Gd3Phase7Subject` (plus a nested class) into a second
    /// GDExtension whose metadata `source_path` points at the subject file INSIDE this case's
    /// project copy — the provenance match the erasure admission requires can never come from
    /// the once-per-suite addon build (that one compiles from the original `src/`). The
    /// subject source lands on disk before the editor boots so the reconciler mirrors it like
    /// any project file.
    private static void installPhase7Fixture(Path projectDir, Path caseDir) throws IOException {
        var subjectSource = """
                class_name Gd3Phase7Subject
                extends Node
                
                class Inner extends RefCounted:
                    pass
                
                func outline_erased() -> void:
                    pass
                """;
        var subjectFile = projectDir.resolve("src/phase7_subject.gd3");
        Files.writeString(subjectFile, subjectSource);
        // Godot paths use '/' on every platform; the admission comparison normalizes both
        // sides, but baking the '/' form here keeps the metadata byte-identical to what
        // `ProjectSettings.globalize_path` reports.
        var subjectAbsolute = subjectFile.toAbsolutePath().normalize().toString().replace('\\', '/');
        var sources = new ArrayList<EditorAddonProjectInstaller.FixtureSource>();
        sources.add(new EditorAddonProjectInstaller.FixtureSource(
                "/src/phase7_subject.gd3", "res://src/phase7_subject.gd3", subjectAbsolute, subjectSource));
        var base = "Gd3Phase7Subject";
        for (var level : List.of("Mid", "Leaf")) {
            var name = "Gd3Phase7" + level;
            var path = "src/phase7_" + level.toLowerCase(Locale.ROOT) + ".gd3";
            var source = "class_name " + name + "\nextends " + base + "\n";
            if (level.equals("Leaf")) {
                source += "\nfunc pause() -> void:\n    await ready\n";
            }
            var file = projectDir.resolve(path);
            Files.writeString(file, source);
            sources.add(new EditorAddonProjectInstaller.FixtureSource("/" + path, "res://" + path,
                    file.toAbsolutePath().normalize().toString().replace('\\', '/'), source));
            base = name;
        }
        var result = EditorAddonProjectInstaller.compileFixtureLibrary(
                caseDir.resolve("fixture-build"), TargetPlatform.getNativePlatform(), TARGET,
                "gd3_phase7_fixture", "Gd3 Phase7 Fixture",
                sources);
        assertEquals(CompileResult.Outcome.SUCCESS, result.outcome(),
                () -> "phase7 fixture build failed: " + result.failureMessage()
                        + "\nbuild log:\n" + result.buildLog());
        // Installed MANUALLY (not via installExtension): the fixture keeps `reloadable = true`
        // because the decision-flip steps exercise real `unload_extension`/`load_extension`
        // cycles. The forced `reloadable = false` rewrite exists to protect the addon's
        // ScriptLanguageExtension instance (the ScriptServer raw-pointer hazard); the fixture
        // registers plain data classes only, so the rule does not apply to it.
        var extensionDir = projectDir.resolve("addons/gdcc_phase7_fixture");
        var binDir = extensionDir.resolve("bin");
        Files.createDirectories(binDir);
        Path fixtureLibrary = null;
        for (var artifact : result.artifacts()) {
            var target = binDir.resolve(artifact.getFileName().toString());
            Files.copy(artifact, target, StandardCopyOption.REPLACE_EXISTING);
            if (EditorAddonProjectInstaller.isDynamicLibrary(target.getFileName().toString())) {
                fixtureLibrary = target;
            }
        }
        assertNotNull(fixtureLibrary, "fixture build produced no loadable library");
        Files.writeString(
                extensionDir.resolve("gdcc_phase7_fixture.gdextension"),
                GdextensionMetadataFile.render(
                        "res://addons/gdcc_phase7_fixture/bin/" + fixtureLibrary.getFileName(),
                        COptimizationLevel.DEBUG, TargetPlatform.getNativePlatform(), TARGET),
                StandardCharsets.UTF_8);
        // The addon install already wrote `.godot/extension_list.cfg` with only its own entry;
        // rewrite it to load BOTH extensions.
        var extensionList = projectDir.resolve(".godot").resolve("extension_list.cfg");
        Files.writeString(extensionList, """
                res://addons/gdcc/gdcc_for_editor.gdextension
                res://addons/gdcc_phase7_fixture/gdcc_phase7_fixture.gdextension
                """, StandardCharsets.UTF_8);
    }

    /// Only platform cases pin a target at startup. The dock exercises AUTO before any override.
    /// Keep gdcc first so load order matches real usage; `enableGdcc=false` keeps only the driver.
    private static void prepareProjectSettings(Path projectDir, boolean enableGdcc, boolean selectBuildTarget, int passivePort) throws IOException {
        var projectFile = projectDir.resolve("project.godot");
        var content = Files.readString(projectFile);
        var anchor = "enabled=PackedStringArray(\"res://addons/gdcc/plugin.cfg\")";
        if (!content.contains(anchor)) {
            throw new IllegalStateException("project.godot enabled-plugins anchor not found:\n" + content);
        }
        // Each case owns its endpoint and launch hook; never bootstrap the source project's
        // relative jar command before the driver installs those settings.
        content = content.replaceAll("(?m)^compilation_server/launch_command=.*$", "compilation_server/launch_command=\"\"");
        content = content.replaceAll("(?m)^compilation_server/(port|host)=.*\\R?", "")
                .replace("[gdcc]", "[gdcc]\ncompilation_server/host=\"127.0.0.1\"\ncompilation_server/port=" + passivePort);
        // Build cases start from defaults, independent of choices saved in the source project.
        content = content.replaceAll("(?m)^build/(optimization_level|strict_mode|c_compiler_kind|target_platform|godot_version|web_coro_stack_kib|web_coro_asyncify_kib)=.*\\R?", "");
        if (selectBuildTarget) {
            content = content.replace("[gdcc]", "[gdcc]\nbuild/godot_version=\"" + TARGET.version + "\"");
        }
        Files.writeString(projectFile, content.replace(anchor,
                enableGdcc
                        ? "enabled=PackedStringArray(\"res://addons/gdcc/plugin.cfg\", "
                          + "\"res://addons/gdcc_test_driver/plugin.cfg\")"
                        : "enabled=PackedStringArray(\"res://addons/gdcc_test_driver/plugin.cfg\")"));
    }

    /// Runs `godot --headless --editor --path <copy> [--lsp-port <P>] --quit-after <N>` and
    /// returns the combined output. The CLI LSP port override (engine-supported, takes priority
    /// over EditorSettings) pins the server's listen port before any plugin code runs — setting
    /// `remote_port` from the driver would race the server's post-editor-ready start.
    /// Config directories are redirected into the case dir so the editor's settings writes
    /// (use_thread, layout state) never touch the real user profile.
    private static String runEditor(Path godotBinary, Path projectDir, Path caseDir, int lspPort,
                                    int quitAfterFrames, boolean injectShortWrite)
            throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(
                godotBinary.toString(),
                "--headless",
                "--editor",
                "--path", projectDir.toAbsolutePath().toString()));
        command.add("--lsp-port");
        command.add(String.valueOf(lspPort));
        command.add("--quit-after");
        command.add(String.valueOf(quitAfterFrames));
        if (injectShortWrite) {
            // Let the isolated editor observe a short write instead of dying on SIGXFSZ.
            command.addAll(0, List.of("/usr/bin/env", "--ignore-signal=XFSZ"));
        }
        var processBuilder = new ProcessBuilder(command).directory(projectDir.toFile());
        GodotProjectFixture.isolateUser(processBuilder, caseDir.resolve("config-home"));
        var process = processBuilder.start();
        var stdout = new StringBuffer();
        var stderr = new StringBuffer();
        var stdoutReader = startLineReader(process.getInputStream(), stdout);
        var stderrReader = startLineReader(process.getErrorStream(), stderr);
        try {
            if (!GodotProjectFixture.waitForEditor(process, Duration.ofMinutes(PROCESS_TIMEOUT_MINUTES))) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                stdoutReader.join(5_000);
                stderrReader.join(5_000);
                throw new AssertionError("Editor driver timed out; output so far:\n"
                        + stdout + "\n--- stderr ---\n" + stderr);
            }
        } catch (InterruptedException exception) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw exception;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
        stdoutReader.join(5_000);
        stderrReader.join(5_000);
        var output = stdout + "\n--- stderr ---\n" + stderr;
        if (process.exitValue() != 0) {
            throw new AssertionError("Editor driver exited with code " + process.exitValue()
                    + "; output:\n" + output);
        }
        return output;
    }

    private static Thread startLineReader(InputStream stream, StringBuffer output) {
        return Thread.ofVirtual().name("gdcc-editor-language-driver-", 0).start(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            } catch (IOException exception) {
                output.append("[stream read failed: ").append(exception.getMessage()).append("]\n");
            }
        });
    }

    private static JsonObject extractSummary(String output) {
        for (var line : output.split("\n")) {
            var markerIndex = line.indexOf(RESULT_MARKER);
            if (markerIndex >= 0) {
                return JsonParser.parseString(line.substring(markerIndex + RESULT_MARKER.length()).trim())
                        .getAsJsonObject();
            }
        }
        throw new AssertionError(RESULT_MARKER.trim() + " marker not found in editor output:\n" + output);
    }

    private static void assertDriverStepsOk(String caseName, JsonObject summary, String output) {
        var steps = summary.getAsJsonArray("steps");
        var actualNames = new ArrayList<String>();
        for (var step : steps) {
            actualNames.add(step.getAsJsonObject().get("step").getAsString());
        }
        assertEquals(EXPECTED_STEPS.get(caseName), actualNames,
                () -> "driver stopped early or reordered steps; output:\n" + output);
        for (var step : steps) {
            var stepObject = step.getAsJsonObject();
            assertTrue(stepObject.get("ok").getAsBoolean(),
                    () -> "driver step failed: " + stepObject + "\nfull output:\n" + output);
        }
    }

}
