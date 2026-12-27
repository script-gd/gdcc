# Web（Wasm）编译目标实施计划

> 目标是让 `gdcc --target web-wasm32` 编译出 Godot Web 游戏能够加载的扩展，并支持 `await`。
> 本文说明要做什么、为什么这样做，以及每一步如何验收。功能完成后，本文改写为该目标的事实源。

## 文档状态

- 状态：Planned，尚未实施。现状描述以提交 `46b05a5b` 为准。
- 工具链：[justclang](https://github.com/script-gd/justclang) `0.2.3`，工件坐标 `gd.script:justclang`。
- 关联文档：
  - [`justclang_compiler_implementation.md`](justclang_compiler_implementation.md)：JustClang 后端与编译器选择。
  - [`backend_build_system_implementation.md`](backend_build_system_implementation.md)：构建管线、构建锁与缓存。
  - [`godot_binding_implementation.md`](godot_binding_implementation.md)、[`multi_godot_target_implementation.md`](multi_godot_target_implementation.md)：绑定生成与 Godot 版本选择。
  - [`hot_reload_implementation.md`](hot_reload_implementation.md)、[`gdcc_runtime_lib.md`](../../gdcc_runtime_lib.md)、[`frontend_await_implementation.md`](../frontend/frontend_await_implementation.md)：热重载、C 运行库与 `await`。
  - [`cli_implementation.md`](../cli/cli_implementation.md)、[`rpc_api_implementation.md`](../api/rpc_api_implementation.md)、[`json_rpc_service_implementation.md`](../api/json_rpc_service_implementation.md)、[`gd3_editor_integration_implementation.md`](../editor_addon/gd3_editor_integration_implementation.md)：各入口与编辑器插件。

## 1. 目标与范围

完成后，用户可以用现有的 CLI、Java API 或 JSON-RPC 编译 Web 扩展，再由 Godot 照常导出 Web 项目。支持范围如下：

- Godot 4.5.1 和 4.8.0，单精度，Debug 和 Release。
- 单线程的 Web 导出，即开启 Extensions Support、关闭 Thread Support。
- 完整的 `await`，包括嵌套协程、lambda 协程和取消。

以下内容不在本次范围内：

- 多线程导出。
- Web 上的热重载，以及在 Web 编辑器中使用插件。
- 脱离 Godot 运行的 Wasm 程序（WASI、独立应用），以及在浏览器中运行 gdcc。
- 其他 32 位平台。

HTML、JS、引擎和 PCK 仍由 Godot 导出，gdcc 只负责扩展本身。

## 2. 现状

gdcc 已经有 `WEB_WASM32` 平台、`--target web-wasm32` 选项和相应的产物命名，但还不能生成可用的 Web 扩展。现有测试只用替身或空文件检查命名和部署，没有真正编译过 Web 产物。目前有四处障碍：

- **编译器选择**：JustClang 没有 Web 目标映射，自动选择会落到 zig，而 zig 的 Web 构建从未验证过。
- **绑定只支持 64 位**：绑定生成器只输出 `float_64` 布局，生成的头文件在 32 位目标上直接报错。Web 使用 32 位指针。
- **协程依赖桌面机制**：minicoro 固定使用汇编切换和虚拟内存分配，两者在 Web 上都不存在。
- **热重载运行时（HRX）依赖桌面机制**：它需要可执行内存页和 64 位地址布局。入口代码、Callable 和协程运行库都直接引用它，因此只从编译列表中去掉 `gdcc_hrx.c` 会留下未解析的符号。

## 3. 设计

### 3.1 Godot 如何加载 Web 扩展

支持扩展的 Godot Web 模板由三部分组成：Emscripten 主模块、引擎模块，以及各个扩展。扩展是独立的动态模块，与引擎共用内存和函数表，libc 等基础函数由主模块提供。

Godot 导出时按特性标签从 `.gdextension` 中挑选库，将它复制到 HTML 旁边。浏览器预先下载该文件，引擎再打开它并调用 `gdextension_entry`。

所以，生成一个合法的 `.wasm` 文件并不代表扩展可用。标签、文件名、导入符号和内存类型都必须与模板匹配，最终要以浏览器中的运行结果为准。

### 3.2 工具链

justclang 0.2.3 提供两个 Wasm 目标。gdcc 使用 `WASM32_EMSCRIPTEN`，它能直接链接出 Godot 需要的动态模块。另一个目标 `WASM32` 面向无宿主环境，不适用。

工件自带常用 C 头文件，但不含 libc 实现和 Emscripten SDK。这对 gdcc 足够：libc 由 Godot 主模块提供，用户也不需要安装 Emscripten。`pthread`、`setjmp` 和内存映射相关的头文件不可用，本方案都不依赖它们。

Asyncify 是 Binaryen 的一种代码变换，能让 Wasm 函数中途退出，之后再回到原处继续执行。justclang 通过 Java API 提供该变换，不需要另装 `wasm-opt`。

Web 目标改为自动选择 JustClang。显式选择 zig 或 TinyCC 时直接报错，不静默切换。

### 3.3 32 位绑定

绑定生成器为 Web 增加 `float_32` 布局。它描述的是 32 位指针加单精度浮点，不代表所有类型都变小：`int`、`float` 和对象 ID 仍为 64 位。

| 类型 | 桌面大小（字节） | Web 大小（字节） |
|---|---:|---:|
| 指针、`String` | 8 | 4 |
| `PackedByteArray` | 16 | 8 |
| `Variant` | 24 | 24 |
| `Vector3` | 12 | 12 |

尺寸和偏移都取自 Godot 的 `extension_api.json`，由生成器写入头文件，不手工修改。双精度和其他 32 位平台仍然拒绝编译。

### 3.4 运行库裁剪

Web 构建不包含热重载运行时：

- 入口代码不再初始化或销毁 HRX，也不生成重绑定表。
- Callable 使用现有的直接调用模式。桌面上的非编辑器进程已经在用这种模式。
- 对象析构、静态变量销毁和类注销等正常清理流程保持不变。

`minicoro.c` 和 `gdcc_coroutine.c` 只在模块含有协程时编译，包括仅 lambda 中使用 `await` 的情况。没有协程的项目因此不需要 Asyncify 变换。桌面的编译列表不变。

平台差异通过编译宏区分。共享的头文件目录对所有平台相同，不按项目改写。

### 3.5 协程

Web 上的协程沿用 minicoro，改用它的 Asyncify 模式（`MCO_USE_ASYNCIFY`），变换参数如下：

```text
--asyncify
--pass-arg=asyncify-ignore-imports
--pass-arg=asyncify-ignore-indirect
--pass-arg=asyncify-addlist@_mco_main
```

`await` 的编译方式不变，不需要把协程改写成状态机。

**挂起如何限制在扩展内部。** Asyncify 只变换 gdcc 生成的扩展，不改动 Godot 的模块。它的状态也属于扩展自身，不与引擎共享。每次挂起都有明确的起点和终点：

```text
引擎 → 启动或恢复入口 → mco_resume → _mco_jumpin ┃ _mco_main → 协程函数 → await 辅助函数 → mco_yield
        不参与退出和恢复                          ┃ 挂起时逐层退出，恢复时逐层重新进入
```

- `_mco_jumpin` 是边界。它在协程退出后调用 `stop_unwind`，在恢复前调用 `start_rewind`。Asyncify 会识别出这种函数，不变换它，也不再向它的调用者扩展。因此对引擎来说，挂起只是一次普通的函数返回。
- 忽略引擎调用和间接调用，是因为挂起路径上没有引擎函数，间接调用也只有 `_mco_main` 调用协程函数这一处，把 `_mco_main` 加入名单即可。
- 协程经引擎调用另一个协程时，内层协程有自己的 `mco_resume`，挂起只退回到内层的 `_mco_jumpin`。外层协程和中间的引擎函数照常继续执行。

`_mco_main`、`_mco_jumpin` 和 `_mco_jumpout` 都必须禁止内联，`_mco_main` 还要保留原名。变换时不启用 `asyncify-propagate-addlist`。

这一边界依靠生成的代码来保证：`await` 只能挂起当前协程，并且只通过直接调用到达 `mco_yield`。Asyncify 不会在运行时检查中间是否夹着引擎函数，所以新增挂起方式时必须保持这个条件。

**为什么需要独立的 C 栈。** Asyncify 只保存 Wasm 的调用栈和局部值。被取过地址的变量、结构体等存放在内存中的 C 栈上，不受它保护。多个协程共用一段 C 栈会互相覆盖，因此每个协程有两块内存：

| 内存 | 用途 | 默认大小 |
|---|---|---:|
| C 栈 | 协程内的内存变量，以及协程调用的引擎函数 | 256 KiB |
| Asyncify 缓冲区 | 挂起时保存的调用栈和局部值 | 16 KiB |

minicoro 目前把整段栈都交给 Asyncify 作缓冲区，所以要另外划分 C 栈。两块内存与协程对象一起分配和释放，并且在协程结束前不移动，因为 `await` 的结果可能直接写入协程栈上的变量。

**栈指针的切换。** 在 `_mco_context` 中增加 `size_t saved_c_sp`，由 `_mco_jumpin` 负责切换。栈指针通过主模块提供的 `emscripten_stack_get_current` 和 `_emscripten_stack_restore` 读写，顺序如下：

1. 进入协程前，把调用者的栈指针存入本次调用的局部变量，再切到 `saved_c_sp`。首次进入时，它指向 C 栈顶端。
2. 协程挂起或结束并退回 `_mco_jumpin` 后，先调用 `stop_unwind` 结束 Asyncify 的退出过程，把当前栈指针存入 `saved_c_sp`，再恢复调用者的栈指针。

调用者的栈指针必须属于每次调用，不能放进一个共用变量。协程 A 恢复协程 B 时，B 要返回的是 A 的栈，而不是引擎的栈。

挂起位置也必须保存。如果每次恢复都回到栈顶，后续调用会覆盖挂起前的变量。这个错误在 Debug 下可能不出现，在 Release 下已经复现过。

### 3.6 协程内存设置

两块内存的大小可以按项目设置，取整数 KiB，只影响 Web。桌面仍为每个协程预留 1 MiB 虚拟地址空间。

| 内存 | 项目设置 | CLI | Java API / JSON-RPC | 默认值 | 最小值 |
|---|---|---|---|---:|---:|
| C 栈 | `gdcc/build/web_coro_stack_kib` | `--web-coro-stack-kib` | `webCoroStackKiB` | 256 | 32 |
| Asyncify 缓冲区 | `gdcc/build/web_coro_asyncify_kib` | `--web-coro-asyncify-kib` | `webCoroAsyncifyKiB` | 16 | 1 |

- **项目模式**：两项各自取值，优先级为 CLI、项目设置、默认值。例如项目设置为 `320/24`，命令行只传 `--web-coro-stack-kib 256`，结果是 `256/24`。
- **文件模式**：只使用 CLI 和默认值。`--project` 仍只用于生成描述文件，不读取这两项设置。
- **Java API 和 JSON-RPC**：两个字段可选，缺失或 `null` 表示默认值。旧客户端不受影响，未设置时响应的格式也不变。
- **编辑器插件**：在项目设置中注册这两项，编译 Web 目标时随请求发送。

设置在编译时写入产物，修改后需要重新编译和发布。它们作为编译参数传给所有 C 文件，同时进入对象缓存的键，因此修改后不会误用旧缓存。运行库目前把协程栈固定为 1 MiB，需要改成在 Web 上采用传入的值。

以下设置会被拒绝，错误信息会指出具体的设置名：

- 值不是整数，或小于最小值。
- 每个协程的总分配超出 32 位地址范围。总分配包括两块内存，以及协程对象、对齐和边界标记的开销，按目前的布局，两项之和不能超过 4,194,302 KiB。计算时使用 64 位整数，避免溢出后误判为合法。
- 项目设置使用了按特性覆盖的写法，例如 `web_coro_stack_kib.web`。gdcc 对已有的项目设置也不支持这种写法，忽略它会让实际值与用户预期不符。

除此之外，gdcc 不会估算脚本需要多大的栈，也不会自动调整用户的值。

**栈不够用时。** 运行时在每次切换协程时检查两块内存的边界。发现越界就终止运行，并提示应调大哪项设置，例如：

```text
Web coroutine C stack exhausted (256 KiB); increase gdcc/build/web_coro_stack_kib and rebuild
```

这项检查有局限。Web 没有保护页，C 栈越界时可能先写坏其他内存，等到下次切换才被发现，也可能直接导致浏览器报错。用户文档需要如实说明这一点。

### 3.7 编译与链接

- Debug 使用 `-O0`，Release 使用 `-O2` 和 ThinLTO，与桌面一致。
- 链接时只主动导出 `gdextension_entry`。由主模块提供的符号列入一份白名单，既包括函数，也包括 `stderr` 这样的数据，名单之外的未定义符号一律报错。这样，漏编运行库的问题会在编译时暴露，而不是等到浏览器加载时才出现。
- 含协程的模块在链接后做一次 Asyncify 变换。变换前的模块会导入四个 `asyncify.*` 函数，变换后这些导入消失，模块转而导出相应的控制函数，这是正常结果。如果变换没有找到 `_mco_main`，即使工具返回成功也按失败处理。
- 链接和变换都写入临时文件，检查通过后才替换正式产物。在替换之前失败或取消，上一次的 `.wasm` 文件保持不变。编译任务对旧产物挂载的清理沿用现有行为。
- 对象缓存仍只缓存单个 C 文件的编译结果，链接和变换每次都执行。

### 3.8 发布

**特性标签。** Web 库的键要写明单线程和扩展支持，避免多线程导出误选：

- 项目模式：`web.wasm32.nothreads.web_extensions`
- 文件模式：`web.debug.wasm32.nothreads.web_extensions` 和 `web.release.wasm32.nothreads.web_extensions`

首次发布时，替换 gdcc 以前写入的 `web.wasm32` 等旧键。桌面和 Web 的条目可以共存，但须使用同一个 `--gde` 版本编译，因为一个描述文件只能声明一个最低版本。

**文件名。** Web 产物文件名中的 `#`、`?`、`%` 替换为 `_`，以 `godot.` 开头的名称加上 `gdcc_` 前缀。否则浏览器会请求错误的文件：`Jam#2` 会变成请求 `/Jam`，`godot.demo` 会被 Godot 的加载脚本当成引擎主模块。桌面文件名、项目名和模块 ID 不变。编辑器插件使用相同规则。

**启用时机。** 发布规则就绪之后，才让 Web 自动选择 JustClang。提前启用会让新产物带着旧标签发布，被多线程导出误选。

## 4. 实施步骤

各步按顺序进行。每步列出的新增测试都属于该步的交付内容。因缺少工具而跳过的测试要单独说明，不算通过。

代码与注释遵循 `AGENTS.md`、[通用规则](../common_rules.md)和[前端规则](../frontend/frontend_rules.md)。注释只解释不明显的原因，例如栈指针的切换顺序，并且不引用本计划或步骤编号。

### 4.1 升级 justclang

此步需要修改 `build.gradle.kts`，开始前要先得到许可。

- 将依赖改为 `gd.script:justclang:0.2.3`。
- 在 `JustClangSession` 和 `JustClangCompiler` 按平台区分的分支中加入 Wasm。Web 不能作为编译器的宿主，也不使用桌面的链接参数。
- 暂不启用 Web 目标映射。
- 新增 `JustClangWasmToolchainTest`，用真实工件编译和链接一个小型 C 模块。

验收：

- 依赖中只有新坐标，桌面编译、链接和打包没有回归。
- Debug 和 Release 都能链接出 Wasm 动态模块。缺少入口或存在未知外部符号时，链接失败。
- 通用依赖包和预览包小于 128 MiB，各平台包不超过 40 MB，Linux 仍支持 Ubuntu 20.04。

```bash
./gradlew dependencyInsight --dependency justclang --configuration runtimeClasspath --no-daemon --info --console=plain
./gradlew jar syncRuntimeLibs packageAllLibs --no-daemon --info --console=plain
script/run-gradle-targeted-tests.sh --tests JustClangWasmToolchainTest,JustClangCompilerTest,JustClangCompilerIntegrationTest,JustClangRuntimeTest,RpcPackagedJustClangIntegrationTest
```

### 4.2 生成 32 位绑定

- 修改 `GodotBindingTool`，让它为 Web 输出 `float_32` 的尺寸和偏移，并保留对双精度和其他 32 位平台的拒绝。
- 按[绑定生成说明](../../gdcc_runtime_lib.md#binding-generator-overview)重新生成 4.5.1 和 4.8.0 的 ABI 头文件。
- 核对对象指针、打包数组和原生结构体的实际对齐。发现不符时修改生成器，不手工修改头文件。
- 新增 `GodotWasmAbiCompileTest`。

验收：

- 两个版本的绑定都能编译为 Wasm，并通过类型大小和字段偏移的静态断言。
- 桌面布局不变，重复生成的结果一致。
- API 数据只含一半 `float_32` 信息时，生成器报告缺少的内容。

```bash
script/run-gradle-targeted-tests.sh --tests GodotBindingToolAbiSupportTest,GodotAbiHeaderCompileTest,GodotTargetBuildTest,FixedGodotBindingsTest,GodotWasmAbiCompileTest
```

### 4.3 移除 Web 构建中的热重载运行时

- `CCodegen` 和 `entry.c.ftl` 在 Web 目标下不生成 HRX 相关代码。
- `gdcc_callable.h` 和 `gdcc_coroutine.c` 用预处理条件去掉 HRX 引用，不依赖编译器优化来消除。
- `CProjectBuilder` 根据目标和模块是否含协程决定编译哪些运行库。判断依据是编译结果，不是源码文本或目录中的旧文件。
- 新增 `WasmRuntimeSelectionTest`。

验收：

- 无 `await`、普通 `await`、仅 lambda 含 `await` 三种情况都编译正确的文件，桌面的文件列表不变。
- Debug 产物中没有对 HRX、`mmap` 或桌面 TLS 的引用。
- Callable 和信号连接正常工作，捕获的变量只释放一次。最终模块的检查与 4.5 一起完成。

```bash
script/run-gradle-targeted-tests.sh --tests CProjectBuilderCoroutineRuntimeInputTest,CProjectBuilderSharedIncludeTest,WasmRuntimeSelectionTest,CCoroutineStateClassCodegenTest,GdccHrxRuntimeSmokeTest,CPortabilitySurfaceTest
```

### 4.4 实现 Web 协程

先加入内存设置的数据模型：

- 新增 `WebCoroutineBudget`，集中管理默认值和校验。
- `CompileOptions` 增加两个可选字段，保留原有构造函数。
- 有效值随编译请求冻结，再经 `CProjectInfo` 传给构建过程，最终决定 `GDCC_CORO_STACK_SIZE` 和 Asyncify 缓冲区在 Web 上的大小。CLI、项目设置和 RPC 在 4.6 接入。

再修改 minicoro：

- 在 `minicoro.c` 中为 Web 选择 Asyncify 模式。需要显式指定，否则 minicoro 会选用 Godot 模板不支持的 Emscripten fibers。
- 按 3.5 划分两块内存并切换栈指针，两块内存都按 16 字节对齐，按 3.6 加入边界检查。
- 新增 `WebCoroutineBudgetTest` 和 `WasmMinicoroTest`。

验收：

- 两个协程交替挂起、嵌套恢复、立即完成、多次循环和挂起时取消，在 Debug 和 Release 下结果都正确。
- 每次从 `mco_resume` 返回后，Asyncify 都已回到正常状态，调用者的栈指针保持不变，协程之间的内存不重叠。
- 外层协程经函数指针恢复内层协程，内层挂起后，外层从调用处继续执行，不会一起退出。
- 分配失败时按现有的内存不足流程处理。越界测试使用缩小的逻辑边界，不真正写坏内存。
- 内存设置接受 `32/1`，拒绝 `31/1`、`32/0`。`4194286/16` 能通过校验，`4194287/16` 会被拒绝。此项只测试计算，不实际分配。

```bash
script/run-gradle-targeted-tests.sh --tests WebCoroutineBudgetTest,CProjectInfoTest,ApiCompileOptionsTest,ApiCompileOptionsFreezeTest,ApiModuleCopyTest,WasmMinicoroTest,AwaitInsnGenTest,FrontendAwaitInsnLoweringTest,GdccCoroutineRuntimeSmokeTest,MinicoroTlsIsolationParityTest,MinicoroAsmEncodingTest
```

### 4.5 接通编译、链接与 Asyncify

此步只供内部测试使用，用户选择 Web 目标时的行为不变。

- `JustClangEngine` 增加 Asyncify 调用。`CCompiler` 增加一个带协程标记和内存设置的重载，旧的调用方式继续可用。
- `JustClangCompiler` 按 3.7 编译、链接和变换。内存设置先换算成字节数并写入编译参数，再计算缓存键。
- 整理外部符号白名单，并用两个版本的官方模板核对。gdcc 自身的符号不得列入白名单，否则会掩盖漏编的文件。
- 替换正式产物前，检查模块的入口、导入、内存类型，以及 Asyncify 是否完整。模块含有动态链接和 Asyncify 所需的其他导出属于正常情况。

验收：

- 产物只需要主模块提供的符号，使用非共享内存，没有残留的 HRX 或 Asyncify 导入。
- 变换失败、引擎失效、磁盘不足，或在替换产物前取消时，本次构建不算成功，旧的 `.wasm` 文件保持不变。
- 开启或关闭符号裁剪，产物都能通过上述检查。

```bash
script/run-gradle-targeted-tests.sh --tests JustClangWasmToolchainTest,JustClangCompilerTest,CObjectCacheTest,CProjectBuilderCompilerSelectionTest,ApiCompileOptionsTest
```

### 4.6 接入各个入口并启用

先接入内存设置：

- CLI、`GodotProjectConfig`、JSON-RPC 和编辑器插件按 3.6 读取并传递设置。
- 桌面构建不检查 Web 设置，不会因其中的错误值而失败。
- 插件目前遇到 RPC 参数错误时只显示 `Invalid params`。设置被拒绝时，改为显示服务端返回的具体原因。

再处理发布：

- `GodotProjectPublisher`、`GdextensionMetadataFile` 和插件的部署代码采用 3.8 的标签与文件名规则。
- 保留现有的冲突检查、原子发布，以及对仍被引用的库的保护。

最后启用 Web 目标映射，更新帮助文本和错误提示，并新增 `JustClangWasmIntegrationTest`。

验收：

- 各入口的默认值、优先级和错误提示符合 3.6。非法设置在编译前就被拒绝，CLI 退出码为 2，JSON-RPC 返回 `-32602`。
- 未设置新字段时，旧的 RPC 请求和响应格式不变。
- 依次用 `256/16`、`320/16`、`320/24` 编译同一项目，每次都重新编译全部 C 文件。重复 `320/24` 或回到 `256/16` 时命中缓存，产物中的实际大小与设置一致。
- 依次发布 Web、桌面、Web 后，两类条目都保留，旧 Web 键被替换。发布失败时，原描述文件不变。
- 编辑器插件重新部署桌面库后，已有的四段式 Web 键和对应的库文件仍然保留。
- 编辑器插件提交 31 KiB 的 C 栈设置时，日志显示设置名和最小值 32 KiB，并且不启动编译。
- 没有安装 zig 的环境也能编译 Web 目标。

```bash
script/run-gradle-targeted-tests.sh --tests TargetPlatformTest,JustClangCompilerTest,JustClangWasmIntegrationTest,ApiCompileOptionsTest,ApiCompilePipelineTest,ApiRecompileArtifactRefreshTest,GodotProjectInputTest,GdccCommandOptionTest,GdccCommandInputTest,GdccCommandTaskTest,GdccCommandProjectIntegrationTest,GodotProjectPublisherTest,GdextensionMetadataFileTest,RpcJsonCodecTest,JsonRpcDispatcherTest,RpcApiRoundTripHttpTest,RpcCompileHttpIntegrationTest,RpcPackagedJustClangIntegrationTest
ORG_GRADLE_PROJECT_includeEditorAddonTest=true script/run-gradle-targeted-tests.sh --tests EditorAddonScriptLanguageEngineTest.dockCompileCopiesDiagnosticsModule
```

第二条命令需要 zig 和 `GODOT_BIN`，并且必须带上开头的环境变量，否则插件测试会被排除。该测试目前只覆盖旧的 Web 键和桌面编译，需要为上面两项插件验收补充用例。

### 4.7 在浏览器中验收

按第 5 节，用真实的 Godot 导出项目并在浏览器中运行。这是判断功能是否完成的主要依据。

### 4.8 更新文档并回归桌面

- 根据实际通过的结果更新关联文档，补充内存设置、实测用量和已知限制。
- 运行桌面回归测试，并按 [JustClang 文档](justclang_compiler_implementation.md#6-验证与维护)的标准与 zig 对比运行性能。
- 修改 README、CI 或其他构建脚本前，另行取得许可。

```bash
script/run-gradle-targeted-tests.sh --tests "JustClangCompilerIntegrationTest,JustClangRuntimeTest,MinicoroTlsUnloadReclaimTest,GodotEditorHotReloadIntegrationTest.justClang*,ZigCcCompilerCrossTargetSmokeTest"
```

## 5. 浏览器验收

新增 `GodotWebExportIntegrationTest`，覆盖 Godot 4.5.1、4.8.0 与 Debug、Release 的四种组合。四种组合都必须实际运行。

### 5.1 环境与流程

每个 Godot 版本需要对应的编辑器和以下官方模板：

- `web_dlink_nothreads_debug.zip` 和 `web_dlink_nothreads_release.zip`：用于正常导出。
- `web_nothreads_debug.zip` 和 `web_dlink_debug.zip`：用于验证错误的导出设置。

测试从 `GODOT_BIN` 和 `GDCC_WEB_BROWSER` 读取编辑器和 Chromium 的路径。平时缺少环境时跳过测试，设置 `GDCC_REQUIRE_WEB_TESTS=1` 后则视为失败。

自动化测试执行的流程如下。`V` 是 Godot 版本，`P` 是测试项目，`OUT` 是项目外的输出目录。先编译一次本机库，是为了让编辑器导入项目时能找到扩展。

```bash
gdcc --gde "$V" --backend justclang "$P/project.godot"
gdcc --gde "$V" --target web-wasm32 --opt debug "$P/project.godot"
"$GODOT_BIN" --headless --path "$P" --import
"$GODOT_BIN" --headless --path "$P" --export-debug Web "$OUT/index.html"
gdcc --gde "$V" --target web-wasm32 --opt release "$P/project.godot"
"$GODOT_BIN" --headless --path "$P" --export-release Web "$OUT/release.html"
```

每次导出后立即通过本地 HTTP 服务在浏览器中运行。

Gradle 不会察觉引擎或浏览器的变化，可能直接沿用上次的测试结果。每次更换环境后都要先清除测试结果。本机如果启用了 Gradle 构建缓存，也要先关闭。下面的脚本会隐藏 `UP-TO-DATE` 和 `FROM-CACHE` 提示，因此要确认测试报告由本次运行生成，否则不算通过。清除和重新测试的命令如下：

```bash
script/run-gradle-targeted-tests.sh -g cleanTest
GDCC_REQUIRE_WEB_TESTS=1 GDCC_TEST_GODOT_TARGET="$V" script/run-gradle-targeted-tests.sh --tests GodotWebExportIntegrationTest
```

### 5.2 功能

测试场景由解释执行的 GDScript 驱动，通过 `ClassDB` 创建编译后的类，避免误测到同名的解释脚本。

- **加载**：浏览器请求了正确的扩展文件，类注册成功。用 `Jam#2` 和 `godot.demo` 两个项目名验证文件名规则。
- **同步功能**：方法、属性、虚方法、64 位整数、非 ASCII 字符串、容器、打包数组、lambda 捕获和对象析构。
- **协程**：复用 `src/test/test_suite/unit_test` 中的 `await` 用例，覆盖信号参数、动态 `await`、循环、递归、嵌套 lambda、信号回调重入、虚方法协程和取消。其中必须包括 `lambda_await_awaited_by_named`，它验证动态 `await` 能真正等待另一个协程，动态信号的用例不能代替它。
- **移除协程**：删除项目中最后一个 `await` 后重新编译，产物不再包含 Asyncify。
- **错误的导出设置**：只在 Debug 下测试。分别关闭扩展支持和开启多线程，导出本身应成功，但不会选中本库。缺少模板导致的导出失败不算通过。
- **扩展缺失**：从导出目录删除扩展后，测试必须失败，以证明测试能发现加载问题。

驱动脚本在全部断言通过后输出成功标记。测试在限定时间内收到标记，并且没有意外的引擎、控制台或网络错误，才算通过。同时核对编辑器和页面中的引擎版本，确保与目标一致。

### 5.3 协程内存

使用默认的 256 KiB 加 16 KiB，在四种组合下测量两块内存的最大用量，场景包括：

- 协程函数中有 8、128 和 256 个跨越 `await` 的局部变量。变量的值在运行时读入，恢复后逐个核对，避免被编译器优化掉。
- 在 `await` 前后解析 32 层嵌套的 JSON、深复制 32 层嵌套的容器并核对副本、执行带 16 个捕获组的正则匹配。
- 在协程中调用解释执行的 GDScript，并递归 16 层。
- 5.2 中的普通和嵌套协程用例。

C 栈要记录协程运行期间的最深位置，并计入引擎函数的用量。只看挂起时的栈指针，会漏掉已经返回的深层调用。Asyncify 缓冲区在每次退出协程后、下次恢复前记录，包括正常结束和取消时的最后一次退出。测量时可以给导出的临时副本加入观测代码，但功能验收必须使用未修改的官方模板。

Debug 下的局部变量可能位于 C 栈，而不进入 Asyncify 缓冲区。如果大函数用例没有让缓冲区用量明显增加，要另写测试确认测量有效。

**通过标准**：每个场景中，两块内存都至少剩余 25%，即 C 栈最多使用 192 KiB，Asyncify 缓冲区最多使用 12 KiB。未达标时，记录用量、调用链和复现方法，由维护者决定如何处理。不自行修改默认值、降低标准或缩小用例。

## 6. 风险与限制

- **内存占用**：Web 上的协程内存是实际分配的，每个协程默认约占 272 KiB，另有少量管理开销，100 个约 27 MiB。这块内存在协程状态对象释放时才归还，因此已经结束但仍被引用的协程也会占用。桌面虽然预留得更多，但物理内存按需使用。
- **调试信息**：Asyncify 变换会移除函数名和调试信息，含协程的 Web 产物难以做源码级调试。
- **栈溢出难以诊断**：见 3.6。深层引擎调用较多的项目可能需要调大 C 栈。
- **引擎调用内的挂起**：如果发现某个脚本会让同一协程越过引擎栈帧挂起，本方案无法支持。目前的代码和用例中没有这种情况。一旦出现，保留复现脚本并先讨论方案，不直接改动协程架构。
- **旧项目需要重新发布**：以前写入的 Web 标签过于宽泛，用新版重新发布后才会替换。
- **导出设置**：gdcc 编译时不读取 Godot 的导出设置，无法提前发现 Extensions Support 或 Thread Support 设错。用户文档需要写明正确的设置。
- **测试占用磁盘**：各版本依次测试，复用已安装的模板，每种组合完成后删除其导出文件。临时文件集中放在本次测试自建的 `tmp/wasm-*` 目录，只清理自己创建的内容。预计新增占用超过 5 GB 时先确认。

## 7. 已验证与待验证

已验证：

- justclang 0.2.3 能在 Debug 和 Release 下编译、链接 Godot 所需的动态模块，并通过 Java API 完成 Asyncify 变换。
- 使用 3.5 的协程方案，最小 gdcc 插件曾在浏览器中成功运行，原示例未保留。
- 独立的 C 测试程序在 Godot 4.5.1 和 4.8 的官方 Debug 模板中通过了协程交替挂起和嵌套恢复，包括 `-O0` 和 `-O2` ThinLTO 两种编译方式。
- 临时提供 `float_32` 尺寸后，两个版本的绑定都能编译为 Wasm。

待实施时验证：

- 完整的 gdcc 项目从编译、导出到浏览器运行的全过程，以及官方 Release 模板。
- 正式的 minicoro 修改和完整的外部符号白名单。
- 默认的 256 KiB 和 16 KiB 是否足够。上述 C 测试程序使用的是两块各 64 KiB 的内存。
- 升级后的发布包大小。
