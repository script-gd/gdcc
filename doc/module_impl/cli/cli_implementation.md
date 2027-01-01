# GDCC CLI 实现说明

> 本文档作为本地 `gdcc` 命令行适配层的长期事实源。CLI 是
> `gd.script.gdcc.api.API` 之上的薄适配层：它从宿主机 `.gd` 文件或一个
> `project.godot` 准备一个 API module，配置 compile options 与顶层 canonical
> name 映射，启动一个 compile task，drain task events，并把最终结果渲染给终端
> 用户；项目模式下还会把成功产物发布到项目 `bin/`。本文档替代旧的
> `cli_implementation_plan.md`，不再保留实施步骤、进度记录或验收流水账。

## 文档状态

- 状态：事实源维护中
- 更新时间：2026-11-05
- 适用范围：
  - `src/main/java/gd/script/gdcc/Main.java`
  - `src/main/java/gd/script/gdcc/cli/**`
  - `src/main/java/gd/script/gdcc/util/ConsoleOutputUtil.java`
  - `src/main/java/gd/script/gdcc/util/FileLockGuard.java`
  - `src/main/java/gd/script/gdcc/util/GdccVersion.java`
  - `build.gradle.kts`
  - `src/test/java/gd/script/gdcc/cli/**`
  - CLI 行为依赖的聚焦 API / frontend / backend 测试
- 直接事实源：
  - `doc/module_impl/api/rpc_api_implementation.md`
  - `doc/module_impl/common_rules.md`
  - `doc/module_impl/frontend/frontend_rules.md`
  - `doc/module_impl/frontend/runtime_name_mapping_implementation.md`
  - `doc/module_impl/frontend/gdcc_facing_class_name_contract.md`
  - `src/main/java/gd/script/gdcc/api/API.java`
  - `src/main/java/gd/script/gdcc/api/CompileOptions.java`
  - `src/main/java/gd/script/gdcc/api/CompileResult.java`
  - `src/main/java/gd/script/gdcc/api/CompileTaskSnapshot.java`
  - `src/main/java/gd/script/gdcc/api/CompileTaskEvent.java`
  - `src/main/java/gd/script/gdcc/frontend/FrontendClassNameContract.java`
  - `src/main/java/gd/script/gdcc/frontend/sema/FrontendClassSkeletonBuilder.java`
  - `src/main/java/gd/script/gdcc/util/GdccVersion.java`
  - `build.gradle.kts`
- 关联事实源：
  - `src/main/java/gd/script/gdcc/backend/c/build/CProjectBuilder.java`
  - `src/test/java/gd/script/gdcc/api/**`
  - `src/test/java/gd/script/gdcc/backend/c/build/**`
  - `doc/module_impl/editor_addon/gd3_editor_integration_implementation.md`
  - `src/editor_addon/addons/gdcc/**`（`.gd3` 排除 glob、库命名与描述文件格式的对齐基准）
- 明确非目标：
  - 不实现网络或 RPC transport。
  - 不在 CLI 代码中实现第二套编译管线。
  - 除 `--prefix` 展开所需的窄范围 source-name discovery preflight 外，不让 CLI 直接 parse / lower / codegen。
  - 不新增一套镜像 `CompileOptions` 的配置抽象。
  - 不在 build 后移动或重命名 backend 产物。
  - 不做场景/Script 挂载转换、Autoload 改写或 UID 迁移。
  - 不启动 Godot、不写入 `.godot/extension_list.cfg`，也不主动控制正在运行的编辑器；
    文件发布成功与编辑器已加载扩展是两个不同状态。

---

## 1. 职责与分层

`Main` 只负责入口路由：首参为 `serve` 时委托 `gd.script.gdcc.rpc.RpcServeCommand`（网络传输属于 RPC
适配层，见 `doc/module_impl/api/json_rpc_service_implementation.md`，不属于 CLI 范围），其余情况委托
`GdccCommand.execute(args)`。命令行解析、host input 准备、API 调用和终端渲染都收敛在
`gd.script.gdcc.cli` 包内；公共 API、frontend、backend 和根包不承载 CLI helper。

CLI 的合法职责是：

- 解析 picocli 命令行参数。
- 处理 `--help` / `--version` 这类 picocli early-exit 输出。
- 在 API state mutation 前完成 host input 边界校验。
- 把 host `.gd` 文件读成 UTF-8 文本，并写入一个 API module VFS。
- 构造 API `CompileOptions`。
- 组装顶层 source-name 到 canonical-name 的 mapping。
- 启动并等待一个 API compile task。
- 按 verbosity level 渲染 diagnostics、events、artifacts、output links 与 build log。

CLI 不拥有 frontend / LIR / backend 语义。source collection、semantic diagnostics、lowering、C codegen、artifact publication
继续由 API pipeline 及其下游模块负责。

---

## 2. 命令面

当前命令形态：

```powershell
gdcc [options] <files...>
```

`files` 中存在且只存在一个 basename 为 `project.godot` 的 positional 时进入项目模式，
其余 positional 作为显式 `.gd` 源参与同一次编译；否则为文件模式：

```powershell
gdcc game/project.godot [options] [explicit.gd ...]
```

稳定选项：

- `files`：非空宿主机输入列表。文件模式下每个输入都必须是 `.gd`；项目模式下允许至多一个
  `project.godot`，其余输入必须是 `.gd`。多个 `project.godot` positional 报 usage error。
  `.gd` 源只能经命令行显式传入；CLI 不在 `project.godot` 中新增源清单或其他配置项。
