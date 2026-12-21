# `@icon`：编译类在 Godot 编辑器中的图标实施计划

状态：2026-12-20 已实现，自动测试和 Godot 4.5.2 视觉验收通过，独立复审通过。基线：GDCC `82c20b08`、gdparser `0.8.0`、Godot `4.5.1-stable` 源码与 ABI；未实跑 4.5.1 编辑器。Java 路径以 `src/main/java/gd/script/gdcc/` 为根，测试在 `src/test/java/gd/script/gdcc/` 下镜像对应包。

## 1. 交付目标和最短闭环

在 `res://actors/hero.gd3` 中写：

```gdscript
@icon("../art/hero.svg")
class_name Hero
extends Node
```

将可导入为 `Texture2D` 的图标放在 `res://art/hero.svg`，用 `gdcc project.godot` 编译并让编辑器加载发布的扩展。创建节点对话框的 `Hero` 条目和场景树中未附加脚本的 `Hero` 实例都应显示这张图。传 `--class-map Hero=GameHero` 时检查 `GameHero`。不要求 `@tool`，也不要求安装 GDCC 编辑器插件。

**方案：LIR 只保存显式声明，C 注册时计算同模块继承后的有效图标。** 不新增运行时索引或描述符字段。实现链路：

1. gdparser → `FrontendAnnotationCollector`：确定原始注解、参数、挂载点与恢复信息。
2. `FrontendClassSkeletonBuilder` → 顶层 `LirClassDef`：只保存本类已解析的显式路径；`FrontendAnnotationUsageAnalyzer` 负责没有 parser 首报的用法错误和缺少资源基准的警告。
3. 原地 lowering → `CCodegen` / `CGenHelper` → `entry.c.ftl`：按父类优先顺序确定各类的有效路径，在该类注册前设置 `creation_info.icon_path`。
4. Godot 按注册名保存路径，编辑器按需加载纹理。GDCC 不读取、导入、复制图标，也不承诺导出包包含它。

**不在本次范围**：未编译脚本的全局类发现、`.gd3` 文件类型图标、已附加脚本对原生类图标的覆盖、运行时图标 API、修改主题或强刷编辑器缓存。`src/editor_addon/addons/gdcc/gdcc_script.gd3:170` 的 `_get_class_icon_path()` 是插件脚本资源的默认图标；`gdcc_script_language.gd3:602` 的 `_get_global_class_name()` 仍返回空字典。不得为了图标单独启用后者，见[插件 Stage C 的成员内省约束](../editor_addon/gd3_editor_integration_implementation.md) 第 2025 行起。

## 2. 依据和实施前缺口

### 2.1 Godot 4.5.1 的公开语义与实际读取路径

