# Frontend Annotation 实现约定

> 本文档作为 GDScript annotation（`@tool`、`@icon` 与 `@export*` 家族）在 frontend、LIR 与 backend 之间的长期事实源，定义当前支持面、attachment 合同、diagnostic owner、metadata 编码、backend 渲染与已知边界。合同变化时直接改写当前状态。

## 文档状态

- 状态：事实源维护中
- 更新时间：2026-12-20
- 适用范围：
    - `src/main/java/gd/script/gdcc/frontend/`（parse、sema、analyzer）
    - `src/main/java/gd/script/gdcc/lir/`（`LirClassDef` / `LirPropertyDef`、XML 序列化）
    - `src/main/java/gd/script/gdcc/backend/c/` 与 `src/main/c/codegen/`（property metadata、virtual dispatch）
- 关联文档：
    - `frontend_rules.md`
    - `diagnostic_manager.md`
    - `frontend_type_check_analyzer_implementation.md`（`@onready` 合同不在本文档重复）
    - `frontend_static_var_implementation.md`
    - `doc/gdcc_low_ir.md`
    - `doc/gdcc_c_backend.md`

---

## 1. 维护合同

- 本文档覆盖 annotation 的 attachment、skeleton/LIR 承载、usage 校验与 backend 渲染合同；通用的 phase owner 划分、恢复约定与诊断 category 规范以 `frontend_rules.md` 与 `diagnostic_manager.md` 为准。
- 合同变化时必须同步：本文档、`FrontendAnnotationCollector` / `FrontendExportAnnotationSupport` / `FrontendAnnotationUsageAnalyzer` / `CGenHelper` 的类级 `///` 注释，以及 §6 的测试锚点。
- Godot 行为基线固定为 `4.5.1-stable`（与 `template_451` / `include_451` 对齐）；新版本 Godot 的注解行为（如 `@export_multiline` 的 hint 参数）不得提前引入。

## 2. 当前支持面

- `@tool`：script 级标记（Godot `AnnotationInfo::SCRIPT` 对齐），贯通 parse → skeleton → LIR → backend 帧循环 gate。
- `@icon`：脚本头声明顶层类图标。无需 `@tool`，不要求 Node 派生，不改变 `.gd3` 文件类型图标。
- `@export` 家族：`export`、`export_range`、`export_enum`、`export_flags`、`export_flags_2d_render/2d_physics/2d_navigation/3d_render/3d_physics/3d_navigation/avoidance`、`export_file`、`export_file_path`、`export_dir`、`export_global_file`、`export_global_dir`、`export_multiline`、`export_placeholder`、`export_exp_easing`、`export_color_no_alpha`、`export_node_path`。
- 脚本 enum 裸 `@export`：声明类型命中 `GDCC_ENUM` type-meta 的 property 由 skeleton 生成 `capitalize(成员名):值` hint_string（§3.2 / §5.2），backend 渲染 `PROPERTY_HINT_ENUM`。
- 当前不支持（保留 side-table 事实并走既有边界）：
    - `@export_category` / `@export_group` / `@export_subgroup`：需要 LIR 表达分组条目与 property 的相对顺序并接入 ClassDB group 注册 API，属较大变更。
    - `@export_storage`、`@export_custom`、`@export_tool_button`：依赖 usage flag 自由组合 / Callable property / `@tool` 完整编辑器语义。
    - `@rpc` lowering、函数参数 / setter/getter / match pattern 上的注解（gdparser AST 当前不承载这些挂载点）。
    - `@warning_ignore_start` / `@warning_ignore_restore`：collector 直接忽略；其余 `@warning_ignore` 按未知注解 retention。

## 3. 架构与集成位置

### 3.1 Parser 与 attachment

