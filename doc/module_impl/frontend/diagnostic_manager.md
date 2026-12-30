# Frontend DiagnosticManager 设计与约定

> 本文档作为 `gd.script.gdcc.frontend` 诊断基础设施的长期事实源，定义当前已冻结的 frontend 诊断流、阶段边界、共享分析数据形态，以及后续
> binder/body phase 必须遵守的约束。

## 文档状态

- 状态：事实源维护中（parser / skeleton / scope / variable / top-binding / chain-binding / expr-typing / type-check / loop-control / compile-check / exception 诊断链路已落地；已记录 lambda 与合法 await 的 compile gate 已解封）
- 更新时间：2026-08-25
- 适用范围：
    - `src/main/java/gd/script/gdcc/frontend/diagnostic/**`
    - `src/main/java/gd/script/gdcc/frontend/parse/**`
    - `src/main/java/gd/script/gdcc/frontend/sema/**`
    - `src/main/java/gd/script/gdcc/exception/FrontendSemanticException.java`
- 关联文档：
    - `doc/module_impl/common_rules.md`
    - `doc/module_impl/frontend/scope_architecture_refactor_plan.md`
    - `doc/module_impl/frontend/frontend_loop_control_flow_analyzer_implementation.md`
    - `doc/module_impl/frontend/frontend_compile_check_analyzer_implementation.md`
    - `doc/module_impl/frontend/frontend_lambda_implementation.md`
    - `doc/analysis/frontend_semantic_analyzer_research_report.md`

---

## 1. 背景与目标

frontend 曾长期依赖脆弱的 `List<FrontendDiagnostic>` 沿调用链下传诊断状态。这种写法在 parser 与 skeleton 的早期实现中尚可工作，但一旦接入
interface/body phase、binder diagnostics、unsupported feature 归类和多 side-table 分析结果，就会迅速退化为高噪声、低可维护性的隐式协议。

当前 frontend 诊断流的冻结目标不是再引入一套新的诊断数据模型，而是明确区分两类对象：

- 过程态：`DiagnosticManager`
- 产物态：`FrontendSourceUnit` / `FrontendModuleSkeleton` / `FrontendAnalysisData`
- 保护性异常：`FrontendSemanticException`（仅用于不可恢复 frontend guard rail，不作为普通源码错误的主路径）

这意味着 frontend 后续工程都必须围绕“共享 manager 收集 + 阶段边界快照发布”推进，而不是重新回到局部 list 透传。

---

## 2. 当前已冻结的架构事实

### 2.1 `DiagnosticManager` 是 frontend 内部的过程对象

`DiagnosticManager` 当前是 frontend 专用诊断收集器，其职责固定为：

- 追加单条诊断
- 导入一批诊断
- 查询当前是否存在错误
- 导出不可变 `DiagnosticSnapshot`
- `contains(...)` 惰性维护精确相等索引；`firstErrorAtTwoRanges(...)` 是裸 lambda 恢复使用的窄查询，不是全局去重

它不负责：

- AST lookup
- scope 解析
- 类型推断
- 去重、排序、分组或汇总策略
- exception policy

这条边界对后续工程保持冻结。若未来 binder/body phase 需要更多诊断出口，应扩展 diagnostics 的生产位置，而不是把推理逻辑塞进
manager。

### 2.2 `DiagnosticSnapshot` 是统一结果快照包装

`DiagnosticManager.snapshot()` 现在返回 `DiagnosticSnapshot`，而不是直接返回 `List<FrontendDiagnostic>`。

`DiagnosticSnapshot` 当前稳定提供：

- `asList()`
- `isEmpty()`
- `size()`
- `hasErrors()`
- `getFirst()`
- `getLast()`

其语义是：某一阶段边界上的不可变诊断视图。后续 manager 的追加不会回写已经发布的 snapshot。

### 2.3 阶段边界对象的诊断语义

frontend 当前已经冻结的诊断承载方式如下：

- `FrontendSourceUnit`
    - 保留源文本、AST、`parseFailed` 与结构化 `parseRecoveries()`
    - recovery 记录保存 parser code、severity、message、range、owner 与 facet，供判断 AST 损坏与恢复归属，不是第二份诊断存储
    - parser diagnostics 只通过 shared `DiagnosticManager` 与其 `DiagnosticSnapshot` 暴露
- `FrontendModuleSkeleton.diagnostics`
    - 使用 `DiagnosticSnapshot`
    - 表达 skeleton 阶段完成时的边界快照
    - `FrontendModuleSkeleton` 当前还通过 `sourceClassRelations` 显式承载 source-owned class skeleton facts，而不是再靠 `units` / `classDefs` 的平行列表协议
- `FrontendAnalysisData.diagnostics`
    - 使用 `DiagnosticSnapshot`
    - 表达 analyze 阶段完成时的边界快照
因此，frontend 主链路中的诊断真源已经完全收敛到 shared manager 与阶段边界 snapshot。

### 2.4 parser / skeleton / analyzer 的共享 manager 规则

当前主干链路已经冻结以下规则：

- `GdScriptParserService.parseUnit(...)` 必须显式接收 `DiagnosticManager`
- `FrontendClassSkeletonBuilder.build(...)` 必须显式接收 `DiagnosticManager`
- `FrontendSemanticAnalyzer.analyze(...)` 必须显式接收 `DiagnosticManager`
- `FrontendSemanticAnalyzer.analyzeForCompile(...)` 必须继续复用同一 `DiagnosticManager`
- 不保留无 manager 的兼容方法

parse phase 首次把诊断追加到 shared manager，不对源单元做整批重复导入。`FrontendSemanticAnalyzer` 在 skeleton 前发布按 AST 对象身份索引的 `parseRecoveriesByOwner()`（值为不可变列表）；无 owner 的 recovery 仍留在各源单元上。

**五字段匹配与活跃 claim。** `FrontendParseRecovery.findActiveCoveringDiagnostic(...)` 先在当前 manager 找原始 ERROR，精确匹配 severity、category、message、source path、range 五字段；没有原始 ERROR 才查以 recovery 身份为键的 `claimedParseRecoveries()`。claim 只有本身是 ERROR 且五字段完全相等的记录仍在当前 manager 才有效，不因出现在旧快照或同一 range 上就有效。owner 可认领有效诊断或为未覆盖的 recovery 产生 fallback 并认领，不替换仍活跃的 claim。`DiagnosticManager.report(...)` 本身始终追加；同范围、同 category 但消息不同的原始错误不能互相代替。

