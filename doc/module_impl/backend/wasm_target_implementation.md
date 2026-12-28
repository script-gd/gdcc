# Web（Wasm）编译与导出

gdcc 生成 `.wasm` 扩展，不生成整个游戏。**同一项目先为桌面编辑器构建本机库，再以 `--target web-wasm32`
构建 Web 库，最后由 Godot 导出 HTML、JS、引擎、PCK 和扩展。** 使用内置 JustClang，选择单线程且支持扩展的模板。

## 1. 支持范围

| gdcc `--gde`      | 已验收的编辑器和同版本官方模板 | 构建模式          |
|-------------------|-----------------|---------------|
| `4.5.1`（默认）       | Godot 4.5.2     | Debug、Release |
| `4.8.0`（别名 `4.8`） | Godot 4.8.0     | Debug、Release |

使用单精度 Godot，支持 `await`、lambda 协程、嵌套恢复和取消。**浏览器运行只在 Linux x86_64 主机和 Chromium 147 验证过**。
不支持多线程导出、Web 热重载、Web 编辑器插件、WASI、独立 Wasm 应用或在浏览器中运行编译器。其他 32 位平台不在支持范围内。

## 2. 构建和导出

以下命令使用 Java 25、同版本的 gdcc JAR 和旁边的 `lib/`。按 **编译主机** 选择依赖包，不需要下载 Web 版 gdcc、
额外的 Emscripten SDK 或 `wasm-opt`。示例使用 Godot 4.5.2。若使用 4.8.0，请同步更改 `V`、编辑器和模板目录。已有使用 `.gd3`
的项目可以从第 2 步开始。

1. **可选：新建一个最小示例。** 在空目录中创建下列四个文件。`counter.gd3` 由 gdcc 编译；
   `driver.gd` 由 Godot 解释执行，通过 `ClassDB` 创建编译后的类。调用后先检查协程已挂起，再等下一帧显示结果。

   `project.godot`

   ```ini
   config_version=5

   [application]
   config/name="Jam#2"
   run/main_scene="res://main.tscn"

   [rendering]
   renderer/rendering_method="gl_compatibility"
   ```

   `main.tscn`

   ```ini
   [gd_scene load_steps=2 format=3]
   [ext_resource type="Script" path="res://driver.gd" id="1"]
   [node name="Main" type="Label"]
   offset_right = 800.0
   offset_bottom = 460.0
   horizontal_alignment = 1
   vertical_alignment = 1
   theme_override_font_sizes/font_size = 24
   script = ExtResource("1")
   ```

   `driver.gd`

   ```gdscript
   extends Label

   func _ready() -> void:
       var counter: Node = ClassDB.instantiate("WebCounter")
       add_child(counter)
       counter.call("run")
       if counter.get("result") != 0:
           push_error("Expected a suspended coroutine")
           return
       await get_tree().process_frame
       text = "WebCounter: " + str(counter.get("result"))
       print(text)
   ```

   `counter.gd3`

   ```gdscript
   class_name WebCounter
   extends Node

   var result: int = 0

   func run() -> void:
       var _tick: Variant = await get_tree().process_frame
       result = 42
   ```

2. **准备导出预设。** 在同一版本的 Godot 中添加名为 `Web` 的 Web 导出预设，开启 **Extensions Support**，
   关闭 **Thread Support**。这两个选项必须同时正确。使用原版 `web_dlink_nothreads_debug.zip` 和
   `web_dlink_nothreads_release.zip`。命令行示例直接引用官方 ZIP，不修改全局模板目录。

   下例使用 Bash。把路径改为绝对路径，输出目录放在项目外。已有 `export_presets.cfg` 时请在编辑器中修改相应预设，
   **不要覆盖原文件**。下列创建命令仅适用于新项目。

   ```bash
   V=4.5.1
   GODOT_BIN=/absolute/path/to/Godot_v4.5.2-stable_linux.x86_64
   JAR=/absolute/path/to/gdcc-0.0.4.jar
   P=/absolute/path/to/project
   OUT=/absolute/path/to/export
   TEMPLATES=/absolute/path/to/4.5.2.stable

   test ! -e "$P/export_presets.cfg" && cat > "$P/export_presets.cfg" <<EOF
   [preset.0]
   name="Web"
   platform="Web"
   runnable=true
   export_filter="all_resources"
   include_filter=""
   exclude_filter=""

   [preset.0.options]
   custom_template/debug="$TEMPLATES/web_dlink_nothreads_debug.zip"
   custom_template/release="$TEMPLATES/web_dlink_nothreads_release.zip"
   variant/extensions_support=true
   variant/thread_support=false
   EOF
   ```

