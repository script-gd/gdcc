# Test Suite Guide

## Overview

The `test_suite` package provides a resource-driven end-to-end test harness for GDScript frontend and native build
validation.

Its current entry point is `gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunner`, which:

1. Recursively scans bundled test-case scripts under `unit_test/script`.
2. Parses and lowers each script through the frontend.
3. Builds the lowered module into a native GDExtension library.
4. Launches Godot through `GodotGdextensionTestRunner`.
5. Executes the paired validation script under `unit_test/validation`.

This suite is intended to verify the whole chain instead of one isolated compiler stage, but not what each test file
specifically does.

## Directory Layout

The suite content lives under `src/test/test_suite` and is exposed to the test runtime as test resources.

Current layout:

```text
src/test/test_suite/
└── unit_test/
    ├── script/
    │   └── ...
    └── validation/
        └── ...
```

Rules:

- `unit_test/script` contains the source GDScript files to compile.
- `unit_test/validation` contains the Godot-side validation scripts.
- Each compiled script must have a validation script with the same relative path.
- Resource discovery is recursive, so nested directories are allowed and encouraged for grouping.

- `GdScriptUnitTestCompileRunnerTest.EXPECTED_SCRIPT_PATHS` must be updated whenever a resource
  pair is added or removed, so accidental fixture drift is caught before runtime execution.

Example pair:

```text
src/test/test_suite/unit_test/script/smoke/basic_arithmetic.gd
src/test/test_suite/unit_test/validation/smoke/basic_arithmetic.gd
```

Container-literal e2e pairs live under `collection/` (generic/typed roundtrip, evaluation order,
typed boundaries, nested/untyped reads, `for-in` over literals). They exercise
`construct_container_literal` through the full compile/link/run path; keep validation semantic
(size/subscript/order), not generated-C text matching. Prefer Variant/typed-boundary unpack over
`int(...)` when the slot is already `int` or generic `Variant`; keep cast constructors only for
real folds such as `float -> int`.

Annotation e2e pairs live under `annotation/` (export-variant hint metadata, bare `@export`
Object-family hints, `@tool` frame-loop runtime anchor). Validation reads the engine-side
`get_property_list()` entries of the compiled target and asserts the registered
`type` / `hint` / `hint_string` / `class_name` / `usage`; the `@tool` editor-side frame-loop
suppression is not observable from this headless game-mode suite and stays anchored by
backend-focused codegen tests instead.

Enum e2e pairs live under `enum/` (anonymous member evaluation, named/cross-class member
access, group-as-Dictionary via subscript/`keys()`/roundtrip, `int` type erasure for
annotations/`is`/typed arrays, property initializers and parameter defaults, `match` constant
patterns, `export_hint.gd` for script-enum bare `@export` metadata). Keep compiled-script usage
inside the Step 1-8 support surface: no `values()`, missing-key reads, group mutation/read-only
expectations, StringName keys, or signal parameters. The export-hint case asserts the
engine-side `get_property_list()` entries (`PROPERTY_HINT_ENUM` + `capitalize(Name):value`
hint_string, explicit-variant and unexported controls) through the same property-metadata
conventions as the `annotation/` group. Rich Dictionary-shape assertions belong in the
validation script, which runs as ordinary Godot GDScript.

Parameter assignment pairs live under `parameter_assignment/`: `values.gd` checks rebinding
and value-type writes, `shared.gd` checks caller identity and shared mutations, and
`entry_points.gd` covers closures, defaults and suspension. Run them with
`--tests GdScriptUnitTestCompileRunnerTest.compilesAndValidatesParameterAssignmentScripts`.