- `-o` / `--output <output>`：可选 output target path；项目模式下仅选择内部构建目录，不改变 `bin/` 发布目的地。
- `--prefix <prefix>`：为顶层 source name 生成 canonical prefix。
- `--class-map Source=Canonical`：显式顶层 source-to-canonical mapping，可重复传入。
- `--gde <version>`：Godot GDExtension API 版本。支持 `4.5.1`（默认）、`4.8.0`（也可写作 `4.8`）。
- `--opt` / `--optimize <level>`：C backend 编译优化等级。支持 `debug`、`release`，默认 `debug`。
- `--target <platform>`：C backend 目标平台。默认 native host platform。
- `--web-coro-stack-kib <KiB>`：Web 上每个协程的 C 栈大小，默认 256，最小 32。
- `--web-coro-asyncify-kib <KiB>`：Web 上每个协程的 Asyncify 缓冲区大小，默认 16，最小 1。
- `--backend <backend>`：支持 `justclang`、`zig`、`tcc`。省略时读取项目设置，自动选择只看目标平台。
- `--justclang-processes <count>`：文件模式、项目模式和 `serve` 均可指定 JustClang 最大进程数
  （1..2147483647）。`1` 在宿主进程内编译；大于 `1` 时按需启动并复用编译子进程。
  首次配置优先级为显式参数、JVM 属性 `gdcc.justclang.processes`、环境变量
  `GDCC_JUSTCLANG_PROCESSES`、默认 `1`。这不是模块选项，CLI 不读取编辑器的编译服务器设置。
  同一宿主只能在线调大上限，调小须以新参数重启该宿主。
- `--project <project.godot>`：Godot 项目文件。文件模式下，仅当所有输入脚本的最近 `project.godot` 都是该文件时，成功编译后生成
  `.gdextension` metadata 文件。项目模式下该选项只允许指向同一个 `project.godot`，且不额外生成 sidecar metadata。
- `-v` / `--verbose`：可重复传入的 verbosity flag。`-v` 为 level 1，`-vv` 为 level 2。
- `-V` / `--version`：输出编译器构建版本信息并退出，不创建 API module 或 compile task。

`packageAllLibs` 生成通用 `gdcc-<v>-libs.zip` 与六个按宿主裁剪的 `gdcc-<v>-libs-<platform>.zip`。
解压使 `lib/` 与同版本主 JAR 同级。宿主名为 `linux`、`macos` 或 `windows` 加 `-x64` 或 `-aarch64`。
三个启动器包及对应 full 包使用裁剪版，保留交叉编译资源；full 另含 JRE、Zig。默认 JustClang 可交叉编译 Windows ARM64 扩展，尚未在该平台上验证编译或运行。

示例：

```powershell
gdcc src/player.gd src/enemy.gd
gdcc -o build/demo src/player.gd src/enemy.gd
gdcc -o build/demo --prefix Game_ src/player.gd src/enemy.gd
gdcc -o build/demo --class-map Player=RuntimePlayer --class-map Enemy=RuntimeEnemy src/player.gd src/enemy.gd
gdcc -o build/demo --gde 4.5.1 -v src/player.gd src/enemy.gd
gdcc -o build/demo --optimize release --target linux-x86-64 src/player.gd
gdcc --project game/project.godot -o build/demo game/src/player.gd
gdcc game/project.godot
gdcc --justclang-processes 4 game/project.godot
gdcc serve --justclang-processes 4
gdcc game/project.godot game/src/explicit_helper.gd
gdcc --opt release --backend zig game/project.godot game/src/explicit_helper.gd
gdcc --version
```

picocli 解析阶段发现的 option / parameter 错误属于 usage error，返回 exit code `2`，且不进入 command body。

`--help` 和 `--version` 由 picocli 标准 help/version option 短路处理，返回 exit code `0`，且不要求 `files` 参数。

### 2.1 构建版本资源

Gradle 在 `processResources` 前生成临时 classpath resource：

```text
gdcc-version.properties
```

该资源包含：

- `version`：当前 Gradle project version。
- `branch`：构建时 `git rev-parse --abbrev-ref HEAD` 的结果。
- `commit`：构建时 `git rev-parse --short HEAD` 的结果。

资源写入 `build/generated/resources/gdccVersion`，并通过 main source set 进入运行时 classpath。运行时代码不读取 jar manifest，也不在 CLI 内执行 git 命令。

`GdccVersion` 是读取该资源的工具类。它首次调用时加载 properties，随后缓存同一个 `Info` 实例；如果资源不存在，显示值降级为 `unknown`，以便 IDE/classpath 运行仍能完成 `--version` 输出。

### 2.2 Jar Distribution

Gradle 的 `jar` task 生成可通过 `java -jar` 启动的主 jar。manifest 固定包含：

```text
Main-Class: gd.script.gdcc.Main
Class-Path: lib/<runtime-dependency>.jar ...
```

`Class-Path` 条目只使用相对路径和 `/` 分隔符，指向主 jar 同级目录下的 `lib` 文件夹。运行时依赖来自 Gradle `runtimeClasspath`；`compileOnly` 依赖不进入 `lib`，也不写入 manifest。

`syncRuntimeLibs` task 将 runtime dependencies 同步到：

```text
build/libs/lib/
```

`jar` task 依赖 `syncRuntimeLibs`，因此直接运行 `jar` 也会刷新同级 `lib` 文件夹。

`buildZigLauncher` task 使用 Zig 0.15.2 构建默认 native launcher 矩阵：

```text
windows-x86_64/gdcc.exe
linux-x86_64/gdcc
linux-aarch64/gdcc
```

`packageDistribution` task 是聚合任务，生成三个平台 zip distribution：

```text
build/distributions/gdcc-<version>-windows-x86_64.zip
build/distributions/gdcc-<version>-linux-x86_64.zip
build/distributions/gdcc-<version>-linux-aarch64.zip
```

每个 zip 顶层只包含对应平台的 launcher、主 jar 与 `lib/` 文件夹，不包含其他平台 launcher。launcher 与主 jar 同级，最终仍通过 classpath-style `java -jar gdcc-<version>.jar` 启动；module-path 启动不依赖 manifest `Class-Path`，不属于当前分发合同。