3. **构建并导出。** 若项目未选 Auto 或 JustClang，Web 命令也要加 `--backend justclang`。
   先构建本机库，避免桌面编辑器导入时报告缺库。
   首次扫描先让编辑器运行 180 帧，再执行 `--import`，避免 4.5.2 首次发现扩展时立即退出可能出现的崩溃。
   项目发布时 Debug、Release 共用一个 Web 键，所以必须先导出 Debug，再重建并导出 Release。

   ```bash
   mkdir -p "$OUT/debug" "$OUT/release"
   java --enable-native-access=ALL-UNNAMED -jar "$JAR" --gde "$V" --backend justclang "$P/project.godot"
   java --enable-native-access=ALL-UNNAMED -jar "$JAR" --gde "$V" --target web-wasm32 --opt debug "$P/project.godot"
   "$GODOT_BIN" --headless --path "$P" --editor --quit-after 180
   "$GODOT_BIN" --headless --path "$P" --import
   "$GODOT_BIN" --headless --path "$P" --export-debug Web "$OUT/debug/index.html"
   java --enable-native-access=ALL-UNNAMED -jar "$JAR" --gde "$V" --target web-wasm32 --opt release "$P/project.godot"
   "$GODOT_BIN" --headless --path "$P" --export-release Web "$OUT/release/index.html"
   ```

   使用编辑器插件时，在 Build 菜单的 **Target Platform** 中先选 **Native** 构建一次，再选 **Web wasm32** 构建。
   后端选 Auto 或 Clang (Builtin)。构建 Web 只更新项目的 `bin/`，不替代 Godot 导出。

4. **通过 HTTP 打开游戏。** 运行以下命令，访问终端显示的 `http://127.0.0.1:<端口>/index.html`，不要用 `file://`。
   最小示例页面和控制台应出现 `WebCounter: 42`。按 Ctrl+C 停止服务；将 `release` 换成 `debug` 可检查另一个导出。

   ```bash
   python3 -u -m http.server 0 --bind 127.0.0.1 --directory "$OUT/release"
   ```

   部署整个导出目录，保留文件名，确保服务器为 `.wasm` 返回 `application/wasm`。若页面找不到类，先检查
   `.gdextension` 中的 Web 键和导出选项，再检查浏览器是否请求了正确的 `.wasm` 并返回 200。
   导出命令成功不代表选中了扩展。

## 3. 设计

### 3.1 Godot 如何加载 Web 扩展

支持扩展的 Godot Web 模板由三部分组成：Emscripten 主模块、引擎模块，以及各个扩展。扩展是独立的动态模块，与引擎共用内存和函数表，libc
等基础函数由主模块提供。

Godot 导出时按特性标签从 `.gdextension` 中挑选库，将它复制到 HTML 旁边。浏览器预先下载该文件，引擎再打开它并调用
`gdextension_entry`。

所以，生成一个合法的 `.wasm` 文件并不代表扩展可用。标签、文件名、导入符号和内存类型都必须与模板匹配，最终要以浏览器中的运行结果为准。

### 3.2 工具链

[JustClang](justclang_compiler_implementation.md) 0.2.4 提供两个 Wasm 目标。gdcc 使用 `WASM32_EMSCRIPTEN`，它能直接链接出
Godot 需要的动态模块。另一个目标 `WASM32`
面向无宿主环境，不适用。

工件自带常用 C 头文件，但不含 libc 实现和 Emscripten SDK。这对 gdcc 足够：libc 由 Godot 主模块提供，用户也不需要安装
Emscripten。`pthread`、`setjmp` 和内存映射相关的头文件不可用，本方案都不依赖它们。

Asyncify 是 Binaryen 的一种代码变换，能让 Wasm 函数中途退出，之后再回到原处继续执行。JustClang 通过 Java API 提供该变换，不需要另装
`wasm-opt`。

Web 目标自动选择 JustClang。显式选择 zig 或 TinyCC 时直接报错，不静默切换。

### 3.3 32 位绑定

[绑定生成器](godot_binding_implementation.md) 为 Web 生成 `float_32` 布局。它描述的是 32 位指针加单精度浮点，不代表所有类型都变小：
`int`、`float` 和对象 ID 仍为
64 位。

| 类型                | 桌面大小（字节） | Web 大小（字节） |
|-------------------|---------:|-----------:|
| 指针、`String`       |        8 |          4 |
| `PackedByteArray` |       16 |          8 |
| `Variant`         |       24 |         24 |
| `Vector3`         |       12 |         12 |

内置类型的尺寸和成员偏移取自 Godot 的 `extension_api.json`，由生成器写入头文件，不手工修改。API 不提供对齐值；Web
上的字节数组封装按引擎中的存储成员对齐，例如 `String` 和打包数组按指针对齐，`RID` 和 `Variant` 按 8 字节对齐。双精度和其他
32 位平台仍然拒绝编译。

### 3.4 运行库裁剪

Web 构建不包含热重载运行时：

- 入口代码不再初始化或销毁 HRX，也不生成重绑定表。
- Callable 使用现有的直接调用模式。桌面上的非编辑器进程已经在用这种模式。
- 对象析构、静态变量销毁和类注销等正常清理流程保持不变。

`minicoro.c` 和 `gdcc_coroutine.c` 只在模块含有协程时编译，包括仅 lambda 中使用 `await` 的情况。没有协程的项目因此不需要
Asyncify 变换。桌面的编译列表不变。

Web 通过编译宏关闭 [HRX](hot_reload_implementation.md) 并选择单线程运行库。共享的头文件目录对所有平台相同，不按项目改写。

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