- 纯 Java parser 把正常注解解析为独立 `AnnotationStatement`，参数保留为 AST
  `Expression`；同行与前一行写法在 AST 层同构。`LiteralExpression` 保留字面量种类与源词素，
  负数是一元表达式 `UnaryExpression`。源码注解位置、参数与重复使用等语法约束可以由 parser 首报，
  不因 AST 仍保留注解而改归 Sema。
- `FrontendAnnotationCollector` 把注解写入共享 `annotationsByAst()` side-table，挂载规则（Godot `parse_program` 对齐）：
    - 每个 statement list 维护 owner preamble：preamble 开放时 script-scoped 注解（`tool` / `icon`）挂到 list owner（顶层为 `SourceFile`，inner class 为 `ClassDeclaration`）。
    - member-target 注解（export 家族、`onready`、`rpc`）挂到紧随的 statement，并立即关闭 preamble——`@export` 之后再写 `@tool` 属于非法 placement。
    - 其余注解（`abstract`、`warning_ignore`、未知注解）挂到紧随的 statement，但不关闭 preamble——`@abstract` / `@warning_ignore` 之后的 `@tool` 仍合法。
    - `CommentStatement` 与 preamble 开放期内的字符串字面量 `ExpressionStatement`（docstring，任意 statement list 的前导位置均生效，含 class body；preamble 关闭后的字符串表达式是普通 statement）是透明 trivia：不触发 flush、不关闭 preamble。
    - list 末尾仍 pending 的注解：preamble 开放且为 script-scoped（`tool` / `icon`）→ 挂到 list owner（合法顶层 `@tool` 的路径之一）；否则锚定到其自身 `AnnotationStatement`，作为 placement 诊断的稳定锚点，skeleton 不会当成 member 注解消费。同批中 member-target 注解会在 list-end flush 内关闭 preamble（`@export` 之后且无后续 statement 的 `@tool` 因此自锚定并报错）。
- 被丢弃的属性访问器套件可把注解保留在 `VariableDeclaration.recoveryAnnotations()` 中。这些恢复投影不参加正常的 statement-list 挂载，不发布 metadata；它们被标记为跳过，但 usage analyzer 可专门读取以处理诊断归属（§4.3）。
- skeleton build 先运行 collector 再创建 class shell，shell 创建时注解事实已可读。

### 3.2 Skeleton 与 LIR

- `@tool`：只有未受损、挂在顶层 `SourceFile` 上的零参 `tool` 才被消费为 script 级 flag。该
  `SourceFile` 的顶层与全部 inner `LirClassDef` 都 `setTool(true)`（Godot 对每个编译出的 class 都
  复制 `parser->is_tool()`），仅顶层额外 `setAnnotation("tool", "")`。带阻断恢复的注解（包括参数
  列表恢复为空的截断 `@tool(`）不参与元数据发布。
- `@icon`：按源码顺序，仅顶层 `SourceFile` 的首个健康候选可发布；失败也不允许后项替换。
  后续损坏项仍标记跳过，不能清除已有值。内部类不因词法嵌套获得该声明。路径合同见 §5.7。
- property 注解经 `applyPropertyAnnotations` 分流：
    - `export` / `onready` / 已支持的 export 家族且参数 well-formed → 写入 `LirPropertyDef.getAnnotations()`（value 编码见 §5.2）。
    - parser 已标出受损、或已支持家族但参数校验失败 → 不写 metadata、不由 skeleton 发参数诊断；
      诊断由 parser 首报或 usage analyzer 保底。
    - `tool` / `icon` 即使挂在 member 或尾随锚点上也只 retention，不发 `sema.unsupported_annotation`。
    - 其余 property 注解 → `sema.unsupported_annotation` error + retention。
