# GDCC Runtime Library

`CProjectBuilder` combines the shared runtime in `src/main/c/codegen/include_common/gdcc/`
with the bindings for the selected Godot API. See the [build system](module_impl/backend/backend_build_system_implementation.md)
for the source layout and include paths.

## Runtime Layout

### `godot/**`

The `godot` subtree contains generated bindings for the selected Godot target (4.5.1 or 4.8.0). Files in this subtree
use public `godot_*` wrapper names, but the implementation is owned by GDCC.

- `gdextension/gdextension_interface.h`: the upstream GDExtension C ABI header used as the
  interface typedef source.
- `godot_macros.h`: shared export, visibility and static-assert macros.
- `godot_global_enums.h` and `godot_global_constants.h`: generated global enum and constant
  declarations from `extension_api.json`.
- `godot_builtin_sizes.h`, `godot_builtin_layout.h` and `godot_builtin_types.h`: generated
  built-in type sizes, member offsets and public C types for desktop `float_64` and Web
  `float_32`. Select the pointer layout at compile time; both use single-precision `real_t`.
- `godot_native_structures.h`: generated native structure declarations required by the ABI.
- `godot_abi.h`: the ABI aggregation header. It includes the files above and publishes opaque
  `godot_<EngineClass>` typedefs for engine object pointers.
- `godot_interface.h` / `godot_interface.c`: generated wrappers around Godot interface functions.
  `godot_initialize_interface(...)` eagerly resolves the shared interface pointer table through
  Godot's `get_proc_address` callback before any runtime wrapper is used.
- `godot_builtin.h` / `godot_builtin.c`: generated built-in wrappers. This includes Variant
  conversion helpers, built-in constructors/destructors, member accessors, methods, operators,
  indexed accessors, keyed accessors and String codec conveniences.
- `godot_utility.h` / `godot_utility.c`: generated wrappers for Godot global utility functions.
- `godot_fixed_binding.h` / `godot_fixed_binding.c`: generated fixed wrappers that GDCC needs
  even though they are not emitted by the generic built-in or utility generators.
- `godot_binding.h` / `godot_binding.c`: the public runtime aggregation pair. The header includes
  all generated Godot binding headers; the source includes the corresponding generated `.c` files.
  It is the only `godot/**` file added to compiler inputs. The `gdcc/**` runtime sources
  depend on the target (see §Compile wiring).

### `gdcc/**`

The `gdcc` subtree contains handwritten backend helpers that sit above the generated Godot binding
support. These files may call `godot_*` wrappers, but their public GDCC-owned helpers should keep a
`gdcc_*`, `GDCC_*`, `GD_*`, `_GD*`, `likely` or similarly local name unless they intentionally
extend the runtime-provided `godot_*` surface.

- `gdcc_likely.h`: portable `likely(...)` / `unlikely(...)` branch prediction macros.
- `gdcc_string.h`: static `godot_String` registry and `GD_STATIC_S(...)` helper used by generated
  registration code. See §Static String/StringName Registry.
- `gdcc_string_name.h`: static `godot_StringName` registry plus `GD_STATIC_SN(...)` and
  `GD_STATIC_SN_HASH(...)` helpers. See §Static String/StringName Registry.
- `gdcc_bind.h`: property metadata helpers and the `GDCC_DEFINE_ENGINE_METHOD_BIND_ACCESSOR(...)`
  macro used by generated exact-engine method-bind accessors.
- `gdcc_call.h`: convenience Variant packers and `GD_OBJECT_CALL*` helpers for dynamic object calls.
- `gdcc_operator.h`: backend-owned operator support such as division/shift guards, integer power
  and object identity comparison.
- `gdcc_intrinsic.h`: umbrella header that includes `gdcc/intrinsic/*` split implementations. It owns
  wrapper-only inbound materialization helpers (`call_arg_materialize.h`) for accepted Variant payloads
  whose runtime type differs from published method metadata, plus compiler-only for-iterator runtime
  storage helpers:
  - `intrinsic/for_range_iter.h`: `gdcc_for_range_iter` POD storage; `from_bounds` / `should_continue` /
    `next` / `get`. Zero step is empty (no diagnostic), matching Godot 4.5.1 optimized range loop.
  - `intrinsic/for_float_iter.h`: POD FLOAT shorthand (`current < end`, step `+1.0`).
  - `intrinsic/for_variant_iter.h`: generic `Variant::iter_*` protocol state.
  - `intrinsic/for_string_iter.h`: String index iteration (`substr(index, 1)`).
  - `intrinsic/for_array_iter.h`: shared Array handle + cached size; `get` uses
    `godot_array_operator_index_const(&source, index)` + Variant copy (no raw base-pointer cache;
    Array is reference-semantic and may reallocate on resize).
  - `intrinsic/for_dictionary_iter.h`: heap-shared keys box (`Dictionary_keys()` snapshot + non-atomic
    refcount) + cached contiguous key `Variant*` base; `next`/`copy` only bump refcount; last
    `destroy` frees the box. For-iter locals are single-threaded. **Semantic divergence**: Godot VM
    uses a live cursor that invalidates on mutation during iteration; this snapshot approach is a
    deliberate safer divergence — mutations to the dictionary after the snapshot do not affect the
    iteration sequence.
  - `intrinsic/for_packed_array_iter.h`: per-family Packed*Array iterator structs (no kind union).
    Each family state holds a Variant holder COPY of the source (shared identity) + current index —
    live iteration: `should_continue` re-evaluates live size every step (appends during iteration are
    visited), `get` bounds-checks against live size and resolves the element via `operator_index_const`
    on each access (no cached size, no cached typed base pointer).
  - these helpers are GDCC-owned runtime support and must keep the `gdcc_*` namespace instead of
    pretending to be generated `godot_*` wrappers
- `gdcc_packed_ref.h`: the Packed*Array Variant-backed storage helpers (included by `gdcc_helper.h`
  before `gdcc_intrinsic.h`). It owns the per-family cached `GDExtensionVariantGetInternalPtrFunc`
  getters (`gdcc_packed_ref_init()`, fail-fast when unavailable), the internal-pointer accessor
  `gdcc_packed_<slug>_internal_ptr`, Variant holder copy/destroy aliases, the `gdcc_packed_ref_is`
  exact family check, and the whitelisted struct<->Variant boundary helpers (`new_empty`, `wrap_temp`,
  `variant_from_struct` / `struct_from_variant` for the ptrcall ABI boundary, `new_copy`,
  `new_from_array`). Generated code must route every packed struct boundary through these named
  helpers; direct `godot_new_Packed*Array_with_*` / `godot_new_Variant_with_Packed*Array` / bare
  `godot_new_Packed*()` calls outside this header are banned (see `gdcc_c_backend.md`
  "Packed*Array Variant-backed Storage").
- `gdcc_helper.h`: the aggregate helper header included by generated entry code. It provides
  runtime error printing, Object property get/set helpers, RefCounted ownership helpers, GDCC
  wrapper pointer conversion helpers, compatibility constructors, UTF-8 formatting helpers,
  Variant type guards, GDScript `is` type-test helpers, Variant writeback classification
  (`gdcc_variant_requires_writeback`: all 10 packed kinds explicitly `false`, unlisted future kinds
  keep the frozen default-`true` answer — matrix owned by `gdcc_type_system.md`) and
  `godot_Variant_call(...)`. It also pulls in sibling headers such as `gdcc_callable.h` and,
  immediately after the `GDCC_PRINT_RUNTIME_ERROR` macro definition, `gdscript_builtins.h`.