- `_mco_jumpin` 是边界。它在协程退出后先切回调用者栈并检查边界，再调用 `stop_unwind`；在恢复前先检查边界，再调用
  `start_rewind`。Asyncify
  会识别出这种函数，不变换它，也不再向它的调用者扩展。Binaryen 的 `stop_unwind` 自身会检查缓冲区游标是否超过上限，越界时直接陷入且不打印信息，所以边界检查必须先执行。
  恢复入口的检查位于 `start_rewind` 之前，`start_unwind` 前的游标也只来自创建时的起点或经检查回退的恢复过程，不会先触发这个比较；若内存已被先前越界写坏，仍可能先触发陷阱，见
  3.6。因此对引擎来说，挂起只是一次普通的函数返回。
- 忽略引擎调用和间接调用，是因为挂起路径上没有引擎函数，间接调用也只有 `_mco_main` 调用协程函数这一处，把 `_mco_main`
  加入名单即可。
- 协程经引擎调用另一个协程时，内层协程有自己的 `mco_resume`，挂起只退回到内层的 `_mco_jumpin`。外层协程和中间的引擎函数照常继续执行。

`_mco_main`、`_mco_jumpin` 和 `_mco_jumpout` 都必须禁止内联，`_mco_main` 还要保留原名。变换时不启用
`asyncify-propagate-addlist`。

这一边界依靠生成的代码来保证：`await` 只能挂起当前协程，并且只通过直接调用到达 `mco_yield`。Asyncify
不会在运行时检查中间是否夹着引擎函数，新增挂起方式时必须保持这个条件。

**为什么需要独立的 C 栈。** Asyncify 只保存 Wasm 的调用栈和局部值。被取过地址的变量、结构体等存放在内存中的 C
栈上，不受它保护。多个协程共用一段 C 栈会互相覆盖，因此每个协程有两块内存：

| 内存           | 用途                   |    默认大小 |
|--------------|----------------------|--------:|
| C 栈          | 协程内的内存变量，以及协程调用的引擎函数 | 256 KiB |
| Asyncify 缓冲区 | 挂起时保存的调用栈和局部值        |  16 KiB |

gdcc 的 minicoro 为这两块内存分别保留 16 字节对齐的空间。两块内存与协程对象一起分配和释放，并且在协程结束前不移动，因为
`await` 的结果可能直接写入协程栈上的变量。

**栈指针的切换。** `_mco_context` 中的 `size_t saved_c_sp` 记录协程的栈指针，由 `_mco_jumpin` 负责切换。栈指针通过主模块提供的
`emscripten_stack_get_current` 和 `_emscripten_stack_restore` 读写，顺序如下：

1. 进入协程前，把调用者的栈指针存入本次调用的局部变量，再切到 `saved_c_sp`。首次进入时，它指向 C 栈顶端。
2. 协程挂起或结束并退回 `_mco_jumpin` 后，把当前栈指针存入 `saved_c_sp`，恢复调用者的栈指针，在调用者栈上检查边界与保护区，最后调用
   `stop_unwind` 结束 Asyncify 的退出过程。Binaryen 的 `stop_unwind` 会检查缓冲区游标是否超过上限，越界时直接陷入而不打印信息，因此检查必须放在它之前。
   边界检查及报告函数不调用 Asyncify 控制接口，也不会到达挂起路径，不会被变换，可以在退出状态下运行；检查通过后
   `stop_unwind` 将状态恢复为正常。

调用者的栈指针必须属于每次调用，不能放进一个共用变量。协程 A 恢复协程 B 时，B 要返回的是 A 的栈，而不是引擎的栈。

挂起位置也必须保存。如果每次恢复都回到栈顶，后续调用会覆盖挂起前的变量。这个错误在 Debug 下可能不出现，在 Release 下已经复现过。

### 3.6 协程内存设置

两块内存的大小可以按项目设置，取整数 KiB，只影响 Web。桌面仍为每个协程预留 1 MiB 虚拟地址空间。

| 内存           | 项目设置                               | CLI                       | Java API / JSON-RPC  | 默认值 | 最小值 |
|--------------|------------------------------------|---------------------------|----------------------|----:|----:|
| C 栈          | `gdcc/build/web_coro_stack_kib`    | `--web-coro-stack-kib`    | `webCoroStackKiB`    | 256 |  32 |
| Asyncify 缓冲区 | `gdcc/build/web_coro_asyncify_kib` | `--web-coro-asyncify-kib` | `webCoroAsyncifyKiB` |  16 |   1 |

- **项目模式**：先校验项目设置，不能用 CLI 绕过无效值。两项各自取值，优先级为 CLI、项目设置、默认值。
  例如项目设置为 `320/24`，命令行只传 `--web-coro-stack-kib 256`，结果是 `256/24`。
