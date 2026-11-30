# FrontendLoopControlFlowAnalyzer 实施记录

> §2、§4 是现行合同。§1、§3、§5–6 保留引入 analyzer 时的背景与实施记录；其中早于 parser 0.7.2 的诊断归属不代表现状。

## 文档状态

- 状态：已完成，事实源维护中
- 最后更新：2026-11-24
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/**`
  - `src/test/java/gd/script/gdcc/frontend/sema/analyzer/**`
  - `doc/module_impl/frontend/**`
- 关联文档：
  - `doc/module_impl/common_rules.md`
  - `doc/module_impl/frontend/frontend_rules.md`
  - `doc/module_impl/frontend/diagnostic_manager.md`
  - `doc/module_impl/frontend/frontend_compile_check_analyzer_implementation.md`
  - `doc/module_impl/frontend/frontend_lowering_cfg_pass_implementation.md`
- 明确非目标：
  - 不在这里实现 `break` / `continue` 的 lowering
  - 不在这里修改 compile-only `FrontendCompileCheckAnalyzer` 的职责边界
  - 不在这里实现 for iteration planning 或 lowering；已记录 lambda 是 callable boundary，本 analyzer 只重置 loop depth。`match` 已穿透 walk 且不重置 loop depth（body 内 `break` / `continue` 隶属外层循环）
  - 不在这里新增 side table 或改写已有 side table 结构

---

## 1. 问题背景

引入该 analyzer 之前，shared semantic pipeline 没有专门检查 `break` / `continue` 的使用位置是否合法。

这带来两个直接问题：

- 源码中的非法 `break` / `continue` 可能在 frontend shared analyze 阶段完全静默
- 这类非法节点会继续进入 compile-only 路径，并在 lowering/CFG builder 中以 invariant fail-fast 的形式暴露

`frontend_lowering_cfg_pass_implementation.md` 已明确记录当前 lowering 合同：

- `continue` 必须跳回当前 loop 的 `conditionEntryId`
- `break` 必须跳到当前 loop 的 `exitId`
- 没有 active loop frame 时遇到 `break` / `continue`，builder 必须 fail-fast

这说明“非法 loop control 的首个用户可见错误”应该留在语义分析阶段，而不是等 lowering 抛 `IllegalStateException`。

---

## 2. 调研结论

### 2.1 当前主链路现状

`FrontendSemanticAnalyzer` 先发布同代 owner recovery，经 skeleton、受损根标注、scope/variable、interface/suite 和后续语义阶段，在 type-check 后运行 `FrontendLoopControlFlowAnalyzer`，再恢复未覆盖的解析诊断并发布 shared snapshot。只有 `analyzeForCompile(...)` 在此之后追加 `FrontendCompileCheckAnalyzer`。循环合法性不依赖类型系统、member/call 解析结果或 compile surface。

### 2.2 AST 与现有遍历能力

当前 gdparser 0.7.2 在源码非法循环控制时仍保留 `BreakStatement` / `ContinueStatement`，把错误关联到对应语句的 `statement.control`，不会用损伤表达式替换整个 callable。GDCC 以同代 AST 和已发布 scope 遍历：

- `BreakStatement`
- `ContinueStatement`
- `ASTNodeHandler.handleBreakStatement(...)`
- `ASTNodeHandler.handleContinueStatement(...)`

同时，`FrontendScopeAnalyzer` 已能稳定识别以下结构并发布 scope：

- `while`
- `for`
- `if` / `elif` / `else`
- `lambda`
- `match`

`statement.control` 不作为全局 skip 提升依据；即使跳转非法，健康的兄弟语句、分支和函数仍可发布语义事实。

### 2.3 lowering 侧现有 fail-fast 事实

`FrontendCfgGraphBuilder` 当前存在显式 guard rail：

- `Loop control statement requires an active loop frame`

这不是普通源码错误的用户可见路径，而是绕过分析/编译门后的实现不变量保护。正常路径在进入 CFG 前就有 parser 或 shared semantic 错误。

### 2.4 诊断 owner 与恢复边界

源码非法 `break` / `continue` 由 parser 首报 `parse.syntax.unexpected_token` `ERROR`，锚定跳转关键字。对于仍在已发布可执行域内的跳转，`FrontendLoopControlFlowAnalyzer` 按该语句身份读取 `statement.control` `ERROR` recovery 并保留活跃覆盖。没有匹配 recovery（如手工 AST），或存在未被当前 manager 覆盖的匹配项，则在语句上发 `sema.loop_control_flow`，并认领未覆盖项。匹配不是只按 category 或范围；见 [诊断管理](diagnostic_manager.md)。

缺 scope 或先前已跳过的子树不重新遍历，未被认领的原始 parser `ERROR` 仍由 shared 收尾恢复。直接参数默认值 lambda 不是可执行 suite；含非法跳转时保留原解析错误，不借循环 analyzer 为其建立 executable facts，也不将该跳转记为全局跳过根（见 [参数默认值](frontend_parameter_default_implementation.md) §6）。

编译门消费既有阻断诊断，不重新分析 loop depth。独立调用编译门并切换 manager 时会精确重放上游语义错误；即使手工 `break`、`continue` 共享合成范围，消息不同的两条 `sema.loop_control_flow` 也不会被合并（见 [编译门](frontend_compile_check_analyzer_implementation.md) §5.3）。

### 2.5 语言语义与参考实现

`break` / `continue` 必须位于当前 callable 的 `while` 或 `for` 循环内，这是源码合同，不是 lowering readiness 判定。当前 parser 的首报与 GDCC 的语义保底遵守同一边界。

### 2.6 设计取舍

本次实现采用以下边界：

- `while` 与 `for` 都视为 loop boundary
  - `for` body 已进入 shared semantic；loop-control legality 仍是独立 diagnostics-only source fact，不读取 iterator type、iteration route 或 compile readiness
- `function` / `constructor` / `lambda` 视为新的 callable boundary
  - 外层 loop 不得跨 callable 泄漏到内层 callable
- `if` / `elif` / `else` / `match` / 普通 block 不重置 loop depth
  - 原因：这些结构共享同一个 loop control 域
- `assert` 的 condition 与可选 message 都视为普通表达式位置，两者都必须 `scanNestedCallableBoundaries`（message 内嵌 lambda 同样构成新的 callable boundary）；analyzer 不负责 assert 的类型或 compile readiness
- analyzer 只发布诊断和必要的恢复认领，不写 scope、类型或 lowering fact，不新增 loop-control side table

---

## 3. 分阶段实施方案（历史）

### 阶段 A：建立事实基线与计划

目标：

- 固化问题背景、现有 pipeline、diagnostic owner 与实现边界
- 明确新增 analyzer 的 phase 位置、诊断分类与测试范围

产出：

- 本文档初版

### 阶段 B：实现 analyzer 核心

目标：

- 新增 `FrontendLoopControlFlowAnalyzer`
- 以 diagnostics-only 方式遍历 accepted source file
- 对非法 `break` / `continue` 发出 `sema.loop_control_flow`

拟定规则：

- `loopDepth == 0` 时遇到 `break` -> error
- `loopDepth == 0` 时遇到 `continue` -> error
- 进入 `while` / `for` body 前 `loopDepth + 1`
- 进入 `function` / `constructor` / `lambda` body 时重置 loop depth
- 缺少已发布 scope 的 subtree 直接跳过

### 阶段 C：接入 shared semantic pipeline

目标：

- 将新 analyzer 接入 `FrontendSemanticAnalyzer.analyze(...)`
- 保证它运行在 `FrontendCompileCheckAnalyzer` 之前
- 为 framework test 增加 phase 顺序探针

建议落点：

- 放在 `FrontendTypeCheckAnalyzer` 之后、`analyze(...)` 返回之前

原因：

- 它不依赖类型分析结果，但也不影响 type-check 的 typed contract
- 作为 diagnostics-only phase，放在 type-check 之后最少扰动现有 value/type 相关 phase 排序
- compile-only gate 继续保持在所有 shared semantic diagnostics 之后

### 阶段 D：补充单元测试并回归

目标：

- 新增 analyzer 专属测试
- 更新 framework phase-order test
- 跑定向测试并修复问题

测试必须覆盖：

- `break` 在循环之外报错
- `continue` 在循环之外报错
- `while` 中合法 `break` / `continue` 不报错
- 嵌套 `if` 中合法 `break` / `continue` 不报错
- `lambda` / nested callable 会切断外层 loop depth
- `for` 中合法 `break` / `continue` 不报 loop-control error
- shared `analyze(...)` 已能产出该类错误
- compile-only `analyzeForCompile(...)` 仍保持 compile gate 在 loop-control analyzer 之后

---

## 4. 验收准则

当前验收要求：

1. `FrontendSemanticAnalyzer.analyze(...)` 保留活跃的源解析错误；无活跃覆盖的已发布可执行语句（含手工 AST）由 `sema.loop_control_flow` 保底。
2. `FrontendSemanticAnalyzer.analyzeForCompile(...)` 不再依赖 lowering fail-fast 才暴露这类源码错误。
3. 合法 `while` / `for` loop 中的 `break` / `continue` 不得误报。
4. 外层 loop 不得穿透 `function` / `constructor` / `lambda` 边界。
5. analyzer 不新增语义事实表或跳过根；无损伤的 callable 与兄弟语句仍可分析。
6. `frontend_rules.md` 与 `diagnostic_manager.md` 已同步 owner/category/phase 合同。
7. 单元测试同时覆盖 happy path 与 negative path，并通过定向执行。

回归见 `FrontendLoopControlFlowAnalyzerTest.analyzeReportsBreakOutsideLoopAndKeepsOtherFunctionsAlive`、`analyzeResetsOuterLoopDepthAtLambdaBoundary`、`manualJumpsAtTheSameRangeKeepDistinctErrorsWhenCompileGateReplaysThem`，以及 `FrontendParameterDefaultMetadataOwnerTest.illegalBreakInDefaultLambdaKeepsOnlyParserErrorAndReclaimsMetadata`。

---

## 5. 任务状态

- [x] 任务 1：完成文档与代码库调研，形成实施计划与验收准则。
- [x] 任务 2：实现 `FrontendLoopControlFlowAnalyzer` 核心遍历与诊断逻辑。
- [x] 任务 3：将 analyzer 接入 shared semantic pipeline，并补齐 framework phase 顺序测试。
- [x] 任务 4：补充 analyzer 专属单元测试，覆盖正反两类行为锚点。
- [x] 任务 5：同步更新相关事实源文档并跑定向测试回归。

---

## 6. 实施日志

- 2026-04-01
  - 已完成调研，确认当前缺口位于 shared semantic 与 lowering 之间。
  - 已确认 `gdparser` AST/visitor 已提供 `BreakStatement`、`ContinueStatement` 与专门 handler。
  - 已确认 lowering 侧已有 `Loop control statement requires an active loop frame` fail-fast guard rail。
  - 已确定新增 analyzer 采用 diagnostics-only 模式，不引入新 side table。
  - 已新增 `FrontendLoopControlFlowAnalyzer`，实现 `while` / `for` loop depth 跟踪，并在 `function` / `constructor` / `lambda` 边界重置 loop depth。
  - 已将 analyzer 接入 `FrontendSemanticAnalyzer.analyze(...)`，当前位于 `FrontendTypeCheckAnalyzer` 之后、`FrontendCompileCheckAnalyzer` 之前。
  - 已补充专属单元测试与 framework phase probe，分别锚定 shared analyze 行为与 compile gate 顺序。
  - 已同步更新 `frontend_rules.md` 与 `diagnostic_manager.md`，补齐 `sema.loop_control_flow` owner/category/phase 合同。
  - 已执行定向测试：
    - `FrontendLoopControlFlowAnalyzerTest`
    - `FrontendSemanticAnalyzerFrameworkTest`
    - `FrontendCompileCheckAnalyzerTest`
  - 上述定向测试已全部通过。
