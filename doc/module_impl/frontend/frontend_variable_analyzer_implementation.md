# FrontendVariableAnalyzer 实现说明

> 本文档作为 `FrontendVariableAnalyzer` 的长期事实源，定义当前职责边界、已发布 variable inventory 语义、诊断与恢复合同、deferred 边界，以及后续 binder / visible-value 工程必须遵守的接线约束。

## 文档状态

- 性质：长期事实源
- 最后校对：2026-08-18（compile gate 已按 published plan 解封；本 analyzer 仍只负责 inventory，capture 声明处类型由 nested suite resolution 填充）
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/sema/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `src/main/java/gd/script/gdcc/frontend/scope/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/**`
- 关联文档：
  - `doc/module_impl/common_rules.md`
  - `doc/module_impl/frontend/frontend_rules.md`
  - `doc/module_impl/frontend/diagnostic_manager.md`
  - `doc/module_impl/frontend/scope_architecture_refactor_plan.md`
  - `doc/module_impl/frontend/scope_analyzer_implementation.md`
  - `doc/module_impl/frontend/frontend_visible_value_resolver_implementation.md`
  - `doc/module_impl/frontend/scope_type_resolver_implementation.md`
  - `doc/analysis/frontend_semantic_analyzer_research_report.md`
- 明确非目标：
  - 不在这里实现完整 frontend binder / body
  - 不在这里写入 `symbolBindings()` 或表达式类型 side-table
  - 不在这里实现成员解析、调用解析或 use-site declaration-order 可见性
  - 不在这里求值 block-local `const`
  - 不在这里填充 lambda capture 的声明处类型（`Variant` 占位的替换发生在 nested suite resolution 入口）
  - 不改变 shared `Scope` lookup 协议

---

## 1. 当前职责与集成位置

### 1.1 主链路位置

当前 `FrontendSemanticAnalyzer` 的稳定顺序是：

1. `FrontendClassSkeletonBuilder.build(...)`
2. `analysisData.updateModuleSkeleton(...)`
3. `analysisData.updateDiagnostics(...)`
4. `FrontendScopeAnalyzer.analyze(...)`
5. `analysisData.updateDiagnostics(...)`
6. `FrontendVariableAnalyzer.analyze(...)`
7. `analysisData.updateDiagnostics(...)`
8. `FrontendInterfacePhase.analyze(...)`
9. `FrontendSuiteResolver.resolve(...)`

这意味着：

- `FrontendVariableAnalyzer` 只运行在 skeleton 与 scope graph 已发布之后
- 它消费 `moduleSkeleton`、`diagnostics` 与 `scopesByAst`
- 它不会重建 scope graph，而是就地 enrich 已发布的 `CallableScope` / `BlockScope`
- 它发布的是 interface/body pipeline 的 inventory 前置条件；body 事实不再由 shared analyzer 的 legacy whole-phase owner bypass 回填，而是由 SuiteResolver 的 statement-local owner procedures 通过 per-owner patch transaction 导出

### 1.2 当前职责

`FrontendVariableAnalyzer` 当前冻结负责：

- 把 `FunctionDeclaration` / `ConstructorDeclaration` 参数写入对应 `CallableScope`
- 把 supported executable subtree 中的普通局部 `var` 写入对应 `BlockScope`
- 为每个 `ForStatement` 在其 `FOR_BODY` scope 发布 iterator binding，并遍历 body 发布 ordinary local inventory
- 为每个 `MatchSection` 在其 `MATCH_SECTION_BODY` scope 发布 pattern bind（含数组/字典嵌套 `var x`）作为 `LOCAL` inventory，baseline 恒 `Variant`
- 为 supported executable body 内的 `LambdaExpression` 绑定完整 inventory：parameter -> lambda `CallableScope`、body local -> `LAMBDA_BODY` scope、capture 名（`Variant` 占位类型 + `sourceDeclaration`）-> lambda `CallableScope`
- 对当前明确不支持的 variable-inventory 来源发出显式 error，避免静默跳过
- 对 duplicate / shadowing / target scope kind mismatch 发布恢复性 diagnostic，并保持其他 subtree 继续处理