- `gdscript_builtins.h`: GDScript language-level builtins (header-only, `static inline`). These
  back language constructs registered by the GDScript module rather than the GDExtension API, so
  no generated `godot_*` wrapper exists for them. Currently provides:
  - `gdcc_assert_failed(message_or_null, func, file, line)`: reports a failed user-level `assert`
    through the shared `GDCC_PRINT_RUNTIME_ERROR` channel (`NULL` message falls back to a fixed
    "Assertion failed." text; otherwise the String message is converted to UTF-8 and prefixed).
    The caller owns the default-return edge; the helper only reports.
  - `gdcc_len(value)`: Godot 4.5 `len()` semantics — dynamic Variant dispatch to the matching
    per-type helper; packed kinds forward the internal value pointer directly (no payload copy),
    other payload kinds unpack a temporary copy and destroy it. The
    per-type helpers `gdcc_len_string` / `gdcc_len_string_name` / `gdcc_len_array` /
    `gdcc_len_dictionary` / `gdcc_len_packed_*_array` take the concrete payload pointer and may be
    called directly by the intrinsic channel when the argument type is statically known. Any other
    Variant type prints a runtime error and returns `0`.
  - `gdcc_char(code)`: delegates unsigned 32-bit values to `String.chr` on both targets.
    See [language functions](module_impl/backend/gdscript_language_functions_implementation.md#2-共享语言语义)
    for the replacement rules.
  - `gdcc_ord(value)`: Godot 4.5 `ord()` semantics — requires a string of exactly one character
    (otherwise prints a runtime error and returns `0`) and returns its Unicode code point via
    `String.unicode_at(0)`.
  - `gdcc_range(argv, argc)`: Godot 4.5 `range()` semantics — builds an unparameterized Array of
    int elements; 1 argument is `[0, count)`, 2 arguments `[from, to)` step 1, 3 arguments
    `from`/`to`/`step` with direction-aware emptiness (positive step with `from >= to` or negative
    step with `from <= to` yields empty) and ceiling-division sizing. Following Godot's
    `can_convert_strict(INT)` validation, INT/BOOL/FLOAT payloads are accepted and converted;
    arity outside 1..3, any other argument type, `step == 0`, or an element count above INT32_MAX
    prints a runtime error and returns an empty Array (arity is normally gated by the frontend;
    the helper re-checks defensively). Overflow hardening beyond the engine reference: the element
    count is computed on the unsigned distance/stride and the fill loop iterates by index without
    incrementing past the final element, so INT64_MIN/INT64_MAX extremes cannot wrap the signed
    arithmetic into an infinite loop. The returned Array is OWNED by the caller.
  - `gdcc_is_instance_of_global(value, type)`: global `is_instance_of()` — v1 supports only the
    `TYPE_*` integer-enum form of `type` (compared against `value`'s Variant type; out-of-range
    enum values print a runtime error and return `false`); class/script Object type arguments
    print a runtime error and return `false` (class-value representation is not designed yet).
    Hard boundary: the `x is T`
    expression uses the separate `gdcc_is_instance_of_object_*` helper family and never this one.
  - `load`/`preload` deliberately have **no** `gdcc_*` helper: frontend lowering rewrites both to
    the `load_static "@GlobalScope" "ResourceLoader"` + `call_method "load"` instruction pair, so
    the existing singleton getter binding and the exact engine method dispatch (with backend
    default-argument materialization) carry them. A `call_global "load"` reaching the backend
    fails fast as malformed IR.
- `gdcc_callable.h`: custom Callables for `construct_standalone_callable` and
  `construct_lambda`, in two dispatch modes decided by `gdcc_hrx_get_mode()` at call time
  (§HRX Hot-Reload Thunk Runtime below):
  - **DIRECT mode** (non-editor processes, and pure-C fixtures that never initialize HRX):
    the legacy behavior, observably unchanged. Owns `gdcc_new_standalone_callable`
    (growable heap intern table of `gdcc_standalone_callable_spec` — an alias of
    `gdcc_hrx_standalone_payload` so both modes share one `call` implementation —
    one `godot_mem_alloc` per unique `(kind, owner, name)`, `ClassDB.class_call_static`
    forwarding, `gdcc_standalone_callable_registry_destroy_all()` on unload) and
    `gdcc_new_lambda_callable(userdata, object_id, call/is_valid/free/argc, hrx_identity)`.
  - **HRX ACTIVE mode** (editor processes with executable memory): both entries delegate to
    `gdcc_hrx_create_lambda` / `gdcc_hrx_create_standalone`; Callables carry heap-resident
    thunks and standalone interning moves into the hub — the legacy registry above then
    stays empty, so its `destroy_all` remains a safe no-op and the two never own the same
    spec. The trailing `hrx_identity` argument (a module-catalog `gdcc_hrx_identity` struct)
    is consumed only in this mode; standalone specs always have `destroy_fn == NULL` because
    their fixed-ABI payload is released unconditionally as shell metadata.
  - **HRX UNAVAILABLE mode** (editor processes where executable memory probing failed):
    creation is refused fail-closed (invalid Callable + one-time error), never a fallback to
    the direct path; the caller's capture block is consumed with its `free_func`, mirroring
    the "failed creation drops the last reference" semantics.
  Lambda `object_id` is supplied by the caller from a cached fat-pointer `instance_id`
  when the lambda captures `self`; otherwise it is `0`. The helper never recovers an ID
  from a raw object pointer. Hash/equal stay Godot's default (`call_func` + userdata
  pointer identity; in HRX mode the shared `(thunk, spec)` pair preserves that semantics
  for interned standalones). The includer must declare `class_library` first.
- `gdcc_hrx.h` / `gdcc_hrx.c`: hot-reload exchange (HRX) runtime — heap-resident thunk
  machinery for custom Callables (§HRX Hot-Reload Thunk Runtime). Not header-only: a real
  translation unit added to native compiler inputs.
  - Object **values** in generated code are per-type fat pointers (`gdcc_<Type>_fat_ptr` from
    module `object_fat_ptr_types.h`); `gdcc_helper.h` owns the shared raw/ID query and lifecycle
    surface used by those helpers.
  - Query helpers such as `gdcc_object_live_ptr`, `gdcc_object_is_null_raw_and_id`, and
    `gdcc_object_id_is_ref_counted` are annotated `GDCC_PURE` / `GDCC_CONST` where safe.
  - Lifecycle helpers (`own_object` / `release_object` / `try_*`) take validated live raw pointers
    (plus cached `instance_id` for `try_*`), mutate ownership / ObjectDB state, and are never pure.
  - GDScript `is` / LIR `is_instance_of` helpers (null/freed → **false**; do **not** reuse
    `gdcc_check_variant_type_object`, which accepts null for unpack):
    - `gdcc_is_instance_of_object_{raw_and_id,variant}` — Object inheritance via ClassDB.
    - `gdcc_is_instance_of_typed_{array,dictionary}[,_variant]` — exact typed-container metadata.
      Used for parameterized targets even when the static value type is bare `Array` /
      `Dictionary` (those slots may still carry typed metadata at runtime).
    - Non-parameterized builtin `is` stays inlined as `godot_variant_get_type(...) == ENUM`.
    - Freed instances produce `false` (Godot release behavior); Godot's debug-only runtime
      error is not replicated.
  - GDScript `as` / LIR `object_cast` helpers (ownership-neutral; return validated live raw or NULL):
    - `gdcc_object_cast_raw_and_id(raw, instance_id, expected_class_name)` — fat-pointer path;
      null/freed/class-mismatch → NULL. Never recovers ID from an unvalidated raw pointer.
    - `gdcc_object_cast_variant(value, expected_class_name)` — OBJECT / non-OBJECT / NIL payload;
      non-OBJECT and NIL → NULL. Success raw is passed to target `_from_raw` so instance_id is
      captured from the live object; failure writes canonical null `{ptr=NULL, instance_id=0}`.
    - Do **not** use `godot_object_cast_to`, `gdcc_check_variant_type_object`, or plain
      `_fat_ptr_from_variant` as the class-check/cast mechanism.
  - GDScript `as` / LIR `builtin_cast` does **not** add a dedicated runtime helper: generators pack
  the source once, call `godot_variant_construct` with the base Variant enum (parameterized
    `Array[T]` / `Dictionary[K, V]` use ARRAY/DICTIONARY only), check `GDExtensionCallError`, then
    exact-unpack. Construct failure prints via `GDCC_PRINT_RUNTIME_ERROR` and default-returns.
