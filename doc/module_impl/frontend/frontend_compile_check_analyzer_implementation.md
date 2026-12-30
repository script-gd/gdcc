# FrontendCompileCheckAnalyzer 实现说明

> 本文档作为 `FrontendCompileCheckAnalyzer` 的长期事实源，定义 compile-only final gate 的入口合同、compile surface、显式 AST 封口清单、generic published-fact blocker、diagnostic owner、去重规则，以及 compile / inspection / 未来 LSP 的分流边界。本文档替代此前的规划性记录，不保留阶段流水账或已完成任务日志。

## 文档状态

- 状态：事实源维护中（compile-only final gate、for route-aware compile policy、显式 AST 封口、generic published-fact blocker、signal/method-reference feature-specific RESOLVED blocker、shared/compile 分流边界与 SuiteResolver stable facts 已落地；lambda 与合法 await compile gate 已按 published facts 解封）
- 更新时间：2026-11-24
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/sema/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `doc/module_impl/frontend/**`
- 关联文档：
  - `doc/module_impl/common_rules.md`
  - `frontend_rules.md`
  - `diagnostic_manager.md`
  - `frontend_chain_binding_expr_type_implementation.md`
  - `frontend_signal_support.md`
  - `frontend_lambda_implementation.md`
  - `frontend_node_literal_implementation.md`
  - `frontend_match_statement_implementation.md`
  - `frontend_unary_binary_expr_semantic_implementation.md`
  - `frontend_type_check_analyzer_implementation.md`
  - `frontend_analysis_inspection_tool_implementation.md`
  - `doc/gdcc_low_ir.md`
- 明确非目标：
  - 不在这里实现 frontend -> LIR lowering
  - 不在这里实现 `assert` 的 lowering 或 backend 语义
  - 不在这里为任何已识别表达式补 lowering（`PreloadExpression`、`GetNodeExpression`、`ArrayExpression` / `DictionaryExpression` / `ConditionalExpression` 等均已 compile-ready，lowering 合同见各自事实源文档）
  - 不在这里把 compile-only blocker 反向回灌到 shared semantic / inspection / 未来 LSP 路径
  - 不在这里改写上游 analyzer 的 diagnostic owner，也不新增新的 semantic side table

---

## 1. 角色与入口合同

### 1.1 当前入口分工

当前 `FrontendSemanticAnalyzer` 冻结为两个入口：

1. `analyze(...)`
   - 共享 frontend 语义入口
   - 负责发布 skeleton/scope/variable、interface/body suite、shared semantic publication 与 diagnostics-only phase 的 frontend facts / diagnostics snapshots
   - body semantic facts 只来自 `FrontendSuiteResolver` 的 per-owner patch transaction；shared analyzer 不再提供 legacy whole-phase body publication bypass
   - 不保证 lowering-ready
2. `analyzeForCompile(...)`
   - compile-only 入口
   - 先运行共享 semantic pipeline
   - 再运行 `FrontendCompileCheckAnalyzer`
   - 最后刷新最终 diagnostics snapshot

inspection 与未来 LSP 必须继续消费共享 `analyze(...)`，而不是隐式继承 compile-only gate。

### 1.2 当前职责

`FrontendCompileCheckAnalyzer` 当前只负责 diagnostics-only final gate：

- 读取已经发布的 frontend 事实
- 先把上一份 snapshot 中的阻断性语义诊断及同代未覆盖的 parser 错误恢复到当前 `DiagnosticManager`，再冻结供本轮去重使用的 upstream 视图（见 §5.3）
- 对 compile mode 仍不可接受的 surface 发出 `sema.compile_check`
- 不创建新的 side table
- 不改写已有 side table
- 不改变 upstream diagnostic owner
- 不承担 lowering、runtime 或 codegen 语义

它的角色是“进入 lowering 前的最终封口”，不是新的 body analyzer。

### 1.3 lowering 前置条件

未来 frontend -> LIR lowering 的合法前置条件固定为：

1. 调用 `analyzeForCompile(...)`
2. 检查 `DiagnosticManager.hasErrors()` 或 `FrontendAnalysisData.diagnostics().hasErrors() == false`
3. 仅在没有 error 的前提下继续进入 lowering

这里的 “error” 不只包含 `sema.compile_check`：

- upstream shared semantic 已发布的 source error（例如 `sema.variable_binding`）同样必须阻止进入 lowering
- compile gate 一般不应为了已有 source error 再补第二条 `sema.compile_check`
- lowering-only fact 缺洞中的“warning 也要阻断编译”不再写死在单个分支里；compile gate 必须通过静态 category 配置判断：
  - 哪些 non-error diagnostic 仍然属于 compile blocker
  - 哪些 upstream category 与 `sema.compile_check` 不冲突，因此不参与去重抑制