**回放与失败单元。** 共享分析收尾及 compile gate 冻结上游诊断之前，`ensureUncoveredParseDiagnosticsReported(...)` 遍历 `effectiveSourceUnits()`（未发布时回退到 skeleton relations），补回未被活跃诊断覆盖的原始 ERROR，包括无 owner 的 ERROR；不补 WARNING，也不借回放写入或改写 claim。`parseFailed` 单元不进 skeleton，但仍经有效源单元列表参与恢复：保留当前 manager 该路径已有的 `parse.internal` ERROR，否则优先恢复先前分析快照中的原始诊断（保留异常消息），最后才追加无 range 的 `Unexpected parser failure.`。

**compile gate 的范围检查另有语义。** 它先从既有快照补入当前 manager 缺少的非 `parse.*`、非 `sema.compile_check` 阻断诊断（已被活跃原始 ERROR 覆盖的 claim 不重放），再恢复 parser ERROR，之后冻结上游视图。是否为某个 anchor 补发 `sema.compile_check`，通常看同文件、精确等 range 的上游冲突 blocker，不要求 message 或 category 相等；损坏根与被拒默认值还检查子树范围内的 blocker。`sema.variable_slot_publication` warning 是白名单共存项；本次检查也按 anchor 身份避免重复发报。范围检查不是前述五字段匹配。

### 2.5 `FrontendAnalysisData` 是统一的 frontend 分析数据载体

`FrontendAnalysisData` 取代了旧的 `FrontendAnalysisResult`，其定位已经冻结为：

- analyzer 及后续 phase 之间共享的前端分析数据对象
- 内部统一拥有完整 side-table 集合
- 不再通过构造流程单独传各个 side-table
- 通过显式 `updateXXX(...)` 方法更新共享分析数据字段
    - `updateModuleSkeleton(...)`
    - `updateDiagnostics(...)`
    - side-table 更新方法保持各自独立

当前稳定拥有的 side-table 拓扑包括：

- `annotationsByAst`
- `scopesByAst`
- `symbolBindings`
- `expressionTypes`
- `resolvedMembers`
- `resolvedCalls`
- `slotTypes`
- `forIterationPlans`
- `typeTestTargets`
- `containerLiteralPlans`
- `lambdaPlans`（nested resolve 入口经独立 `LAMBDA_RESOLUTION` owner 首次发布完整 plan，capture 声明处类型已填充；已 record lambda 的 `expressionTypes` 由 EXPR_TYPE owner 首次发布 `RESOLVED(GdCallableType)`；plan 携带 `returnType`——nested resolve 入口一次解析的声明返回类型，type-check return slot 与 lowering shell 共用）

其中：

- `annotationsByAst` 与 `scopesByAst` 已在生产链路中稳定填充
- `symbolBindings` 已由 `FrontendTopBindingAnalyzer` 稳定发布
- `resolvedMembers` / `resolvedCalls` 已由 `FrontendChainBindingAnalyzer` MVP 发布
- `expressionTypes` 已由 `FrontendExprTypeAnalyzer` 稳定发布，并承担 expression-only 恢复状态的 side-table 真源
- `slotTypes` 已由 `FrontendVarTypePostAnalyzer` 稳定发布，并承担 callable-local parameter/local 最终 slot type 的 lowering-only published fact 真源

### 2.6 `SkeletonBuildContext` 只服务于 skeleton phase

`FrontendClassSkeletonBuilder` 当前通过私有 `SkeletonBuildContext` 收束稳定构建环境。当前上下文字段为：

- `ClassRegistry`
- `DiagnosticManager`
- `Path sourcePath`
- `FrontendAnalysisData`

其中 `FrontendAnalysisData` 使 skeleton phase 可以直接读写共享 side-table，而不再只持有单独的 `annotationsByAst`。

需要继续冻结的约束是：

- `SkeletonBuildContext` 只服务于 skeleton phase
- 若未来 interface/body phase 需要独立上下文，应新建类型，不复用 skeleton context
- 不允许把它演化成跨所有阶段的“万能上下文对象”

### 2.7 `DiagnosticManager` 不进入 `scope` / shared resolver

`scope` 与 shared resolver 的职责仍然只限于返回 lookup / metadata 事实。

`DiagnosticManager` 不得注入以下层：

- `Scope`
- `ResolveRestriction`
- `ScopeMethodResolver`
- `ScopePropertyResolver`
- `ScopeSignalResolver`

frontend binder 负责把这些事实翻译成用户可见
diagnostics。这条分层关系与 [scope_architecture_refactor_plan.md](scope_architecture_refactor_plan.md)
保持一致。

### 2.8 feature-boundary diagnostics 的统一出口

deferred / unsupported diagnostics 一律通过 `DiagnosticManager` 发布。

当前已经落地并可作为后续基线的 category 包括：

- `parse.lowering`
  - 仅用于缺非空 code 的 parser 诊断；其余 parser 错误保留 gdparser 的具体 code
- `parse.internal`
- `sema.class_skeleton`
- `sema.enum_declaration`
  - 枚举预 pass 对空枚举、常量初值求值失败以及无活跃诊断覆盖的损坏声明发出的 error；名字冲突沿用 `sema.class_skeleton`
- `sema.inheritance_cycle`
- `sema.type_resolution`
- `sema.variable_binding`
- `sema.unsupported_parameter_default_value`
- `sema.invalid_parameter_default_order`
- `sema.unsupported_parameter_default_expression`
- `sema.unsupported_variable_inventory_subtree`
- `sema.variable_slot_publication`
- `sema.binding`
- `sema.unsupported_binding_subtree`
- `sema.member_resolution`
- `sema.call_resolution`
- `sema.static_access_via_instance`
- `sema.deferred_chain_resolution`
- `sema.unsupported_chain_route`
- `sema.expression_resolution`
- `sema.deferred_expression_resolution`
- `sema.unsupported_expression_route`
- `sema.discarded_expression`
- `sema.unsafe_cast`
  - expr analyzer 对 `CastExpression` 在 source 为 `Variant` / `DYNAMIC` 且 target 非 `Variant` 时发出的 warning
  - 与 `expressionTypes()` 中的 `RESOLVED(targetType)` 并存；不阻断 compile，不属于 compile-only gate
  - `value as Variant` 不发此 warning；hard invalid pair 由 `sema.type_check` error 处理