`FrontendVariableAnalyzer` 明确不负责：

- block-local `const` 的求值与使用处绑定（见 [const 合同](frontend_const_implementation.md) §6）
- 参数默认值表达式的类型/绑定分析
- 局部变量 initializer 的类型推断
- use-site 可见性结论

---

## 2. 当前已发布的 variable inventory

### 2.1 已写入的绑定

当前生产代码已经稳定写入以下 binding：

- `FunctionDeclaration` parameter -> owning `CallableScope`
- `ConstructorDeclaration` parameter -> owning `CallableScope`
- `PropertyBlockAccessor` 的 setter 参数 -> 自身 `CallableScope`
- function / constructor / inline accessor body 中的普通局部 `var` -> body `BlockScope`
- supported nested executable block 中的普通局部 `var` -> 对应 `BlockScope`
- `ForStatement` iterator -> 对应 `FOR_BODY` scope，declaration identity 为 owning `ForStatement`
- for body 中的普通局部 `var` -> 对应 `FOR_BODY` scope
- lambda parameter -> lambda `CallableScope`
- lambda body 中的普通局部 `var` -> `LAMBDA_BODY` scope
- lambda capture 名 -> lambda `CallableScope`（`Variant` 占位类型，`sourceDeclaration` 指向外层绑定声明；`self` capture 的 declaration 为 enclosing 非 lambda callable 节点）

当前支持写入 ordinary local `var` 的 `BlockScopeKind` 为：

- `FUNCTION_BODY`
- `CONSTRUCTOR_BODY`
- `PROPERTY_ACCESSOR_BODY`
- `BLOCK_STATEMENT`
- `IF_BODY`
- `ELIF_BODY`
- `ELSE_BODY`
- `WHILE_BODY`
- `FOR_BODY`
- `LAMBDA_BODY`
- `MATCH_SECTION_BODY`

### 2.2 当前不写入的绑定

block-local `const` 由本 analyzer 发布 `CONSTANT` inventory（见 [const 合同](frontend_const_implementation.md) §6.1）。

需要明确区分：

- class property / class const / 脚本枚举常量与命名枚举组不属于本 analyzer 的 callable-local inventory；脚本枚举常量已由 skeleton 常量表 + `ClassScope` 常量索引发布（见 `frontend_enum_implementation.md`）；class-level `const` 见 [const 合同](frontend_const_implementation.md) §5
- lambda capture 的名字与 `sourceDeclaration` 已写入 scope，但其声明处类型不在本阶段填充；scope 上的 `CAPTURE` 绑定保持 `Variant` 占位，且 `FrontendAnalysisData.lambdaPlans()` 在本 analyzer 完成后仍为空

### 2.3 与 `FrontendAnalysisData` 的关系

当前 analyzer 的 side-table 合同是：

- 直接 enrich 已发布的 scope 对象
- 不改写 `scopesByAst` 的图结构
- 不写 `symbolBindings()`
- 不写 `expressionTypes()`
- 不写 `resolvedMembers()`
- 不写 `resolvedCalls()`

因此当前可消费的事实是：

- parameter / local declaration inventory 可通过 scope 对象查询
- 但 bare `Scope.resolveValue(...)` 仍只代表 declaration inventory，不代表 use-site 可见性真相

---

## 3. 类型规则

### 3.1 声明类型解析入口

内联 setter 参数没有独立的类型标注，直接使用已绑定属性的类型。其他参数与 ordinary local `var` 通过 `FrontendDeclaredTypeSupport.resolveTypeOrVariant(...)` 解析声明类型。

稳定规则为：

- `typeRef == null` -> `Variant`
- `typeRef.sourceText().trim().isEmpty()` -> `Variant`
- 共享规则从已解析的 `TypeRef` 识别 `:=`，两符号之间允许 GDScript 空白、注释或续行。命中时以 `Variant` 初始登记。
- 其他显式类型文本 -> 走严格 declared-type 解析
- declared-type 解析失败 -> 发出 `sema.type_resolution` warning，并回退到 `Variant`