共享 `analyze(...)` 的结果不能直接视为 lowering-ready。公开批量 `API.compile` 另有解析早退：`CompileTaskRunner` 对源单元解析完毕后若已有 `ERROR`，直接返回 `FRONTEND_FAILED`，不运行语义/lowering 路径。这里的 recovery replay 合同仍适用于对已解析单元调用 `analyzeForCompile(...)` 或用既有分析数据单独调用编译门。

---

## 2. Compile Surface

### 2.1 当前允许扫描的 surface

compile gate 当前只扫描未来 lowering 会实际消费的 surface：

- supported executable body
- supported property initializer island
- 已接受 parameter default 表达式根（`walkCallableBody(...)` 中对每个 `parameter.defaultValue() != null` 且已发布 `expressionTypes` 的根显式 `walkExpression()`；纯字面量默认没有 call facts，`resolvedCalls` 不是必需条件）

compile gate 可以沿 callable body、支持岛 property initializer 与已接受 parameter default 根继续递归表达式子树，并据此建立 compile anchor。对 property initializer 而言，这条 compile surface 的 downstream 已经固定为 `PROPERTY_INIT` CFG/body lowering 与真实 `init_func` helper materialization，而不是停留在 shell-only scaffold。parameter default 根的 downstream 是 `PARAMETER_DEFAULT_INIT` synthetic shell lowering（见 `frontend_parameter_default_implementation.md` §4.2/§4.3）。

### 2.2 当前显式跳过的区域

以下区域继续保留 upstream owner，不被 compile gate 重新深入：

- 被参数默认值 sweep 拒绝的 parameter default 子树（从未发布 facts 的根结构性跳过；子树 range 跨度内已存在阻断性上游诊断的根同样整体跳过——无论拒绝锚在根、内层 step 还是 await/容器包装根，该 island 一律视为 upstream-owned，不再 walk，避免静默 BLOCKED 内层或包装根失败事实在其它 range 上被重复包装）
- 未记录 lambda（property initializer / parameter default / skipped subtree 中缺 published `FrontendLambdaPlan` 的 `LambdaExpression`）
- statement 位置的裸 lambda（`ExpressionStatement(LambdaExpression)`）由 parser 首报、suite 提供语义保底；手工 executable suite 中的嵌套 `FunctionDeclaration` / `ConstructorDeclaration` 另由 top binding guard 拒绝。两类都不进入 callable lowering（见 [Lambda 合同](frontend_lambda_implementation.md)）。
- block-local `const` 的 initializer 不走运行期表达式扫描；其声明需要已发布的常量事实（§5.2）。
- missing-scope / skipped subtree

这条边界的目的不是“少报错”，而是避免 compile gate 把已经被上游明确封口的恢复域重新打平成 lowering surface。被标注的受损语句（例如 `for in arr:`）始终先按 skip 处理；结构健康的 `ForStatement` 才进入 route-aware policy。结构健康的 `MatchStatement` 读取 `matchPlans()`，`WILDCARD` / `BINDING` / `LITERAL` / `EXPRESSION` / `ARRAY` / `DICTIONARY` 六 route 全部放行并重扫 facts。

**已记录 lambda**（supported executable body 内、`lambdaPlans()` 已发布且 body 已发布的 `LambdaExpression`）同样不属于跳过集合：compile gate 会把它放上 compile surface 并像普通 executable block 一样递归扫描其 body facts。缺 published plan / body 的 lambda 保持 fail-closed（见 §3.3）。

---

## 3. 显式 AST Compile-Block 清单

### 3.1 statement 级封口

`AssertStatement` 已从显式封口列表移除：compile gate 对 `assert` 只做 `markCompileSurfaceNode` 并 `walkExpression` 其 condition 与可选 message，不再发出 `sema.compile_check`。

保持不变的两条事实：

- frontend 已经识别并正常遍历 `assert`
- shared type-check 继续把 `assert` condition 当成普通 source condition 处理（Godot-compatible truthiness，不回退为 strict-bool）；message 的 String 可赋值校验由 shared type-check 持有（见 `frontend_type_check_analyzer_implementation.md` §3.6）

`ForStatement` 使用 route-aware compile policy（不再使用无条件 for root blocker）：

- compile gate 读取已发布的 `forIterationPlans()`，并以 `ForLoweringContractRegistry.get(plan.route())` 判定 route 是否 compile-ready。
- contract 非 null 的 route 放行（以 registry 为准，含 `RANGE_CALL` / `INT_SHORTHAND` / `GENERIC_VARIANT`）：mark owning `ForStatement`（同时即 iterator declaration key 与 iteration plan fact 的 side-table key）、walk `plan.sourceOperands()`（iterable / range arguments）并进入 body 重扫 published facts。
- contract 为 null 的 route（如 `OBJECT_CUSTOM`）在 owning `ForStatement` root 发 route-not-ready `sema.compile_check` `error`，说明缺少已注册的 lowering route，而不是 `FOR_SUBTREE` unsupported；不进入 body。
- 缺失 iteration plan 属于上游 phase 边界被破坏，fail-fast 抛异常，不伪装成普通 compile block。
- route-not-ready blocker 复用统一去重合同：同一 `ForStatement` anchor 已有 upstream error 时不再补发同级 `sema.compile_check`。
- shared `analyze(...)` 不包含该 policy；只有 `analyzeForCompile(...)` 会按 route readiness 决定 for 是否进入 lowering。
- 该 policy 只消费已发布的 iteration plan 与 lowering contract registry，不控制 iterator inventory、completeness certificate 或 child-suite dispatch。
- hard non-iterable 的 shared `sema.type_check` 诊断不改变 compile policy：compile gate 仍只按 `plan.route()` 查询 lowering contract。若同一 `ForStatement` 已有 upstream `sema.type_check` error，route-not-ready blocker 继续按统一去重合同省略。