- `minicoro.h` / `minicoro.c`: vendored stackful coroutine library (upstream
  `edubart/minicoro`, dual Public Domain / MIT No Attribution license; license header comment
  is preserved in both files). See §Coroutine Runtime for the pinned version and locked
  configuration.
- `gdcc_coroutine.h` / `gdcc_coroutine.c`: GDCC-owned coroutine runtime helpers (`gdcc_coro_*`).
  See §Coroutine Runtime for the full contract. Unlike the other `gdcc/**` helpers these two
  files are not header-only: `gdcc_coroutine.c` is a real translation unit, added to native
  compiler inputs together with `minicoro.c`.

## Static String/StringName Registry

This section freezes the intern-and-destroy contract for generated String/StringName literals
(`GD_STATIC_S`, `GD_STATIC_SN`, `GD_STATIC_SN_HASH`). It is **not** the HRX standalone Callable
intern table in `gdcc_callable.h` / §HRX, whose `generation` is a hub/spec field with a different
lifetime. Hot-reload lifecycle placement is in `hot_reload_implementation.md` §4.1.

Each header owns a TU-local `static` registry (`g_n_registry` / `g_sn_registry`) with
`items` / `count` / `capacity` / `generation`. `generation` starts at `0`. Function-local
expansion-site stamps start at `GDCC_REGISTRY_GEN_NEVER` (`UINT64_MAX`, defined once under
`#ifndef` because both headers usually share a TU).

- `destroy_all()` destroys every registered Godot value, frees the `items` array, zeros
  `items`/`count`/`capacity`, then increments `generation`. An empty registry is a safe no-op
  that still advances `generation`. If the increment lands on `GDCC_REGISTRY_GEN_NEVER` it wraps
  to `0`, so the sentinel never aliases a live generation.
- Registry generations and expansion-site readiness stamps are atomic. The three macros use
  acquire loads on the hit path, without locking. A mismatch takes a per-site initialization
  lock, checks again, constructs and registers the value, then release-publishes the stamp.
  Registration holds a separate short lock across array growth and insertion. Locks use explicit
  C11 atomic flag operations; no TLS or thread destructors are introduced.
- Fresh image: stamp `NEVER` ≠ registry `0` → normal first init. Same-image reuse (function-
  local statics survive `destroy_all`): leftover stamp `n` ≠ bumped `n+1` → rebuild. A NEVER-
  stamped site may initialize against any current generation, not only `0`.
- `GD_STATIC_SN_HASH` keeps an independent hash stamp. The inner `GD_STATIC_SN` expansion's
  function-local static is not visible across statement expressions, and the hash must be
  recomputed whenever the StringName was rebuilt. StringName initialization finishes before
  the hash initialization lock is acquired, avoiding nested site locks.
- There is no content dedup: each expansion site registers its own storage once per generation.
- `destroy_all()` requires external quiescence: stop new calls and join all workers first.
  Its release-published generation allows subsequent reuse; it does not protect pointers already
  borrowed by live callers. Cache locks do not make concurrent unload or HRX reclamation safe.
- Method, builtin, utility, conversion and singleton pointer caches use explicit acquire loads
  and release stores. Read-only Godot lookups may run more than once during cold initialization;
  only a non-NULL result is published. This assumes the corresponding lookup API is safe to call
  concurrently and its returned pointer stays valid for the cache lifetime. Explicit atomic APIs
  are required for TinyCC; do not rely on implicit `_Atomic` increment or publication semantics.
- Per-TU ownership: expansions register into whichever TU includes the header. Live production
  calls must share that copy with `gdcc_sn_registry_destroy_all` / `gdcc_s_registry_destroy_all`
  in generated `entry.c` (`entry.c.ftl` after class unregistration, before HRX deinitialize).
  Runtime `.c` files (`gdcc_hrx.c`, `gdcc_coroutine.c`, …) include `gdcc_helper.h` and therefore
  expand `gdcc_bind.h` helpers that contain these macros, but they must not call those helpers
  or the macros themselves — their TU-local copy would leak on unload and would never be
  re-armed. Tests that include the two headers directly are themselves the registry-owning TU.
- After `destroy_all()`, generated and runtime code must not expand the macros again in that
  deinitialize. Class unregistration still runs with the registries alive.
- Same-image reconstruction keeps ClassDB registration and interned literals valid; it does not
  make a same-path `dlopen` execute new code. Loading new code on macOS requires a fresh library
  path (`hot_reload_implementation.md` §10).

## Coroutine Runtime (minicoro + gdcc_coroutine)

This section freezes the runtime contract for `await` / stackful coroutines. The frontend/LIR
surface is documented in `gdcc_low_ir.md` §Coroutine Instructions; ownership clauses live in
`gdcc_ownership_lifecycle_spec.md` §3.10; the per-coroutine-function hidden state class naming
contract lives in `module_impl/frontend/gdcc_facing_class_name_contract.md` §1.3. Coroutine
lambdas (`await` inside a lambda body, `frontend_await_implementation.md`) required **no
runtime changes**: their capture frame fields are filled and destroyed entirely by generated
code (start thunk / `free_instance`), and the existing `gdcc_coro_state_desc` callback set
already covers them.

### Vendored minicoro

- Source: `edubart/minicoro`, single-file library, vendored as `gdcc/minicoro.h` +
  `gdcc/minicoro.c`. The `.c` file only defines the locked configuration macros and
  `MINICORO_IMPL`, then includes `minicoro.h`.
- Pinned upstream commit: `02dad0f8b7cbb12fe6e216ae7a76db15ca55cd7b` (`main`, 2026-08).
  Do not upgrade without re-verifying the backend/allocator semantics below.
- License: dual Public Domain (Unlicense) / MIT No Attribution; the upstream license header
  comment is kept verbatim in the vendored files.
- Locked compile-time configuration (defined in `minicoro.c` before the include):
  - Web (`__wasm32__` and `__EMSCRIPTEN__`): `MCO_USE_ASYNCIFY` and `MCO_NO_MULTITHREAD`.
    No Emscripten fibers, TLS, or virtual-memory allocator.
  - Desktop: `MCO_USE_ASM` selects the assembly context-switch backend.
    The fiber backend (`MCO_USE_FIBERS`) is forbidden: it converts the calling thread to a
    Windows fiber, which fails when Godot's main thread already is a fiber.
  - Desktop only: `MCO_USE_VMEM_ALLOCATOR` provides virtual-memory backed stacks.