- `sema.redundant_await`
- `sema.virtual_override`
- `sema.type_check`
- `sema.type_hint`
- `sema.loop_control_flow`
- `sema.unsupported_annotation`
- `sema.annotation_usage`
  - annotation-usage analyzer 对保留且可校验的已支持注解的挂载位置 / owner class / staticness / 参数结构 / 类型兼容发出的 error；已有 parser ERROR 覆盖的损坏注解不重报
  - `@onready` / `@tool` / `@icon` / `@export*` 的用法错误均走此 category，不混入 `sema.unsupported_annotation` 或 `sema.type_check`
- `sema.icon_path_without_base`
  - `FrontendAnnotationUsageAnalyzer` 仅在相对图标路径合法但缺少有效 `res://` 脚本文件标签时，锚定注解发一条 WARNING。保留 side-table，跳过显式路径，仍可继承；不触发 compile gate。非法编码、NUL 及 parser 错误不能降级。
- `sema.compile_check`
- `sema.lowering`
  - `AnalysisRunner` 在共享语义分析成功后、lowering 验证（隔离代际）抛 `IOException`/`RuntimeException` 时发出的单条 error，消息携带异常原因；该诊断只影响 `loweringStatus=FAILED` 与 lowering 侧结果诊断，不作废共享快照

`FrontendErrorSubtreeAnalyzer` 在 skeleton 后、scope 前按错误节点形态（含 `RecoveredInfixExpression`）与 owner/facet 标注 `skippedSubtreeRoots()`，本身不发诊断。已有活跃 parser ERROR 或 claim 时，各消费点不重报；部分链与缺冒号 recovery 的例外见 `frontend_rules.md`。语义失败可以沿外围表达式传播 `propagatedFailureOrigins()`，让 compile gate 回到具体步骤或表达式锚点，而不是给外层根加回声诊断。普通整数字面量溢出的失败锚点是字面量自身，不带 parser recovery；合法的 `Long.MIN_VALUE` 词法形态由负号一元表达式预先认领 operand，不应误报溢出。

其中 body/binding phase 新增 category 的语义固定为：

- `sema.variable_binding`
  - variable analyzer 对 duplicate parameter、duplicate local、局部声明遮蔽可见参数或外层局部名（含跨 lambda 边界）、capture 与既有 callable slot 冲突（如 lambda 参数名为 `self` 时又需捕获 `self`）、scope kind mismatch 发出的恢复性 source error
  - duplicate / shadowing local 的消息现在必须包含：当前声明位置、冲突声明位置、callable / block 归属、source path
- `sema.unsupported_parameter_default_value`
  - variable analyzer 对 lambda 参数默认值发出的 feature-boundary error；source function 参数默认值已由 `FrontendParameterDefaultMetadataOwner` 接线，不再走该 category
- `sema.invalid_parameter_default_order`
  - parameter-default metadata owner 对未被相应 parser ERROR 覆盖的默认值顺序违规（默认参数后接必填参数、variadic 带默认值）发出的 error，锚定违规参数；违规参数不获得 `defaultValueFunc`
- `sema.unsupported_parameter_default_expression`
  - parameter-default metadata owner 对默认表达式可见性违规（引用参数/局部变量/capture、`await`、`$`/`%` get-node、static 方法中引用 `self`/实例成员、同名兄弟函数）发出的单条同级 error，锚定默认表达式根
  - 以上两个 category 的完整合同见 `frontend_parameter_default_implementation.md` §6
- `sema.unsupported_variable_inventory_subtree`
  - variable analyzer 对 block-local `const` inventory 边界发出的 feature-boundary error
  - lambda 与 `match` 已移出该边界：supported executable body 内的 lambda / match section 会绑定 param / local / capture / pattern bind，不再发此诊断
- `sema.variable_slot_publication`
  - var-type-post analyzer 对 supported callable-local `var` 因 earlier duplicate/shadowing reject 而无法发布 `slotTypes()` 时发出的 warning
  - warning message 若能在当前 callable 边界内找到幸存的 accepted local / parameter / capture，必须带出该幸存绑定的语义类别与声明位置
  - 该 warning 允许与 earlier `sema.variable_binding` 共存；compile-only gate 必须把“warning + 缺失 slot type”升级为 compile-blocking `sema.compile_check`
- `sema.binding`
  - top binding 命中的 blocked / unknown / shadowing 诊断
- `sema.unsupported_binding_subtree`
  - top binding 对 parameter default、block-local `const` 等明确 unsupported subtree 的边界 error
  - function body 内保留的 `enum` declaration 由 top binding（`runUnsupported`）拒绝并跳过子树；类体（含 inner class 体）内的枚举声明由 skeleton 枚举预 pass 处理，不经本 category
  - 已 `recordCallable` 的 lambda 与已毕业的 `match` 改走 nested / match-pattern resolution，不再发此诊断；未记录的 lambda（property initializer 等）继续按此边界 fail-closed
  - 源码裸 lambda 为 `ExpressionStatement(LambdaExpression)` + `parse.lambda.bare_statement`。标注器跳过两个根；`FrontendSuiteResolver` 先查活跃 parser ERROR/claim，再查 statement/lambda 两个精确 range 上的 ERROR，最后才报一条 `sema.unsupported_binding_subtree` 并认领 coverage。手写 AST 的嵌套 `FunctionDeclaration` / `ConstructorDeclaration` 则在 interface 边界不被记录，交给 `runUnsupported` 兜底；两种形态均不进入 compile surface
  - 参数默认值根已 skipped、或是带关联 recovery 的直接 `LambdaExpression` 时，`FrontendParameterDefaultMetadataOwner` 回收 `_default_` metadata 并认领覆盖诊断；该拒绝路径仅在无相关 recovery 时发既有 unsupported 诊断，不改变其他嵌套表达式的支持面
  - top binding 对 missing-scope / skipped subtree 的恢复诊断继续允许使用 warning