### 3.2 declaration 级处理

脚本类 `static var` declaration 已从显式 compile-block 清单移除：shared semantic 发布的
static property metadata 由 lowering/backend 直接承接（共享 backing 存储 + 两段式全局
static 初始化，见 `frontend_static_var_implementation.md`）。

类级 `var`（实例或 static）的初始化器与访问器独立检查。存在支持的初始化器时，
`VariableDeclaration` 进入 compile surface，初始化器只递归扫描 `value()`。
实例或静态属性的自定义端全为内联时，按绑定和已发布的作用域进入各自的函数体，
包括嵌套 lambda；另一个端可以省略。访问器体不属于初始化器。
全部自定义端均为具名时，接受通过共享语义检查的绑定，包含需要转换的签名和非 `void` setter。
具名函数和覆盖方法在普通函数声明处检查一次，不沿属性引用再次进入函数体。
签名与属性不完全一致或访问器名被当前目标引擎祖先的非方法成员占用时，后端为实例属性注册生成适配函数；
静态属性不注册，直接调用声明类的静态访问器。普通成员冲突诊断不变。
混写或缺失有效绑定的自定义端在各自的访问器节点上拒绝编译。某端已有同范围的
`sema.class_skeleton` 错误时，该端不再报 `sema.compile_check`。最近父实现有歧义时，
未绑定的具名引用通过 `propagatedFailureOrigins()` 指向本类覆盖方法，编译门只保留该方法上
已报告的错误。仅有来源记录而没有上游错误时，缺失绑定仍会阻止编译。
另一端或无关派生方法上的错误不抑制本端的编译诊断。

### 3.3 expression 级封口

正常支持的表达式不再因 AST 家族整体被拦截；除此之外，受损跳过根和 `RecoveredInfixExpression` 会在进入普通扫描前剪枝，只在没有活跃恢复覆盖、且该子树内也没有冲突的阻断诊断时补 compile blocker（§5.2）。缺成员名的 `MissingAttributeStep` 不等同于跳过整个链；允许保留可定型的接收者前缀。

`GetNodeExpression` 不属于显式 compile-block 列表：shared semantic 在 Node 派生类非 static 函数体、已记录 lambda 与合法 `@onready` property initializer 中发布 `RESOLVED(Node)`，generic scan 放行；static / 非 Node 派生的 FAILED 由上游 `sema.expression_resolution` 持有，gate 去重不重复发；其余 property initializer 中的 `$`/`%` 仍为 DEFERRED，由 generic scan 升级为 `Expression remains deferred ...` 形态 compile error（见 `frontend_node_literal_implementation.md`）。

`PreloadExpression` 不属于当前显式 compile-block 列表：shared semantic 要求字符串字面量路径并发布 `RESOLVED(Resource)`（非字面量由 `sema.expression_resolution` 持有失败事实，generic published-fact scan 自然阻断），CFG/body 经 `OpaqueExprValueItem` 由专用 processor 改写为 `load_static "@GlobalScope" "ResourceLoader"` + `call_method "load"` 指令对，backend singleton + ENGINE 实例 dispatch 已闭环。类级 `const X = preload(...)` 不在此列：class-constant 工作流整体不在 MVP 范围（见 `frontend_rules.md`），维持既有拦截。

脚本枚举成员/枚举组（含跨类限定访问 `Other.IDLE` / `Other.State.IDLE`）同样不属于显式 compile-block 列表：上游发布 `RESOLVED(CONSTANT, int)` 成员 fact 与枚举组 Dictionary fact，不命中 compile blocker，generic scan 放行（见 `frontend_enum_implementation.md`）。

`ArrayExpression` / `DictionaryExpression` 不属于当前显式 compile-block 列表：shared semantic 发布 `FrontendContainerLiteralPlan`，CFG/body 经 `ContainerLiteralItem` 发射 `construct_container_literal`，backend `ContainerLiteralInsnGen` 已闭环（见 `frontend_container_literal_implementation.md`）。

`LambdaExpression` 不再无条件形态级封口，而是按 published plan 分流：