- 脚本 enum hint_string 由 `applyScriptEnumExportHint` 在 skeleton 生成（枚举预 pass 已发布 `GDCC_ENUM` type-meta，lowering 阶段声明类型已擦除为 `int`、无从再生成）：仅当 property 携带裸 `export`（无任何 `export_*` variant key）且声明类型经 source-facing type-meta 查找命中 `GDCC_ENUM` 时，按声明顺序输出 `StringUtil.capitalize(成员名):求值整数` 逗号串覆写 `"export"` value；求值失败的枚举无 type-meta → Variant 回退，不生成 hint。
- LIR 承载：`LirClassDef.isTool` 与 class/property `<annotation key value/>` 经 `DomLirSerializer` / `DomLirParser` roundtrip；class 级 annotation 读回只取 `class_def` 的直接子元素（不会混入后代 property/function 注解）。

### 3.3 Annotation-usage phase

- `FrontendAnnotationUsageAnalyzer` 位于 var-type-post 之后、virtual override 之前（`FrontendSemanticAnalyzer` 主链路），只发诊断、不改写 metadata，可消费 `expressionTypes()` 等 typed facts。
- 校验范围：`@tool` placement（仅顶层 `SourceFile`）与零参；export 家族的 placement / static / 参数 / 类型兼容 / Object 家族规则（§5.3）；`@onready` 合同见 `frontend_type_check_analyzer_implementation.md`。
- `@icon` 的位置、重复、字面量和路径依次检查，每个健康非法实例只报首个问题（§4.3）。无 source 的健康投影遵守同样规则。
- 健康 side-table 投影照常校验 placement、参数和类型。受损源码注解不重复执行这些校验：
  `FrontendAnnotationUsageAnalyzer` 对原 `AnnotationStatement` 核验相关恢复项的活跃错误覆盖，
  按 §4.3 保留首报或给出保底。源码损坏不得连带撤回此前有效的 `@tool` 元数据。

### 3.4 Backend 消费

- `CGenHelper.renderPropertyMetadata` 是 property outward metadata 的唯一入口：annotation 驱动的 hint/hint_string/usage（§5.5）。
- `entry.c.ftl` 的 property 注册经 `gdcc_bind_property_full(...)` 传递 `propertyMetadata.classNameExpr`（不再是 owner 类名）。
- `@tool` 帧循环 gate 生成在 per-class `call_virtual_with_data` 的 `_process` / `_physics_process` 分派分支内（§5.6）。
- `CCodegen` 按同模块继承关系为每个注册名计算有效图标。`entry.c.ftl` 在注册用户类前设置 `creation_info.icon_path`，不写 `.gdextension` 的 `[icons]`。

## 4. 输入输出与 diagnostic owner

### 4.1 输入事实

- `annotationsByAst()`（collector 发布的 attachment 事实）
- `FrontendSourceUnit.scriptIconResPath()`：当前脚本可选的 `res://` 文件标签，用其所在目录解析相对 `@icon` 路径，不是图标路径，不替换诊断或类名推导使用的逻辑路径。
- skeleton 发布的 `LirClassDef` / `LirPropertyDef`（含声明类型与 annotations）
- `expressionTypes()`（Variant property 的 initializer 回退判定）
- `scopesByAst()`（class property 与 local var 的 `ClassScope` / `BlockScope` 区分）
- `ClassRegistry`（Resource/Node 派生判定）

### 4.2 输出事实

- class 级 `isTool` 与 class annotation；property annotation metadata（key → hint_string）
- `sema.annotation_usage` / `sema.unsupported_annotation` 错误及 `sema.icon_path_without_base` 警告
- backend property metadata（hint、hint_string、usage、class_name）与帧循环 gate 代码

### 4.3 Diagnostic owner

- `sema.unsupported_annotation`：annotation 已识别但 frontend 尚未支持（skeleton 持有）。
- **源码首报**：例如内层或成员位置的 `@tool` 由 parser 发 `DiagnosticCodes.ANNOTATION_INVALID_LEVEL`；
  预导区的 `@tool(1)` 报 `DiagnosticCodes.SYNTAX_UNEXPECTED_TOKEN`。词法坏转义由 parser 发
  `parse.lexical.error`。保留原始严重度、代码、消息与范围，不把这些错误转写成统一的 Sema 类别。