### 3.2 `:=` 初始登记与类型稳定化分工

这里必须冻结一条事实：

- `:=` 的目标语义是“分析右侧表达式类型，并据此确定变量类型”
- `FrontendVariableAnalyzer` 只负责把推断类型 local 以 `Variant` 作为初始类型写入 `BlockScope`
- 真正的局部变量 slot 类型稳定化由后续 `FrontendLocalTypeStabilizationAnalyzer` 在 top binding 之后、chain binding 之前按 source order 完成
- assignment initializer、bare `TYPE_META` ordinary-value initializer、true dynamic 与 unsupported/deferred/failed initializer 都保持最初登记的 `Variant`

后续工程不得把变量清单阶段最初登记的 `Variant` 误解释成语言层面的最终类型结论。

### 3.3 参数默认值

若 `Parameter.defaultValue() != null`：

- source function 参数：不再发诊断、不分析默认值表达式、照常登记参数 binding；默认表达式的语义分析与 `defaultValueFunc` 元数据由 `FrontendParameterDefaultMetadataOwner` 在 suite 阶段统一负责（`frontend_parameter_default_implementation.md` §3.1）
- constructor / `_init` 参数：永久非目标，不进入该 owner 的 sweep，维持既有拒绝路径
- lambda 参数：维持 fail-closed —— 发出 `sema.unsupported_parameter_default_value` error，不分析默认值表达式，照常登记参数 binding

---

## 4. 遍历与 scope-targeting 合同

### 4.1 入口来源

当前 analyzer 只从 `FrontendModuleSkeleton.sourceClassRelations()` 中已接受的 source file 出发。

对每个 accepted source file：

- 顶层 `SourceFile -> ClassScope` 记录必须已经存在
- 若不存在，视为 phase-order / side-table guard rail 破坏，直接抛异常

### 4.2 当前遍历策略

当前实现使用 declaration-directed `ASTWalker`，并显式控制可进入的 subtree：

- `SourceFile.statements()`
- `ClassDeclaration.body().statements()`
- `FunctionDeclaration`
- `ConstructorDeclaration`
- 类属性的 `PropertyBlockAccessor`
- supported executable `Block`
- `IfStatement` / `ElifClause` / `elseBody`
- `WhileStatement`

需要特别注意：

- binder 主遍历不会把 arbitrary expression subtree 当作 local-binding 域
- lambda inventory 由 boundary reporter 在扫描 callable body 时发现并回调 `bindLambdaInventory` 完成（binder 主遍历不下钻表达式，因此 return / initializer 内的 lambda 也能到达）；`MatchStatement` 使用专用 pattern-bind / section-body inventory path；`ForStatement` 使用专用 iterator/body inventory path
- 同一 callable 内的 local binding 先于 boundary reporter 扫描执行，保证 lambda capture 推导时外层 local 已就位
- unsupported feature-boundary error 由独立的 boundary reporter 扫描 callable body 后补发

### 4.4 lambda inventory 管线

`bindLambdaInventory` 对单个 lambda 的处理顺序固定为：