- **已记录 lambda**（`lambdaPlans()` 含该节点且 body 已发布）：放上 compile surface 并递归扫描 body facts（与普通 executable block 相同）。`construct_lambda` lowering 合同、合成 `_lambda_<k>` 函数与 C backend 均已落地（见 `frontend_lambda_implementation.md`）。
- **未记录 lambda**（缺 published plan）：即使出现在 scan 可达位置也保持 fail-closed，若上游已在同一 exact range 发布冲突诊断，则不重复补发。按 §2.2 已剪掉的根（如被拒绝的参数默认值）不重新进入此检查。
- lambda body 内的 `match` 走与外层相同的 route-aware policy：`WILDCARD` / `BINDING` / `LITERAL` / `EXPRESSION` / `ARRAY` / `DICTIONARY` 六 route 全部放行并重扫 facts，不再由上游 `sema.unsupported_binding_subtree` 持有。

`AwaitExpression` 不再拥有专用 compile blocker。合法 await root 与 operand 进入普通
published-fact scan；operand 顶层已解析的 coroutine call（instance 或 static，见
`frontend_await_implementation.md` §8）只在 await-position 获得豁免。operand 内嵌套的
coroutine call、非 await value-position 的 coroutine call，以及 lambda/property initializer 等
既有 fail-closed 边界继续阻断。compile gate 只消费 `FrontendAwaitCoroutineAnalyzer` 发布的稳定
coroutine/type facts，不重新分类 await。

`TypeTestExpression` 不属于当前显式 compile-block 列表：shared semantic 发布 `RESOLVED(bool)` + `typeTestTargets()`，body lowering 发射统一 `is_instance_of` / 常量 bool，backend `IsInstanceOfInsnGen` 分派 + runtime helpers 已落地。

`CastExpression` 同样不属于当前显式 compile-block 列表：shared semantic 发布 `RESOLVED(targetType)` 与 `sema.unsafe_cast` / `sema.type_check` diagnostic，body lowering 按 `ExplicitCastDecision` 发射 assign / pack / `builtin_cast` / `object_cast`，backend generator 与 runtime helpers 已闭环（见 `frontend_cast_expression_implementation.md`）。

`ConditionalExpression` 已不属于当前显式 compile-block 列表：shared semantic 发布双臂合并类型（binary 式 root 重持有诊断），CFG value 语境走 branch-result merge、condition 语境走纯控制流展开，body lowering 经 `merge_write` boundary 物化，e2e 已闭环（见 `frontend_conditional_expression_implementation.md`）。compile gate 现在只要求三元及其子树的 published facts 处于 lowering-ready 状态，未稳定 fact 仍由 generic `scanExpressionTypeCompileBlocks` 兜底阻断；arm/root 的 upstream error 经 exact-range 冲突去重覆盖，不再补发 `sema.compile_check`。

short-circuit `BinaryExpression(and/or/&&/||)` 当前已经从显式 compile-block 列表中移除：

- shared semantic 路径继续稳定发布 `and/or` 的 typed fact
- dedicated frontend CFG short-circuit lowering 已能同时覆盖 condition-context 与 value-context
- compile gate 现在只要求这类表达式的 published facts 处于 lowering-ready 状态，而不再额外按 AST root 封口

compound assignment 现在已经离开 compile-only blocker 列表：

- shared semantic、frontend CFG read-modify-write shape 与 executable-body body lowering 都已接通
- compile mode 不再因为 AST root 是 compound assignment 而额外报 `sema.compile_check`
- 这类 route 现在与 ordinary supported expression 一样，只依赖 published fact 是否 lowering-ready

constructor route 当前也不再属于 compile-only blocker：

- `.new(...)` 与 bare direct builtin constructor 的 shared semantic publication 已稳定进入 `resolvedCalls()`
- body lowering 与 backend `construct_object` 已闭合，engine / builtin / gdcc zero-arg constructor 都可继续下沉
- GDCC 带参 constructor 仍有独立 guard：识别已发布的 GDCC `CONSTRUCTOR` 加非空实参，不以状态为前提。按文件扫描并剪掉 skipped/恢复 infix 子树，但可以检查被拒默认值内已发布的 constructor fact。专用 blocker 可以与 `sema.call_resolution` 并存；重入同一 manager 仍不重复生成相同诊断（§5.2）。

这些错误不表示：

- parser 不支持该语法
- source grammar 非法
- shared semantic 路径必须把它们改判成 `unsupported_expression_route`

### 3.4 当前消息语义

显式 AST compile-block 的消息必须显式表达：

- frontend 已识别该构造
- 当前是 compile-only 临时封口
- 解除条件是 lowering/backend ready

这样调用方和维护者才能区分：

- source-level 不支持
- semantic contract 失败
- compile-only 临时阻断

---

## 4. Generic Published-Fact Compile Gate

### 4.1 当前扫描的 side table

compile gate 当前会在 compile surface 上扫描以下已发布事实：

- `expressionTypes()`
- `resolvedMembers()`
- `resolvedCalls()`
- `symbolBindings()`（仅用于 Phase 0 起的 feature-specific bare value-reference blocker；不改变 generic status scan）
- `slotTypes()`
- `constantFacts()`（可达的局部 `const` 声明）

