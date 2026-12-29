# Frontend Lowering Function Pre-Pass 实现说明

> 本文档作为 frontend lowering 中 function pre-pass 的长期事实源，记录当前已经稳定落地的 function-shaped lowering scaffold、`FunctionLoweringContext` 合同、preparation pass 行为边界、pre-pass 阶段的 shell-only `LirModule` 约束，以及对后续 CFG/body lowering 仍然有效的架构反思。本文档替代原 `frontend_per_function_lowering_scaffold_plan.md` 的已完成实施内容，不再保留阶段切分、完成记录或验收流水账。

## 文档状态

- 状态：事实源维护中（function pre-pass 已落地；当前稳定产物为 compile-ready executable/property-initializer/lambda/parameter-default 四类 lowering-unit context 及其 synthetic shell scaffold）
- 更新时间：2026-09-03
- 适用范围：
  - `src/main/java/gd/script/gdcc/frontend/lowering/**`
  - `src/main/java/gd/script/gdcc/frontend/lowering/pass/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/**`
  - `src/test/java/gd/script/gdcc/frontend/lowering/**`
- 关联文档：
  - `frontend_lowering_plan.md`
  - `frontend_lowering_skeleton_pre_pass_implementation.md`
  - `frontend_lowering_cfg_pass_implementation.md`
  - `frontend_rules.md`
  - `frontend_compile_check_analyzer_implementation.md`
  - `runtime_name_mapping_implementation.md`
  - `superclass_canonical_name_contract.md`
  - `doc/gdcc_low_ir.md`
- 明确非目标：
  - 当前实现不生成 function body basic block / CFG / instruction
  - 当前实现不解除 compile-only gate blocker
  - 当前实现不把无 initializer 的 property 变成 frontend-generated init shell
  - 当前实现不把 legacy metadata-only `FrontendLoweringCfgPass` 视为最终 CFG 架构

---

## 1. 当前定位

function pre-pass 是 `FrontendLoweringAnalysisPass` 与 `FrontendLoweringClassSkeletonPass` 之后的第三个固定 lowering pass。它只负责把 compile-ready 的 function-shaped lowering 单元整理成统一 scaffold，供后续 CFG/body lowering 继续消费。

当前稳定覆盖的 lowering 单元有四类：

- `EXECUTABLE_BODY`
- `PROPERTY_INIT`
- `LAMBDA_BODY`（每个已发布 `FrontendLambdaPlan` 的 lambda 合成 hidden `_lambda_<k>` shell 并发布对应 context）
- `PARAMETER_DEFAULT_INIT`（每个带 `defaultValueFunc` 元数据的 source function 参数合成 hidden `_default_<func>$<param>` / `_default_s_<func>$<param>` shell 并发布对应 context；冻结合同见 §7）

这意味着 function pre-pass 当前不是 “开始 lowering body” 的入口，而是 “冻结后续 body lowering 入口形状” 的入口。

---

## 2. 稳定输入与输出

当前 function pre-pass 的稳定前置输入为：

- `FrontendModule`
- `FrontendSemanticAnalyzer.analyzeForCompile(...)` 发布的 `FrontendAnalysisData`
- `FrontendModuleSkeleton` 已发布的 `LirClassDef` / `LirFunctionDef` / `LirPropertyDef`
- `FrontendLoweringClassSkeletonPass` 已发布的 `LirModule`

当前稳定输出为：

- `FrontendLoweringContext` 上发布的 `List<FunctionLoweringContext>`
- 必要时追加到 owning class 上的 hidden property-init synthetic function shell
- 按已发布 `FrontendLambdaPlan` 追加的 hidden lambda shell
- 按已发布 `LirParameterDef.defaultValueFunc` 追加的 hidden parameter-default synthetic shell

pre-pass 不新增新的 public lowering 入口，也不接受 `FrontendAnalysisData`、`FrontendModuleSkeleton` 或 `List<LirClassDef>` 作为替代输入。

---

## 3. `FunctionLoweringContext` 合同

`FunctionLoweringContext` 是 lowering 内部统一的函数级 scaffold。它当前固定承载：

- lowering unit 的 `kind`
- source file path
- source-class relation
- owning `LirClassDef`
- target `LirFunctionDef`
- declaration-level `sourceOwner`
- 实际 lowering root
- compile-ready `FrontendAnalysisData`

当前固定 kind 集合为：