launcher 启动时从自身可执行文件同级目录扫描 `gdcc-*.*.*.jar`，不依赖构建时固定 jar 文件名。在选择普通 jar 前，
launcher 会先扫描 `gdcc-*.*.*-update.jar`；若恰好存在一个 update jar，则删除同目录下所有普通 `gdcc-*.*.*.jar`，
再把该 update jar 重命名为去掉 `-update` 的普通 jar 名称，并启动重命名后的 jar。若存在多个 update jar，或没有 update jar
但匹配到多个普通 jar，launcher 以错误退出并要求用户删除多余文件。launcher 保留 JVM 参数
`--enable-native-access=ALL-UNNAMED`，用于进程内 TinyCC 的 FFM 调用。gdparser 在 `lib/`
中作为纯 Java JAR 分发，launcher 不传解析器原生资源路径。

launcher 使用自身可执行文件同级目录作为本地工具链优先搜索根，不使用用户当前工作目录作为本地搜索根。启动 Java 前会优先检查同级的 `java`、`java/bin/java`、`jre/bin/java`、`jdk/bin/java`，随后才检查 Java 环境变量、`PATH` 与常见系统位置，并且只接受 `java --version` 报告为 25 或更高版本的运行时。launcher 还会优先检查同级的 `zig`、`zig/zig`、`zig/bin/zig`；若找到 Zig 可执行文件，会在传给 JVM 的环境中设置 `ZIG_HOME=<zig-executable-dir>`，使 Java 侧 `ZigUtil` 可以优先复用分发包旁边的 Zig。找不到 Zig 不再导致启动失败（zig 发现已降级为可选，`--backend justclang` 可在无 zig 环境完成编译）；若找不到 Java 25+，launcher 仍以错误退出。launcher 错误文本支持英文与中文，会根据 `LC_ALL`、`LC_MESSAGES`、`LANG`、`LANGUAGE` 中的首个受支持语言环境选择翻译；Windows 在环境变量未命中时会使用系统 UI 语言偏好，再回退到用户 locale。不支持的语言环境回退英文。Windows 控制台错误输出使用 UTF-16 console API，避免非 UTF-8 代码页下中文错误文本乱码；重定向输出仍保留 UTF-8 字节。

Windows Java 常见系统位置包括 `%ProgramW6432%`、`%ProgramFiles%`、`%ProgramFiles(x86)%` 下的常见 JDK vendor 目录，以及 `%USERPROFILE%/.jdks` 和 `%LOCALAPPDATA%/Programs/Java` 下的一层 JDK 目录。

native 构建环境合同按后端不同：JustClang 内置宿主库和交叉编译资源，zig 后端使用 zig 自带 sysroot，构建自给；TinyCC bundle 矩阵由 Java 25 构建器调用 Zig 交叉构建，不需构建机的目标 SDK，但 TinyCC 运行时仍需目标机开发头/CRT/库（Linux 为 glibc 开发环境，macOS 为标准 CLT SDK）。三种后端产物在 Linux 上均动态链接 glibc，部署兼容性以实测动态依赖为准。每个主 JAR 在 `gdcc/tinycc-bundle/<platformKey>/` 同时携带 Windows x86_64、Linux x86_64、Linux aarch64、macOS aarch64 四套完整 bundle，zip 随该 JAR 分发；运行时按本机平台从 classpath 校验并安装到 `<OS.get_cache_dir()>/gdcc/tinycc/<key>/`（系统缓存根与 Godot 对齐，macOS 使用 `$HOME/Library/Caches`，Linux 支持 `XDG_CACHE_HOME`），不要求设置 `GDCC_TINYCC_HOME`。该变量仍是显式覆盖且优先级不变，平台回退与安装合同详见 `../backend/tinycc_compiler_implementation.md` §4.2。

`processResources` 依赖四平台 `buildTinyccBundle`，完整矩阵成功后统一发布至
`build/tinycc-bundle/` 并复制到主 JAR。平台 zip 打包前仍确认其对应平台 MANIFEST 存在；
不需要人工 stage 平台载荷。构建载荷的交叉编译不扩展 TinyCC 运行时的 host == target 边界。

---

## 3. 输入与 Module 准备

### 3.1 文件模式输入

每个 input 必须满足：

- path 文本非 blank。
- 宿主机文件存在。
- 不是目录。
- 是 regular file。
- 文件名以 `.gd` 结尾。

违反以上条件时，CLI 在创建 API module 和 compile task 前返回 usage error。

输入文件按 UTF-8 读取。每个文件写入同一个 API module VFS，布局为：

```text
/src/%04d/<host-file-name>
```

其中 `%04d` 是输入参数顺序的补零 index。该 index 让普通输入规模下的 lexical order 与参数顺序一致，也避免不同目录下同名
basename 互相覆盖。`displayPath` 保留用户传入的原始 host path 文本，因此 diagnostics 与 `CompileResult.sourcePaths()` 面向终端用户显示真实输入路径，而不是 synthetic VFS path。

文件模式的 `.gd` 不从 host path、`/src/0000/` 或 `--project` 推导脚本资源目录。合法的相对 `@icon("art/hero.svg")`
会在 stderr 输出定位到注解的 `WARNING sema.icon_path_without_base`，跳过本类声明而保留同模块继承，
无其他错误时退出 0。可改用 `@icon("res://art/hero.svg")` 或项目模式。非法注解仍导致编译失败。

重复 host file argument 当前被视为用户有意创建重复 source entry。来自不同目录的两个 `main.gd` 也会作为独立 VFS files
写入；如果它们都依赖默认 `Main` source name，frontend diagnostic 是权威结果，CLI 不隐藏或改写该冲突。

### 3.2 项目模式输入