- `sema.annotation_usage` 由 `FrontendAnnotationUsageAnalyzer` 持有：检查未被 parser 覆盖的 placement /
  staticness / 参数 / 类型边界（含手工 AST），也为空 manager 中未覆盖的受损注解补一条
  `Invalid @<name> syntax` 并认领相关恢复项。当前 manager 已有原错误或活跃 claim 时不再补发。
- `@icon` 位置、重复、空串、参数形态及截断优先保留 parser 首报。只有相对路径合法但没有可信脚本目录时，
  usage analyzer 在注解处发 `sema.icon_path_without_base` WARNING；不标记损坏，不阻断编译，也不升级成 `sema.compile_check`。
- 下表是 Sema 规则的消息模板（锚定注解 range），不是 parser 首报文案：

| 规则 | 消息模板 |
| --- | --- |
| export 家族挂在非 class-property | `@<name> can only be used on class properties declared with 'var'` |
| export 家族 × static property | `@<name> cannot be used on static property '<prop>'` |
| 参数个数 / 字面量 / 类型不符 | `@<name> argument <i> ...` 或 `expects ...`（由 `FrontendExportAnnotationSupport` 给出原因） |
| property 类型不兼容 | `@<name> can only be used on properties of type <types>, but '<prop>' is <type>` |
| 裸 `@export` 无法定型 | `@export requires a determinable property type, but '<prop>' has neither a type annotation nor an inferable initializer` |
| 裸 `@export` 非可导出 Object 家族 | `@export can only export built-in, Resource, Node, or enum types, but '<prop>' is <type>` |
| 裸 `@export` Node 类型但 owner 非 Node 派生 | `@export of Node type is only supported in Node-derived classes, but '<prop>' is declared in '<owner>'` |
| `@tool` 非顶层挂载 | `@tool can only be used at the top of the script, before "extends" and "class_name"` |
| `@tool` 带参数 | `@tool does not accept any arguments` |
| `@icon` 非顶层或重复 | `@icon can only be used at the top of the script, ...` / `@icon can only be used once per script` |
| `@icon` 参数或传输非法 | `@icon requires ...`（`FrontendIconAnnotationSupport` 给出具体原因） |

### 4.4 Compile gate 边界

- compile-only gate 不做注解扫描。已有阻断语义错误与未覆盖解析恢复按
  [DiagnosticManager](diagnostic_manager.md) 的合同重放，`hasErrors()` 阻断 lowering/backend，
  不再包装成 `sema.compile_check`。同一文件和范围内消息不同的两条错误仍是两条。

## 5. 当前冻结合同

### 5.1 Export 参数求值合同

