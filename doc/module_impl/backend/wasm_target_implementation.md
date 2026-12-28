# Web（wasm32）编译目标

> 本文档是 GDCC Web 编译目标的长期事实源，记录编译器、运行库、发布器与 Godot 导出模板之间的约定。
> 修改这些约定时同步修订本文。

## 文档状态

- 状态：Implemented / Maintained
- 范围：单精度 Godot 的单线程 Web GDExtension，支持 Debug 和 Release。
- 使用说明：[编辑器导出](../../../README.md#export-a-web-game)、[CLI 项目构建](../../../help/cli-usage.zh-CN.md)。

## 1. 支持范围

GDCC 在桌面主机上交叉编译 `.wasm` 扩展。Godot 负责导出网页、引擎、项目资源和扩展。
浏览器不是编译器或编辑器插件的宿主。Web 目标不支持热重载、多线程模板、WASI 或独立运行的 Wasm 程序。

[Godot API 版本](multi_godot_target_implementation.md#1-目标与选择入口)与目标平台分别选择。
`--gde` 决定 API、绑定和最低引擎版本，`--target web-wasm32` 选择 Web 平台。开发和 CI 使用 4.8.0，
兼容目标为 4.5.1。CLI 和 API 默认选 4.5.1，插件默认按编辑器版本选择。

## 2. 构建与加载

GDCC 沿用桌面端的前端、LIR 和 C 代码生成流程。目标平台决定绑定布局、运行库和编译参数。
[JustClang](justclang_compiler_implementation.md) 将生成的 C 代码、Godot 绑定和所需运行库链接成动态侧模块，
含协程时再用 Binaryen 做 Asyncify 变换。发布器把通过检查的库登记在 `.gdextension` 中。

Godot 导出时按特性标签选择扩展并复制到网页旁。浏览器下载扩展后，Godot 的动态加载器把它接入引擎使用的线性内存和函数表，
再调用 `gdextension_entry`。因此，能链接的模块未必能加载，能导出网页也不代表选中了扩展。

### 2.1 目标与入口

[CLI](../cli/cli_implementation.md#5-compileoptions-合同)、[Java API](../api/rpc_api_implementation.md#45-compile-options)、
[JSON-RPC](../api/json_rpc_service_implementation.md)
和[编辑器插件](../editor_addon/gd3_editor_integration_implementation.md#49-编译工作流与-build-部署)
最终使用同一套 `CompileOptions`。`WEB_WASM32` 对应 JustClang 的 `WASM32_EMSCRIPTEN`，而非独立的 `WASM32`。
自动选择和显式选择 JustClang 都走这条路径，显式指定 Zig 或 TinyCC 不会回退。工具包按编译主机选择，无需另装 Emscripten SDK 或
`wasm-opt`。

插件在开始构建时固定平台、Godot 版本、后端和协程预算。它只修改编译副本的选项，等待诊断同步期间的设置变更留给下次构建。

### 2.2 绑定布局

[同一版绑定](godot_binding_implementation.md#按目标生成绑定)在编译时区分桌面 `float_64` 与 Emscripten wasm32 的
`float_32`。
后者指单精度引擎和 32 位指针，不改变 GDScript `int`、`float` 和对象 ID 的 64 位表示。

内置类型的尺寸和成员偏移必须来自同一版 `extension_api.json` 的同名配置。API 没有给出对齐值，
字节数组封装要按引擎实际存储成员对齐。例如 Web 上的 `String` 和打包数组按指针对齐，`RID` 和 `Variant` 仍按 8 字节对齐。

### 2.3 运行库裁剪

Web 不编译[热重载运行库](hot_reload_implementation.md)。代码生成和 C 头文件要同时排除 HRX：
入口省去重绑定和实例重建逻辑，Callable 直接分派，类注销和对象析构等正常清理仍然执行。

构建器显式选择编译输入，不靠增删共享目录中的文件裁剪运行库。生成的代码与 `godot_binding.c` 始终参与构建。
模块中只要有一个 LIR 协程函数，即使只有 lambda 使用 `await`，就加入 `minicoro.c` 和 `gdcc_coroutine.c`。
入口生成、运行库选择和链接后的 Asyncify 必须共用这一判断，避免同步模块也依赖协程运行库。

### 2.4 编译与链接

Debug 使用 `-O0`，Release 使用 `-O2` 和 ThinLTO。对象缓存按编译单元复用，平台和两项协程预算都参与缓存键。
每次构建仍要链接，并按需变换。通过最终模块检查后才原子替换工作目录中的 `.wasm`。
工作目录会被后续构建复用，发布时只取本次成功任务返回的库。

链接器显式导出 `gdextension_entry`，只允许由宿主提供的未定义符号，避免遗漏运行库的错误推迟到加载时。
显式 Wasm 导入可以绕过链接器的符号限制，因此 `WasmSideModule` 同时提供链接白名单和最终模块的类型检查：

- `dylink.0` 位于首段，模块导入宿主的非共享 wasm32 内存，入口签名为 `(i32, i32, i32) -> i32`。
- 导入按来源、种类和类型匹配。除加载器提供的内存、函数表和重定位全局量外，还要区分 `godot.wasm` 提供的函数、
  `godot.js` 提供的 `__assert_fail` 和数据符号 `stderr`。
- 协程模块中的 `asyncify.*` 导入由变换消除，控制函数改由扩展自己实现并导出。

## 3. 协程与内存

### 3.1 挂起边界

[await 语义](../frontend/frontend_await_implementation.md)不随平台变化。Web 由单线程 minicoro 切换协程，
Asyncify 只变换扩展，不变换引擎。挂起时从 `mco_yield` 退回本次 `mco_resume` 内的 `_mco_jumpin`，
对引擎而言只是一次普通返回。经引擎回调启动或恢复另一个协程时，内层有自己的边界，不会展开外层协程或引擎的栈帧。

挂起路径依靠直接调用到达 `mco_yield`。`_mco_main` 通过函数指针调用协程体，是这条路径上需要显式标记的间接调用点。
因此 Asyncify 忽略导入和间接调用，按名加入 `_mco_main`，不向调用者传播名单。
要保留切换函数的非内联边界和变换前的 `_mco_main` 名称。新增挂起方式时必须重新核对调用链，不能跨引擎帧挂起。

### 3.2 内存预算

Asyncify 只保存 Wasm 调用帧和局部值，不保存线性内存中被取址的 C 变量。每个协程因此还要有独立的 C 栈，
包括调用 Godot 时使用的栈空间。两块内存随协程状态一起分配和释放，挂起期间地址固定，`await` 结果才能写回原位置。

主模块、引擎侧模块和扩展必须共用同一个可变的 `__stack_pointer`，这样引擎调用才会使用当前协程的 C 栈。
协程退出时保存自己的栈指针，恢复本次调用者的栈指针；嵌套恢复时调用者可能是另一个协程。

| 内存           | 项目设置                               | CLI                       | Java API / JSON-RPC  | 默认值     |
|--------------|------------------------------------|---------------------------|----------------------|---------|
| C 栈          | `gdcc/build/web_coro_stack_kib`    | `--web-coro-stack-kib`    | `webCoroStackKiB`    | 256 KiB |
| Asyncify 缓冲区 | `gdcc/build/web_coro_asyncify_kib` | `--web-coro-asyncify-kib` | `webCoroAsyncifyKiB` | 16 KiB  |

两项均为 Web 编译期设置，按整数 KiB 独立取值。项目设置使用十进制整数，不按特性覆盖，以免 CLI 和编辑器读取不同的值。
CLI 项目模式先校验项目设置，再逐项应用显式选项；
文件模式只用 CLI 值和默认值。插件读取项目设置，API 和 RPC 未指定的字段取默认值。调整预算后须重新构建并发布。

默认预算按真实引擎调用与跨挂起局部变量的峰值留出余量，回归用例要求两块内存各至少剩余 25%。
这是测试基线，不是任意脚本的安全上限。Web 实际分配这两块内存，已结束但仍被引用的协程状态也会占用空间。

## 4. 发布与导出

[CLI 项目发布](../cli/cli_implementation.md#45-项目模式工作目录与-bin-发布)和插件共用 `bin/gdcc.gdextension`，
可以交替发布，不应并发写入。插件跨平台构建要求先发布本机库。CLI 在构建机上可以只发布 Web，
但桌面编辑器扫描项目时仍需要本机库。插件安装 Web 库不会重载当前编辑器中的本机扩展。

- **库选择**：项目模式使用 `web.wasm32.nothreads.web_extensions`，同时约束单线程和扩展支持。
  Debug 和 Release 共用这个键，导出每种模式前应发布对应的库。文件模式生成的描述文件则用
  `web.debug.wasm32.nothreads.web_extensions` 和 `web.release.wasm32.nothreads.web_extensions` 指向同一产物。
- **共存与迁移**：项目发布时归并旧 Web 键，保留其他平台的映射。整个描述文件只有一个 `compatibility_minimum`，
  因此所有平台应使用同一 Godot API 版本，切换版本后全部重建。CLI 和插件的合并规则由同一组样例约束。
- **文件名**：项目发布器使用带内容摘要的 `res://bin/` 路径。Web 库无 `lib` 前缀，将 `#`、`?`、`%` 换成 `_`，
  并为 `godot.` 开头的文件名加上 `gdcc_`。前者避免浏览器误解 URL，后者防止加载器把扩展当作引擎主模块。
- **导出**：使用与编辑器同版的官方模板，开启 Extensions Support，关闭 Thread Support。GDCC 不读取导出预设。
  部署时保留完整导出目录和文件名，通过 HTTP 提供 `.wasm`，媒体类型为 `application/wasm`。

## 5. 升级检查

- **Godot**：按目标版本重新生成绑定，对照 API 和引擎结构体复核尺寸、偏移和对齐。检查模板特性标签、加载器命名规则和宿主符号。
  确认 `emscripten_stack_get_current` 和 `_emscripten_stack_restore` 仍读写同一个 `__stack_pointer`。
- **JustClang**：复核[宿主与分发要求](justclang_compiler_implementation.md#5-分发)和 Emscripten 目标宏。
  对照新版 LLVM 的 `WasmSystemLibrary`、`WebAssemblyRuntimeLibcallSignatures` 和库调用优化，检查真实脚本在两种模式下的最终导入。
  优化可能引入源码中没有的调用，例如整数累加可引入 `__multi3`。只放行确有需求且所有受支持模板均按相同签名提供的符号，
  并在浏览器中核对结果。复核时要对照各版 Debug 和 Release 主模块的导出及其函数类型，不能只比较符号名。
- **Binaryen 和 minicoro**：核对 ThinLTO 后的函数名与切换边界、变换后的控制函数和局部变量数量。
  改动栈布局或默认值时，同步复核 Java、插件和 C 的分配限制，以及浏览器测量脚本的布局假设和耗尽用例的校准值。

## 6. 测试分工

- `GodotWasmAbiCompileTest` 对照仓库绑定和即时生成的绑定检查 Web 与桌面布局。
  `WasmRuntimeSelectionTest` 检查运行库裁剪，`JustClangWasmCompilerTest` 和 `JustClangWasmIntegrationTest`
  覆盖链接、变换、缓存与模块检查。
- `WasmMinicoroTest` 用 Node.js 隔离验证切栈、嵌套恢复、取消和越界检查。
- `RpcPackagedJustClangIntegrationTest` 验证打包后的编译服务能独立构建 Web 模块。
  CLI 与编辑器测试共用 `editor_library_merge.json` 验证发布约定。
- `GodotWebExportIntegrationTest` 用解释执行的驱动脚本通过 `ClassDB` 实例化编译类，核对浏览器实际请求的库、同步与协程行为、
  移除最后一个 `await` 后的产物，以及错误预设和缺库。功能测试使用原始导出页；另开页面测量含引擎调用的 C 栈最低点和每次退出时的
  Asyncify 用量，
  避免只看挂起时的栈指针而漏掉已返回的深层调用。
  注入边界错误可以分别检查两种诊断，但不能替代在未经修改的 Release 导出页上实际耗尽 Asyncify 缓冲区的测试。

### 6.1 浏览器环境

Linux x86-64 的 `web-export` CI 使用 Godot 4.8 和运行器自带的 Chrome 或 Chromium，要求整类测试通过且无跳过。
环境变量与重跑命令见[测试指南](../../test_suite.md#web-export-acceptance)。

将同版官方模板原样放在 `tmp/wasm-templates/4.8.stable/` 或 `tmp/wasm-templates/4.5.2.stable/`。
`web_dlink_nothreads_debug.zip` 与 `web_dlink_nothreads_release.zip` 用于正常导出，
`web_nothreads_debug.zip` 与 `web_dlink_debug.zip` 分别验证关闭扩展支持和开启多线程时不会误选扩展。

## 7. 已知限制

- Web 没有栈保护页。切换时的边界检查不能防止此前的越界写入或陷阱，也不保证能输出诊断。
- Asyncify 会移除函数名和调试信息。变换后函数仍受浏览器的 Wasm 局部变量数和函数体大小限制，增大协程预算不能绕过这些限制。