`GodotProjectInput` 加载 positional `project.godot`（必须存在、是 regular file、可解析），读取
`application/config/name`（要求非空）与 `gdcc/*` 设置；`GodotConfigFile` 解析器支持 section、
转义、多行值、字符串/布尔/整数/字符串数组与 `PackedStringArray` 字面量，未消费的值保留原始
文本，畸形语法带 `origin:line` 报错。feature-override 兄弟键（如 `optimization_level.release`）
在 CLI 消费键上被拒绝。

最终源集为“自动发现的 `.gd3` ∪ 显式指定的 `.gd`”，由 `GodotProjectSourceCollector` 准备：

- 以项目文件定位资源根递归扫描 `.gd3`；点目录跳过；`gdcc/sync/excluded_globs`（缺省
  `["addons/gdcc/*"]`）按 Godot `String.match` 语义匹配（`*` 跨 `/`、`?` 单码点且不匹配 `.`）；
  `addons/gdcc/`、`.godot/`、`bin/` 永不进入；遇到含 `project.godot` 的嵌套子项目停止进入该子树。
  遍历不跟随目录符号链接；未被排除的 `.gd3` 文件链接在收集时拒绝。
- 显式 `.gd` 相对 CLI 工作目录解析，必须是项目资源树内可读的 regular file；文件本身为符号
  链接时拒绝，路径经 real-path 校验不得越出本项目或落入其他项目；它可以命中已被 glob
  排除的路径，但仍不能落入托管区域。
- 源按项目相对路径去重、排序；空源集报 usage error（仅显式 `.gd` 也是合法源集）。全部源
  读成 UTF-8 后才创建 module，文件不可读、坏 UTF-8 或准备期变动在 module 创建前整体失败；
  读取以 `NOFOLLOW_LINKS` 打开，并用 size/mtime/fileKey 与 real-path 做读取前后比对。
- VFS 布局为 `/src/<项目相对路径>`，`displayPath = res://<相对路径>`，同时上传真实宿主绝对路径；
  三者分别驱动 VFS、诊断/`source_res_path` 与 `source_path` 元数据。
- 自动 `.gd3` 与显式 `.gd` 的相对 `@icon` 都以 `displayPath` 所在目录为基准。`res://actors/hero.gd3`
  的 `@icon("../art/hero.svg")` 注册为 `res://art/hero.svg`，`--prefix` 或 `--class-map` 只改变注册名。
  GDCC 不复制纹理到 `bin/`，不新增或管理 `[icons]`。本类或同模块祖先提供的路径优先于同名配置。

显式 `.gd` 只表示与 `.gd3` 同等的编译输入，不会让 Godot 把磁盘 `.gd` 当作脚本资源；若其
`class_name` 与编译出的原生类同名，Godot 仍可能报 `Class "X" hides a native class`。CLI 不
自动擦除或改名，可由既有 class map 区分；class map 无法分开两个本就相同的 source name，
后者需要修改源码类名。

---

## 4. Output Target 合同

### 4.1 默认 output target

省略 `-o` / `--output` 时，CLI 从已通过输入校验的 host file names 推导默认 output target：

1. 对每个输入文件取 host file name。
2. 去掉末尾 `.gd` 后缀。
3. 按命令行输入顺序用 `_` 连接。
4. 将连接后的字符串当作无父路径 output target。

例如：

```powershell
gdcc src/player.gd src/enemy.gd
```

等价于：

```powershell
gdcc -o player_enemy src/player.gd src/enemy.gd
```

来自不同目录的 `one/main.gd` 与 `two/main.gd` 会推导为 `main_main`；CLI 不做去重或 sanitization。

### 4.2 显式 output target

显式 `-o` / `--output` 使用一个 path 参数：

```text
-o <output-dir>/<module-name>
```

映射规则：

- 最后一个 path segment 是 API `moduleId` 和 `moduleName`。
- 完整 path 是 `CompileOptions.projectPath`，也是该 CLI target 的 concrete host build directory。
- 无父路径 output target 使用当前工作目录下的同名 build directory。
- output target 是宿主机文件系统路径，不是 API VFS path。

示例：

```text
-o build/demo
```

含义：

- API module id/name：`demo`
- 宿主机构建目录：`build/demo`

显式 blank output path、root-only path、以及被 `API.createModule(...)` 拒绝的 module name 都以 usage error 失败。

### 4.3 Artifact 命名与报告

CLI 不改变 `CProjectBuilder` 的 native artifact 命名。当前 native artifact 由 backend 按如下规则命名：

```text
<module>_<optimization>_<architecture>.<platform-extension>
```

例如 native Windows debug x86_64 下：

```text
build/demo/demo_debug_x86_64.dll
```

成功输出时，CLI 从 `CompileResult.artifacts()` 报告 artifact path，不自行猜测、不移动、不重命名 backend 产物。

### 4.4 `.gdextension` metadata 生成

文件模式下，CLI 可以在成功编译后生成 Godot 可读取的 `.gdextension` 文件。该行为由 `--project <project.godot>`
启用，但是否写文件取决于输入脚本是否都属于同一个 Godot 项目：

- `--project` 必须指向真实存在的 `project.godot` regular file，否则在创建 API module 前返回 usage error；
  不存在与存在但不是 regular file 的路径分别使用明确错误信息。
- 对每个输入 `.gd`，CLI 从该文件的父目录向上查找最近的 `project.godot`。
- 当且仅当所有输入文件找到的最近 `project.godot` 都等于 `--project` 传入的文件时，CLI 在成功编译后写 metadata。
- 省略 `--project`、某个输入不在任何 Godot 项目下、或某个输入属于另一个更近的 Godot 项目时，CLI 不生成 metadata。
- metadata 文件位于 output target directory 内，文件名等于该目录名加 `.gdextension`。例如 `-o build/demo`
  会生成 `build/demo/demo.gdextension`。
- metadata 内的 library path 使用相对 `.gdextension` 文件所在目录的路径。当前 backend artifact 写在同一个 output
  directory 下，因此通常是 artifact 文件名。