- 参数解析、校验与 hint_string 编码的唯一实现是 `FrontendExportAnnotationSupport`（skeleton 映射与 usage 校验共用，三态结果 `Supported` / `Malformed` / `NotExportFamily`）。
- 只接受字面量参数：`int` / `float` / `String` 字面量与数值前的 unary `+` / `-`；常量引用、枚举成员、运算表达式一律 `sema.annotation_usage`（Godot 接受任意常量表达式，此为刻意收窄，§7）。
- arity 合同（Godot 4.5.1 注册签名）：`export_range` ≥2 个数值参数 + 可选第 3 个数值 + 其后 0..N 个字符串；`export_enum` / `export_flags` ≥1 个字符串；`export_file` / `export_file_path` / `export_global_file` / `export_node_path` / `export_exp_easing` 0..N 个字符串；`export` / `export_multiline` / `export_dir` / `export_global_dir` / `export_color_no_alpha` / layer flags 恰好 0 个；`export_placeholder` 恰好 1 个。
- 列表型 hint_string 的字符串参数（enum / flags / node_path / file filter / range extra hints / exp_easing hints）不得包含 `,`；非 `export_placeholder` 的字符串参数不得为空串。
- 字符串解码统一走 `StringUtil.decodeGdStringLexeme(...)`：覆盖 `"..."` / `'...'` / 三引号 / raw（`r` 前缀）各形式；转义集为 Godot 4.5.1 全集（`\a \b \f \n \r \t \v \' \" \\ \u \U`），`\u` 恰好 4 位 hex、`\U` 恰好 6 位 hex；raw 形式仅对 `\<quote>` 与 `\\` 保留反斜杠。解码失败转为 `Malformed`，不作为异常穿越 analyzer。
- 数值编码采用最短无损格式（`1.0` → `1`）；hint_string 只 join **显式写出的参数**（Godot 的 `resolve_annotation` 不填充默认值）：`@export_range(0, 100)` 编码为 `"0,100"`；extra hints 必须从第 4 个参数开始。
- 有符号最小 64 位整数允许由一元 `-` 直接消费其幅值：`@export_range(-9223372036854775808, 0)`
  和十六进制等价形式 `@export_range(-0x8000000000000000, 0)` 都编码为 `"-9223372036854775808,0"`。
  裸 `9223372036854775808`、`+9223372036854775808` 与 `-9223372036854775809` 仍是非法数值参数，
  不转浮点、不扩展常量表达式支持面。

### 5.2 LIR annotation value 编码合同

`LirClassDef.annotations` 只记录本类声明：`tool` 值为空串，`icon` 值为已解码的绝对路径原文，例如 `res://art/hero.svg`。未声明或没有基准时省略 `icon`，不是空串。

`LirPropertyDef.annotations` 为 `Map<String, String>`，value 固定为 **Godot `hint_string` 原文**（不带引号、不含注解名前缀），空 hint_string 存 `""`。表顺序即 backend 的 variant 选择优先级（§5.5）：

| key | value 示例 | backend hint | property 类型约束 |
| --- | --- | --- | --- |
| `export_range` | `"0,20,0.5"` / `"0,100,1,or_greater"` | `PROPERTY_HINT_RANGE` | `int` / `float` |
| `export_enum` | `"Warrior,Mage"`（`"Name:value"` 原样透传） | `PROPERTY_HINT_ENUM` | `int` / `String` / `Variant` |
| `export_flags` | `"Fire,Water,Earth"` | `PROPERTY_HINT_FLAGS` | `int`（与 `float` 互通） |
| `export_flags_*`（layer 系列） | `""` | 对应 `PROPERTY_HINT_LAYERS_*` | `int`（与 `float` 互通） |
| `export_file` | `"*.png"` 或 `""` | `PROPERTY_HINT_FILE` | `String` |
| `export_file_path` | 同 `export_file` | `PROPERTY_HINT_FILE_PATH` | `String` |
| `export_dir` | `""` | `PROPERTY_HINT_DIR` | `String` |
| `export_global_file` | 同 `export_file` | `PROPERTY_HINT_GLOBAL_FILE` | `String` |
| `export_global_dir` | `""` | `PROPERTY_HINT_GLOBAL_DIR` | `String` |
| `export_multiline` | `""` | `PROPERTY_HINT_MULTILINE_TEXT` | `String` |
| `export_placeholder` | `"Enter name..."` | `PROPERTY_HINT_PLACEHOLDER_TEXT` | `String` |
| `export_exp_easing` | `""` / `"attenuation,positive_only"` | `PROPERTY_HINT_EXP_EASING` | `float`（与 `int` 互通） |
| `export_color_no_alpha` | `""` | `PROPERTY_HINT_COLOR_NO_ALPHA` | `Color` |
| `export_node_path` | `"Node2D,Sprite2D"` | `PROPERTY_HINT_NODE_PATH_VALID_TYPES` | `NodePath` |
| `export`（裸） | `""`；脚本 enum 类型时为生成的 `"Idle:0,Jump:5"` 形态 | 空 value → 类型派生（含 Object → Resource/Node hint）；`int` + 非空 value → `PROPERTY_HINT_ENUM` | 可定型 + Object 家族限制（§5.3）；脚本 enum 类型标注 |