- **文件模式**：只使用 CLI 和默认值。`--project` 仍只用于生成描述文件，不读取这两项设置。
- **Java API 和 JSON-RPC**：两个字段可选，缺失或 `null` 表示默认值。旧客户端不受影响，未设置时响应的格式也不变。
- **编辑器插件**：在项目设置中注册这两项，编译 Web 目标时随请求发送。跨入口请用十进制整数，Godot 的 `ConfigFile` 和 CLI
  对十六进制写法的解释不同。

设置在编译时写入产物，修改后需要重新编译和发布。它们作为编译参数传给所有 C 文件，同时进入对象缓存的键，因此修改后不会误用旧缓存。

以下设置会被拒绝，错误信息会指出具体的设置名：

- 值不是整数，或小于最小值。
- 每个协程的总分配超出 32 位地址范围。总分配包括两块内存，以及协程对象、对齐和边界标记的开销，按目前的布局，两项之和不能超过
  4,194,302 KiB。计算时使用 64 位整数，避免溢出后误判为合法。
- 项目设置使用了按特性覆盖的写法，例如 `web_coro_stack_kib.web`。gdcc 对已有的项目设置也不支持这种写法，忽略它会让实际值与用户预期不符。

除此之外，gdcc 不会估算脚本需要多大的栈，也不会自动调整用户的值。

**栈不够用时。** 运行时在每次切换协程时检查两块内存的边界。发现越界就终止运行，并提示应调大哪项设置，例如：

```text
Web coroutine C stack exhausted (256 KiB); increase gdcc/build/web_coro_stack_kib and rebuild
```

这项检查有局限。Web 没有保护页，C 栈或 Asyncify 缓冲区越界时，可能在检查前就写坏其他内存或触发 Wasm
陷阱，不能保证打印出提示。

### 3.7 编译与链接

- Debug 使用 `-O0`，Release 使用 `-O2` 和 ThinLTO，与桌面一致。
- 链接时只主动导出 `gdextension_entry`。由主模块提供的符号列入一份白名单，既包括函数，也包括 `stderr`
  这样的数据，名单之外的未定义符号一律报错。这样，漏编运行库的问题会在编译时暴露，而不是等到浏览器加载时才出现。
- 含协程的模块在链接后做一次 Asyncify 变换。变换前的模块会导入四个 `asyncify.*`
  函数，变换后这些导入消失，模块转而导出相应的控制函数，这是正常结果。如果变换没有找到 `_mco_main`，即使工具返回成功也按失败处理。
- 链接和变换都写入临时文件，检查通过后才原子替换正式产物。在替换之前失败或取消，上一次的 `.wasm` 文件保持不变。
- 对象缓存仍只缓存单个 C 文件的编译结果，链接和变换每次都执行。

**导入白名单。** `WasmSideModule` 只接受两版模板同时提供的符号。白名单含 24 个函数：
两版官方单线程扩展模板的 Debug 和 Release 主模块 `godot.wasm` 均导出其中 23 个，
另一个是 `godot.js` 提供的 `__assert_fail`（`vppip`）。数据符号 `stderr` 单独计，加载器还提供内存、函数表及重定位全局变量。

白名单除了 C 库和 Emscripten 函数，还包括编译器运行库函数。LLVM 22 可将普通整数累加或平方和循环优化成
含 128 位乘法的公式。JustClang 0.2.4 的 Web 目标不自带 compiler-rt，这时需要从 `env` 导入 `__multi3`。
模板签名为 `(i32, i64, i64, i64, i64) -> void`：首参是结果地址，其余为两个操作数各自的低、高 64 位。