- `web-wasm32` 对应 `.wasm`。文件模式的键为 `web.debug.wasm32.nothreads.web_extensions` 或
  `web.release.wasm32.nothreads.web_extensions`。
- macOS 产物使用 `lib*.dylib`，metadata 平台名为 `macos`；arch-qualified 键里 AArch64 写 Godot 的 `arm64`（`macos.debug.arm64`）。

`GdextensionMetadataFile` 从编译结果的 `godotVersion.compatibilityMinimum` 取最低版本。以下为 Linux x86_64 上默认目标的 Debug 示例：

```text
[configuration]

entry_symbol = "gdextension_entry"
compatibility_minimum = "4.5"
reloadable = true

[libraries]
linux.debug = "libdemo_debug_x86_64.so"
linux.release = "libdemo_debug_x86_64.so"
```

CLI 只生成 `.gdextension` 文件，不修改 Godot 的 `.godot/extension_list.cfg` 或编辑器缓存。用户仍可在 Godot 项目中按
Godot 的 extension loading 流程启用该文件。

### 4.5 项目模式工作目录与 `bin/` 发布

项目模式的 output target 仍是“目录最后一段 = moduleId/moduleName、完整 path = `projectPath`”，
但 `-o` 只允许落在 CLI 缓存子树或项目之外的非祖先目录：默认是
`.godot/gdcc/cli/<safeName>_<root+name hash16>/`，显式 `-o` 不能进入任何 Godot 项目的资源树、
不能落到 regular file 上；拼写路径与符号链接解析后的真实落点按同一边界双重校验。

成功编译后 `GodotProjectPublisher` 把结果动态库发布到项目 `bin/` 并维护唯一的
`bin/gdcc.gdextension`（addon 兼容格式）：

- 发布只使用本次成功结果中唯一匹配目标平台的动态库，不扫描构建目录猜测产物；C、object、
  PDB 等留在工作目录。编译前在锁内完成 `bin/`、既有描述文件、所有权元数据与全量
  `[libraries]` 合并计划的校验；描述文件不存在时按新建处理，存在但未托管/坏类型/畸形键
  直接拒绝，不创建 module。
- 描述文件写入 `entry_symbol = "gdextension_entry"`、`reloadable = true`、`gdcc_managed = true`。
  各平台共用一个 `compatibility_minimum`，取最后一次成功发布的编译目标对应的最低版本。
  当原值非空且版本发生变化时，若合并后的 `[libraries]` 中有字符串路径不指向本次新库，发布成功后标准错误流
  显示新旧版本和所有这类键，成功退出码仍为 0。单标签回退键也列入，旧模式键和反序键使用迁移后的规范名。
  仅在变更时提醒，不记录各库实际版本。建议 CLI 与插件为各平台使用同一版本，切换后全部重建。
- 构建机可直接用 `--target web-wasm32` 发布，无须预先构建本机库。只含 Web 条目的项目
  在桌面编辑器打开或扫描时，Godot 会报告找不到当前平台的 GDExtension 库。需要在编辑器
  使用该项目时，请先为编辑器所在平台构建一次。
- 库按 `[lib]<安全项目名>_<平台>_<debug|release>_<架构>-<sha256[:16]>` 命名，经同目录暂存后以
  hard link 免覆盖安装；同名文件仅在非符号链接且完整 hash 一致时被采纳。
  Web 文件名如 `Jam_2_web_debug_wasm32-<16 位十六进制>.wasm`，无 `lib` 前缀；把 `#`、`?`、`%`
  换成 `_`，以 `godot.` 开头时再加 `gdcc_` 前缀。项目名和模块 ID 不变。
- `[libraries]` 中 Web 使用 `web.wasm32.nothreads.web_extensions`，迁移旧 `web.wasm32` 或
  `wasm32.web`；其他平台使用 `platform.arch` 规范键，反序键等价。旧 `platform.mode.arch` 键仅识别
  已知平台、架构和 `debug` / `release` 模式。当前目标的映射由新产物替换；其他目标优先保留规范键，
  等价键冲突或无规范键且两种模式的路径不一致时拒绝发布。旧开发分支若留下两个不同的模式库，
  请先重建原目标，再发布其他平台。相对路径以描述文件所在的 `bin/` 为基准，比较时按解析结果判断，
  保留条目的路径文本不改写。受管映射不能越出 `bin/`。会遮蔽受管目标的特性键、非 String 库路径值、`gdcc_library_aliases`
  均按明确规则处理或拒绝；`gdcc_libraries` 只保留仍存在且逐组件无符号链接、无 `..` 逃逸的
  `bin/` 内 res:// 路径（提交时复核），不按所有权列表删除文件，无关字段原样保留。
- 提交序列：新库落盘 → 同目录临时描述文件 → “复核 bin/与描述文件快照 + 单次原子替换”整体在
  AccessDenied 重试边界内逐轮重验；不支持原子替换即发布失败，不退化为先删后建。描述文件
  序列化保留未触碰字段的 raw value，但不保留注释与排版，重复 section/key 按 Godot
  `ConfigFile` 语义合并。
- 不删除旧库；失败最多留下未引用的新库，原描述文件与旧安装保持可用。反复用 CLI 发布，或与插件交替发布
  且一直不在插件中成功启用本机库，历史文件会累积。

锁合同：固定顺序先项目锁 `.godot/gdcc/cli/publish.lock` 后输出锁 `<workdir>/.gdcc.lock`，均经
`FileLockGuard`（`FileChannel.tryLock`）获取且 JVM 内注册表阻止同进程重复获取；争用在 module
创建前失败。锁覆盖 module 创建、native 构建与结果处理；中断时先请求任务取消、等待终态，再放锁。
项目模式不在工作目录生成第二个 `.gdextension`。