layer 系列内部的固定全序为 `2d_render → 2d_physics → 2d_navigation → 3d_render → 3d_physics → 3d_navigation → avoidance`（与 backend 优先级列表一致；压缩行不影响单 key 场景的选择）。

### 5.3 类型事实源与兼容规则

usage analyzer 的有效类型判定为四态（`resolveEffectiveExportType`）：

1. 显式非 `Variant` 声明类型 → `Determined`（以 `LirPropertyDef.getType()` 为准）。
2. LIR 类型为 `Variant`（显式 `: Variant`、未标注或 `:=`）且无 initializer：存在非 inferred 类型标注（`: Variant`）→ `VariantTyped`；无类型标注 → `Undetermined`。
3. 有 initializer → 读根表达式 `expressionTypes()`：具体非 `Variant` → `Determined`；`RESOLVED(Variant)` / `DYNAMIC` → `VariantTyped`；`BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED` → `UpstreamBlocked`（不补发 determinability 诊断，上游 owner 已持有根因）。
4. `VariantTyped`：裸 `@export` 与默认检查族放行，仅 `export_multiline` 报类型不兼容。`Undetermined`：裸 `@export` 与 `export_multiline` 报错；`export_enum` 与其余走默认检查的 variant 放行（Godot 默认类型检查对未定型的 `Variant` 跳过）。

以下规则只作用于 `Determined`：

5. 默认检查族（range / flags / layer flags / exp_easing）的 `int` 与 `float` 声明类型互通。
6. 容器声明类型（`Array[T]` / packed array / `Dictionary`）上的全部 export variant 一律报类型不兼容（不做 Godot 的 Array peel，§7）；裸 `export` 不受限。
7. 裸 `@export` 的 Object 家族限制：`Resource` 派生或 `Node` 派生放行；其余 Object 类型（如裸 `RefCounted`）报错。脚本 enum 类型标注已支持（声明类型擦除为 `int`，hint_string 由 skeleton 生成，§3.2）。
8. 裸 `@export` 导出 `Node` 派生类型时，owner class 必须派生自 `Node`。

### 5.4 `@tool` 合同

- 只有位置合法、未受损的顶层零参 `@tool` 才置位该 `SourceFile` 的顶层与全部 inner
  `LirClassDef`（script 级传播），仅顶层写 class annotation。单独 `@tool(1)` 或只有非法位置实例时，
  `isTool` 保持 `false`。
- 前序合法 `@tool` 后接 `@tool(1)` 时，后者同时违反零参与不可重复两条规则。parser 在第二条注解上
  发布同码 `parse.syntax.unexpected_token`、同范围、`annotation.target` facet 的两条 ERROR，消息分别
  指向参数超限和重复使用。两个错误都保留；直接用已有 Data 和空 manager 调编译门仍逐条原样重放。
  `isTool` 继续依赖前序合法注解，保持 `true`。不把重复源码当成无诊断的幂等输入。

### 5.5 Backend 渲染合同

- variant 选择按 §5.2 表自上而下的固定全序（裸 `export` 垫底），不依赖 `HashMap` 迭代顺序；同名 variant 重复出现为 last-wins，不发诊断（与 Godot 硬错误的刻意差异）。
- 命中 variant → hint/hint_string 完全由注解 value 驱动；仅命中裸 `export` 且 value 为空 → 类型派生 hint（typed Array/Dictionary 维持 `PROPERTY_HINT_ARRAY_TYPE` / `DICTIONARY_TYPE`；`GdObjectType` 经 `ClassRegistry` 判定 Resource 派生 → `PROPERTY_HINT_RESOURCE_TYPE`、Node 派生 → `PROPERTY_HINT_NODE_TYPE`，hint_string/class_name 取 property 类型类名）；仅命中裸 `export` 且 property 为 `int`、value 非空（脚本 enum 生成的 hint_string）→ `PROPERTY_HINT_ENUM` + 该 hint_string 原文。
- 任一 export 家族 key 存在 → base usage 为 `PROPERTY_USAGE_DEFAULT`；否则 `NO_EDITOR`；`Variant` 叠加 `PROPERTY_USAGE_NIL_IS_VARIANT`。
- backend 不重复校验参数合法性；未知 key 静默忽略。