- GDCC-local patches on the vendored sources (keep this registry complete when touching
  `minicoro.h`; `CPortabilitySurfaceTest` locks the inline-asm string forms — `jmpq`, comma-less
  `.type`, `#function` in the aarch64 blocks — while the TLS predicate, destructor and
  `_MCO_ASM_BLOB` branches are registered here only and not pinned by that test):
  - Web: `_mco_jumpin` saves its caller’s SP per invocation and the coroutine’s SP in
    `saved_c_sp`. Restore the caller’s stack and check the guards and cursors **before**
    `stop_unwind`, which can trap without printing the setting name. Keep `_mco_main` named
    and instrumented, but keep the switching and error paths outside Asyncify. See the
    [Web suspension boundary](module_impl/backend/wasm_target_implementation.md#31-挂起边界).
  - Assembly portability for TinyCC: `.type name, @function` (comma form) in the x86_64 blocks and
    `.type name, %function` in the aarch64 ELF blocks (the ARM32 blocks keep the upstream
    `#function` spelling), `jmp` instead of `jmpq` in the x86_64 inline asm (the Windows
    `_MCO_ASM_BLOB` byte-comment spelling is intentionally out of the test's scan scope), and the
    `_mco_switch` resume address encoded via the local label `.Lmco_switch_resume` instead of a
    hardcoded RIP-relative displacement (TinyCC mis-encodes such displacements).
  - Windows ARM64: keep the AArch64 assembly symbols and labels, but omit ELF-only `.type`,
    `.hidden` and `.size` directives for COFF.
  - Thread-local selection: Apple targets and non-Windows TinyCC aarch64 use a pthread key
    (`pthread_once` + `pthread_key_create`/`getspecific`/`setspecific`, deleted by an image
    destructor). Apple's [dyld `MachOAnalyzer::neverUnload`](https://github.com/apple-oss-distributions/dyld/blob/main/common/MachOAnalyzer.cpp)
    retains images with `MH_HAS_TLV_DESCRIPTORS` even for a plain TLS pointer. On Linux
    aarch64, TinyCC's local-exec TLS aliases host slots in a dynamically loaded library.
    Other desktop targets keep native TLS. `mco_current_co` is reached through `_mco_get_current()` /
    `_mco_set_current()` on every path. TinyCC fallback to `MCO_NO_MULTITHREAD` is a hard `#error`.
  - The `_MCO_ASM_BLOB` branch additionally matches `__TINYC__` so the Windows assembly blob lands
    in `.text` under TinyCC as well.
- Desktop vmem commit semantics, verified against the pinned source:
  - POSIX: `mmap(MAP_PRIVATE | MAP_ANONYMOUS)` reserves address space only; physical pages
    materialize on demand. Reservation != commit.
  - Windows: `VirtualAlloc(MEM_RESERVE | MEM_COMMIT)` commits the full reservation up front
    (commit charge), while physical RAM pages are still demand-zero on first touch. The
    "reservation != commit" property therefore holds for physical RAM but **not** for commit
    charge on Windows.
- Real minicoro API surface used by GDCC (verified against the pinned header):
  - `mco_desc mco_desc_init(void (*func)(mco_coro *), size_t stack_size)`; `desc.user_data`
    carries the coroutine frame (state object wrapper) pointer.
  - `mco_result mco_create(mco_coro **out, mco_desc *desc)`: allocates + initializes only;
    the coroutine starts at `MCO_SUSPENDED`. Failure (`!= MCO_SUCCESS`, e.g.
    `MCO_OUT_OF_MEMORY`) is treated as OOM under the single-channel ABI: the start thunk
    reports a runtime error, writes the declared-type default into the typed return slot
    (void: nil), runs `pack_result`, sets `done = true`, and returns the OWNED `done` state
    object with `co == NULL` (`mco_resume` never happened). `free_instance` accepts
    `co == NULL`: it skips `mco_destroy` but still destroys `result_cache`, the typed
    return slot and the parameter fields.
  - `mco_result mco_resume(mco_coro *co)` / `mco_result mco_yield(mco_coro *co)`.
  - `mco_state mco_status(mco_coro *co)`: `MCO_SUSPENDED` (not started or yielded),
    `MCO_RUNNING`, `MCO_NORMAL` (active but resumed another coroutine), `MCO_DEAD`
    (finished). Only `MCO_SUSPENDED` may be resumed; `MCO_DEAD` ends the lifecycle.
  - `mco_result mco_destroy(mco_coro *co)`: only valid on `MCO_DEAD`/`MCO_SUSPENDED`
    coroutines; GDCC only destroys `MCO_DEAD` ones.
  - `void *mco_get_user_data(mco_coro *co)`: recovers the frame pointer inside the body.
- Desktop reserves 1 MiB per coroutine. Web allocates the C stack and the Asyncify buffer
  together with the coroutine, defaulting to 256 KiB and 16 KiB. A C stack also holds calls
  into Godot. Asyncify saves suspended Wasm frames, not address-taken C locals. See the
  [Web memory budgets](module_impl/backend/wasm_target_implementation.md#32-内存预算) and [guard limitations](module_impl/backend/wasm_target_implementation.md#7-已知限制).

### `gdcc_coroutine.h` / `gdcc_coroutine.c`

All public names keep the `gdcc_*` namespace, so these helpers are outside the `godot_*`
usage-buffer registration surface (see §Registering New Runtime-Provided Functions). Generic
logic lives here; everything per-coroutine-function (state class wrapper, registration,
typed-slot callbacks) is generated by the backend templates.

- `gdcc_coro_state_header`: the common frame header embedded in every hidden state class
  wrapper (the wrapper's first field is `_object`; the header follows it, never at offset 0):
  - `magic` constant (`GDCC_CORO_STATE_MAGIC`) for `identify` validation.
  - `desc`: pointer to the per-class `gdcc_coro_state_desc`.
  - `obj`: `GDExtensionObjectPtr` back-pointer to the state object, filled at creation.
  - `co`: `mco_coro *` (NULL until the entry thunk creates the coroutine).
  - `done` / `cancel` flags.
  - `reloaded_shell` flag: RELOADED_SHELL terminal state set only by the generated
    `recreate_instance_func` on the engine hot-reload path
    (`hot_reload_implementation.md`). Mutually exclusive with running any body:
    `gdcc_coro_finalize`, `gdcc_coro_cancel` and `gdcc_coro_register_waiter` all
    short-circuit on it — awaiting a shell returns the determined cancellation result
    immediately without suspending (Variant waiters get nil, typed waiters keep their
    default slot), the shell never resumes waiters and never emits `completed`. The
    generated shell wrapper is zeroed before header init, so the existing `free_instance`
    cleanup stays safe and idempotent (`co == NULL`, empty waiters, nil `result_cache`,
    never-written return slot).
  - `result_cache`: `godot_Variant`, always in constructed state from `POSTINITIALIZE`
    (zero-initialized storage is a nil Variant); `free_instance` destroys it
    unconditionally. Because the storage is always constructed, every write into it must
    follow the destroy-then-copy discipline: `godot_variant_destroy(&result_cache)` first,
    then `godot_variant_new_copy(&result_cache, ...)`; never `new_copy` into constructed
    storage, never `memset` over a live Variant.
  - `waiters`: head of the waiter list (`gdcc_coro_waiter`).
  - `signal_reg`: editor-only registration of an in-flight one-shot signal wait (opaque
    `gdcc_coro_signal_reg *`, owned by the connect/free-callback pair); published to the
    state header only after a successful connect, and cleared by the wait free callback
    (which may lag the connection removal until the current emission completes — a
    coroutine resuspended on a second signal inside the callback has already published its
    newer registration, protected by the identity guard). Consumed by
    `gdcc_coro_cancel_all` to disconnect the pending signal before cancel-resuming. No
    registration is allocated at all when the hot-reload gate is off (see
    `gdcc_coro_set_hot_reload_active`).
  - `active_prev` / `active_next`: intrusive links of the module-local active-coroutine
    list (non-owning). The generated start thunk links a state right after a successful
    `mco_create` (OOM states and RELOADED_SHELLs are never linked, and linking is a no-op
    while the hot-reload gate is off); `gdcc_coro_finalize`, `gdcc_coro_cancel` and
    `gdcc_coro_state_free` unlink idempotently regardless of the gate, so the list holds
    exactly the in-flight, cancellable states.
- `gdcc_coro_state_desc`: per-class descriptor carrying generated callbacks, so the generic
  TU never touches typed frame fields:
  - `pack_result(state)`: finalize step 1; copies the typed return slot into `result_cache`
    (destroy-then-copy discipline above). The slot is left intact — copy, not move — so the
    typed resume channel and the connect-after-done fast path keep working after `done`.
    Void coroutines pack nil.
  - `copy_ret_slot(state, out_typed)`: the typed resume channel; copies the callee's
    declared return type out of the frame into a waiter's `out_typed`. Called by
    `gdcc_coro_await_state`'s done fast path and by `gdcc_coro_finalize` for each typed
    waiter. Never entered on the cancel path (cancel never finalizes). `out_typed` is an
    **already-initialized** destination slot (LIR locals are initialized in `__prepare__`),
    so the callback must follow the ordinary overwrite/slot-write discipline: destroyable
    types prepare the new copy first, then destroy the old value and write; Object types
    retain the new value and release the old one; a `void` specialization destroys the old
    Variant and leaves a constructed nil; primitives use plain assignment.
  - `destroy_ret_slot(state)`: destroys the typed return slot content in place; called
    exactly once per state object, by the generated `free_instance` code, on completion and
    cancel paths alike. Must tolerate a never-written (zero-initialized) or moved-from slot.
  - `emit_completed(state)`: finalize step 4; emits the `completed(result_cache)` signal on
    `state->obj`.
  - Beside the descriptor, each state class also generates a `<state>__move_result`
    accessor used solely by the ClassDB wrapper's synchronous-completion fast path: it
    moves the typed return slot out (leaving a valid moved-from slot) so the wrapper never
    casts to the concrete wrapper type itself.
- `gdcc_coro_state_header_init(state, desc, obj)`: common-header initialization for the
  generated `POSTINITIALIZE` path — zeroes the header (zeroed Variant storage is a
  constructed nil Variant), then sets `magic` / `desc` / `obj`.
- `gdcc_coro_state_free(state)`: the generic half of the state class `free_instance` —
  reports a runtime error if the coroutine is neither `MCO_DEAD` nor never-created
  (`co == NULL` on the OOM path), skips `mco_destroy` when `co == NULL`, otherwise
  `mco_destroy`, destroys the always-constructed `result_cache`, and revokes `magic`.
  Also defensively unlinks the state from the editor-only active list (finalize/cancel normally
  already did). The
  generated `free_instance` half calls `desc->destroy_ret_slot` **exactly once**, then
  destroys the typed parameter fields and frees the wrapper.
- `gdcc_coro_state_slot_init()` / `gdcc_coro_state_slot_destroy(slot)`: slot helpers for
  compiler-local `compiler::GdccCoroState` variables (`godot_Object *` storage). Init is the
  nullary call-and-assign shape (`$slot = gdcc_coro_state_slot_init();`) returning `NULL`;
  destroy takes the slot address (`godot_Object **`), releases the OWNED state reference via
  the RefCounted release primitive (driving the PREDELETE cancel path when it was the last
  reference) and resets the slot to `NULL`. Destroy tolerates a NULL slot (moved-from after
  `await`, or never written).
- Dedicated instance-binding token: `gdcc_coro_binding_token()` returns the address of a
  `gdcc_coroutine.c`-internal global. Hidden state objects use this token for their **only**
  instance binding, with the common header pointer as payload and all callbacks `NULL`.
  Godot 4.5.1's `set_instance_binding` owns slot zero and cannot append a second binding;
  `get_instance_binding` invokes `create_callback` while holding a non-recursive mutex, so a
  callback must not recursively query another binding. The token is distinct per loaded
  gdcc module, so a foreign module's state objects fall through to the external-object
  duck-type path. `object_set_instance(..., wrapper)` remains the independent source of the
  `free_instance` / notification callback pointer.
- `gdcc_coro_state_identify(GDExtensionObjectPtr obj)`: O(1) pure-C check —
  `godot_object_get_instance_binding(obj, gdcc_coro_binding_token(), NULL)` plus magic
  validation; returns the header pointer or `NULL` for any non-state object.
- `gdcc_coro_await_signal(godot_Signal *sig, godot_Variant *out, mco_coro *co,
  gdcc_coro_state_header *self)`: connects `sig` one-shot (`CONNECT_ONE_SHOT == 4`) with a
  custom Callable whose userdata carries `{co, out}` and holds a strong reference to the
  awaiter's own state object (the final keep-alive edge of a suspended coroutine; released
  in the Callable `free_func`), then `mco_yield(co)`. The Callable callback writes `*out`
  per the resume-value rule (0 args → nil, 1 arg → the argument, N args → `Array` of all
  arguments; callback arguments are only ever copied, never consumed) and then
  `mco_resume(co)`. Connect failure is a deliberate deviation from Godot's
  hang-forever-after-failed-connect: report a runtime error, fill `out` with nil, and
  return **without** suspending. Editor-only registration contract: after a successful connect the
  wait is registered on the state header (`signal_reg`, carrying a Signal copy plus the
  wait userdata); the free callback clears that registration (only when it still names
  this registration — a coroutine resuspended on a second signal inside the same emission
  must not lose the newer registration) and destroys the Signal copy. The registration
  lives until the connection's last Callable copy is released: on a one-shot emission the
  engine removes the connection BEFORE the callback but keeps a local Callable reference
  until the emission completes, so the clear may lag the removal — never longer.
- `gdcc_coro_await_state(gdcc_coro_state_header *callee, void *out_typed, mco_coro *co,
  gdcc_coro_state_header *self)`: static coroutine-call path. If `callee->done`,
  `desc->copy_ret_slot(callee, out_typed)` copies the typed result out and returns
  immediately (connect-after-done fast path, no suspend). Otherwise pushes `{co, out_typed,
  strong ref to self->obj}` onto `callee->waiters` (typed-waiter kind; callee → awaiter
  keep-alive edge) and yields; on resume, `out_typed` has already been filled by
  `gdcc_coro_finalize` through the same callback. **Consume contract**: the call always
  consumes the call site's OWNED reference to the callee state object — on the registered
  path it is released *before* `mco_yield`, so the awaiter never holds the callee across a
  suspension and the keep-alive graph stays a DAG (callee → awaiter only); the callee stays
  alive through its own wait edges. The caller must not touch its callee reference after
  this call.
- `gdcc_coro_await_dynamic(godot_Variant *operand, godot_Variant *out, mco_coro *co,
  gdcc_coro_state_header *self)`: three-layer runtime dispatch:
  1. `TYPE_SIGNAL` → extract the Signal and delegate to `gdcc_coro_await_signal`.
  2. `TYPE_OBJECT` → liveness first (null payload passes through; freed object reports the
     runtime error `"Trying to await on a freed object."`, fills nil, and returns without
     suspending — aligned with Godot), then `gdcc_coro_state_identify`:
     - hit (own state object) → shared waiter-channel core (`gdcc_coro_register_waiter`,
       Variant-waiter kind): `done` fast path (copies `result_cache` into `out`) or direct
       C-level waiter registration (single-threaded check-then-register is atomic, no
       connect-after-done window). On the registered
       (suspend) path the operand's callee reference is released and `operand` is reset to
       nil **before** yielding — the awaiter frame must not hold the callee across a
       suspension (same no-cycle rule as `gdcc_coro_await_state`). On the done fast path
       `operand` is left untouched;
     - miss (external object) → build `Signal(obj, "completed")` and connect one-shot;
       the connect error code **is** the existence check: objects without a `completed`
       signal pass through (`out` = copy of the operand, no error, no suspend), while a
       pre-connect allocation failure (`godot_ERR_OUT_OF_MEMORY`) reports a runtime error,
       fills nil, and never passes through. This duck-type is deliberately wider than
       Godot's internal function-state class check and supports explicitly exposed
       `completed(result)` objects from scripts or other extensions. Godot 4 does not expose
       native GDScript coroutine state objects to script callers, so direct interpreted
       coroutine-state transfer is not a supported interop surface. Connect-after-done on an
       external completed-state object still hangs because there is no cached-result channel.
       Throughout the external-object suspension the awaiter frame keeps the `operand`
       Variant retained (Signal connections do not keep the emitter alive —
       Godot-aligned keep-alive direction).
  3. Any other type (including nil) → pass through: `out` = copy of the operand, no suspend.
- `gdcc_coro_finalize(gdcc_coro_state_header *state)`: the single completion exit, called
  only from `mco_resume` return points that observed `MCO_DEAD` (entry thunk, signal
  callback, waiter cascade). Never entered from the cancel path. Invariant order:
  1. `desc->pack_result(state)` — copies the typed return slot into `result_cache`; the
     slot is left intact (copy, not move) for the typed waiter channel and the
     connect-after-done fast path.
  2. `done = true` — `done` and `result_cache` must be visible before any resume/emit.
  3. Pop waiters one by one: fill the waiter's out — `desc->copy_ret_slot(state, out_typed)`
     for typed waiters, `godot_variant_new_copy` from `result_cache` for Variant waiters —
     then `mco_resume` the waiter, then cascade `gdcc_coro_finalize` when the resumed
     waiter returned `MCO_DEAD` (every completion-path resume return point applies this
     `MCO_DEAD` check: entry thunk, signal callback, waiter cascade), and only then release
     the waiter reference edge (releasing before the resume could drop the last keep-alive
     edge mid-flight).
  4. `desc->emit_completed(state)` last, for external listeners.
  Finalize is re-entrant (waiter resumes may cascade nested finalizes); the early `done`
  publication makes nested entry on the same state a no-op.
- `gdcc_coro_cancel(gdcc_coro_state_header *state)`: the abandonment path, mutually
  exclusive with finalize. Hooked from the state class `NOTIFICATION_PREDELETE` (never from
  `free_instance`; the state class destructor must not touch frame fields). If `done` or
  already cancelled, returns immediately. Otherwise: set `cancel = true`; when
  `mco_status(co) == MCO_SUSPENDED`, `mco_resume(co)` — the body checks the flag right
  after every await resume point and jumps straight to `__finally__` (the default
  `_return_val` from `__prepare__` is already in place), cleans up stack-owned values, and
  returns `MCO_DEAD`. Cancel must not finalize: no `done`, no pack, no emit, no waiter
  resume — the waiter list is only popped to release awaiter reference edges, so abandoned
  awaiters stay suspended forever (aligned with Godot `cancel_pending_functions`). A default
  value the cancel path wrote into the typed return slot never reaches `result_cache`; like
  every path, the slot is destroyed exactly once by `free_instance` through
  `desc->destroy_ret_slot`. `co == NULL` (the coroutine frame was never
  created, e.g. OOM in the thunk) is tolerated: cancel does not resume anything, and
  `free_instance` still performs its ordinary cleanup of the already-initialized state
  fields. Cancel also unlinks the state from the editor-only active list (idempotent), which is
  what makes the nested-PREDELETE cascades triggered by its own waiter-edge releases safe
  during a bulk cancel.
- `gdcc_coro_active_link(state)`: active-list insertion, called by the generated
  start thunk immediately after a successful `mco_create` and before the first
  `mco_resume` (never for OOM states or RELOADED_SHELLs). Idempotent; unlinking is always
  runtime-internal (finalize / cancel / `gdcc_coro_state_free`). No-op when the
  hot-reload gate is off.
- `gdcc_coro_set_hot_reload_active(bool)`: editor-only tracking gate, module-global, default
  false. The generated `initialize()` sets it from `is_editor_hint()` right after
  `gdcc_init()` — true only in the editor process, where a reload can actually happen.
  When off (release exports, editor-launched game processes, pure-C fixtures that never
  set it), tracking is bypassed: `gdcc_coro_active_link` and
  `gdcc_coro_cancel_all` are no-ops and no per-await signal registration is allocated, so
  coroutines keep the ordinary lifecycle with zero tracking cost. The ordinary
  lifecycle (await/finalize/PREDELETE cancel) is unaffected either way.
- `gdcc_coro_cancel_all()`: bulk abandonment for hot reload, called from the
  generated `deinitialize()` before static teardown and class unregistration, so
  every in-flight coroutine is deterministically abandoned while the whole runtime is
  still operational. Head-pop loop (released waiter edges may cascade PREDELETEs that
  unlink and free other listed states, so the head is re-read every round and `next` is
  never cached); per state: unlink, take a temporary strong reference (the signal detach
  releases the connection's keep-alive edge; the cancel may release the last waiter
  edge), disconnect a pending one-shot signal wait, then run the ordinary cancel path.
  The disconnect rebuilds a Callable that is equal to the connection's under Godot's
  default custom-Callable equality (`call_func` + `userdata`,
  `gdextension_interface.cpp` `default_compare_equal`) purely as a lookup key — in DIRECT
  mode it is a fresh lambda Callable with a NULL free callback (the connection's own
  handle releases the wait exactly once), while in HRX mode it is a
  `gdcc_hrx_callable_retain` on the registration's stored spec (the identity there is the
  shared `(thunk, spec)` pair; the retained key only drops the refcount on destroy).
  After the detach a later emission can never resume the dead coroutine or write into a
  freed frame. Finalized states (already unlinked), OOM states and RELOADED_SHELLs
  (never linked) are untouched; the call is idempotent.
- `free_instance` of a state class asserts the coroutine is `MCO_DEAD` or never-created
  (`co == NULL`, OOM path; via `gdcc_coro_state_free`), then — in generated code — calls
  `desc->destroy_ret_slot` exactly once, destroys the typed parameter fields and frees the
  wrapper.

## HRX Hot-Reload Thunk Runtime (gdcc_hrx)

Web omits this runtime entirely, including executable thunks. Callables dispatch directly;
the editor-only reload hooks described below are desktop-only.

This section freezes the HRX runtime contract (source of truth:
`module_impl/backend/hot_reload_implementation.md`). It exists so a custom Callable held
by Godot never stores a library code address: in editor processes every
`call`/`free`/`is_valid`/`get_argument_count` pointer is a thunk emitted into executable
heap memory owned by no library image, so the pointers stay valid across
`dlclose`/`dlopen`, and the new library generation rebinds the surviving Callables to new
implementations by identity key. Observable rebind / invalidation / deferred-copy
semantics and the direct-path split are covered by
`GodotEditorHotReloadIntegrationTest` and `GodotRuntimeDirectPathIntegrationTest`.

- **Three-state mode machine** (process-frozen at `gdcc_hrx_initialize`, called by the
  generated `initialize()` before any class registration): `DIRECT_NON_RELOAD` (non-editor
  process: no hub, no anchor, no executable memory; the legacy direct path), `HRX_ACTIVE`
  (editor + probe success: thunk path), `HRX_UNAVAILABLE` (editor + probe failure:
  fail-closed, creation refused, **never** a fallback to direct). If an older generation
  already published a hub, the new generation takes it over regardless of the probe result
  (a foreign/corrupt anchor is **not** such proof: after orphaning it, the probe still gates
  the fresh hub). `gdcc_hrx_execmem_probe()` runs the full RW→write→RX→execute→unmap round
  trip. Architectures without a thunk template set (e.g. riscv64) still compile the runtime;
  the probe fails closed there so export builds for those targets keep working.
- **Thunk templates**: hand-assembled, position-independent, ABI-frozen byte arrays for
  x86_64 SysV (also macOS Intel), x86_64 Win64 and aarch64 (icache flushed after writes) —
  the aarch64 flush in `gdcc_hrx.c` is toolchain/OS-dependent: `__APPLE__` uses
  `sys_icache_invalidate()` from `<libkern/OSCacheControl.h>` (issuing cache-control
  instructions directly is illegal in Darwin user space), other aarch64 targets use
  `__arm64_clear_cache` under `__TINYC__` and `__builtin___clear_cache` otherwise —
  **zero runtime patching**: the spec arrives via the callback's first argument (Godot
  always passes `callable_userdata`, verified `gdextension_interface.cpp:132-170,230-234`),
  and the free thunk reaches the hub through the spec's `hub` back-pointer
  (`spec->hub->sweeper`). A thunk only reads its spec, marks state and tail-calls: no heap
  allocation, no list mutation, no Variant destruction. The free thunk decrements `refcount`
  first and only the zero crossing sets `dead` and tail-jumps the current sweeper (a shared
  spec must never die early); `call` swaps arg0 to the capture block and forwards the rest
  untouched; `get_argument_count` implements the two-parameter ABI from spec data.
- **Shared thunk page**: all four role thunks are written into ONE OS page
  (`mmap`/`VirtualAlloc`, RW→RX) **once at hub creation** — before any Callable exists —
  and the page is **never written again**, so no protection demote of a page holding
  published code can ever occur (this replaces the per-spec slab-slot design: a stuck-RX
  restore there would have stranded live sibling thunks on a non-executable page). Every
  spec's function pointers reference the same page at frozen role offsets; the page lives
  exactly as long as its hub (thunk addresses stay constant across reload generations;
  an orphaned hub's page leaks with it, on purpose).
- **Hub + anchor**: the cross-generation `gdcc_hrx_hub` (registry roster, standalone
  interning table, sweeper slot, sweep-depth/pending queue, shared thunk page) is reached through
  the Engine singleton's **instance binding** under a per-extension constant token
  (codegen-derived from the module name; only ever compared, never dereferenced). Lookup
  always uses `object_get_instance_binding` (append semantics — `set_instance_binding`
  only writes slot 0 and would fail when occupied); the callbacks handed to the engine
  have `free`/`reference` == NULL (the engine copies them) and a non-NULL
  `create_callback` (never stored). The engine keeps a freshly appended slot even when
  `create_callback` returns NULL (object.cpp:2116-2147), so every failed creation must
  immediately drop that NULL tombstone with `object_free_instance_binding` — otherwise it
  shadows every later lookup of the token (first match wins) and no hub could ever take
  over. initialize additionally runs a bounded tombstone sweep (free-first-match per
  iteration, cap `GDCC_HRX_TOMBSTONE_SWEEP_MAX`) before the hub lookup, so a valid hub
  buried under stacked tombstones (repeated failed creations or an unfixed runtime build)
  surfaces and is taken over. Magic/version mismatch orphans the old hub untouched
  (leak-on-purpose) and mounts a fresh one.
- **Spec**: Godot-heap `gdcc_hrx_spec` with explicit initialization; identity fields
  (`impl_key`, canonical `schema_desc`, 128-bit fingerprint, `callsite_context`) are
  heap copies because generated `.rodata` dies with the image. `callsite_context` is an
  append-only ABI-v2 tail field (`GDCC_HRX_ABI_VERSION == 2`, pinned at offset 136 by a
  static assert; `GDCC_HRX_HUB_VERSION` stays 3): v1 blocks end before it, so it is only
  ever read or freed (`gdcc_hrx_shell_free`) under an `abi_version >= 2` guard, and the
  first v1→v2 reload invalidates every v1 spec (expected one-time event).
  `callable_userdata` is pinned to the spec, and
  the thunk reads the capture block from it. Life/death is `dead` (free thunk only);
  `binding_state` (BOUND/UNBOUND) is written by main-library code only.
- **Standalone interning**: a hub intern-table hit is reused only while the spec is alive,
  `BOUND_COMPATIBLE` **and** descriptor-identical to the requested identity. A schema-changing
  reload leaves the old standalone an interned zombie (fail-closed for its existing
  Callables); the new generation's same-key create detaches that zombie from the intern
  table and builds a fresh spec, so the new signature works while old Callables stay
  invalid. Identity keys are canonicalized to the resolved declaring-class owner at codegen
  time (an inherited static referenced through a subclass and through its declaring class
  is one identity).
- **Generation lifecycle**: `gdcc_hrx_initialize` registers the current sweeper and runs a
  single-pass rebind followed by a two-phase sweep. The rebind applies three gates in
  order — the `abi_version` guard FIRST (a v1 spec predates `callsite_context`, so the
  field may only be read when `spec->abi_version == GDCC_HRX_ABI_VERSION`; a mismatch
  fails closed without touching the tail), then `impl_key` lookup, then byte-identical
  `schema_desc`, then NULL-safe `callsite_context` equality (NULL==NULL matches, which
  keeps standalones rebinding; exactly one NULL never matches). Survivors passing all
  gates are upgraded in place to the new implementation; mismatches stay UNBOUND. The
  two-phase sweep defers all destruction until every survivor is rebound; dead specs are
  destroyed through the **rebind table's** `destroy_fn` — never the spec's NULLed
  pointers — and only when fingerprint AND descriptor match; otherwise the capture block
  is intentionally leaked while shell metadata is always freed (the `callsite_context`
  copy only under the `abi_version >= 2` guard). `gdcc_hrx_deinitialize` (last
  teardown step) detaches the sweeper and NULLs every spec's function pointers.
- **Coroutine signal waiters**: included in HRX but with no rebind identity — callable this
  generation, permanently invalid after a reload (never a jump into unloaded code). The
  bulk-cancel detach rebuilds its EQUAL lookup key via `gdcc_hrx_callable_retain` on the
  registration's stored spec (same `(thunk, spec)` pair under Godot's default identity).
- **Thread contract**: a custom Callable's whole lifecycle (create, copy, store, connect,
  call, final release) must stay on the main thread; the runtime does not police violations.
  `Callable(object, "method")` connections are unaffected and always valid across reloads.