### 4.2 当前 blocker 状态

以下状态当前一律视为 compile blocker：

- `BLOCKED`
- `DEFERRED`
- `FAILED`
- `UNSUPPORTED`

以下状态当前显式跳过：

- `RESOLVED`
- `DYNAMIC`

`DYNAMIC` 继续保留为 frontend 已接受的 runtime-open 事实，而不是 lowering 尚未实现的缺口。

generic status scan 之外，compile gate 还保留一组 **RESOLVED feature-specific blocker**（结构同 `shouldBlockParameterizedGdccConstructor`，必须放在 `isCompileBlocking` 短路之前）：

- `resolvedMembers()` 中 RESOLVED 的 Dictionary 实例 method-reference（`METHOD && BUILTIN && receiverType instanceof GdDictionaryType`）以及 builtin type-meta static method-reference（`STATIC_METHOD && ownerKind == BUILTIN`）
- 已放行：signal 值读取、`.emit` / `.connect` / `.disconnect`、Object/self `METHOD`、非 Dictionary builtin instance、GDCC/engine static、bare utility 值读取。作为 surface `CallExpression.callee()` 的 identifier 必须排除，以免误伤合法 bare method / static / utility 调用
- static-context / type-meta signal 仍由 generic `UNSUPPORTED`/`BLOCKED` scan 拦截
- 这些 blocker 只发 `sema.compile_check`，不改写 shared `analyze(...)` / inspection 已发布的 RESOLVED facts

`symbolBindings()` 本身还键 `LiteralExpression` / `SelfExpression`；bare blocker 只消费 `IdentifierExpression`，不得按 `GdSignalType` / `GdCallableType` 猜测局部变量。

显式 `self` assignment-target prefix 的 published fact 也属于 generic scan 的正式输入：

- 合法 `self.<property> = value` 中，prefix `SelfExpression` 应已发布为 `RESOLVED(current class object type)`，compile gate 不产生额外 diagnostic。
- static context、property initializer boundary 等非法上下文中，prefix `SelfExpression` 可能发布为 `BLOCKED` / `FAILED`；compile gate 可以消费该 fact，但不得把已有 upstream source error 改写成 assignment-root 级 generic blocker。
- 如果未来出现没有 upstream owner 的 non-lowering-ready `SelfExpression` fact，compile gate 的兜底 anchor 必须保持在具体 `SelfExpression`，而不是外层 assignment root。

这条 blocker 合同当前对 unary / binary 已经产生直接效果：

- 已稳定发布的 eager `UnaryExpression` / `BinaryExpression` 不会再因为“表达式家族尚未实现”被 compile gate 误封口
- `RESOLVED` eager unary / binary 与 `DYNAMIC` eager unary / binary 一样，都不会命中 generic compile blocker
- object/nil equality 与 object identity equality 在 shared semantic 发布 `RESOLVED(bool)` 后，compile gate 不得再把它们当作 not lowering-ready
- object/object ordering 继续由上游 `sema.expression_resolution` 发布 `FAILED`，compile gate 消费该 fact，不新增独立 diagnostic 类别
- `and/or` 虽然也会在 shared semantic 路径发布稳定 typed fact，但它们属于独立的显式 AST compile-block，而不是 generic published-fact blocker
- `not in` 已由 upstream 按复合规则发布 `RESOLVED(bool)`（非法配对为 `FAILED`，见 `frontend_unary_binary_expr_semantic_implementation.md` §4.4），不再被 compile gate 阻断
- `ConditionalExpression` 已不再依赖显式 AST compile-block：它与 unary/binary 一样只依赖 published fact 是否 lowering-ready（见 `frontend_conditional_expression_implementation.md`）

### 4.3 当前 compile anchor 规则

当前 compile anchor 规则冻结为：

1. member/call published fact 直接锚定到对应 step
2. expression published fact 默认锚定到 expression 自身
3. `AttributeSubscriptStep` keyed `expressionTypes()` 直接锚定到 step 自身
4. 若 `AttributeExpression` 的终端是属性、调用、`MissingAttributeStep` 或 `UnknownAttributeStep`，且该 step 在 compile surface 上，则优先锚定终端 step

这条规则的目标是让 compile-only blocker 尽量贴近未来 lowering 的消费点，并避免：

- outer `AttributeExpression`
- terminal member/call step

在同一个 lowering anchor 上各报一条 generic blocker。

### 4.4 当前 fail-fast 边界

compile gate 当前对 shared publication 不变量保持 fail-fast：

- `expressionTypes()` 必须以 `Expression` / `AttributePropertyStep` / `AttributeCallStep` /
  `AttributeSubscriptStep` / `MissingAttributeStep` / `UnknownAttributeStep` 为 key
- `resolvedMembers()` 必须以 `AttributePropertyStep` 为 key
- `resolvedCalls()` 必须以 `AttributeCallStep` 或 bare `CallExpression` 为 key
- compile gate 启动前，对每个 source file 都必须已经发布 scope graph