### 5.6 `@tool` 帧循环 gate 合同

- 语义：`isTool==false` 的类在编辑器内（`Engine.is_editor_hint()` 为 true）不执行 `_process` / `_physics_process`；`isTool==true` 的类（含 `@tool` 文件传播置位的 inner class）照常执行；运行时两类都执行。
- 插入点：per-class `call_virtual_with_data` 中 `_process` / `_physics_process` 的 userdata 匹配分支**内部、`ptrcall` 之前**；gate 直接 `return`、不写 `r_ret`（两者为 void 虚函数）。不得放在函数入口统一拦截（会误闸 `_ready` 等非帧循环虚函数）。
- 编译期按 `LirClassDef.isTool` 决定是否生成：tool 类零开销不生成检查。
- 运行时检测复用 `gdcc_is_editor_hint()`（`godot_Engine_singleton()` 由 `gdcc_init()` 在 initialize 时缓存），不新增引擎访问通道。
- Godot 的完整抑制靠 `PlaceHolderScriptInstance`（非 tool 脚本在编辑器内不创建真实例、一切回调不执行）；GDExtension 无此机制，gdcc 只 gate 帧循环，`_ready` / `_notification` / `_input` 等不 gate（§7）。

### 5.7 `@icon` 路径与继承

- 在 `class_name`、`extends` 之前写一次 `@icon("../art/hero.svg")`，参数必须是一个非空 String 字面量。
  `FrontendIconAnnotationSupport` 解码原词素一次，不裁剪空格，不求值常量。NUL、XML 1.0 不可表示的字符和孤立代理项均报错，不能先简化掉非法段。
- `GodotPathUtil` 按 Godot 的路径语法识别绝对路径、保留协议或根、统一路径体分隔符并化简 `.` 和可配对的 `..`。
  相对路径只拼声明者的脚本目录，例如 `res://actors/hero.gd3` 得到 `res://art/hero.svg`。根、目录、越根或编码损坏的标签不能提供基准。
  不访问文件系统，不解析 UID，也不检查资源可用性。无基准时建议改用 `res://` 图标、项目模式或上传 `res://` 标签。
- 有效路径优先取本类声明，否则取最近的同模块祖先声明（包括本类因警告而跳过时）。不沿模块外部、词法嵌套或描述符回溯。
  显式路径即使加载失败也不改用祖先声明；已注册路径优先于同名 `[icons]`。查找与缓存由编辑器处理。

## 6. 测试锚点

- Parser：`FrontendAnnotationParseBehaviorTest`（注解 AST 形态与参数保留）。
- 图标：`FrontendIconAnnotationSupportTest` 覆盖路径和传输，`CCodegenClassIconTest` 执行注册探针；
  `ApiCompileClassMetadataTest`、`GdccCommandProjectIntegrationTest` 与 `ProjectCompileEndToEndTest` 覆盖快照、类名映射与真实发布。
- Collector / skeleton：`FrontendClassSkeletonAnnotationTest`（`@tool` 置位与传播、合法/受损实例
  共存、只有受损实例和截断参数列表负例；property metadata 与脚本 enum hint）。
- Usage：`FrontendAnnotationUsageAnalyzerTest`（位置、参数、同区间双错误及空 manager 重放；
  手工 AST / 未覆盖恢复的 Sema 保底、类型兼容与上游抑制）。
