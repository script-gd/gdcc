# FrontendTypeCheckAnalyzer 实现说明

> 本文档作为 `FrontendTypeCheckAnalyzer` 及其相邻 typed-contract / annotation-usage 工程的长期事实源，定义当前 phase 位置、输入输出合同、diagnostic owner、typed slot contract、property initializer 输入边界、utility void contract 与 `@onready` usage contract。本文档替代旧的实施计划与进度记录，不再保留阶段拆分、验收流水账或已完成任务日志。

## 文档状态

- 状态：事实源维护中（diagnostics-only type check、for-in header route-aware type-check 与 for body traversal、utility void normalization、Godot-compatible condition contract、property initializer boundary consumption与 `@onready` usage validation 已落地）
- 更新时间：2026-07-24
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/sema/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/**`
  - `src/main/java/gd/script/gdcc/frontend/scope/**`
  - `src/main/java/gd/script/gdcc/scope/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/analyzer/**`
- 关联文档：
  - `doc/module_impl/common_rules.md`
  - `frontend_rules.md`
  - `frontend_lowering_(un)pack_implementation.md`
  - `diagnostic_manager.md`
  - `frontend_top_binding_analyzer_implementation.md`
  - `frontend_chain_binding_expr_type_implementation.md`
  - `frontend_unary_binary_expr_semantic_implementation.md`
  - `frontend_variable_analyzer_implementation.md`
  - `frontend_visible_value_resolver_implementation.md`
  - `scope_analyzer_implementation.md`
  - `scope_type_resolver_implementation.md`
  - `doc/analysis/frontend_semantic_analyzer_research_report.md`
  - `doc/module_impl/backend/onready_class_implementation.md`
  - `doc/gdcc_type_system.md`
  - `doc/gdcc_low_ir.md`
- 明确非目标：
  - 不在这里新增 `FrontendAnalysisData` side table
  - 不在这里重做表达式求值、binding、member/call 解析或 scope 构建
  - 不做 suite merge 或完整 CFG 分析，缺少返回路径只按源码结构检查（§3.5）
  - 不在这里转正 parameter default、block-local `const`、class `const` 的正式 body 语义；脚本枚举成员（含跨类 `Other.State.IDLE` / `Other.IDLE`）由上游发布为 `RESOLVED(CONSTANT, int)` fact，本 analyzer 只消费其 int 事实、不新增诊断
  - `match` 形状校验已落地（bind 与多 pattern 互斥、字典 key 常量性）；EXPRESSION pattern 不设形状白名单；始终 walk 全部 section body，route-not-ready 不在这里发错
  - `lambda` body 遍历已落地：已 record lambda 经 `scanCallableExpression` 显式 re-entry 由 `handleLambdaExpression` walk body（以 `lambdaPlans()` 存在性为闸门，继承 enclosing callable 的 restriction/static context）；return slot 为 `FrontendLambdaPlan.returnType()`（nested resolve 入口一次解析的声明返回类型），return 不匹配或声明非 void/Variant 下的 bare `return` 走普通 `sema.type_check` 诊断；未记录 lambda（property initializer / parameter default）保持 fail-closed，不进入 body。match section 内的 lambda 现已记录，会进入 body 遍历
  - 不在这里实现或发布 `FrontendForIterationPlan`（它由 for-iteration resolution owner 发布）；type-check 只消费已发布 plan 做 route-aware header 校验（range arity / argument int slot / 显式 iterator element conversion）并遍历 for body，不重新推导 iterable route
  - 不在这里实现 property-side inference/backfill，也不在 type-check analyzer 内维护平行 implicit conversion 规则；`int -> float`、同维度 `Vector*i -> Vector*` 与 `StringName` / `String` 互转只通过 `frontend_implicit_conversion_matrix.md` 与 shared boundary helper 生效
  - 不在这里实现 frontend -> LIR 的 truthiness lowering 或 `@onready` 的 runtime / ready-time 语义

---

## 1. 当前职责与集成位置

### 1.1 主链路位置

当前 `FrontendSemanticAnalyzer` 的稳定顺序是：

1. skeleton
2. scope
3. variable inventory
4. top binding
5. local type stabilization
6. chain binding
7. expr typing
8. annotation usage
9. type check

每个 phase 结束后，`FrontendSemanticAnalyzer` 都会调用 `analysisData.updateDiagnostics(...)` 刷新共享诊断边界快照；`FrontendTypeCheckAnalyzer` 与 `FrontendAnnotationUsageAnalyzer` 都运行在已发布的 frontend 事实之上，而不是在自己的 analyze 过程中重新建模更早 phase 的语义。

### 1.2 当前职责

`FrontendTypeCheckAnalyzer` 当前只负责 diagnostics-only 的 typed contract：

- ordinary local 显式 declared initializer compatibility
- class property initializer compatibility
- bare `return` / `return expr` 与 callable return slot 的兼容性
- condition root 是否已经发布稳定 typed fact
- `for-in` header 的 route-aware contract：消费已发布的 `FrontendForIterationPlan`，校验 `RANGE_CALL` arity（1..3）与各 argument 进入 `int` slot、`INT_SHORTHAND` stop operand 进入 `int` slot、显式 iterator type 能接收 `semanticElementType`；其余 route 仅要求稳定 iterable 事实且不发 unsupported diagnostic。无论 route 一律遍历 for body
- property `:=` / 未声明显式类型 property 的 `sema.type_hint`

这里的 “稳定 typed fact” 当前已经包含 unary / binary 根节点：

- `UnaryExpression` 不再被默认视为 deferred gap
- `BinaryExpression` 不再被默认视为 deferred gap
- `not in` 已由 upstream owner 按复合规则 `not (lhs in rhs)` 发布 `RESOLVED(bool)` / `FAILED`（见 `frontend_unary_binary_expr_semantic_implementation.md` §4.4），type-check 直接消费该稳定 typed fact

`FrontendAnnotationUsageAnalyzer` 当前负责 diagnostics-only 的 annotation usage contract：

- `@onready` 只能用于 class property `var`
- owner class 必须派生自 `Node`
- `@onready` 不可用于 `static` property
- 同一 property 不允许重复 `@onready`
- `@tool` 只允许顶层 `SourceFile` 上的零参形式
- `@export*` 家族的 placement（仅 class `var` property）、static 拒绝、参数结构与类型兼容校验（完整合同见 `frontend_annotation_implementation.md` §5）

### 1.3 当前不负责

这两个 analyzer 当前都不负责：

- 发布新的 side table
- 回写已有 side table、property metadata 或 callable metadata
- 重新解析 member / call / expression type
- 把 upstream `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED` 结果改写成 type-check 自己的错误
- 实现 runtime timing、lowering 或 codegen 语义

---

## 2. 输入事实、输出与 diagnostic owner

### 2.1 依赖的已发布事实

当前 type-check / annotation-usage 工程稳定依赖以下输入：

- `moduleSkeleton`
- `scopesByAst()`
- `symbolBindings()`
- `resolvedMembers()`
- `resolvedCalls()`
- `expressionTypes()`
- `annotationsByAst()`
- skeleton 中冻结的 property / function / constructor metadata
- shared `ClassRegistry`

这里有两条 fail-fast 边界：

- 若 source file 对应的 `ClassScope` 尚未发布，analyzer 会抛异常，而不是把缺失 scope 当作可恢复 source error
- 若 type check 需要消费的 expression root 没有 `expressionTypes()` 条目，analyzer 会抛异常，而不是静默跳过

### 2.2 当前输出

当前 analyzer 只输出 diagnostics：

- `FrontendTypeCheckAnalyzer` 不创建也不更新新的 semantic side table
- `FrontendAnnotationUsageAnalyzer` 同样只发 diagnostic，不改写 annotation retention 或 property skeleton metadata

换言之，这里没有新的“typed facts table”；稳定 typed contract 仍然通过已发布的 `expressionTypes()` 与 skeleton/property metadata 消费。

### 2.3 当前 diagnostic owner

当前 owner / category 合同已经冻结为：

- `sema.type_check`
  - local / class property / return typed contract 的真实不兼容
  - severity 固定为 `error`
- `sema.type_hint`
  - property `:=` / 未声明显式类型 property 的手动显式类型提醒
  - severity 固定为 `warning`
- `sema.annotation_usage`
  - 已支持注解的 placement / owner-class / staticness / 参数结构 / 类型兼容非法用法（`@onready` / `@tool` / `@export*` 家族）
  - severity 固定为 `error`

以下 category 继续保持 upstream owner，不由 type-check/annotation-usage 重发：

- `sema.binding`
- `sema.member_resolution`
- `sema.call_resolution`
- `sema.expression_resolution`
- `sema.unsupported_*`
- `sema.deferred_*`

---

## 3. 当前 typed contract

### 3.1 稳定表达式事实规则

type-check 当前只消费稳定 expression fact：

- `RESOLVED`
- `DYNAMIC`

以下状态一律视为“保持 upstream owner”，当前 phase 直接跳过：

- `BLOCKED`
- `DEFERRED`
- `FAILED`
- `UNSUPPORTED`

这条规则的含义是：

- type-check 不负责解释 upstream 为什么失败
- type-check 只负责“当表达式已经稳定时，它是否满足 slot contract”
- 同一根源错误不得被翻译成第二条同级 `sema.type_check`

### 3.2 concrete-slot compatibility 的唯一入口

当前所有 concrete-slot compatibility 都必须统一复用：

- `FrontendAssignmentSemanticSupport.checkAssignmentCompatible(slotType, valueType)`
- 具体兼容矩阵以 `frontend_implicit_conversion_matrix.md` 为唯一真源

因此，local/property/return typed gate 不得直接手写 `Variant` 分支、`Nil -> object` 特判、或其他 widened conversion，也不得直接拿 `ClassRegistry.checkAssignable(...)` 替代 shared helper。若矩阵未来扩张，这里的 consumer 应随 shared helper 自动收敛，而不是再维护一份并行规则摘要。

### 3.3 ordinary local 显式 initializer

ordinary local initializer 当前合同是：

- 只检查带显式 declared type 的 ordinary local
- slot 从 `BlockScope` 已发布的 local inventory 中恢复
- RHS root 只有在 `RESOLVED` / `DYNAMIC` 时才进入 compatibility check
- 若 initializer root 为 `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED`，当前 phase 保持跳过

`:=` local 不在这里生成新的 compatibility diagnostic；local slot 推断由 `FrontendLocalTypeStabilizationAnalyzer` 在更早 phase 处理，assignment initializer / bare `TYPE_META` / true dynamic 等 fail-closed 场景继续保持最初登记的 `Variant`。

### 3.4 class property initializer 与 `sema.type_hint`

class property initializer 当前合同是：

- 只覆盖 `VariableDeclaration(kind == VAR && value != null)` 且 declaration scope 为 `ClassScope` 的支持岛
- property slot 从当前 declaring class 已发布的 skeleton metadata 中恢复
- 显式 declared property type 与稳定 RHS 不兼容时，发 `sema.type_check`
- property 使用 `:=` 或缺失显式类型，且 RHS 已稳定时，发 `sema.type_hint`

`sema.type_hint` 当前只表达：

- MVP 不会把 property `:=` 或 missing-type property 回写成真正推导出来的 property metadata
- 建议用户手动补显式类型，例如 `: int` 或 `: Variant`

当前 property metadata 仍保持：

- `:=` property -> `Variant`
- missing-type property -> `Variant`

type-check 不得把 warning 暗中升级成 metadata rewrite。

### 3.5 return contract

return contract 当前冻结为：

- callable return slot 直接消费 skeleton 已发布的 metadata
- constructor 与 `_init` 当前统一建模为 `void`
- `_init`（含 `ConstructorDeclaration`）与 `_static_init` 均禁止 `return expr`，不取决于返回槽类型。解析与语义检查共用同一错误归属，避免重复报告。
- 其他 `void` callable 的 `return expr` 发 `sema.type_check`
- bare `return` 只允许用于 `void` callable 或 return slot = `Variant` 的 callable
- bare `return` on `Variant` callable -> 语义上等价于返回 `nil`
- bare `return` on 非 `void` 且非 `Variant` callable -> `sema.type_check`
- bare `return` 的合法性判断不得借道 ordinary assignment compatibility
- `return expr` 只有在 RHS root 已稳定时才进入 compatibility check

因此：

- weak 未声明返回类型的 callable 与显式 `-> Variant` callable 都可以接受 bare `return`
- strict numeric / object / bool slot 不会因为 bare `return` 被误判为可接受
- `return null` 仍继续走 ordinary value compatibility，因此 object return slot 允许 `return null`，但不允许 bare `return`

返回槽既非 `void` 也非 `Variant` 的函数、内联 getter 和已记录 lambda 必须按以下结构规则返回。
同一规则也适用于显式 `-> Variant` 的具名访问器及覆盖方法、属性标注 `: Variant` 的内联 getter；
未标注的访问器、其他返回 `Variant` 的函数和 lambda 仍可走到末尾。合法的裸 `return` 只覆盖所在路径。
缺少返回路径时在 callable 上报 `sema.type_check`：`Not all code paths return a value.`。引擎虚方法覆盖和协程没有例外。

- 块内任一语句算返回，整个块就算返回。`return` 算返回，`if` 需要有 `else` 且所有分支都返回。
- `match` 的所有源码 section 都必须返回，并至少有一个无 `when` 的 section 含顶层 `_` 或 `var` 绑定。
  逗号列表中任一位置的 `_` 都算，容器内的通配和绑定不算。兜底之后的 section 仍检查。
- 循环（含 `while true`）、`assert(false)` 与 `await` 本身不算返回。不跨入嵌套 lambda 统计返回。
- 当前 callable 已有裸 `return` 错误或语句根受损时不再补报；其他 callable 仍独立检查。
- 解析器因缺少缩进体在所属声明或分支登记 `suite.body` 错误并保留空 `Block` 时，抑制当前 callable 的缺返诊断，不跳过作用域和其他语句。`if` 与 `else` 共用 `IfStatement` 作为恢复 owner。正常的 `pass` 不算缺体。

#### 属性访问器

内联访问器与属性初始化器分别进入。getter 返回槽取属性类型，setter 为 `void`。具名方法与覆盖方法仍用自己的签名。
`accessorsFor` 按当前实现确定属性和方向，嵌套 lambda 不继承这个身份。协程传播结束后按实现拒绝挂起，见 [await](frontend_await_implementation.md#82-协程标记)。

实例访问器中，显式 `self.x` 的首步解析到该属性时，getter 中作为值读取、setter 中作为直接赋值目标（含复合赋值）才报同方向错误，范围只包括 `self.x`。静态上下文已禁止 `self`，不再叠加同方向错误。
`self.x.y` 或 `self.x[i]` 作赋值目标时不检查其 `self.x` 前缀；下标表达式、赋值右值和作为调用接收者的 `self.x` 仍是值读取。

### 3.6 condition contract

condition 当前采用 Godot-compatible source contract：

- `assert`
- `if`
- `elif`
- `while`

这些 condition root 当前只要求：

- 已经在 `expressionTypes()` 中发布稳定 typed fact
- `publishedType` 非空

这意味着 unary / binary 的已发布结果会被 type-check 直接消费，而不是再按“表达式家族尚未实现”额外跳过。例如：

- `RESOLVED(bool)` 的 `!true`
- `RESOLVED(bool)` 的 `payload and 1`
- `RESOLVED(bool)` 的 `left == right`（object identity equality）
- `DYNAMIC(Variant)` 的 `not payload`

当前 type-check 不再把 condition 当作 strict `bool` slot 去做 assignment gate。也就是说：

- `RESOLVED(int)` condition 不会仅因非 `bool` 被 frontend 拒绝
- `RESOLVED(Variant)` / `DYNAMIC(Variant)` condition 也不会仅因非 `bool` 被 frontend 拒绝
- `DEFERRED` / `FAILED` / `BLOCKED` / `UNSUPPORTED` condition 保持 upstream owner
- compile mode 若仍需在进入 lowering 前拦截这类非 lowering-ready condition / step fact，
  owner 继续是 `FrontendCompileCheckAnalyzer`，而不是把它们改写成新的 `sema.type_check`

但 downstream 约束仍然存在：

- backend/LIR 的 control-flow 仍是 bool-only 边界
- truthiness / condition normalization 由 lowering 侧显式完成
- type-check 不得反向把 source frontend 收紧成 undocumented strict-bool dialect

### 3.6.1 assert message contract

与 condition 不同，`assert` 的可选 message 由 type-check 持有一条独立的 `sema.type_check` 合同：

- message root 必须已发布稳定 typed fact；`DEFERRED` / `FAILED` / `BLOCKED` / `UNSUPPORTED` 保持 upstream owner，不重复发错
- stable message 类型必须能**直接**赋值到 `String`：判定使用 backend `ClassRegistry.checkAssignable` 同规则，而不是通用 frontend boundary 矩阵。原因是 LIR `assert` 的 message 槽位被 backend 原样消费（`const godot_String*`），没有任何 pack/unpack 或 constructor 物化步骤；若放行矩阵的 `Variant -> String` unpack 或 `StringName -> String` 构造路由，只会在 backend fail-fast
- 当前合同不支持任意表达式的运行时字符串化

### 3.7 utility 空返回类型合同

与 type-check 紧邻的 shared contract 还包括：

- Godot utility metadata 缺失 `return_type` 时，shared consumer 统一把它解释为 `void`
- `ExtensionUtilityFunction.getReturnType()` 与 `ClassRegistry.findUtilityFunctionSignature(...)` 都遵守这条合同

这条合同的直接结果是：

- `print(...)` 等 bare utility call 可以稳定发布 `RESOLVED(void)`
- value-required site 会继续收到普通 typed diagnostic
- frontend pipeline 不再因为 `return_type == null` 在 expr typing / visible-value 相关回归中提前崩溃

### 3.8 for-in header contract

`handleForStatement(...)` 与 `handleWhileStatement(...)` 共用 executable-depth 与 published-fact guard，并在 iteration plan 已发布后检查 for header。route 与 semantic element type 的唯一事实源是已发布的 `FrontendForIterationPlan`；type-check 不重新扫描 AST 推导 plan。普通 iterable 的静态可迭代性诊断与 plan 构造共同复用 `FrontendForLoopSupport.classifyIterableSemantics(...)`，避免“元素类型”与“是否可迭代”采用两套规则。

header 校验按 `route()` 分流：

- `RANGE_CALL`：bare `range(...)` 的 argument 数量必须是 1..3，否则在 range call 上发 arity diagnostic；每个 present argument 必须能进入 `int` slot（走 `checkAssignmentCompatible(GdIntType.INT, argType)`），不兼容时在对应 argument 位置发 diagnostic。callee / call root 不被当作 ordinary call。literal 或动态 `step == 0` 是合法空 range，不在 type-check 阶段阻断。
- `INT_SHORTHAND`：单个 stop operand 必须能进入 `int` slot（隐式 `0` start 与 `1` step 是 lowering 常量，不参与 type-check）。
- 其余 route（当前 `GENERIC_VARIANT`，以及保留的专用 route）：先要求 iterable 已发布稳定 typed fact，再通过统一分类器判定。`StaticIterable` 正常通过；`DynamicIterable`（当前 `Variant` / `Object`）保留 runtime-open；`NonIterable` 在 iterable expression 上发 `sema.type_check` `Unable to iterate on value of type "X"`。静态未知或已有 upstream `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED` 事实时不追加诊断。

与 route 无关地，显式 iterator type 必须能接收 `semanticElementType`：

- `plan.declaredIteratorTypeRef() != null` 时校验 `checkAssignmentCompatible(exposedIteratorType, semanticElementType)`（`declaredIteratorTypeRef` 为源码 `TypeRef`，null 表示无显式注解）。
- `for i: float in range(3)` 经 `int -> float` intrinsic cast 兼容，不报错（由 `checkAssignmentCompatible` / `determineFrontendBoundaryDecision` 判定为 `ALLOW_WITH_INTRINSIC_CAST`）。
- `for i: String in range(3)` 不兼容，在 `iteratorType` 上发 diagnostic。
- 推断 iterator（无显式 type）镜像 `semanticElementType`，无需 conversion 校验。

body traversal 与 route 解耦：无论 route 是 known、generic 还是仍被 compile gate 阻断，`handleForStatement(...)` 一律调用 `walkSupportedExecutableBlock(forStatement.body())`。route classification 只影响 header / iterator conversion diagnostic，不会使 for body 再次成为 deferred / unsupported boundary。因此 for body 内的 ordinary local initializer、nested for、return 等现有 type-check statement handler 全部生效。

不可迭代 hard type 的诊断同样不改变这条边界：plan 仍以 `GENERIC_VARIANT` + `semanticElementType=Variant` 发布，body 仍继续遍历。`Variant`、`Object` 与静态未知类型不发该诊断；若 iterable expression 已由 upstream owner 发布不稳定状态，type-check 保留原诊断 owner，不重复包装。

missing iteration plan 视为 upstream phase boundary 未被遵守，fail fast（与 `requirePublishedExpressionType` 一致），不静默跳过 header。

---

## 4. Property initializer 输入边界

### 4.1 当前支持岛

property initializer 当前只是 frontend body-phase 的最小支持岛，不是完整 member-initializer semantic domain：

- 只覆盖 class body 中的 `var` initializer
- class `const` initializer 仍不属于正式 body support surface
- shared `Scope.resolveValue(...)` / `resolveFunctions(...)` / `resolveTypeMeta(...)` 只负责候选查找，不自动等价于“initializer 可以合法消费该成员”

### 4.2 当前边界合同

当前 initializer boundary 已冻结为：

- 不支持访问当前实例层级可达的 non-static property / method / signal / `self`（唯一例外：合法 `@onready` initializer 内显式表达式 receiver 的实例成员后缀，按句法 direct-self 边界放行，见 `frontend_node_literal_implementation.md` §3.3）
- 允许 literal、普通表达式子树、global callable、type-meta static route、继承链上的 static member 等非当前实例依赖

owner 分工固定为：

- bare identifier / bare callee / `self` 的首个 boundary -> top-binding owner
- chain suffix / explicit route 的首个 boundary -> chain-binding owner
- expr typing 与 type check 只传播上游 status，不重发第二条同级错误

因此 type-check 对 property initializer 的当前职责只是：

- 读取已发布的 property slot
- 读取已发布的 expression root status
- 对稳定 RHS 做 slot compatibility 或 type hint
- 对 upstream `BLOCKED` / `UNSUPPORTED` / `DEFERRED` / `FAILED` 保持跳过

### 4.3 当前测试锚点与后续检查项

当前回归已经覆盖：

- direct / inherited instance property、method、signal 的 boundary
- direct / inherited type-meta route
- direct / inherited suffix route
- 允许的 static helper 与 global utility callable

若后续继续调整 property initializer boundary，优先补以下 receiver-sensitive 回归：

- 显式 `TYPE_META` route 在同名静态遮蔽下的行为
- 继承静态 value route 的正向样本
- “同一 receiver 家族中静态成员允许、实例成员封口” 的并行锚点

---

## 5. `@onready` usage contract

当前 `@onready` 的实现范围需要分层理解：

- skeleton phase 保留 annotation retention
- `FrontendAnnotationUsageAnalyzer` 做 placement validation
- ready-time 执行模型由 backend 实现（构造期默认值分流 + ready-time apply 双入口），完整合同见 `doc/module_impl/backend/onready_class_implementation.md`

当前合法性规则固定为：

- 只能用于 class property `var`
- owner class 必须派生自 `Node`
- 不可用于 `static` property
- 同一 property 不允许重复 `@onready`

frontend 侧职责边界保持 diagnostics-only：

- `_ready()` timing、delayed evaluation、dependency ordering 不属于本 analyzer 的语义面
- frontend 不实现 `@onready` lowering / runtime codegen；这些已由 backend 的 ready-time apply 合同承担

也就是说，frontend 侧合同只覆盖 retention + usage validation；ready-time 执行模型的事实源是 `doc/module_impl/backend/onready_class_implementation.md`。

---

## 6. 测试锚点

当前与本事实源直接相关的核心测试包括：

- `FrontendTypeCheckAnalyzerTest`
  - local / property / return typed contract
  - bare `return` 仅允许 `void` / `Variant`，并继续区分 `return null` 与 bare `return`
  - property `:=` / missing-type `sema.type_hint`
  - `void` utility 进入 value-required slot 的显式错误
  - Godot-compatible condition contract
  - property initializer upstream boundary 的 skip 语义
  - for-in header route-aware contract：range arity（`range()` / `range(1,2,3,4)` 报错、`range(1,2,0)` 合法）、动态/字面量 boundary 与 step 的 `int` slot 校验、generic route 不发 unsupported、显式 iterator type 接收 raw element（`float` 兼容 / `String` 拒绝）、for body / nested for / return traversal、bare-range for body 上游 assignment+call boundary regression
- `FrontendAnnotationUsageAnalyzerTest`
  - `@onready` owner-class / staticness / placement validation
- `FrontendSemanticAnalyzerFrameworkTest`
  - phase 顺序与 diagnostics boundary refresh
- `ClassRegistryTest`
  - utility 空 `return_type` -> `void` shared contract
- `FrontendVisibleValueResolverTest`
  - `print(...)` 相关崩溃回归已恢复为正常 resolver contract 测试
- `FrontendTopBindingAnalyzerTest`
- `FrontendChainBindingAnalyzerTest`
- `FrontendExprTypeAnalyzerTest`
  - property initializer boundary 的上游 owner 与 direct/inherited route 行为

这些测试锚定的是“当前合同”；后续若扩大支持面，必须先改合同，再改测试，再改实现，不能只靠改测试吞掉语义漂移。

---

## 7. 当前未完成项与后续接线约束

当前仍明确未完成的工程包括：

- property-side inference / metadata backfill
- frontend -> LIR 的 truthiness / condition normalization
- parameter default、block-local `const`、class `const` 的正式 body semantics
- `match` 形状校验已落地；ARRAY / DICTIONARY 的 compile-ready lowering 已闭环（route-A 门闩链，见 `frontend_match_statement_implementation.md`）
- for-in route-aware type-check 已落地：`handleForStatement(...)` 消费 `FrontendForIterationPlan` 校验 range arity / argument int slot / int shorthand stop / 显式 iterator element conversion，并遍历 for body。已注册 route 的 compile gate / CFG / body lowering 已闭环；`OBJECT_CUSTOM` 仍未注册 lowering contract。完整合同见 `frontend_for_range_loop_implementation.md`

后续工程若继续扩展本区域，必须遵守以下约束：

1. type-check 继续保持 diagnostics-only，不新增 side table。
2. slot compatibility 继续只走 `FrontendAssignmentSemanticSupport.checkAssignmentCompatible(...)`，具体 conversion 支持面继续以 `frontend_implicit_conversion_matrix.md` 为唯一真源。
3. property initializer boundary 继续保持 upstream owner 单一责任，不把 boundary 错误重新翻译成 type-check 错误。
4. condition source contract 与 downstream bool-only lowering contract 必须同时写清楚，不允许再次出现“代码 strict bool、文档默认兼容 GDScript、backend 另有要求”的分叉。
5. `@onready` 的 frontend usage validation（本文档 §5）与 ready-time 执行模型（`onready_class_implementation.md`）必须继续分层记录；两层合同分别由 frontend analyzer 与 backend 承担，不得混写。

---

当前 `FrontendTypeCheckAnalyzer` / `FrontendAnnotationUsageAnalyzer` 已进入长期维护阶段。后续若继续扩张 typed contract、initializer semantic domain 或 annotation runtime 语义，应以本文档记录的 owner 边界、输入事实、共享 helper 真源与 downstream 接线约束为准，而不是恢复旧的阶段性实现假设。