锁只协调采用该协议的 CLI 进程：现有 editor addon 不参与该锁协议，双方同时 Build 会各自读取
旧描述文件再写回、丢失另一方更新。因此 CLI 与 addon 兼容于**顺序**维护同一
`bin/gdcc.gdextension`，不支持并发 Build；与活动编辑器并发构建、扫描通知或热重载需要
双边发布协作协议。CLI 也不写 `.godot/extension_list.cfg`、不启动 Godot 或触发 scan/reload。

## 5. CompileOptions 合同

文件与项目模式均由 `GdccCommand` 构造 `CompileOptions`。`--gde` 选择 `godotVersion`，
决定分析与编译所用的 API 和绑定；`--target` 独立选择输出平台。

两种模式均使用 [CLI 的目标默认值](../backend/multi_godot_target_implementation.md#1-目标与选择入口)，
不读取插件的 `gdcc/build/godot_version` 和 `gdcc/build/target_platform`。

`--opt` / `--optimize` 规则：

- 接受 `debug` 与 `release`，大小写不敏感。
- `-` 与 `_` 在输入中等价；例如 `release` 映射到 `COptimizationLevel.RELEASE`。
- 省略时使用 `COptimizationLevel.DEBUG`。
- unsupported `--opt` 在 API state mutation 和 compile task 创建前返回 usage error。

`--target` 规则：

- 接受 `TargetPlatform` 当前枚举值的 CLI 形式，大小写不敏感，`-` 与 `_` 在输入中等价。
- 支持值为 `windows-x86-64`、`windows-aarch64`、`linux-x86-64`、`linux-aarch64`、`linux-riscv64`、
  `macos-x86-64`、`macos-aarch64`、`android-x86-64`、`android-aarch64`、`web-wasm32`。
- 省略时使用 `TargetPlatform.getNativePlatform()`。
- `--target` 只设置 backend output platform，不改变 `-o` / `--output` 指向的 host build directory。
- unsupported `--target` 在 API state mutation 和 compile task 创建前返回 usage error。

`--backend` 规则：

- 接受 `justclang`、`zig`、`tcc`，大小写不敏感，分别映射 `JUSTCLANG`、`ZIG_CC`、`TINY_CC`。
- 自动时 `web-wasm32` 和 Linux、Windows、macOS 的 x86-64/ARM64 目标使用内置 JustClang，其他目标使用 Zig，
  不区分 Debug 与 Release。显式值不回退；Web 选 `zig` 或 `tcc` 会报告需要 JustClang。
- unsupported `--backend` 在 API state mutation 和 compile task 创建前返回 usage error。

项目模式规则：

- `gdcc/build/optimization_level`（`DEBUG`/`RELEASE`，缺省 `DEBUG`）、`gdcc/build/strict_mode`
  （bool，缺省 false）与 `gdcc/build/c_compiler_kind`（`AUTO`/`JUSTCLANG`/`ZIG_CC`/`TINY_CC`，缺省 `AUTO`）
  提供默认 compile options；`AUTO` 传 `null` 由 API 按目标平台选后端。
- `--target web-wasm32` 的项目构建先检查 `gdcc/build/web_coro_stack_kib` 和 `gdcc/build/web_coro_asyncify_kib`，
  再逐项应用显式 CLI 值。两项都只接受整数 KiB，不允许 `.web` 等特性覆盖，合计最多 4,194,302 KiB。
  项目中的非法设置不能由 CLI 覆盖绕过。文件模式即使有 `--project` 也只使用 CLI 值和默认值。
  非 Web 构建不读取这两项项目设置，不使用 CLI 预算。参见 [Web 协程内存预算](../backend/wasm_target_implementation.md#32-内存预算)。
- picocli `ParseResult` 区分显式 `--opt`/`--backend` 与声明默认值：显式 CLI 选项覆盖项目设置，
  未显式传入时继承项目值。
- strictMode 仅来自项目设置，CLI 没有对应 flag。

CLI 当前没有 strict flag。后续除非明确扩展 CLI surface，否则不应因为 `CompileOptions` 有字段就添加未使用 flags。

---

## 6. 顶层 Canonical Name Mapping

### 6.1 `--class-map`

语法：

```text
--class-map Source=Canonical
```

规则：

- 选项可重复传入。
- `Source` 和 `Canonical` 是顶层类名，不是 VFS path。
- 每个显式 entry 必须只有一个 `=`。
- 重复显式 `Source` key 在 CLI 边界 early fail。
- blank、reserved `__sub__`、canonical collision 等名称合法性继续由 `FrontendClassNameContract` / API boundary 统一校验。
- 前端按最终注册名检查[名称冲突](../backend/multi_godot_target_implementation.md#4-名称冲突)。

### 6.2 `--prefix`

语法：

```text
--prefix PrefixText
```

`--prefix` 作用于每个可发现的顶层 source name。顶层 source name 与 frontend 合同一致：

- 若 source 有显式顶层 `class_name` statement，使用该 `class_name`。
- 否则使用文件名推导结果。

对每个这类 source name，CLI 生成 mapping：

```text
<sourceName> -> <prefix><sourceName>
```

默认 source-name 推导复用 `FrontendClassNameContract.deriveDefaultTopLevelSourceName(Path)`，与
`FrontendClassSkeletonBuilder` 保持同一规则真源。CLI 不复制 frontend 文件名规则。

发现显式 `class_name` 是窄范围 option-expansion preflight：CLI 使用 `GdScriptParserService` 解析 source 并读取 top-level
`ClassNameStatement`；若缺失有效 `class_name`，再回退到默认文件名推导。该 preflight 不替代 API compile pipeline 的 parse /
lowering / diagnostics。如果 preflight parsing 本身产生错误，CLI 跳过该文件的 prefix-generated mapping，让实际 API compile
产生 canonical diagnostics。

### 6.3 Merge 顺序

mapping merge 规则：

1. 先添加 `--prefix` 生成的 mappings。
2. 再应用显式 `--class-map` entries。
3. 显式 entry 覆盖同 source name 的 generated entry。
4. 最终 merged map 通过 `API.setTopLevelCanonicalNameMap(...)` 传入。

当前实现使用 insertion-ordered map，以保持 verbose output 与测试 snapshot 稳定。generated entry 可以来自显式
`class_name` 或文件名推导；例如 `--prefix Game_ --class-map Player=RuntimePlayer` 会让显式 `class_name Player` 的最终
mapping 从 generated `Player -> Game_Player` 覆盖为 `Player -> RuntimePlayer`。

---

## 7. Compile Task 生命周期与 Event Draining

CLI 通过 API task surface 运行编译：

1. `api.compile(moduleId)` 创建 task。
2. 循环调用 `api.getCompileTask(taskId)`，直到 snapshot completed。
3. 每轮 poll 之间 sleep，避免 busy spin。
4. completed snapshot 必须携带 `CompileResult`。
5. 最终 exit code 由 `CompileResult` outcome 映射。

等待期间若线程被 interrupt，CLI 必须：

- 恢复 interrupt flag。
- 调用 `api.cancelCompileTask(taskId)`。
- 返回 exit code `130`。

verbosity level 大于 `0` 时，CLI 通过 indexed paging drain retained events：

```java
api.listCompileTaskEvents(taskId, nextEventIndex, API.MAX_COMPILE_TASK_EVENT_PAGE_SIZE)
```

CLI 保存下一个未读 event index，避免重复打印。task completed 后还会 final drain 一次剩余 pages。事件读取不依赖全量
`listCompileTaskEvents(taskId)`。

---

## 8. 终端输出合同

### 8.1 Diagnostics

CLI 渲染 `CompileResult.diagnostics()` 中的 frontend diagnostics。诊断 path 使用 API result 中的 source/display path；格式为：

```text
<severity> <category> <source-path>[:line:column]: <message>
```

缺失 source path 时显示 `<unknown>`。

### 8.2 默认输出

成功时 stdout 输出：

```text
Compiled module <moduleId>
Artifact: <artifact-path>
Metadata: <metadata-path-if-generated>
Published: <bin/gdcc.gdextension-path-if-published>
```

`Metadata:` 只在文件模式 `--project` sidecar 生成时出现；`Published:` 只在项目模式成功发布时出现，
表示描述文件已写入 `bin/gdcc.gdextension`，不代表运行中的编辑器已加载该扩展。

失败时 stderr 输出：

```text
Compile failed: <outcome>
<failure-message-if-present>
```

编译成功但发布失败时，成功渲染照常输出，stderr 追加 `Publish failed: <message>`。
发布期中断不提交安装，stderr 追加固定提示后按中断退出。

`BUILD_FAILED` 默认在 stderr 打印非空 build log。frontend failure 默认不打印 build log，除非 verbosity level 至少为 `2`。

### 8.3 Verbose 输出

`-v` / verbosity level `1`：

- stderr 打印 task state / stage / stage message。
- stderr 打印 retained compile task events。
- stdout 打印 output VFS links。

`-vv` / verbosity level `2+`：

- stdout 打印 compile options。
- stdout 打印 source display paths。
- stdout 打印 top-level canonical map。
- stdout 打印 generated file paths。
- 成功时也打印非空 build log。

verbosity levels 只增加渲染信息，不改变编译行为。

### 8.4 Version 输出

`--version` stdout 输出一行：

```text
gdcc <version> (<branch> <commit>)
```

其中三个字段来自 `GdccVersion` 缓存的 build metadata。`--version` 不输出 diagnostics、task events、artifacts、output links 或 build log，stderr 为空。

---

## 9. Logger 与控制台编码

CLI 执行期间临时启用 `GdccLogger` plain output mode，并在 `finally` 中恢复进入 CLI 前的 logger 状态。plain output 不包含时间、等级、logger name 或 ANSI 颜色。

CLI stdout / stderr writer 使用各自 `PrintStream.charset()`。输出前按 code point 检查可编码性；目标编码不可表示的字符转义为：

- `\uXXXX`
- `\UXXXXXXXX`

该策略避免在 ASCII / GBK 等受限控制台上静默丢字或替换成 `?`。

---

## 10. Exit Codes 与错误边界

稳定 exit-code surface：

- `0`：compile succeeded，或 `--help` / `--version` early-exit succeeded。
- `1`：compile task completed，但 `CompileResult.outcome()` 不是 `SUCCESS`；或编译成功但 `bin/` 发布失败。
- `2`：compile task 创建前的命令行用法或配置错误。
- `130`：等待 compile task 时被用户中断（CLI 已尝试 cancel task 并等待终态），或编译成功但
  中断发生在描述文件提交之前。

错误边界：

- picocli option / parameter 错误返回 `2`。
- picocli `--help` / `--version` 返回 `0`，不执行 CLI command body。
- host input 校验、unsupported `--gde` / `--opt` / `--target` / `--backend`、显式 output target 错误、duplicate `--class-map` key 以及 API module creation failure 返回 `2`。
- 项目模式的输入/配置/源准备错误、`-o` 边界违例、多个 `project.godot` positional、`--project`
  指向不同项目、既有描述文件校验失败、项目锁或输出锁争用，都在 module 创建前返回 `2`。
- 编译成功但发布校验/原子提交失败返回 `1`，原描述文件与旧库保持不变。
- frontend diagnostics、frontend failure、native build failure 都是 compile result，不是 CLI usage error，返回 `1`。
- class-name 合法性和 canonical mapping 深层语义继续由 `FrontendClassNameContract` / API / frontend diagnostics 负责。
- API exceptions 在 CLI 边界渲染为 user-facing error，不包一层平行异常体系。

---

## 11. 稳定测试锚点

CLI 聚焦测试：

- `GdccCommandOptionTest`
  - picocli annotations
  - help text
  - version text
  - optional `-o/--output` 解析
  - optional `--project` 解析
  - missing input parameter
  - repeatable `--class-map`
  - `-vv` verbosity count
  - valid invocation smoke
- `GdccCommandInputTest`
  - host file validation
  - UTF-8 source loading
  - VFS layout 与 display path
  - 默认 output target 推导
  - 显式 output target 与 `CompileOptions.projectPath`
  - `--project` 触发的 `.gdextension` metadata 生成条件
  - explicit blank / root-only output failure
  - shared parent 下不同 output target 的 generated file 隔离
  - `--backend` 缺省自动 / 显式选择 / 非法值在 module 创建前失败
- `GdccCommandMappingTest`
  - `--prefix` generated mapping
  - `--prefix` 应用于显式 `class_name` 与 filename-derived 顶层 source name
  - 显式 `--class-map` 覆盖 generated mapping
  - duplicate explicit key
  - reserved canonical name failure
- `GdccCommandTaskTest`
  - success / failure rendering
  - artifact output
  - build log rule
  - retained event draining
  - output links
  - interrupt cancellation

跨模块锚点：

- `FrontendClassNameContractTest`：CLI 与 frontend 共享默认 top-level source-name 推导。
- `GdccVersionTest`：build metadata resource 读取、缓存和显示格式。
- `ApiCompilePipelineTest`：API compile task pipeline 行为。
- `ApiCompileArtifactLinkTest`、`ApiRecompileArtifactRefreshTest`：output publication 与 stale artifact refresh。
- backend C project builder tests：generated files、shared include、artifact provenance。
- `LauncherSmokeTest`（`gd.script.gdcc.launcher`）：经真实 launcher 二进制的后端选择端到端冒烟——无 zig 环境下 `--backend tcc` 完成编译、launcher 不再因缺 zig 而启动失败、`ZIG_HOME` 可发现时照常传播、`--backend zig` 缺 zig 时报既有缺失通道。
- `GodotConfigFileTest`、`GodotProjectInputTest`：Godot 配置语法与项目输入/`-o` 边界正反例。
- `GodotProjectSourceCollectorTest`：`.gd3` 自动发现、排除 glob、托管区域、显式 `.gd` 合并与
  符号链接/编码/变动校验。
- `GdccCommandProjectIntegrationTest`：项目模式分流、项目设置与 CLI 覆盖、发布、双锁互斥、
  取消持锁、发布中断。
- `GodotProjectPublisherTest` 与 `FileLockGuardTest`：描述文件合并/迁移/拒绝、`bin/` 发布
  原子性、经 `midPublishBarrier` 测试缝注入的发布中段中断、跨进程锁。
- `ProjectCompileEndToEndTest`：真实 launcher + 真实 Godot 的端到端锚点——临时项目经 launcher
  编译并发布 `bin/gdcc.gdextension`（发布物必须由产品路径产生，测试不手工复制库或重写描述
  文件）；隔离 Godot editor（`HOME`/`XDG_*` 指向临时目录，`--headless --editor
  --quit-after 600`，较长存活窗口规避上游 godot#111048 的关闭竞态）扫描生成
  `extension_list.cfg` 并加载扩展后，解释型 driver 验证 ClassDB 注册、跨文件调用、
  `_gdcc_get_metadata_<类名>` 来源元数据与 Godot `ConfigFile` 往返；超时与中断路径终止整棵进程树
  （需要已构建的 launcher/dist jar/tinycc bundle 与 `GODOT_BIN`，缺失时按用例跳过）。

推荐聚焦命令：

```powershell
rtk powershell -ExecutionPolicy Bypass -File script/run-gradle-targeted-tests.ps1 -Tests GdccCommandOptionTest,GdccCommandInputTest,GdccCommandMappingTest,GdccCommandTaskTest,MainEntrypointTest,GdccVersionTest,FrontendClassNameContractTest,GodotConfigFileTest,GodotProjectInputTest,GodotProjectSourceCollectorTest,GodotProjectPublisherTest,GdccCommandProjectIntegrationTest,FileLockGuardTest,FileUtilTest,LauncherSmokeTest,ProjectCompileEndToEndTest
```

```bash
script/run-gradle-targeted-tests.sh --tests GdccCommandOptionTest,GdccCommandInputTest,GdccCommandMappingTest,GdccCommandTaskTest,MainEntrypointTest,GdccVersionTest,FrontendClassNameContractTest,GodotConfigFileTest,GodotProjectInputTest,GodotProjectSourceCollectorTest,GodotProjectPublisherTest,GdccCommandProjectIntegrationTest,FileLockGuardTest,FileUtilTest,LauncherSmokeTest,ProjectCompileEndToEndTest
```

---

## 12. 已知后续工作

- Artifact naming 仍由 backend/API output-name contract 控制，当前不完全 clang-compatible。若要改变 artifact basename，应修改 backend/API 契约，而不是在 CLI build 后移动或重命名文件。
- CLI 默认 `projectPath` 与显式完整 output path 已避免普通 CLI 调用共享 host build directory；直接 API 调用者若复用同一个 physical
  `projectPath`，仍需要未来的 project-path lock 或 server-owned workspace policy 才能获得跨 module host filesystem 隔离。
- `--prefix` source-name discovery preflight 会重复 API parse pass。当前这是 option expansion 的窄范围成本，不是编译管线替代品；若后续性能或语义变脆，应新增明确的 API / frontend preflight surface。
- 可执行 wrapper scripts 暂未提供。当前稳定分发面是主 jar、同级 `lib/` runtime dependencies，以及包含两者的 zip distribution。
- `bin/` 只追加不回收：不再被 `[libraries]` 引用的旧库保留在 `bin/`（所有权列表只校验存在性，
  不驱动删除）；如需清理策略应另行设计。
- 与 editor addon 并发 Build、活动编辑器扫描通知或热重载需要双边发布协作协议；当前仅保证
  CLI 与 addon 顺序维护同一 `bin/gdcc.gdextension` 的格式兼容。