- `EXECUTABLE_BODY`
- `PROPERTY_INIT`
- `PARAMETER_DEFAULT_INIT`
- `LAMBDA_BODY`

冻结边界：

- executable callable 使用 declaration-level owner，lowering root 是 body `Block`
- property initializer 使用 property declaration 作为 owner，lowering root 是 initializer expression
- parameter default 使用 `Parameter` declaration 作为 owner，lowering root 只指向 default-value expression；target function 是本 pass 按 `LirParameterDef.defaultValueFunc` 元数据合成的 hidden shell（static flag 与 owning function 一致；instance 函数的 shell 恰好声明一个名为 `self`、类型为 owning class 的首参）
- lambda 使用 `LambdaExpression` 作为 owner，lowering root 是其 body `Block`；target function 是本 pass 按 plan 合成的 hidden shell（`is_lambda` + `is_hidden` + static），self 仅以 capture 存在，不得注入 `self` 参数
- 后续 pass 必须统一经由 `FunctionLoweringContext.analysisData()` 读取：
  - `scopesByAst()`
  - `symbolBindings()`
  - `expressionTypes()`
  - `resolvedMembers()`
  - `resolvedCalls()`
- 后续 pass 不应再次扫描 `FrontendModuleSkeleton` 去重建 callable/property 到 target function 的映射

---

## 4. 固定 Pipeline 位置

本文档管辖的 pipeline 段固定为（完整默认 pipeline 在此之后继续 `FrontendLoweringBuildCfgPass` / `FrontendLoweringBodyInsnPass`，见 `frontend_lowering_cfg_pass_implementation.md`）：

1. `FrontendLoweringAnalysisPass`
2. `FrontendLoweringClassSkeletonPass`
3. `FrontendLoweringFunctionPreparationPass`

`FrontendLoweringFunctionPreparationPass` 的职责固定为：

- 读取 `context.requireAnalysisData()` 与 `context.requireLirModule()`
- 基于 `FrontendModuleSkeleton.sourceClassRelations()` 建立 AST owner 到 owning class/source relation 的 identity 索引
- 为 compile-ready executable callable 发布 `EXECUTABLE_BODY` context
- 为 supported property initializer 发布 `PROPERTY_INIT` context
- 在 `LirPropertyDef.initFunc` 缺失时补 `_field_init_<property>` hidden synthetic function shell
- 当 `LirPropertyDef.initFunc` 已预先指向 synthetic shell 时，只在 shell 仍满足 property-signature 与 shell-only 合同时复用
- `_field_init_` / `_field_getter_` / `_field_setter_` / `_lambda_` / `_default_` namespace 属于 compiler-owned synthetic surface；source member 若以这些前缀开头，必须早于本 pass 在 skeleton/scope 恢复边界被诊断并跳过
- 发现式 walk 每个 executable body（含 lambda body 递归）中的 `LambdaExpression`，按已发布 `FrontendLambdaPlan` 合成 hidden `_lambda_<k>` shell 并发布 `LAMBDA_BODY` context；发现的 lambda 缺 plan、plan 的 owning class 与发现处不一致、或合成名与既有函数冲突时 fail-fast
- `addCapture` 按 `plan.captures()` 的源码名、顺序和声明类型登记。此时尚无参数副本；body lowering 在写入任何函数体前统一校验受影响的空壳，按原声明重映射捕获名，保留顺序和类型（见 [CFG lowering](frontend_lowering_cfg_pass_implementation.md) §7.2）。
- 为每个带 `defaultValueFunc` 元数据的 source function 参数合成 hidden parameter-default shell（shell 名恒等于元数据名，本 pass 不重新推导）并发布 `PARAMETER_DEFAULT_INIT` context；sweep 已拒绝（元数据为 null）的参数跳过，元数据存在但 AST 无默认表达式、或 shell 名与既有函数冲突时 fail-fast

`FrontendLoweringFunctionPreparationPass` 明确不负责：

- 写 basic block
- 设置 `entryBlockId`
- 分配 lowering temp variable
- 生成 instruction
- truthiness normalization

---

## 5. Executable Callable 收集边界

当前 compile-ready `EXECUTABLE_BODY` context 覆盖：

- top-level script class function
- inner class function
- static function
- instance function
- constructor `_init`

当前固定行为：