`expressionTypes()` 的这条合同还有一个容易被忽视但已经冻结的含义：

- 下游消费者不得再假定它是 “只以 `Expression` 为 key 的 side table”
- `entrySet()` 既不是全部 `Expression` 的全集，也不是 expression-only 视图
- 任何 generic scan / debug dump / helper API 若要处理 `expressionTypes()`，都必须显式接受
  这些 step key；允许失败标记进入诊断扫描不等于允许运行期 lowering

这些 guard rail 属于实现协议损坏，不属于普通源码错误。

---

## 5. Diagnostic Owner 与去重规则

### 5.1 当前 category

compile gate 当前统一使用：

- `sema.compile_check`

其语义固定为：

- owner：`FrontendCompileCheckAnalyzer`
- severity：`error`
- 作用：阻止不 lowering-ready 的 frontend surface 继续进入编译

### 5.2 当前最小必要去重

当前去重规则冻结为：

1. 先做显式 AST compile-block
2. 再做 generic published-fact scan
3. 同一 anchor 若已被显式 pass 处理，generic pass 直接跳过
4. 普通新 blocker 只在同文件、同 exact range 的上游诊断确实冲突时让位（阻断性且不在不冲突配置中）
5. 若某个 upstream diagnostic category 被登记为“不冲突无需去重”，则该 category 触发的 compile blocker 允许与 `sema.compile_check` 共存
6. `handledAnchors` 按本轮 node identity 去重；若算出的 gate 诊断已在入口索引中五字段完全相同，也不重复追加

受损子树和默认表达式用独立的**包含范围**规则：在没有活跃 recovery 覆盖的前提下，还要检查同文件、完整落在该根范围内的冲突 blocker，才决定是否补发损伤 blocker 或进入已发布的默认值表达式。不能把这个判断扩展为普通新 blocker 的去重规则。GDCC 带参 constructor 的专用封口不采用普通的 range 冲突抑制，但仍遵守本轮 anchor identity 和 exact 诊断去重。

这里的重点不是“让 compile gate 完全安静”，而是：

- 保留 upstream owner
- 避免 compile-only route 在同一 source point 上制造无意义双报
- 对被静态配置登记的 non-error blocker，仍然把 warning 级事实缺洞升级成真正的 compile blocker

当前静态配置至少包含：

- non-conflicting upstream category map
  - `sema.variable_slot_publication`
- non-error blocking category set
  - `sema.variable_slot_publication`

static property initializer subtree 与普通 property initializer 一样递归扫描：嵌套在其中的
仍被封口的表达式（如 property initializer 内保持 DEFERRED 的 `GetNodeExpression`）会正常收到各自的
`sema.compile_check`，不再存在 declaration 级短路。

对 direct explicit-self assignment target 还额外保持一条窄去重规则：

- 若 `self.<property> = value` 的 assignment root non-lowering-ready fact 只是传播左侧 prefix `SelfExpression` 的同一 blocking status，且该 `SelfExpression` exact range 已经有 upstream blocking diagnostic，generic scan 必须跳过 assignment-root 级 `sema.compile_check`。
- 这条去重只覆盖 plain `=`、单步 `AttributePropertyStep`、base 为显式 `SelfExpression` 的 direct property assignment；assignment value type incompatibility、value-required assignment、以及真正 root-owned failure 仍由 root 自身负责。
- 该规则不改变 `resolvedMembers()` / `resolvedCalls()` 的通用扫描合同，也不把 property-initializer 普通 member/call blocker 静默吞掉。

对 `CastExpression` / `TypeTestExpression` 还额外保持一条 value-operand 传播去重规则：

- 若 cast / type-test root 的 non-lowering-ready fact 只是传播其 `value` operand 的同一 blocking status，generic scan 必须跳过 root 级 `sema.compile_check`。
- 判定条件：operand exact range 已有 upstream blocking diagnostic；或 operand 在 compile surface 上携带相同 `status + detailReason` fact（自身会在 operand anchor 被扫描）。
- 该规则覆盖 `missing as int`、`missing is int` 与链式 `(missing as int) as float` 等 dependency-propagated 场景；真正 root-owned cast/type-test failure（如未知 target type / `is null`）仍由 root 自己的 upstream diagnostic 负责，exact-range 去重继续生效。
- 这条按值操作数匹配的窄回退不同于通用来源检查。后者消费 `propagatedFailureOrigins()`：对应 recovery 活跃时让位；否则仅在 `primaryAnchor` 不同于当前 report anchor，且在同文件有冲突 blocker 或位于本文件 compile surface、会由自身检查时让位。不凭 `FAILED` 或有来源记录就静默，未被实际选中的失败也不能为另一依赖提供锚点。
- 例如超界整数的失败来源为数字 token，`const BAD = +9223372036854775808` 只保留该 token 的诊断；没有同一来源可接管的 `const BAD = [1]` 保留常量求值错误和声明级 compile blocker。见 [一元表达式与整数边界](frontend_unary_binary_expr_semantic_implementation.md) §3.4。