- [@GDScript.xml](https://github.com/godotengine/godot/blob/4.5.1-stable/modules/gdscript/doc_classes/%40GDScript.xml#L763-L774)、[注册及脚本头解析](https://github.com/godotengine/godot/blob/4.5.1-stable/modules/gdscript/gdscript_parser.cpp#L618-L639)、[参数检查与 icon_annotation](https://github.com/godotengine/godot/blob/4.5.1-stable/modules/gdscript/gdscript_parser.cpp#L4280-L4360)：`SCRIPT` 级，先于 `class_name` 和 `extends`，恰好一个 String 字面量，不求值常量表达式。编辑器/debug 拒绝空串和重复。相对路径基准是脚本所在目录。
- [String::simplify_path](https://github.com/godotengine/godot/blob/4.5.1-stable/core/string/ustring.cpp#L4401-L4479)、[is_absolute_path](https://github.com/godotengine/godot/blob/4.5.1-stable/core/string/ustring.cpp#L4530-L4537)：这是 Godot 路径语法，不是宿主 JVM 的 `Path` 或 URI 规则。纯字符串处理，不靠文件存在性判断。
- [GDExtension 注册](https://github.com/godotengine/godot/blob/4.5.1-stable/core/extension/gdextension.cpp#L494-L502)、[描述符加载器](https://github.com/godotengine/godot/blob/4.5.1-stable/core/extension/gdextension_library_loader.cpp)：`ClassDB` 注册后，引擎同步复制非空 Godot `String` 到 `class_icon_paths[class_name]`。描述符 `[icons]` 先装载，且其中相对路径按描述符目录解释。非空注册值会覆盖同名项；未赋值不主动删除用户配置。不要同时写两条链路。
- [扩展管理器](https://github.com/godotengine/godot/blob/4.5.1-stable/core/extension/gdextension_manager.cpp#L251-L267)、[EditorData](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/editor_data.cpp#L1096-L1118)、[EditorNode](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/editor_node.cpp#L5209-L5336)：编辑器初始化汇总映射；`extension_class_get_icon` 通过 `ResourceLoader` 加载 `Texture2D`，不可用则继续走默认查找。脚本图标可优先，类图标有缓存。
- [全局脚本类查找](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/editor_data.cpp#L1016-L1036)与[脚本资源回溯](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/editor_data.cpp#L1118-L1173)可以沿父链取图标；扩展类只按当前注册名查找。若 `Hero` 有图标而 `Boss extends Hero` 未声明，单独注册 `Hero` 的路径不会让扩展类 `Boss` 自动显示它。§3.3 在生成阶段补齐同模块继承。
- [创建对话框](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/gui/create_dialog.cpp#L406)、[场景树](https://github.com/godotengine/godot/blob/4.5.1-stable/editor/scene/scene_tree_editor.cpp#L407)：分别走 `get_class_icon` 与 `get_object_icon`。两处都须验收，运行时能实例化或 `get_property_list()` 正确都不能证明图标已显示。

### 2.2 实施前仓库基线（以下行号对应基线）

- [前端注解合同](../frontend/frontend_annotation_implementation.md) §2–4 在实施前将 `@icon` 列为未支持。`frontend/sema/analyzer/FrontendAnnotationCollector.java:95-168` 已把脚本头内的 `tool`、`icon` 挂到列表 owner；注释和头部 docstring 透明，成员注解关闭头部。owner 不一定是 `SourceFile`。`FrontendClassSkeletonAnnotationTest:421-453` 只验证误挂成员时保留事实、不写属性。
- `frontend/sema/FrontendClassSkeletonBuilder.java:98-108,325-361,1547-1559` 只应用 `@tool`，已有可用性过滤；`FrontendAnnotationUsageAnalyzer.java:114-154,223-296,543-585` 已区分文件入口、普通节点和受损注解。`@icon` 缺少消费和语义兜底，不缺 AST 节点。
- `api/ModuleState.java:767-770` 生成逻辑路径 `vfs/<module>/…`。`api/AnalysisRunner.java:142` 和 `api/task/CompileTaskRunner.java:206` 解析时只传这个路径、源码和诊断管理器。编译后端虽另有 `SourceFileFacts`，但分析入口没有 `CodegenContext`，且 LIR XML 不持久化 `sourceFile`。**不能把相对路径留给 C 模板猜测。**
- `lir/LirClassDef.java:98-112` 已有类注解 map，`lir/parser/DomLirSerializer.java:43-49`、`DomLirParser.java:54-58,269-278` 已能往返直接子元素。当前前端直接构建并沿用 LIR 类壳；独立 HIR 的 `HirClass.annotations()` 与 `HirXmlLayout.writeAnnotations` 已是通用载体，不为本功能插入 HIR 转换、新字段或指令。
- `src/main/c/codegen/include_451/godot/gdextension/gdextension_interface.h:368-402` 的 `GDExtensionClassCreationInfo5` 是含 `GDExtensionConstStringPtr icon_path` 的 Info4 别名。`src/main/c/codegen/template_451/entry.c.ftl:138-176` 分开注册用户类与隐藏协程类，当前都零初始化且未填该字段。无需升级 ABI、改头文件或更换注册函数。

## 3. 行为合同

### 3.1 单一诊断归属

调研时用 `GdScriptParserFacade.parse` 对锁定版本做了独立探针。以下前四项是 parser 行为，其余是 GDCC 应遵守的约束。下游不得按消息文本猜测归属。

- `@icon("a")`、`@icon(("a"))`、`@icon(r"a\b")`，位于脚本头：无 parser 错误；括号归约后仍是 `LiteralExpression(kind="string")`。同一行后接 `class_name` 也可。
- 写在 `extends` 后、成员位置或内部类体内：`parse.annotation.invalid_level`，`AnnotationStatement/annotation.target`。在文件开头、首个内部类声明**之前**的合法脚本注解仍归文件，不归内部类。
- 零参、多参、`""`、数字、`&"a"`、常量标识符、拼接、重复：`parse.syntax.unexpected_token`，常规情形为 `annotation.target`。`@icon(1)` 后跟合法字面量也会触发第二处重复错误。
- `@icon("a"` 缺右括号：`parse.missing_closer.annotation`，`annotation.arguments`；即使 AST 留下一个完整字符串也不能发布。
- 健康投影但位置、次数、字面量或路径内容不合法：`sema.annotation_usage` ERROR，定位该注解。优先级：位置 → 重复 → 参数 → 路径，每个健康的非法实例只发一条。不得改报 unsupported、类型错误或内部异常。
- 仅当相对路径本身合法、但无可靠资源基准时，由 usage 发一条新的 `sema.icon_path_without_base` WARNING，锚定该注解。跳过本类显式图标，保留 side-table，不标记损坏、不阻断编译、不由 compile-check 升级为错误；仍适用 §3.3。绝对路径不需要基准。不得将非法参数、非法编码或原有 parser ERROR 降级。
- parser 已报错、恢复投影或手工构造的 side-table：按[诊断合同](../frontend/diagnostic_manager.md) §2.4 处理原始错误、活跃 claim、失去覆盖的兜底及无 owner 的回放。受损项不参与一般语义校验。无 source 的健康投影仍须通过完整校验。

脚本头按源码顺序处理。只有首个健康候选可尝试发布，失败也不允许用后一个健康重复项覆盖；parser 已标损的重复项不能反过来清除此前正确值。坏注解不使整个文件、兄弟声明或其他文件消失。存在 ERROR 时共享分析仍可查看其余事实，正式编译不得生成或发布新库。

### 3.2 路径来源与兼容边界

- 项目模式 `gdcc project.godot`：`GodotProjectSourceCollector` → `GdccCommand.projectSourceInputs` 提供 `res://` 形式的 `displayPath`。自动收集的 `.gd3` 与显式收集的 `.gd` 同规则。
- API / RPC / 插件上传：仅当前源快照的 `res://` 文件标签提供基准，不把它当作文件归属证明，不读取宿主文件。编辑器上传的 `/src/a/b.gd3` 和 `res://a/b.gd3` 不是同一文本。
- 文件模式、仅宿主路径的上传、无标签的直接前端调用：绝对图标路径照常可用。文件模式即使传 `--project`，现有 `displayPath` 仍是用户输入路径；该选项只控制 sidecar 资格。无 `res://` 基准的相对图标按 §3.1 警告并跳过，提示改用 `res://…`、项目模式或上传资源标签。

不得把 `/src/0000/`、`vfs/`、宿主绝对路径、工作目录、`CompileOptions.projectPath`、`bin/` 或项目根当作脚本目录。文件模式要保持原有诊断标签与 `_gdcc_get_metadata` 含义，见 [CLI 合同](../cli/cli_implementation.md)。

1. 严格检查 `LiteralExpression.kind()` 后用 `StringUtil.decodeGdStringLexeme(sourceText)` 解码原词素，不手剥引号、不对解码结果再次反转义。空串拒绝，空格是路径字符，不 `trim`。捕获解码失败并返回校验失败。
2. 保留 Godot 的绝对路径识别和 `simplify_path` 行为。`res://`、`uid://`、`user://`、绝对盘符、根路径或网络路径不拼脚本目录；协议头或根前缀与路径体分开处理。相对路径先接到有效 `res://` 源文件的父目录。标签必须有文件名，空标签、纯根、目录或含未消解的越根段不能作为基准。
3. 对路径体统一分隔符、折叠连续斜线、删除 `.`、消去可以配对的 `普通段/..`，未配对的 `..` 按引擎保留，不转成本机访问。禁止用 `Path.of("res://…")`、URL 编解码或盲目全局替换 `//`。不限定扩展名，不解析 UID，不验证资源存在或类型。绝对宿主路径不是可移植资源引用，仅保证传值，不保证可显示。
4. 先检查解码值，再判断是否有资源基准：字面量含 NUL、XML 1.0 不可表示的字符或孤立代理项时报错；若仅标签含这些字符，视为无可靠基准。最终路径不得为空。该限制是 GDCC 传输约束：`GD_STATIC_S` 用 NUL 结尾的 UTF-8 构造器，类注解直接写 XML 属性，不能静默截断或替换。合法 Unicode（含非 BMP）、空格、引号、`&` 保真。

- `res://actors/hero.gd3`，`"../art/./hero.svg"` → `res://art/hero.svg`
- `res://hero.gd3`，`r"art\hero.svg"` → `res://art/hero.svg`
- `res://a/b.gd3`，`"res://ui//角色 & 1.svg"` → `res://ui/角色 & 1.svg`
- 无脚本标签，`"uid://abc"` → `uid://abc`，是否有效由 Godot 决定
- 无脚本标签，`"art/hero.svg"` → `sema.icon_path_without_base` WARNING，编译继续，不得伪造 `res://art/hero.svg`
- 任意脚本标签，`"res://art/\u0000x.svg"` → 拒绝；若 parser 无首报，由 usage 报错

### 3.3 同模块图标继承

以实际继承关系而不是文件、词法嵌套或源码名为准。LIR 不复制祖先注解，生成 C 时每个用户类按以下顺序取值：

1. 本类显式路径优先。相对路径已在**声明者**脚本目录解析；子类不能按自身目录重新解释它。资源不存在或纹理加载失败不等于未声明，不在编译时猜测回退资源。
2. 无显式路径（包括 §3.1 警告跳过）时，使用同模块父类的有效路径，等价于最近有声明的同模块祖先。内部类不因嵌套得到外层图标，但若实际继承有图标的同模块类，按父链处理。
3. 到达引擎类或模块外边界即停止；没有有效路径则保留空指针，由引擎处理描述符和默认查找。不探测其他库，也不把描述符中的父类图标作为继承源。显式或继承得到的非空路径均优先于该注册名的 `[icons]` 配置，但不改写描述符。

例如 `Hero` 声明 A，`Boss extends Hero` 不写注解，`FinalBoss extends Boss` 声明 B，`Elite extends FinalBoss` 不写注解。只有 `Hero`、`FinalBoss` 的 LIR 有 `icon`，四个类注册值依次为 A、A、B、B。删除 B 后均为 A；再删除 A 后均不赋值。

## 4. 分步实施与阶段验收

每步先写或扩充对应测试，再完成改动。各阶段验证通过后再推进。遵循[通用规则](../common_rules.md)和[前端规则](../frontend/frontend_rules.md)，每批补丁不超过 5 个文件；先检查 IDE 问题，修改后格式化代码并复查。不改依赖、构建配置或生成头文件。

### 步骤 1：固定 parser、挂载与恢复基线

验收：三组基线 62 项通过。确认合法脚本的注解表已有 `icon`，但类壳尚无该键。

- [x] 扩充 `FrontendAnnotationParseBehaviorTest`，逐个输入断言 §3.1 的 AST、原词素、诊断 code、范围、owner 身份与 facet。覆盖注释、docstring、同行、`@tool` 前后、`@export` 关闭头部、尾随锚点和截断参数。
- [x] 在 `FrontendClassSkeletonAnnotationTest`、`FrontendAnnotationUsageAnalyzerTest` 固定误挂成员、内部类及丢弃 accessor 的恢复投影，不改 parser 或 collector 的挂载规则。先记录合法样例“有 side-table、无类 `icon`”的缺口，再用目标断言驱动步骤 3。
- **通过条件**：基线测试可区分 parser 错误和 GDCC 缺失的元数据。原有成员 retention 测试不变；组合错误逐项对照 parser 快照，不能把多条独立 ERROR 压成一条。

### 步骤 2：把脚本资源标签传到共享前端，集中求值

- [x] 给 `frontend/parse/FrontendSourceUnit` 增加可空 `scriptIconResPath` 及保留原 3、4、5 参构造方式的委托重载。增加不可变 `withScriptIconResPath` 方法，把脚本的 `res://` 标签带入同一单元，用于解析相对 `@icon` 路径；只附加上下文，不重建 AST 或 recovery，不替换 `path`。无标签默认为 `null`。
- [x] `AnalysisRunner` 和 `CompileTaskRunner` 在各自 `parseUnit` 返回后使用同一方法传入 `sourceSnapshot.displayPath()`。标签只在解析相对图标时校验，不因无关注解或任意 API 显示标签拒绝整个单元。既有诊断重映射、`sourceFileFacts`、快照隔离及 `parseFailed` 行为不变。
- [x] 在 `frontend/sema/analyzer/support/FrontendIconAnnotationSupport` 集中实现纯求值：输入参数列表和可空资源基准，返回互斥的成功路径、缺少基准或非法用法三种结果，不按消息文本分流，不写诊断或元数据。用 `record` 表达结果。通用字符串操作复用 `util/StringUtil`，Godot 路径规则抽到 `util` 包的专用静态工具，避免 skeleton/usage 各自实现。
- **通过条件**：新增 `FrontendIconAnnotationSupportTest` 表驱动覆盖 §3.2，补测不同目录同名脚本、根目录、前导 `..`、普通转义与 raw、三引号、协议与盘符、坏标签、非法编码。直接调用旧构造器仍可处理绝对路径。快照标签不进入逻辑路径，分析和编译在步骤 5 交叉验证。

验收：路径求值与 parser 诊断测试 29 项通过，覆盖标签切换、恢复节点身份与非法字符；API 两入口的交叉验证见步骤 5。

### 步骤 3：发布类注解，完成用法诊断与 LIR 往返

- [x] 在 `buildSourceClassRelationShell` 之后、`publishClassShells` 之前，由 `applyScriptAnnotations` 在一次遍历中分别处理工具标志和图标，不因缺少 `@tool` 跳过图标。遍历 `unit.ast()` 对应注解，逐项走 `isUsableAnnotation`，不可因已找到值停止标记后续受损源。只对首个健康且求值成功的候选执行 `topLevelClassDef().setAnnotation("icon", path)`。不设 `isTool`；LIR 中不把 `icon` 复制到内部类、子类或成员，有效图标的继承只在 §3.3 所述的 C 生成阶段计算。
- [x] `AnnotationUsageVisitor` 从 `sourceClassRelation.unit()` 同时取得逻辑路径与资源标签，在 `walkSourceFile` 和 `walkNode` 均接入 `validateIconUsage`。使用 `findAnnotationsByName` 过滤受损源，共用步骤 2 的求值及同一顺序规则。非法用法走 `reportInvalidUsage`；仅缺少基准走 `DiagnosticManager.warning`，不修改 skeleton。保留 `reportDamagedSource`、`reportProjectedAnnotations` 和 `handledDamagedSources`，不能绕开恢复归属。
- [x] `FrontendLoweringClassSkeletonPassTest` 验证沿用同一类壳；`DomLirSerializerTest` / `DomLirParserTest` 验证 `class_def` 直接子项 `<annotation key="icon" value="res://art/hero.svg"/>` 往返。XML 转义交给 DOM；不要断言 map 顺序。旧 XML 无此键时行为不变，后代同名键不能污染类。
- **通过条件**：顶层分别覆盖显式 `class_name`、按文件名推导、非 Node、`@tool` 共存、内部类与多文件；分别断言只有父类声明、父子各自声明时的 LIR 注解归属。有效首项加受损重复项保留首值；首项非法且第二项被 parser 标重复则无值。健康手工投影、无覆盖恢复、活跃 claim、`parseFailed`、同模块其他健康类均符合 §3.1。无重复语义报错、无 `sema.unsupported_annotation` 噪声。

验收：注解与路径 85 项、lowering 与 LIR 47 项全部通过。图标与工具标志共用一次脚本头遍历，仍检查全部受损源；XML 继续用直接子元素，无 schema 变更。

### 步骤 4：接入 C 注册并验证字符串生命周期

- [x] 在 `backend/c/gen/CCodegen.java:1260-1289` 复用 `computeInheritanceClassOrder()` 结果。单次顺序遍历生成本次渲染专用 `effectiveIconPaths`：有 `icon` 键先校验并取本类值，否则用 `getSuperName()` 查已处理父类的有效值；仅把非空结果按 `getName()` 写入。以不可变 map 传给 `entry.c.ftl` 的 `cTplCtx`。不重排类、不回写 LIR、不跨生成会话缓存。外部 LIR 若显式提供空值、非法编码或未解析的相对路径，在生成前带类名拒绝，不能退回父类掩盖损坏。
- [x] 在 `CGenHelper` 增加 `renderClassIconPath`，将传入的有效路径渲染成完整 `GD_STATIC_S(u8"…")` 表达式，字符串内容只经一次 `StringUtil.escapeCUtf8BytesLiteral`。不要回读 AST、拼接文件路径或借用 property hint。
- [x] 在 `entry.c.ftl` 的 `inheritanceOrderedClassDefs` 循环里按 `effectiveIconPaths[classDef.name]??` 条件输出，不能以本类 `hasAnnotation("icon")` 为条件。例如 `creation_info.icon_path = GD_STATIC_S(u8"res://art/hero.svg");`，位于该类 `godot_classdb_register_extension_class5` 之前。保持原有 canonical 注册名和基类优先顺序。无有效路径与隐藏协程类保留零初始化，不传 `char *`、`StringName` 或 `&GD_STATIC_S(...)`。
- [x] `include_451/gdcc/gdcc_string.h:65-86` 的宏返回 `godot_String *`，在入口翻译单元注册、按代重建；引擎在调用期间复制。不要单独销毁或新增静态全局表。维持[后端注销顺序](../../gdcc_c_backend.md)及[热重载流程](hot_reload_implementation.md)。
- **通过条件**：新增 `CCodegenClassIconTest`，仿 `CCodegenSignalRegistrationTest` 生成真实 `entry.c`，将每个注册块编译执行，验证调用时的类名、顺序与实际指针值。将 §3.3 的类按子在父前输入，断言继承、覆盖、移除、同模块边界和不相关类隔离。覆盖映射名、内部类、隐藏协程、坏 LIR，以及经 XML 重读后不依赖 `sourceFile` 仍能生成。对引号、反斜线、中文及非 BMP 验证实际 UTF-8 字节，不用被测转义函数构造期望值。用至少一个受支持的真实 C 编译器通过含图标样例。

验收：图标与信号注册 7 项通过。探针编译生成的注册语句，使用真实 ABI 结构，替换无关回调及引擎字符串构造，读取调用时的字节；覆盖 XML 往返、逆序继承、删除、隐藏类和损坏输入。完整库加载见步骤 5。

### 步骤 5：验证公开入口、发布和真实编辑器

- [x] 扩充 `ApiAnalyzeTest`、`ApiCompileClassMetadataTest`：用相同 `putFile` 快照执行分析和编译。令 VFS、宿主和 `res://` 三条路径故意不同。相对路径按资源标签解析；改标签、改图标、删除注解并重复编译，无旧值泄漏。非法输入两入口均有可定位诊断，不触发 C 编译；已有 `_gdcc_get_metadata` 字段与格式不变。
- [x] 对无基准或标签不可用的合法相对图标，断言分析、编译结果各有一条定位正确的 `sema.icon_path_without_base` WARNING，无 `sema.compile_check`，编译成功并产出库。文件模式含/不含 `--project` 均验证退出码 0、stderr 警告及修复提示。无祖先时无图标赋值；有祖先时仍继承。补入有效标签后同一源码警告消失并使用自己的图标。无基准加非法参数或 NUL 的反例仍报错。
- [x] 扩充 `GdccCommandProjectIntegrationTest` 与文件模式测试，覆盖 `--prefix` / `--class-map`、项目输入及 §3.2 的无基准路径。`GodotProjectPublisherTest` 验证现有用户 `[icons]` 不被 GDCC 管理或重写；无该节时不新增。库与描述符照常发布，资源不复制到 `bin/`。有旧成功产物时再编译非法注解，不覆盖已发布版本。
- [x] 扩充 `ProjectCompileEndToEndTest` 的真实发布夹具。至少一份 `.gd3` 使用相对路径、一份使用 `res://`，另有无图标对照；不同目录放置明显不同的有效 SVG 与 PNG。先用本次源码重建发行 JAR，避免命中同版本旧包；验证生成的注册块、发布库、编辑器扫描、资源可加载为 `Texture2D`、运行时类可实例化。不要手写 `extension_list.cfg` 掩盖发现失败。不要用 `.gd` 全局脚本同名条目充当扩展类证据。
- **通过条件**：除自动检查外，必须执行下面的编辑器验收。只检查生成 C、加载成功或资源存在不能关闭此步骤。

自动验收（2026-12-20）：API / CLI / 发布 102 项通过（含审阅后新增的原生元数据测试）（文件模式按合同输入 `.gd`，项目模式自动收集 `.gd3`）。`./gradlew jar --rerun buildZigLauncher --no-daemon --info --console=plain` 强制重打 JAR 后，真实 launcher 发布和编辑器扫描、纹理导入、运行时驱动 2 项通过，无跳过。

热重载：Godot 4.5.2 与 Zig 下 `GodotEditorHotReloadIntegrationTest` 18 项通过，无跳过。`RuntimeHrBasic` 两代使用不同的 `res://icon1.tres` / `res://icon2.tres`，实测实例存活、属性恢复和新代码执行。此结果不证明 UI 缓存刷新时机。

#### 真实编辑器验收记录

**Godot `4.5.2.stable.official.6ce3de25a`，Linux x86-64，X11，OpenGL Compatibility，TinyCC。** 实测日期 2026-12-20。经确认使用本机 4.5.2，未运行 4.5.1 编辑器。以下是测试夹具的复现步骤，`tmp/` 下的临时项目不随仓库分发。

1. 按 §1 和 §3.3 创建 `tmp/class-icon-preview`。`Hero` 使用 `../art/hero.svg`（红圆 A），`FinalBoss` 使用 `res://images/final.png`（蓝方 B），`Plain extends Node` 无注解。场景 `icons.tscn` 放置五个原生节点，无附加脚本、插件或 `[icons]`。
2. 执行 `java -jar build/libs/gdcc-0.0.4.jar --backend tcc tmp/class-icon-preview/project.godot`。在项目目录运行 `"$GODOT_BIN" --headless --editor --quit-after 600` 自动扫描和导入，再运行 `"$GODOT_BIN" --headless -s check.gd`，均退出 0。驱动确认两张纹理为 `Texture2D` 且五个节点均为对应原生类。
3. 冷启动 `"$GODOT_BIN" --display-driver x11 --rendering-method gl_compatibility --single-window --editor icons.tscn`。场景树和创建节点对话框中，`Hero` / `Boss` / `FinalBoss` / `Elite` 实测依次为 A、A、B、B，`Plain` 两处均为默认图标。
4. 第二组工程使用 `--prefix CheckX --class-map Hero=CheckXPlayer` 和单独场景 `cases.tscn`，B 改用 `res://art/alt.svg`。每轮重新发布并冷启动，在创建对话框搜索注册名，逐项和场景树核对。首轮通过对话框创建 `CheckXSwitch2` 并保存，后两轮重开同一场景。

| 检查项 | 首轮 | 删除 `FinalBoss` 声明 | 再删除 `Hero` 声明 |
| --- | --- | --- | --- |
| `CheckXPlayer` → `CheckXBoss` → `CheckXFinalBoss` → `CheckXElite` | A、A、B、B | 全为 A | 全为默认 |
| 独立的 `CheckXSwitch` 同时依次改为 A、B、删除 | A | B | 默认 |
| `CheckXManual` 显式 A、`CheckXChild` 继承，二者另配 `[icons]` 为 B | 均为 A | 均为 A | 删除 `Manual` 声明后均为 B |
| `CheckXMissing` 指向不存在的 SVG，`CheckXNonTexture` 指向普通 Resource | 两类均可用，默认图标 | 同左 | 同左 |

异常资源没有阻断发布。上述三轮编辑器的标准输出与错误流未见资源报错。

**热重载与刷新时机**：仅在额外的重载实验中使用临时编辑器按钮调用 `GDExtensionManager.reload_extension`，不干预图标查找。将 `CheckXSwitch` 从无声明改回 A，并新增返回 4 的方法。实测 `status=0 same=true native=CheckXSwitch version=4`，保存过的原实例身份未变且执行了新方法。重新打开创建对话框可见 A，已打开的场景树仍显示默认图标。移除测试按钮、保持同一发布库冷启动，场景树两个实例均显示 A。不要依赖现有 UI 即时刷新，也不要追加第二份 `[icons]`。

### 步骤 6：同步事实源和收尾

已核验：下列六份合同与对应代码注释已同步；API / RPC 没有新增必填参数，未修改插件、描述符生成逻辑、ABI 或构建配置。

- [x] 功能及对应测试落地后，再更新 [annotation 合同](../frontend/frontend_annotation_implementation.md) §2–6、[前端规则](../frontend/frontend_rules.md)、[诊断归属](../frontend/diagnostic_manager.md)、[LIR 类注解](../../gdcc_low_ir.md)、[C 注册与销毁](../../gdcc_c_backend.md) 和 [CLI 路径说明](../cli/cli_implementation.md)。本计划不提前改写事实源。
- [x] 同步 `FrontendAnnotationCollector`、`FrontendExportAnnotationSupport`、`FrontendAnnotationUsageAnalyzer`、`CGenHelper` 的相关类级 `///` 合同；只解释必要边界，如为何不传播给内部类、为何不能使用 VFS 目录。record 字段用类型上方 `@param`，不写计划编号、进度或逐行复述。核查 API/RPC 没有新增必填参数、插件默认图标与 `@tool` 行为不变。
- **通过条件**：事实源不再称 `@icon` 未支持或只产出 `tool`，明确同模块继承、描述符优先级和无基准警告；有成功、警告及失败用例、跨阶段证据、真实编辑器记录和明确的环境跳过清单。

### 独立审阅与修正

- 两位审阅者都指出注册探针不能区分 `String`、`StringName` 和裸指针。使用预览项目的真实注册块在内存替换指针表达式，旧探针对三者返回相同结果。探针现以独立模拟 `String` 对象记录构造和指针来源，先检查身份再读取内容。
- `review-expert-d` 指出损坏标签还会进入类元数据。用 Java API 上传含孤立高代理项的 `res://` 标签和 `@icon('hero.svg')`，Zig、TinyCC 都在元数据的 C 字面量处拒绝非法通用字符。仅省略不可编码的可选 `source_res_path`，保持原诊断标签、`source_path` 和有效标签的元数据不变。
- `review-expert-c` 指出 `displayPath` 不再只是显示文本。已同步 `ModuleState`、[API](../api/rpc_api_implementation.md)、[JSON-RPC](../api/json_rpc_service_implementation.md) 和插件元数据说明。未新增参数。

复验：Zig 和 TinyCC 都对相同损坏标签成功产出原生库，分析与编译各保留一条原标签警告。注册探针接受正常 `String`，两种错误替换均以退出码 3 拒绝。修复后 63 项定向测试和 2 项真实发布测试全部通过、无跳过。两位原审阅者均复审 `APPROVE`，无遗留中高风险或阻塞问题。

## 5. 验证入口与完成判据

以下是 Linux 定向命令。按改动分组执行，使用仓库包装脚本提供的 `--no-daemon --info --console=plain`；不跑 `clean build`。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendAnnotationParseBehaviorTest,FrontendClassSkeletonAnnotationTest,FrontendAnnotationUsageAnalyzerTest,FrontendIconAnnotationSupportTest
script/run-gradle-targeted-tests.sh --tests FrontendLoweringClassSkeletonPassTest,DomLirSerializerTest,DomLirParserTest
script/run-gradle-targeted-tests.sh --tests CCodegenClassIconTest,CCodegenSignalRegistrationTest,CClassMetadataSupportTest
script/run-gradle-targeted-tests.sh --tests ApiAnalyzeTest,ApiCompileClassMetadataTest,GdccCommandInputTest,GdccCommandProjectIntegrationTest,GodotProjectPublisherTest
./gradlew jar buildZigLauncher --no-daemon --info --console=plain
script/run-gradle-targeted-tests.sh --tests ProjectCompileEndToEndTest,GodotEditorHotReloadIntegrationTest
```

真实发布测试要求 Linux x86-64、当前 launcher、发行 JAR 及依赖、TinyCC bundle；引擎测试还需可用的 `GODOT_BIN`、对应编译工具链。沿用现有测试会话的导入、等待和退出策略，见[引擎集成限制](../../test_error/test_suite_engine_integration_known_limits.md)。缺工具触发 assumption 时记录跳过原因，不能记为通过。热重载回归不能替代图标实测。

**完成判据**：全模块无图标的旧输入无行为变化；LIR 往返只保留声明者的路径，C 注册逐类使用正确的有效图标；缺少资源基准只警告并跳过本类图标，非法输入不污染其他类和旧发布物；真实库可加载且两处编辑器 UI 通过。任一必要环境未验证时保留该项，不以文档、模拟编译器或单测替代。
