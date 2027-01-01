# GDCC pin record for the vendored TinyCC sources

This directory holds a pinned vendor copy of the TinyCC compiler sources. It is consumed by
the bundle build scripts in `build-script/` which copy this tree into a build directory and
build there — this tree itself must never be configured or built in place.

- Upstream: `https://github.com/TinyCC/tinycc.git`, branch `mob`
- Pinned commit: `43c7708b85681a2fd4451c8a541af4494a8919b2` (`VERSION` = 0.9.28rc, 2026-10-03)
- Reproduce this tree:
  `git clone https://github.com/TinyCC/tinycc.git && git -C tinycc archive 43c7708b85681a2fd4451c8a541af4494a8919b2 | tar -x -C <dest>`
  Only the tracked content of that commit is vendored: `.git/` and every generated file
  (`config.mak`, `config.h`, `*.o`, `tcc`, `libtcc1.a`, `tccdefs_.h`, …) are excluded by
  construction.
- Deviation from the pristine tree: only build-essential content is vendored. Excluded on
  purpose (all are unused by the bundle build chain): the upstream `tests/` directory
  (self-contained suite for `make test`, which gdcc never runs), `examples/` and
  `win32/examples/` (usage demos), `.github/` (upstream CI), and the documentation-only files
  `tcc-doc.texi` + `texi2pod.pl` (the `tcc-doc.*` make targets are never invoked). Other changes
  are limited to the local patches listed below; the configure/build files are untouched.
- License: TinyCC is licensed under LGPL-2.1 (`COPYING`); some bundled parts carry different
  terms (`RELICENSING`). Both files ship with this source tree and are copied into every
  built bundle.
- Local patches:
  - `tccpp.c`: recognize `u8"..."` as a single preprocessing string token, retaining its
    prefix for stringification, token pasting and preprocessor output. When converted to a C
    token, skip the prefix and use the existing ordinary narrow-string parser unchanged.
    This is transparent prefix support, not C23 `char8_t` support or new encoding/merging rules.
    Regression coverage: `TinyCcU8StringTest` (requires a CLI rebuilt from these sources).
  - `tccmacho.c`: invoke `codesign` through `posix_spawnp` with separate arguments instead of
    an unescaped shell command. Signing launch/wait/status failures return a diagnostic and
    failure status rather than terminating the embedding process through `tcc_error`.
    Regression coverage: `TinyCcCompilerTest` (including macOS child-JVM signing recovery).
  - `tcc.h`, `libtcc.c`, `tccelf.c`, `tccasm.c`: opt-in `-Wl,-z,noexecstack` emits a read/write,
    non-executable `PT_GNU_STACK` for Linux x86-64 ELF shared libraries only. An executable
    `.note.GNU-stack` in assembled input or a linked object (including a selected archive member)
    makes the opt-in link fail. Missing notes are not interpreted; the option is for GDCC's
    controlled inputs, not a general stack-requirement detector. Without the option, output and
    linker behavior are unchanged. Other output modes retain unsupported-option diagnostics using
    the warning switches in effect at the option.
  - `tcc.h`, `libtcc.c`, `tccelf.c`, `tccpe.c`, `tccrun.c`: in the Windows DLL, use
    `_O_NOINHERIT` for `open` and the CRT `N` mode for `fopen`/`freopen`. This covers
    sources, headers, response files, objects, libraries, PE outputs, preprocessing and
    redirected input. A child launched concurrently by the host JVM must not inherit
    these handles and prevent replacement or deletion after libtcc closes its copies.
    Apply the flags at open time, not afterward. Regression coverage:
    `TinyCcLibraryTest.childStartedDuringCompilationDoesNotKeepInputsOpen`.
  - `riscv64-link.c`: tighten `R_RISCV_JAL` to signed 21-bit even offsets, add the missing
    signed 20-bit upper-offset check (after `+0x800` rounding) to `R_RISCV_CALL`/
    `R_RISCV_CALL_PLT`, and tighten `R_RISCV_PCREL_HI20`/`R_RISCV_GOT_HI20` to signed 20-bit
    page offsets so out-of-range relocations report `tcc_error_noabort` instead of wrapping.
  Update this record when changing the upstream pin or local patch list.