### 5.3 精确重放与扫描视图

1. 用当前 manager 在入口时已有的诊断建立精确索引，再从 `analysisData.diagnostics()` 重放尚未存在的**阻断性上游语义诊断**（`ERROR` 及静态登记的 non-error blocker）。相等必须匹配 category、severity、message、source path、range 五字段；同范围不同消息不合并。不从旧 snapshot 重放普通 `parse.*` 或 `sema.compile_check`；若原始 parser 错误已在当前 manager 活跃，也不另重放其 semantic claim。
2. `ensureUncoveredParseDiagnosticsReported(...)` 按同代源单元恢复缺失的原始 `ERROR`（含 standalone 无 owner）。活跃原诊断或该 recovery identity 的活跃 claim 可覆盖；只保存了 claim、当前 manager 未覆盖时仍须恢复，且重放不改写 claim。`parseFailed` 单元单独按文件恢复 `parse.internal`：当前已有该文件的 `parse.internal` `ERROR` 就不补发，否则从先前 snapshot 取原异常诊断，确实没有才用通用消息。详见 [诊断管理](diagnostic_manager.md)。
3. 完成以上两步才冻结 upstream 诊断视图。后续扫描用 §5.2 的**同文件、同范围与冲突性**判断是否补普通 blocker，不要求五字段完全相等。本轮新 gate 诊断不加入该视图，不能遮住随后检查；入口已存在的相同 gate 诊断仍按五字段防止重入重复。

---

## 6. compile / inspection / LSP 分流

当前已经冻结的分流边界是：

- compile-only error 不会进入默认共享 `analyze(...)`
- `FrontendCompileCheckAnalyzer` 可以在 inspection / 未来 LSP 路径中完全不启用
- compile mode 与 inspection/LSP mode 至少在“是否追加最终编译闸门”这一点上已经可分离

本模块当前不解决 shared semantic 里其他 `error` 级 diagnostics 在未来 LSP 中是否需要进一步降级的问题。那是独立工程，不属于这里的职责范围。

---

## 7. 解除 compile-only 封口的前提

只有在以下条件全部满足后，才允许把某个节点从显式 compile-block 清单中移除：

1. frontend -> LIR lowering 已实现
2. 目标节点对应的 lowering / control-flow / ownership 合同已在文档中冻结
3. backend 已能消费该 lowering 结果
4. targeted tests 已覆盖：
   - happy path
   - failure path
   - diagnostics / owner / lifecycle 边界（若相关）
5. 本文档、`frontend_rules.md`、`diagnostic_manager.md` 已同步更新

这条规则同样适用于：

- `ForStatement`（route-aware compile policy：`ForLoweringContractRegistry` 中已注册的 route 放行并进入 body 重扫；未注册 route 在 statement root 拦截；已注册 route 的 CFG/body lowering 已落地，见 `frontend_for_range_loop_implementation.md`）
- `PreloadExpression`

`GetNodeExpression` 已从显式 compile-block 列表移除（函数体、已记录 lambda 与合法 `@onready` initializer 的 `RESOLVED(Node)` 放行，其余 property-init DEFERRED 边界经 generic scan 升级，见 `frontend_node_literal_implementation.md`）。
`TypeTestExpression` 已从显式 compile-block 列表移除（见 `frontend_is_type_test_implementation.md`）。
`CastExpression` 已从显式 compile-block 列表移除（见 `frontend_cast_expression_implementation.md`）。
`ArrayExpression` / `DictionaryExpression` 已从显式 compile-block 列表移除（见 `frontend_container_literal_implementation.md`）。
`ConditionalExpression` 已从显式 compile-block 列表移除（见 `frontend_conditional_expression_implementation.md`）。
`LambdaExpression`（已记录、published plan + body）已从无条件形态级 compile-block 移除并纳入 compile surface；未记录 lambda 仍 fail-closed（见 `frontend_lambda_implementation.md`）。
脚本类 `static var` declaration 已从显式 compile-block 清单移除（见 `frontend_static_var_implementation.md`）。
`AssertStatement` 已从显式 compile-block 清单移除（compile gate 放行 + truthiness 归一化 + backend `gdcc_assert_failed` 闭环）。

在满足这些条件之前，它们都必须继续由 compile-only gate 拦截，而不是因为“frontend 已识别”就提前放行。

---

## 8. 测试与回归基线

当前 compile gate 的关键行为由以下 targeted tests 锁定：