- `sema.member_resolution`
  - chain binding 中 blocked / failed member step 的语义错误；跨类枚举组成员 miss（如 `Other.State.MISSING`）与类内 `State.MISSING` 同路径归入本 category
- `sema.call_resolution`
  - chain binding 中 blocked / failed call step 的语义错误
  - 以及“实例语法命中 static method”这类 route note/warning
- `sema.static_access_via_instance`
  - chain binding 对「instance receiver（含显式 `self`）读写 static property」发出的 warning
  - 与 `resolvedMembers()` 中的 `RESOLVED(PROPERTY, STATIC_LOAD)` 并存；不阻断 compile，不属于 compile-only gate
  - 消息提示改用 `<OwnerClass>.<name>` 访问；裸标识符与 `ClassName.name` 路径不发此 warning
  - 对齐 Godot 行为（instance 访问操作声明类共享存储），并主动补齐 Godot 缺失的 static var 版 warning（godot#106364）
- `sema.deferred_chain_resolution`
  - chain binding 的 deferred subtree warning
  - 以及首个 deferred chain recovery root 的恢复诊断
- `sema.unsupported_chain_route`
  - chain binding 对当前 MVP 明确认定 unsupported 的 static / constructor / suffix route 边界 error；GDCC static-load 场景下当前仅覆盖普通 class-level `const`、未声明名与嵌套类限定符（脚本枚举常量/枚举组 route 已转正，见 `frontend_enum_implementation.md`）
- `sema.expression_resolution`
  - expr analyzer 对 bare call 与其他 expression-only 路径的 failed recovery error
- `sema.deferred_expression_resolution`
  - expr analyzer 对 assignment / subscript / generic deferred expression 等 expression-only deferred root 的 warning
- `sema.unsupported_expression_route`
  - expr analyzer 对当前明确不支持的 direct-callable-invocation 等 expression route 的 error
  - 已 `recordCallable` 的 lambda 不再发此诊断（表达式类型已转正为 `RESOLVED(GdCallableType)`）；未记录的 lambda（property initializer / parameter default / skipped subtree）继续按此边界 fail-closed
- `sema.discarded_expression`
  - expr analyzer 对 bare expression statement 中被丢弃的非 `void` 结果发出的 warning
- `sema.unsafe_call_argument`
  - expr analyzer 对 bare builtin direct constructor 命中 unary stable-`Variant` special route 时发出的 warning
  - 与 `resolvedCalls()` 中的 `RESOLVED(CONSTRUCTOR)` 并存；它提示该 route 会依赖 runtime-open `Variant -> concrete builtin` 转换，而不是 exact constructor metadata winner
- `sema.unsafe_cast`
  - expr analyzer 对 `CastExpression` 在 source 为 `Variant` / `DYNAMIC` 且 target 非 `Variant` 时发出的 warning
  - 与 `expressionTypes()` 中的 `RESOLVED(targetType)` 并存；不阻断 compile，不属于 compile-only gate
  - `value as Variant` 不发此 warning；hard invalid pair 由 `sema.type_check` error 处理
- `sema.redundant_await`
  - await 语义对「operand 是 callee 静态已知非协程、且返回类型既非 Signal 也非 Variant 的 exact call」发出的 warning（对齐 Godot `REDUNDANT_AWAIT`），await 退化为纯穿透，enclosing 函数**不**标记协程
  - 非协程 call 返回 Signal 时等待该 Signal；返回 Variant/未标注时走 runtime-dynamic await。两者均不发本 warning，并把 enclosing 函数标记为协程
  - GDCC callee 由 post-suite 不动点 pass（`FrontendAwaitCoroutineAnalyzer`）在确认 callee 始终未标记后发出；非 `FunctionDef` 锚定的 exact call（如 builtin 构造器 owner 锚点）由 EXPR_TYPE owner 直接发出
  - `await` 静态已知非 signal 纯值仍是 error（`sema.unsupported_expression_route`），不走本 warning
- `sema.virtual_override`
  - shared `FrontendVirtualOverrideAnalyzer` 对命中父类 engine virtual 名称的 source method 发出的 source-level error
  - 当前固定校验：
    - static / instance 是否匹配
    - 参数个数是否匹配
    - 参数类型是否与 engine metadata 完全一致
    - 返回类型是否与 engine metadata 完全一致
  - 该 category 只负责 override header 合同，不会把函数 subtree 提前标记为 skipped；后续 body analyzers 仍继续消费该函数体