1. bind 当前 lambda 的 parameters
2. 走 `walkSupportedExecutableBlock` bind body ordinary locals
3. boundary reporter 扫描 body：跳过 block-local `const` initializer，并递归 bind 嵌套 lambda（post-order，嵌套 lambda 的 capture plan 先于外层完成）；match 已由主 walker 绑定，reporter 不再封口
4. 用 `LambdaCaptureSourceScanner` 按源码顺序收集 body 内的 capture 相关事件：bare `IdentifierExpression` 使用点（绑定到 use-site scope）、直接嵌套 lambda、显式 `SelfExpression`；跳过嵌套 lambda / block-local `const` subtree，match 内名字正常进入 capture 规划
5. 经 `FrontendLambdaCapturePlanner` 推导 own-use capture，再按事件顺序合并嵌套 lambda 的 transferred capture（同名首次出现者胜）。从创建子 lambda 的实际作用域起查，按子 lambda 表达式起点判断声明顺序；若来源是中间层自己的参数或局部（包括子块局部），传递在该层终止
6. `self` 处理：显式 `SelfExpression`、隐式 instance member（bare identifier 命中 enclosing class 的 PROPERTY / SIGNAL / method overload）、或任一嵌套 lambda 已捕获 `self` 时，生成名为 `self` 的 leading capture；static enclosing callable 不合成 `self` capture
7. 通过守卫式 `defineCapture` 写入 scope：同名 CAPTURE 且同 sourceDeclaration 幂等跳过；与既有 param / capture 冲突发 `sema.variable_binding` 并跳过，绝不把用户源码打到 `IllegalArgumentException`

本阶段写入的 capture 一律使用 `Variant` 占位类型；`FrontendAnalysisData.lambdaPlans()` 不发布任何占位 plan。

### 4.3 executable-context 判定

`supportedExecutableBlockDepth` 当前是稳定实现细节，其语义为：

- `0`：当前遍历位置不在允许写入 callable-local inventory 的 executable block 中
- `> 0`：当前遍历位置已经进入 function / constructor body 或其支持的嵌套 executable block

这条约束保证：

- class body 中的成员声明不会被误判成 block local
- 普通 `Block` / `if` / `elif` / `else` / `while` 只有在 callable body 之下才会参与 local binding

---

## 5. 诊断与恢复合同

### 5.1 允许抛异常的 guard rail

只有以下情况允许 fail-fast：

- `moduleSkeleton` 尚未发布
- diagnostics boundary 尚未发布
- accepted source file 在 variable analyzer 启动时缺少顶层 `SourceFile -> Scope` 记录

这些都属于 framework 不变量损坏，而不是普通源码错误。

### 5.2 feature-boundary error

当前对“已识别但当前不支持”的 variable-inventory 来源统一发 error：

- `sema.unsupported_parameter_default_value`
  - 仅 lambda 参数默认值维持该 fail-closed 边界；source function 参数默认值已由 `FrontendParameterDefaultMetadataOwner` 接线

这些 error 的目标是防止“代码库已识别但当前未实现”的变量来源静默穿过后续 lowering。

### 5.3 恢复性 error

当前恢复性 error 统一收口为 `sema.variable_binding`，覆盖：

- duplicate parameter
- duplicate local in the same block
- 局部声明遮蔽可见形参或外层局部名，包括跨 lambda 边界的冲突
- lambda capture 与既有 callable slot（parameter / capture）冲突
- supported declaration 的 target scope kind mismatch

恢复规则固定为：

- 诊断当前 declaration
- 同一层重名时跳过新 declaration 的写入；跨层冲突的恢复绑定见下文
- 保留先前已发布的合法 binding
- 继续处理同一 module 中其他 subtree
- 对 duplicate / shadowing local，diagnostic message 还必须显式携带：
  - 当前 declaration range
  - 冲突 declaration range（若已有 declaration 可回溯到 AST）
  - enclosing callable / block 语义归属
- source path

For iterator 与 parameter、外层 local 或 body local 冲突时仍发布 `sema.variable_binding`，但会保留以 owning `ForStatement` 为 declaration identity 的 iterator recovery binding。普通源码重名不能制造缺失 iterator index/baseline 的结构洞；后续 body resolver 因此仍可继续，并由原始合法 binding 保持冲突可见性。

lambda 内局部声明命中外层同名绑定时，错误阻止代码生成，但本块仍登记该声明供恢复。
否则后续读可能误捕获外层值，或因缺失槽再次报错。`match` 绑定也保留在本 section，
与同函数内的冲突恢复一致。普通函数内已有的 `var` / `const` 遮蔽仍跳过新声明。

### 5.4 缺 scope 记录的语义

若某个 parameter/local declaration 缺少 `scopesByAst` 记录，当前解释固定为：

