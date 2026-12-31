# JSON-RPC 服务与编辑器插件实现

> 本文档是 `gd.script.gdcc.rpc` JSON-RPC 服务端与 `src/editor_addon` Godot 编辑器插件
> （含可被 gdcc 自举编译的 GDScript 客户端库）的长期事实源。它描述传输层合同、方法面、
> wire format、`.gd`/`.gd3` 源码收集、GDScript 客户端的挂起对象 API 与帧泵合同、测试
> 锚点以及已验证的互操作结论。进程内 API 门面本身的事实源是
> `doc/module_impl/api/rpc_api_implementation.md`。

## 文档状态

- 状态：事实源维护中
- 更新日期：2026-10-18
- 近期变更（2026-09-28）：新增第 27 个方法 `module.copy`（模块快照复制，见 §2.2 表末
  语义说明与 §5 测试锚点），编辑器插件 dock 编译流改为"复制私有诊断模块 → 副本
  options.set → 编译副本"，详见
  `doc/module_impl/editor_addon/gd3_editor_integration_implementation.md` §4.9。
- 范围：
  - `src/main/java/gd/script/gdcc/rpc/**`
  - `src/main/java/gd/script/gdcc/api/ModuleState.java`（`.gd`/`.gd3` 源码收集过滤）
  - `src/main/java/gd/script/gdcc/Main.java`（仅入口路由）
  - `src/main/java/module-info.java`（`jdk.httpserver` 依赖声明）
  - `src/editor_addon/**`（Godot 编辑器插件 + GDScript JSON-RPC 客户端库）
  - `src/test/java/gd/script/gdcc/rpc/**` 与 `src/test/java/gd/script/gdcc/api/**` 的相关增补
- 直接事实源：
  - `doc/module_impl/api/rpc_api_implementation.md`（进程内 API 门面合同）
  - `doc/module_impl/common_rules.md`
  - `doc/module_impl/cli/cli_implementation.md`（适配层先例、版本资源）
  - `doc/test_suite.md` 与 `doc/test_error/*`（引擎集成测试规则与限制）
  - `src/main/java/gd/script/gdcc/api/API.java`
- 明确非目标：
  - Godot 的 `@rpc` 多人游戏特性（见 `rpc_api_implementation.md` §12）。
  - 认证/授权、TLS、非 loopback 暴露加固。
  - JSON-RPC 批量请求、位置（by-index）参数、WebSocket/流式传输。
  - 将编辑器插件发布到任何资产库。
- 让 `plugin.gd` / dock / `server_launcher.gd` 等解释型脚本可被 gdcc 编译。只有
  `.gd3` 源文件（客户端库与 §4.1 列出的语言集成文件）是自举编译目标。

---

## 1. 目标与分层

RPC 服务让 Godot 编辑器插件能够在本地驱动编译器：创建 module、把 GDScript 源码上传到
module VFS、执行分析、启动编译、轮询任务进度。编辑器插件附带一个 GDScript JSON-RPC
客户端库，该库本身可被 gdcc 编译（自举），并由引擎集成测试证明：在真实 Godot 进程中
运行 gdcc 编译出的客户端，调用真实的 RPC 服务端。

分层（对应 `rpc_api_implementation.md` §1 与 CLI 先例）：

1. GDScript 客户端（编辑器插件）编码 JSON-RPC 2.0 请求并通过 HTTP POST 发送。
2. Java HTTP/JSON-RPC 适配层（`gd.script.gdcc.rpc`）校验信封、绑定参数、映射异常并
   序列化结果。
3. `gd.script.gdcc.api.API` 拥有 module 状态、编译任务与分析。适配层不得复制任何
   编译器、VFS 或任务语义。
4. CLI（`gd.script.gdcc.cli`）保持不动；网络传输不属于 CLI 范围。

---

## 2. Java RPC 服务端合同

### 2.1 传输层

- 使用 JDK 内置 HTTP 服务端：`com.sun.net.httpserver.HttpServer`（模块
  `jdk.httpserver`，在 `module-info.java` 中声明）。不引入新的 Maven/Gradle 依赖。
- JSON 使用现有 Gson 依赖（`com.google.code.gson:gson`）。
- 单一端点：`POST /rpc`，`Content-Type: application/json`（允许带
  `; charset=...` 后缀；body 一律按 UTF-8 解码）。
- HTTP 状态码规则：
  - 对任何格式良好的 POST（body 为 JSON 或类 JSON 文本）返回 `200` 与 JSON-RPC 响应
    对象，包括 JSON-RPC 解析错误与方法错误。
  - notification（无 `id` 的请求）执行后返回 `204` 与空 body。
  - body 超过配置的请求大小上限时返回 `413`。handler 通过计数 `InputStream` 读取
    body，到达上限立即停止、回答 `413` 并关闭 exchange；`HttpServer` 没有 max-body
    设置，直接 `readAllBytes()` 会先把超大 body 缓冲进内存再拒绝，使上限形同虚设。
  - 非精确 `/rpc` 路径返回 `404`；非 JSON 媒体类型返回 `415`；非 POST 方法返回
    `405`（并携带 `Allow: POST` 响应头）。
- 默认值：host `127.0.0.1`（仅 loopback），port `6099`，请求体上限 16 MiB。
  允许通过显式参数绑定非 loopback host，但会记录警告日志，因为当前没有认证
  （见 §2.7）。
- JSON-RPC 2.0 信封规则：
  - 请求：`{"jsonrpc": "2.0", "method": <string>, "params": <object>, "id": <string|number>}`。
  - `params` 必须是 by-name 对象；by-position 数组参数以 `-32602` 拒绝。
  - 批量数组以 `-32600` 拒绝（见 §7 后续工作）。
  - 响应：`{"jsonrpc": "2.0", "result": ...}` 或
    `{"jsonrpc": "2.0", "error": {"code", "message", "data"?}}`，并回显请求的 `id`。

### 2.2 方法面

方法名采用点分命名空间，与公开 `API` 面一一对应，共 29 个方法（唯一的例外是进程控制
方法 `server.shutdown`，它不映射 `API` 门面，见本节表末说明）。
`API.recordCurrentCompileTaskEvent(...)` 被排除，因为它绑定进程内编译线程，远程调用
没有意义；未分页的 `listCompileTaskEvents(taskId)` 重载也被排除，因为 RPC 面始终使用
分页、带索引的变体。

所有方法都按 request/response 用法设计：GDScript 客户端总是携带 `id`。不带 `id` 的
请求仍是合法的 JSON-RPC notification；服务端执行它、丢弃结果或错误，并回答 `204`
（见 §2.1）。

| JSON-RPC 方法 | params（by-name） | 结果 |
|---|---|---|
| `server.ping` | 无 | `"pong"` |
| `server.info` | 无 | `{version, branch, commit, maxCompileTaskEventPageSize}` |
| `server.shutdown` | 无 | `{}` |
| `server.availableCCompilerKinds` | 无 | `CCompilerKind[]`（本机当前可用后端，枚举名数组） |
| `server.configureJustClangProcesses` | `{maxProcesses?}` | 当前实际生效的最大进程数（整数） |
| `module.create` | `{moduleId, moduleName}` | `ModuleSnapshot` |
| `module.get` | `{moduleId}` | `ModuleSnapshot` |
| `module.list` | `{}` | `ModuleSnapshot[]` |
| `module.delete` | `{moduleId}` | `ModuleSnapshot` |
| `module.copy` | `{sourceModuleId, newModuleId, newModuleName?}` | `ModuleSnapshot` |
| `vfs.createDirectory` | `{moduleId, path}` | `DirectoryEntrySnapshot` |
| `vfs.putFile` | `{moduleId, path, content, displayPath?, absolutePath?}` | `FileEntrySnapshot` |
| `vfs.readFile` | `{moduleId, path}` | 文件内容字符串 |
| `vfs.deletePath` | `{moduleId, path, recursive}` | `VfsEntrySnapshot` |
| `vfs.listDirectory` | `{moduleId, path}` | `VfsEntrySnapshot[]` |
| `vfs.readEntry` | `{moduleId, path}` | `VfsEntrySnapshot` |
| `vfs.createLink` | `{moduleId, path, linkKind, target}` | `LinkEntrySnapshot` |
| `options.get` | `{moduleId}` | `CompileOptions` |
| `options.set` | `{moduleId, compileOptions}` | `CompileOptions`（替换后回显） |
| `classMap.get` | `{moduleId}` | `Map<String,String>` |
| `classMap.set` | `{moduleId, topLevelCanonicalNameMap}` | `Map<String,String>`（替换后回显） |
| `compile.start` | `{moduleId}` | `{taskId}` |
| `compile.getTask` | `{taskId}` | `CompileTaskSnapshot` |
| `compile.cancel` | `{taskId}` | `CompileTaskSnapshot` |
| `compile.getLastResult` | `{moduleId}` | `CompileResult` 或 `null` |
| `compile.listEvents` | `{taskId, startIndex?=0, maxCount?=1000, category?}` | `Indexed[]`（`{index, event}`） |
| `compile.getLatestEvent` | `{taskId}` | `CompileTaskEvent`；任务无事件时为 `null` |
| `compile.clearEvents` | `{taskId}` | `null` |
| `analyze.run` | `{moduleId, includeLowering?=false}` | `AnalysisResult` |

