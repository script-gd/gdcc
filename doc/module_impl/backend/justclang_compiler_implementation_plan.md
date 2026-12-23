# JustClangCompiler 实施计划（进程内 Clang/LLD 编译后端）

## 文档状态

- 状态：阶段 0–4 已通过，阶段 5–7 已实施，本机验证与独立审阅结果见各节。勾选表示实现进度，不代表所有宿主都已验收。全部验收通过后删除本文。
- 范围：`gd.script.gdcc.backend.c.build` 包、API/CLI/RPC 编译选项、`src/editor_addon`、Gradle 与发布脚本、GitHub workflows。
- 上游：[script-gd/justclang](https://github.com/script-gd/justclang)。依赖版本固定为 `0.2.2`（commit `520e67d`，LLVM/Clang/LLD 22.1.8），本文的上游事实以该版本为准。
- 编辑器插件使用的 JRE：[script-gd/gdcc-jre](https://github.com/script-gd/gdcc-jre)，固定为 `1.0.1`。
- 现行合同：
  - `tinycc_compiler_implementation.md`：编译器选择、tinycc 对象缓存。
  - `backend_build_system_implementation.md`：zig 管线、项目构建锁、缓存根、产物与日志。
  - `hot_reload_implementation.md`：产物发布与卸载。
  - `../editor_addon/gd3_editor_integration_implementation.md`：插件安装与构建面板。

## 1. 目标与范围

### 1.1 目标

1. 新增 `CCompilerKind.JUSTCLANG`，在 JVM 进程内完成编译与链接，不启动子进程。
2. 对 justclang 支持的六个目标，把自动选择的后端改为 justclang：
   - Debug：`-O0`。
   - Release：`-O2` + ThinLTO。
3. TinyCC 与 zig 后端保留，仍可显式选择。
4. 按宿主平台发布裁剪后的运行库包。每个包只含该宿主的 justclang 动态库，并保留全部交叉编译资源。
5. 编辑器插件能选择新后端，并按本机平台下载对应的运行库包。
6. 插件自身的本地库改用 justclang 构建。
7. 修复插件在下载、安装和构建入口上的已有问题（2.6）。

六个目标与三套命名的对应关系：

| `TargetPlatform` | justclang id | 发布包平台名（与 gdcc-jre 一致） |
|---|---|---|
| `LINUX_X86_64` | `linux-x64` | `linux-x64` |
| `LINUX_AARCH64` | `linux-arm64` | `linux-aarch64` |
| `WINDOWS_X86_64` | `windows-x64` | `windows-x64` |
| `WINDOWS_AARCH64` | `windows-arm64` | `windows-aarch64` |
| `MACOS_X86_64` | `macos-x64` | `macos-x64` |
| `MACOS_AARCH64` | `macos-arm64` | `macos-aarch64` |

### 1.2 非目标

- 不删除 TinyCC，也不删除 zig 或 full 包中捆绑的 Zig。TinyCC 今后会被移除，因此任何界面文本、错误提示和用户文档都不推荐用户改用它。
- 不以 TinyCC 的速度作为 Debug 构建的目标，见 D1。
- 不支持 `LINUX_RISCV64`、`ANDROID_*`、`WEB_WASM32`；这些目标的自动选择仍为 zig。
- 不修复 windows-arm64 目标，也不将其纳入构建、加载或运行测试。原因见 2.4：
  - 该目标目前用 zig 也无法编译，切换默认后端不会让它变差。
  - 平台映射和自动选择规则仍包含它；构建时返回 C 编译器的汇编错误。
  - 仍发布 windows-arm64 宿主的运行库包，内容检查与其他平台相同，但不执行。它只能用于交叉编译到其他平台，在发布说明中写明“未经测试，不能构建本机扩展”。
- 不做运行时自动降级：选中的后端不可用时直接失败并给出处理办法。这与现有合同一致。
- 不做 PCH，不做编译子进程隔离，不使用 justclang 的 Java LLVM IR/pass API。
- 不修改 `CCompiler` 接口签名、`CProjectBuilder` 的输入顺序和 `.gdextension` 写入合同。

## 2. 前置调研结论

以下结论来自 `0.2.2` 发布 jar 的实测，参数与 D2、D8 一致。输入是 gdcc 真实生成的工程，共 5 个 TU：`entry.c`、`godot_binding.c`、`minicoro.c`、`gdcc_coroutine.c`、`gdcc_hrx.c`。除第 6 条外，生成的 `entry.c` 很小，结果代表小型工程。宿主为 Ubuntu 22.04 x64（glibc 2.35），直接运行。各平台宿主库的执行由上游 CI 覆盖，见 §5。

### 2.1 编译与产物

1. `-O0` 对五个目标编译链接成功；windows-arm64 失败，原因见 2.4。全量耗时约 3.1–5.0 s（带 Windows 调试信息时最长），其中 `godot_binding.c` 占 2.3–3.1 s。只重编 `entry.c` 约 0.3 s，链接约 0.02–0.06 s。
2. `-O2` + ThinLTO 全量耗时约 7.3–10 s，其中 `godot_binding.c` 占 5.2–6.1 s，链接约 1.2–2.0 s；不带调试信息的产物约 130–230 KB。只重编 `entry.c` 再链接为 1.6–1.9 s。
3. Linux 产物只依赖 `libc.so.6` 与 `ld-linux`，栈段为 RW，所需 glibc 不高于 2.17。Debug 与 ThinLTO 产物都能被 Godot 4.5.2 加载和卸载；1100 轮 `dlopen`/`dlclose` 后无残留映射。
4. Windows DLL 导出 `gdextension_entry`；加 `-g -gcodeview` 与 `/debug` 可生成 PDB。
5. Linux 链接模板固定带 `-s`。调用方参数排在模板之后，LLD 取最后一个 strip 选项，因此追加 `-S` 可保留符号表（Debug 产物 1.17 → 1.47 MB，ThinLTO 产物 132 → 201 KB）。`-S` 仍会丢弃 DWARF，当前没有保留 DWARF 的办法。
6. 大型工程以插件自身的 20 个 `.gd3` 文件（约 7200 行）为样本，生成的 `entry.c` 为 6.9 MB、约 13.4 万行。五个目标（不含 windows-arm64）的 ThinLTO 构建全部成功：

   | 操作（宿主 Linux x64） | justclang | 对照 |
   |---|---|---|
   | Debug，从头构建 | 约 10.2 s | TinyCC 约 1.2 s |
   | Debug，只改 `entry.c` | 约 6.9 s | TinyCC 约 0.6–0.8 s |
   | Release，从头构建 | 约 44 s（Windows 目标 80 s） | zig 约 50 s，由编译 17 s 与链接 32 s 相加估算 |
   | Release，只改 `entry.c` | 约 38 s（Windows 目标 73 s） | 未测 |
   | Release，无改动 | 约 24 s，全部为链接（Windows 目标 58 s） | 未测 |

   “从头构建”编译全部 5 个 TU；“只改 `entry.c`”复用其余 4 个 TU 的结果。各项都不含首次解压；从头构建包含进程内对该目标的首次初始化。justclang 的复用由探针模拟，不含 D4 计算缓存键的时间；TinyCC 使用现有对象缓存。

   Release 耗时主要来自 ThinLTO 处理单个大模块，与 zig 相当。大型工程的 Debug 构建比 TinyCC 慢数倍，这是已接受的取舍（D1）。进程峰值内存约 1.2 GB。

### 2.2 ThinLTO

1. `emitLlvmIr(..., IrFormat.BITCODE)` 接受 `-flto=thin`，对六个目标都产出含 `GLOBALVAL_SUMMARY_BLOCK` 的位码。`-flto`、`-flto=full`，以及输出目标文件或文本 IR 时的 `-flto=thin`，都返回可恢复的失败。
2. 内嵌 LLD 对六个目标的 ThinLTO 链接全部成功，跨 TU 调用被内联；六个目标在同一 JVM 内依次完成，引擎始终可用。
3. 在 Mach-O 上使用 `embed-bitcode` 现在抛出 `IllegalArgumentException`，不再使引擎失效。gdcc 不使用该 pass。

### 2.3 进程内故障模型

`ToolResult.canRunAgain == false` 表示引擎已失效，只有重启 JVM 才能恢复。各类故障的实测结果：

| 场景 | 结果 |
|---|---|
| C 语法错误、输出目录不可写、编译输出写满磁盘 | 普通失败，可继续使用 |
| 链接输出写满磁盘（Linux） | mmap 写入触发 SIGBUS，JVM 崩溃；`--no-mmap-output-file` 无效 |
| LLD ThinLTO 缓存目录不可写或写满 | JVM 直接终止（退出码 134 或 1） |
| 链接输入是截断的位码或目标文件 | 报错，且引擎永久失效 |
| 链接输入是空文件 | 返回成功，产物缺少该 TU 的全部符号 |
| 链接时缺少符号、输入文件不存在、输出目录不可写 | 普通失败，可继续使用 |
| 连续 25 轮编译成功 + 编译失败 + ThinLTO 链接 | RSS 约 240–270 MB，峰值 520 MB，无增长趋势，句柄数不变 |

justclang 内部有进程级互斥，编译和链接都是串行的，等待该互斥时不响应中断。

### 2.4 平台缺口

1. **Linux 宿主**：两个动态库最高需要 `GLIBC_2.29`、`GLIBCXX_3.4.26`，并依赖系统的 `libstdc++.so.6` 与 `libgcc_s.so.1`。上游声明的最低版本为 Ubuntu 20.04。
2. **Windows arm64 目标**：`minicoro.h` 的 aarch64 汇编使用 ELF 专用的 `.type`/`.hidden`/`.size`，COFF 汇编器拒绝，justclang 与 zig 都失败。该汇编也没有切换 TEB 中的栈边界。本特性不处理，见 1.2。
3. **JRE**：gdcc-jre `1.0.1` 已覆盖六个平台，资产名与 §1.1 的发布包平台名一致。它含 gdcc 与 justclang 需要的全部 JDK 模块；裁剪版 justclang jar 在其 linux-x64 包上完成了 Debug 与 ThinLTO 构建。

### 2.5 分发

1. 完整 jar 为 113.5 MB，JitPack 已提供 `0.2.2`。用上游 `scripts/trim_jar.py` 裁剪后各平台为 26.0–29.9 MB，裁剪后的 Linux jar 仍可交叉编译。在错误的宿主上使用会抛出 `This JustClang JAR has no native library for <host>`。
2. 裁剪只做两件事：删除其他宿主的 `META-INF/justclang/native/<host>/*.xz`；从 `META-INF/justclang/bundle.index` 删除对应的 `native` 行。`.xz` 条目必须保持 `STORED`。
3. 首次使用时解压约 181 MB 到系统缓存（`~/.cache/justclang` 等），由上游用文件锁保护。首次解压共约 4–5 s；之后每个进程首次 `open` 约 0.4 s，每个目标首次使用约 0.15–0.6 s。缓存目录按内容哈希命名，升级 justclang 不会清理旧目录。
4. jar 声明了 `Automatic-Module-Name: gd.script.justclang`，只依赖 `java.base`。许可证为 LGPL-3.0-only，与 gdcc 相同；随包须保留 `META-INF/justclang/licenses`。
5. 已发布插件的正式版安装逻辑按后缀选资产：`.jar` 与 `-libs.zip`，多个匹配时取最后一个；测试版只查询名为 `gdcc-jar-and-libs` 的 artifact，解压后再展开根目录下以 `-libs.zip` 结尾的内层包。
6. 插件不向服务端传目标平台，服务端用 JVM 的架构作为默认目标。编辑器与 Java 架构不一致时（例如 Windows arm64 编辑器配 x64 Java），构建出的库 Godot 无法加载。这是已有问题。

### 2.6 编辑器插件的已有问题

以下问题都在正常使用中可以出现，并经代码或实测确认：

| 编号 | 问题 | 证据 |
|---|---|---|
| E1 | 测试版列表按 artifact 逐条列出，不按 run 归并。整个 run 重跑后会出现两条几乎相同的记录，用户可能装到旧的一份 | GitHub 会保留每次运行上传的同名 artifact。本仓库 run `40656662540`、`41022843228` 的测试报告各有两份 |
| E2 | 没有可用的测试版时，列表为空，状态栏仍提示“选择要安装的版本” | `_load_page` 不区分空列表与正常列表 |
| E3 | 工程中没有 `.gd3` 时，点击构建仍执行完整的 RPC 流程，最后只显示 `compile outcome: SOURCE_COLLECTION_FAILED` | `build_project()` 没有检查源文件 |
| E4 | 构建失败只输出 `outcome`。脚本错误时，服务端的 `failureMessage` 固定为 `Frontend diagnostics blocked compilation`，具体错误只在 `diagnostics` 中 | `gdcc_project_manager.gd:605-606`、`CompileTaskRunner` |
| E5 | 下载使用 300 s 总时限，持续有数据到达时也会中断 | 实测：时限 3 s、速度约 200 KB/s 的下载在 3 s 时以 `RESULT_TIMEOUT` 失败，不设时限则成功 |
| E6 | 已安装的版本再次安装时重新下载全部文件，之后才发现目录已存在并丢弃 | `install_compiler` 先下载、后检查 |
| E7 | 测试版的内层 `*-libs.zip` 解压后留在安装目录 | `install_compiler` 不删除它 |
| E8 | GitHub 匿名接口每个 IP 每小时限 60 次。多人共用出口 IP 时可能超限，此时只显示 `Download failed (network 0, HTTP 403).` | 响应头 `x-ratelimit-limit: 60` |
| E9 | 用外部编辑器或 `git` 修改没有打开的 `.gd3` 后点击构建，会编译旧内容并报告成功 | 插件只在收到 `filesystem_changed` 时同步文件，构建时不再检查。实测 Godot 4.5.2：外部修改未加载的脚本时，该信号触发 0 次；新增、删除或修改已加载的脚本时触发 1 次 |
| E10 | 安装向导关闭后再打开，仍显示上次的版本列表，看不到新的构建 | `gdcc_dock.gd:94-99` 复用同一对话框，列表与分页状态不重置 |
| E11 | 正式版列表加载期间切到测试版标签页，测试版不会加载，状态栏显示的是正式版的结果 | `_load_page` 在忙时直接返回；两个标签页共用一个状态文本 |
| E12 | 已打开的脚本与构建内容不一致：(a) 修改后 1.5 s 内构建，编译的是修改前的内容；(b) 修改但不保存，等它上传后再更改优化级别或保存另一个脚本，未保存的修改从模块中消失，构建使用磁盘上的旧内容 | (a) 插件只在 Godot 校验脚本时得到新内容，`gdcc_editor_service.gd3:947-950`；(b) 项目设置与文件变化都会触发同步，`gdcc_file_reconciler.gd3:156-169` 对已分析完的脚本直接采用磁盘内容 |
| E13 | 删除最后一个 `.gd3` 后，插件对空模块反复分析 5 次，约 50 s 后警告“分析持续失败” | 删除会触发整模块重新分析；`AnalysisRunner` 对空模块返回 `SOURCE_COLLECTION_FAILED`；重试间隔为 5、10、15、20 s |

justclang 会放大 E5–E7：运行库包由 4 MB 增至约 30 MB，300 s 内下完需要的平均速度由 14 KB/s 升至约 100 KB/s；通用包需要约 390 KB/s。

补充事实：

- 只重跑失败的任务时，没有重跑的任务不产生新 artifact，旧 artifact 仍属于同一个 run。本仓库 run `49827996098` 重跑到第 8 次，编译器包仍是第 1 次的产物。因此查询 run 的 artifact 时不需要逐次查询 `attempt`。
- artifact 列表大致按时间倒序，但不严格：全部 110 个编译器包中有 2 处顺序颠倒。必须按 `created_at` 比较。
- JRE 目前取 `releases/latest`，现在返回的就是 `1.0.1`，但以后会随上游发布变化。用插件现有的解压代码实测，`1.0.1` 的六个包都能正确选中和解压。`1.0.0` 与 `1.0.1` 的 JDK 模块完全相同，已安装 `1.0.0` 的用户不需要重装。

## 3. 总体设计

### 3.1 一轮构建

```text
compile(projectDir, includeDirs, cFiles, outputBaseName, opt, target, strip)
  ├─ 目标不受支持 → 失败（提示改用 zig）
  ├─ 取得进程级引擎（首次惰性 open；失败不缓存）
  ├─ 获取项目构建锁（可中断）
  ├─ 计算各 TU 的缓存键
  ├─ 逐 TU：检查中断 → 命中则直接用；否则编译到临时文件 → 落盘 → 原子改名
  ├─ 取得引擎锁 → 复查中断与失效标志 → 检查输出盘剩余空间 → 复查中断 → 删除旧产物 → 链接到最终路径
  ├─ 引擎因本次链接失效 → 清除本轮使用的缓存命中项
  └─ 校验产物存在 → 返回 [共享库, 可选 PDB]
```

### 3.2 组件

| 组件 | 动作 | 职责 |
|---|---|---|
| `JustClangCompiler` | 新增 | `CCompiler` 实现：参数、轮次、锁、取消、日志 |
| `JustClangEngine` | 新增，package-private | 窄接口 `emit`/`link`，供单测替换；生产实现持有唯一的 `JustClang` 实例和失效标志 |
| `CObjectCache` | 从 `TinyCcObjCache` 提取 | 参数化目录名、扩展名、编译器标识和固定输入；tinycc 与 justclang 共用 |
| `CCompilerKind` | 修改 | 新增 `JUSTCLANG`；`defaultFor` 改为按目标平台决定 |
| `TargetPlatform` | 修改 | 提供到 justclang `Target` 的映射，不支持的目标返回 `null` |
| `CProjectBuilder` | 修改 | 注册新编译器与可用性探测 |

## 4. 关键设计决策

### D1 默认后端由目标平台决定

自动选择规则改为：六个支持的目标 → `JUSTCLANG`；其他目标 → `ZIG_CC`。优化级别不再影响后端，只影响编译参数。

```java
public static @NotNull CCompilerKind defaultFor(@NotNull TargetPlatform targetPlatform) {
    return JustClangCompiler.supports(targetPlatform) ? JUSTCLANG : ZIG_CC;
}
```

若只按优化级别切换，RISC-V、Android、Web 的 Release 构建会从可用的 zig 切到不支持它们的 justclang。`CompileOptions.effectiveCCompilerKind()` 已持有 `targetPlatform`，不需要新增字段。

Debug 与 Release 使用同一套编译器和链接器，工程在两种配置下的语言行为、诊断和产物特征才一致，问题也更容易复现。为此接受大型工程的 Debug 增量构建比 TinyCC 慢数倍；不按工程规模自动切换后端，也不提示用户改用 TinyCC。

### D2 Release 使用带摘要的位码 + 进程内 LLD

编译时用 `emitLlvmIr(request, IrFormat.BITCODE)`，参数含 `-O2 -flto=thin`；链接时直接把位码交给 LLD，由 LLD 完成 ThinLTO。各平台只差一个链接参数：Linux 与 macOS 为 `--lto-O2`，Windows 为 `/opt:lldlto=2`。六个目标走同一条路径。

不采用 embed-bitcode pass：它不支持 Mach-O，还需要额外的 IR 解析与二次编译。

### D3 不使用 LLD 的 ThinLTO 缓存

不传 `--thinlto-cache-dir`、`-cache_path_lto`、`/lldltocache`。缓存目录不可写时 LLD 会终止 JVM，而 gdcc 的缓存目录可能位于只读工程中。增量性能由 D4 的 TU 缓存提供。不缓存的代价：小型工程每次链接约 1.2 s，大型工程约 23–58 s。后者几乎全部花在 `entry.c` 这个模块上，而改动脚本总会改变它，所以 LLD 缓存也省不了多少。

### D4 TU 级内容缓存是必需的

不缓存时每次 Debug 构建都要付出约 2.5 s 重编 `godot_binding.c`。

- 位置：`<cacheRoot>/justclang-obj/<key>.o`（Debug）或 `<key>.bc`（Release），`cacheRoot` 沿用 `CCompilerCacheRoot`。
- 键在 tinycc 现有输入（目标、include 顺序与整树哈希、TU 绝对路径与内容、同目录头文件）之外，再加入：
  - justclang 依赖版本。由 `generateVersionResource` 写入 `gdcc-version.properties` 的 `justclang` 字段，经 `GdccVersion.Info` 读取。直接运行编译后的类而缺少版本资源时，`unknown` 不能区分工具链，本轮不读写持久 TU 缓存。
  - 完整的编译参数列表。它区分了优化级别、调试信息和输出形式。
- 发布前对临时文件执行 `FileChannel.force(true)`，再 `ATOMIC_MOVE`；命中要求可读的非空普通文件。权限变化可使只读元数据成功而链接器打不开文件，此时重新编译。空文件会得到缺少入口的“成功”产物，截断的位码会让引擎失效，见 2.3。
- 只有本轮链接返回 `canRunAgain == false` 时，才删除本轮命中的缓存条目，不在本轮重试。这样即使外部拷贝或恢复缓存留下了截断的文件，重启后也会重新编译，而不会每次都使引擎失效。
- 普通链接失败（例如缺少符号）不删除缓存。缓存根可由多个项目共享，另一个项目可能已命中同一条目并在排队等待链接，此时删除会让它因找不到输入而失败。引擎失效时没有这个问题：同一 JVM 中的其他项目已经无法链接。
- 共享同一缓存根的另一个 JVM 仍可能恰好在命中后、链接前遇到上述删除。结果是一次普通链接失败，重新构建即恢复；这一窗口接受为残余风险。
- 缓存本身的读写失败只降级为本轮不缓存，不使构建失败。此时 TU 输出写到项目目录下的 `obj/justclang/`。
- 不做淘汰，与 tinycc 缓存一致。

### D5 引擎生命周期与失效

- 每个 JVM 只持有一个 `JustClang` 实例，首次编译时创建，使用上游默认缓存目录。`open()` 抛出的 `IOException`、`LinkageError`、`RuntimeException` 都转为普通构建失败，并提示可改用 `--backend zig`；失败不缓存，下一轮可重试。
- 任意调用返回 `canRunAgain == false` 后置失效标志，本轮失败信息在原始诊断后追加：`The in-process Clang engine must be restarted; restart the GDCC server or process.` 后续轮次直接返回同一提示，不再进入 native。
- 可用性探测通过依赖自身的 `Target.class` 查找宿主 native 条目，兼容 classpath 与 JPMS；引擎失效时返回 `false`。`TargetPlatform.getNativePlatform()` 无法识别宿主（如 Linux ppc64le）或没有目标映射（如 Linux RISC-V）时，Clang 不可用，但不影响其他后端的查询。探测不解压、不加载 native。失效后 RPC 的 `server.availableCCompilerKinds` 不再列出 `JUSTCLANG`。

### D6 锁与取消

- 锁序：项目构建锁 → 引擎锁。引擎锁是可中断的 `ReentrantLock`，每次 native 调用单独获取，不跨 TU 持有，让并发项目能交错推进。失效标志在释放引擎锁之前写入。
- 取消是合作式的：等待任一锁时、每个 TU 前、链接前检查中断。正在执行的 native 调用不能中断，小型工程最长约为一次 Release `godot_binding.c` 编译（5–6 s，仅首次）；大型工程的 Release 链接实测可达 23–58 s，期间取消不生效，其他项目也要等待引擎锁。
- 取消结果固定为 `Failed to run clang: interrupted`，恢复线程中断状态。

### D7 链接输出

- 直接链接到最终文件名。macOS 的 install name、Windows 的 PDB 名都由输出文件名推导，先链接到临时名再改名会写入错误的名字。
- 以下检查和删除都在取得引擎锁之后进行。否则一个项目排队等待时若被取消，会在没有开始链接的情况下丢失旧产物。
- 链接前删除旧的共享库，以及 Windows 的同名 `.pdb` 和 `.lib`；删除失败按普通错误返回。链接成功后删除 Windows 附带生成的 `.lib`，它不是产物。
- 链接前若输出所在文件系统可用空间小于 64 MiB，直接返回失败。这把常见的磁盘将满场景从 JVM 崩溃变成普通错误；检查与写入之间的竞争窗口接受为残余风险。

### D8 编译参数与调试信息

公共参数：`-std=c23 -Wno-macro-redefined -Wno-pointer-sign -I...`，非 Windows 加 `-fPIC`。与 zig 后端的语言参数保持一致。

`stripNativeSymbols` 的处理：

| 目标 | `false` | `true` |
|---|---|---|
| Windows | `-g -gcodeview`，链接 `/debug /pdb:<输出名>.pdb`，产物含 PDB | 不生成调试信息和 PDB |
| Linux | 不带 `-g`；链接末尾加 `-S`，保留符号表 | 不带 `-g`，不加 strip 参数，由模板的 `-s` 去除全部符号 |
| macOS | 不带 `-g`。没有 dsymutil，调试信息只会留在中间文件里 | 链接加 `-S -x` |

Linux 产物保留函数名，可用于回溯和性能分析，但没有 DWARF，不能做源码级调试。需要 DWARF 时使用 `--backend zig`，在文档中写明。

`-S` 能生效依赖“调用方参数排在模板之后”这一上游行为，因此集成测试必须检查产物是否含 `.symtab`。

### D9 发布形态

- 同一版本只有一个 `gdcc-<v>.jar`，`Class-Path` 中的 justclang 文件名不含平台。各平台差异只在 `lib/justclang-<jv>.jar` 的内容。
- 正式版资产：
  - `gdcc-<v>-libs-<platform>.zip`，共六个，每个约 30 MB。
  - `gdcc-<v>-libs.zip`，含六个平台的 native，约 117 MB。
- 保留通用包，是为了兼容已发布的插件：它们取最后一个以 `-libs.zip` 结尾的资产。平台包以 `-libs-<platform>.zip` 结尾，不会被旧插件误选。
- 测试版 artifact 同理：保留 `gdcc-jar-and-libs`，新增六个 `gdcc-jar-and-libs-<platform>`。每个平台 artifact 的根目录只有两个文件：`gdcc-<v>.jar` 和 `gdcc-<v>-libs.zip`。内层包沿用旧名称，内容为该平台的裁剪版，因此安装器的解压逻辑不变。
- 三个平台 zip 与 full zip 改用裁剪后的 justclang jar，平台范围不变。

### D10 裁剪由 Gradle 任务完成

新增 `gradle/justclang.gradle.kts`，按 2.5 的规则重写 jar，每个宿主一个任务。任务要求索引首行为 `justclang-bundle\t1`，且目标宿主有且仅有一行；否则失败，避免上游格式变化时发布坏包。不调用上游的 `trim_jar.py`：它需要 Python 3.11+，而开发机和部分 runner 没有。

### D11 插件的下载来源

- JRE 固定请求 `gdcc-jre/releases/tags/1.0.1`，版本号在安装服务中只定义一次。用户装到的版本就是 CI 验证过的版本；升级 JRE 需要发布新插件。已安装且可用的其他 Java 25+ 不受影响。
- 测试版列表以 run 为单位：
  - 每个 run 只保留一条，取其中未过期、`created_at` 最新的目标 artifact。最后一次运行没有产生目标文件时，自然得到该 run 中最近一次产生的文件。
  - 整个列表按 `created_at` 倒序，并预选第一条。最新的 run 没有目标文件时不会出现在列表中，第一条就是最近一次产生了目标文件的构建。标签含分支名，用户可以改选。
  - 归并跨越分页：加载更多后与已有条目一起重新归并、排序，并保持用户当前的选择。
- 目标 artifact 的名称在加载第一页时确定，之后翻页不变：优先 `gdcc-jar-and-libs-<platform>`；第一页没有未过期的条目，或平台名为空时，改用 `gdcc-jar-and-libs`。两者不混合显示。
- 某一页没有任何未过期的条目时停止翻页。列表按时间倒序，且各构建的保留期相同，后面的页也不会有可用条目。
- 每次打开安装向导都清空两个列表和分页状态，重新查询。列表加载或安装期间禁止切换标签页。每个标签页各自保存状态文本，切换时恢复。
- 界面标签目前叫“预览版”（`Previews`），本文称测试版；界面文本沿用“预览版”，不改标签。
- 确认没有可用条目后，明确提示：没有找到可用的预览版，构建产物可能不存在或已过期，请改用正式版或从本地安装。网络或接口错误仍显示原来的错误，不能误报为“没有”。

### D12 构建前同步与没有脚本时的提示

点击构建后，`build_project()` 在通过现有的本地检查之后、复制模块之前，依次执行：

1. **同步文件**：请求文件同步组件重新扫描磁盘，等待扫描完成，并且所有跟踪中的脚本都已把当前版本上传、删除都已生效。期间按钮保持禁用。
   - 只等待文件同步，不等待诊断分析、LSP 或大纲。它们与构建输入无关，分析失败时还会重试近一分钟。
   - 等待条件由编辑器服务提供。不能用 `can_start_action()` 判断：构建开始后管理器自己会增加忙计数，条件永远不成立。
   - 有未上传的编辑器修改时，跳过 800 ms 的防抖等待。没有差异时不发送 RPC。
   - 现有代码在分析请求进行期间不扫描。已经发出的那一次请求需要等它返回，随后立即扫描；不等待新的分析，也不等待失败重试。
   - 通道中途断开时，按现有的“通道未就绪”处理。
2. **检查脚本**：以同步后的实际输入为准，即编辑器服务正在跟踪且没有被删除的脚本。它包含因标签页打开而临时纳入的排除文件，不能只看磁盘扫描结果。
3. 有脚本时继续现有流程。上次编译时间取第 1 步开始的时刻，同步期间保存的脚本仍算作构建后的修改。

每次同步都按以下规则决定磁盘上已有脚本的内容，不只用于构建前，也包括临时纳入的排除文件：

| 情况 | 采用的内容 |
|---|---|
| 标签页打开，且编辑器标记为未保存 | 编辑器中的当前文本 |
| 其他 | 磁盘内容，即使该脚本仍在等待上传或分析 |

- “未保存”与 Godot 自己的判断一致：标签页 `CodeEdit` 的 `get_version()` 与 `get_saved_version()` 不同。两者都是公开接口。标签页与文件的对应：先从 `get_open_script_editors()` 中只留下 `get_class()` 为 `ScriptTextEditor` 的项，再按序号与 `get_open_scripts()` 对应。前者含文本文件标签页（`TextEditor`），后者不含，不过滤就会错位。已在 Godot 4.5.2 中用两类标签页混开的情况验证。
- 直接读取编辑器文本，不依赖插件上次收到的内容。Godot 在停止输入约 1.5 s 后才校验脚本，在此之前插件不知道有修改；用户输入后立即构建，或保存后立即构建，都会落在这段时间内。
- 实测 Godot 4.5.2：刚输入、尚未校验时为未保存；保存后变为已保存；保存后撤销又变为未保存；后台标签页对应的文件被外部修改后，文本更新为新内容，仍为已保存。
- 关闭标签页并放弃修改后采用磁盘内容，即使修改仍在等待上传。
- 只存在于编辑器中的新脚本和已删除的脚本沿用现有处理。
- 模块中没有脚本时不请求分析，只清空诊断（E13）。

没有脚本时弹出对话框，并写入 GDCC 日志：

> 没有找到需要编译的脚本。gdcc 通过 .gd3 后缀名识别需要编译的脚本，请新建 .gd3 脚本文件，或将 .gd 脚本文件重命名为 .gd3。

- 磁盘上有 `.gd3` 但全部被 `gdcc/sync/excluded_globs` 排除时，上面的说明不成立，改为提示检查该设置。
- 这不算一次构建：不发送 `module.copy` 与 `compile.start`，不改变“上次构建失败”状态和上次编译时间，也不删除已部署的扩展。
- 构建只由构建按钮触发，对话框不会被自动流程反复弹出。

## 5. 上游依赖与准入

| 编号 | 内容 | 状态 |
|---|---|---|
| U1 | 两个 Linux 宿主库所需 glibc ≤ 2.35 | 已满足：均为 2.29 |
| U2 | 六个目标都能产出带 ThinLTO 摘要的位码，且不使引擎失效 | 已满足 |
| U3 | Linux 共享库可保留 DWARF（去掉模板中的 `-s` 或提供选项） | 可选，未提供；不阻塞任何阶段 |
| U4 | gdcc-jre 覆盖六个平台 | 已满足：`1.0.1` |

上游发布 CI 在六个平台各自的机器上加载并执行了对应的宿主库（含 windows-arm64 与 macos-x64），并用 Ubuntu 20.04 的加载器检查了两个 Linux 库。上游没有在非 Linux 平台上执行裁剪包，这部分由阶段 5 的 `package-smoke` 覆盖（windows-arm64 除外）。

升级 justclang 版本时，须重新通过 G0，目标范围为除 windows-arm64 外的五个目标。

## 6. 分步骤实施

每个阶段对应一个独立提交，提交前须有用户的明确授权。阶段 4 之前默认后端不变，因此前三个阶段可以独立合入。阶段 6A 与其他阶段无关，也可以独立合入。

### 阶段 0：上游版本准入（已完成）

验收（G0）。以下是 `0.2.2` 的实测记录，当时覆盖六个目标；以后重新执行时不含 windows-arm64。

1. [x] 两个 Linux 库的最高 `GLIBC_*` 版本 ≤ 2.35；Ubuntu 22.04 上完成编译和链接。实测 2.29。
2. [x] 六个目标在同一 JVM 内依次成功，每次 `canRunAgain == true`。
3. [x] 六个目标的位码都含 `GLOBALVAL_SUMMARY_BLOCK`（用 `llvm-bcanalyzer` 检查），且不是 `FULL_LTO_GLOBALVAL_SUMMARY_BLOCK`；不带 `-flto=thin` 的同源位码不含该块，作为负对照。只检查内联不够：普通位码会走 Full LTO，同样能内联。
4. [x] 六个目标都发生跨 TU 内联：`a.c` 中的导出函数调用 `b.c` 的隐藏函数，链接产物中不再有该调用。

### 阶段 1：依赖与模块接线（已完成）

改动（`build.gradle.kts`、`gradle/` 已获授权）：

- [x] 添加 `implementation("com.github.script-gd:justclang:0.2.2")`；下文用 `<jv>` 表示该版本号。
- [x] `module-info.java` 添加 `requires gd.script.justclang;`。
- [x] `generateVersionResource` 写入 `justclang=<jv>`；`GdccVersion.Info` 增加对应字段，缺失时为 `unknown`。版本号在构建脚本中只定义一次。
- [x] 确认 `extraJavaModuleInfo` 接受该自动模块；若拒绝，再添加映射。

验收（G1）：

1. `./gradlew classes` 与 `jar` 成功；`java -jar build/libs/gdcc-<v>.jar --version` 正常。
2. `build/libs/lib` 含完整的 justclang jar，主 jar 的 `Class-Path` 含同名条目。
3. 不使用 justclang 时，`--version` 不解压也不加载 native。

G1 实测（Linux x64，Java 25）：`classes jar` 成功，无需额外模块映射。主 jar 的清单引用 `lib/justclang-0.2.2.jar`，含六个宿主条目（113,450,630 字节）。指定空的 HOME 和 XDG 缓存运行 `--version` 输出 gdcc 0.0.4，未创建缓存，JVM 动态库加载日志中无 justclang。

### 阶段 2：Debug 编译器与缓存（已完成）

改动：

- [x] 从 `TinyCcObjCache` 提取 `CObjectCache`。tinycc 的键文档逐字节不变，已有缓存继续有效。已用提取前的 v2 实测键验证。
- [x] 新增 `JustClangEngine`、`JustClangCompiler`，由 `JustClangSession` 管理进程引擎，完成 D4–D8 的 Debug 部分。先编译到项目私有 `obj/justclang/`，再暂存到缓存目录并强制落盘、原子发布；即使发布失败也有可链接的本轮文件。
- [x] `TargetPlatform` 增加到 justclang `Target` 的映射。五个目标实际构建与导出检查通过；冷、热、改 `entry.c` 分别为 0/5、5/0、4/1（命中/未命中）。
- [x] `CCompilerKind` 增加 `JUSTCLANG`，放在枚举首位；`CProjectBuilder` 注册编译器与探测。
- [x] `CObjectCache` 的落盘与非空检查同时用于 tinycc。缓存、TinyCC 假引擎、并发与稳定性等测试 79 通过，1 项 macOS 专用用例跳过。
- [x] 开放显式选择，阶段 2 验证时默认规则不变（选择、CLI、RPC、TinyCC 与 Zig 等 10 类测试 139/139 通过）：
  - CLI `--backend` 接受 `justclang`、`zig`、`tcc`；`clang` 仍为非法值，避免与系统 clang 混淆。
  - `GodotProjectConfig` 接受 `JUSTCLANG`。
  - 两处的帮助文本和错误信息同步更新。
- [x] 阶段 2 的临时 Release 拒绝行为与锁、失效、缓存降级等共 13 个假引擎用例通过；阶段 3 改为正式 ThinLTO 路径。

`buildLog` 首行为 `[gdcc] clang object cache: <h> hits, <m> misses`；降级时为 `[gdcc] clang object cache unavailable this round: <reason>`。之后是原始诊断。没有 `Command:` 段。

测试：

- `JustClangCompilerTest`（纯 Java，假引擎）：参数与输入顺序；命中不调用编译；编译失败后不链接；引擎失效后不再进入 native；三个中断点；空间不足；缓存不可写时降级；链接使引擎失效后清除命中项，新的假引擎会重新编译；普通链接失败后命中项保留。
- 同一测试类的并发用例：项目 A 占用引擎时，项目 B 排队等待链接。取消 B，或 A 使引擎失效，B 的旧产物都保留。
- 共享缓存用例：A 与 B 命中同一条目，B 等待引擎锁时 A 发生普通链接失败；随后 B 用该条目链接成功，不重新编译。
- 探测测试：模拟 Linux RISC-V 宿主时返回 `false`，后端列表仍含 zig。
- `CObjectCacheTest`：由 `TinyCcObjCacheTest` 扩展。覆盖每个键输入变化都改变键、空文件不命中、tinycc 键与改动前一致。
- `JustClangCompilerIntegrationTest`（真引擎；宿主库可加载且宿主不是 windows-arm64 时执行）：真实工程冷/热/单文件修改三轮；编译错误后下一轮成功；交叉编译到除 windows-arm64 外的五个目标，并检查产物格式和 `gdextension_entry` 导出；宿主为 Linux 时，检查 `stripNativeSymbols` 为 `false` 时产物含 `.symtab`、为 `true` 时不含。
- 因新增枚举值必须同步修改的现有测试：
  - 注入后端表：`CProjectBuilderCompilerSelectionTest`（含缺失项断言）、`CrossBackendIncludeStabilityTest`、`TinyCcCompilerIntegrationTest`。
  - 线上名称：`RpcJsonCodecTest`、`JsonRpcDispatcherTest`。
  - 显式选择：`GdccCommandInputTest`、`GodotProjectInputTest`。
  - 缓存类改名：`TinyCcObjCacheTest`、`TinyCcCompilerNativeFakeTest`。
- `RuntimeProbeToolchain` 增加 clang 腿，用 justclang 的 `EXECUTABLE` 输出。先接入 minicoro、协程、HRX 相关用例。
- `MinicoroTlsUnloadReclaimTest` 增加 Clang 路径，保持 1100 轮真实卸载和析构检查。macOS 两种架构均用 `pthread` 键，避免 dyld 因 `MH_HAS_TLV_DESCRIPTORS` 常驻映像；Linux 上 Clang 保持原生 TLS，TinyCC 仅 ARM64 使用 `pthread` 键。交叉构建检查 macOS Debug/Release 产物不带该标记。

验收（G2）：

1. 上述测试在 Linux x64 通过；TinyCC 与 zig 现有测试不回退。
2. 相同输入第二轮为 5 命中 0 未命中；仅修改 `entry.c` 时为 4 命中 1 未命中。
3. 开发机上，对 §2.1 的小型工程，仅修改 `entry.c` 的 `nativeCompile` 中位数 ≤ 1 s（预热后 5 次）。另记录插件工程的数据，不设上限。
4. `ProjectCompileEndToEndTest` 增加显式传入 `--backend justclang` 的 Debug 用例并通过，并完成一次编辑器热重载。

G2 实测（Linux x64，Godot 4.5.2）：`EXECUTABLE` 的四线程协程隔离与 HRX 重绑定、TinyCC 和 Clang 各 1100 次卸载、显式 `--backend justclang` 启动器及编辑器热重载通过。独立 JVM、空项目缓存、已解压工具链，按 `CBuildResult.timing().nativeCompile()` 计时：小工程首次 3884 ms，改 `entry.c` 预热一次后五次为 249、260、243、231、236 ms，中位 243 ms；插件工程（约 6.94 MB `entry.c`）首次 10781 ms，单文件改动 7429 ms。

### 阶段 3：Release ThinLTO（已完成）

依赖阶段 2。

改动：

- [x] Release 走 D2 路径，位码以 `.bc` 缓存。LLVM 14 `llvm-bcanalyzer` 在五个目标各 5 个 TU 及 Windows 去符号模式的另 5 个 TU 中确认 ThinLTO 摘要，每个目标不带 `-flto=thin` 的同源 `entry.c` 对照均无摘要。
- [x] 实现 Windows PDB 产物。五目标 Debug/Release 格式与导出、Windows PDB/去符号切换、Linux `.symtab` 正反例及交替缓存通过。Godot 4.5.2 加载 Release 产物并在重载时取消挂起的协程。

测试：

- 五个受测目标在生产路径产出的 `.bc` 按 G0 第 3 条检查摘要块。
- 参数测试断言 Release 编译含 `-O2` 与 `CLtoMode.THIN.cliFlag()`，链接不含任何 ThinLTO 缓存参数。
- 集成测试对各目标做一次 Release 构建并检查格式与导出，Linux 同样检查 `.symtab`；对宿主产物做一次 Godot 加载。
- Debug 与 Release 交替构建，两者缓存互不命中。
- [x] Benchmark Suite 默认使用内嵌 JustClang，只有显式 `--backend zig` 才探测并使用 Zig。报告按 `report-<后端>-<目标架构>-<优化模式>.json` 命名，简报追加 `-min` 后缀。无参入口与显式 `--backend justclang` 共用同一组报告；`CProjectInfo` 五参数构造保持固定 `ZIG_CC`。阶段验收时 Runner 测试 40/40，两个后端的 `collection/array_mutation.gd` 试跑均通过。

验收（G3）：

1. 除 windows-arm64 外的五个目标全部通过；macOS 构建后同一 JVM 能继续构建其他目标。
2. 宿主 Release 产物在 Godot 中加载并通过协程与热重载相关用例。
3. 同一台机器上，对两个后端的编译版 `mean_body_ns` 都大于 0 的用例，计算 justclang/zig 比值，几何平均 ≤ 1.10。超出时先定位原因，不得直接放宽。
   - `mean_body_ns` 已扣除循环开销，极小的用例可能为零或负数。现有报告中 14 个用例里的 `Integer loop` 就是 -7.0，无法计算比值。
   - 这类用例在报告中单独列出两个后端的原始值，只要求状态为 `passed`；不取绝对值，不截断为正数，也不静默丢弃。
   - 除 `Integer loop` 外若还有用例不可测，先查明原因再作结论。
4. 对 §2.1 的小型工程，仅修改 `entry.c` 的 Release `nativeCompile` 中位数 ≤ 3 s。插件工程的全量 Release 耗时不超过同机 zig 的 1.5 倍。

G3 小工程 `nativeCompile`：首次 7730 ms，单文件改动预热后五次 981、1001、968、941、1133 ms，中位 981 ms。插件工程同机串行、独立 JVM、各自全新项目缓存，Release 全量 justclang 46113 ms、Zig 54845 ms，比值 0.841。

G3 运行时对比（Linux x64，Godot 4.5.2，Zig 0.16.0）：同机串行执行两次完整 `benchmark`。两份报告的 14 项路径和采样配置一一对应，均为 `passed`，均值全部为正，无排除项。编译版 `mean_body_ns` 的 justclang/Zig 几何平均为 **0.98571**，单项最高为 `Integer loop`（3795.0 / 3543.6 ns，1.071）。首次运行因外层命令超时只完成 10 项，未计入。

### 阶段 4：切换默认（已完成）

依赖 G2、G3。

改动：

- [x] `defaultFor` 改为 D1；更新 `CompileOptions` 与 `CCompilerKind` 的文档注释。目标矩阵、显式覆盖、真实元数据编译、CLI、启动器、RPC 和显式 TinyCC 打包等 13 类测试 136/136 通过。
- [x] 更新 CLI 帮助中关于默认后端的说明。已用打包后的 `java -jar … --help` 确认支持值、目标范围和 Debug/Release 共用默认规则。

测试：

- 更新断言旧默认规则的用例：`ApiCompileOptionsTest`、`GdccCommandInputTest`、`ApiCompileClassMetadataTest`。这是预期的合同变更；其余失败必须查根因。
- `RpcPackagedTinyCcIntegrationTest` 改为显式请求 `TINY_CC`，保留对 TinyCC 打包与解压的覆盖。
- 新增 `RpcPackagedJustClangIntegrationTest`：用打包后的 jar 启动服务，`cCompilerKind` 为 `null`，Debug 与 Release 各构建一次。
  - 子进程环境中 `PATH` 不含 zig，并移除 `ZIG`、`ZIG_HOME`、`ZIG_ROOT`、`zig`；`user.home` 指向空目录。`ZigUtil` 会检查所有这些位置，只清理 `PATH` 不够。
  - 构建前断言 `server.availableCCompilerKinds` 含 `JUSTCLANG`、不含 `ZIG_CC`。若固定系统路径（如 `/usr/local/bin`）装有 zig，则跳过该用例；CI 的 Linux x64 job 不得跳过。
  - 两次构建的 `buildLog` 都含 `clang object cache`。

验收（G4）：

1. 六个目标的 Debug 与 Release 自动选择都为 `JUSTCLANG`（只检查选择规则，不构建）；RISC-V、Android、Web 都为 `ZIG_CC`。
2. 显式 `ZIG_CC`、`TINY_CC` 行为不变。
3. `RpcPackagedJustClangIntegrationTest` 在没有 zig 的环境中实际执行并通过，默认 Debug 与 Release 构建都由 justclang 完成。
4. 宿主库无法加载时返回普通构建失败，信息包含加载错误和 `--backend zig` 提示，服务进程继续响应。

G4 实测（Linux x64）：本机 `/usr/local/bin/zig` 指向 `/usr/local/zig/zig`。已有 TinyCC bundle 构建完成后，用 `bwrap` 仅在测试进程中隐藏 `/usr/local/zig`，不改系统安装。`RpcPackagedJustClangIntegrationTest` 2/2 通过、0 跳过：实际后端列表含 JUSTCLANG、不含 ZIG_CC，自动 Debug 与 Release 均走 Clang；将解压目录占为普通文件时得到 `BUILD_FAILED` 和 `--backend zig` 提示，服务继续响应，移除阻碍后同进程重试成功。

#### 阶段 1–4 审阅回归

`review-expert-a` 与 `review-expert-c` 已独立复审通过，无待修复的中高风险问题。保留 `GdccVersion.Info` 的三参公开构造以兼容旧调用者；生成版本测试直接核对实际加载的 justclang jar。

- 共享缓存对象可读性：在 Linux 上移除已有对象的读取权限，原本显示命中而 LLD 报权限错误；现在改为未命中并重编成功。缺少版本资源的类目录启动不再复用 `unknown` 条目，完整和裁剪依赖两次试验都成功降级。
- 空间预检期间取消：原本会进入链接；现在中断位保留，链接未执行，旧库未删除。
- 探测：同一套 jar 通过模块路径启动从漏报变为列出 `JUSTCLANG`；模拟未映射的 Linux ppc64le 时不再抛出异常，仍列出 `ZIG_CC`。
- 无外部 LLVM 工具：将构建和格式检查从外部工具检查中拆出。修复前隐藏 LLVM 后两个负例失败、五个目标用例跳过；修复后相同条件下，含五目标 Debug 和 Release 的 100 项测试全部通过。
- 恢复外部 LLVM 工具并仅对测试进程隐藏系统 Zig：导出、符号表、位码正反例、冷热与交替缓存、两种优化级别的编辑器热重载及打包 RPC 共 15 项全部通过，0 跳过。
- 复测小工程单文件改动：Debug 196、252、215、237、194 ms（中位 215 ms）；Release 915、914、985、1058、971 ms（中位 971 ms）。

### 阶段 5：裁剪、打包、发布与 CI

`build-script/`、`.github/workflows/` 修改已获授权。

改动：

- [x] 新增 `gradle/justclang.gradle.kts`：
  - `trimJustClang<Platform>`：输出 `build/justclang/<platform>/justclang-<jv>.jar`。
  - `packageLibs<Platform>`：输出 `gdcc-<v>-libs-<platform>.zip`，根目录为 `lib/`。
  - `packageAllLibs`：以上六个，加通用的 `gdcc-<v>-libs.zip`。
- [x] `packageDistribution<Platform>`：`lib/` 中的 justclang jar 换成对应平台的裁剪版；保留现有 TinyCC MANIFEST 检查。
- [x] `package-full-distributions.sh`：`find_distribution_zip` 排除 `gdcc-*-libs-*.zip`，避免同平台重名。
- [x] `release.yml`：调用 `packageAllLibs`，校验并上传全部 15 个资产（原 9 个 + 6 个平台包）；更新发布说明，注明 windows-arm64 包未经测试，并建议先升级编辑器插件（R10）。
- [x] `ci.yml`：
  - push 路径过滤加入 `build.gradle.kts`、`gradle/**`。
  - Linux x64 job 上传 `gdcc-jar-and-libs` 与六个平台 artifact。平台 artifact 先整理到各自目录再上传，保证 D9 规定的根目录布局。
  - 新增 `package-smoke` job，矩阵为五个宿主（不含 windows-arm64）：下载本平台 artifact 与 gdcc-jre `1.0.1` 的对应包，用该 JRE 的 `java -jar` 编译一个最小的 `project.godot` 工程。Debug 与 Release 分别完成：构建、编辑器扫描、确认扩展已加载、调用编译类的方法、检查返回值与通过标记。流程参照 `ProjectCompileEndToEndTest.publishedProjectLoadsInGodotRuntime`；普通文件模式不生成 `.gdextension`，不能证明库被加载。使用 gdcc-jre 而不是完整 JDK，因为插件用户实际运行的是它。
  - 同一个 job 还下载本次构建的 `gdcc-editor-addon`，在独立的 Godot 工程里加载插件 ZIP 中的原生库，确认 `GdccRpcClient` 可实例化。
  - macOS x64 只跑 `package-smoke`，不跑全量单元测试。

验收（G5）：

本地：六包索引、唯一宿主、资源、许可证和 STORED 检查通过，最大 32,720,305 B；通用包 116,285,713 B，模拟 Actions 外包 121,791,227 B。Zig 0.15.2 重跑全部打包任务 UP-TO-DATE。Linux x64 使用 gdcc-jre 1.0.1、Godot 4.5.2 双模式加载并返回 42，另四个目标交叉构建成功。正式包、full 各三个均验证根目录和唯一宿主。非法索引版本、宿主缺失、重复、缺载荷均拒绝；同一任务替换输入版本后重新产出。其他宿主运行留给 CI。

本地执行工作流的整理和清单步骤：15 个发布资产齐全，七个预览目录根部均为同名主 JAR 和 `-libs.zip`；完整资产在场时重跑 full 成功。未触发远程工作流或发布。

1. 六个平台包各自只含一个 `META-INF/justclang/native/<host>/` 目录，且都含 `resources.xz`；单包 ≤ 40 MB。通用 libs 包和 `gdcc-jar-and-libs` artifact 都小于 128 MiB：v0.0.4 插件拒绝更大的下载，目前余量约 11 MB。
2. 每个平台包与同一个 `gdcc-<v>.jar` 组合后，在对应宿主上通过 `package-smoke`；windows-arm64 包只做第 1 条检查。
3. Linux x64 平台包能交叉编译到其余四个受测目标。
4. 已发布的 v0.0.4 插件能安装新版本并完成一次构建（选中通用包）。
5. `build/distributions` 中已有全部资产时，重新执行 full 打包仍成功。
6. 重复执行 Gradle 打包任务为 UP-TO-DATE；更换 justclang 版本后重新生成。

### 阶段 6A：修复编辑器插件的已有问题

不依赖 justclang，可以在任何时候独立合入，建议最先完成。改动只在 `src/editor_addon` 与对应测试中。

改动：

- [x] JRE（D11）：`install_jre` 改为请求 `releases/tags/1.0.1`。资产选择、校验和检查与复用规则不变。
- [x] 版本列表（E1、E2、E10、E11，D11）：
  - 归并与排序写成 `GdccInstallUtil` 的静态函数，输入已加载的条目，输出每个 run 一条的倒序列表。条目增加 run ID 和 `created_at`。
  - `_load_page` 合并后重建列表，保持当前选择；首次加载时预选第一条。正式版标签页同样预选第一条。
  - 任一标签页加载后没有条目时，显示 D11 规定的提示；正式版使用对应的文字。
  - `open_setup` 重置列表与分页状态；忙时禁用标签页切换；状态文本按标签页保存。
  - 本阶段只查询 `gdcc-jar-and-libs`；平台名在 6B 加入。
- [x] 下载（E5–E8）：
  - 下载文件时不设总时限，改为 60 s 内没有收到新数据就中断，并提示检查网络或代理。读取接口数据仍用 30 s 总时限。60 s 提为测试可替换的变量。
  - 安装前先检查目标目录：已有可用的同一版本时直接选用，不下载。
  - 解压内层 `*-libs.zip` 后立即删除它。
  - 响应为 403 或 429，且响应头 `x-ratelimit-remaining` 为 `0` 时，提示 GitHub 访问次数已达上限，请稍后重试或从本地安装。其他错误沿用现有信息。
- [x] 构建入口（E3、E9，D12）：
  - 编辑器服务提供请求同步、查询同步是否完成和查询脚本数量的接口，供 `gdcc_project_manager.gd` 调用。
  - 没有脚本时由管理器发出提示信号，构建工具栏显示对话框。
- [x] 文件同步（E9、E12、E13）：按 D12 的规则决定脚本内容，读取编辑器状态的代码放在编辑器服务中；空模块不请求分析。
  - 现有引擎测试中，有些用例没有打开标签页或没有修改 `CodeEdit`，而是直接调用 `_validate` 或 `notify_source_changed` 来模拟编辑器修改。若用例随后触发文件同步并期望保留修改，须改为在真实标签页中修改，不能为此放宽规则。
- [x] 构建失败输出（E4）：依次输出 `failureMessage`、`diagnostics` 中的每条错误和 `buildLog`，空的部分跳过。诊断的格式化从现有 `analyze()` 提取，两处共用。
- [x] `locale/zh.po` 增加以上新文本。

验收（G6A）：

本地：真实 GitHub 获取 20 条预览，按 run 去重与时间顺序核对通过，首条及 JRE 1.0.1 安装成功。安装向导、过期分页和重开、工具栏、排除、立即构建、混合标签页、保存/撤销、放弃修改、热重载以及超时后等待旧任务取消均通过。截图按用户选择跳过。

1. `EditorAddonSetupEngineTest`：
   - JRE 请求路径为 `/gdcc-jre/releases/tags/1.0.1`，假服务端不再提供 `releases/latest`。夹具提供六个平台名的资产，确认只选中本机的一个。
   - JRE 的下载、校验、安装和复用步骤在 Linux 上也执行。夹具是一个小型 `tar.gz`，布局与真实包相同，例如 `gdcc-jre-1.0.1-linux-x64/jre/bin/java`；该文件带执行权限，内容是转调测试 JDK 的脚本。现在这些步骤只在 Windows 上、且本地有预置文件时才运行。
   - 测试版列表覆盖：同一 run 有两份 artifact 且旧的排在前面；最后一次运行没有产生 artifact；同一 run 的两份 artifact 分在两页；最新一份已过期而旧的未过期；两个 run 的返回顺序与时间相反。每种情况都检查列表内容、顺序和预选项。
   - 列表为空、第一页全部过期时显示“没有找到可用的预览版”，且没有“加载更多”；接口返回 500 时显示下载错误而不是“没有”。
   - 关闭向导、改变假服务端的返回内容后再次打开，列表与预选项随之更新，安装的是新的 artifact。
   - 延迟返回正式版列表：期间不能切换标签页；完成后切到测试版会发出查询。正式版有条目而测试版为空时，来回切换标签页，各自的状态文本正确。
   - 持续缓慢发送的下载超过停滞时限的总时长后仍成功；停止发送后按停滞时限失败，并清理暂存目录。
   - 重复安装同一版本时，下载请求数不增加；安装目录中没有 `*-libs.zip`；403 且剩余次数为 0 时显示限流提示。
2. `EditorAddonScriptLanguageEngineTest` 的 `dock_compile` 用例：
   - 成功构建后删除全部 `.gd3` 再点击构建：弹出 D12 的提示，服务端没有收到 `module.copy` 与 `compile.start`，“上次构建失败”状态不变，已部署的扩展仍然加载。提示在 5 s 内出现，之后没有“分析持续失败”的警告。
   - 工程只有 `.gd` 时得到同一提示；所有 `.gd3` 都被排除时得到排除设置的提示。
   - 唯一的 `.gd3` 被排除但标签页打开时，可以构建；关闭标签页后得到排除设置的提示。
   - 直接写入磁盘来新建一个 `.gd3`，或修改一个未打开的 `.gd3`，不等待同步、也不触发 `filesystem_changed`，立即点击构建：产物包含新内容。
   - 对未打开的脚本连续写入两次后立即构建：产物包含第二次的内容。第二次写入前先确认第一次的内容已到达服务端、但该脚本仍在等待分析，否则测不到原来的缺陷。
   - 已打开的脚本有未保存且已上传的修改，先更改优化级别再构建：产物仍包含这些修改。关闭该标签页且不保存后再构建：产物使用磁盘内容；修改上传之前和之后关闭各测一次。
   - 以下用例都在真实标签页的 `CodeEdit` 中修改，不调用 `_validate`，并在 1.5 s 内点击构建：输入后不保存，产物使用新输入；输入后保存，产物使用新输入；保存后撤销，产物使用撤销后的内容。各用例都同时打开一个文本文件标签页，并让它排在目标脚本之前，这样漏掉过滤时用例会失败。
   - 从外部修改一个在后台标签页中打开的脚本后构建：产物包含新内容。
   - 脚本有语法错误时，日志含错误信息和脚本路径。
3. `EditorAddonClientAnalysisTest` 通过。中文界面下，对两个新提示（没有测试版、没有脚本）各截图一次。
4. 用真实 GitHub 数据手动验证一次：测试版列表中每个 run 只有一条且按时间倒序；安装第一条和 JRE `1.0.1` 成功。

### 阶段 6B：编辑器插件适配 justclang

依赖阶段 4、5、6A。

改动：

- [x] `gdcc_install_service.gd3`，自动按本机平台下载裁剪后的运行库包：
  - 正式版优先选择 `-libs-<platform>.zip`，没有时回退到 `-libs.zip`（兼容旧版本发布）。
  - 测试版按 D11 的名称规则查询，查询参数和结果过滤两处硬编码名称同时修改。
  - 选中平台包时，安装目录 ID 追加平台名，避免同一版本在不同架构的编辑器间复用错误的包。
  - `cached_compilers()` 只返回可在本机使用的包。下载包、通用包和本地导入包都用同一规则，不依赖目录名：
    - 主 jar 的 `Class-Path` 没有 `justclang-*.jar`：旧版本，可用。
    - 有：`Class-Path` 指向的那个文件必须存在，且其 `META-INF/justclang/bundle.index` 含本机平台的 `native` 行。该行使用 §1.1 的 justclang id，例如 `linux-arm64`，不是发布包平台名。
    - 不能只在 `lib/` 里查找任意 justclang jar。本地导入目前只检查 `gdparser-*.jar` 是否存在，用户把新主 jar 放到旧 `lib/` 旁边时，会缺少或错配 justclang。
  - `_refresh_installed()` 只从过滤后的列表中恢复上次选择。上次保存的包不可用时，不选中任何项。
  - `check_java` 同时读取 JVM 的 `os.arch`（`-XshowSettings:properties`），与编辑器架构不一致时拒绝（JVM 报告 `amd64`/`x86_64`、`aarch64`，Godot 报告 `x86_64`、`arm64`，先归一化再比较），并提示安装对应架构的 Java。`scan_java`、`inspect_java` 使用同一判断。
- [x] `import_compiler`：安装目录标识由仅主 jar 的 SHA-256 改为主 jar 与各依赖 jar 的组合摘要。否则用户先导入了错误平台的 `lib`，更正后重新导入时，会因主 jar 相同而复用旧目录。导入时使用同一可用性规则：缺少对应的 justclang jar，或该 jar 不支持本机平台时直接拒绝，并说明原因。其他依赖缺失时的现有行为不变。
- [x] `gdcc_project_manager.gd`：放宽等待时限，并提为测试可替换的变量。
  - 构建轮询由 120 s 改为 600 s。目前超时后插件报告失败，服务端随后构建成功也不会部署。大型工程的 Windows Release 在开发机上已需约 80 s，较慢的机器或多个项目排队时会超过 120 s。
  - 重新构建前等待旧任务取消，由 15 s 改为 120 s。正在执行的链接不能中断，实测最长 58 s。
- [x] `gdcc_build_toolbar.gd`：显示名改为 `JUSTCLANG` → `Clang (Builtin)`、`TINY_CC` → `TinyCC (Builtin)`、`ZIG_CC` → `Zig`。Auto 提示改为“支持的平台使用内置 Clang，其他平台使用 Zig”，不提及 TinyCC。
- [x] `plugin.gd`：设置枚举改为 `AUTO,JUSTCLANG,ZIG_CC,TINY_CC`。
- [x] `src/editor_addon/project.godot`：示例工程的 `TINY_CC` 改为 `AUTO`。
- [x] 更新 `locale/zh.po`：删除 `Builtin`，加入 `Clang (Builtin)`、`TinyCC (Builtin)` 和其他新增文本。
- [x] `EditorAddonClientAnalysisTest`：该用例逐项检查运行时拼出的翻译，把其中的 `Builtin` 换成上述两个新名称。
- [x] 插件自身的本地库改用 justclang 构建（`EditorAddonProjectInstaller`）：
  - `compileClientLibrary` 的后端由 `ZIG_CC` 改为 `JUSTCLANG`；`compileFixtureLibrary` 服务于测试夹具，保持 zig。
  - 打包时输出每个平台 `buildLog` 的首行，用于确认实际使用的后端。
  - 删除 `main` 中的 zig 检查。不支持的平台由编译器返回普通失败。
  - `DISTRIBUTION_PLATFORMS` 增加 `MACOS_X86_64`，共五个平台；不增加 `WINDOWS_AARCH64`。
  - `COMPILE_TIMEOUT_MINUTES` 由 5 改为 15。单平台在开发机上最长 81 s，CI 机器更慢。
  - 同步更新：类注释、`EditorAddonProjectInstallerTest`、`build.gradle.kts` 的任务说明，以及 `ci.yml` 与 `release.yml` 中的“four platforms”步骤名。
- [x] `EditorAddonSetupEngineTest` 与 `EditorAddonIntegrationProbeTest` 中需要本地构建的用例，前置条件由 zig 改为 justclang 可用且宿主不是 windows-arm64：前者只构建插件本地库，后者使用自动选择的后端。只做分析的用例不受限制。`EditorAddonBootstrapEngineTest` 与 `EditorAddonScriptLanguageEngineTest` 仍会用 zig 构建工程或夹具，保留 zig 前置条件。

验收（G6B）：

本地：先执行 `testClasses`，再用 bwrap 隐藏 Zig，五平台 Release 打包 5 分 14 秒，五轮均报告 `[gdcc] clang object cache: 0 hits, 5 misses`。检查 PE/ELF/Mach-O 架构、十个绑定和 `reloadable = false` 通过。

Linux x64 实测发布 ZIP：新插件选中本机包，Auto Debug → 热重载 → Auto Release 方法返回 41 → 42 → 43。分别使用已发布的 v0.0.4 插件配新服务和新插件配 v0.0.4 服务，均选中通用包并构建返回 41。Windows x64、macOS 双架构的真实编辑器验证待执行。

在单独的测试服务中注入引擎失效状态，Auto 失败时编辑器输出 `restart the GDCC server or process`，同一会话显式选择 Zig 后编译成功、方法返回 41。未主动触发真实 native 崩溃。兼容探针退出时 Godot 仍有 `ObjectDB` 泄漏警告。

1. `EditorAddonSetupEngineTest` 覆盖：平台包优先；旧版发布回退到通用包；资产顺序打乱后结果不变；更换 `lib` 后重新导入得到新目录；测试版平台 artifact 按真实文件名与布局完成查询、下载、解压和依赖检查；没有平台 artifact 时改用通用名称，翻页时名称不变；架构不一致的 Java 被拒绝。
   同一缓存目录中放入本机平台包、其他平台包、通用包和不含 justclang 的旧包：其他平台包不出现在列表中，即使它是上次保存的选择也不会被选中，其余三个都可见。导入其他平台的包时被拒绝；新主 jar 配旧 `lib/`（没有 justclang jar，或只有其他版本的 justclang jar）时也被拒绝。
2. 新插件连接 v0.0.4 服务端时，后端列表和 Auto 构建正常；旧插件连接新服务端时，Auto 构建正常。
3. 在 Linux x64 与 Windows x64 编辑器中完成：安装 → 启动服务 → Auto Debug 构建 → 修改脚本并热重载 → Auto Release 构建。
4. 引擎失效后，编辑器日志显示重启提示；用户改选 Zig 后可以继续构建。
5. `EditorAddonClientAnalysisTest` 通过；英文和中文界面各截图一次，确认新名称与提示。除后端名称外，插件文本中没有 TinyCC。
6. 插件打包过程不使用 zig，分两步验证：先在有 zig 的环境中执行 `testClasses`；再从 `PATH` 和 `ZIG*` 环境变量中移除 zig，执行 `buildAddonAllPlatform --args=--package`。安装器输出每个平台的 `buildLog` 首行，五个平台都必须以 `[gdcc] clang object cache` 开头；只移除环境变量不够，`ZigUtil` 还会查找固定系统路径和用户目录。压缩包含五个平台的本地库，且各库架构正确。
   首次检出时仍需要 zig：`processResources` 依赖 `buildTinyccBundle`，后者用 zig 构建 TinyCC。本特性不改变这一点。
7. Linux x64 与 Windows x64 的插件引擎测试使用 justclang 构建的本地库并通过；macOS x64 与 macOS aarch64 上，编辑器能加载发布包中的插件并注册 `GdccRpcClient`。
8. 缩短上述两个时限后用延迟返回的假服务端验证：任务在时限内完成时正常部署；取消后旧任务延迟结束时，重新构建能等到它结束并成功。

### 阶段 7：文档收口

§9 的事实文档和双语 README 已更新。全部验收前保留计划和未覆盖项。

#### 阶段 5–7 审阅回归

- 复现：第一页 20 条预发布隐藏后续正式版；已安装包的 JustClang JAR 被换成其他宿主后，重复安装仍失败。分别保留正式版原始分页边界、并排发布并复用验证通过的修复副本。平台与通用资产使用不同 URL、载荷和请求计数。
- 复现：损坏的插件库不影响原编译器烟测。五宿主 CI 现另行加载实际插件 ZIP 并检查 `GdccRpcClient`。Linux x64 真包通过，损坏库时两次游戏烟测仍通过、插件检查失败。
- 补充空模块不再分析或重试的断言；核对缓存失效行为、按目标选后端和 Zig/macOS 测试边界，修正对应事实文档。
- 修复后 `EditorAddonSetupEngineTest`、`EditorAddonClientAnalysisTest`、`EditorAddonIntegrationProbeTest` 和 `EditorAddonScriptLanguageEngineTest.dockCompileCopiesDiagnosticsModule` 共 11 项通过，零跳过。两位独立审阅者均已复审通过。
- 修复后再次隐藏 Zig，五平台增量打包用时 4 分 40 秒，每个平台均为 `4 hits, 1 misses`。五个本地库的架构和十条绑定检查通过。Linux x64 使用最终 ZIP 实跑 `package-smoke.sh`，Debug 与 Release 各输出一次 `GDCC_PACKAGE_PASS`，插件输出 `GDCC_ADDON_PASS`。
- 旧插件配新服务的探针曾在构建成功后退出时收到信号 11，单独复测返回 `BUILD_PASS 41`、进程退出码 0，未再次触发；退出时仍有上述 `ObjectDB` 警告。未确认异常原因。

## 7. 风险登记

| 编号 | 风险 | 处理 |
|---|---|---|
| R1 | 升级 justclang 引入回归，或改变链接参数顺序 | 版本固定；升级须重新通过 G0 与 `.symtab` 检查 |
| R2 | native 崩溃会终止编译服务 | 与 TinyCC 相同的已接受取舍。已知触发点由 D3、D4、D7 规避；用户可切换 zig |
| R3 | 小型工程 Debug 首次构建约 3–5 s，Release 首次约 7–10 s 且不能并行；第一次使用另需约 4–5 s 解压 | D4 缓存；共享缓存根跨项目复用 |
| R4 | 首次使用占用约 181 MB 缓存，升级后旧目录不自动清理 | 文档说明位置与手动清理方法 |
| R5 | Linux 产物没有 DWARF | 保留符号表；源码级调试使用 zig；U3 可后续补齐 |
| R6 | JitPack 首次下载约 114 MB，CI 可能超时 | 依赖 Gradle 缓存；失败时重试，不引入第二来源 |
| R7 | 取消要等当前 native 调用结束；大型工程的 Release 链接可达一分钟 | D6；RPC 文档已有 tinycc 的同类说明，补充 justclang。插件等待时限见阶段 6B；已发布的 v0.0.4 插件仍为 120 s，超大工程需升级插件 |
| R8 | 大型工程的 Debug 增量构建比现在慢数倍（插件工程只改 `entry.c` 时约 6.9 s，现在为 0.6–0.8 s） | 用户已接受，换取 Debug 与 Release 工具链统一（D1）。拆分 `entry.c` 可进一步改善，不在本特性范围内 |
| R9 | JVM 只有一个可用 CPU 时，native 调用占住唯一的虚拟线程载体，服务端在调用结束前不响应 RPC | 接受。实测单核时停顿 24 s，双核及以上最长约 0.1 s；Godot 编辑器最低配置列出的 CPU 均不少于两核 |
| R10 | 已发布的 v0.0.4 插件下载约 117 MB 的通用包时，仍受 300 s 总时限限制，平均速度需达到约 390 KB/s，否则安装失败 | 无法修改已发布的插件。在发布说明中建议先升级插件，或手动下载后从本地安装 |

## 8. 权限与确认清单

用户已确认：

1. 可以修改构建文件：`build.gradle.kts`、`gradle/`。
2. 保留约 117 MB 的通用 `-libs.zip`，兼容已发布的插件（D9）。
3. 不修复 windows-arm64 目标，也不纳入测试（1.2）。
4. 插件自身的本地库改用 justclang 构建（阶段 6B）。
5. 接受大型工程的 Debug 增量构建变慢；不推荐用户使用 TinyCC（D1、1.2）。
6. 修复插件的已有问题（阶段 6A），JRE 使用 `1.0.1`。

以下文件均已获授权，Git 提交与 PR 除外：

1. 阶段 5、6B：`.github/workflows/ci.yml`、`release.yml`；阶段 5：`build-script/package-full-distributions.sh`。
2. 阶段 6B：`src/editor_addon/project.godot`。
3. 阶段 7：根目录的 `README.md`、`README.zh-CN.md`。
4. 各阶段的 Git 提交与 PR。

## 9. 文档收口

全部验收通过后：

- [x] 新增 `justclang_compiler_implementation.md`，只记录当前事实与长期合同，并接管编译器选择规则；全部验收通过后再删除本文。
- [x] `tinycc_compiler_implementation.md` §1：定位改为可选后端，选择规则改为引用新文档。
- [x] 将 `tinycc_compiler_implementation.md` 和 `backend_build_system_implementation.md` 的 `TinyCcObjCache`、`TinyCcObjCacheTest` 引用更新为 `CObjectCache`、`CObjectCacheTest`，补入 JustClang 的测试入口。
- [x] `backend_build_system_implementation.md`：组件表、后端差异与缓存章节。
- [x] `doc/gdcc_c_backend.md`：缓存与 `stripNativeSymbols` 说明。
- [x] `../api/rpc_api_implementation.md`、`../api/json_rpc_service_implementation.md`：枚举值、默认规则、取消延迟；`json_rpc_service_implementation.md` 中插件构建入口的 zig 说明与平台列表。
- [x] `../cli/cli_implementation.md`：`--backend`、项目设置、发布包。
- [x] `../editor_addon/gd3_editor_integration_implementation.md`：后端名称、Auto 规则、安装资产；测试版的归并、排序与空列表提示；下载停滞时限；构建前的文件同步、脚本检查与失败输出；JRE 安装一节改为固定版本与六平台；分发一节改为五平台与 justclang。
- [x] `README.md`、`README.zh-CN.md`：下载说明与平台包；Linux 宿主最低为 Ubuntu 20.04（glibc 2.31、系统 `libstdc++`）。

## 10. 验证命令

```bash
./gradlew classes jar --no-daemon --info --console=plain
script/run-gradle-targeted-tests.sh --tests CObjectCacheTest,TinyCcCompilerNativeFakeTest,JustClangCompilerTest
script/run-gradle-targeted-tests.sh --tests JustClangCompilerIntegrationTest,JustClangRuntimeTest,MinicoroTlsIsolationParityTest,MinicoroTlsUnloadReclaimTest
script/run-gradle-targeted-tests.sh --tests ProjectCompileEndToEndTest,GodotEditorHotReloadIntegrationTest.justClangDebugReloadPreservesInstancePropertiesAndRunsNewCode,GodotEditorHotReloadIntegrationTest.justClangReleaseCancelsPendingCoroutinesOnReload
./gradlew benchmark --args="--backend justclang" --no-daemon --info --console=plain
./gradlew benchmark --args="--backend zig" --no-daemon --info --console=plain
script/run-gradle-targeted-tests.sh --tests CProjectBuilderCompilerSelectionTest,CrossBackendIncludeStabilityTest,RpcJsonCodecTest,GdccCommandInputTest
script/run-gradle-targeted-tests.sh --tests ApiCompileOptionsTest,ApiCompileClassMetadataTest,RpcPackagedTinyCcIntegrationTest,RpcPackagedJustClangIntegrationTest
./gradlew packageAllLibs packageDistribution --no-daemon --info --console=plain
```