- 参数 helper：`FrontendExportAnnotationSupportTest`（arity、字面量、编码；`evaluateAcceptsSignedLongMinimumFromSourceButRejectsIntOverflow`
  锁定十进制与十六进制最小值及超界负例）。
- 字符串解码与 `capitalize`：`StringUtilTest`（各 lexeme 形式与转义全集，含 6 位 `\U`；Godot `capitalize` 复合词规则）。
- LIR roundtrip：`DomLirSerializerTest` / `DomLirParserTest`（`is_tool`、class annotation 直接子元素边界）。
- Backend：`CGenHelperTest`（variant hint/usage/classNameExpr 渲染、裸 `export` int + 非空 value 的 `PROPERTY_HINT_ENUM` 规则与空值回退）、`CCodegenTest`（注册参数与帧循环 gate 的有序代码生成断言）。
- 端到端：`GdScriptUnitTestCompileRunnerTest` 的 annotation 脚本（如 `tool_process_runtime.gd`，只验证非 editor 路径可执行）与 `enum/export_hint.gd`（引擎侧 `get_property_list()` 锚定脚本 enum 的 `PROPERTY_HINT_ENUM` / hint_string / usage 与显式 variant、未注解对照）。

## 7. 已知限制与 Godot 刻意差异

- 同 property 多 export 注解：Godot 硬错误，gdcc 不诊断；同名 variant last-wins，不同 key 按 §5.2 表序取第一个。
- 容器声明类型上的 export variant（Godot 的 Array peel）：gdcc 一律报 `sema.annotation_usage`。
- `@export_multiline` 在 Godot 4.5.1 允许 `String` / `Dictionary`，gdcc 只允许 `String`。
- 注解参数只接受字面量；Godot 接受任意常量表达式。
- `@export_node_path` 的类名存在性与 `Node` 派生检查（Godot 查 ClassDB）：gdcc 不做。
- `@export_flags` 的条目名校验、显式整数值（`"Name:2"`）与 32 位上限检查：gdcc 不做。
- 非 tool 类在编辑器内仍执行 `_ready` / `_notification` / `_input` 等非帧循环回调（Godot placeholder 机制抑制全部回调）。
- 脚本 enum 导出与 Godot PropertyInfo 的差异：Godot 额外 OR `PROPERTY_USAGE_CLASS_IS_ENUM` 并把 class_name 设为枚举限定名；gdcc 的 LIR 在类型擦除后不再携带枚举名，只发布 hint/hint_string（编辑器下拉仅依赖这两者）。若要对齐需让 LIR 承载枚举名（结构化 export metadata，同推断导出条目同属架构级变更）。
- initializer 推断类型不进入导出 metadata（已确认接受的差异）：显式标注类型时导出类型=声明类型；未标注/`:=` 时保持 `Variant` + `NIL_IS_VARIANT`，类型回退只用于诊断。对齐 Godot 的推断导出需要引入结构化 export metadata（导出 type / hint / hint_string / class_name / usage）并贯通 LIR 模型、XML serializer/parser 与 backend——`Map<String, String>` 无法承载，属架构级变更。

## 8. 长期风险与维护提醒

- **gdparser 依赖**：参数 AST 形态（`LiteralExpression(kind, sourceText)`、unary 数值、字符串 lexeme 形式集）依赖 gdparser 的 AST 结构；升级 gdparser 时必须保持这些合同并回归 §6 测试。
- **`Map<String, String>` 编码上限**：无法表达 group 顺序、容器元素 hint 包装（`PROPERTY_HINT_TYPE_STRING`）与结构化 metadata；扩张这些能力前必须先演进 LIR 模型。
- **Godot 版本基线**：以 `4.5.1-stable` 为准；不得提前引入新版本行为。
- **owner 边界**：不在 skeleton 追加参数/位置诊断，也不让 Sema 覆盖已由 parser 首报的错误；
  保底由 usage analyzer 持有。Compile gate 不得重复包装注解诊断。
