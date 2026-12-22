# 类图标 `@icon` 实现说明

> 本文档是 `@icon` 类图标在 GDCC 编译链中的长期事实源。
> 它只记录当前代码库已落地的架构与约定，不保留实施步骤、完成进度或验收流水账。
> 路径语法与诊断细则由关联的前端文档承载；修改相关代码时同步修订本文。

## 文档状态

- 状态：Implemented / Maintained
- 更新时间：2026-12-22
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/parse/FrontendSourceUnit.java`
  - `src/main/java/gd/script/gdcc/frontend/sema/FrontendClassSkeletonBuilder.java`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendAnnotationUsageAnalyzer.java`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendIconAnnotationSupport.java`
  - `src/main/java/gd/script/gdcc/util/GodotPathUtil.java`
  - `src/main/java/gd/script/gdcc/backend/c/gen/CCodegen.java`、`CGenHelper.java`
  - `src/main/c/codegen/template_451/entry.c.ftl`
- 上游对齐基线：Godot `4.5.1-stable` 源码与 ABI；编辑器界面行为在 `4.5.2` 上观察确认。
- 关联文档：
  - `doc/module_impl/frontend/frontend_annotation_implementation.md`（注解挂载、§4.3 诊断、§5.7 路径与继承细则）
  - `doc/module_impl/frontend/diagnostic_manager.md`（诊断类别归属）
  - `doc/gdcc_low_ir.md`（类注解编码）
  - `doc/gdcc_c_backend.md`（注册与字符串生命周期）
  - `doc/module_impl/cli/cli_implementation.md`、`doc/module_impl/api/rpc_api_implementation.md`（脚本资源标签的来源）

## 1. 语义与范围

```gdscript
@icon("../art/hero.svg")
class_name Hero
extends Node
```

脚本头的 `@icon` 为顶层类指定编辑器图标，作用于创建节点对话框和场景树中未附加脚本的实例。图标按最终注册名（含 `--prefix` / `--class-map`）生效。注册图标不要求 `@tool`、Node 派生或编辑器插件，但类出现在哪些界面仍按引擎自身规则决定。

GDCC 只把资源路径交给引擎，不读取、导入、复制或校验图标资源。

以下不在本功能范围内：

- 未编译脚本的全局类发现。插件的 `_get_global_class_name()` 不应仅为图标而启用，原因见[插件事实源](../editor_addon/gd3_editor_integration_implementation.md) §9 Stage C。
- `.gd3` 文件类型图标（插件的 `_get_class_icon_path()` 是另一套机制）。
- 节点附加脚本后的图标优先级（由引擎决定）。
- 运行时图标 API、修改主题或强制刷新编辑器缓存。

## 2. 决定设计的 Godot 行为

- `@icon` 是脚本级注解，只接受一个字符串字面量，相对路径以声明脚本所在目录为基准（`gdscript_parser.cpp` `icon_annotation`）。
- 扩展类图标按注册名精确查找，脚本图标则可沿脚本父链回溯（`editor_data.cpp`）。因此扩展类的图标继承必须由编译器在生成期展开。
- 注册时引擎复制非空的 `icon_path`。`.gdextension` 的 `[icons]` 先装载，注册值覆盖同名项，未赋值不影响用户配置（`gdextension.cpp`、`gdextension_manager.cpp`）。
- 纹理由编辑器按需加载并缓存，加载失败时回到默认查找。

## 3. 架构

实现链路按职责分段，每段只做自己的事：

| 环节 | 职责 |
| --- | --- |
| API / CLI 入口 | 把脚本的 `res://` 标签随 `FrontendSourceUnit` 带入前端 |
| `FrontendAnnotationCollector` | 记录注解挂载事实，不判断是否有效 |
| `FrontendClassSkeletonBuilder` | 仅向声明脚本的顶层 `LirClassDef` 写入解析后的绝对路径 |
| `FrontendAnnotationUsageAnalyzer` | parser 首报之外的用法诊断 |
| LIR | `icon` 类注解只表达本类声明 |
| `CCodegen` → `CGenHelper` / `entry.c.ftl` | 计算有效图标并在类注册时传给引擎 |

skeleton 与 usage analyzer 共用 `FrontendIconAnnotationSupport` 的求值结果，避免发布和诊断结论分叉。路径按 Godot 语法由 `GodotPathUtil` 处理，不使用宿主文件系统或 URI 规则。

该功能不引入新的 LIR 字段、HIR 节点、ABI 改动、描述符内容或公开 API 参数。

## 4. 约定

### 4.1 脚本资源基准

- 相对图标路径只能在前端解析，后端只接收绝对路径。
- 基准只来自当前源码快照的 `res://` 标签（项目模式或 API / RPC 上传）。逻辑路径、宿主路径、工作目录和项目根都不能充当脚本目录。
- 因此 `displayPath` 不只是展示文本，只改标签也可能改变编译结果。
- 缺少基准是唯一可恢复的情况：警告（`sema.icon_path_without_base`）并忽略本类声明，编译继续。其余非法用法是错误。

### 4.2 声明与继承

- LIR 只保存显式声明；有效图标在每次代码生成时推导，不回写、不缓存。
- 本类声明优先，否则沿实际继承链取最近的同模块祖先。词法嵌套不构成继承；到达模块边界或引擎类即停止，之后由引擎处理。
- 例如 `Hero` 声明 A、`Boss extends Hero`、`FinalBoss extends Boss` 声明 B、`Elite extends FinalBoss`，四个类依次注册 A、A、B、B。

### 4.3 与描述符及资源的关系

- 有效图标优先于同名 `[icons]` 项，编译器从不生成或改写该节。没有有效图标的类仍可由用户在描述符中按注册名配置。
- 图标资源由项目自行提供。缺失或类型不符不会阻断编译与加载，只表现为默认图标。

## 5. 回归测试基线

- 解析与语义：`FrontendAnnotationParseBehaviorTest`、`FrontendIconAnnotationSupportTest`、`FrontendClassSkeletonAnnotationTest`、`FrontendAnnotationUsageAnalyzerTest`
- LIR：`FrontendLoweringClassSkeletonPassTest`、`DomLirSerializerTest`、`DomLirParserTest`
- 代码生成：`CCodegenClassIconTest`（经 `ClassIconRegistrationProbe` 编译并执行注册语句）、`CClassMetadataSupportTest`
- 入口与发布：`ApiAnalyzeTest`、`ApiCompileClassMetadataTest`、`GdccCommandInputTest`、`GdccCommandProjectIntegrationTest`、`GodotProjectPublisherTest`
- 真实引擎：`ProjectCompileEndToEndTest`（发布、导入与纹理加载）

自动测试无法断言编辑器界面实际显示了图标。修改注册或路径行为时，需在编辑器中同时核对创建节点对话框和场景树。

## 6. 已知限制

- 扩展热重载不保证编辑器界面立即刷新图标，核对图标变更时以冷启动为准。不要为此追加 `[icons]` 配置。
- `uid://`、`user://` 与宿主绝对路径无需脚本资源基准，按 Godot 路径语法化简后交给引擎，可用性和可移植性不由 GDCC 保证。
- 单文件模式没有脚本资源基准（`--project` 也不提供），相对图标会被跳过。