Use fresh caller variables for each path: a direct call with an exactly typed target and
arguments, `target.call(...)`, and a direct call inside the compiled script. Check both
the result and the caller's value after the call. With `v: Vector2`, `target.change_x(v)`
uses `ptrcall`; `Variant` and untyped parameters use `call` even with direct syntax (see
[GDScript call paths](gdcc_c_backend.md#gdscript-calls-into-compiled-methods)).
Packed array mutations do not reach the caller through `ptrcall`, a known limitation.
The dynamic and internal calls must preserve sharing.

## How Discovery Works

`ResourceExtractor.listResourceFilesRecursively(...)` is used to enumerate all files under `unit_test/script`.

Important details:

- Returned paths are relative to the resource root.
- Path separators are normalized to `/`.
- Directories are not returned.
- Duplicate resource entries from multiple classpath roots are collapsed.
- The final list is sorted for deterministic execution order.

## Validation Script Contract

Validation scripts are ordinary Godot GDScript files executed inside an isolated project built from the `test_project`
template.

Before a validation script is installed into the test project, the runner replaces two placeholders:

- `__UNIT_TEST_TARGET_NODE_NAME__`
    - Replaced with the scene node name of the compiled runtime class instance.
- `__UNIT_TEST_PASS_MARKER__`
    - Replaced with a unique success marker derived from the test-case resource path.

Each validation script should:

1. Find the compiled target node by name.
2. Call one or more methods on the compiled class.
3. Print the injected pass marker when validation succeeds.
4. Use `push_error(...)` when validation fails.

Minimal example:

```gdscript
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    if int(target.call("compute")) == 10:
        print("__UNIT_TEST_PASS_MARKER__")
    else:
        push_error("Validation failed.")
```

### Optional Runner Output Directives

Some end-to-end contracts need to assert that Godot rejects a call or property assignment at the
ABI boundary. Those cases still belong in `test_suite`, but the success condition is not just
"print the pass marker at the end" because the validation script intentionally stops at the failing
operation.

Validation templates may therefore declare runner-side output assertions with header comments:

- `# gdcc-test: output_contains=<substring>`
- `# gdcc-test: output_not_contains=<substring>`
- `# gdcc-test: output_contains_any=<substring A> || <substring B> || ...`

Important details:

- These directive lines are stripped before the validation script is copied into the Godot test project.
- The ordinary `__UNIT_TEST_PASS_MARKER__` contract still applies.
- For negative boundary tests, print the pass marker immediately before the intentionally failing call or assignment,
  then let the runner assert the emitted failure signal and the absence of an unreachable marker.

Example:

```gdscript
# gdcc-test: output_contains=Cannot convert argument 2 from PackedInt32Array to int.
# gdcc-test: output_not_contains=Reached after bad call.
extends Node

func _ready() -> void:
    var target = get_parent().get_node_or_null("__UNIT_TEST_TARGET_NODE_NAME__")
    if target == null:
        push_error("Target node missing.")
        return

    var payload := PackedInt32Array()
    payload.push_back(7)

    print("__UNIT_TEST_PASS_MARKER__")
    target.call("accept_int", payload)
    print("Reached after bad call.")
```

## Godot Project Preparation Contract

`GodotGdextensionTestRunner` rewrites the shared Godot test project before each runtime case:

- Native artifacts are copied into `bin/`.
- `GDExtensionTest.gdextension` declares `entry_symbol = "gdextension_entry"`, `reloadable = true`, the target's
  `compatibility_minimum` (see below), and the current platform library keys.
- `.godot/extension_list.cfg` is written with `res://GDExtensionTest.gdextension`.
- `main.tscn` is regenerated with the compiled target node and the validation script node.

The extension-list file is intentional. A plain runtime launch such as `godot --upwards main.tscn --headless` loads
GDExtension entries from `.godot/extension_list.cfg`; it does not perform the editor filesystem scan that discovers
`.gdextension` files. Editor/import runs can generate the file, but the test runner must not depend on an editor cache.

`GdScriptUnitTestCompileRunner` checks the descriptor's minimum version before launch. For each run:

1. Godot must reach `root.gd` shutdown and print `Test stop.`.
2. Combined Godot output must contain the injected `UNIT_TEST_PASS::<resource path>` marker.
3. Any `# gdcc-test:` output directives are checked after the pass marker contract; directives do not replace the
   marker.
4. Combined output must not contain `already has member`. The runner reports `skipping registration of` warnings with
   the script path.

The fixture runner uses `runWithCompleteOutput` to drain both stdout and stderr before
checking diagnostics. The ordinary `GodotGdextensionTestRunner.run` may return as soon
as it sees `Test stop.`, before the process exits.

The runner implements `AutoCloseable`. Callers that delete a temporary project immediately
after a run must use try-with-resources: `close()` terminates any remaining owned Godot
process and waits for process and output-reader termination before directory cleanup.
This explicit teardown does not change the ordinary stop-signal fast-return behavior.

`GdScriptUnitTestCompileRunner` uses the default runner options unless a test passes explicit
`GodotGdextensionTestRunner.RunOptions`: headless mode, `--quit-after 10`, and no resource-level quit-frame directive.
Tests that need a larger runtime budget should call
`GodotGdextensionTestRunner.defaultRunOptions(...).withQuitAfterFrames(...)` from Java instead of adding fixture-side
directives.

## Runtime and Build Prerequisites

This suite depends on the same external tools as the existing end-to-end native integration tests.

Required:

- `GODOT_BIN` must point to a runnable Godot binary compatible with the selected target.
- The main script factories and general native engine tests select bundled JustClang
  on supported hosts. A missing bundled compiler or a failed build is an error,
  not a fallback to Zig. On Linux RISC-V, where JustClang has no target mapping,
  these tests use Zig and skip if it is unavailable.
- The host-selection test checks compiler dispatch, not native builds on all seven
  hosts. Windows ARM64 retains the test suite's Zig dispatch, **not** working native
  extension support: the vendored minicoro AArch64 assembly uses ELF directives
  rejected by the COFF assembler, including with Zig. See the
  [JustClang target limitations](module_impl/backend/justclang_compiler_implementation.md).
- Backend-specific cases retain their original prerequisites. For example, the TinyCC
  script subset needs a native bundle, and the Zig PCH and Zig reload tests need Zig.

A missing engine skips the runtime tests by assumption, except where an explicit gate
such as `GDCC_REQUIRE_WEB_TESTS=1` requires them to run.

Gradle's `test` and `benchmark` tasks share native compiler caches and runtime headers across
cases by default. They use absolute paths under the repository root:

- `GDCC_SHARED_C_COMPILER_CACHE` defaults to `tmp/test/shared-compiler-cache`.
- `GDCC_SHARED_INCLUDE` defaults to `tmp/test/shared-include`. The
  [build system](module_impl/backend/backend_build_system_implementation.md) adds a subdirectory per target.

Set either variable before starting Gradle to override its directory. Unset or blank values use
the defaults above. If a chosen directory cannot be created, the backend uses its normal fallback.

## Godot targets and engines

**Godot 4.8.0 is the current development target.** CI runs only Godot 4.8 and sets
`GDCC_TEST_GODOT_TARGET=4.8.0`. Run the 4.5.1 compatibility checks locally as needed.

`GODOT_BIN` selects the engine. `GDCC_TEST_GODOT_TARGET` selects the API for engine
tests, including the script runner and Web exports, and for benchmarks. If unset,
it defaults to `4.8.0`; `4.8` is an alias
for `4.8.0`. The script runner checks the engine against `compatibility_minimum`.
This variable does not change the CLI default or tests that explicitly select an API.

| API target | Engine | Minimum | What to verify                                                                                                                |
|------------|--------|---------|-------------------------------------------------------------------------------------------------------------------------------|
| `4.8.0`    | 4.8    | `4.8`   | Development and CI: all script fixtures plus `Godot48TargetEngineTest` for new APIs, overrides, reload and language semantics |
| `4.5.1`    | 4.5.2  | `4.5`   | Local legacy compatibility: engine and script tests                                                                           |
| `4.5.1`    | 4.8    | `4.5`   | Local compatibility of older builds with a newer engine, including method registration and hot reload                         |

`Godot48TargetEngineTest` explicitly builds for 4.8.0 and skips older engines.
It checks the [shared language semantics](module_impl/backend/multi_godot_target_implementation.md#5-语言语义与验证)
for `char` and packed array writes.

## Web export acceptance

`GodotWebExportIntegrationTest` runs in a separate Linux x86-64 CI job using Godot 4.8
and the runner's Chrome. The job caches the four official Web template ZIPs, not test results.
To reproduce it, set `GODOT_BIN` and `GDCC_WEB_BROWSER` to the editor and Chrome or
Chromium executables. Put the four ZIPs under `tmp/wasm-templates/4.8.stable/` as described
in [Web test templates](module_impl/backend/wasm_target_implementation.md#61-浏览器环境).
For a local legacy check, use Godot 4.5.2 with its own `4.5.2.stable/` templates and
change the target below to `4.5.1`. Run from the repository root:

```bash
export GRADLE_OPTS="-Dorg.gradle.caching=false"
export GDCC_TEST_GODOT_TARGET=4.8.0
script/run-gradle-targeted-tests.sh -g cleanTest
GDCC_REQUIRE_WEB_TESTS=1 script/run-gradle-targeted-tests.sh --tests GodotWebExportIntegrationTest
```

Check the XML timestamp, engine version, and all four methods with zero skips.
`GDCC_REQUIRE_WEB_TESTS=1` makes missing prerequisites fail instead of skipping.
The suite loads original Debug and Release exports first, then measures coroutine
memory in separate pages. The 256-local case is a separate project. Local acceptance
used Linux x86-64 and Chromium 147; the test does not pin the browser version.

## Running the Suite

The current JUnit entry is:

- `gd.script.gdcc.test_suite.GdScriptUnitTestCompileRunnerTest`

That test uses a JUnit `@TestFactory` to generate one dynamic test per discovered
`unit_test/script` resource path, so each Java-side test execution covers exactly one
source script and its paired validation script.

Gradle does not track either environment variable as a test input. When switching
engines or targets, clear the test results with `cleanTest`, not a full `clean`.
For example, with `GODOT_BIN` set to a 4.8 executable:

```bash
script/run-gradle-targeted-tests.sh -g cleanTest
GDCC_TEST_GODOT_TARGET=4.8.0 script/run-gradle-targeted-tests.sh \
  --tests GdScriptUnitTestCompileRunnerTest,Godot48TargetEngineTest
```

For a quick check of any row, use `--tests GdScriptUnitTestCompileRunnerTest.compilesAndValidatesSmokeScripts`
with the corresponding engine and API target. On Windows, the fixture entry point is:

```powershell
.\script\run-gradle-targeted-tests.ps1 -Tests GdScriptUnitTestCompileRunnerTest
```

During normal development, prefer targeted execution instead of running the full test suite.
When one generated case fails, JUnit reports the failing resource path directly.

Timing output is disabled by default so CI logs stay focused. Set `GDCC_TEST_TIMING=1`
when profiling the suite; accepted enabled values are `1`, `true`, `yes`, and `on`.

### Parallel execution and isolation

`@EngineTest` opts the engine integration classes and script factories into one JUnit
pool. The Gradle `test` task uses one test JVM. Parallelism and maximum pool size
default to **8** locally. GitHub Actions sets both to **2** per runner, including
the editor-addon and Web export jobs. Blocking calls cannot create extra test lanes.
Methods, parameterized invocations and dynamic tests share this limit across classes.
Tests without a concurrency opt-in retain the `same_thread` defaults. Existing `--tests`
filters and the `editor_addon` and `throughput` tag gates are unchanged.

Gradle sets `gdcc.justclang.processes` to the same limit at test JVM startup, before
any test can initialize the shared, grow-only JustClang pool. The engine extension
also requests this limit before each engine class. All lanes share one compiler
pool. This is a test-host setting, not an override for separately launched CLI or
editor services. Hot reload still allows at most four live editors at a time.
Run with `-PengineParallelism=1` in a fresh test JVM for serial tests and in-process
JustClang. Accepted values are 1 through 8. On Linux, pass Gradle properties through
the environment when using the targeted helper, for example:

```bash
ORG_GRADLE_PROJECT_engineParallelism=1 script/run-gradle-targeted-tests.sh \
  --tests GdScriptUnitTestCompileRunnerTest
ORG_GRADLE_PROJECT_includeEditorAddonTest=true script/run-gradle-targeted-tests.sh \
  --tests EditorAddonScriptLanguageEngineTest
```

Each script invocation owns its compiler frontend, build directory, project copy and
Godot user directories. Only template inputs are read from `test_project`; generated
libraries, scenes and import caches there are not inputs. Scenarios sharing a compiled
fixture install it in separate projects. Keep mutable state out of shared fields,
close runners before removing projects, and never edit shared headers during a build.
Embedded CLI publishing uses a command instance without changing the process-wide
log format. Tests that temporarily replace the console streams run in isolation.

For overlap measurements, `-PengineTestTiming=true` logs `[engine-test]` followed by
the start and end time in epoch milliseconds, class and test name for every selected
leaf test. Include startup and class fixtures separately when measuring wall time.

## Adding a New Test Case

To add a new end-to-end unit case:

1. Create a source script under `src/test/test_suite/unit_test/script`.
2. Create a validation script under `src/test/test_suite/unit_test/validation` using the same relative path.
3. Make the compiled script class inherit from `Node`.
4. Keep the source script within currently supported frontend behavior.
5. Make the validation script print `__UNIT_TEST_PASS_MARKER__` only on success.
6. Use `push_error(...)` for failure paths so Godot output remains diagnosable.
7. If the case intentionally expects a runtime ABI rejection, add `# gdcc-test:` directives and print the pass marker
   immediately before the guarded bad call or property set.
8. Keep frontend compile-fail declaration diagnostics, including bad engine virtual override signatures, in focused
   frontend tests instead of this suite.

### Engine Virtual Observation Cases

When the behavior under test is engine-driven virtual dispatch such as `_ready`, `_process`, or `_physics_process`:

- Let the validation script observe state published by the compiled target instead of calling a helper that simulates
  the virtual itself.
- `_process` / `_physics_process` cases may wait for a few `process_frame` / `physics_frame` ticks before checking the
  observed counters.
- If a physics-frame case needs more runtime than the default `--quit-after 10`, set a per-test Java `RunOptions`
  override instead of increasing the runner default for every Godot test.
- Do not call `set_process(true)` or `set_physics_process(true)` in either the compiled script or the validation script
  unless the toggle itself is the behavior under test.
- These resource cases are positive runtime anchors only; wrong override signatures must stay in frontend-focused tests
  because they are expected to fail before build/run.

Why `extends Node` is mandatory:

- `GdScriptUnitTestCompileRunner` installs the compiled runtime class as a scene node through
  `GodotGdextensionTestRunner.SceneNodeSpec`.
- If the compiled class does not inherit from `Node`, Godot cannot instantiate it into the scene tree and will create a
  placeholder node instead.
- Once that happens, the validation script will observe a generic placeholder `Node` and all target-method calls become
  invalid, which hides the real behavior under test.

Recommended conventions:

- Use small, focused cases.
- Group cases by topic using directories such as `smoke`, `control_flow`, `variant`, `constructor`, and so on.
- Keep one behavior contract per case when possible.
- Avoid mixing multiple unrelated features into one script.

## Design Intent

This suite is intentionally resource-driven instead of hardcoding every case in Java test code.

That design keeps:

- test-case authoring close to actual GDScript,
- validation logic close to actual Godot runtime behavior,
- the Java-side runner focused on orchestration rather than embedding many inline scripts.

When extending the suite, prefer adding new resource pairs first. Only change the Java runner when the suite contract
itself needs to evolve.