说明：

- `compile.listEvents` 始终使用分页、带索引的 API 变体，以保证 wire shape 稳定；
  `maxCount` 受 `API.MAX_COMPILE_TASK_EVENT_PAGE_SIZE`（1000）上限约束。
- `module.copy` 在源模块门上一次性取一致快照（VFS + options + 类名映射），目录节点
  深拷贝、不可变文件/链接叶子按引用共享；副本的编译运行态清零（lastResult、发布跟
  踪、任务槽），且源模块已发布根下的托管输出链接（`generated`/`artifacts`）不随快
  照带入副本。目标 id 已占用返回 `-32001`（常见路径在源门等待前快速失败；并发竞争
  由注册表 `putIfAbsent` 原子判定），源不存在返回 `-32000`；两个 id 都会被 trim，
  空白值按 `-32602` 处理。可选 `newModuleName` 缺省或 `null` 时继承源名称；提供时 trim
  并拒绝空白，仅改变副本名称，不改变源模块或副本 id。返回副本的 `ModuleSnapshot`。
- `server.configureJustClangProcesses` 设置服务 JVM 共享的 JustClang 上限，不改变
  `options.get` / `options.set`、模块或任务快照。`maxProcesses` 必须是 1..2147483647
  的整数，否则返回 `-32602`。缺省或 `null` 仅查询（首次使用时读取默认配置）。
  在线只能调大：发送 `{"maxProcesses":4}` 后再发送 `{"maxProcesses":2}`，两次结果均为 `4`
  （假设原上限不高于 4）；如需使用 `2`，须以新配置重启服务。
- `server.shutdown` 请求进程级优雅退出，幂等：重复调用返回相同的 `{}`。时序合同（由
  `RpcServerShutdown` 与 `JsonRpcHttpHandler` 实现，`RpcServerShutdownTest` 钉死）：
  方法 handler **只**登记退出意图（`AtomicBoolean` + 请求线程上的 ThreadLocal 服务标记）
  并返回 `{}`；HTTP 层在**实际调用了该方法的 exchange** 写完响应且
  try-with-resources 关闭之后（由 ThreadLocal 标记精确识别，无关并发请求不可能冒领），
  由一条**不属于请求 executor** 的平台线程调用 `System.exit(0)`。禁止在 handler 内启动
  退出线程、禁止在请求线程上直接 `System.exit`（JDK `HttpServer.stop(0)` 等待 handler
  返回，shutdown hook 的 `stop(0)`/`executor.close()` 会与尚未返回的请求线程互相等待
  死锁）、禁止用 sleep 赌写回完成。notification 形态（无 `id`）同样触发退出（204 后
  生效）。边界：若服务 exchange 在写回前断开，进程按设计保持运行（客户端从未看到确认；
  编辑器侧的端口探测+kill 兜底覆盖清理，见集成实现 §3.7）；两个**并发** shutdown 请求
  各自标记自己的 exchange，先完成写回者触发退出，另一并发调用方可能观测到连接中断而
  非 `{}`（二者请求的是同一退出，结果等价）。退出后的优雅收尾由 `gdcc serve` 既有的
  JVM shutdown hook 完成（`server.close()` + `API.close()`，见 §2.5）。仅 `OS.kill`
  不够：Windows 上它是 `TerminateProcess`，不执行 shutdown hook。该方法服务于编辑器
  插件的服务进程管理（
  `doc/module_impl/editor_addon/gd3_editor_integration_implementation.md` §2.8/§3.7）；
  GDScript 客户端库不为其提供 wrapper（调用方是 `_exit_tree` 中帧泵可能已停的
  `server_launcher.gd`，用裸 `HTTPClient` 有界轮询）。
- `options.set` 接受与 `options.get` 返回完全相同的 JSON 形状（对称 wire format）；
  `compileOptions` 必须是完整对象，因为 `API.setCompileOptions` 替换整个快照。
- `classMap.*` 是 `getTopLevelCanonicalNameMap` / `setTopLevelCanonicalNameMap` 的
  有意短别名。该 map 在其他所有位置（例如 `ModuleSnapshot` 内）都以 Java 组件名
  `topLevelCanonicalNameMap` 往返，`classMap.set` 的参数也使用同一字段名，客户端
  永远不需要处理两种拼写。

### 2.3 Wire Format

序列化拆成两层，使 `serializeNulls` 永远无法污染信封：

- **信封**（`JsonRpcDispatcher`，手工构建 `JsonObject`）：成功响应只包含
  `{"jsonrpc": "2.0", "result": ...}`，错误响应只包含
  `{"jsonrpc": "2.0", "error": {...}}`——JSON-RPC 2.0 禁止同时携带两个成员，所以
  信封绝不由开启了 `serializeNulls` 的 Gson 实例生成。请求的 `id` 以原始
  `JsonElement` 捕获并逐字回显（不经过 `Object`/`Double` 往返，整数 id 永远不会
  变成 `1.0` 返回）；解析错误时 `id` 成员为 JSON `null`。
- **DTO codec**（`RpcJsonCodec`，共享 Gson 实例）：开启 `serializeNulls`，使结果
  形状对 GDScript `Dictionary` 消费方保持稳定。

DTO codec 规则：

- record 按组件名序列化为 JSON 对象。
- 枚举序列化为其 Java `name()` 字符串；params 中的未知枚举名以 `-32602` 失败。
  wire 值有意与 CLI 参数拼写（`cli_implementation.md`）不同：`godotVersion` 为
  `"V451"`（默认）或 `"V480"`，`optimizationLevel` 为 `"DEBUG"` 或 `"RELEASE"`，`targetPlatform` 为
  `"WINDOWS_X86_64"`、`"WINDOWS_AARCH64"`、`"LINUX_X86_64"`、`"LINUX_AARCH64"`、
  `"LINUX_RISCV64"`、`"MACOS_X86_64"`、`"MACOS_AARCH64"`、`"ANDROID_X86_64"`、
  `"ANDROID_AARCH64"`、`"WEB_WASM32"` 之一。`cCompilerKind` 为 `"JUSTCLANG"`、`"ZIG_CC"` 或
  `"TINY_CC"`；缺失或 `null` 时，Debug 和 Release 均对 Linux、macOS、Windows 的 x86-64/ARM64
  目标和 Web 选择 JustClang，其他目标选择 Zig。宿主资源缺失时不会静默切换。
  `RpcJsonCodecTest` 钉死该表。