- executable callable 继续复用 skeleton phase 已发布的同一份 `LirFunctionDef`
- preparation 不重新发现 callable，不 clone `LirFunctionDef`
- inner class callable 通过 AST owner identity 索引解析到对应 owning class

当前 fail-fast guard rail 包括：

- `analysisData` 未发布
- `lirModule` 未发布
- callable owner scope 缺失
- callable body scope 缺失
- skeleton function 缺失或歧义
- indexed class skeleton 不属于当前 published `LirModule`
- executable function 已经偏离 shell-only 状态
- parameter 的 `defaultValueFunc` 元数据存在但 AST 参数无默认表达式（sema sweep 与 AST 失同步）
- parameter-default shell 名与 class 内既有函数冲突（reserved `_default_` 前缀防线被绕过或 preparation 重复运行）

其中 “偏离 shell-only 状态” 的含义固定为：

- `basicBlockCount != 0`
- 或 `entryBlockId` 非空

preparation 不接受任何已经进入 CFG/body 形状的 executable function 继续被当作 scaffold 消费。

---

## 6. Property Initializer 收集边界

当前只有 supported property initializer 会进入 `PROPERTY_INIT` context。它的最小支持面固定为：

- `VariableDeclaration(kind == VAR && value != null)`
- declaration scope 为 `ClassScope`

当前固定行为：

- property declaration 作为 `sourceOwner`
- initializer expression 作为 `loweringRoot`
- `LirPropertyDef.initFunc` 缺失时，frontend pre-pass 生成 hidden synthetic shell，并回写 `_field_init_<property>`
- `initFunc` 已存在时，只在现有 shell 仍满足以下条件时复用：
  - hidden
  - static flag 与 property 一致
  - return type 与 property type 一致
  - shell-only
  - static property 不声明参数
  - instance property 恰好声明一个名为 `self`、类型为 owning class 的参数

当前明确不做的事情：

- 无 initializer 的 property 不生成 `PROPERTY_INIT` context
- 无 initializer 的 property 不在 frontend pre-pass 里回写 `initFunc`
- 无 initializer 的 property 仍保留给 backend 默认值路径兜底
- property init shell 的存在不表示完整 class member initialization ordering 已经闭环
- 一旦默认 pipeline 继续进入 `FrontendLoweringBuildCfgPass` / `FrontendLoweringBodyInsnPass`，supported property initializer 会被 materialize 为真实 helper body，而不是长期停留在 shell-only

---

## 7. Parameter Default 冻结合同

parameter default lowering 单元在 preparation 阶段落地（事实源见 `frontend_parameter_default_implementation.md` §4.2），冻结形状为：

- parameter default lowering 单元走 `FunctionLoweringContext`，kind 为 `PARAMETER_DEFAULT_INIT`
- `sourceOwner` 保留原始 `Parameter` declaration AST 节点
- `loweringRoot` 只指向 default-value expression
- 每个被 sema sweep 接受的默认表达式对应一个 hidden synthetic shell，shell 名恒等于 `LirParameterDef.defaultValueFunc`（本 pass 不重新推导命名，杜绝元数据与 shell 漂移）
- shell return type 等于参数声明 slot 类型；static flag 与 owning function 一致；instance 函数的 shell 非 static 且恰好声明一个名为 `self`、类型为 owning class 的首参（island 语义中 `self` 即绑定到该 slot），static 函数的 shell 无参数
- 不允许把 parameter default permanently 设计成 call-site inline-only 路线

本 pass 的边界（下游 CFG/body lowering 与 backend 接线均已闭环）：

- preparation 发布的 `PARAMETER_DEFAULT_INIT` context 与 shell 保持 shell-only 中间态
- `FrontendLoweringBuildCfgPass` / `FrontendLoweringBodyInsnPass` 已按 `buildPropertyInitializer()` 同构范式消费该 kind；backend 调用点补全与 argc 感知 prologue wrapper 接线亦已闭环（`frontend_parameter_default_implementation.md` §4.3/§5）

---

## 8. Shell-Only `LirModule` 合同

function pre-pass 结束后，`LirModule` 仍必须保持 shell-only 中间态：

- 所有函数 `basicBlockCount == 0`
- 所有函数 `entryBlockId` 为空
- serializer 不需要也不允许因为函数无 body 而伪造空 CFG

允许的唯一结构性变化是：

