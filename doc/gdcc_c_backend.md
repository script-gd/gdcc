# C Backend

Runtime helper layout, binding generator behavior, public C wrapper naming and fixed-binding
registration rules are maintained in [gdcc_runtime_lib.md](gdcc_runtime_lib.md).

## Native Compiler Cache

The packaged TinyCC bundle extraction cache is separate from the object/PCH caches below.
It is installed at `<OS.get_cache_dir()>/gdcc/tinycc/<bundleKey>/`, following Godot's desktop
system-cache rules (including macOS `~/Library/Caches` and Linux `XDG_CACHE_HOME`).
`GDCC_TINYCC_HOME` still selects an existing bundle directly. Platform fallbacks and the install
contract are maintained in [TinyCC bundle installation](module_impl/backend/tinycc_compiler_implementation.md#42-安装协议).

`ZigCcCompiler` stores Zig local and global compiler caches under a shared cache root when one is
available. If `GDCC_SHARED_C_COMPILER_CACHE` is set to a usable directory path, the compiler creates
that directory when necessary and sets `ZIG_LOCAL_CACHE_DIR` to its `local` subdirectory and
`ZIG_GLOBAL_CACHE_DIR` to its `global` subdirectory for every Zig subprocess. `ZIG_CACHE_DIR` is
not a supported Zig local-cache override.
Blank values, invalid paths, files, or paths that cannot be created fall back to the existing
project-location behavior: use the project parent's `shared-compiler-cache` directory when it
already exists, otherwise use the project's own `compiler-cache` directory.

`CProjectBuilder` shares runtime headers and sources only across projects targeting the same ABI.
Set `GDCC_SHARED_INCLUDE` to the **parent** directory. The builder creates `451/` for Godot 4.5.1
or `480/` for Godot 4.8.0 underneath it. Each contains `gdcc/` from `include_common/gdcc/` and
`godot/` from the matching `include_<version>/godot/`. Both `-I` paths and the runtime translation
units use that target's tree. Relative paths resolve against the process working directory.

If the setting is blank or unusable, an existing `shared-include/` beside the project is used
with the same `451/` or `480/` layout. Otherwise the builder uses the project's unversioned
`include/` directory. `setIgnoreSharedInclude(true)` forces this local layout.

### PCH Cache

`ZigCcCompiler` additionally caches a precompiled header of `godot_binding.h` under
`<cacheRoot>/pch/<key>/`. Each entry holds `gdcc_godot_prefix.h` (content is exactly
`#include <godot_binding.h>` — gdcc tree headers are never part of the PCH because `entry.h`
requires per-TU declarations a precompiled header cannot satisfy), `gdcc_godot_prefix.pch`, and a
`.ready` marker that is published last; an entry is consumed only when all three files are present.

The `<key>` is a truncated SHA-256 over:

- the `zig version` string (probe failure disables PCH for the round, never the build);
- the resolved zig target;
- the full language flag list shared with TU compiles, including the optimization level and the
  actual LTO token (`-flto=thin` / `-flto` / none each key separately — clang hard-errors when a
  PCH is consumed with different creation options);
- the include directories in `-I` command order, each as its normalized absolute path plus a
  recursive content hash of its tree (paths are sorted only inside a directory; swapping two
  include dirs changes the key).

Usage and lifecycle rules:

- `-include-pch` is force-included only into the whitelisted TUs that actually include
  `godot_binding.h` (`entry.c`, `godot_binding.c`, `gdcc_coroutine.c`, `gdcc_hrx.c`); `minicoro.c` never gets it,
  keeping the Godot ABI headers out of the isolated assembly-backend TU.
- Before any TU of a round sees the PCH, a trivial probe TU is compiled with the exact TU flag
  surface. The probe source embeds a round-unique token so zig's content cache cannot replay a
  stale verdict.
- Installs build the PCH from the final-path prefix header (clang records absolute paths, so the
  header is never moved after the build; its mtime is pinned to a fixed instant to keep clang's
  mtime validation deterministic when zig's content cache replays a pch build). The PCH is written
  to a unique temporary name, probed, then renamed into place before `.ready` is written.
- Self-heal: an installed entry that fails the probe is deleted and rebuilt exactly once; only if
  the rebuild also fails does the round fall back.
- Fallback: any PCH problem (version probe, hashing, build, probe, install, or a failed self-heal)
  degrades the round to no-PCH with one fixed fallback line at the top of `buildLog`; it never
  fails the build. If zig still rejects `-include-pch` during a real TU compile, the whole round
  is retried once without it — PCH and no-PCH objects are never mixed in one link.
- Concurrency: processes sharing a cache root may duplicate a build, but cannot corrupt it
  (identical contents, unique temporary names, last-writer-wins rename, marker written last).
  Prefix-header mtimes are normalized before publication, and replacements use
  `FileUtil.moveReplacing` to retry transient Windows access conflicts. Interrupted retries
  take the cancellation channel, not a no-PCH fallback; unpublished temporary files are best-effort cleaned
  on failure or cancellation. There is no cross-process PCH lock; capacity management is backlog work.
- Header mtime stability is required: runtime resource extraction compares content before
  replacing, so gdcc-driven rebuilds never churn include-tree mtimes. External mtime-only
  churn (touching a recorded header without a content change) makes clang reject the installed
  pch, and zig's content cache replays the stale-mtime rebuild — that key then falls back to
  no-PCH rounds (builds stay correct) until a content change produces a new key. Changing only
  the prefix header is safe: its mtime is pinned, as described above.
- PCH files and probe litter never appear in `artifacts()`.

### JustClang Object Cache

The default desktop backend uses `CObjectCache` under `justclang-obj/` instead of Zig's PCH. Debug objects and Release ThinLTO bitcode have distinct keys. See the [compiler selection and cache contract](module_impl/backend/justclang_compiler_implementation.md).

[Web extensions](module_impl/backend/wasm_target_implementation.md) use the same JustClang cache.
The target and both coroutine budgets participate in the object keys. Link every build;
run Asyncify after linking only for modules containing coroutines.

### Symbol Stripping

`CompileOptions.stripNativeSymbols` (wire: boxed `Boolean`, absent/null = `false`) opts a build
into native size reduction. JustClang omits Windows PDBs, keeps the Linux template's full stripping and passes `-S -x` on macOS. On Zig, `ZigCcCompiler` appends `-g0` to the
shared language flags (TU compiles, PCH build, PCH probe — the flag is part of the PCH cache key,
so stripped and unstripped PCH entries never mix) and `-s` to the link command. This matters
because zig cc emits DWARF by default on ELF targets even without `-g`: unstripped RELEASE builds
of the editor addon client library carried 73-76% `.debug_*` sections plus a full symbol table
(e.g. 16.8 MB → 3.0 MB for `linux-x86_64`). A stripped link never emits a PDB, so a Windows round
additionally deletes any stale `<outputBaseName>.pdb` left by an earlier unstripped round before
linking — otherwise artifact collection would ship it. TinyCC ignores the flag (it never emits
DWARF); every caller except the editor addon distribution packaging keeps the `false` default.

### TinyCC Object Cache

`TinyCcCompiler` keeps its own content-addressed object cache under the cache root resolved by the
same rules above (shared root when configured, otherwise the project-location fallback): each
translation unit is compiled once per content key and published at `<cacheRoot>/tcc-obj/<key>.o`.
Unlike the zig pipeline — where every TU recompiles every round and reuse is delegated to zig's
content cache — a TinyCC cache hit skips the TU's compilation entirely, so diagnostics of a hit TU
do not reappear in later rounds. The key composition, atomic publish, link-time self-heal and
degradation contract is defined in
[module_impl/backend/tinycc_compiler_implementation.md](module_impl/backend/tinycc_compiler_implementation.md);
the zig-side conclusion that gdcc does not self-manage object caches applies to the zig pipeline
only.

## TinyCC Compatibility Surface

The generated C is C23 and is also compiled by the vendored TinyCC tree (`src/main/c/tinycc`,
pinned commit recorded in `src/main/c/tinycc/GDCC_PIN.md`) under `-std=c11`; a local patch in that
tree treats `u8"..."` as a transparent narrow-string prefix, so the codegen `u8"..."` contract is
unchanged and neither compiler needs a second template or include tree. The following adaptations
keep one source tree compilable by both toolchains and are part of the current contract:

- `gdcc_string.h`, `gdcc_string_name.h`, `gdcc_callable.h`: empty initializers spell `{NULL}`
  instead of C23 `{nullptr}`.
- `gdcc_operator.h` `pow_int`: the intermediate accumulator is `uint64_t` instead of `__int128`
  (unavailable under TinyCC); two's-complement low-64-bit multiplication keeps results identical
  after the final truncation to `godot_int`.
- `gdcc_call.h`: the GNU/clang feature-test branch additionally matches `__TINYC__`.
- `<stdbool.h>` is injected into the generated `godot_macros.h` (TinyCC under `-std=c11` does not
  provide C23 `bool`/`true`/`false` keywords).
- Generated entry sources initialize records with `= { 0 }` instead of C23 empty `= {}`.
- `#line` file names must go through `StringUtil.escapeLineDirectiveFileName`, not the generic
  string-literal escaper: TinyCC copies the `#line` operand bytes verbatim without decoding
  escapes, so non-ASCII is emitted raw (generated sources are UTF-8), `"` and `\` are still
  escaped, and ASCII control characters other than tab are rejected.
- The vendored minicoro and `gdcc_hrx.c` carry further TinyCC/aarch64 branches; the patch registry
  lives in [gdcc_runtime_lib.md](gdcc_runtime_lib.md) (`Vendored minicoro`, HRX thunk runtime).

## Reminders

### Use GDCC Class Types

- GDCC types cannot be used directly as a `godot_Object*` or `GDExtensionObjectPtr`, they need to be converted first.
  - Convert into Godot object pointer using generated per-class helper functions.
  - Preferred conversion macro: `gdcc_object_to_godot_object_ptr(obj, Class_object_ptr)`.
    - `obj` must be a GDCC wrapper pointer value.
    - `Class_object_ptr` must be the generated helper for the static type of `obj`.
  - `godot_object_from_gdcc_object_ptr` is deprecated and must not be used in new or migrated code paths.
  - Convert from Godot object pointer using `gdcc_object_from_godot_object_ptr(GDExtensionObjectPtr ptr)`,
    then immediately capture into an internal fat pointer via `<Type>_fat_ptr_from_raw(...)` when the value enters
    generated storage, parameters, or returns.
  - **Internal object values** are per-static-type fat pointers (`gdcc_<Type>_fat_ptr = { typed_ptr, instance_id }`).
    Pack/unpack with Variant via `<Type>_fat_ptr_to_variant` / `<Type>_fat_ptr_from_variant`.
    The legacy `gdcc_new_Variant_with_gdcc_Object` macro has been removed; do not reintroduce it.
  - **Raw object pointers** (`GDExtensionObjectPtr`, `godot_<Type>*`, GDCC wrapper `<Class>*`) appear only at
    ABI / layout / helper boundaries (ptrcall slots, wrapper instance fields, lifecycle helpers that take a live raw
    ptr, container element slots). They are not the internal storage/parameter/return shape.
- `godot_float` is usually a typedef for `double`, but it should always be used as `godot_float` for compatibility.
- Desktop Godot uses `float_64` (64-bit pointers); Emscripten wasm32 uses `float_32` (32-bit pointers).
  Both use single-precision `real_t`, 64-bit GDScript `int` and `float`, and 64-bit object IDs.
  Double-precision builds and other 32-bit targets are not supported.
- Internal object values (`gdcc_<Type>_fat_ptr`) are passed by value (the fat struct itself). Raw Godot/wrapper
  pointers are still pointer values at ABI boundaries; nested pointer-to-pointer is avoided unless the ABI requires it.
- There are 3 types: built-in types, engine types, and GDCC types, see [gdcc_type_system.md](gdcc_type_system.md) for more details.
- Compiler-only storage types are backend-owned `GdType` implementations that do not belong to the source-facing type namespace. They are rendered with explicit `gdcc_*` storage/helper names and must never fall back to the default `godot_*` naming path - with one registered exception: `compiler::GdccCoroState` stores OWNED coroutine state object references as `godot_Object*` (its init/destroy helpers stay `gdcc_*`; see `gdcc_type_system.md` §Compiler-only Types).
- Engine types and GDCC types are all Objects, built-in types are not Objects.
- Only `godot_bool`, `godot_int` and `godot_float` can be used directly as C primitive types, they are always passed by value.
- Variable `ref` semantics in generated C (mandatory):
  - LIR invariant:
    - Function parameters are always `ref=true`.
    - Function local variables are always `ref=false`.
  - Primitive types (`godot_bool`, `godot_int`, `godot_float`) are always value types, regardless of `ref`.
  - Object types use per-type fat pointers for internal storage / parameters / returns, regardless of `ref`:
    - Engine and GDCC object values: `gdcc_<Type>_fat_ptr` (struct by value).
    - Raw ABI/layout forms remain separate: `godot_<Type>*` / `GDExtensionObjectPtr` for Godot boundaries;
      `<GdccClass>*` for GDCC wrapper instances (layout only, not value storage).
  - Other built-in types are the only category whose C shape is driven by `ref`:
    - `ref=true` means pointer type in C.
    - `ref=false` means non-pointer value type in C.
  - In short:
    - Primitive types are always by value.
    - Object types are always internal fat pointers (raw pointers only at ABI/layout/helper edges).
    - Only other built-in types change C type shape based on `ref`.
- For `String`, `StringName`, `NodePath`, `Callable`, `Signal`:
  - They are value-semantic wrapper structs that hold opaque engine-side state.
  - Their C type shape follows the `ref` rule above:
    - `ref=true` variable is a pointer to the wrapper struct.
    - `ref=false` variable is the wrapper struct value itself.
  - When a callee expects a pointer argument:
    - pass `ref` variable directly (already a pointer),
    - or pass `&` of a non-`ref` variable.
  - When returning them from functions, we need to return the struct by value.
  - When assigning them to variables or using them to call functions, we have to copy them using `godot_new_<TypeName>_with_<TypeName>(TypeName* value)`.
  - For writes into an existing managed slot:
    - backend centralizes the overwrite/stable-carrier decision in `CBodyBuilderAliasSafetySupport`
    - `proven no-alias` overwrite routes can still emit `slot = godot_new_<TypeName>_with_<TypeName>(source_ptr)`
    - `may-alias` overwrite routes must first materialize a stable carrier with the copy ctor, then destroy the old slot, then consume the carrier into the slot
    - do not lower it as `tmp = godot_new_<TypeName>_with_<TypeName>(source_ptr); slot = tmp; destroy(tmp);`
      because the plain `slot = tmp` step is only a shallow struct assignment, and destroying the temp can
      prematurely release the same engine-side state that the slot now refers to
    - once a stable carrier has been consumed by the slot, it must not enter the ordinary temp-destroy path again
  - When a value of these types are no longer used, call `godot_destroy_<TypeName>(TypeName* value)` to destroy them properly.
- For `Packed*Array` (all 10 families), the canonical storage is Variant-backed, NOT a wrapper struct:
  - Storage/parameter/return C types are `godot_Variant` / `godot_Variant*` (internal ABI); the shared engine-side
    `PackedArrayRef` gives Godot4 reference semantics (aliases observe each other's mutations).
  - Copy is always `godot_new_Variant_with_Variant(...)`; destroy is always `godot_Variant_destroy(...)`.
  - Builtin method calls take the receiver/arguments through the cached per-family internal pointer getter
    (`gdcc_packed_<slug>_internal_ptr`); packed return values arrive as a native temp struct that is immediately
    wrapped into a Variant (`gdcc_packed_<slug>_wrap_temp`) and the temp is destroyed.
  - The only legal struct boundaries are the whitelisted named helpers in `gdcc_packed_ref.h`
    (see "Packed*Array Variant-backed Storage" below for the full contract).
- For `Dictionary`, `Array` and `Variant`:
  - They are wrapper structs with shared/ref-counted internals (not raw C pointers).
  - Their C type shape also follows the `ref` rule above:
    - `ref=true` variable is pointer form.
    - `ref=false` variable is struct value form.
  - For pointer-typed call arguments, use the same rule as other built-ins:
    - pass `ref` variable directly,
    - or pass `&` of non-`ref` variable.
  - Return value convention remains struct-by-value.
  - The copy function of these actually creates a new struct pointing to the same underlying C++ object, so we still need to use `godot_new_<TypeName>_with_<TypeName>(TypeName* value)` to copy them.
  - The same slot-write rule applies here:
    - backend centralizes the overwrite/stable-carrier decision in `CBodyBuilderAliasSafetySupport`
    - `proven no-alias` overwrite routes copy directly from the current source address into the destination slot
    - `may-alias` overwrite routes stage a stable carrier first, then destroy the old slot, then consume that carrier into the destination slot
    - for backing-field reads, prefer `&($self->field)` over first shallow-copying `self->field` into a temp
  - `Nil -> Variant` is a dedicated constructor route:
    - use `godot_new_Variant_nil()`
    - do not invent `godot_new_Variant_with_Nil(...)`
  - Destroying them using `godot_destroy_<TypeName>(TypeName* value)` is also needed which will decrease the reference count, and actually destroy the underlying C++ object only when the reference count reaches zero.
- Especially for `Variant` & `Object`gdcc_object_from_godot_object_ptr the copy, construct and destroy function name use `variant` and `object` (lowercase).
- Some objects that extends `RefCounted` are reference counted, and they need to be retained and released properly.
  - Use `try_own_object` and `try_release_object` to retain and release reference counted objects.
  - When destroying a reference counted object, think twice if we need to destroy (mem-delete) or just release it (decrease reference count).
  - If we can 100% sure that an object is ref-counted, we can use `own_object` and `release_object` directly, these 2 functions are faster.
- For type mapping between compiler types and C types:
  - Object **values** map to `gdcc_<Type>_fat_ptr` for both engine and GDCC types.
  - GDCC **wrapper instances** keep the C struct name, e.g. `MyCustomGdClass` / `MyCustomGdClass*` at layout and
    registration boundaries; do not confuse wrapper pointers with object-value storage.
  - Compiler-only types are mapped to their own explicit C storage names and helper names, not to generated `godot_*` ABI symbols. The single registered exception is `compiler::GdccCoroState`, whose C storage is `godot_Object*` (helpers remain `gdcc_*`).
  - Other non-object types are mapped with a `godot_` prefix, e.g., `int` is mapped to `godot_int`, `String` is mapped to `godot_String`.
- Always remember GDExtension API does not receive GDCC wrapper or fat-pointer values: lower to a validated live
  `godot_Object*` / `GDExtensionObjectPtr` (via `<Type>_fat_ptr_live_object` and, when needed, per-class
  `Class_object_ptr` / `gdcc_object_to_godot_object_ptr`) before the call.
- When receiving `godot_Object*` from GDExtension API that is actually a GDCC object, convert the raw pointer with
  `gdcc_object_from_godot_object_ptr(...)` if a wrapper pointer is required, then capture ID into
  `gdcc_<Type>_fat_ptr` via `<Type>_fat_ptr_from_raw(...)` for internal use.

### Packed*Array Variant-backed Storage

- Canonical storage: every packed slot (locals, parameters, instance/static fields, coroutine frame fields,
  lambda captures, signal arguments) is a `godot_Variant` holding a shared engine-side `PackedArrayRef`.
  This matches the Godot 4.5 interpreter: `Packed*Array` has reference (shared) semantics at the language level.
- Core invariant: gdcc-held packed values must never round-trip through struct pack/unpack
  (`godot_new_Packed*Array_with_*` / `godot_new_Variant_with_Packed*Array`) outside the whitelisted boundaries
  below. Identity-carrying operations (assignment, aliasing, parameter passing, signals, lambda/coroutine
  captures, call_func wrapper transit) use only `godot_new_Variant_with_Variant(...)`. The single exception is
  the same-family `as` cast, which deliberately produces an independent COW copy through whitelist (d)
  (`new_copy`) instead of sharing identity (see below).
- The whitelisted struct boundaries are centralized as named helpers in `include_common/gdcc/gdcc_packed_ref.h`:
  - (a) ptrcall ABI boundary, both directions: inbound `gdcc_packed_<slug>_variant_from_struct` materializes the
    raw struct argument slot into a Variant (destroyed after the call); outbound `gdcc_packed_<slug>_struct_from_variant`
    copies the returned Variant back into the caller's raw struct slot.
  - (b) empty construction: `gdcc_packed_<slug>_new_empty` builds the mandatory empty-array Variant default
    (a nil Variant has no internal value pointer and would fail method calls).
  - (c) builtin-method native return temps: `gdcc_packed_<slug>_wrap_temp` wraps the temp struct into a new
    Variant and destroys the temp (e.g. `duplicate`, `slice` results).
  - (d) explicit constructors: `gdcc_packed_<slug>_new_copy` (same-family, produces an independent new array,
    also used by same-family `as` casts) and `gdcc_packed_<slug>_new_from_array` (cross-type from `Array`).
- Generated code outside `gdcc_packed_ref.h` must not call `godot_new_Packed*Array_with_*`,
  `godot_new_Variant_with_Packed*Array`, or bare `godot_new_Packed*()`; `CCodegenTest` enforces this ban by
  scanning all generated artifacts.
- Method receivers: the builtin wrapper signatures are unchanged; the call site passes the internal value pointer
  obtained from the cached per-family `GDExtensionVariantGetInternalPtrFunc` getter (resolved once per
  translation unit by `gdcc_packed_ref_init()`, fail-fast when unavailable).
- Operators: packed operands take the internal pointer, non-packed operands keep the evaluator's native ABI shape;
  packed results are produced in a native temp struct and wrapped into a new Variant. `+`/`+=` must NOT be
  optimized into an in-place `append_array` on the internal pointer (that would leak the mutation to old aliases;
  `+=` is new-array + rebind).
- Documented exception (engine ABI limit, accepted): the **ptrcall ABI boundary** does not preserve identity.
  Packed ptrcall parameters arrive as raw struct slots, so the callee materializes struct->Variant (a Vector-level
  copy) and mutations stay isolated from the caller; packed ptrcall returns are copied Variant->struct on the way
  out. This limitation applies to typed GDScript calls that use `ptrcall` (see "GDScript Calls into Compiled
  Methods"); `call_func` calls DO preserve identity. Locked by runtime tests, see
  `PackedRefStorageModelSmokeTest.ptrcallBoundaryShouldIsolateCallerIdentityInBothDirections` and the detailed
   rationale in `module_impl/backend/packed_array_implementation.md`, which links back here.
- Documented behavior change: mutating calls on builtin engine properties (e.g. `poly.polygon.push_back(x)`)
  are no longer written back, matching the interpreter (the getter returns a copy). Assignment routes on the same
  property (`poly.polygon = p`, `poly.polygon[0] = v`) still write back (read-modify-write persists).

### GDScript Calls into Compiled Methods

- When the static argument types match exactly and all arguments are supplied, GDScript emits a validated call,
  which Godot turns into `ptrcall` for an extension method. Ordinary typed GDScript therefore reaches the
  `ptrcall` wrappers.
- Dynamic calls, literal `null` arguments, `Variant` parameters, signals and ordinary property assignment use
  `call_func`.

### Object Value Representation (Mandatory)

- Internal object storage, parameters, and returns always use `gdcc_<Type>_fat_ptr` once the static type is known.
  Unknown object types fail fast at codegen; there is no silent fallback to bare `GDExtensionObjectPtr`.
- Fat-pointer helpers (generated into `object_fat_ptr_types.h`):
  - `_from_raw` / `_from_variant`: ingress (capture or preserve `instance_id`)
  - `_live_object` / `_live_ptr`: validated raw for Godot ABI / typed field access (RefCountedStatus-specialized)
  - `_to_variant`: outbound Variant pack (freed sources become OBJECT/null; outbound cannot keep a freed ID — Godot public ABI limit)
  - upcast helpers: preserve `instance_id`, rebuild target typed pointer
- Hard-fail liveness guard for dereference sites is the LIR instruction `assert_object_live`, lowered through
  `gdcc_object_is_null_raw_and_id(raw, instance_id)` (never recover ID from a possibly-freed raw pointer).
- The user-level `assert` statement is a separate LIR instruction `assert` (see `gdcc_low_ir.md`
  §Misc Instructions): `AssertInsnGen` validates the bool condition and optional String-assignable
  message, then `CBodyBuilder.emitAssertGuard(...)` emits the `gdcc_assert_failed` report plus the
  default-return edge. It is unrelated to the object-liveness guard and must not appear in
  `__finally__`.
- Static RefCounted (`RefCountedStatus.YES`) uses the cached typed pointer under the ownership invariant;
  `UNKNOWN` uses the ObjectID reference bit (bit 63) for `try_*` lifecycle without ClassDB class-name queries.
- Full design, contracts and acceptance matrix:
  [object_value_fat_pointer_implementation.md](module_impl/backend/object_value_fat_pointer_implementation.md).

### Pointer Conversion Baseline (Mandatory)

- This baseline is effective immediately and must be treated as a gate for follow-up implementation.
- `godot_object_from_gdcc_object_ptr` is deprecated and must not appear in newly modified code.
- All GDCC wrapper -> Godot raw pointer conversions must use generated, class-specific helper functions.
- Standard form for conversion in generated C code (wrapper pointer operand, not a fat pointer):
  - `gdcc_object_to_godot_object_ptr($wrapper, MyGdccType_object_ptr)`
- Keep static type and helper matched:
  - If the wrapper static type is `MyChild*`, use `MyChild_object_ptr`.
  - Do not mix with parent helper unless the value has already been upcast safely.
- Any touched legacy path that still depends on the deprecated macro must be migrated in the same change or explicitly tracked as migration debt.
- Generated GDCC wrapper layout is the fact source for **instance layout** object pointer access (not value storage):
  - root GDCC wrapper structs store `GDExtensionObjectPtr _object`;
  - GDCC subclasses store their parent wrapper as the first `_super` field;
  - generated `<Class>_object_ptr(...)` and `<Class>_set_object_ptr(...)` are the only template helpers that read or write the real Godot object pointer through that layout.
  - Object **values** still live in `gdcc_<Type>_fat_ptr` slots; wrapper layout remains raw by design.

### GDExtension Entry Lifecycle Contract

- Generated `gdextension_entry(...)` must publish the lifecycle level expected by the generated registration code:
  - call `godot_initialize_interface(p_get_proc_address)` before publishing callbacks or using any runtime wrapper;
  - return `false` immediately if interface initialization fails;
  - `r_initialization->minimum_initialization_level = GDEXTENSION_INITIALIZATION_SCENE;`
  - `r_initialization->userdata = NULL;`
  - `r_initialization->initialize = &initialize;`
  - `r_initialization->deinitialize = &deinitialize;`
- `initialize(...)` must return without side effects for levels other than `GDEXTENSION_INITIALIZATION_SCENE`.
- Class icons use the canonical extension registration name. In base-first order, `CCodegen`
  takes the explicit `icon` class annotation or the already resolved same-module parent's path.
  A present but empty, relative or unrepresentable value is invalid LIR, not a request to inherit.
  `entry.c.ftl` assigns the effective value to `GDExtensionClassCreationInfo5.icon_path` before
  `godot_classdb_register_extension_class5`. No effective path and hidden coroutine classes
  leave the zero-initialized pointer untouched. Lexical nesting alone does not propagate icons.
- `CGenHelper.renderClassIconPath` escapes decoded UTF-8 bytes once and uses `GD_STATIC_S`.
  Godot copies the String at registration. The entry TU's normal registry teardown and
  generation change own its lifetime, with no per-class destroy or persistent icon cache.
  Nonempty registration values take precedence over same-name descriptor `[icons]` entries;
  the compiler neither edits that section nor loads the texture.
- Loading/unloading messages treat the module display name as string data, not template code:
  `CCodegen` exposes the `StringUtil` static methods to the entry template, which calls
  `StringUtil.escapeStringLiteral` when interpolating the name into UTF-8 C literals.
  Project names containing quotes, backslashes or non-ASCII
  characters must not break generated C. `CCodegenTest.moduleDisplayNameIsEscapedInEntryMessages`
  covers this boundary.
- Web uses direct Callable dispatch. Its entry omits the HRX setup, rebinding tables, instance
  recreation callback and editor-only coroutine tracking/abandonment. Normal object, static and
  class teardown still runs. The HRX steps below describe desktop builds only.
- `initialize(...)` freezes the HRX Callable dispatch mode BEFORE any class registration or
  static initialization can construct a custom Callable (runtime contract:
  `gdcc_runtime_lib.md` §HRX Hot-Reload Thunk Runtime; source of truth:
  `module_impl/backend/hot_reload_implementation.md`): right after `gdcc_init()` (and the
  coroutine gate), it calls `gdcc_hrx_initialize(class_library, GDCC_HRX_ANCHOR_TOKEN,
  table, count)` — probe + freeze, hub takeover/creation through the per-extension anchor
  token, sweeper registration, rebind of surviving specs and the two-phase sweep. The
  module-level rebind table (`gdcc_hrx_rebind_table`, empty modules pass `NULL, 0`) and the
  per-Callable identity structs are emitted at the top of `entry.c` by the identity
  catalog; every lambda's stable `impl_key` (`<Class>::<func>#<ordinal>` — source
  pre-order sequence within the outermost named function) plus its normalized
  `callsite_context` descriptor is derived by the frontend into
  `LirFunctionDef.lambdaMeta` (`LirLambdaMeta`: `sourceIdentityKey`/`callSiteContext`;
  keyless lambdas fail codegen);
  the context string is the third rebind gate alongside `impl_key` and `schema_desc`
  (HRX ABI v2, descriptor prefix `gdcc-hrx:2;`; runtime contract:
  `gdcc_runtime_lib.md` §HRX).
- `deinitialize(...)` must use the same level guard, then run the teardown in the fixed
  hot-reload order (`hot_reload_implementation.md`):
  1. print the unload message;
  2. `gdcc_coro_cancel_all()` (emitted only when the module has coroutine functions)
     — abandon every in-flight coroutine FIRST, while the whole runtime is still fully
     operational: each state is disconnected from any pending one-shot signal,
     cancel-resumed to `MCO_DEAD`, and its waiter edges released, so nothing coroutine-owned
     outlives the library unload (runtime contract: `gdcc_runtime_lib.md` §Coroutine
     Runtime). Dual-mode: `initialize()` gates editor-only tracking on `is_editor_hint()`
     (`gdcc_coro_set_hot_reload_active`), so this call is a no-op in release exports and
     editor-launched game processes;
  3. destroy static backing variables in reverse initialization order — FIRST, because this
     deinitialize also serves the normal-exit path where the engine does NOT clear
     `_extension` during class unregistration: a static-held instance released after
     unregistration would destruct through a dangling extension pointer (UAF). The reload
     path is safe under either relative order;
  4. unregister every extension class with `godot_classdb_unregister_extension_class` —
     hidden coroutine state classes first (strict reverse of their generation order), then
     user classes in the strict mirror of the base-before-derived registration order
     (`inheritanceOrderedClassDefs` reversed). Godot rejects re-registration of a class that
     was never unregistered, and rejects unregistering a base while derived extension
     classes still inherit from it. During a reload the engine runs `free_instance` on every
     surviving instance from inside these calls — field destruction must therefore never
     depend on static backing (already torn down);
  5. destroy the StringName/String registries and the standalone Callable intern storage
     (in HRX mode that storage was never populated — interning lives in the hub — so its
     teardown is a no-op and the two never own the same spec). String/StringName
     `destroy_all` also bumps the TU-local registry generation so same-image re-init
     rebuilds interned literals (`gdcc_runtime_lib.md` §Static String/StringName Registry;
     `hot_reload_implementation.md` §4.1);
  6. `gdcc_hrx_deinitialize()` LAST — detach the current sweeper, then NULL every
     spec's function pointers (`dead`/`refcount` untouched). Callable references dropped by
     the earlier steps still reach the live sweeper for best memory hygiene; afterwards only
     Godot-side stragglers can fire, and those just mark specs dead for the next
     generation's two-phase sweep.
- This keeps class registration, StringName/String registries, standalone Callable intern
  storage, and module log output scoped to the scene-level lifecycle that Godot uses for
  runtime class availability. End-to-end coverage lives in
  `GodotEditorHotReloadIntegrationTest`.

### Ptrcall Helper Return Carrier Contract

- Backend-owned exact engine helpers in `engine_method_binds.h` call `godot_object_method_bind_ptrcall(...)` directly.
- Generated Godot builtin wrappers call these `GDExtensionTypePtr` result APIs directly:
  - `GDExtensionPtrBuiltInMethod`;
  - `GDExtensionPtrOperatorEvaluator`;
  - `GDExtensionPtrGetter`;
  - `GDExtensionPtrIndexedGetter`;
  - `GDExtensionPtrKeyedGetter`.
- Generated Godot utility wrappers call `GDExtensionPtrUtilityFunction`, whose non-`void` return slot follows the same
  initialized carrier rule.
- Non-`void` ptrcall return carriers must be initialized before the call:
  - primitive carriers use the same generated `{ 0 }` form for consistency;
  - destroyable value wrappers such as `godot_String`, `godot_Array`, `godot_Dictionary`, and `godot_Variant` must not be left as uninitialized stack storage.
- Godot's ptrcall implementations assign into the return slot through typed carrier helpers; they do not placement-construct
  `GDExtensionTypePtr` destinations. This avoids passing an invalid return carrier to Godot for value-semantic wrapper returns such as
  `Object.get_class() -> String`, `String.substr() -> String`, utility calls such as `lerp(...) -> Variant`, or typed container
  metadata methods returning `Variant`.
- This rule does not apply to interface functions whose signature explicitly asks for `GDExtensionUninitialized*Ptr`.
  Constructor, `Variant` conversion, `godot_variant_call*`, `godot_variant_evaluate(...)`, `godot_variant_get*`, and
  `godot_object_method_bind_call(...)` paths keep raw destination storage semantics.
- `godot_object_method_bind_call(...)` is the exact-engine vararg exception to remember: its return slot must be a raw
  `godot_Variant` storage location cast to `GDExtensionUninitializedVariantPtr`. Do not prebuild a nil `Variant` before
  the call. Godot ALWAYS placement-constructs the return `Variant` — including on call errors (4.5
  `gdextension_interface.cpp` wraps `mb->call` in `memnew_placement` unconditionally) — so every exit path must destroy
  it exactly once: the error path destroys it before substituting the nil fallback, and the success path destroys it
  after the value has been unpacked/consumed. (The previous "do not destroy on error paths" wording was wrong; since
  corrected.)

### Global Helper Raw Pointer Contract

- `CBodyBuilder#checkGlobalFuncRequireGodotRawPtr` is the single gate for global C helper calls whose object arguments must be Godot raw object pointers.
- The gate uses:
  - an explicit allowlist (`gdcc_object_from_godot_object_ptr`, `gdcc_object_is_null_raw_and_id`);
  - a temporary `godot_*` prefix backlog for generated Godot wrappers (prefer structured callee metadata long-term).
- Generated `gdcc_eval_*` operator evaluator helpers accept fat-pointer object operands/returns and lower to raw slots only inside the helper body. They must NOT be treated as raw-ABI callees.
- Object lifecycle helpers (`own_object` / `release_object` / `try_own_object` / `try_release_object` / `try_destroy_object`) do NOT go through this gate or `callVoid`. They are emitted by `emitObjectLifecycleCall` / `ownOrTryOwn` / `releaseOrTryRelease`, which pass the validated live raw pointer plus (for the `try_*` variants) the fat pointer's `instance_id`.
- If a new non-`godot_*` helper is defined to accept `GDExtensionObjectPtr`, add its exact function name to the explicit allowlist (do not invent new name-prefix special cases).
- Instruction generators should pass object arguments as regular `valueOfVar(...)` values and let `CBodyBuilder` handle pointer conversion centrally.
- Do not duplicate per-generator object pointer normalization helpers for this case.
- `gdcc_cmp_object` was removed; production object equality uses C1 normalized raw comparison.

### Backend-owned Runtime Writeback Helper

- `CallGlobalInsn` now accepts a narrow set of backend-owned helpers in addition to class-registry utility functions.
- The only frozen helper today is `gdcc_variant_requires_writeback(const godot_Variant *value) -> godot_bool`.
- This helper is not a Godot utility function:
  - both lookup key and C symbol are fixed to `gdcc_variant_requires_writeback`
  - it must not go through `godot_` prefix normalization
  - `CGenHelper.resolveUtilityCall(...)` must recognize it before falling back to class-registry utility lookup
- Call shape contract:
  - the argument is an ordinary `Variant` value, so existing argument rendering still applies and the emitted C argument is `&$carrier`
  - the return value is `godot_bool` and can be written into an ordinary bool slot directly
- Semantic boundary:
  - this helper only answers the receiver-side runtime writeback gate for runtime-open `Variant` carriers
  - it does not participate in callable resolution, receiver provenance, or owner-route reconstruction
  - its false/true family matrix is owned by `gdcc_type_system.md` and `gdcc_helper.h`; backend must not drift into a second independent classification table
  - all 10 packed kinds are explicitly listed as `false` (Variant-backed shared identity needs no writeback); unlisted future kinds keep the frozen default-`true` answer

### Variant Outward ABI Contract

- Ordinary method/property `Variant` ABI is owned by backend metadata generation plus generated `call_func` wrappers.
- For ordinary outward `Variant` slots:
  - publish `GDEXTENSION_VARIANT_TYPE_NIL`
  - append `godot_PROPERTY_USAGE_NIL_IS_VARIANT`
- This applies to:
  - method arguments
  - method return metadata
  - property registration metadata
- `call_func` wrappers must skip the exact `type == NIL` gate only for `Variant` parameters.
- Non-`Variant` parameters keep an exact runtime type gate by default.
- Inbound compatibility exceptions are narrow and must stay aligned with frontend ordinary-boundary rules:
  - `Variant(INT) -> float parameter`
  - same-dimension `Variant(Vector*i) -> Vector* parameter`
  - `Variant(STRING) -> StringName parameter`
  - `Variant(STRING_NAME) -> String parameter`
- For those exceptions:
  - float parameter metadata and `r_error->expected` remain `GDEXTENSION_VARIANT_TYPE_FLOAT`
  - wrapper-local materialization explicitly casts the `INT` payload to `godot_float`
  - vector parameter metadata and `r_error->expected` remain the target `GDEXTENSION_VARIANT_TYPE_VECTOR*`
  - wrapper-local vector materialization uses the wrapper-only inbound helper after the runtime gate has accepted the cached runtime type
  - string-family parameter metadata and `r_error->expected` remain the target `GDEXTENSION_VARIANT_TYPE_STRING_NAME` or `GDEXTENSION_VARIANT_TYPE_STRING`
  - wrapper-local string-family materialization uses the wrapper-only inbound helper after the runtime gate has accepted the cached runtime type; cross-case materialization must call `StringName(String)` / `String(StringName)` and destroy the intermediate value
  - the helper itself is not a validation boundary; the generated wrapper gate order owns safety and `r_error`
- `ptrcall` ABI shape remains unchanged by this contract.
- Script-enum bare `@export` property registration: an int property whose bare-`export`
  annotation value is the frontend-generated non-empty `capitalize(Name):value` hint_string
  registers with `godot_PROPERTY_HINT_ENUM` + that hint_string; an empty value keeps the plain
  type-derived mapping. The frontend owns hint_string generation; Godot's additional
  `PROPERTY_USAGE_CLASS_IS_ENUM` / enum class_name stays a documented divergence because the
  erased LIR does not carry the enum type name.
- Typed dictionary ABI is now maintained as a separate implemented contract:
  - `doc/module_impl/backend/typed_dictionary_abi_contract.md`
- Implementation touchpoints should stay centralized in backend helpers/templates:
  - `CGenHelper.renderBoundMetadata(...)`
  - `CGenHelper.renderPropertyMetadata(...)`
  - `gdcc_make_property_full(...)`
  - `gdcc_bind_property_full(...)`
- Do not push this metadata contract into frontend ordinary lowering or LIR shape just to carry `hint/usage/class_name`.
- Do not silently fuse typed dictionary fixes back into this `Variant` section:
  - it reuses some of the same touchpoints
  - but it has its own metadata rules, runtime gate rules, reconstruction rules, and regression surface

### Typed Dictionary Outward ABI Contract

- Ordinary method / return / property `Dictionary[K, V]` ABI is also owned by backend metadata generation plus generated `call_func` wrappers.
- For non-generic typed dictionary outward slots:
  - publish `GDEXTENSION_VARIANT_TYPE_DICTIONARY`
  - publish `godot_PROPERTY_HINT_DICTIONARY_TYPE`
  - publish the flat `hint_string = "<key>;<value>"`
- Generated `call_func` wrappers must:
  - keep the base `type == DICTIONARY` gate
  - run a typed-dictionary preflight only for non-generic typed dictionary parameters
  - keep that preflight before wrapper-owned parameter locals are materialized
- For object leaves in typed-dictionary preflight:
  - compare builtin type first
  - compare class name
  - treat script metadata as null-object aware by checking `Variant == nil`, not by requiring `TYPE_NIL`
- When backend reconstructs a typed dictionary locally, it must pass real nil `Variant` script carriers rather than raw `NULL`.
- Generic `Dictionary[Variant, Variant]` remains plain `Dictionary` outwardly:
  - no typed `hint_string`
  - no typed-dictionary preflight
- Long-term fact source:
  - `doc/module_impl/backend/typed_dictionary_abi_contract.md`

### call_func Wrapper Local Cleanup Contract

- Generated `call_func` wrappers own the temporary wrapper-local values they materialize themselves:
  - parameter locals created by `godot_new_<Type>_with_Variant(...)` (non-object) or BORROWED fat unpack (object)
  - the staged `godot_Variant ret` used to publish non-`void` returns
  - the non-`void` local `r` when the returned type is an object (`OWNED` fat pointer) or a destroyable non-object wrapper
- Those locals are outside ordinary `CBodyBuilder` slot lifecycle:
  - they live only inside the generated wrapper glue
  - the wrapper must destroy/release them explicitly before returning to Godot
- Cleanup order is fixed:
  1. publish `r_return` with `godot_variant_new_copy(...)`
  2. destroy local `ret`
  3. release `OWNED` object return carrier `r` (`release_object` / `try_release_object` per `RefCountedStatus`)
  4. destroy local `r` when its source type is a destroyable non-object wrapper
  5. destroy wrapper-owned argument locals in reverse order
- Object argument locals are BORROWED from Variant args and must not be released.
- Primitive args/returns never need wrapper cleanup.
- Backend touchpoints:
  - `CGenHelper.renderCallWrapperOwnedObjectReturnConsumeStmt(...)` consumes OWNED object return `r` after pack
  - `CGenHelper.renderCallWrapperDestroyStmt(...)` destroys destroyable non-object wrapper locals only

### Receiver Value Terminology

- **Receiver Value** means the final C argument expression used as the receiver (`self/this`) when emitting a method call or property getter/setter call.
- It is not always the same as the original LIR variable:
  - It can be a direct variable expression (for example `$obj`).
  - It can be an owner-aligned expression after safe upcast/cast (for example `&($child->_super)` or `(godot_Node*)...`).
- Receiver Value is an argument-shape concept, not an ownership-lifecycle concept:
  - Determining Receiver Value only decides _which pointer expression to pass_.
  - `own/release/destroy` rules are handled by lifecycle/slot-write logic, not by receiver rendering.

Conventions:

- Always resolve owner first, then render Receiver Value against owner static type.
- For object receiver alignment, backend must use shared helper paths (`renderReceiverValue` / `renderOwnerReceiverValue`) to avoid conversion drift across generators.
- When receiver type equals owner type, pass `valueOfVar(receiverVar)` directly.
- When receiver type differs from owner type, verify assignability first (`ClassRegistry#checkAssignable`), then use `valueOfCastedVar(...)`.
- Fail fast on non-assignable receiver/owner pairs with instruction context included in error text.

Object category rules:

- GDCC -> GDCC owner:
  - Use safe `_super` chain upcast emitted by `valueOfCastedVar(...)` (no raw C cast fallback).
- GDCC -> ENGINE owner:
  - Convert GDCC pointer to Godot pointer using generated helper path first, then cast to owner engine pointer type.
- ENGINE -> ENGINE owner:
  - Use owner-type pointer cast emitted by cast helper path.
- Unknown object (no class metadata):
  - This is not an owner-aligned receiver path.
  - `LoadPropertyInsn` / `StorePropertyInsn` may still fall back to the ordinary
    `godot_Object_get` / `godot_Object_set` thin wrappers.
  - These wrappers do not expose a valid flag or any other success signal, so they
    must not be used as the frontend `DYNAMIC member` route. Runtime-open member
    access must lower to `VariantGetNamedInsn` / `VariantSetNamedInsn`, whose Java
    instruction generators emit the observable `r_valid` checks.

### Implementing a New Instruction Generator

- Each instruction generator implements `CInsnGen`, for those who wants to use FreeMarker templates, they can extend `TemplateInsnGen`.
- Always remember to do full validation first. If there are error, throw a `InvalidInsnException(String func, String block, int index, String insn, String reason)`.
- `helper.context().classRegistry()` gives access to the class registry that can be used to lookup class information.
- CGenHelper has many helper functions to generate C code snippets, read all the code and use them when possible.
- When generating variable assignments in C code, always check the followings:
  - If the result variable exists and its type is compatible with the assigned value type. (`ClassRegistry#checkAssignable` helps)
    - By default, non-object built-in types are compatible only when exactly the same type.
    - For engine types and GDCC types, compatibility includes inheritance upcast.
    - `ClassRegistry#checkAssignable` globally supports limited container covariance:
      - `Array[T]` -> `Array` / `Array[Variant]`
      - `Array[SubClass]` -> `Array[SuperClass]`
      - `Dictionary[K, V]` -> `Dictionary` / `Dictionary[Variant, Variant]`
      - `Dictionary[K1, V1]` -> `Dictionary[K2, V2]` when both key/value directions are assignable.
    - Always remember: a GDExtension / raw-ABI helper that returns an object produces a raw `godot_Object*` /
      `GDExtensionObjectPtr`. Capture it into the destination fat pointer with `<Type>_fat_ptr_from_raw(...)`
      (ownership-neutral representation change); do not store the bare raw pointer in internal object slots.
- For object slot writes, ownership comes from producer provenance, not from the target slot shape alone:
  - fresh function/method/constructor/property-init helper results are `OWNED`
  - reads from existing storage (`local` / `parameter` / `field` / property / index / `self`) are `BORROWED`
  - ptr conversion (`gdcc_object_from_godot_object_ptr(...)` / `gdcc_object_to_godot_object_ptr(...)`) is representation-only and does not change ownership
- The canonical object slot write order is:
  1. capture old value when this is an overwrite route
  2. assign new value after ptr conversion if needed
  3. retain the new value only when RHS is `BORROWED`
  4. release the captured old value
- Do not blanket `try_own_object`/`own_object` the new object value for every object assignment.
  `OWNED` RHS must be consumed directly, otherwise fresh call results leak an extra reference.

### Lifecycle

- `gdcc_object_from_godot_object_ptr(...)` and `gdcc_object_to_godot_object_ptr(...)` are ownership-neutral.
  They only change pointer representation and must not be treated as retain/release boundaries.
  Converting an `OWNED` object value does not force an extra retain, and converting a `BORROWED` value
  does not upgrade it; the later slot write / return publish decides whether retain is needed.
- When construct a `Variant` from an object, the new `Variant` owns the object, so you do not need to call `try_own_object` or `own_object` again.
- `try_own_object`, `try_release_object` are safe to use on non-ref-counted objects, they will do nothing in that case, but always use non-try version if you are 100% sure the object is ref-counted for better performance.
- The `try_*` helpers decide RefCounted-ness via the ObjectID reference bit (bit 63), not a ClassDB class-name query. They take the validated live Godot object ptr plus the fat pointer's cached `instance_id`: `try_own_object(<T>_fat_ptr_live_object(v), v.instance_id)`. The ID must come from the fat pointer, never recovered from a possibly-freed raw ptr.
- `own_object` and `release_object` receive only the Godot object ptr (single argument); the `try_*` variants additionally receive the `instance_id`. None of them accepts a GDCC object ptr, so remember to pass helper-converted Godot object ptr instead of raw `gdcc_object`.
- `try_destroy_object` is used to destroy an object that we own, if an object is ref-counted it is the same as `try_release_object`, if it is not ref-counted, it will be actually destroyed. It also takes `(live ptr, instance_id)`; the reference bit selects release vs destroy.
- Call lifecycle functions on `NULL` is safe, they will do nothing in that case, so you do not need to check if the pointer is `NULL` before calling lifecycle functions.
- Object return publishing is modeled as writing `_return_val`:
  - borrowed source -> retain at `_return_val`
  - owned source -> consume directly into `_return_val`
  - do not add a blanket retain step for all returns at function end
- `__finally__` auto-cleanup is limited to managed local slots.
  It cleans up slots the current function still owns, not arbitrary object values that happen to be live.
  `_return_val`, moved-out return sources, `ref` locals, and definite non-`RefCounted` locals are outside that blanket cleanup set.
- Explicitly reject these maintenance shortcuts:
  - “retain every object return once before function exit”
  - “release every object slot once at function exit”

### Lifecycle Provenance Restrictions

- `destruct`, `try_own_object`, `try_release_object` are controlled lifecycle instructions and must carry valid provenance (`AUTO_GENERATED`, `INTERNAL`, `USER_EXPLICIT`, `UNKNOWN`).
- Backend precondition: lifecycle provenance validation has already run before generators emit C.
- Generator-level fail-fast:
  - `DestructInsnGen` rejects `AUTO_GENERATED` outside `__finally__`.
  - `OwnReleaseObjectInsnGen` rejects `AUTO_GENERATED`.
  - In strict mode, `UNKNOWN` lifecycle provenance is rejected.
- Practical guidance:
  - Use `USER_EXPLICIT` only for frontend-lowered explicit user lifecycle intent.
  - Use `INTERNAL` only for compiler internal/temp variable maintenance.
  - Do not hand-inject lifecycle instructions in external IR without provenance-aware validation.

### Slot Write Consolidation

- Keep object and non-object slot writes separated by semantics:
  - Objects follow ownership rules (`capture old -> assign(convert ptr if needed) -> own only for BORROWED -> release captured old`).
  - Non-objects follow value-lifecycle rules (`prepare/copy rhs -> destroy old (if needed) -> assign`).
- For non-object writes, prefer a single Builder helper (for example `emitNonObjectSlotWrite`) used by both `assignVar` and `callAssign` result assignment paths.
- The consolidation above is a maintenance refactor only:
  - Do not change copy/destroy behavior.
  - Do not implicitly introduce copy-elision in this refactor.
  - Preserve `__prepare__` first-write behavior (no old-value destroy).
- Risk-guard conventions for this refactor:
  - `emitNonObjectSlotWrite` must not manage `markTargetInitialized` (target state stays in callers).
  - `emitNonObjectSlotWrite` must not declare/destroy temps (temp lifecycle stays in callers).
  - Keep non-object `_return_val` write in `returnValue` as direct assignment to avoid coupling return-slot flow with assign/callAssign target-state hooks.

### Temporary Variables (CBodyBuilder)

- `TempVar` carries its own mutable initialization state.
- There are two declaration forms:
  - Declaration only (`T tmp;`) for out-parameter style initialization.
  - Declaration with initializer (`T tmp = ...;`) for expression materialization/copy staging.
- `assignVar` / `callAssign` must treat **uninitialized TempVar target** as first-write:
  - Skip old-value destroy/release.
  - Perform normal assignment conversion and new-value ownership handling.
  - Mark the temp as initialized after write.
- `destroyTempVar` only destroys initialized temps, then marks them uninitialized.
- The backend does **not** enforce a global read-before-init check for temps:
  - Some APIs intentionally require passing pointers to uninitialized storage for initialization.

### `__prepare__` / `__finally__` Control Flow

- The backend inserts two special basic blocks: `__prepare__` and `__finally__`.
- In `__prepare__`, all IR-declared non-ref variables are treated as uninitialized at first, and we have to init them in this block.
  - Assignments in `__prepare__` must not destroy old values.
- In non-`__finally__` blocks, `return` and `returnValue` do not emit a real `return`.
  - For non-void functions, the return value is assigned to an implicit `_return_val` variable.
  - Control flow then jumps to `__finally__`.
- Only `__finally__` emits the actual `return` statement.
  - For non-void functions, the only valid backend-IR terminator in `__finally__` is `ReturnInsn("_return_val")`.
    Direct `ReturnInsn(<user-var>)` in `__finally__` is rejected by control-flow validation so object returns
    cannot bypass the `_return_val` publish boundary.
- For non-void functions, `_return_val` is declared at the top of the `__prepare__` block.
  - `_return_val` does not require automatic destruction.
- Once `_return_val` is written, a goto to `__finally__` is emitted immediately, so `_return_val` is always live until the end of the function, and its value is published through return flow.
  - What's more, `_return_val` is never written twice since `__finally__` block directly returns after reading `_return_val`.

### Property Init Helper Ownership

- `LirPropertyDef.initFunc == null` remains the normal state where backend owns property default helper synthesis; the additional exception is the onready default helper `_onready_field_default_<prop>` synthesized for onready properties that carry a source initializer (see `doc/module_impl/backend/onready_class_implementation.md`).
- Once `initFunc` points at a named helper, backend treats it as a fully lowered executable helper and never tries to repair or synthesize its body.
- The constructor no longer inlines `self->prop = Class_<init_func>(self);`; it dispatches through per-property apply helpers — `<C>_class_apply_property_init_<prop>` for ordinary properties and `<C>_class_apply_property_default_<prop>` for onready properties with a source initializer — and each apply route enforces a hard precondition on the init helper it calls:
  - the helper is hidden/internal
  - the helper returns exactly the property type
  - the helper takes exactly one owning-class `self` parameter
  - the helper already has real basic blocks and a valid entry block
- Missing helper, shell-only helper, or helper-signature drift must fail fast before backend starts grafting `__prepare__` / `__finally__` or rendering templates.

### Default Argument Values

All possible default values in Godot 4.5.1:

```
Transform2D(1, 0, 0, 1, 0, 0), RID(), -99, "0000000000000000000000000000000000000000000000000000000000000000", Color(0, 0, 0, 0), PackedVector2Array(), 0.08, "20340101000000", "Alert!", PackedVector3Array(), 20.0, 90, ",", "20140101000000", 50, 32767, -1, 15, 16, "application/octet-stream", PackedColorArray(), 65536, PackedFloat32Array(), 2000, 65535, 4294967295, 163, 120, 0, 1, 2, 3, 1.0, Vector2i(0, 0), null, 4, 400, 5, PackedInt64Array(), 1024, 6, 5.0, true, Callable(), "", Vector2(1, 1), Array[StringName]([]), "UDP", &"Master", Array[Plane]([]), Array[RID]([]), 8192, 1000, 0.001, 0.75, Vector2(0, -1), PackedByteArray(), Vector2(0, 0), "CN=myserver,O=myorganisation,C=IT", PackedStringArray(), "*", 30, Array[Array]([]), Transform3D(1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0), 32, PackedInt32Array(), Color(0, 0, 0, 1), Vector3(0, 1, 0), [], {}, Rect2i(0, 0, 0, 0), Vector2i(-1, -1), Vector2i(1, 1), &"", "•", "endregion", false, "region", 0.01, Array[RDPipelineSpecializationConstant]([]), "None", 264, 100, 0.0, Color(1, 1, 1, 1), 0.1, -1.0, Vector3(0, 0, 0), "InternetGatewayDevice", 0.2, 2.0, 500, Rect2(0, 0, 0, 0), 4.0, 0.8, NodePath("")
```

- For float and int, generate C literals directly.
- For `"..."` and `&"..."`, generate `GD_STATIC_S(u8"...")` and `GD_STATIC_SN(u8"...)` respectively.
- For `null`, generate `NULL`.
- For non-object type constructor, `ConstructInsnGen` delegates builtin/container construction to
  `CBuiltinBuilder`.
  - Regular builtin constructors are selected by exact `ExtensionBuiltinClass` constructor metadata
    after frontend lowering has materialized any accepted argument boundary. The generated symbol is
    `godot_new_<Type>[_with_<argType>...]`.
  - `Packed*Array` constructors do NOT use `godot_new_Packed*` symbols; they route to the whitelisted
    `gdcc_packed_ref.h` helpers: zero-arg and default values -> `gdcc_packed_<slug>_new_empty`, same-family
    argument -> `gdcc_packed_<slug>_new_copy` (independent new array), `Array` argument ->
    `gdcc_packed_<slug>_new_from_array`. Other combinations fail closed on constructor metadata validation.
  - `Transform2D`, `Transform3D`, `Basis`, and `Projection` may use GDCC-owned helper-shim constructor
    signatures when Godot API metadata has no exact constructor surface but the binding
    naming contract already exposed the helper.
  - Typed `Array` / `Dictionary` construction first uses the plain container value, then calls the
    typed constructor with a real nil `Variant` script carrier. Backend must not replace this with a
    null pointer shortcut.
- For object constructor route (`construct_object` / frontend `.new(...)` object target):
  - Engine classes: call `godot_new_XXX()` directly. When the engine target definitely inherits
    `RefCounted`, the module-local constructor wrapper (`engine_method_binds.h.ftl`) must call
    `gdcc_ref_counted_init_raw(object, false)` after `godot_classdb_construct_object` so the returned
    raw pointer is OWNED at refcount=1 (aligned with GDCC create paths). Non-`RefCounted` engine
    classes stay plain construct without `init_ref`.
  - GDCC classes: call generated `XXX_class_create_instance(...)` directly. For non-`RefCounted`
    gdcc classes this remains `XXX_class_create_instance(NULL, true)`. When the GDCC target
    definitely inherits `RefCounted`, generated C constructor call sites must use
    `XXX_class_create_instance(NULL, false)` first, then wrap that external create call with
    `gdcc_ref_counted_init_raw(..., true)` before the result enters the existing object slot write /
    pointer-conversion path. The generated `*_class_create_instance(...)` itself stays a raw
    native-object allocation/binding helper and must not perform the external RefCounted init on
    behalf of every caller. When the same GDCC `RefCounted` class is instantiated by Godot engine
    entry points or by GDScript, Godot itself is responsible for initializing the reference count
    as part of its own creation path. GDCC custom constructors themselves remain zero-arg only;
    parameterized custom constructor routes are blocked in frontend compile mode.
- For `$"..."`, generate NodePath constructor with utf8_chars.

### Extension Type Metadata Parsing Ownership

- `parseExtensionType` is now a thin backend wrapper over the shared scope-layer parser.
- Resolver/generator code that only needs current shared-normalized extension metadata must reuse `CGenHelper.parseExtensionType(...)` instead of defining local parsing forks.
- Required normalization behavior remains:
  - `enum::...` / `bitfield::...` -> `int` as the shared-normalized script type
  - `typedarray::Packed*Array` -> `GdPacked*ArrayType`
  - non-packed `typedarray::T` -> `GdArrayType(T)`
  - `typeddictionary::K;V` -> `GdDictionaryType(K, V)` when both leaves stay flat
  - malformed or unsupported text -> fail fast
- This type normalization does not narrow extension API enum values. Metadata `values[].value` fields stay Godot int64
  (`long` in Java) and backend static loads emit decimal `godot_int` literals without Java `int` truncation.
- Top-level `global_constants[]` follows the same int64 carrier rule. It is consumed as Godot `@GlobalScope`
  value metadata through `ExtensionAPI.globalConstants()` / `ClassRegistry`, not by re-reading JSON or by
  treating the constant name as a type-meta owner.
- shared parsing `typeddictionary::K;V` does not collapse the dedicated backend contract:
  - nested typed leaves still fail fast
  - outward `hint / hint_string / runtime gate` rules still belong to the typed-dictionary ABI contract

### Validation Logic

- `CBodyBuilder` and `CBuiltinBuilder` is only for generating code, they are NOT responsible for validating IR correctness, so they should assume the IR is already valid and throw `InvalidInsnException` when they encounter invalid IR.
- The validation responsibility is on the instruction generators, they should validate all aspects of the IR and throw `InvalidInsnException` when the IR is invalid, so that the backend can fail fast and avoid generating invalid C code.
- For function calls, the instruction generator should validate before calling the builder.

### String-like Literal Payload Contract

- String-like LIR literals are backend input contracts and must already carry normalized runtime payloads.
- Raw source lexeme belongs to frontend/parsing surface, not backend decode responsibility; do not reintroduce consumers that silently accept both lexeme and payload.
- Backend string-like literal materialization must stay payload-only:
  - ordinary `String` payload is consumed as-is
  - clearly detectable bad `StringName` lexeme shape must fail fast instead of being silently repaired