- 优先视为前序 recovery 已跳过该 subtree
- 当前 analyzer 跳过该 declaration
- 不重复制造新的 diagnostic

这条规则是为了避免重复噪声，并保持前序 recovery 的封口语义。

---

## 6. 当前冻结的语义约束

### 6.1 局部重名与 lambda 边界

`var`、`const`、`for` 迭代名和 `match` 模式绑定不可遮蔽可见的形参或外层局部名。
普通函数、构造器和内联访问器沿用同一 callable 内的检查。lambda 还沿词法祖先查到外围函数、构造器或内联访问器，
跨越任意层 lambda，不进入类或全局作用域。lambda 形参只在本 callable 中检查重名，可与外层同名，
此时不捕获该外层名字。这些规则与 Godot 4.5.2、4.8 一致。

登记 lambda 时外围块已经遍历完毕。`firstVisibleBodyBinding` 和捕获查找共用声明顺序过滤：
`var` / `const` 必须在内层声明开始前结束。因此初始化目标本身、后续局部声明不冲突；
兄弟块和兄弟 lambda 不在祖先链上。`for` 和 `match` 绑定只在各自发布的块内可见。

### 6.2 这不是 use-site visibility

当前 analyzer 交付的是 declaration inventory，而不是 use-site visibility。

因此后续工程必须遵守：

- 不能直接把 `scope.resolveValue(...)` 当作 binder 的最终 use-site 结果
- declaration-order、自引用 initializer、future declaration provenance 等问题必须交给 `frontend.sema.resolver.FrontendVisibleValueResolver`

---

## 7. 对后续工程的约束

### 7.1 binder 接线约束

后续 frontend binder 若要消费 parameter/local inventory，必须同时满足：

- use-site 位于已发布 inventory 的有效 executable subtree 中
- declaration-order 可见性通过 `frontend.sema.resolver.FrontendVisibleValueResolver` 处理
- deferred subtree 被当作 `DEFERRED_UNSUPPORTED`，而不是当作正常 miss

### 7.2 新 lexical boundary 的维护要求

若未来新增新的 executable/local-binding boundary，必须同步更新：

- `FrontendScopeAnalyzer`
- `FrontendVariableAnalyzer`
- 相关测试
- 本文档

否则就会重新引入“scope graph 已有、inventory 却未同步”的静默偏差。

### 7.3 后续待接线能力

后续最直接的增量工作包括：

- lambda 参数默认值的真实语义接线（source function 参数默认值已转正）

---

## 8. 稳定测试锚点

当前与本文档直接对应的测试锚点主要在：

- `FrontendVariableAnalyzerTest`
  - parameter/local 正向写入
  - for iterator、body local、nested for 与冲突恢复 binding
  - lambda parameter / local / capture 正向写入、嵌套 lambda capture 传递、`self` capture（显式 / 隐式 / static 抑制）
  - lambda 局部跨层冲突及恢复、同名形参截断转捕获、lambda 内 match 正向 inventory、property-initializer lambda 不绑定、capture 与 `self` 参数冲突恢复
  - unsupported feature-boundary error
- duplicate / shadowing / kind mismatch 负向路径
- duplicate / shadowing local 详细 diagnostic message 锚点
  - missing scope recovery

需要额外保持与 `FrontendVarTypePostAnalyzer` 的边界一致：

- variable analyzer 继续拥有 duplicate / shadowing 的首条 source error owner
- 若同一 declaration 后续因为 inventory reject 而无法发布 `slotTypes()`，`FrontendVarTypePostAnalyzer` 允许额外补一条 `sema.variable_slot_publication` warning
- 这条 warning 不是新的 variable-binding owner，它只负责解释 lowering-only fact 为什么缺洞
- `FrontendSemanticAnalyzerFrameworkTest`
  - `scope -> variable` 主链路顺序
  - diagnostics snapshot refresh

后续改动若改变上述行为，必须同步更新本文档，而不是只改测试预期。