- 在 owning class 上追加 hidden property-init synthetic shell
- 对应 property 的 `initFunc` 指向该 shell
- 按已发布 `FrontendLambdaPlan` 在 owning class 上追加 hidden synthesized lambda shell（`is_lambda` + `is_hidden` + static，capture 使用 plan 的源码名）
- 按已发布 `LirParameterDef.defaultValueFunc` 在 owning class 上追加 hidden parameter-default synthetic shell（static flag 与 owning function 一致；instance flavor 恰好一个 owning-class 类型的 `self` 首参）

这条 shell-only 约束只适用于 pre-pass 产物，不得外推到默认 lowering pipeline 终态；后续 CFG/body pass 会继续把 executable body、supported property initializer、lambda body 与 parameter-default shell 写成真实函数体。

当前 no-initializer property 的边界也固定为：

- serializer 输出中不应出现由 frontend pre-pass 生成的 `init_func="_field_init_<property>"`
- serializer 输出中不应出现对应 `_field_init_<property>` function shell

---

## 9. 回归锚点

涉及 function pre-pass 合同的改动，至少要继续覆盖以下回归锚点：

- compile-ready executable/property-init context 发布
- lambda shell 合成与 `LAMBDA_BODY` context 发布（capture 列表与 plan 同源、无注入 `self` 参数）
- parameter-default shell 合成与 `PARAMETER_DEFAULT_INIT` context 发布（shell 名恒等于 `defaultValueFunc` 元数据；instance flavor 非 static 且带 owning-class `self` 首参，static flavor 无参数；return type 等于参数 slot 类型；shell-only）
- context 总数与 kind 分布
- executable callable 对应 owning class / target function / constructor `_init`
- property initializer 对应 owning class / property / target init function
- property `initFunc` 是否回写成功
- property shell 是否 hidden 且保持 shell-only
- context 是否直接暴露 compile-ready `analysisData()` side tables
- compile-blocked module 是否在 analysis 后停止
- `functionLoweringContexts` 是否在 compile-blocked 时保持未发布
- `LirModule` 是否仍能被 serializer 接受为 shell-only 中间态
- no-initializer property 是否仍然不由 frontend pre-pass 生成 shell

negative path 至少要锚定：

- 缺失 published fact 时 fail-fast
- shell-only contract 被破坏时 fail-fast
- 发现的 lambda 缺已发布 `FrontendLambdaPlan`、plan owning class 与发现处不一致、或合成名与既有函数冲突时 fail-fast，不得静默跳过或覆盖
- sweep 已拒绝的 parameter default（`defaultValueFunc == null`）不物化 shell、不发布 context，executable context 照常发布
- parameter `defaultValueFunc` 元数据存在但 AST 无默认表达式、或 shell 名与既有函数冲突时 fail-fast，不得静默跳过或覆盖
- 不得把 pre-pass 的 shell-only 中间态误写成整个 lowering pipeline 的最终合同
- 不存在 silent skip 掩盖协议破坏

---

## 10. 架构反思与后续风险

当前实现已经验证了 function-shaped lowering 单元的统一入口模型，但以下问题仍属于后续工程风险：

- callable skeleton 匹配键未来可能需要从 `name + static + parameterCount` 升级
- property initializer 的完整执行时序、实例状态可见性和初始化顺序仍未闭环
- `ConditionalExpression` 已按 frontend CFG graph 双语境合同放行（value 语境 merge / condition 语境纯控制流展开，见 `frontend_conditional_expression_implementation.md`）；后续新增 control-flow 表达式仍必须先冻结 CFG / condition-evaluation-region 合同再放行
- truthiness / condition normalization 属于后续 CFG/body lowering 责任，不应下沉回 function pre-pass
- 当前 `FrontendLoweringCfgPass` 与 `FunctionLoweringContext.cfgNodeBlocks` 仍属于迁移期过渡层；其中 `cfgNodeBlocks` 已显式标注弃用。后续 CFG 工程应在独立的 `frontend.lowering.cfg` 包中实施，并由 `FrontendLoweringBuildCfgPass` 构建，而不是继续扩展 legacy block-bundle metadata
- backend 目前仍保留 no-initializer property 的默认 init shell 兜底；未来若要把这部分前移到 lowering，需要先统一 frontend/backend 对“默认值函数所有权”的合同

这些问题不应反向污染当前 function pre-pass 的事实边界。后续工程应在现有 scaffold 之上继续推进，而不是回退到“每个后续 pass 各自重建 callable/property 索引”的分叉设计。