- `sema.type_check`
  - type-check analyzer 对 ordinary local / class property / return typed contract 不兼容发出的 error
  - 返回槽既非 `void` 也非 `Variant` 的函数、内联 getter 或已记录 lambda，以及源码明确标注返回 `Variant` 的访问器若缺少返回路径，在该 callable 上报 `Not all code paths return a value.`；已有裸 `return` 错误、语句根受损或解析恢复留下缺失的空语句块时不再补报。判定见 [return contract](frontend_type_check_analyzer_implementation.md#35-return-contract)。
  - 实例 getter 值读取本属性或实例 setter 直接赋值本属性时，显式 `self.x` 前缀报 `Must use 'x' instead of 'self.x' in getter.` 或对应的 `setter` 错误。静态上下文只保留原有的 `self` 不可用诊断。
  - 协程固定点后，在各会挂起的访问器实现上报 `Property accessors cannot suspend.`；内联块、具名方法和覆盖方法各按实际实现计，同一方法服务多个属性只报一次。
  - 首次将覆盖普通父方法的实现用作访问器时，若最近父实现会挂起、子实现不会挂起，在子方法上报一次 `Accessor override "..." must match the parent signature.`。父或子已因访问器挂起报错时，不叠加此诊断。
  - type-check analyzer 对静态已知不可迭代 hard type 发出的 `Unable to iterate on value of type "X"` error；锚定 iterable expression，不阻断 for body 遍历
  - type-check analyzer 对 match 形状校验发出的 error：bind 与多 pattern 互斥、字典 pattern key 非常量（Godot 原文 `Expression in dictionary pattern key must be a constant.`）；锚定违规 section / key 节点，其余合法 section 继续发布 facts
  - `Variant`、`Object` 与静态未知 iterable 保持 runtime-open；已有 upstream 不稳定 typed fact 时不重复包装
- `sema.type_hint`
  - type-check analyzer 对 property `:=` / 未声明显式类型 property 发出的手动显式类型提醒 warning
  - 该 warning 只提示建议的显式类型，不表示 property metadata 已被推导或回写
- `sema.loop_control_flow`
  - shared `FrontendLoopControlFlowAnalyzer` 对无活跃 parser ERROR/claim 覆盖的非法 `break` / `continue` 发出的 source-level error（源码常已有 `statement.control` recovery）
  - 当前固定用于：
    - loop 之外的 `break`
    - loop 之外的 `continue`
    - nested function / constructor / lambda 不继承外层 loop depth 的非法 loop control
  - 该 category 属于 shared semantic，而不是 compile-only final gate
- `sema.compile_check`
  - compile-only `FrontendCompileCheckAnalyzer` 对进入 lowering 前仍不可编译的 surface 发出的最终 error
  - 同时覆盖：
    - 实例和静态属性均放行全内联或全具名的自定义端。内联块及其 lambda 按函数体检查；具名函数在声明处检查。已绑定的具名端即使需要签名转换或实例属性注册适配也不额外阻断。混写或缺失有效绑定时，按访问器节点分别拒绝；已有同范围 `sema.class_skeleton` 错误时不重复报，初始化器自身的诊断保持独立。详见[编译门](frontend_compile_check_analyzer_implementation.md) §3.2。
    - 按 route-aware policy 处理的 `ForStatement`；`GetNodeExpression`、`assert`、`PreloadExpression`、`ArrayExpression` / `DictionaryExpression`、`TypeTestExpression`、`CastExpression`、`ConditionalExpression` 与已记录 `LambdaExpression` 不属于无条件显式封口列表（表达式级显式封口当前为空；GetNode 函数体、已记录 lambda 与合法 `@onready` initializer 路径已闭环，剩余非 `@onready` property-init DEFERRED 边界经 generic published-fact scan 升级）
    - compile surface 上 `expressionTypes()` / `resolvedMembers()` / `resolvedCalls()` 中仍残留的 `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED`
    - feature-specific RESOLVED blocker：当前仅 Dictionary 实例 method-reference（`METHOD && BUILTIN && GdDictionaryType`）与 builtin type-meta static method-reference（`STATIC_METHOD && ownerKind == BUILTIN`）。signal 值读取、`.emit`、`.connect`/`.disconnect`、Object/self `METHOD`、非 Dictionary builtin 实例、GDCC/engine 静态与 bare utility 值读取已放行。bare blocker 按 published `symbolBindings().kind()` 定位，必须排除 `CallExpression.callee()`。详见 `frontend_signal_support.md` 与 `frontend_compile_check_analyzer_implementation.md` §4.2。
    - supported callable-local `var` 因 `sema.variable_slot_publication` warning 仍缺失 `slotTypes()` 的 lowering-only fact 缺洞
  - `assert` 已完成 lowering/backend 闭环，不再是 compile-only blocked；共享 type-check 继续保留 Godot-compatible condition contract，并额外持有可选 message 的 String 直接可赋值校验（见 `frontend_type_check_analyzer_implementation.md` §3.6.1）
  - `ForStatement` 已进入 shared semantic 并由 compile gate 按 route-aware policy 处理：读取 `forIterationPlans()` 与 `ForLoweringContractRegistry`，已注册 lowering contract 的 route 放行并进入 body 重扫 facts，未注册 contract 的 route（当前 `OBJECT_CUSTOM`）在 statement root 发 route-not-ready blocker（说明缺少 lowering route，而非 `FOR_SUBTREE` unsupported）；已注册 route 的 CFG/body lowering 已落地
  - `MatchStatement` 已进入 shared semantic 并由 compile gate 按 route-aware policy 处理：读取 `matchPlans()` 与 `FrontendMatchSupport.isRouteLoweringReady`；`WILDCARD` / `BINDING` / `LITERAL` / `EXPRESSION` / `ARRAY` / `DICTIONARY` 六 route 全部放行并重扫 body facts。plan 缺失时保持封口，由 upstream owner 持有诊断。同一 statement root 已有 upstream error 时省略 route-not-ready
  - 已记录 `LambdaExpression`（published `FrontendLambdaPlan` + body）放上 compile surface 并递归扫描 body facts；未记录 lambda 保持 fail-closed，且不得在上游 unsupported owner 上重复包一层 `sema.compile_check`。合同见 `frontend_lambda_implementation.md`
  - 表达式级 temporary compile intercept 当前为空：`GetNodeExpression` 已接通（Node 派生类非 static 函数体、已记录 lambda 与合法 `@onready` initializer `RESOLVED(Node)`，三指令 lowering + ENGINE `Node.get_node` dispatch 闭环）；`PreloadExpression`、`ArrayExpression` / `DictionaryExpression`、`TypeTestExpression`、`CastExpression`、`ConditionalExpression` 与已记录 `LambdaExpression` 已完成 lowering/backend 闭环。历史上该列表承载的是「frontend 已识别但 lowering 尚未接通」的表达式，不代表 parser / grammar / shared semantic 路径已经把它们判成不支持语法
  - `ConditionalExpression` 已完成 shared semantic（双臂合并类型 + binary 式 root 重持有诊断）、CFG 双语境构图、body lowering `merge_write` 物化与 e2e 闭环，不再属 temporary intercept；未稳定三元 fact 仍由 generic published-fact blocker 兜底（见 `frontend_conditional_expression_implementation.md`）
  - `DYNAMIC` 不属于 compile blocker；它保留为 frontend 已接受的 runtime-open 事实，而不是 lowering 未实现状态
  - 该 category 只属于 compile-only 入口，不属于默认共享语义 / inspection / 未来 LSP 入口

其中 `FrontendClassSkeletonBuilder` 当前对 annotation 的行为已经冻结为：

- `@export` 家族（裸 `export` 与 `export_range` / `export_enum` / `export_flags*` / `export_file*` / `export_dir` / `export_global_*` / `export_multiline` / `export_placeholder` / `export_exp_easing` / `export_color_no_alpha` / `export_node_path`）：
    - 参数经共享 helper `FrontendExportAnnotationSupport` 结构校验并编译期求值为 Godot `hint_string` 后，写入 property skeleton annotations（key 为注解名，value 为 hint_string 原文）
    - 参数 malformed 时只 retention 不写 metadata，**不发诊断**（参数诊断归 annotation-usage analyzer）
- `onready`：映射到 property skeleton annotations
- `@tool`：挂在顶层 `SourceFile` 上的零参 `tool` 消费为 script 级 `isTool`——该文件的顶层与全部 inner `LirClassDef` 都 `setTool(true)`，仅顶层额外写 `tool` class annotation；其余挂载点（inner class / member / 尾随锚点）与带参 `@tool` 一律只 retention，不写 `isTool`
- `tool` / `icon` 等 class 级注解即使误挂到 member 或尾随锚点也只 retention，不发 `sema.unsupported_annotation`
- `@icon`：仅首个健康的顶层声明可发布已解析的 `icon` 路径；不改变 `isTool`。后续受损项仍按 §2.4 保留恢复归属。
- region annotations：忽略，不制造噪声诊断
- 已识别但当前 skeleton phase 尚未支持的 property annotation（如 `export_category` / `export_group` / `export_subgroup` / `export_storage` / `export_custom` / `export_tool_button`）：
    - 发出 `sema.unsupported_annotation` error
    - 同时保留 annotation 事实在 `FrontendAnalysisData.annotationsByAst()`

与 `@onready` / `@tool` / `@icon` / `@export*` 相关的后续合同也已冻结为：

- `sema.unsupported_annotation`
  - 只用于“annotation 已识别，但当前 frontend 尚未实现该 annotation”
- `sema.annotation_usage`
  - 用于“annotation 本身已支持，但挂载位置/owner class/staticness/参数/类型兼容非法”的用法验证错误
  - `@onready` 的 Node-only / non-static 约束属于这一类，而不是 `sema.unsupported_annotation`
  - `@tool` 的 placement（仅顶层 `SourceFile` 零参合法）与 arity 校验属于这一类
  - `@icon` 的健康投影按位置、重复、参数、路径依次检查，每个非法实例只报一条。受损注解仍按原 parser ERROR、活跃 claim、未覆盖兜底的顺序处理。
  - `@export*` 家族的 placement（仅 class `var` property）、static 拒绝、参数 arity/字面量/逗号/空串、类型兼容（含容器收窄、int/float 互通、Variant initializer 回退与无法定型差异行为）、裸 `@export` 的 Object 家族与 Node owner 校验都属于这一类

这里还需要保持一条 owner 边界：

- skeleton phase 负责 annotation retention、通过共享 helper 求值并发布合法的 export 和图标元数据，以及 unsupported-annotation boundary
- `@onready` / `@tool` / `@icon` / `@export*` 的用法诊断不属于 skeleton phase
- 独立的 annotation-usage phase 消费 retained annotation + class metadata + typed facts，并使用 `sema.annotation_usage` 报告全部用法错误（消息模板见 `frontend_annotation_implementation.md` §4.3）

与 `FrontendTypeCheckAnalyzer` 相关的当前合同已冻结为：

- `sema.type_check`
  - 用于 local / class property / return typed contract 的真实不兼容错误
  - severity 固定为 `error`
- `sema.type_hint`
  - 用于 property `:=` / 未声明显式类型 property 的手动显式类型提醒
  - severity 固定为 `warning`
  - 该 warning 不表示 frontend 已完成 property 类型推导；它只提示用户手动补写推荐的显式类型
- condition root 当前只要求 stable typed fact；非 `bool` 的 Godot-compatible source condition 不再由 type-check analyzer 发 `sema.type_check`

---

## 3. 当前已落地状态

### 3.1 parser

- `GdScriptParserService` 已通过 shared `DiagnosticManager` 发布 diagnostics
- `GdScriptParserFacade.parse(...)` 的结果保留每条 `AstDiagnostic` 的原始 code、severity、message、range，以及有值的 recovery link（含 owner/facet）；`parse.lowering` 仅是 code 缺失时的 fallback
- parser 的真正运行时失败映射为 `parse.internal`，返回显式 `parseFailed` 的合成失败单元
- `FrontendSourceUnit` 不持有独立的诊断列表，结构化 recovery 与诊断快照的分工见 §2.3/§2.4

### 3.2 skeleton

- `FrontendClassSkeletonBuilder` 已不再使用裸 `List<FrontendDiagnostic>` 透传
- skeleton 现先进行 module 级 class header discovery；duplicate class、inner class source-name/canonical-name 冲突、inheritance cycle、malformed nested class 都统一先写入 manager，再跳过受影响 subtree，而不是直接中断整个 module skeleton 过程
- 顶层注册名与目标 API 的引擎类冲突时，在 `class_name` 声明处（未声明时用脚本范围）报 `sema.class_skeleton` ERROR。跳过该子树且不将冲突类头加入继承查找索引，其他文件仍可继承同名引擎类。
- skeleton 会把 annotation side-table 写入共享 `FrontendAnalysisData`
- builder 不会创造或重复导入第二份 parse diagnostics
- GDCC signal 若与 inherited engine/native signal 同名，skeleton 发 `sema.class_skeleton` 并跳过该 `SignalStatement`；inherited GDCC signal 的 nearest-child shadow 仍合法
- `FrontendPropertyAccessorBinder` 在全模块成员填完后检查具名访问器。非本类、同名多候选、变参、参数个数、静态性、void getter 和类型不兼容在该访问器上报 `sema.class_skeleton` ERROR。Variant 属性的两端不匹配锚定 getter。保留属性及原函数的分析，不为损坏声明中残留的引用另报查找错误。
  - 静态属性引用 `_static_init` 作为 getter 或 setter 时，报 `Static constructor "_static_init" cannot be used as a property accessor.`；不影响父子类各自声明静态构造函数的占名豁免。
  - 覆盖继承来的访问器时，同一派生类的同名实例方法必须唯一，多个候选在第二个声明处报一次 `Accessor override "..." is ambiguous.`。最近声明同名实例方法的父类有多个候选时，在子方法上报一次同样的错误；引用该方法的各访问器记录此错误来源，编译门不再逐端补报。两种歧义都不登记绑定，不按签名挑选候选。无关的普通方法重载不变。
  - 派生方法本身是访问器或覆盖了访问器时，都必须匹配最近的父实现（即使它是普通方法）的变参标志、参数个数与类型、返回类型，且不得移除默认值。错误锚定派生方法。挂起标志由 `sema.type_check` 在协程固定点后检查。静态覆盖沿用成员冲突诊断。
- `FrontendMemberCollisionCheck` 在成员填充结束后报告用户类的 ClassDB 名字冲突（`sema.class_skeleton` ERROR，两个目标相同）。诊断锚定子类声明，同类冲突锚定方法，消息含双方类名及成员种类。不同于引擎信号覆盖，这些声明仍发布并继续分析；实例方法覆写、GDCC 信号之间同名、父子分别声明静态 `_static_init` 不报错。
- 4.8.0 目标下，同一检查沿继承链找到实际占名的引擎声明。方法与引擎属性、信号、常量、枚举或枚举值重名给出 `sema.class_skeleton` WARNING，说明按名称调用的限制；与引擎非虚方法重名、实例属性或信号占用引擎名字均为 ERROR。引擎虚方法不占名，覆写签名仍由 `sema.virtual_override` 负责。4.5.1 目标不增加这些诊断。
- 类体（含 inner class 体）内的枚举由 skeleton 枚举预 pass 处理。名称冲突（成员重名、组名/匿名成员名与同类成员冲突、枚举间冲突）发 `sema.class_skeleton`；空枚举与成员初值无法求成 int（含语法合法的非 int 字面量）发 `sema.enum_declaration`。求值失败锚定成员，空枚举与名字冲突锚定声明；失败枚不发布常量行或 type-meta
- 枚举结构被 owner/facet recovery 判为损坏时，在求值前跳过；优先沿用活跃原始 ERROR 或 claim，未覆盖时在枚举声明报告 `sema.enum_declaration`。不会把恢复丢掉的初值当成省略值

### 3.3 analyzer

- `FrontendSemanticAnalyzer` 当前返回 `FrontendAnalysisData`
- analyze 流程围绕同一份共享分析数据推进
- interface/body suite resolver 路径会在每个 body statement boundary 刷新 `FrontendAnalysisData.diagnostics()`，让后一 statement 能读取 current-suite upstream diagnostic snapshot；suite export 在 patch transaction 应用后保留最终 body snapshot
- 已 `recordCallable` 的 lambda 由外层 statement 的 top-binding owner 触发 nested suite resolution：独立 `FrontendCallableExportBatch` 立即应用，`LAMBDA_RESOLUTION` owner patch 首次发布 `lambdaPlans`（capture 声明处类型），body 事实与普通 suite 走同一 statement boundary 诊断刷新；该 lambda 节点的 `expressionTypes` 由 EXPR_TYPE owner 首次发布 `RESOLVED(GdCallableType)`，silent 局部稳定化不解析 lambda initializer（slot 保持 inventory `Variant`）
- analyze 现在已经具备独立的多 phase 主链路：
    - 发布有效源单元与按 owner 身份索引的 parse recovery
    - skeleton 结束后发布 `updateModuleSkeleton(...)` 与 pre-scope `updateDiagnostics(...)`
    - 运行 `FrontendErrorSubtreeAnalyzer` 标注损坏子树
    - 调用 `FrontendScopeAnalyzer.analyze(...)`
    - scope phase 重建并发布真实的 `scopesByAst`
    - 调用 `FrontendVariableAnalyzer.analyze(...)`
    - interface 记录 callable/property 入口，先发布 lambda 身份；suite resolver 经各 owner 的 patch 发布 `symbolBindings()`、`resolvedMembers()` / `resolvedCalls()`、`expressionTypes()`、callable-local `slotTypes()`，并发布相应阶段诊断
    - await coroutine analyzer 完成协程传播及 `sema.redundant_await` 检查
    - 调用 `FrontendAnnotationUsageAnalyzer.analyze(...)` 对 retained annotation 的合法挂载位置、staticness、参数结构与类型兼容发出 `sema.annotation_usage`
    - 调用 `FrontendVirtualOverrideAnalyzer.analyze(...)` 对 engine virtual override 签名发出 `sema.virtual_override`
    - 调用 `FrontendTypeCheckAnalyzer.analyze(...)` 对 ordinary local / class property / return typed contract 及访问器体发出 `sema.type_check`，并对 property hint 发出 `sema.type_hint`；经 `scanCallableExpression` 遍历已记录 lambda 的 body（plan 存在性为闸门，继承 enclosing callable 的 restriction/static context）
    - 调用 `FrontendLoopControlFlowAnalyzer.analyze(...)`，没有活跃覆盖时对非法 `break` / `continue` 发出 `sema.loop_control_flow`
    - 每个 phase 结束后都再次 `updateDiagnostics(...)`，把阶段边界快照刷新到最新 shared manager 状态
    - 共享分析收尾补回未覆盖的 parser ERROR，再发布最终 diagnostics
- `analyzeForCompile(...)` 在共享分析之后追加：
    - 调用 `FrontendCompileCheckAnalyzer.analyze(...)`
    - 再次 `updateDiagnostics(...)`，把 compile-only final gate 的诊断写回最终边界快照
- compile gate 要求已发布的诊断边界，从 live manager 与先前快照恢复缺少的上游 blocker 后冻结本次比较基线。范围检查与 parser ERROR 回放的不同口径见 §2.4
- 共享 `analyze(...)` 的结果当前仍只是 frontend semantic snapshot，不应直接视为 lowering-ready
- inspection 与未来 LSP 入口继续消费共享 `analyze(...)`，不应被 `sema.compile_check` 污染
- 未来 frontend -> LIR lowering 调用方必须：
    - 使用 `analyzeForCompile(...)`
    - 并在继续编译前检查 `DiagnosticManager.hasErrors()` 或 `FrontendAnalysisData.diagnostics().hasErrors()`

### 3.4 exception

- `FrontendSemanticException` 仍统一持有 `DiagnosticSnapshot`
- 但它现在只保留给不可恢复 frontend guard rail，不再是 parser / skeleton / analyzer 主干处理普通源码错误的推荐出口
- 异常对象不持有 `DiagnosticManager`

---

## 4. 验证基线

当前已通过的 targeted tests 覆盖以下主干行为：

- `DiagnosticManagerTest`
    - snapshot 不可变
    - 插入顺序稳定
    - `hasErrors()` / `reportAll(...)` 语义稳定
- `GdScriptParserServiceDiagnosticManagerTest`
    - 原始 parser code/severity/range、ownerless recovery 与诊断顺序保留
    - 不同 manager 下五字段回放、claim 不改写、owner bucket 不可变
    - 失败单元复用原始 `parse.internal` 消息或无 range fallback
- `FrontendErrorRecoveryIntegrationTest` / `FrontendBareLambdaStatementTest`
    - 损坏子树跳过、健康兄弟继续发布事实；源码与手写裸 lambda 的双形态防御
- `FrontendParameterDefaultMetadataOwnerTest` / `ApiCompileDiagnosticsTest`
    - 带 parser 错误的直接默认 lambda 回收 metadata 且只保留 parser 错误；fresh manager 恢复失败单元和非 parser 上游 blocker
- `FrontendClassSkeletonTest`
    - skeleton 共享 parse diagnostics 但不重复导入
    - duplicate / cycle diagnostics 会跳过坏 subtree，但不打断同一 module 的其余 skeleton
    - registry 注入和 snapshot 边界稳定
- `FrontendClassSkeletonAnnotationTest`
    - `export` / `onready` retention 语义稳定；export 家族参数编译期求值为 hint_string 写入 metadata，malformed 只 retention 不发诊断
    - `@tool` 的 script 级 `isTool` 传播（顶层 + inner）、trivia 透明与挂载顺序边界稳定
    - unsupported property annotation 会发 error，且仍保留 side-table 事实
- `FrontendSemanticAnalyzerFrameworkTest`
  - analyzer 返回共享 `FrontendAnalysisData`
  - parse->analyze shared pipeline 不重复导入 parse diagnostics
  - `FrontendAnalysisData` / `FrontendModuleSkeleton` 的 snapshot 在阶段后保持稳定
  - `annotation usage -> virtual override -> type check -> loop control` 的 phase 顺序与 diagnostics 刷新边界被显式锁定
  - `analyzeForCompile(...)` 与共享 `analyze(...)` 的 lowering-readiness 边界被显式锁定
- `FrontendVirtualOverrideAnalyzerTest`
  - engine virtual override 的 happy path / negative path 都有 focused regression 锚点
  - 坏 override header 不会导致函数 subtree 提前 skipped，函数体 facts 仍继续发布
- `FrontendLoopControlFlowAnalyzerTest`
  - shared semantic 沿用非法 `break` / `continue` 的 parser ERROR，无活跃覆盖时发 `sema.loop_control_flow`
  - 合法 `while` / `for` loop body 不会误报 loop-control error
  - nested lambda 会切断外层 loop depth
- `FrontendCompileCheckAnalyzerTest`
    - 表达式级显式封口当前为空（`GetNodeExpression` 与 `assert` / `preload` 均已放行；GetNode 的非 `@onready` property-init DEFERRED 边界经 generic scan 升级）
    - compile surface 上的 `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED` 会被补成最终 compile blocker
    - supported property initializer island 上的 generic blocker 也被单独锚定到 compile surface
    - `DYNAMIC`、surface 外 subtree、以及同锚点重复 generic block 的去重行为稳定
- `FrontendAnalysisInspectionToolTest`
    - inspection 继续消费共享 `analyze(...)`，不会引入 `sema.compile_check`
    - inspection report 只呈现共享语义事实，不把 compile-only gate 误当成 inspection 诊断
- `FrontendScopeAnalyzerTest`
    - scope phase 会发布真实 `scopesByAst`，而不是空 side-table
    - inner class / nested lambda / multi-source-unit module 的 lexical scope graph 稳定
    - missing inner-class relation 只跳过坏 subtree，不扩大成整条 module 失败
- `FrontendInheritanceCycleTest`
    - inheritance cycle diagnostics 会跳过 cyclic class 与其依赖者
    - 其他合法 class 仍可继续发布到 module skeleton / registry
- `FrontendParseSmokeTest`
- `FrontendAnnotationParseBehaviorTest`
- `FrontendAnalysisDataTest`

历史定向验证命令（Windows 示例，不是当前覆盖范围的完整列表）：

```powershell
powershell -ExecutionPolicy Bypass -File script/run-gradle-targeted-tests.ps1 -Tests FrontendScopeAnalyzerTest,FrontendClassSkeletonTest,FrontendSemanticAnalyzerFrameworkTest,FrontendVirtualOverrideAnalyzerTest,FrontendAnnotationUsageAnalyzerTest,FrontendTypeCheckAnalyzerTest,FrontendAnalysisDataTest,FrontendParseSmokeTest,FrontendAnnotationParseBehaviorTest,FrontendClassSkeletonAnnotationTest,FrontendInheritanceCycleTest,GdScriptParserServiceDiagnosticManagerTest
```

---

## 5. 对后续工程的约定

1. interface/body/binder phase 必须继续沿用 shared `DiagnosticManager`，不要重新发明局部 diagnostics list 协议。
2. 后续 phase 若需要共享 side-table，必须优先通过 `FrontendAnalysisData` 承载，而不是在 analyzer 外单独追加参数。
3. 若调用方手工构造 `FrontendSourceUnit` 或换用 manager，须区分是否提供结构化 recovery、是否预填原始诊断；
   analyzer 可按 §2.4 恢复已知的 ERROR，不会为未提供的 parser recovery 虚构原始诊断。
4. binder 只消费 `scope` / shared resolver 返回的语义事实，并在 frontend 层归类 diagnostics；不要把 manager 下沉到
   `scope`。
5. 新增 unsupported / deferred feature 时，应继续复用 `DiagnosticManager` 和既有 category 规范，避免出现局部 TODO、局部
   list 或无分类 warning。
6. 若未来需要单独暴露 parse-phase 局部诊断视图，应新增明确的边界对象或 helper，而不是重新把 diagnostics 塞回
   `FrontendSourceUnit`。
7. 对普通源码错误，frontend phase 应优先采用“发诊断 + 跳过当前 subtree”的恢复策略；只有不可恢复 guard rail 才允许抛异常。