- `CompileOptions` 的 `webCoroStackKiB`、`webCoroAsyncifyKiB` 可省略或传 `null`，分别默认 256、16 KiB。
  只接受能精确表示为 Java `int` 的 JSON 数值，不接受字符串、小数部分非零的值或溢出值。Web 目标另检查下限 32、1 KiB
  和合计上限 4,194,302 KiB，不合法时返回 `-32602`。非 Web 构建不使用这两项预算。
  序列化时分别省略值为 `null` 的这两个字段，不改变旧客户端收到的其他字段。显式给 Web 选择 Zig 或 TinyCC
  是编译失败（`BUILD_FAILED`），不是参数错误。详见 [Web 目标与入口](../backend/wasm_target_implementation.md#21-目标与入口)和[协程内存预算](../backend/wasm_target_implementation.md#32-内存预算)。
- `java.nio.file.Path` 序列化为 `Path.toString()`（主机路径文本；暴露策略见 §2.7），
  反序列化经 `Path.of(...)`。
- `java.time.Instant` 序列化为 ISO-8601 UTC 字符串（`Instant.toString()`）。
- `long` 值（`taskId`、`revision`、事件 `index`、`byteCount`）序列化为 JSON number。
  Godot 整数是 64 位，目标客户端不存在精度损失。
- `VfsEntrySnapshot`（sealed interface）使用自定义 serializer 作为硬合同；普通的
  record 反射**不够**，因为 `kind()` 与 `path()` 是派生方法而非组件，且
  `FileEntrySnapshot.path()` 返回 display path。serializer 输出公共字段（`kind`、
  `path`、`virtualPath`、`name`）加上 `rpc_api_implementation.md` §4.4 定义的子类型
  字段，例如一个 file 条目：
  `{"kind": "FILE", "path": "res://main.gd", "virtualPath": "/src/main.gd",
  "name": "main.gd", "displayPath": "res://main.gd", "byteCount": 12,
  "updatedAt": "2026-09-11T08:30:00Z"}`。`RpcJsonCodecTest` 钉死全部三个子类型的
  完整 JSON 形状。快照永远不需要反序列化，因为它们只用于输出。
- 派生 record 方法（`success()`、`completed()`、`hasErrors()`、`broken()` 等）不是
  record 组件，不序列化。

参数绑定算法（每个方法一个专用 param record，集中于 `RpcParams`）：

1. 缺失或 JSON-`null` 的 `params` 成员按 `{}` 处理。
2. 必填组件——包括 `recursive`、`taskId` 这类本应是原语的字段——必须在 params
   对象中出现且非 null；缺失或 JSON-`null` 的必填组件以 `-32602` 失败。因此 param
   record 的**每个组件都声明装箱类型**（`Boolean recursive`、`Long taskId`……），
   因为 Gson 会给缺失的原语字段填零值，缺失将与显式 `false`/`0` 无法区分。
   （绑定前检查 `JsonObject.has(name)` 是等价替代方案；不允许的是依赖原语默认值。）
3. 可选组件在 param record 上使用装箱类型以便检测缺失：`Long startIndex`
   （默认 `0`）、`Integer maxCount`（默认 `API.MAX_COMPILE_TASK_EVENT_PAGE_SIZE`）、
   `Boolean includeLowering`（默认 `false`）、`String displayPath` /
   `String absolutePath` / `String category`（默认 `null`）。`absolutePath`
   （2026-09-28 新增）是可选的宿主绝对源路径，仅被编译期类元数据
   （`gd3_editor_integration_implementation.md` §7.1 的 `source_path`）消费；
   与 `displayPath` 同规则——重传缺省时保留既有值，空白串报 -32602。
   `vfs.putFile` 的 `displayPath` 不改变 VFS 身份，但有效的 `res://` 文件标签也为相对
   `@icon` 提供脚本目录。无可用标签时分析和编译均警告 `sema.icon_path_without_base`，
   跳过本类声明，仍可继承。同一源码仅改标签也可能改变注册值。无法编码为 UTF-8 的标签
   不写入可选 `source_res_path` 元数据。
4. 类型错误的组件（Gson `JsonSyntaxException`/`JsonParseException`）以 `-32602` 失败。
5. param record 在紧凑构造器中执行 blank/格式校验，覆盖那些 API 层更晚才会失败的
   情况；API 层抛出的 `IllegalArgumentException` **和** `NullPointerException`
   （`Objects.requireNonNull` / `StringUtil.requireTrimmedNonBlank`）都映射为
   `-32602`，绝不映射为 `-32603`。

### 2.4 错误映射

| JSON-RPC 错误码 | 条件 |
|---|---|
| `-32700` | JSON body 格式错误 |
| `-32600` | 信封非法（`jsonrpc` 缺失/错误、`method` 缺失、批量数组） |
| `-32601` | 未知方法名 |
| `-32602` | params 非法（绑定失败、校验失败、API 参数检查抛出的 `IllegalArgumentException` 或 `NullPointerException`） |
| `-32603` | 未预期的内部错误（兜底；记录日志） |
| `-32000` | `ApiModuleNotFoundException` |
| `-32001` | `ApiModuleAlreadyExistsException` |
| `-32002` | `ApiModuleBusyException` |
| `-32003` | `ApiCompileAlreadyRunningException` |
| `-32004` | `ApiCompileTaskNotFoundException` |
| `-32005` | `ApiPathNotFoundException` |
| `-32006` | `ApiEntryTypeMismatchException` |
| `-32007` | `ApiDirectoryNotEmptyException` |
| `-32008` | `ApiBrokenLinkException` |
| `-32009` | `ApiLinkCycleException` |

`error.data` 携带 `{exception: <simple class name>, message: <exception message>}`，
客户端可以按异常类型分支，无需解析 message 文本。

普通的编译/分析失败**不是** JSON-RPC 错误：它们按门面的定义保留在
`CompileResult.outcome` / `AnalysisResult.outcome` 与 diagnostics 中。

### 2.5 入口与打包

- `Main.run(args)` 在 CLI 委托之前做首参路由，写法对 null 与空数组安全，裸 `gdcc`
  调用仍然到达 picocli 的 usage 错误，而不是 `ArrayIndexOutOfBoundsException`：

  ```java
  if (args != null && args.length > 0 && "serve".equals(args[0])) {
      return RpcServeCommand.execute(Arrays.copyOfRange(args, 1, args.length));
  }
  return GdccCommand.execute(args);
  ```

  三条路由覆盖（无参数 → CLI usage 错误、`serve --help`、无法识别的首参 → CLI
  错误）由 `MainEntrypointTest` 钉死。
- `RpcServeCommand` 是 picocli `Callable<Integer>`，带 `mixinStandardHelpOptions`：
  `--host`（默认 `127.0.0.1`）、`--port`（默认 `6099`）、`--max-request-bytes`
  （默认 16 MiB）、`--justclang-processes`（正整数）。未指定进程数时，首次显式 RPC 配置
  可优先于系统属性 `gdcc.justclang.processes`、环境变量 `GDCC_JUSTCLANG_PROCESSES` 和
  默认值 `1`，前提是尚未查询上限或编译 JustClang。它拥有服务端生命周期：创建 `API`、创建并启动 `JsonRpcServer`、
  阻塞至 SIGINT 或 `server.shutdown` RPC（§2.2）、优雅停止。
- `server.info` 复用 CLI `--version` 输出已在使用的 `gdcc-version.properties` 生成
  资源机制。
- zig launcher 原样把用户参数传给 jar，因此 `gdcc serve` 无需 launcher 改动即可在
  原生 launcher 下工作。

### 2.6 并发与生命周期

- `JsonRpcServer` 在 `HttpServer` 上安装虚拟线程 executor
  （`Executors.newVirtualThreadPerTaskExecutor()`，与服务端一同关闭），每个请求在
  自己的虚拟线程上运行；按 module 的串行化仍由 API module gate 负责
  （`rpc_api_implementation.md` §8）。适配层除共享的 `API` 实例外不持有跨请求可变
  状态。
- `compile.start` 立即返回 task id。在某 module 有排队或进行中的编译期间，该 module
  的所有 module 门控调用（`module.*`、`vfs.*`、`options.*`、`classMap.*`、
  `compile.getLastResult`）都会在 module gate 上阻塞直到编译结束。`analyze.run` 自
  三段式改造（`rpc_api_implementation.md` §8）起**不再进入 module gate**：它在
  module-state monitor 内冻结输入后闩外执行，编译期间照常返回（同步语义不变，响应
  额外携带 `moduleGeneration` 与 `snapshotVersion`）。虚拟线程保证服务端整体仍可响应，
  但发起门控调用的客户端仍会等待。因此进度轮询只能使用任务表读取 `compile.getTask`、
  `compile.listEvents`、`compile.getLatestEvent`——它们不进入 module gate；GDScript
  客户端的轮询循环只建立在 `compile.getTask` 之上。适配层不在 API gate 已有行为之外
  额外 join 整个编译。
- 测试在端口 `0`（临时端口）启动服务端并读回实际端口。
- native 构建的取消延迟按后端不同（`rpc_api_implementation.md` §3.7）：zig runner 在中断时
  销毁子进程。JustClang 池模式会终止本任务占用的工作进程，等待退出后再结束相应操作。
  进程内 JustClang（上限 1）和 TinyCC 在锁等待和 native 调用边界响应取消；正在执行的编译或
  链接必须先结束，大型 Release 链接可能持续数十秒。客户端不得假设取消即时生效。

### 2.7 安全边界

按 `rpc_api_implementation.md` §11，传输策略由适配层负责。当前策略：

- 默认仅绑定 loopback；绑定非 loopback 需要显式参数并记录警告日志；
- 请求体大小上限；
- 不提供产物/主机文件下载端点：`LOCAL` link target 仅作为元数据；
- 主机路径（`CompileOptions.projectPath`、`CompileResult.generatedFiles`、
  `artifacts`）以明文字符串暴露。这对本地单用户编辑器场景是可接受的，并与
  `rpc_api_implementation.md` §13 的条目一起列为后续加固项（脱敏/不透明句柄）。

---

## 3. `.gd` / `.gd3` 源码收集合同（API 侧）

`gdcc_rpc_client.gd3` 使用 `.gd3` 扩展名（理由见 §4.1），因此 API 的源码收集同时接受
`.gd` 与 `.gd3`：

- `ModuleState.rememberSource()` 是唯一的功能过滤点（compile 与 analyze 经
  `freezeCompileRequest()` 共用），按文件名后缀 `.gd` / `.gd3`（大小写敏感）收集。
- 钉死的文案：阶段消息 `Collecting .gd/.gd3 sources from module VFS`；错误消息
  `has no .gd/.gd3 source files to compile` 与
  `has no .gd/.gd3 source files to analyze`（`CompileTaskRunner` / `AnalysisRunner`，
  由 `ApiAnalyzeTest` / `ApiCompileDiagnosticsTest` 钉死）。
- 虚拟链接参与源码收集，本地链接被跳过；同一底层文件的多个虚拟别名去重，保留字典序
  最小的虚拟路径（详细链接规则见 `rpc_api_implementation.md` §6/§7）。
- 同 basename 共存行为（已钉死，API 层**不得**新增 basename 去重特判）：`.gd` 与
  `.gd3` 同 basename 共存（如 `a.gd` 与 `a.gd3`）时两者都被收集；logical path 天然
  不冲突（完整虚拟路径进入 `vfs/<moduleId>/...`），但默认类名推导
  （`FrontendClassNameContract.deriveDefaultTopLevelSourceName`：去最后一个扩展名后
  PascalCase，两者都得到 `A`）会产生同名类，由 frontend 现有的重复类名诊断处理
  （`sema.class_skeleton`，message 含 `Duplicate top-level class source name 'A'`）：
  analyze 以 `COMPLETED` 携带该 ERROR 诊断结束，compile 以 `FRONTEND_FAILED` 结束且
  compiler 调用次数为 0；任一侧显式 `class_name` 区分后无 ERROR 诊断。调用方应避免
  同 basename 混用或显式 `class_name` 区分。
- CLI 边界不受影响：`GdccCommand` 对宿主输入的 `.gd` 校验是 CLI 自有边界；CLI 接受
  宿主 `.gd3` 输入列入 §7 后续工作。

---

## 4. GDScript 客户端与编辑器插件合同

### 4.1 文件布局

所有插件文件位于 `src/editor_addon/addons/gdcc/`：

- `plugin.cfg` — Godot 4.5 插件清单，五个常规字段齐全，否则插件设置页可能无法列出
  或启用它：

  ```ini
  [plugin]

  name="GDCC"
  description="Drive the local gdcc JSON-RPC compiler service from the editor."
  author="gdcc"
  version="0.1.0"
  script="plugin.gd"
  ```
- `plugin.gd` — `@tool extends EditorPlugin`；拥有 dock、标题栏 Build、共享项目管理器及项目专用
  `GdccRpcClient` 节点与 `server_launcher.gd` 实例；持有低功耗 busy 协调器
  （`OS.low_processor_usage_mode` 单一写入者，§6.3）；负责 `GdccEditorService`
  常驻节点的就位与 `install(...)`/`uninstall()` 调用（含
  `network/language_server/use_thread` 的暂存/恢复）。在编辑器中解释执行（不是自举
  目标）。
- `gdcc_dock.gd` — `@tool extends VBoxContainer`；顶部单行显示诊断通道连接状态、上次
  诊断/成功构建的相对时间，其余空间由只读输出 `TextEdit` 填满，右侧图标可清空输出。
  不再提供 module id 输入或 Ping/Create/Analyze/Build/Cancel 按钮；构建走标题栏 Build，
  配置走项目设置 `gdcc/*`。仅为共享管理器的解释型视图，不持有项目模块/任务所有权。
- `gdcc_project_manager.gd` — `@tool extends Node`；独立共享项目操作节点，拥有模块副本
  预约、项目操作、编译/取消和部署/延迟启用；保留信号 await 及解释型编辑器 API。
- `gdcc_build_toolbar.gd` — `@tool extends HBoxContainer`；标题栏图标/Build/箭头分裂按钮，
  PopupPanel 显示服务版本、与 dock 同格式且每秒刷新的成功构建相对时间、项目级编译参数
  以及真实 GDCC 项目设置入口。相对时间阈值与旧时间记录读取见编辑器集成文档。
- `server_launcher.gd` — `@tool extends Node`；按需拉起/所有权内关闭 `gdcc serve`
  （解释执行；dock 在 gdcc 语言注册前就依赖它）。合同见集成实现 §3.7。
- `gdcc_syntax_highlighter.gd` — `@tool extends EditorSyntaxHighlighter`；`.gd3` 的
  GDScript 对等语法高亮（解释执行——编译类在 GDExtension SCENE 级注册，够不到
  EDITOR 级的 EditorSyntaxHighlighter 基类）。合同见集成实现 §3.9。
- `gdcc_editor_service.gd3`、`gdcc_script_language.gd3`、`gdcc_script.gd3`、
  `gdcc_script_format_loader.gd3`、`gdcc_script_format_saver.gd3` — `.gd3` 语言集成
  （编译目标；与客户端同模块 `gdcc_for_editor`）。合同见集成实现 §3。
- `gdcc_rpc_client.gd3` — JSON-RPC 客户端库源码。**自举编译目标。** 使用专属扩展名
  `.gd3` 而非 `.gd`：Godot 引擎（含编辑器）不加载、不解析、不注册 `.gd3` 文件，
  因此源码中的 `class_name GdccRpcClient` 与编译产物 GDExtension 注册的同名类
  **从构造上就不会冲突**（引擎自举测试的副本项目也无需删除该文件）。`.gd3` 后续将
  作为 gdcc addon 在 Godot 引擎中识别"需要编译的脚本"的专属扩展名（§7 后续工作）。
  文件内容携带顶层 `@tool` 注解（gdcc 已支持，见
  `frontend_annotation_implementation.md`）：虽然 `.gd3` 不被引擎执行，`@tool`
  使同一源码在任何直接以 GDScript 形式使用它的上下文中保持正确语义。
- 客户端库以 `.gd3` 虚拟路径原样写入模块 VFS（如 `/src/gdcc_rpc_client.gd3`），无需
  任何扩展名映射（§3）；`displayPath` 可同样使用
  `res://addons/gdcc/gdcc_rpc_client.gd3`。

### 4.2 GDScript 兼容性约束（自举目标）

`gdcc_rpc_client.gd3` 必须能被当前 gdcc 编译。以下约束已核实并被测试钉死：

- 持有引擎对象的局部变量一律标注类型，使调用走 exact engine route
  （`var http: HTTPRequest = HTTPRequest.new()`），依据
  `frontend_exact_call_extension_metadata_contract.md`；
- gdcc 支持对信号的 `await`（包括 `HTTPRequest.request_completed` 与自定义信号）；
  但**本文件禁止使用**：`gdcc_rpc_client.gd3` 不得出现 `await`/任何协程（跨边界
  协程限制决定了公开 API 的形态，见下条），value-position 协程调用限制因此对本
  文件不适用；
- 不使用 `Callable.bind/unbind`，不把 Dictionary 方法引用当 Callable；
- **跨边界协程限制（决定公开 API 形态）**：gdcc 把每个协程编译为隐藏 `RefCounted`
  状态类并注册 `completed(result)` 信号。跨越引擎调用边界时，只有声明 `Variant`
  返回值的编译协程会把状态对象交回调用方，且解释型调用方必须显式
  `await state.completed`；声明具体返回类型（如 `-> Dictionary`）的协程在挂起时只
  向外部调用方返回类型默认值并报告运行时错误，`void` 协程则不交回任何可等待对象
  （`frontend_await_implementation.md`、`gdcc_runtime_lib.md`）。因此编译客户端的
  公开 API **不含任何协程**；异步结果改由"按请求挂起对象 + `completed` 信号"
  跨越边界——这正是 gdcc 协程状态对象自身的互操作先例（隐藏 `RefCounted` +
  `completed(result)` 自发射；解释型 `await state.completed` 有直接锚点
  `interop_state_completed_signal.gd`）；
- 信号发射采用 pending **自发射**：客户端调用 `pending._finish(...)` 普通方法，
  方法内 `completed.emit(...)`；不做跨对象 materialized emit（无直接锚点），也
  不使用 `emit_signal(...)`（无锚点）；
- `JSON.parse_string(...)` 返回 `Variant`：用 `typeof(...) == TYPE_DICTIONARY` /
  `is Dictionary` 守卫，并在类型边界显式转换（`int(...)`、`str(...)`）；
- 只用普通 Array/Dictionary 字面量；不用嵌套 typed 容器；
- `class_name` + `extends Node`、`static func`、`match`、`signal`/`emit`/`connect`
  与元数据支持的 `String` 方法均可用；
- `HTTPRequest`、`HTTPClient`、`JSON`、`JSONRPC`、`FileAccess`、`ClassDB` 都存在于
  `extension_api_451.json`。元数据存在加上通用的信号 connect/emit 规则只证明这些
  API *可达*；它们在编译产物中的运行时行为由引擎自举测试（§5）端到端证明。

没有现有测试覆盖的构造不得出现在客户端的关键路径上。特别地，客户端**不**使用
"`while` 循环 await 自定义信号"作为互斥锁（无测试锚点）；并发由普通 Array 队列加
信号驱动的泵处理（§4.3），整条路径不含任何编译协程。未来任何超出上述清单的构造，
都必须先通过 `EditorAddonClientAnalysisTest` 的分析门禁证明可用，并按 §5 的规则
简化客户端而不是削弱测试期望。

### 4.3 客户端库 API

`gdcc_rpc_client.gd3`（编译目标，公开 API 全部是非协程的普通方法，见 §4.2 的跨边界
协程限制）：

```gdscript
@tool
class_name GdccRpcClient
extends Node

class PendingRequest extends RefCounted:
    signal completed(response: Dictionary)

    func _finish(response: Dictionary) -> void:
        completed.emit(response)

var host: String = "127.0.0.1"
var port: int = 6099
var request_timeout: float = 30.0
```

- 结果形态：`call_rpc` 返回一个按请求创建的 `PendingRequest` 挂起对象，解释型
  调用方直接 `await` 其 `completed` 信号——这正是 gdcc 协程状态对象的互操作
  先例（见 §6.1）。调用写法：

  ```gdscript
  var res: Dictionary = await client.call_rpc("server.ping", {}).completed
  # 或两步写法（动态 Object，最不依赖链式解析）：
  var pending: Object = client.call_rpc("server.ping", {})
  var res2: Dictionary = await pending.completed
  ```

  注意：**不**采用"返回共享 Signal 对象"的形态——共享信号无法区分并发请求，
  也解决不了先发射后 await 的时序问题；按请求挂起对象同时消除关联与乱序问题。
- 使用合同：`GdccRpcClient` 必须先加入 `SceneTree` 才能发起请求（测试中
  `root.add_child(client)`；插件把它加为 `EditorPlugin` 的子节点）。`_ready()` 以
  显式类型创建内部 `HTTPRequest` 子节点
  （`var http: HTTPRequest = HTTPRequest.new()`），应用 `request_timeout`
  （`http.timeout`），把 `http.request_completed` connect 到自身的普通方法
  `_on_request_completed(...)`，并以 `var tree: SceneTree = get_tree()` 显式标注后
  把 `tree.process_frame` 持久 connect 到 `_on_process_frame()`；节点不在树内时
  `HTTPRequest.request()` 返回 `ERR_UNCONFIGURED`。
- **信号时序合同（关键）**：普通 signal 没有结果缓存，`completed` 在 `await`
  建立 one-shot 连接之前发射就会让调用方永久挂起。因此：
  1. 客户端保证 `completed` 只从异步上下文发射——`_on_request_completed`
     （引擎信号栈）与 `_on_process_frame`（帧回调栈冲刷 `_pending_finish`）；
     帧泵保证任何完成都发生在 `call_rpc` 返回之后的更晚帧，绝不发生在
     `call_rpc` 的同步调用栈上。不使用 `Signal.emit_deferred`（4.5.1 元数据中
     不存在）或 `call_deferred`（编译代码内无调用锚点）。
  2. 调用方必须在拿到 `PendingRequest` 后的**同一同步执行段**内
     `await pending.completed`（中间不得插入任何帧让渡）；driver、dock 与辅助
     写法天然满足该约束。
- 请求面：`func call_rpc(method: String, params: Dictionary = {}) -> PendingRequest`
  ——**普通方法**，创建 `PendingRequest`，分配单调递增的 JSON-RPC 协议 id
  （仅用于信封 `id` 字段，不对调用方暴露），把
  `{pending, id, method, params}` 追加到内部 `Array` 队列（队列原语只用已有锚点
  的 `push_back(...)`、`size()`、下标与 `remove_at(0)`，不使用无锚点的
  `pop_front()`），立即返回 pending。`call_rpc` 不发送、不发射、不调用
  `_pump_next()`；发送完全由帧回调驱动。
- 帧泵合同（单一泵站点，成功与失败路径共用同一出队+泵状态机；队列只含未发送
  项，在途请求单独持有于 `_inflight`，先出队再发送）：

  ```gdscript
  func _on_process_frame() -> void:
      # 1) 冲刷上一帧积压的同步失败结果（异步上下文，发射安全）
      while _pending_finish.size() > 0:
          var item: Dictionary = _pending_finish[0]
          _pending_finish.remove_at(0)
          (item["pending"] as PendingRequest)._finish(item["response"])
      # 2) 空闲且队列非空时驱动发送
      if _inflight == null and _queue.size() > 0:
          _pump_next()

  func _pump_next() -> void:
      var item: Dictionary = _queue[0]
      _queue.remove_at(0)  # 先出队，再发送
      _inflight = item["pending"] as PendingRequest
      # 从队列项构建信封并编码（普通 Dictionary，不经引擎 JSONRPC 类）
      var envelope: Dictionary = {"jsonrpc": "2.0", "method": item["method"],
          "params": item["params"], "id": item["id"]}
      var body: String = JSON.stringify(envelope)
      var url: String = "http://%s:%d/rpc" % [host, port]
      var headers := PackedStringArray(["Content-Type: application/json"])
      var err: int = http.request(url, headers, HTTPClient.METHOD_POST, body)
      if err != OK:
          # request() 同步失败时不会发射 request_completed；不发射，改压入
          # _pending_finish，下一帧由 _on_process_frame 冲刷，然后继续泵下一项
          var failed: PendingRequest = _inflight
          _inflight = null
          _pending_finish.push_back({"pending": failed, "response": {"ok": false,
              "error": {"code": -1, "message": "HTTPRequest.request failed: %s" % err}}})
          if _queue.size() > 0:
              _pump_next()
  ```

  发送时把信封构建为普通 Dictionary（`{"jsonrpc": "2.0", "method": method,
  "params": params, "id": id}`，不依赖引擎 `JSONRPC` 类），用 `JSON.stringify`
  序列化，POST 到 `http://<host>:<port>/rpc`，显式携带
  `PackedStringArray(["Content-Type: application/json"])` 与
  `HTTPClient.METHOD_POST`（`request()` 默认是 GET）。
- 响应泵：`_on_request_completed` 是普通方法（不是协程），参数按引擎信号签名
  标注类型以走 exact route：

  ```gdscript
  func _on_request_completed(
          result: int,
          response_code: int,
          headers: PackedStringArray,
          body: PackedByteArray
  ) -> void:
  ```

  它先检查 `result == HTTPRequest.RESULT_SUCCESS` 且 `response_code == 200`（其余
  一律视为传输失败），用 `get_string_from_utf8()` 解码 body，再用
  `JSON.parse_string(...)` 解析并以 `typeof(...) == TYPE_DICTIONARY` 守卫；然后
  取出 `_inflight`、复位为 `null`，调用 `pending._finish(normalized)`（pending
  自发射 `completed`，不跨对象发射）。它不调用 `_pump_next()`；下一帧的
  `_on_process_frame` 自然驱动后续请求（每请求至多增加一帧延迟，对本场景可
  忽略）。单个 `HTTPRequest` 节点只服务一个请求，队列因此天然串行化，无需忙
  标志或互斥锁。规范化响应形状：
  - 成功：`{"ok": true, "result": <Variant>}`
  - RPC 错误：`{"ok": false, "error": {"code": <int>, "message": <String>, "data": <Variant>}}`
    （保留服务端 `code` 与可选 `data`；`error` 成员不是合法对象时按 `-3` 处理，
    避免失败的类型转换让调用方的 `await` 永久挂起）
  - 传输/解析失败：`{"ok": false, "error": {"code": <int>, "message": <String>}}`，
    使用与服务端区间不同的客户端本地负错误码：`-1` = `request()` 同步失败；
    `-2` = HTTP 传输失败（非 `RESULT_SUCCESS` 或非 200）；`-3` = 响应 JSON/结构
    非法；`-4` = 响应既无 `result` 也无 `error`。
- 类型化便捷 wrapper（`call_rpc` 之上的薄封装，同样返回 `PendingRequest` 的普通
  方法）：`ping`、`server_info`、`create_module`、`delete_module`、`put_file`、
  `read_file`、`list_directory`、`get_compile_options`、`set_compile_options`
  （接受 `options.get` wire 形状的普通 Dictionary）、`start_compile`、
  `get_compile_task`、`cancel_compile_task`、`get_last_compile_result`、
  `list_compile_task_events`、`analyze`。wrapper 的参数名与 §2.2 保持一致。新增的
  wrapper 只有在重新编译安装 GDExtension 后才存在于 ClassDB；此前解释型调用方必须
  走通用 `call_rpc("options.get", ...)` 路由（§4.4）。**解释型调用方必须显式传递全部
  参数**：gdcc 按设计不向 ClassDB 注册默认参数值（
  `frontend_parameter_default_implementation.md` §5.2，`default_argument_count`
  恒 0），跨边界省略实参会被引擎以 too-few-arguments 静态拒绝；源码中的默认值
  只对编译型调用方生效。
- 生命周期：`PendingRequest` 是普通 `RefCounted` 对象（fresh object return 的
  ownership 合同见 `gdcc_ownership_lifecycle_spec.md`）；客户端在队列/在途槽中
  持有它直到 `_finish(...)`，调用方持有它直到 `await` 返回，双方随后各自释放，
  无跨边界保活问题。

wrapper 与 driver 的结果形状规则：规范化响应成功时为
`{"ok": true, "result": <method result>}`，所以 `compile.start` 的结果是
`rpc["result"]["taskId"]`（用 `int(...)` 转换，wire 值是 JSON number）；任务快照的
生命周期字符串在 `rpc["result"]["state"]`
（`"QUEUED"/"RUNNING"/"SUCCEEDED"/"FAILED"/"CANCELED"`）；编译结果在更深一层
`rpc["result"]["result"]["outcome"]`（`"SUCCESS"` 属于 `CompileResult.outcome`，
绝不属于任务的 `state`）。

**gdcc 编译消费者（后续 addon 编译脚本使用该库的形态）**：编译代码同样可以直接
`await`，但形态与解释型不同——不标 `.completed`，而是把挂起对象按 `Variant`
交给 gdcc 的 dynamic `completed` 路由（runtime 对外部对象 duck-type 查找
`completed(result)`，与 await gdcc 协程状态对象完全同形）：

```gdscript
func fetch_module() -> Variant:
    var pending: Variant = client.call_rpc("module.get", {"moduleId": "demo"})
    var response: Dictionary = await pending  # 单参数信号，结果是 Dictionary 本身
    return response
```

约束（依据 `frontend_await_implementation.md`、`gdcc_runtime_lib.md` 与 inner class
合同）：

- 不写 `GdccRpcClient.PendingRequest` 类型标注：跨脚本 qualified inner class 类型
  引用当前无支持锚点（inner class 的 source-facing 名字只在词法命名空间内可见）；
- 不把挂起对象标注为 `Object`/`RefCounted`：await 分类中只有 `Variant` 进入
  dynamic 路由，静态非 Signal 对象会被拒绝；
- 不写链式 `await client.call_rpc(...).completed`：无锚点；一律两步（先取
  `Variant` 挂起对象，再 `await pending`）；
- 同一同步段内 `await`：外部 `completed` 对象没有结果缓存，完成后再连接会永久
  挂起（与解释型调用方的时序合同相同）；
- 消费者函数因 `await` 成为协程：若它又被解释型脚本调用，同样适用 §4.2 的跨边界
  规则——声明 `-> Variant`（解释型调用方拿到状态对象后 `await state.completed`），
  不要声明具体返回类型。

该路径（dynamic `completed` 路由 + 编译 `PendingRequest` 对象的组合）尚无端到端
fixture，列入 §7 后续工作。

### 4.4 插件与 Dock（仅解释执行）

- `plugin.gd` 在 `_enter_tree()` 中通过 `add_control_to_bottom_panel(dock, "GDCC")`
  创建底部面板，在 `_exit_tree()` 中用 `remove_control_from_bottom_panel(dock)` 加
  `dock.free()` 移除，并把一个 `GdccRpcClient` 节点加为自己的子节点（使客户端位于
  编辑器 `SceneTree` 内）。独立项目管理器入树后 `plugin.gd` 以 fire-and-forget 方式调用
  `_project_manager.auto_setup_module()`：确保服务可达并等待驻留服务宣布诊断模块 id，将 Module
  检查字段指向它。诊断模块由服务独立创建并自动同步，无需 Upload。
  **Build** 按钮复制诊断模块到基于项目名称和根路径的固定编译副本，传入当前
  `application/config/name` 作为 `newModuleName`（空白项目名拒绝构建）；随后
  `options.get` 取完整快照，把 `projectPath` 改为
  `res://.godot/gdcc/<副本id>/<端点hash>` 的 globalize 结果，并应用点击时冻结的项目
  构建设置（优化级别、严格模式、后端、Godot 版本、目标平台），仅 Web 携带两项协程内存设置。
  `options.set` 回传后启动异步编译；诊断模块选项不变。选择非本机平台时，插件在首次等待前检查
  本机库条目和文件，缺失则提示先构建本机，不发起构建同步、复制或编译。
  固定 id 为 `gdcc_editor_compile_<安全化项目名前32字符>_<hash>`，hash 为
  `globalize_path("res://") + "\n" + trim 后项目名` 的 SHA-256 前16字符，不含 PID。
  文件名安全化在 `validate_filename()` 基础上将 U+0000–U+001F 和 U+007F 替换为 `_`。
  端点 hash 为 `host + "\n" + port` 的 SHA-256 前16字符；相同端点跨会话复用目录，
  不同服务器使用独立目录，避免各服务的内存占用无法协调跨进程磁盘写入。
  以 `<副本id>_owner` 内存模块和共享项目管理器随机 token 原子占用，其他编辑器占用时拒绝
  构建，不删除/取消其任务；正常空闲卸载释放副本及占用，异常退出或在途请求卸载
  保留占用，提示重启服务，不自动接管。诊断模块仍保持进程隔离。
  options/copy 调用走通用 `call_rpc`，无需依赖已安装扩展中的新 typed wrapper；副本
  名称回显不匹配时明确提示升级服务端，不继续用诊断名称构建。
  成功任务的 `CompileResult.artifacts` 中的动态库部署到项目 `bin`，库名使用
  安全化项目名称、平台、优化级别、Godot 架构标签及库内容 SHA-256 前16字符；写入
  `res://bin/gdcc.gdextension` 后，仅本机目标由插件发起 EditorFileSystem 扫描，让引擎维护扩展清单并首次
  加载，已加载时显式重载；其他平台安装即完成。项目描述文件的 `[libraries]` 中 Web 使用
  `web.wasm32.nothreads.web_extensions`，其他平台使用 `<platform>.<architecture>`，
  不带 debug/release；同一目标指向本次安装库，旧模式条目迁移且别名字段移除，
  避免 Debug 编辑器选中历史 Debug 库而忽略当前 Release 构建。DLL 文件名仍保留
  优化级别和内容哈希，其他目标条目保留。CLI/编辑器 addon 库安装器的元数据生成
  不受此项目 Build 合同影响。详细文件发布、失败和跨目标合同见编辑器集成文档的
  “Build 部署与启用”节；API/RPC 本身不生成描述文件。
  注意：`.gd3` 源码不被引擎加载，编辑器中的 `GdccRpcClient` 只能来自**已安装的
  编译产物 GDExtension**（§5 的安装器与 gradle 任务负责就地安装）。
- 项目管理器以 `var res: Dictionary = await client.create_module(...).completed` 的
  形式驱动 `GdccRpcClient`（挂起对象信号，§4.3），通过日志/状态信号供 dock 与
  标题栏共享。它按 §2.2/§2.3 的定义精确读取 JSON 中的 record 组件名：
  ping 结果、module 快照、analyze 结果与 diagnostics
  （`severity`/`category`/`message`/`sourcePath`/`range`）、编译任务进度
  （`state`/`stage`/`completedUnits`/`totalUnits`；没有单独的 `progress` 字段，
  `createdAt`/`completedAt` 是 ISO-8601 字符串），以及最终的
  `CompileResult.outcome`。
- dock 的 host/port/启动命令是**项目级设置**（ProjectSettings `gdcc/compilation_server/host`、
  `gdcc/compilation_server/port`、`gdcc/compilation_server/launch_command`；旧项目的 `gdcc/server/*` 三键一次性迁移并移除，新键优先，见集成实现 §3.7 的
  配置来源修订与一次性 EditorSettings 迁移说明），dock 自身不再提供编辑框，只在状态
  区只读显示 configured/effective 端点与 auto-launch 是否已配置；`auto_setup_module`
  在任何连接尝试前先经 `server_launcher.gd` 的 `ensure_running_async`（见集成实现
  §3.7）：已侦听则直连（外部服务，绝不关闭）；未配置命令则保持被动失败行为；配置了
  命令则按 `{host}`/`{port}` 占位符拉起并等待就绪（≤15s）。`server_launcher.gd` 还
  持有 `shutdown_owned()`（插件 `_exit_tree` 最后一步）：对本会话拉起的进程发
  `server.shutdown` RPC，收到 200 响应即完成；不可达且端口仍在侦听时才 `OS.kill`
  兜底（PID 复用防护，见集成实现 §10 R19）。
- 标题栏菜单通过独立客户端查询 `server.availableCCompilerKinds`，可用项之外始终提供
  默认 Auto。项目选择保存于 `gdcc/build/c_compiler_kind`，Auto 在构建副本的 `options.set`
  中写入 `cCompilerKind: null`；显式选择回传枚举名称。断连、查询失败或无后端时禁用
  Build，并显示黄色警告图标与提示；端点改变后的旧响应不可更新缓存。
- 管理器的正常操作不阻塞网络等待；所有网络等待都是信号 await。卸载时清理副本使用
  有界阻塞 HTTPClient，因为帧泵客户端已离树。编辑器空闲活性的缓解见 §6.3。

---

## 5. 测试锚点与环境门控

测试位于 `src/test/java/gd/script/gdcc/rpc/`。被测 GDScript 源码直接从仓库读取
（`src/editor_addon/...`），沿用 `test_project` 先例。环境门控测试沿用现有假设模式
（`ZigUtil.findZig()` 或 `GodotGdextensionTestRunner.findGodotBinaryFromEnv()`
返回 `null` 时 `Assumptions.abort(...)`）；服务端一律绑定 `127.0.0.1:0` 临时端口并
读回实际端口，在 `finally` 中停止，失败不泄漏端口。`RpcHttpTestClient` 是共享的
测试 HTTP JSON-RPC 客户端 helper。dispatcher/codec 测试直接构造 `new API()`；
`ApiCompileTestSupport` 对 api 测试包是 package-private，不复用。

- codec 与 wire format：`RpcJsonCodecTest` —— 往返 §2.2 中每个结果 DTO；钉死
  `ModuleSnapshot`（包括 `topLevelCanonicalNameMap` 组件名）、`CompileOptions`
  （含 `null` `projectPath`）、`CompileResult`、`CompileTaskSnapshot`、
  `AnalysisResult`、`DiagnosticSnapshot`（含与不含 `range`）、全部三个
  `VfsEntrySnapshot` 子类型（按 §2.3 的完整预期 JSON）、`CompileTaskEvent.Indexed`
  的精确 JSON 字段名与形状；Path/Instant 编码；§2.3 的完整枚举 wire 值表；param
  record 绑定失败。
- dispatch 与错误映射：`JsonRpcDispatcherTest` —— 信封规则（成功不携带 `error`
  成员、错误不携带 `result` 成员、数字与字符串 id 逐字回显、解析错误时
  `id: null`）、§2.3 的参数绑定算法（缺必填 `recursive` → `-32602`；缺
  `maxCount` 按 `1000` 而非 `0` 处理；缺 `moduleId` → `-32602`，即使 API 抛出的
  是 `NullPointerException`）、§2.4 的每个错误码（通过真实 `API` 实例触发）、
  notification 执行后不产生响应对象、批量拒绝、空事件日志使
  `compile.getLatestEvent` 返回 `null`、`module.copy` 的源缺失/目标占用/空白参数
  错误码，以及全部 29 个方法的路由。
- 进程关闭：`RpcServerShutdownTest` —— `server.shutdown` 的三级合同：dispatcher 层
  （`{}` 结果 + 意图登记幂等）；进程内 HTTP 层（注入非退出测试 latch：200 + `{}` 到达
  客户端**之后**退出动作恰好触发一次、运行在 `gdcc-rpc-exit` 平台线程而非请求
  executor 虚拟线程、notification 204 路径同样触发）；真实子进程层（
  `java -cp <测试 classpath> gd.script.gdcc.Main serve --port <空闲端口>`：读到 200 与
  body 之后进程才退出且退出码为 0，端口随后关闭）。
- HTTP 传输：`RpcServerHttpTest` —— 临时端口上的真实服务端加 JDK `HttpClient`：
  POST 往返、`Content-Type` 强制（`415`）、经有界读取的大小上限（`413`，用刚好
  超过上限的 body 覆盖）、非 POST（`405` 带 `Allow: POST`）、格式错误的 JSON
  （`200` + `-32700`）、notification（`204`）。
- `serve` 命令与入口路由：`RpcServeCommandTest`（参数默认值/校验）与
  `MainEntrypointTest`（无参数 / `serve --help` / 未知首参三条路由）。
- API 往返：`RpcApiRoundTripHttpTest` —— 真实 `API` 上的完整 HTTP 工作流：
  `module.create` → `vfs.putFile`（两个源文件）→ `options.get`/`options.set` →
  `classMap.set`/`classMap.get` → `analyze.run`（合法源码预期 `COMPLETED` 且无
  diagnostics；非法源码预期带 diagnostics）→ `module.delete`；以及编辑器编译流
  使用的 `module.copy` 工作流（复制保真、目标占用 `-32001`、副本独立 analyze、
  源后续写入不泄漏进副本、删除副本不影响源）。该路径绝不启动原生构建。
- API 层模块复制：`ApiModuleCopyTest`（api 包内）—— `copyModule` 的
  VFS/元数据/options/类名映射逐项保真、编译运行态重置、缺源/目标占用/空参数错误、
  复制后双向隔离、副本经 `RecordingCompiler` 独立编译成功、源忙时按模块门等待。
- HTTP 上的编译（zig 门控）：`RpcCompileHttpIntegrationTest` —— 同上 HTTP 工作流，
  外加用 `@TempDir` `projectPath` 的 `options.set`、`compile.start`、带 deadline
  轮询 `compile.getTask` 直至完成、断言 `SUCCESS`、断言 `compile.getLastResult` 与
  `compile.listEvents` 分页，然后验证已完成任务上的
  `compile.cancel`/`compile.clearEvents` 行为。zig 不可用时跳过。
- 客户端编译就绪门禁：`EditorAddonClientAnalysisTest` —— 从仓库读取
  `gdcc_rpc_client.gd3`，以 `.gd3` 虚拟路径原样写入模块 VFS（§3），并以
  `includeLowering = true` 运行 `analyze(moduleId)`；断言
  `AnalysisResult.outcome == COMPLETED`、无 `ERROR` diagnostics、且
  `loweringStatus == SUCCEEDED`。同一测试还做源码级合同断言（`AnalysisResult` 不
  暴露协程信息，lowering 门禁本身无法证明"无协程"，因为含 `await` 的文件也能合法
  lower）：源码去注释后不含 `await` 标记；`PendingRequest` inner class、
  `call_rpc(...) -> PendingRequest` 普通方法与 `_on_request_completed` 签名齐备；
  帧泵合同存在且未被绕过（出现 `_on_process_frame`、`_pump_next`、
  `_pending_finish`、`_inflight` 与持久 `process_frame` connect，且 `call_rpc`
  函数体不含 `http.request`、`_finish` 或 `_pump_next`，否则同步失败会在
  `call_rpc` 栈上完成，踩中"先发射后 await"陷阱，而 ping 成功路径暴露不出它）。
  合同断言运行在去注释后的代码上：文件自身文档会提到这些记号，匹配原始源码会在
  删掉真实代码后仍保持绿色（false green）。该测试还包含 `plugin.gd` /
  `gdcc_dock.gd` / `gdcc_project_manager.gd` / `gdcc_build_toolbar.gd` 的解析级检查
  （仅解析，不 lowering，因为编辑器专用 API 不是自举
  目标）与 `plugin.cfg` 五字段检查。若分析或 lowering 拒绝了客户端的某个构造，
  按 §4.2 简化客户端后重跑；不得削弱测试期望。
- `.gd3` 语言集成静态门禁：`EditorAddonScriptLanguageAnalysisTest`（gd3 编辑器集成）—— `addons/gdcc/` 下**全部** `.gd3` 源码（语言/脚本/加载器/保存器/
  常驻服务/客户端）作为一个模块 analyze+lowering 干净（跨类引用可解析）；全部编译源
  去注释+去字符串内容后无 `await`；plugin/dock/项目管理器/工具栏/launcher/高亮器
  等解释型 `.gd` 仅语法解析；安装器两个 `.gdextension` 安装出口（单平台/多平台）产物均含
  `reloadable = false` 且无 `reloadable = true`（热重载悬空指针防护，集成实现 §6；
  后端 `GdextensionMetadataFile` 的 `reloadable = true` 渲染合同不变，改写只做在
  安装器后处理）；无动态库产物的安装必须抛 `IOException`（负例）。
- `.gd3` 语言集成引擎测试（zig + `GODOT_BIN` 门控）：
  `EditorAddonScriptLanguageEngineTest` —— 真实 headless **编辑器**
  （`--headless --editor --path <副本> --quit-after <兜底帧数>`），驱动插件
  `addons/gdcc_test_driver`（仅测试用，不随插件发布）逐行输出 `GD3_TEST_RESULT: `。
  子进程的配置目录被重定向进用例目录（`APPDATA`/`XDG_CONFIG_HOME`/`HOME`），
  EditorSettings 写入（`use_thread` 等）绝不污染真实用户配置；`gdcc/compilation_server/*` 自
  2026-10 起是 harness 项目内的项目级设置，天然随用例目录隔离。用例：
  `language`（语言注册 GD3、`ResourceLoader.load` 往返、`ResourceSaver.save` 往返、
  `_reload` 重读、worker 线程 `load_threaded_*` 路径、`_validate` 返回 valid、
  禁用/启用循环中语言实例同一性）；`launch`（冷启动无服务时经配置的启动命令自动拉起
  `gdcc serve`——测试用 `java -cp <测试 classpath> gd.script.gdcc.Main serve` 而非
  预构建 jar 以保持自包含——dock 连接成功，禁用插件后被拉起的进程退出）；
  `launch_bad`（不存在的可执行文件：launcher 输出 `GDCC server launcher: ...`
- 引擎自举（zig + Godot 门控）：`EditorAddonBootstrapEngineTest` —— 端到端自举
  证明：
  1. 通过公开 `API`（`gdcc_rpc_client.gd3` 以 `.gd3` 虚拟路径写入模块 VFS +
     `compile`）原生编译客户端库，在临时构建目录产出 GDExtension 库。
  2. 把整个 `src/editor_addon` 项目复制到
     `tmp/test/editor_addon_bootstrap/<case>/`（递归清空再复制，沿用
     `GdScriptBenchmarkRunner` 先例），**排除任何 `.godot/` 目录**以避免带入过期的
     编辑器缓存。`.gd3` 源码不被引擎加载，**无需从副本中删除任何文件**：
     `GdccRpcClient` 只由 GDExtension 注册，不存在类名冲突。
  3. 把编译产物装进副本：`bin/` 产物 + 一个 `.gdextension` 文件 +
     `.godot/extension_list.cfg` 条目，由 rpc 测试包中的
     `EditorAddonProjectInstaller` 完成。**不复用** `GodotGdextensionTestRunner`：
     它的 `prepareProject` 会改写 `main.tscn`，且其安装方法是 private 并绑定
     `test_project` / `root.gd` 合同。
  4. 写入 driver 脚本 `rpc_driver.gd`（继承 `SceneTree` 的解释型脚本，gdcc 特性
     限制不适用于它）与一个携带服务端端口和测试内编译用临时 `projectPath` 的 JSON
     配置文件。
  5. 运行 `godot --headless --path <副本项目> -s rpc_driver.gd`，Java 侧进程超时
     （5 分钟）严格大于 driver 的墙钟 deadline（编译轮询 90 秒）；超时用
     `destroyForcibly()`。`-s` 模式不加载 `main.tscn`/`root.gd`，因此
     `TEST_STOP_SIGNAL` / `GodotGdextensionTestRunner.run()` 监督机制不适用；
     测试逐行扫描 stdout 中的 `RPC_TEST_RESULT: ` 前缀（Godot 的启动横幅与引擎
     噪音共享该流，不允许整缓冲匹配）。
  6. 从标记行解析 summary JSON，并断言全部十个 driver 步骤（`config`、
     `classdb_instantiate`、`ping`、`create_module`、`put_file`、`options`、
     `analyze`、`compile`、`last_result`、`unknown_method`）都是 `ok == true`。
     其中 `ping` 步同时是互操作链的冒烟检查（§6.1），`classdb_instantiate` 步
     显式验证 `ClassDB.instantiate("GdccRpcClient")` 兜底路径（主路径是
     `GdccRpcClient.new()`：`.gd3` 源码不被引擎加载，类名只由 GDExtension 注册，
     `.new()` 解析无歧义）。
  7. driver 侧编译轮询使用**墙钟** deadline（`Time.get_ticks_msec()`），因为任务
     包含 zig 原生构建——现有 10/60 帧的引擎测试预算不适用，且不传
     `--quit-after`；`options.set` 流程先 `options.get` 取完整快照再改
     `projectPath` 回传，绝不手写残缺 options 对象（`options.set` 替换整个快照）。

`EditorAddonProjectInstaller` 还提供一个可手动执行的 `main` 入口（IDE 中直接运行，
需从仓库根目录执行，插件库使用内置 JustClang）：无参数时为本机平台编译并就地安装到
`src/editor_addon/addons/gdcc/`（`bin/` 产物 + `gdcc_for_editor.gdextension`，不写
`.godot/` 缓存——编辑器打开项目时自行扫描发现扩展）；有参数时按 `TargetPlatform`
名（大小写/连字符不敏感）为每个平台交叉编译，生成带 arch 限定键
（`linux.debug.arm64` 等，Godot 架构名）的单一 `.gdextension`。对应 gradle 任务：
`buildAddonNative`（本机平台）与 `buildAddonAllPlatform`（Windows x86_64 + Linux
x86_64/AArch64 + macOS x86_64/AArch64）。模块 ID 为 `gdcc_for_editor`。测试夹具仍可使用 Zig；
首次构建 `processResources` 还需要 Zig 准备 TinyCC 资源。插件本地库本身不调用 Zig，
采用 [JustClang 构建管线](../backend/justclang_compiler_implementation.md)。

发布插件使用同一入口的 `--package` 模式：
`./gradlew buildAddonAllPlatform --args=--package --no-daemon --info --console=plain`。
该模式独立为 Windows x86_64、Linux x86_64/AArch64、macOS x86_64/AArch64 编译 Release 库，
生成 `build/distributions/gdcc_editor_addon.zip`，不改变源码目录的手工安装。
包根为 `addons/gdcc/`，排除 `.gd3` 与其他 addon；debug/release 模式均加载对应 Release 库，
扩展保持 `reloadable = false`。CI 的 Linux x64 editor-addon 任务和 Release 工作流共用此入口，
详细内容边界见 `gd3_editor_integration_implementation.md` §3.12。

---

## 6. 互操作结论与已知风险

### 6.1 已验证的互操作链

以下四个环节的基元能力各有锚点，完整链路已由 `EditorAddonBootstrapEngineTest`
端到端证明：

1. 编译类 connect `HTTPRequest.request_completed` 到自身普通方法；
2. gdcc 编译的 inner `RefCounted` 类（`PendingRequest`）声明并经 `_finish` 自发射
   `completed` 信号；
3. 解释型 `await pending.completed`（直接锚点
   `interop_state_completed_signal.gd`）；
4. `_ready()` 中 `tree.process_frame` 到编译类普通方法的**持久** connect——帧泵的
   活性依赖（若该回调不触发，队列永不发送，ping 会挂死而非报错）。

driver 的 `ping` 步即该链路的冒烟检查，挂死或失败都会在第一步网络交互处暴露；
排查挂死时优先检查帧泵 connect（环节 4），而非 HTTP。若链路退化，回退手段是在
test_suite 中新增聚焦 fixture 单独定位环节（特别是 2、4）。

### 6.2 信号时序陷阱（设计理由）

普通 signal 没有结果缓存，`completed` 在 `await` 建立 one-shot 连接之前发射就会让
调用方永久挂起；`HTTPRequest.request()` 的同步失败路径（返回非 `OK`）又不会发射
`request_completed`。两者共同决定了 §4.3 的形态：`call_rpc` 只入队、不发送、不
发射；发送由后续 `process_frame` → `_pump_next()` 驱动；`request()` 同步失败压入
`_pending_finish`，下一帧由帧回调冲刷 `_finish`；成功响应在
`_on_request_completed` 中直接 `_finish`（不经 `_pending_finish`）。该陷阱已被
`EditorAddonClientAnalysisTest` 的源码级合同断言与自举测试共同覆盖。

### 6.3 编辑器空闲活性

发送与同步失败完成依赖 `SceneTree.process_frame`，且 `HTTPRequest` 默认在主循环中
推进；Godot 编辑器默认开启 `OS.low_processor_usage_mode`，无输入/重绘时主循环跳过
迭代，`process_frame` 不发射、HTTP 不前进。自举测试的 `--headless` 全速主循环测
不到该场景，headless ping 碰巧成功也不能证明编辑器空闲活性。已实现的缓解（
2026-09-23 起）：`plugin.gd` 持有**单一写入者** busy 协调器——dock 与
`server_launcher.gd` 只在 busy 起止时向它上报 ±1（`_report_busy`），首个 0→1 时保存
原值并置 `false`，归 0 时恢复该原值（不写死 `true`）；dock 与 launcher 不再直写
`OS.*`，双写入者互相覆盖的风险由此消除（集成实现 §3.5/§3.6）。客户端另以
`request_timeout` 设置 `HTTPRequest.timeout` 兜底挂起请求。真实
编辑器手工验收必须包含"点击 ping/compile 后不再移动鼠标，请求仍能完成"一条。

### 6.4 其余已知事项

- **`GodotGdextensionTestRunner` 与 `test_project` 耦合**（改写 `main.tscn`）：
  自举测试复制 `src/editor_addon` 并使用 `-s` 脚本模式与自有的
  `EditorAddonProjectInstaller`，不复用 `prepareProject`。
- **JDK 模块中的 HTTP 服务端**在 keep-alive 或错误状态码上可能存在跨平台差异：
  `RpcServerHttpTest` 精确钉死 GDScript 客户端依赖的状态码；客户端把任何非 200
  视为携带状态码的传输失败（错误码 `-2`）。
- **主机路径暴露**在非 loopback 绑定普及后会扩大：保持 loopback 默认，绑定非
  loopback 时记录日志，并按 `rpc_api_implementation.md` §13 的口径把脱敏列为
  后续工作。

---

## 7. 非目标与后续工作

- JSON-RPC 批量、位置参数、经 WebSocket/SSE 的流式进度。
- 认证令牌、TLS、远程（非 loopback）部署。
- 服务端拥有的工作区分配与 project-path 锁（见 `rpc_api_implementation.md` §13）。
- 产物下载端点；编辑器插件只读取 `LOCAL` link 元数据。
- 编辑器 UI 打磨（设置持久化、dock 中的多 module、脚本编辑器中的诊断标注）。
- `.gd3` 生态扩展：CLI 接受宿主 `.gd3` 输入（`GdccCommand` 校验、默认输出名推导
  与 CLI 文档）；addon 识别项目中的 `.gd3` 文件并驱动"编译 → 安装 GDExtension →
  重载"的自动化工作流（§4.1 的 `.gd3` 定位即为此预留）。
- gdcc 编译消费者路径的端到端 fixture（dynamic `completed` 路由 + 编译
  `PendingRequest` 对象的组合，§4.3 末尾）：addon 后续编译脚本依赖该形态，应在
  首次出现编译消费者之前补充 test_suite 锚点。
