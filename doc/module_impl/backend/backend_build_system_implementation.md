# 后端构建系统

## 文档状态

本文档是 native 构建系统（`gd.script.gdcc.backend.c.build` 包）当前实现的事实源，面向后续工程：只描述当前状态、架构合同与约定，不保留实施过程记录。本文档取代已归档的
`native_build_acceleration_plan.md`（历史内容可从 git 历史查阅）。

相关文档：

- `doc/gdcc_c_backend.md`：C 后端总览，是 Native Compiler Cache 与 PCH Cache 的合同源头（缓存目录解析、PCH key
  组成与自愈协议）。本文档从构建管线侧引用其结论，不重复定义。
- `doc/gdcc_runtime_lib.md`：runtime C 源码（`godot_binding.c`、`minicoro.c`、`gdcc_coroutine.c`、`gdcc_hrx.c`）的内容与宏配置合同。
- `doc/module_impl/backend/tinycc_compiler_implementation.md`：`TinyCcCompiler`（libtcc FFM 后端）的
  bundle、对象缓存、取消/日志与平台合同事实源；本文档 §3.4 只登记差异。

## 1. 范围与职责边界

- `CProjectBuilder`：项目级编排——include 树提取、generated files 写入、native 输入收集、按 `CProjectInfo.getCCompilerKind()`
  逐轮选择已注册的 `CCompiler` 实现并调用之、记录 `CBuildResult.Timing`。无参构造注册 JustClang、zig 与 tinycc 三种实现；单参构造为忽略
  kind 的强制编译器（既有测试语义）。`CCompilerKind.defaultFor(targetPlatform)`
  按目标平台提供默认值（六个桌面目标和 [Web 目标](wasm_target_implementation.md#21-目标与入口)使用 JustClang，其余使用
  Zig），与优化级别无关。
- `ZigCcCompiler`：`CCompiler` 的 zig 实现——逐 TU（translation unit）编译为 object + 一次链接的两阶段构建，含 zig
  缓存、PCH、并行、取消与日志合并。
- `JustClangCompiler`：内置 Clang/LLD，见 §3.4。
- `TinyCcCompiler`：`CCompiler` 的 tinycc 实现——libtcc 经 FFM 在 JVM 进程内逐 TU 产 object（`TCC_OUTPUT_OBJ`，按 TU
  内容寻址缓存）并由新 state 一次链接；无子进程、无 PCH、无 PDB。bundle 安装、FFM 生命周期、对象缓存、取消与平台合同的事实源为
  `tinycc_compiler_implementation.md`。
- `ZigUtil`：zig 工具链发现（`findZig`）与版本探测（`findZigVersion`）。
- `CCompiler` 保留原签名，另有传入协程标志和 Web 预算的重载。构建目标决定运行库和编译宏，不改变 API module 级串行合同。

## 2. 总体架构

`ZigCcCompiler.compile(...)` 的一轮构建（round）按以下顺序执行：

1. zig 发现（找不到则失败返回，日志 `Zig executable not found on PATH or known locations`）；空 `cFiles` 直接失败。
2. 获取 per-project 构建锁（见 §5.4），锁等待可中断。
3. 解析输出路径、cache root、zig target、LTO 模式。
4. PCH 准备（probe/构建/自愈，见 §4）。
5. 每个 `.c` 一个 TU slot，并行编译为 object（见 §5）。
6. 全部 TU 成功后按 `cFiles` 顺序一次链接；链接成功且输出文件存在才返回成功。
7. TU 失败：不启动链接，按 §6 合同合并日志返回失败；链接失败：按 §6 合并（含链接段）。中断或进程无法启动走固定
   `Failed to run zig: ...` 通道（见 §5.3），不合并 Command 段。

桌面的 native 输入顺序（`CProjectBuilder.buildProject()`）：

1. 本轮生成的 `.c`（当前为 `entry.c`）；
2. `<includeRoot>/godot/godot_binding.c`；
3. `<includeRoot>/gdcc/minicoro.c`；
4. `<includeRoot>/gdcc/gdcc_coroutine.c`；
5. `<includeRoot>/gdcc/gdcc_hrx.c`。

Web 只取前两项；当 `CCodegen.hasCoroutineFunctions()` 为真时再加入第 3、4 项（包括仅 lambda 含 `await` 的模块）。
Web 不编译 HRX。源文件即使留在共享 include 目录，也不会因此进入链接。

`CProjectBuilder` 在 `initProject()` 和每次 `buildProject()` 时按 `projectInfo.godotVersion()` 提取资源。
`src/main/c/codegen/` 下的 `template/` 与 `include_common/gdcc/`
由所有目标共用，只有[生成绑定](godot_binding_implementation.md)按目标拆分：

| 编译目标  | `<includeRoot>/gdcc` 来源 | `<includeRoot>/godot` 来源 | 共享目录后缀 |
|-------|-------------------------|--------------------------|--------|
| 4.5.1 | `include_common/gdcc/`  | `include_451/godot/`     | `451/` |
| 4.8.0 | `include_common/gdcc/`  | `include_480/godot/`     | `480/` |

`includeRoot` 优先使用可用的 `GDCC_SHARED_INCLUDE/<后缀>`。其次，若项目父目录已有 `shared-include/`，则使用其下的 `<后缀>/`
。最后回退到项目内的 `include/`。环境变量填写共享根目录，后缀由构建器追加；相对路径以进程工作目录为基准。
`setIgnoreSharedInclude(true)` 强制使用项目本地目录。

共享目录按目标隔离，避免并行构建覆盖同名头文件。项目本地目录不分版本，切换目标时按内容更新。内容相同的文件保留
mtime（§4.4），变更通过临时文件原子替换。

`TinyCcCompiler` 的轮次结构（锁序、FFM 状态生命周期、缓存与自愈、日志/取消形态）见 `tinycc_compiler_implementation.md`；§3-§7
的命令、并行、进程注册表、buildLog 合并与产物合同以 zig 管线为描述对象，tinycc 管线的差异汇总于 §3.4。

## 3. 编译与链接命令合同

### 3.1 命令形态

per-TU 编译（每个 `.c` 一条）：

```text
zig cc -target <zigTarget> -std=c23 -fPIC [-flto=thin|-flto] <-O0|-O2>
       -Wno-macro-redefined -Wno-pointer-sign -c -I<includeDir>...
       [-include-pch <pchPath>] -o <objPath> <cFile>
```

链接（一轮一次）：

```text
zig cc -target <zigTarget> -shared [-flto=thin|-flto -O2]
       -o <outputPath> <objPath...>
```

- `-I`/`-std`/`-fPIC`/`-c` 只出现在编译类命令；`-shared` 只出现在链接命令；两者共享同一 `-target`、同一
  `ZIG_LOCAL_CACHE_DIR`/`ZIG_GLOBAL_CACHE_DIR`（分别为同一 cache root 下的 `local`/`global`）与同一工作目录（
  `CProcessLauncher` 对每个子进程设置 `directory(projectDir)`）。`ZIG_CACHE_DIR` 不是 Zig 支持的本地缓存覆盖变量。
- `languageFlags(ltoMode, opt)` 是 TU 编译、PCH 构建、PCH probe、PCH key 的统一 flag 来源；PCH 构建命令使用同一
  `languageFlags` 但不带 `-c`，形态为
  `zig cc -target <zigTarget> <languageFlags> -I<includeDir>... -x c-header <prefix.h> -o <pchPath>`。
- object 路径固定为 `<projectDir>/obj/<debug|release>/<zigTarget>/<index>_<fileName>.o`，`<index>` 为 `cFiles` 下标，用于同名
  `.c` 消歧。
- 链接输入只使用本轮按 `cFiles` 顺序生成的 object 绝对路径列表：禁止 glob `obj/`、禁止以"object 已存在"跳过编译；每个 TU
  每轮都执行 `zig cc -c`，缓存复用完全交给 zig 内容缓存。stale object 永远不进入链接。该「每轮重编」纪律仅约束 zig 管线；tinycc
  管线按 TU 内容寻址缓存跳过未变动 TU（见 §3.4 与 `tinycc_compiler_implementation.md`）。

### 3.2 LTO 决策（优先级从高到低）

1. ABI 替换构建：无 LTO，不进入 full LTO 回退；
2. macOS target（`x86_64-macos-none` / `aarch64-macos-none`）：无 LTO，不进入 full LTO 回退；DEBUG 的 TU 使用 `-O0`，RELEASE 的
   TU 保留 `-O2`，链接不带 LTO 或 `-O` 参数；
3. DEBUG：无 LTO（`-O0`）；
4. target 命中 `THIN_LTO_UNSUPPORTED_ZIG_TARGETS`：RELEASE 回退 `-flto`（full LTO）；当前该集合为空；
5. 其余 RELEASE：`-flto=thin`（编译与链接同带，链接随 LTO 带 `-O2`）。

macOS 禁用 LTO 的原因是 Zig 0.15.2 的驱动不为 Mach-O 启用 LLD，而 thin/full LTO 都要求 LLD；`-flto=thin` 和 `-flto`
均会在编译配置阶段报 `LTO requires using LLD`，不能通过回退 full LTO 解决。这是该版本 Zig 的集成限制，并非上游 LLD 不支持
Mach-O；策略按目标平台生效，与构建主机无关。

决策由 package-private 静态方法 `resolveLtoMode(...)` 给出，ThinLTO 不兼容 target 必须由命令级测试（
`ZigCcCompilerCommandTest`）锁定，不得通过链接失败反推。

### 3.3 target 已知限制

- Windows 声明 target 统一为 `x86_64-windows-gnu` / `aarch64-windows-gnu`，不依赖 MSVC SDK。GDExtension C 边界与 Godot
  Windows 加载器依据见 `doc/gdcc_c_backend.md` 的 Windows ABI。
- CI 与完整分发固定使用 Zig 0.15.2。Zig 0.16.0 存在 Windows GNU/LTO `zigc` weak-symbol 链接 bug（`frexpf`/`frexpl`/`modfl`
  等 undefined；[Zig #31958](https://codeberg.org/ziglang/zig/issues/31958)），不应概括为 GNU ABI 不支持 LTO。该工具链限制不改变公共
  LTO 策略。
- Android 需要 NDK/Bionic，真实链接测试受 sysroot 限制；Release LTO 决策不变。
- `web-wasm32` 不是 zig 目标。显式选 zig 或 TinyCC 会在查找工具链之前失败并提示改用 JustClang。
- `macos-x86-64` / `macos-aarch64` 产出 `lib<name>.dylib`，不启用 LTO（见 §3.2）。Zig 0.15.2 自带 Darwin libc 链接桩；当前编辑器插件的
  C ABI/系统库依赖可从 Linux x64 和 Windows x64 交叉链接，不需要额外 Darwin sysroot。这不保证额外 Apple framework
  的链接。两种架构的无 LTO 命令和 RELEASE `-O2` 由 `ZigCcCompilerCommandTest` 覆盖，插件五平台分发使用 JustClang，不能验证
  Zig 的 macOS 交叉链接；`ZigCcCompilerCrossTargetSmokeTest` 聚焦 Linux/Windows 的 LTO 链接。
- zig cc 拒绝透传 `-Wl,--thinlto-cache-dir`/`-fthinlto-cache-dir`，因此 ThinLTO 链接后端无法跨构建缓存；不直接驱动
  `zig ld.lld`（见 §9 后续方向）。

### 3.4 进程内后端差异登记

`JustClangCompiler` 默认在进程内串行使用 Clang/LLD。上限大于 1 时，项目间共享常驻工作进程，项目内可并行编译多个 TU。Debug 缓存
`.o`，Release 缓存 ThinLTO `.bc`，使用 `CObjectCache` 的独立 `justclang-obj`
目录。配置、取消、失效恢复和缓存见 [JustClang 合同](justclang_compiler_implementation.md)。

Web 自动选择 JustClang 的 `WASM32_EMSCRIPTEN`。每个 TU 都带两项内存预算，参与对象缓存键；链接结果不缓存。
含协程时在链接后调用 Asyncify。`WasmSideModule` 校验导入、非共享内存和导出后才原子替换 `.wasm`。
详见 [Web 编译与链接](wasm_target_implementation.md#24-编译与链接)。以下为 TinyCC 差异。

`TinyCcCompiler` 与 zig 管线同为逐 TU object + 一次链接的两阶段构建，但编译与链接均为 JVM 进程内 libtcc FFM
调用，不派生子进程。相对本章其余合同的差异：

- 逐 TU 独立 state 产 `TCC_OUTPUT_OBJ` object（tcc 的 object 恒为 ELF，含 Windows 目标），按 TU 内容寻址缓存于
  `<cacheRoot>/tcc-obj/`；命中 TU 整段跳过编译，其诊断不再重现。缓存键组成、原子发布、链接期自愈恰好一次与降级哲学的完整合同见
  `tinycc_compiler_implementation.md`。
- §5.2 的进程注册表与 §5.3 的「销毁子进程」语义不适用；tinycc 取消为合作式断点（项目锁等待、全局锁等待、每个 TU
  前、链接期自愈重编前、最终输出前），固定通道 `Failed to run tcc: interrupted`（完整合同见
  `tinycc_compiler_implementation.md` §6）。
- §6 的 `Command:` 段不存在（无子进程 argv）；诊断由 libtcc error 回调携带 `file:line:` 前缀合并；buildLog 追加缓存统计行
  `[gdcc] tcc object cache: <hits> hits, <misses> misses` 与降级行
  `[gdcc] tcc object cache unavailable this round: <reason>`。
- §5.4 的项目构建锁共用；tinycc 另有进程级全局锁串行化全部 libtcc 调用，锁序固定为项目锁 → 全局锁，两级等待均可中断。
- 无 PCH、无 PDB、无 LTO；`optimizationLevel` 不改变 tinycc 编译 flag，DEBUG/RELEASE 共享缓存条目，仅输出基名不同。
- 平台支持集 `{LINUX_X86_64, WINDOWS_X86_64, LINUX_AARCH64, MACOS_AARCH64}`，host == target；其余平台快速失败并指引改用
  zig。

## 4. PCH 使用（构建管线侧）

PCH 的完整合同（key 组成、布局、自愈协议）以 `doc/gdcc_c_backend.md` 的 PCH Cache 章节为准；本节只列构建管线侧的实现要点：

- 布局：`<cacheRoot>/pch/<key>/{gdcc_godot_prefix.h, gdcc_godot_prefix.pch, .ready}` 三者齐全才可消费；key 为 SHA-256 截断前
  16 字节（32 个 hex 字符），输入含 zig 版本、resolved zig target、完整语言 flags（含 `-O` 与实际 LTO token）、保序 include
  目录列表及每个目录的归一化绝对路径与目录树内容哈希（length-prefixed 拼接防歧义）。`GodotVersion`/`REAL_T_IS_DOUBLE` 不进
  key，由头文件内容哈希覆盖。
- 前缀头内容固定为 `#include <godot_binding.h>\n`；`-include-pch` 白名单仅 `entry.c`、`godot_binding.c`、
  `gdcc_coroutine.c`、`gdcc_hrx.c`，`minicoro.c` 明确排除（它不包含 `godot_binding.h`）。
- 前缀头安装到最终路径后 mtime 归一为 `Instant.EPOCH`，避免 zig 缓存回放旧 PCH 时触发 clang 的 mtime 校验。
- 消费前 probe：在并行 TU 启动前以完整 TU flags、同一 registry/工作目录/`ZIG_*_CACHE_DIR` 执行；probe 源内容与文件名带轮次唯一后缀，防止
  zig 内容缓存回放陈旧 probe 结果。
- 自愈：已安装 PCH probe/校验失败时删除该 key 条目并最多重建一次；构建、安装、probe、版本探测或 include 树哈希失败一律只回退本轮无
  PCH，不使构建失败。
- 回退时日志首行固定为 `[gdcc] PCH unavailable this round: <reason>`。
- 任一 TU 诊断命中 PCH 拒绝标记（`precompiled file`/`precompiled header`/`-include-pch`/`pch file`/`ast file`）时，整轮去掉
  `-include-pch` 重编，日志首行固定为
  `[gdcc] zig rejected the PCH during TU compilation; the whole round was retried without -include-pch`；禁止 PCH/no-PCH
  object 混链。当前实现先完成同批 TU 再做整轮重试（probe 先行下该路径理论不可达）；在发现首个拒绝时立即销毁其余 TU 需要
  attempt 级进程注册表，未实施。
- `ResourceExtractor` 的内容比较跳过是 PCH 可复用性的前提：runtime 头文件 mtime 不因重复提取而变化。外部仅改 mtime
  的极端情况由回退路径兜底（安全降级，永不失败构建）。

## 5. 并行、进程注册表与取消

### 5.1 TU 并行

- 并行度 `Math.clamp(Runtime.getRuntime().availableProcessors(), 1, cFiles.size())`，固定大小虚拟线程池（线程名
  `gdcc-zig-tu-*`）。
- 所有已启动 TU 运行到结束；单个 TU 失败不取消兄弟 TU（失败收集语义）。worker 的未检查异常（`ExecutionException`）触发整轮取消。
- TU 结果按完成序收集以及时观察异常；日志按 `cFiles` 输入序合并。

### 5.2 进程注册表

- `CProcessRegistry`（package-private）提供 `register(process)` 与 `cancelAndSnapshot()`，两者在同一监视器下互斥；
  `cancelAndSnapshot()` 先置 closed 再返回已登记进程，一次性生效；closed 后的 `register()` 立即 `destroyForcibly()`
  该进程。每轮构建创建新实例。
- 注册范围覆盖 TU 编译、PCH 构建、PCH probe、链接与 `zig version` 探测。
- `CProcessLauncher`（package-private 函数式接口）是全部子进程的启动缝：默认实现 `processBuilder()`；只有进程完全无法启动才抛
  `IOException`，返回即视为已启动（`ProcessBuilder.start()` 的不可中断窗口由 closed-register 销毁迟发进程兜底）。

### 5.3 取消与中断

- `compile()` 捕获 `InterruptedException`：关闭 registry、销毁已登记进程、`shutdownNow()` executor、不可中断地等待全部
  worker 终止、输出 reader 有界 join（1 秒）、恢复线程 interrupt 状态，返回 `success=false` +
  `Failed to run zig: interrupted` + 空 artifacts，不合并 Command 段。中断绝不落入 PCH 回退通道；进程完全无法启动（
  `IOException`）同样走固定 `Failed to run zig: <message>` 通道。
- 已排队未启动的 TU 不会迟启动；链接尚未启动时不启动链接（中断发生在链接 `waitFor` 之后时，已启动的链接进程由 registry 销毁）。
- `ZigUtil.findZigVersion()` 遵循同一中断语义；只缓存成功结果（失败/中断/空输出不缓存）；冷缓存允许并发重复探测，第一个成功值经
  `synchronized` 发布（`volatile` 读取）。`findZig()` 的成功路径进程内缓存、负结果不缓存。
- API 层：`cancelCompileTask()` 在 `BUILDING_NATIVE` 阶段映射为 `CANCELED`；普通失败映射 `FAILED`+`BUILD_FAILED` 并透传
  buildLog。

### 5.4 项目构建锁

- 静态 `ConcurrentHashMap<Path, ReentrantLock>`（key 为归一化绝对路径），`lockInterruptibly()` 覆盖整轮。`CProjectBuilder`
  在提取头文件和写生成文件前取得项目锁，编译器重入同一把锁并持有至所有原生读写结束。直接调用编译器仍由编译器自己加锁，调用方必须保证源码与头文件在该轮不变。
- 进程内的 include 提取另行串行化，防止共享目录初次解压的临时文件进入其他项目的缓存键。同版本相同内容不重复写入；跨宿主写入或外部修改仍须调用方隔离。
- 只协调同一 JVM 内同一 `projectDir` 的构建；跨 gdcc 进程/实例的冲突由外部启动方协调，PCH 同 key 并发写入为
  last-writer-wins（临时文件 + `ATOMIC_MOVE` rename，不支持时退化普通 rename），重复构建不得损坏条目。

## 6. buildLog 合并合同

- 成功日志只合并原始输出：PCH 前导（如有）→ TU 槽位（按 `cFiles` 序）→ 链接；空输出不添加 `Command:` 行。
- 失败日志只为**已启动**的进程输出 `Command: <argv>` + 其输出段，顺序为 PCH 回退/重试行（如有，永远最前）→ PCH 构建/probe
  段 → TU 段（按 `cFiles` 序）→ 链接段。未启动的 TU/probe/链接无 Command 段；链接失败时链接段位于全部 TU 段之后；TU
  失败或取消时无链接段。
- worker 先把输出写入按 `cFiles` 下标索引的槽位，最终统一合并；并行度不足时已启动 TU 集合可受调度影响，合同只要求已启动段按固定顺序排列。
- 输出读取失败不覆盖进程 exit code，追加 `[gdcc] incomplete compiler output: <exception>`。

## 7. 产物、命名与时序

- `CCompileResult.artifacts()`：第一项永远是最终共享库（CLI 经 `artifacts.getFirst()` 生成 `.gdextension`）；Windows 下
  `<projectDir>/<outputBaseName>.pdb` 存在时列第二；object 与 PCH 文件绝不进入 artifacts。失败时 artifacts 为空，下游不从磁盘推断。
- 输出基名 `<projectName>_<debug|release>_<architecture-lowercase>`，扩展名/前缀按 target 平台规则（Windows `.dll`
  、Linux/Android `lib*.so`、macOS `lib*.dylib`、Web `.wasm`）。
- `CBuildResult.Timing` 字段：`includeExtraction`、`codeGeneration`、`generatedFileWrite`、`compileInputCollection`、
  `nativeCompile`（覆盖全部 TU 编译 + 链接全程）、`total`。
- zig 链接直接经 `-o` 写正式产物，失败时磁盘可残留旧产物或半成品。Web 在临时文件中链接、按需变换并验证后才原子替换。

## 8. 测试约定

- 真 zig/Godot 依赖一律 `ZigUtil.findZig()` + `Assumptions` 门控；真 tinycc 依赖一律经 `TinyCcCliTestSupport`/bundle 在场
  `Assumptions` 门控（无 bundle/CLI 时跳过而非失败）。迭代期只跑定向测试，Windows 使用
  `pwsh -ExecutionPolicy Bypass -File script/run-gradle-targeted-tests.ps1 -Tests <类名>`，Gradle 必须带
  `--no-daemon --info --console=plain`。
- negative path 直调公开 `ZigCcCompiler.compile(...)`（精心构造的 `.c` 与独立 include 树），不得通过破坏 shared include/共享
  cache 构造失败。
- 性能数字是手工参考值（注明机器与 zig 版本），写入 PR 描述，不进入 CI 断言。
- 并行执行（`src/test/resources/junit-platform.properties`）：默认 `same_thread`，显式使用
  `@Execution(ExecutionMode.CONCURRENT)` 或组合注解 `@EngineTest` 的测试共享 JUnit 线程池。本机默认并行度和最大线程数均为
  8，GitHub Actions 显式设为 2。Gradle 用 `engineParallelism` 属性指定 1 至 8，并在测试 JVM 启动时将
  `gdcc.justclang.processes` 设为同一上限。不更改另行启动的 CLI 和编辑器进程的默认值。需要独立进程数的测试使用注入的会话或新
  JVM，不重置运行中的共享池。
- 并行安全约定：并发类必须逐方法 `@TempDir`、无静态可变状态；Godot 校验不得使用共享 `test_project` 目录（复制 fixture
  到独立目录）。共享 include 树（`GDCC_SHARED_INCLUDE`）可供多个并发项目复用。`CProjectBuilder` 按 §5.4
  串行提取，提取按内容比较跳过一致文件，覆写经 `FileUtil.moveReplacing`（Windows 瞬态句柄竞争退避重试）。
- 吞吐量测试：`GdScriptBenchmarkCompileTest` 标注 `@Tag("throughput")`，test 任务默认 `excludeTags("throughput")`，本地经
  `-PrunThroughputTests=true` 显式开启。
- 锚点测试类：`JustClangCompilerTest`、`JustClangCompilerIntegrationTest`、`JustClangRuntimeTest`；命令级
  `ZigCcCompilerCommandTest`（纯 Java）、`ZigCcCompilerPchTest`/`ZigCcCompilerPchKeyTest`（fake）、`ZigCcCompilerFailureTest`/
  `ZigCcCompilerIncrementalIntegrationTest`/`ZigCcCompilerCrossTargetSmokeTest`/`ZigCcCompilerPchIntegrationTest`（真
  zig）、`ZigCcCompilerProjectLockTest`、`ZigCcCompilerParallelTest`、`CProcessRegistryTest`、
  `ApiZigCcCompilerCancellationTest`、`ZigUtilTest`。tinycc 侧：`TinyCcCompilerTest`/`TinyCcCompilerIntegrationTest`/
  `TinyCcCompilerStabilityTest`/`TinyCcLibraryTest`/`TinyCcCliGateTest`/`TinyCcBundleAdmissionGateTest`（真 bundle/CLI
  门控）、`TinyCcCompilerNativeFakeTest`/`CObjectCacheTest`/`TinyCcBundleTest`（纯 Java/fake）、`TinyCcCompilerParallelTest`、
  `MinicoroTlsIsolationParityTest`、`MinicoroTlsUnloadReclaimTest`、`CrossBackendProjectLockTest`、
  `CrossBackendIncludeStabilityTest`（各测试的平台范围见 `tinycc_compiler_implementation.md`）。

## 9. 性能参考（本开发机，zig 0.16.0）

rotating_camera 示例全管线实测（44 核 Xeon E5-2699 v4）：

| 场景                             | DEBUG  | RELEASE |
|--------------------------------|--------|---------|
| 增量（仅 entry TU 变，PCH+缓存暖）       | ~310ms | ~1.1s   |
| 暖机全量（共享 zig cache 暖，新项目 PCH 冷） | ~3.9s  | ~6.5s   |
| 全冷全量（含 zig 一次性 compiler-rt 构建） | ~19.6s | ~10.5s  |

构成性事实（架构取舍依据）：

- `godot_binding.c` 聚合 TU 占编译时间 O0 约 83%、O2 约 93%，其内容只随 Godot API 版本与 gdcc runtime 变化；
- zig per-TU 内容缓存命中代价约 30-48ms，cache key 不含输出路径，同一 cache root 可跨项目复用，因此 zig 管线不自管 object
  缓存（该结论仅约束 zig 管线；tinycc 管线的 `tcc-obj` 内容寻址缓存为独立合同，见 `tinycc_compiler_implementation.md`）；
- PCH 使 entry TU 前端耗时再降约 35-40%（`godot_binding.c` 收益很小，其价值在 entry TU 与一致性）；
- 全冷构建的增量成本是 zig 一次性 compiler-rt 构建，属非常态。

## 10. 已知限制与后续方向

- cache root 无容量管理/LRU 清理；PCH 无跨进程锁文件（同 key last-writer-wins 已保证不损坏）。
- 外部仅修改 include 树 mtime（不改内容）时 clang 可能拒绝已安装 PCH：经回退路径安全降级，直到内容变化产生新
  key；根治候选（include 树 mtime 归一化、heal 期 nonce 前缀头）未实施。
- TU 拒绝 PCH 的早销毁（发现即销毁其余 PCH TU）未实施：需要 attempt 级注册表与跨 attempt 取消闭合，当前先完成同批再整轮无
  PCH 重试（probe 先行下理论不可达）。
- `ZigUtil.findByWhichOrWhere` 在 `IOException` 时会设置 interrupt 标记（语义不精确），列为候选修正。
- 后续方向（post-MVP，另行立项）：拆分 `godot_binding.c` 聚合 TU；直接驱动 `zig ld.lld` 以启用 `--thinlto-cache-dir`/
  `--time-trace`；PCH 覆盖扩展至 gdcc 树头文件；entry 级 TU 头文件瘦身（当前 `entry.h` 预处理展开约 19k 行，是 entry TU
  前端耗时主因）。