- `FrontendCompileCheckAnalyzerTest`
  - GetNode / Preload / Array / Dictionary / Cast / TypeTest / Conditional 不再按整类拦截；GetNode 的剩余边界（非 `@onready` property initializer DEFERRED）由 generic published-fact scan 升级
  - short-circuit binary 不再被 compile gate 误封口
  - object/nil equality 与 object identity equality 不再触发 compile blocker
  - object/object ordering 继续由上游 `sema.expression_resolution` 阻断，不新增 `sema.compile_check`
  - signal 值读取、`.emit`、`.connect/.disconnect`、Object/self `METHOD`、非 Dictionary builtin 实例、GDCC/engine 静态与 bare utility 值读取已放行；仍拦截 Dictionary 实例 method-ref 与 builtin type-meta static method-ref；callee-exclusion 与 `Signal`/`Callable` 局部变量不被类型猜测误伤
  - generic side-table blocker
  - property initializer island 上的 generic blocker
  - shared-anchor 去重
  - surface 外 subtree 跳过
  - `DYNAMIC` 不误判为 blocker
  - `ConditionalExpression` 已放行：支持面三元零 `sema.compile_check`；FAILED 臂 binary 式 root 重持有（arm + root 各一条 `sema.expression_resolution`，exact-range 去重零 compile_check）；void 臂仅 root 一条 `sema.unsupported_expression_route` 压掉 compile_check
  - `assert` 继续保持 shared condition contract；已离开 compile-only 拦截列表，释放面上的 assert 不再产生 `sema.compile_check`
  - cast / type-test value-operand 传播去重：`missing as int` / `missing is int` / 链式 `(missing as int) as float` 不在 root 补 `sema.compile_check`
  - cast / type-test root-owned target failure 仍由 `sema.expression_resolution` 持有，exact-range 去重后无 root `compile_check`
  - for route-aware compile policy：按 registry 放行或在未注册 route 的 owning statement 报错；受损 `for in arr:` 只保留解析错误，健康后继仍发布 facts
  - 缺成员名链的终端锚点、`value as + 1` 受损根、合法显式续行的 `:=`、超界与普通不支持局部常量的诊断对照
  - lambda compile gate：`sig.connect(func(): ...)` 直接实参放行（无 `compile_check`/unsupported）；已记录 lambda body 内 `$`/`%` 与 `preload`、`assert` 均 compile-ready，递归扫描不发 blocker；property-initializer / parameter-default 未记录 lambda 保持 fail-closed（上游 unsupported owner 持有，不补发 `compile_check`）；lambda body 内 `match` 六 route 全部放行，不再由 `unsupported_binding_subtree` 持有
- `FrontendSemanticAnalyzerFrameworkTest`
  - `analyze(...)` 与 `analyzeForCompile(...)` 的分离
  - compile gate 在 type-check 之后执行
  - `analyzeForCompile(...)` 的最终 diagnostics snapshot 会包含 compile-only blocker
- `FrontendCompileCheckRecoveryTest` / `FrontendErrorRecoveryIntegrationTest`
  - 精确语义重放、无 owner 错误、失败单元原异常保留；manager 交换不改写已有 claim；专用 constructor blocker 重入和上游调用错误并存
- `ApiCompileDiagnosticsTest`
  - 解析错误在 task 早退；语法健康但不具备 lowering 条件时沿用语义或 gate 错误，不生成产物
- `FrontendAnalysisInspectionToolTest`
  - inspection 继续走共享 `analyze(...)`
  - inspection report 不会混入 `sema.compile_check`

这些测试的目标不是覆盖所有上游 analyzer，而是把 compile-only gate 的入口边界、阻断范围和 shared/compile 分流写死在仓库里。

---

## 9. 当前局限

当前实现仍明确依赖以下后续工程：

- frontend -> LIR lowering 入口必须强制使用 `analyzeForCompile(...)`
- lowering 在继续前必须检查 `diagnostics().hasErrors() == false`
- `GetNodeExpression` 的函数体与已记录 lambda 路径已完成 sema（`RESOLVED(Node)` + static/非 Node `FAILED`）、CFG/body lowering（`literal_node_path` + `self` 上溯 `Node` 的 `assign` + `call_method "get_node"`）与 backend ENGINE dispatch 闭环，compile gate 不再保留表达式级显式拦截（非 `@onready` property initializer 的 DEFERRED 边界仍由 generic scan 封口）；`PreloadExpression` 已完成 sema 字面量校验、compile gate 放行、CFG/body lowering（ResourceLoader singleton 调用对改写）与 backend 闭环；`assert` 已完成 compile gate 放行、CFG/body lowering 与 C backend 闭环；`ArrayExpression` / `DictionaryExpression`、`TypeTestExpression`、`CastExpression` 与 `ConditionalExpression` 已完成 shared semantic、CFG/body lowering 与 backend 闭环；`for` 已注册 route 的 CFG/lowering 已落地，compile gate 为 route-aware policy（registry 已注册 route 放行，`OBJECT_CUSTOM` 等未注册 route 发 route-not-ready blocker）；已记录 `LambdaExpression` 的 shared semantic、`construct_lambda` lowering 与 C backend 已闭环，compile gate 按 published plan 放行并递归扫描 body

若未来需要为 LSP 单独呈现 compile-only blocker，正确方向仍是：

- 继续保留 shared `analyze(...)`
- 由 compile caller 额外选择是否运行 compile gate

而不是把 compile-only 阻断逻辑重新分散回上游每个 analyzer。