### Compile wiring

On desktop, `CProjectBuilder.buildProject(...)` appends `<includeRoot>/gdcc/minicoro.c`,
`<includeRoot>/gdcc/gdcc_coroutine.c` and `<includeRoot>/gdcc/gdcc_hrx.c` to the native
compiler inputs next to `<includeRoot>/godot/godot_binding.c`.
[Web builds](module_impl/backend/wasm_target_implementation.md#23-运行库裁剪) omit HRX and include the
coroutine sources only for modules with coroutines. The `godot_binding.c`
aggregation structure is unchanged. Resource extraction already covers the whole `gdcc/**`
tree, so the new files need no extra extraction rules.

## Binding Generator Overview

`gd.script.gdcc.backend.c.gen.binding.GodotBindingTool` owns the versioned runtime generation flow.
It supports Godot `4.5.1` (default) and `4.8.0` (also accepted as `4.8`).

Use the [API dump and interface header](module_impl/backend/godot_binding_implementation.md#按目标生成绑定)
from the same release. Run this Bash example from the repository root with Java 25.
It writes the generated bindings to `tmp/` for review. Set `dest=$root` to regenerate in place.

```bash
set -e
./gradlew classes syncRuntimeLibs --no-daemon --info --console=plain
root=src/main/c/codegen
dest=tmp/godot-bindings
binding() {
  java -cp 'build/classes/java/main:build/resources/main:build/libs/lib/*' \
    gd.script.gdcc.backend.c.gen.binding.GodotBindingTool "$@"
}
for version in 4.5.1 4.8.0; do
  tree=include_${version//./}/godot
  header="$root/$tree/gdextension/gdextension_interface.h"
  for family in abi-support builtin utility fixed binding; do
    binding "generate-$family" --gde "$version" --out "$dest/$tree"
  done
  binding generate-interface --gde "$version" --header "$header" --out "$dest/$tree"
  binding check-fixed --gde "$version" --header "$header" \
    --helper-root "$root/include_common/gdcc" --template-root "$root/template"
done
```

- `generate-abi-support` reads `extension_api.json` and writes the ABI declaration headers:
  macros, global enums/constants, built-in sizes/layout/types, native structures and `godot_abi.h`.
- `generate-interface` parses `gdextension_interface.h`. The lookup name comes from the `@name`
  comment, and the adjacent function-pointer typedef supplies the C signature. The generator
  validates lookup-wrapper uniqueness, writes the shared pointer table, and emits inline wrappers
  with names derived from the Godot interface lookup name.
- `generate-binding` writes the `godot_binding.h` / `godot_binding.c` aggregation pair.
- `generate-builtin` reads Godot built-in metadata and emits the built-in wrapper family.
  Constructors are sorted by Godot constructor index; member getter/setter methods that would
  duplicate generated member accessors are filtered; operator generation is limited to supported
  Variant enum surfaces; method lookup uses primary and compatibility hashes.
- `generate-utility` emits global utility wrappers, including vararg utility functions with the
  trailing `const godot_Variant **argv, godot_int argc` convention. Vararg wrappers size the
  stack argv array as `fixed + (argc > 0 ? argc : 1)` and pass `NULL` when `fixed + argc == 0`.
- `generate-fixed` emits the explicit fixed binding set described below.
- `check-fixed` scans handwritten GDCC helpers and templates for `godot_*` references that are not
  local functions and not in the provided runtime symbol set. This keeps handwritten helper calls
  from depending on wrappers that the runtime does not actually ship.
- `dump-fixed-manifest` writes a review snapshot for the fixed binding symbol list. The snapshot is
  not a source of generated behavior.

`GodotBindingSymbol` is the structural identity for generated wrapper symbols. Hashes are lookup
metadata, not symbol identity. A C function-name collision is only valid when the full ABI
signature is identical.

Module-level usage collection, exact engine method-bind helpers, engine constructor wrappers, and
module-local wrapper rendering are maintained in
`doc/module_impl/backend/godot_binding_implementation.md`.

## C Naming Conventions

Generated Godot binding wrappers keep the established `godot_*` public C shape:

1. Engine object opaque types use `godot_<ClassName>`.
2. Built-in wrapper types use `godot_<BuiltinName>` except primitives:
   `bool -> godot_bool`, `int -> godot_int`, `float -> godot_float`.
3. Constructors use `godot_new_<Type>` for the no-arg constructor and
   `godot_new_<Type>_with_<ArgType>_<ArgType>...` for typed constructors.
4. Destructors use `godot_<Type>_destroy`.
5. Member accessors use `godot_<Type>_get_<member>` and `godot_<Type>_set_<member>`.
6. Indexed and keyed built-in accessors use `godot_<Type>_indexed_get`,
   `godot_<Type>_indexed_set`, `godot_<Type>_keyed_get` and `godot_<Type>_keyed_set`.
7. Operators use `godot_<Type>_op_<operator>` for unary operators and
   `godot_<Type>_op_<operator>_<RightType>` for binary operators.
8. Built-in methods use `godot_<Type>_<method>`.
9. Variant conversion helpers use `godot_new_<Type>_with_Variant` and
   `godot_new_Variant_with_<Type>`.
10. Utility functions use `godot_<function>`.
11. Singleton getters use `godot_<Class>_singleton`.
12. Class constants exposed as functions use `godot_<Class>_<CONSTANT>`.

Backend-owned exact engine helpers are not public Godot wrappers. They use the `gdcc_engine_call*`
and `gdcc_engine_method_bind*` namespaces and are emitted into `engine_method_binds.h` only when
the module uses the corresponding exact call.

## Fixed Bindings

Fixed bindings are wrappers that are always part of the runtime-provided symbol set for the target
Godot version. They exist for backend infrastructure that needs a stable small surface outside the
generic built-in and utility generators.

Both targets use the same `FixedGodotBindings` declarations:

- singleton getters:
  - `godot_Engine_singleton`
  - `godot_ClassDB_singleton`
- fixed singleton/class methods:
  - `godot_Engine_is_editor_hint`
  - `godot_ClassDB_is_parent_class`
  - `godot_ClassDB_class_exists`
  - `godot_ClassDB_class_has_method`
  - `godot_ClassDB_class_has_signal`
  - `godot_ClassDB_class_has_integer_constant`
  - `godot_ClassDB_class_has_enum`
  - `godot_ClassDB_class_get_property_getter`
  - `godot_Object_call`
  - `godot_Object_get`
  - `godot_Object_set`
  - `godot_Object_get_instance_id`
  - `godot_Object_notification`
  - `godot_RefCounted_reference`
  - `godot_RefCounted_unreference`
  - `godot_RefCounted_init_ref`
- fixed class constants:
  - `godot_Object_NOTIFICATION_POSTINITIALIZE`
  - `godot_Object_NOTIFICATION_PREDELETE`

The source list lives in `FixedGodotBindings.FUNCTIONS`. `FixedGodotBindings.appendDefinitions(...)`
uses `FixedRenderer` to emit C bodies against the selected target's API.
`FixedGodotBindings.symbols(api)` feeds both generator validation and the default
runtime-provided symbol set.

## Registering New Runtime-Provided Functions

`CBodyBuilder.callVoid(...)` and `CBodyBuilder.callAssign(...)` call
`recordUsedGodotBindingCall(funcName)` before rendering a C call. The usage buffer only enforces
names that start with `godot_`: default runtime-provided symbols are accepted; non-provided
`godot_*` calls must be explicitly registered as module-local before the call is committed.

When adding a new fixed binding:

1. Add a `FixedFunction` entry to the shared `FixedGodotBindings.FUNCTIONS` list.
2. Ensure `FixedGodotBindings.appendDefinitions(...)` emits its C body.
3. Regenerate `godot_fixed_binding.h` and `godot_fixed_binding.c` for both targets.
4. Add or update focused tests that cover the symbol metadata and emitted C behavior.
5. Run `GodotBindingTool check-fixed` for the helper/template roots, or the equivalent targeted
   test, so handwritten `godot_*` references are still covered by the provided symbol set.

No separate usage-registration code is needed for fixed bindings after `FixedGodotBindings.symbols(api)`
contains the new function: `GodotBindingProvidedSymbols` includes that symbol list in the default
runtime-provided set.

When adding a handwritten runtime helper whose C name starts with `godot_`:

1. Prefer not to use the `godot_` prefix unless the helper is intentionally part of the
   runtime-provided Godot wrapper surface. GDCC-owned helpers should normally use `gdcc_*`.
2. If it is intentionally runtime-provided, define it in the runtime headers/sources and add the C
   function name to `GodotBindingProvidedSymbols.GDCC_RUNTIME_C_FUNCTION_NAMES`.
3. Add coverage proving generated code can call the helper without producing a module-local wrapper
   and that `check-fixed` does not report it missing.

When adding a new module-local wrapper kind:

1. Extend `ModuleLocalGodotBinding` with the new binding family and full `GodotBindingSymbol`
   metadata.
2. Extend `engine_method_binds.h.ftl` to render that family.
3. Record the binding in the same usage buffer that renders the call. Java body generators should
   call `usageBuffer.recordModuleLocalGodotBinding(...)`; template-level emitters should go through
   `GenerateRenderFacade.recordModuleLocalGodotBinding(...)`.
4. Ensure the explicit registration happens before or alongside the generated call that reaches
   `CBodyBuilder.recordUsedGodotBindingCall(...)`. Otherwise codegen fails with:
   `Godot binding wrapper '<name>' is not runtime-provided and was not explicitly registered as module-local`.

The generated C text scanner is only a verifier. It must not be used as a discovery mechanism for
new wrappers.
