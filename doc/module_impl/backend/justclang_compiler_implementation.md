# JustClang 编译后端与 C 编译器选择

## 选择与可用性

`CompileOptions.effectiveCCompilerKind()` 优先采用显式值。缺失或 `null` 时，`CCompilerKind.defaultFor` 只看目标，不看宿主、优化级别或已安装工具。CLI 的 `--backend` 覆盖项目设置，编辑器的 `AUTO` 发送 `null`。底层 `CProjectInfo` 的五参数兼容构造仍显式选择 Zig。

| API / RPC | CLI | 自动选择 |
|---|---|---|
| `JUSTCLANG` | `justclang` | Linux、macOS、Windows 的 x86_64、AArch64 目标 |
| `ZIG_CC` | `zig` | 其他目标（包括 Linux RISC-V、Android、Web） |
| `TINY_CC` | `tcc` | 仅显式指定，见 [TinyCC 合同](tinycc_compiler_implementation.md) |

Windows ARM64 有宿主包，但未经运行验证，不能构建该目标的本机扩展。`server.availableCCompilerKinds` 是宿主能力探测，不保证每个目标都能链接。JustClang 探测只读模块内对应宿主的压缩资源，不解压、不加载。缺失或打开失败返回构建失败，不隐式改用另一个后端；需要时显式选择 Zig。

## 进程与构建

- `JustClangSession` 复用进程内引擎。先取得项目构建锁，再取得公平的引擎锁，等待可中断。打开失败可重试；若引擎不再允许调用，后续请求提示重启服务。正在执行的 native 调用无法抢占；取消在调用边界生效。进程内崩溃没有进程隔离。
- `JustClangCompiler` 按输入顺序逐个编译翻译单元，不用 PCH。Debug 为 `-O0` 对象文件；Release 为 `-O2 -flto=thin` 位码，LLD 的 LTO 优化级别为 2，不启用 LLD 磁盘缓存。链接前检查中断与至少 64 MiB 剩余空间，再替换旧产物。
- 未剥离时 Windows 输出 PDB，Linux 保留 `.symtab`，不提供 DWARF，源码级调试可选 Zig。`stripNativeSymbols` 用于插件分发，Windows 不生成 PDB，Linux 沿用模板剥离，macOS 使用 `-S -x`。
- `CObjectCache` 将 `.o` 与 `.bc` 存入 `<cacheRoot>/justclang-obj/`，按编译参数、目标、版本、源码路径和内容、头文件及有序 include 树区分。缓存只复用非空可读文件，原子发布。普通链接失败不删除共享输入，也不重试。仅当链接使引擎失效（`canRunAgain == false`）时才尝试删除本轮命中项，重启后重新编译。版本未知或缓存不可用不阻止构建。日志首行以 `[gdcc] clang object cache` 开头，报告命中/未命中数或停用原因。
- 上游 0.2.2 首次解压约 181 MB，独立于对象缓存。Linux 默认在 `~/.cache/justclang`；停用所有使用该目录的进程后可删除旧缓存，后续会按需重新解压。大型项目 Debug 增量耗时仍受单个大翻译单元影响。

## 分发与验证

`packageAllLibs` 保留通用包并按宿主裁剪六个包。`linux`、`macos`、`windows` 分别配 `x64`、`aarch64`；索引中使用 `arm64` 而非 `aarch64`。主 JAR 和 Class-Path 不随平台改变。裁剪保留一个宿主的 native 行和压缩库、所有目标资源、许可证及模块清单，`.xz` 使用 STORED。普通和 full 启动器包使用相应裁剪版。构建仓库本身仍需 Zig 构建 TinyCC 资源和启动器。

- `JustClangCompilerTest`、`CObjectCacheTest`：参数、失败、取消与缓存合同。
- `JustClangCompilerIntegrationTest`、`JustClangRuntimeTest`、`RpcPackagedJustClangIntegrationTest`：原生构建、运行与打包服务。
- `package-smoke`：使用 gdcc-jre 1.0.1 和平台包构建 Debug、Release 工程，经 Godot 扫描后实例化并调用编译类。另在独立工程加载同次构建的插件 ZIP，验证 `GdccRpcClient` 可实例化。Windows ARM64 仅检查包内容，不运行。