除了生成代码和运行库中的显式调用，还要考虑 [LLVM 库调用优化](https://github.com/llvm/llvm-project/blob/llvmorg-22.1.8/llvm/lib/Transforms/Utils/SimplifyLibCalls.cpp)。
例如 `fprintf`、`fputs`、`strcmp` 可能变为 `fiprintf`、`fwrite`、`memcmp`，`pow(2.0, x)` 可能变为 `exp2` 或 `ldexp`。
`bulk-memory-opt` 可以用 `memory.copy` 处理重叠复制。

升级工具链或模板时，先从对应 LLVM 版本的 [WasmSystemLibrary](https://github.com/llvm/llvm-project/blob/llvmorg-22.1.8/llvm/include/llvm/IR/RuntimeLibcalls.td)
和 [WebAssembly 运行库签名表](https://github.com/llvm/llvm-project/blob/llvmorg-22.1.8/llvm/lib/Target/WebAssembly/WebAssemblyRuntimeLibcallSignatures.cpp)
列出候选项。读四份主模块的类型、导入、函数与导出段，按名称和签名求交集。用真实 GDScript 在 Debug 与 Release
编译普通、嵌套和高次累加、除余、移位、溢出判断、向量及浮点转换用例，检查链接诊断和最终模块的导入。
仅对能触发且模板均支持的符号逐项放行，再在两版浏览器导出中核对结果。不能因模板导出了某个函数就加入，
也不能为消除链接错误而放行所有未定义符号。

替换前还要检查首段为 `dylink.0`，入口函数签名为 `(i32, i32, i32) -> i32`，内存非共享，宿主导入和变换后的控制函数符合约定。

### 3.8 发布

**特性标签。** Web 库的键要写明单线程和扩展支持，避免多线程导出误选：

- 项目模式：`web.wasm32.nothreads.web_extensions`
- 文件模式：`web.debug.wasm32.nothreads.web_extensions` 和 `web.release.wasm32.nothreads.web_extensions`

首次发布时，替换 gdcc 以前写入的 `web.wasm32` 等旧键。桌面和 Web 的条目可以共存，但须使用同一个 `--gde`
版本编译，因为一个描述文件只能声明一个最低版本。

**文件名。** Web 产物文件名中的 `#`、`?`、`%` 替换为 `_`，以 `godot.` 开头的名称加上 `gdcc_` 前缀。否则浏览器会请求错误的文件：
`Jam#2` 会变成请求 `/Jam`，`godot.demo` 会被 Godot 的加载脚本当成引擎主模块。桌面文件名、项目名和模块 ID 不变。编辑器插件使用相同规则。

项目库发布到 `bin/`，例如 `Jam_2_web_debug_wasm32-<16 位十六进制>.wasm`。`bin/gdcc.gdextension` 中的相对路径以该目录为准。
迁移时保留其他平台的规范条目和仍被引用的库。若旧 Debug、Release 两个键指向不同路径又没有规范键，先重建对应平台；
其他特性键可能遮盖受管目标、路径逃出 `bin/`、受管路径经过符号链接或同名文件内容冲突时，拒绝发布。
详见 [CLI 项目发布](../cli/cli_implementation.md#45-项目模式工作目录与-bin-发布)。

CLI 和插件可以轮流发布，不能并发。插件在首次 `await` 前冻结编译平台和 Web 预算，不修改诊断模块；
插件跨平台构建要求先发布本机库。CLI 可在构建机直接发布 Web，但仅有 Web 库会使桌面编辑器报缺库。非本机发布不主动扫描或热重载，只清理直接前代且归属明确、不再引用的库。
若保留路径无法解析，插件暂缓清理；CLI 本身不删除旧库。各平台共用 `compatibility_minimum`，
更改 Godot 版本后若仍有其他库，CLI 和插件在发布成功时提示重建；仅版本变化当次提示，并不跟踪每个库的版本。

## 4. 验证结果与维护要点

### 4.1 工具链和打包

`runtimeClasspath` 和 `gdcc-version.properties` 使用 `gd.script:justclang:0.2.4`。打包版 RPC 在隐藏 zig 后能自动编译桌面库，
也能在空 `PATH` 下编译 Web。升级时复核 [JustClang 打包与运行性能要求](justclang_compiler_implementation.md#6-验证与维护)。

通用依赖包 119,361,559 字节，按 CI 布局打出的预览包 125,657,001 字节。六个平台包的 JustClang 各只含对应宿主的原生库，
最大 33,315,994 字节（Windows x64）。两种 Linux 宿主库的最高符号版本均为 `GLIBC_2.29`、`GLIBCXX_3.4.26`，
符合 Ubuntu 20.04 的符号版本要求。

**工具链变更。** [JustClang 0.2.4](https://github.com/script-gd/justclang/compare/0.2.3...0.2.4) 默认在 Asyncify 后运行
`simplify-locals-nostructure`、`vacuum`、`reorder-locals`，无需 gdcc 另设开关。Java 和 JNI 接口不变，
仍用 LLVM 22.1.8、Binaryen 125。对含 8、64、128、256 变量场景的同一批链接产物，256 变量协程的局部声明数
（不含形参，也是模块峰值）由 0.2.3 的 Debug 93,406、Release 85,374 降至 1,557、271。直接调用打包版的 `asyncify`，
每种模式使用三个新 JVM，各运行一次，Debug 和 Release 耗时中位数分别为 1,621 和 1,547 毫秒。
核对变换后的指令，`_mco_main` 引用了 Asyncify 状态和数据全局，`_mco_jumpin` 与 `_mco_check_web_bounds` 没有。
切入前和切回后均检查边界，第二次检查仍先于 `stop_unwind`。

### 4.2 绑定

两版绑定通过 Wasm 与桌面布局探针。由完整 API 即时生成的头文件与仓库头文件均可编译，桌面 Linux x64 的大小、对齐和成员偏移保持不变。
仅有 `float_64` 表时只允许桌面编译；`float_32` 尺寸和偏移表必须成对出现。

**已知限制。** 以下两种结构体均按 Godot 登记的字段生成，不自行补字段。gdcc 目前不使用它们。

- Godot 4.5.1 注册的 `Glyph` 缺少末尾的 `span_index`。桌面端沿用原有 `RID` 字节对齐，因此 4.8 的桌面 `Glyph` 仍为 44 字节、4
  字节对齐，而引擎与 Web 绑定均为 48 字节、8 字节对齐。
- 两版 `ScriptLanguageExtensionProfilingInfo` 都漏登了末尾的 `uint64_t internal_time`，因此生成的声明为 32 字节，而引擎结构体为
  40 字节。探针检查 `call_count` 偏移，不把声明大小当作引擎记录的步长。

### 4.3 运行库选择

`WasmRuntimeSelectionTest` 用同步、具名协程和仅 lambda 含 `await` 的真实项目核对运行库选择。
移除最后一个 `await` 后必须移除协程运行库及 Asyncify，桌面仍应保留热重载与协程支持。
两版编辑器均验证了本机 → Web → Linux ARM64 → 本机的切换：非本机发布后常驻本机实例仍返回旧值，
重建本机后同一实例才返回新值。

### 4.4 协程切换

`WasmMinicoroTest` 由 JustClang 编译和变换，Node.js 加载，覆盖 Debug 和 Release（ThinLTO）：
两个协程交替挂起 32 轮，经指针更新的局部变量不被覆盖；嵌套恢复后调用者栈指针不变，Asyncify 回到正常状态。
还覆盖立即完成、取消时只清理一次、内存分配失败、200 层挂起，以及指针超限和保护区被改写时的提示与终止。
Node.js 测试不代替实际引擎导出。

### 4.5 链接与缓存

- 两版目标分别用 Debug、Release 编译 253 份脚本，分成 32 个模块，均通过 Node.js 解析和导入表检查。
  缺入口、缺任一必需运行库或引用未知外部符号时必须失败。`JustClangWasmCompilerTest` 和
  `JustClangWasmIntegrationTest` 覆盖实际编译、变换与发布前验证。
- 同一目录下轮流构建 Linux x86_64、Web 和 Linux ARM64，JustClang 对象缓存各自命中，不混用目标；
  zig 另用自己的缓存。工作目录内的 C 和原始库可被后续构建覆盖，不能作为长期保留产物。发布只取当前成功任务的库。

### 4.6 入口与编辑器

- 编译后端和预算规则见 [CLI](../cli/cli_implementation.md)、[Java API](../api/rpc_api_implementation.md)
  和 [JSON-RPC](../api/json_rpc_service_implementation.md)。显式选择 zig 或 TinyCC 的请求保留原选择，在查找工具链前失败，
  RPC 结果为 `BUILD_FAILED`。预算字段允许省略或 `null`；字符串、小数、溢出的整数不能代替合法整数。
- [编辑器插件](../editor_addon/gd3_editor_integration_implementation.md)与 CLI 共用描述文件样例，核对迁移、路径等价和冲突拒绝。
  同一项目先选择 Web 构建，再立即改回本机并修改预算，本次仍按点击时的 Web 目标和 320/24 KiB 编译。
  `EditorAddonScriptLanguageEngineTest` 还验证缺本机库时停止、服务重启后拒绝错误任务、端点切换、超时取消和部署前的身份检查。
- 只有 Web 库时，桌面编辑器扫描会报缺本机库。4.5.2 在测试驱动主动扫描后立即退出时发生过 `signal 11`；
  有本机库时未复现。首次无界面导入也可能在扩展发现后立即退出时崩溃，测试按第 2 节分两次启动，不在插件里加延时。
  Godot 4.8.0 导入时若对已实例化的 `RefCounted` 默认值发出警告，还可能报编辑器图标为空，测试改在 `@onready` 时创建。

### 4.7 在浏览器中验收

JustClang 0.2.4，Linux x86_64，Chromium 147。按第 1 节的两个版本组合运行 Debug、Release，
`GodotWebExportIntegrationTest` 两版各 4 项通过，无失败或跳过。`preserves256LocalsAcrossAwait` 单独导出，
256 个从运行时读入的值在恢复后逐个核对，四种组合均通过。

两版编辑器和页面报告的引擎版本与预期相符，页面也核对了实际构建模式。`Jam#2` 的 17 个场景（含独立用例）全部完成，
扩展导出 5 个 Asyncify 控制函数。`godot.demo` 删除最后一个 `await` 重新编译后，浏览器加载的新库不再导出这些函数。
Debug 关闭扩展支持或开启多线程均导出成功，但未复制或请求目标库，页面打印 `GDCC_NO_LIBRARY`。
两种模式删除扩展后，对应文件返回 HTTP 404，正常加载断言失败。

**峰值，单位为字节。** 每格为单个协程的 C 栈 / Asyncify 缓冲区，分别取该场景的最大值，并非同时存活的协程之和。
功能通过后才在另一页面中测量：在主模块、引擎侧模块与扩展中记录每次写栈指针后的最低值，切换时结算；
每次退出协程时读取保存的 Asyncify 游标，包括完成和取消。测量时异步编译、实例化，避免 Chromium 对主线程同步处理大模块的大小限制。
自检函数两层各占 4 KiB，返回后栈指针已复原，仍测得 8,192 字节；临时去掉采样后自检会失败。

| 场景             | 4.5.2 Debug | 4.5.2 Release | 4.8.0 Debug | 4.8.0 Release |
|----------------|------------:|--------------:|------------:|--------------:|
| 信号参数           |    1088/124 |      2416/100 |    1088/124 |      2416/100 |
| 动态信号           |    1088/184 |      1824/184 |    1088/184 |      1824/184 |
| 循环等待           |    3728/132 |      2592/116 |    3728/132 |      2592/116 |
| 递归协程           |    1136/140 |      1760/132 |    1136/140 |      1760/132 |
| 引擎信号           |    1232/124 |      2832/100 |    1232/124 |      2832/100 |
| 嵌套 lambda      |    1440/124 |      2720/108 |    1424/124 |      2704/108 |
| 信号回调重入         |    1008/124 |      1744/100 |    1008/124 |      1744/100 |
| 动态等待 lambda 协程 |    1472/132 |      2736/160 |    1456/132 |      2720/160 |
| 虚方法入口          |    1200/124 |      2480/100 |    1200/124 |      2480/100 |
| 销毁发射者取消        |    1104/184 |      1824/176 |    1104/184 |      1824/176 |
| 8 个局部变量        |    5136/124 |      4016/188 |    5136/124 |      4016/188 |
| 128 个局部变量      |   65600/124 |    28416/1148 |   65600/124 |    28416/1148 |
| 256 个局部变量      |  129984/124 |    55664/2172 |  129984/124 |    55664/2172 |
| 32 层 JSON      |    5424/124 |      5344/108 |    5376/124 |      5312/108 |
| 32 层深复制        |    3632/124 |      3248/108 |    3632/124 |      3248/108 |
| 16 个捕获组        |   33680/124 |     32752/108 |   33696/124 |     32768/108 |
| 解释脚本递归 16 层    |   30352/124 |     20848/108 |   26736/124 |     17744/108 |

这 17 个场景均符合第 5.3 节的余量要求。C 栈和 Asyncify 缓冲区的最大用量分别为 129,984 和 2,172 字节，
至少剩余默认预算的 50.42% 和 86.74%。8 个变量增到 256 个时，Debug 缓冲区用量不变，C 栈用量增加；
Release 缓冲区用量增加 1,984 字节，即每个变量 8 字节。

**耗尽提示。** 两种模式下，用上述测量页作对照，在协程退出时分别把保存的栈指针和缓冲区游标
推过边界 4 字节，不向分配区外写数据。控制台分别提示增大 `gdcc/build/web_coro_stack_kib`（256 KiB）
和 `gdcc/build/web_coro_asyncify_kib`（16 KiB）并重建。没有测试 C 栈自然溢出，原因见 3.6。

另用 113 个跨 `await` 的 64 位整数，在 Release 默认预算下测得 C 栈和缓冲区分别使用 25,920 和 1,028 字节；
把缓冲区减到 1 KiB 后直接运行原版导出页，未注入或替换任何模块。两个引擎各连续两次在挂起时提示
`gdcc/build/web_coro_asyncify_kib` 和 `1 KiB`，均未打印成功标记。

## 5. 重跑浏览器验收

### 5.1 环境与流程

CI 只验收当前开发目标 4.8.0。使用 Godot 4.8 编辑器，将同版的四个官方 ZIP 放在仓库的 `tmp/wasm-templates/4.8.stable/`。
本机需要验证 4.5.1 历史兼容性时，使用 4.5.2 编辑器和 `tmp/wasm-templates/4.5.2.stable/`。保留 ZIP，不要解压。

- `web_dlink_nothreads_debug.zip` 和 `web_dlink_nothreads_release.zip`：正常导出。
- `web_nothreads_debug.zip` 和 `web_dlink_debug.zip`：检验错误的导出设置。

将 `GODOT_BIN` 和 `GDCC_WEB_BROWSER` 分别设为编辑器和 Chromium 的绝对路径并导出环境变量。
`V` 取 `4.8.0`，本机兼容性检查取 `4.5.1`。每次更换环境都清除旧测试结果、关闭构建缓存，核对报告时间和四个方法均执行、无跳过。
普通测试在缺少环境时跳过，`GDCC_REQUIRE_WEB_TESTS=1` 则要求失败。

```bash
export GRADLE_OPTS="-Dorg.gradle.caching=false"
script/run-gradle-targeted-tests.sh -g cleanTest
GDCC_REQUIRE_WEB_TESTS=1 GDCC_TEST_GODOT_TARGET="$V" script/run-gradle-targeted-tests.sh --tests GodotWebExportIntegrationTest
```

测试按第 2 节的顺序编译、导入和导出，使用本地动态 HTTP 端口及独立浏览器配置。每次加载时通过 DevTools
新建页面，不假定端口就绪时已有可用标签页。功能验收不改模板或扩展，核对实际请求的扩展与导出表；内存测量使用另一个页面。
扫描、导入和导出都要求退出码为 0，且日志不能含 `ERROR:`。即使是错误的模板组合也应正常导出，
由页面验证没有加载扩展。预设不要省略 `include_filter` 和 `exclude_filter`，否则 Godot 4.5.2 会报缺键错误，
但仍可能生成 HTML 并返回成功。

### 5.2 功能

测试场景由解释执行的 GDScript 驱动，通过 `ClassDB` 创建编译后的类，避免误测到同名的解释脚本。

- **加载**：浏览器请求了正确的扩展文件，类注册成功。用 `Jam#2` 和 `godot.demo` 两个项目名验证文件名规则。
- **同步功能**：方法、属性、虚方法、64 位整数、非 ASCII 字符串、容器、打包数组、lambda 捕获和对象析构。
- **协程**：复用 `src/test/test_suite/unit_test` 中的 `await` 用例，覆盖信号参数、动态 `await`、循环、递归、嵌套
  lambda、信号回调重入、虚方法协程和取消。其中必须包括 `lambda_await_awaited_by_named`，它验证动态 `await`
  能真正等待另一个协程，动态信号的用例不能代替它。
- **移除协程**：删除项目中最后一个 `await` 后重新编译，产物不再包含 Asyncify。
- **错误的导出设置**：只在 Debug 下测试。分别关闭扩展支持和开启多线程，导出本身应成功，但不会选中本库。
  页面仅应报告没有匹配平台的库、找不到该动态库和扩展加载失败，并输出 `GDCC_NO_LIBRARY`。
- **扩展缺失**：从正常导出目录删除扩展，页面应报告该文件的 HTTP 404，正常加载断言必须失败。

驱动脚本在全部断言通过后输出成功标记。测试在限定时间内收到标记，并且没有意外的引擎、控制台或网络错误，才算通过。同时核对编辑器和页面中的引擎版本，确保与第
1 节一致。

### 5.3 协程内存

使用默认的 256 KiB 加 16 KiB，在四种组合下测量两块内存的最大用量，场景包括：

- 协程函数中有 8、128 和 256 个跨越 `await` 的局部变量。变量的值在运行时读入，恢复后逐个核对，避免被编译器优化掉。
- 在 `await` 前后解析 32 层嵌套的 JSON、深复制 32 层嵌套的容器并核对副本、执行带 16 个捕获组的正则匹配。
- 在协程中调用解释执行的 GDScript，并递归 16 层。
- 5.2 中的普通和嵌套协程用例。

C 栈要记录协程运行期间的最深位置，并计入引擎函数的用量。只看挂起时的栈指针，会漏掉已经返回的深层调用。Asyncify
缓冲区在每次退出协程后、下次恢复前记录，包括正常结束和取消时的最后一次退出。测量时可以给导出的临时副本加入观测代码，但功能验收必须使用未修改的官方模板。

Debug 下的局部变量可能位于 C 栈，而不进入 Asyncify 缓冲区。用 Release 的变量个数和 8 KiB 自检校准测量结果，见 4.7。

**通过标准**：每个场景中，两块内存都至少剩余 25%，即 C 栈最多使用 192 KiB，Asyncify 缓冲区最多使用 12
KiB。未达标时，记录用量、调用链和复现方法，由维护者决定如何处理。不自行修改默认值、降低标准或缩小用例。

## 6. 风险与限制

- **局部变量数量**：[V8 的上限][v8-wasm-limits]为每个 Wasm 函数 50,000 个局部变量（含形参）。超限时整个扩展都会被拒绝。
  JustClang 0.2.3 下测试脚本约从 137 个跨 `await` 变量起可能超限。JustClang 0.2.4 起默认清理临时局部变量。
  实测 8、64、128、256 个跨挂起的 64 位整数，Debug 局部声明数符合 `6n + 21`，Release 符合 `n + 15`。加一个形参外推，
  分别约在第 8,330 和 49,985 个变量时超过此上限。仅针对这个脚本的形态估算，并非可支持的规模保证；
  函数体大小和协程内存可能更早达到限制。调大协程内存不能绕过 V8 的限制。
- **内存占用**：Web 上的协程内存是实际分配的，每个协程默认约占 272 KiB，另有少量管理开销，100 个约 27
  MiB。这块内存在协程状态对象释放时才归还，因此已经结束但仍被引用的协程也会占用。桌面虽然预留得更多，但物理内存按需使用。
- **调试信息**：Asyncify 变换会移除函数名和调试信息，含协程的 Web 产物难以做源码级调试。
- **栈溢出难以诊断**：见 3.6。深层引擎调用较多的项目可能需要调大 C 栈。
- **把有类型的全局函数存入变量再调用**：桌面与 Web 共用的 `gdcc_standalone_callable_call` 直接传递 `Variant`，
  没有按函数签名转换参数和返回值。在桌面 Godot 4.5.2 上，经 `Callable` 调用 `signi(-42)` 得到 `false` 而非 `-1`，调用
  `sqrt(9.0)` 或 `str(42)` 会使引擎崩溃。直接调用这三个函数正常。参数和返回值都用 `Variant` 的函数（如 `lerp`、`print`）
  不受此问题影响。
- **引擎调用内的挂起**：如果发现某个脚本会让同一协程越过引擎栈帧挂起，当前方案不能支持。现有用例未见这种情况。
- **旧项目需要重新发布**：以前写入的 Web 标签过于宽泛，用新版重新发布后才会替换。
- **导出设置**：gdcc 编译时不读取 Godot 的导出设置，无法提前发现 Extensions Support 或 Thread Support 设错。即使导出成功，也可能没有复制扩展。

[v8-wasm-limits]: https://github.com/v8/v8/blob/e92be92d2c1537d41acb9d82bacf3c1c19e93ff9/src/wasm/wasm-limits.h#L50
