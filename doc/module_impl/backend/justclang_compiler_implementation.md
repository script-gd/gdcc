# JustClang 编译后端（JustClangCompiler）

> 本文档是内置 Clang/LLD 编译后端与 C 编译器选择规则的事实源，记录当前架构、长期约定与维护边界。
> 单个类的行为细节以代码及其注释为准；修改跨组件约定时同步修订本文。

## 文档状态

- 状态：Implemented / Maintained
- 范围：`gd.script.gdcc.backend.c.build` 包中的 JustClang 组件与对象缓存、编译器选择、运行库裁剪与发布。
- 上游基线：[justclang](https://github.com/script-gd/justclang) `0.2.4`（LLVM 22.1.8、Binaryen 125），版本号只在 `build.gradle.kts` 定义一次。
- 关联文档：
  - [`backend_build_system_implementation.md`](backend_build_system_implementation.md)：构建管线、项目构建锁、缓存根。
  - [`tinycc_compiler_implementation.md`](tinycc_compiler_implementation.md)：TinyCC 后端。
  - [`hot_reload_implementation.md`](hot_reload_implementation.md)：产物发布与卸载。
  - [`gd3_editor_integration_implementation.md`](../editor_addon/gd3_editor_integration_implementation.md)：插件的下载、安装、构建前同步与分发。
  - [`cli_implementation.md`](../cli/cli_implementation.md)、[`rpc_api_implementation.md`](../api/rpc_api_implementation.md)、[`json_rpc_service_implementation.md`](../api/json_rpc_service_implementation.md)：各入口的字段与取消语义。
  - [`gdcc_runtime_lib.md`](../../gdcc_runtime_lib.md)：生成 C 运行库的可移植性约定，含影响动态库卸载的 TLS 选择。

## 1. 定位与编译器选择

- Linux、macOS、Windows 的 x86_64 与 AArch64 目标以及 Web wasm32 自动选择 JustClang。RISC-V 与 Android 自动选择 zig。Web 是交叉编译目标，不是编译器宿主。
- 自动选择只看请求的目标，不看优化级别、宿主和已安装工具。显式选择优先，不做运行时降级。
- Debug 与 Release 共用一套工具链，使语言行为、诊断和产物特征一致。为此接受大型工程的 Debug 增量构建明显慢于 TinyCC，也不按工程规模切换后端。
- TinyCC 计划移除，界面文本、错误提示和用户文档都不推荐它；JustClang 不可用时的桌面备选是 zig。Web 只能使用 JustClang，显式选 zig 或 TinyCC 会在发现工具链前失败。

| API / RPC | CLI `--backend` | 自动选择 |
|---|---|---|
| `JUSTCLANG` | `justclang` | Web 和上述六个桌面目标 |
| `ZIG_CC` | `zig` | 其他目标 |
| `TINY_CC` | `tcc` | 从不，只能显式指定 |

- API 中的 `null`、编辑器和项目设置中的 `AUTO` 都表示自动选择；CLI 参数覆盖项目设置。CLI 不接受 `clang`，避免与系统 clang 混淆。
- `CProjectInfo` 中不带编译器参数的兼容构造固定使用 zig，不走自动选择。
- 可用性探测只检查宿主对应的资源是否在场、引擎是否仍有效；它不初始化后端，也不保证构建能成功。
- Windows AArch64 在映射和自动规则内，但目前不能构建该目标的本机扩展：vendored minicoro 的 AArch64 汇编使用 ELF 专用伪指令，COFF 汇编器拒绝（zig 同样失败）。该目标不修复、不测试，其宿主包只能用于交叉编译。

## 2. 架构

- `JustClangCompiler`：编排单轮构建，逐翻译单元（TU）编译并经缓存复用，最后整体链接。
- `JustClangSession.PROCESS`：宿主 JVM 共享的调度入口。按生效上限使用进程内引擎或 `JustClangWorkerPool`。
- `JustClangEngine`：native 调用的窄接口，也是单测的替换点。
- `CObjectCache`：与 TinyCC 共用的内容寻址 TU 缓存。
- `CCompilerKind`、`TargetPlatform`：选择规则与 justclang 目标映射。

先持项目构建锁，再逐次申请引擎。等待项目锁不占用工作进程。每个 TU 后释放调用许可，使并发项目能交错推进；链接必须先取得可用引擎，再检查磁盘空间和中断，最后处理旧输出与 PDB。

### 2.1 编译与链接

- Debug 产出目标文件。Release 产出带 ThinLTO 摘要的位码，由内嵌 LLD 完成 ThinLTO，各目标走同一条路径。未采用 embed-bitcode：它不支持 Mach-O，还需要额外的 IR 处理。
- 语言参数与 zig 后端保持一致，不使用 PCH。
- 不使用 LLD 的 ThinLTO 缓存，增量性能由 TU 缓存提供。大型工程的链接时间主要花在 `entry.c` 上，脚本改动总会改变它，LLD 缓存收益有限。
- 默认保留便于回溯的符号信息：Windows 生成 PDB，Linux 保留符号表但没有 DWARF；需要源码级调试时改用 zig。`stripNativeSymbols` 用于缩小分发产物。
- 桌面目标在进程内仍直接链接；分派给工作进程时，LLD 只写项目目录下的 `.gdcc-link-*` 私有目录，以免取消或超时强制退出时损坏已发布的库。保留库文件名以维持 Mach-O 安装名，用 `/pdbaltpath:` 指向最终 PDB。成功后检查所有输出和中断状态，再逐文件原子替换。DLL 与 PDB 不构成跨文件事务。
- Linux 保留符号表依赖上游把调用方参数排在链接模板之后。
- `WEB_WASM32` 使用 `WASM32_EMSCRIPTEN`，链接出 Godot Web 的动态侧模块，不使用 zig sysroot、emcc 或外部 `wasm-opt`。
  C 栈和 Asyncify 缓冲区大小作为编译参数参与每个 TU 的缓存键；最终模块不缓存。有协程（含仅 lambda 使用 `await`）才在
  链接后执行 Asyncify，保留 `_mco_main` 的原名直到变换结束。0.2.4 默认清理临时局部变量，变换后不保留调试信息。
  [Web 导入白名单](wasm_target_implementation.md#24-编译与链接)和[协程挂起边界](wasm_target_implementation.md#31-挂起边界)必须与模板和运行库一起验证。

### 2.2 TU 缓存

- 位于 `<cacheRoot>/justclang-obj/`。键覆盖工具链版本、目标、编译参数、登记的 include 树、TU 本身及其同目录头文件。缓存不追踪编译器实际读取的其他依赖，新增其他来源的输入时必须一并纳入键。
- 切回已构建的平台时，只有输入未变的编译单元能命中缓存。CLI 每轮生成的 `entry.c` 含新的 `compiled_at` 时间戳，内容变化后会重新编译。
- 修改与 TinyCC 共用的缓存部分时，不得使 TinyCC 的已有缓存失效。
- 缓存是必需的：不缓存时每次构建都要花数秒重编绑定代码。缓存不可用时只降级，不使构建失败；不做淘汰。
- 任一 TU 失败时不再启动新的原生编译，也不链接；已完成且输出有效的其他 TU 仍可独立写入对象缓存。排队的分派任务获得许可后、借用工作进程前检查本轮是否已失败，握手后再检查一次。
- 缓存可跨项目、跨进程共享。每轮链接只读私有临时文件：命中后复制，未命中则编译到私有路径，再通过缓存目录内的临时文件原子发布。复制期间条目消失时退回编译，不向链接器传递可能被另一轮失效清理的共享路径。原生目标临时对象在 `obj/justclang`，Web 临时对象在项目目录；结束后清理。
- 成功结果和构建轮次内返回的失败结果，`buildLog` 首行是以 `[gdcc] clang object cache` 开头的缓存摘要，测试和插件打包据此确认使用的后端。进入构建轮次前的失败以及取消不带这一行。

### 2.3 进程数和常驻工作进程

`JustClangProcesses.configureProcesses(Integer)` 返回当前上限。首次配置依次取显式正整数、系统属性 `gdcc.justclang.processes`、环境变量 `GDCC_JUSTCLANG_PROCESSES`、默认值 1；选中的值不在 1 至 2147483647 内时抛出 `IllegalArgumentException`。之后传 `null` 只查询；传更大值立即放宽上限，更小值仍返回原值。降低上限须重启宿主 JVM。设置上限不加载原生库，也不预建进程。

- 1：保留宿主进程内的单引擎。扩容时已经取得许可的本地调用可完成，期间仍占一个名额；后续原生操作都走子进程。宿主已加载的库不卸载。
- 大于 1：每个子进程串行执行请求。优先复用空闲进程，忙时按需启动，空闲约 5 分钟后回收但不降低上限。使用公平信号量控制整个宿主的调用数，等待可中断；每轮最多启动 `min(上限, 未命中 TU 数)` 个分派任务，按源文件顺序收集结果，全部成功才链接。Web 变换也复用同一池，模块检查、落盘及最终替换在宿主执行。
- `ProcessBuilder` 直接调用 `java.home/bin/java`（Windows 用 `java.exe`），不查 PATH。classpath 由 GDCC、JustClang 和 Gson 类的来源组成，兼容 Gradle 测试 JVM 和分发 JAR；模块启动传递 `jdk.module.path` 并运行 `-m gdcc/…JustClangWorkerMain`。分别授予 `ALL-UNNAMED` 或 `gd.script.justclang` 原生访问权限。
- 独立入口 `JustClangWorkerMain` 直接开引擎，不递归创建池。标准输入输出仅传版本握手和带序号、长度的 UTF-8 JSON 消息（单帧最多 16 MiB）。链接请求保留 `OutputKind`，既能构建扩展共享库，也能链接运行库探针的可执行文件。子进程使用绝对路径访问文件；标准错误持续读取，故障时最多带回前 8 KiB。

## 3. 故障与取消

上游故障分三档：普通失败（引擎可继续使用）、引擎失效（须重启 JVM）、进程直接终止（无法捕获）。已知会进入后两档的输入和配置都在实现中规避。新增 native 调用、链接参数或缓存能力前，须先确认它的失败落在哪一档。

- 进程内模式：native 崩溃没有隔离，失效须重启；串行调用本身不可中断，取消只在调用边界生效。大型工程的 Release 链接可达约一分钟。JVM 只有一个可用 CPU 时，native 调用占住唯一的虚拟线程载体，服务端在此期间可能不响应 RPC。
- 进程池模式：普通错误保留工作进程。`canRunAgain() == false`、进程退出、协议错误或超时（启动握手 2 分钟，单次工具调用 15 分钟）使本轮失败，只淘汰出错的工作进程，下次按需补位，不重放请求，不回退进程内。连续 3 次失败后，1 秒内拒绝再启动。
- 取消时终止该请求独占的工作进程，不影响其他项目。失败或中断均先等本轮在途写入完成或进程退出，再清理并释放项目锁。宿主退出时停止接单并回收进程；子进程也监听父进程退出以及管道 EOF。关闭单个项目不关闭共享池。
- 上游 0.2.4 在打开引擎和首次解析目标工具链时均可能解压资源。若此时进程被强制终止，用户缓存可能遗留未发布的 `generation-*` 目录。GDCC 不自行清理：`current` 以外的目录也可能是仍被其他进程使用的已发布版本。

## 4. 宿主要求

- Java 25+。classpath 方式运行需要 `--enable-native-access=ALL-UNNAMED`，也支持模块路径。
- Linux 宿主库需要 `GLIBC_2.29`、`GLIBCXX_3.4.26` 以及系统的 `libstdc++`、`libgcc_s`；对外声明的最低版本为 Ubuntu 20.04。
- 首次使用会解压约 181 MB 到 justclang 的用户缓存（Linux 为 `~/.cache/justclang`）。升级后旧目录不会自动清理，可在没有进程使用时手动删除。
- 服务端的默认目标取自 JVM 架构，因此插件要求 Java 架构与编辑器一致。

## 5. 分发

- 平台命名：发布资产与 gdcc-jre 使用 `linux`/`windows`/`macos` 加 `x64`/`aarch64`；justclang 的 bundle id 和索引使用 `arm64`。
- 同一版本只有一个主 JAR，`Class-Path` 中的 justclang 文件名不含平台，各平台包的差异只在该 JAR 的内容。启动器包和 full 包使用对应平台的裁剪版。
- 裁剪只移除其他宿主的动态库和索引行，保留全部交叉编译资源与许可证；上游索引格式变化时构建失败。不使用上游裁剪脚本，避免引入 Python 3.11 依赖。
- 兼容已发布插件（v0.0.4）的硬约束：
  - 保留含全部宿主的通用 `-libs.zip`。旧插件取最后一个以 `-libs.zip` 结尾的资产，平台包因此命名为 `-libs-<platform>.zip`。
  - 通用包和预览版 `gdcc-jar-and-libs` artifact 都须小于 128 MiB，平台包不超过 40 MB。升级工具链时一并复核 [Web 目标](wasm_target_implementation.md#5-升级检查)。
  - 旧插件下载有 300 秒总时限，发布说明应建议先升级插件，或下载后从本地安装。
- 预览版平台 artifact 的根目录只放 `gdcc-<v>.jar` 和 `gdcc-<v>-libs.zip`，内层包沿用通用名称。
- 插件自身的本地库用 JustClang 构建。从源码构建本仓库仍需要 zig（TinyCC bundle 与启动器）。

## 6. 验证与维护

```bash
script/run-gradle-targeted-tests.sh --tests JustClangCompilerTest,CObjectCacheTest
script/run-gradle-targeted-tests.sh --tests JustClangWorkerPoolTest,JustClangProcessesTest
script/run-gradle-targeted-tests.sh --tests JustClangCompilerIntegrationTest,JustClangRuntimeTest,MinicoroTlsUnloadReclaimTest
script/run-gradle-targeted-tests.sh --tests RpcPackagedJustClangIntegrationTest
```

- `JustClangCompilerTest`（假引擎）与 `CObjectCacheTest`：参数、失败、取消和缓存约定。
- `JustClangWorkerPoolTest`：跨项目上限、单项目并行、失效恢复、取消与回收。`JustClangProcessesTest` 用独立 JVM 验证首次配置、分发 JAR 和模块路径下的进程内与子进程切换。
- `JustClangCompilerIntegrationTest`、`JustClangRuntimeTest`：真实编译、交叉产物和运行库。部分格式检查需要本机的 LLVM 工具，缺失时跳过。
- `RpcPackagedJustClangIntegrationTest`：在没有 zig 的环境中用打包产物走默认后端；固定系统路径装有 zig 时会跳过。
- 编辑器热重载：`GodotEditorHotReloadIntegrationTest` 中的 `justClang*` 用例。
- Web：除编译、链接和 Node 协程测试外，CI 用 [Godot 4.8 官方导出模板](wasm_target_implementation.md#61-浏览器环境)运行整个浏览器测试类。需要维护 4.5.1 兼容性时在本机使用 4.5.2 编辑器和模板。
- CI 在 Linux x64、Linux aarch64、Windows x64、macOS aarch64 上运行测试，不覆盖 macOS x64 和 Windows AArch64，也不加载裁剪后的发布包。平台包需要时在对应宿主上手动构建并用 Godot 加载。

升级 justclang 时：

- 在装有 LLVM 工具的环境运行上述测试，避免格式检查被跳过。
- 确认 Linux 宿主库仍满足声明的最低版本，链接参数顺序与裁剪索引格式没有变化。
- 确认通用包仍在旧插件的大小限制内。

升级或修改编译参数后，用 benchmark 对照 zig（见 [`benchmark.md`](../../benchmark.md)）检查生成代码的运行性能：在同一台机器上跑相同用例，对两个后端 `compiled.mean_body_ns` 均为正的用例取 JustClang/zig 比值，几何平均不应超过 1.10；其余用例单独列出原始值，且仍须通过。

性能参考（Linux x64 量级）：小型工程只改脚本时，Debug 约 0.2 秒，Release 约 1 秒。插件自身规模的工程（`entry.c` 约 7 MB），Debug 首次约 11 秒、增量约 7 秒，Release 全量约 46 秒（同机 zig 约 55 秒）。改善大型工程增量耗时的方向是拆分 `entry.c`。
