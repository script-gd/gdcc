# Frontend Property Init Lowering Implementation

> Updated: 2026-04-07
>
> 本文档是 frontend `PROPERTY_INIT` lowering 的事实源。
> 它只记录当前代码库已经承担的合同、边界与工程结论，不再保留实施步骤、完成进度或验收流水账。

## 1. 维护合同

- 本文档覆盖 class property initializer 在 frontend pre-pass、compile gate、CFG build、body lowering 与 backend 之间的长期合同。
- 本文档只描述“当前已冻结并由实现承担”的事实，不描述历史修复步骤。
- 若以下任一事实发生变化，至少要同步更新：
  - 本文档
  - `frontend_rules.md`
  - `frontend_lowering_func_pre_pass_implementation.md`
  - `frontend_lowering_cfg_pass_implementation.md`
  - `frontend_compile_check_analyzer_implementation.md`
  - `gdcc_ownership_lifecycle_spec.md`
  - `cbodybuilder_implementation.md`
  - `doc/module_impl/backend/onready_class_implementation.md`
  - `frontend_property_accessor_implementation.md`
  - `doc/module_impl/backend/load_store_property_implementation.md`
  - 与 property-init helper / constructor-time apply / object return move 直接相关的代码注释

---

## 2. 当前支持面

默认 frontend lowering pipeline 当前已经正式支持 compile-ready property initializer：

- source 入口是 class property declaration 自带的 initializer expression
- lowering 单元使用独立的 `FunctionLoweringContext.Kind.PROPERTY_INIT`
- frontend 会为该 property 发布 hidden synthetic `_field_init_<property>` helper
- helper 在默认 pipeline 终态拥有真实 CFG、真实 LIR body、有效 `entryBlockId`
- backend 会把普通 property helper 产出的 initializer value 通过独立的 constructor-time apply route 写回 backing field；onready 且有源码 initializer 的 property 由 ready-time overwrite apply 写回（§6.1 与 `onready_class_implementation.md`）
- static property 的 helper 不走 constructor-time apply；其结果由 module 级两段式全局 static 初始化（先类型默认值、后 source initializer）写回共享 backing 存储

这条支持面当前覆盖：

- ordinary scalar / builtin initializer expression
- object-valued initializer expression
  - 例如 `Node.new()`
  - `RefCounted.new()`
  - gdcc class `.new()`
- 脚本类 `static var`（shared storage 路由与全局初始化，见 `frontend_static_var_implementation.md`）
- compile gate 已放行的 property initializer island 表达式子树

以下内容不属于当前 compile-ready surface：

- property `:=` metadata 回写
- property initializer 对同 class non-static property / method / signal / `self` 的完整初始化时序语义
- parameter default lowering

`@onready` property 的 initializer 复用同一 `PROPERTY_INIT` lowering 支持面；backend 在 apply 侧分流：onready 且有源码 initializer 的 property 在 constructor-time 只写类型默认值（first-write），真实 initializer 推迟到 ready-time overwrite apply（完整合同见 `doc/module_impl/backend/onready_class_implementation.md`）。frontend 侧合法 `@onready` initializer 内的 `$`/`%` 与显式表达式 receiver 实例成员后缀已进入 compile-ready（见 `frontend_node_literal_implementation.md`）；普通 / `static` initializer、direct `self` 与隐式 self 裸成员边界不变。

换言之，当前支持的是“property initializer helper 的 lowering 与实例 property 的 constructor-time apply（含 onready 默认值分流）、static var 的全局 static 初始化写回均已闭合”，不是“完整实例成员初始化语义已经闭合”。

---

## 3. Function-Shaped Lowering 合同

### 3.1 Preparation 产物

与属性相关的默认 lowering 单元有两类：

- `EXECUTABLE_BODY`
- `PROPERTY_INIT`

内联访问器体不属于 initializer 子树：每个内联访问器单独发布一个 `EXECUTABLE_BODY` 单元（`sourceOwner` 是访问器，函数为 `_field_getter_<property>` / `_field_setter_<property>`）。

其中 `PROPERTY_INIT` 的稳定合同是：

- `sourceOwner` 必须是 property declaration
- `loweringRoot` 必须是该 declaration 的 initializer expression
- `targetFunction` 必须是 owning class 上的 hidden synthetic helper
- pre-pass 结束时该 helper 仍处于 shell/scaffold 状态，不包含 basic block 或 entry metadata

这里的 shell/scaffold 只表示 pre-pass 与 CFG/body 之间的中间态，不得外推成默认 lowering pipeline 的最终合同。

### 3.2 Helper signature

property-init helper 的 frontend/backend 共享合同当前固定为：

- helper 必须 hidden
- helper return type 必须等于 property type
- non-static property helper 继续显式声明 owning-class `self` parameter
- static property helper 不声明 `self` parameter（无实例上下文，写共享存储）
- `LirPropertyDef.initFunc` 一旦指向某个 helper name，该 helper 就必须满足上面的命名与签名合同

---

## 4. CFG Build 与 Body Lowering 合同

### 4.1 CFG graph

`FrontendLoweringBuildCfgPass` 对 `PROPERTY_INIT` 当前发布真实 frontend CFG graph，而不是长期停留在 guard-only 特例：

- 不伪造 `Block`
- 直接复用现有 value / short-circuit graph core
- graph 以一个 `StopNode(kind = RETURN, returnValueId = ...)` 收口
- 不新增 property-init-only node kind

### 4.2 Published fact consumption

CFG build 对 property initializer 的职责固定为：

- 直接消费 compile gate 已放行的 published subtree facts
- 保持与 executable body 相同的 value-op / call / member / constructor 构图规则
- 缺失 published fact 时继续 fail-fast

CFG build 不承担以下职责：

- 为 property initializer 重跑语义分析
- 为 property initializer 发明第二套 graph/item 体系
- 把 property initializer 伪装成 callable `Block` body

### 4.3 Body lowering

`FrontendLoweringBodyInsnPass` 当前把 `PROPERTY_INIT` 与 `EXECUTABLE_BODY` 一起交给同一个 `FrontendBodyLoweringSession`：

- 继续复用统一的 block creation / block lowering / slot declaration 机制
- 继续复用 ordinary typed-boundary materialization
- graph 中没有 local declaration 时，相关 local-slot 声明自然为空操作

默认 pipeline 终态下，property-init helper 必须满足：

- 拥有至少一个 `LirBasicBlock`
- 拥有有效 `entryBlockId`
- 拥有真实 `ReturnInsn`
- 返回值通过现有 typed-boundary 路径与 property/helper return type 对齐

这条合同的核心结论是：

- property initializer 已属于 compile-ready executable lowering surface
- `PROPERTY_INIT` 不是长期 shell-only 特例

---

## 5. Backend Owner 合同

backend 对 property initializer 的责任边界当前已经收紧为 fail-closed owner 模型。

### 5.1 `initFunc == null`

若 property 没有 frontend 发布的 `initFunc`：

- backend 可以继续走默认值 helper 路径
- 附加例外：onready 且有源码 initializer 的 property 在 `initFunc != null` 时也会由 backend 合成 `_onready_field_default_<prop>` 默认值 helper（构造期分流，见 §2）

### 5.2 `initFunc != null`

若 property 已经指向某个 `initFunc`：

- backend 只接受一个真实存在的 helper
- 该 helper 必须满足 hidden/internal wiring 合同
- 该 helper 必须满足 property-type return 与 owning-class parameter 合同
- 该 helper 必须已经拥有真实 body 与有效 entry block

backend 不再承担以下职责：

- 修补 frontend 发布但仍无 body 的 property-init shell
- 把 shell-only helper 悄悄 graft 成 prepare/finally 控制流
- 因为 `initFunc` 已有名字就默认它必然 executable

因此 owner 边界当前冻结为：

- frontend 决定 property initializer 是否存在，以及它的语义事实
- lowering 把 helper materialize 为真实函数体
- backend 只消费 lowering 完成后的 helper，或在 `initFunc == null` 时生成默认值 helper；onready 且有源码 initializer 的 property 另由 backend 合成 `_onready_field_default_<prop>` 默认值 helper 供构造期分流

---

## 6. Constructor-Time Apply 与 Object Runtime 合同

当前 backend 已经把“property initializer helper 产出值”和“constructor-time backing-field apply”拆成两层 contract：

- `_field_init_<property>` helper 只负责产出 initializer value
- 普通 property 的值经 `${Class}_class_apply_property_init_<property>(self)` 在 constructor-time 写回 backing field；onready 且有源码 initializer 的 property 构造期只写 `_onready_field_default_` 默认值，`_field_init_` 的真实值由 `<C>_class_apply_onready_init_<prop>` 在 ready-time overwrite 写回

### 6.1 apply route 合同

property apply 当前固定为双入口：

- **constructor-time apply（first-write）**：
  - apply helper 是 direct backing-field route，不是 setter route；属性声明了自定义 setter（内联或具名）时也一样
  - class constructor 只调用 apply helper，不再内联裸 `self->field = init_helper(self)` 语句
  - 普通 initializer apply body 由 `CCodegen#generatePropertyInitApplyBody(...)` 统一生成；onready 且有源码 initializer 的 property 走 `generatePropertyDefaultApplyBody(...)` 写类型默认值
  - object-valued property apply 通过 `CBodyBuilder#applyPropertyInitializerFirstWrite(...)` 复用统一 ptr-conversion / ownership-consume 语义
  - constructor-time first write 不释放旧 field value
  - non-object property initializer path 也通过同一 first-write abstraction 收口
- **ready-time apply（overwrite，仅 onready 且有源码 initializer 的 property）**：
  - `<C>_class_apply_onready_init_<prop>(<C>* self)` body 由 `CCodegen#generateOnreadyApplyBody(...)` 统一生成
  - 写入经 `CBodyBuilder#moveOwnedCallIntoSlot(...)` destroy-then-move overwrite，不退回 first-write 路径
  - 由 onready 链函数按声明顺序调用，完整合同见 `doc/module_impl/backend/onready_class_implementation.md`

### 6.2 object-valued initializer 合同

对于 `Node.new()`、`RefCounted.new()`、gdcc class `.new()` 这类 object-valued initializer：

- 写回 backing field 时必须遵守统一 slot-write 规则
- 必要时做 GDCC / Godot ptr conversion
- rhs 为 `OWNED` 时直接 consume，不重复 own
- rhs 为 `BORROWED` 时由 field retain 新值
- 该 slot-write 规则对 constructor-time apply 与 ready-time onready overwrite apply 共用；前者仍是 direct backing-field first write，后者必须销毁旧值——两者都不得退化为 setter invocation

static 初始化的默认值与初始化器结果同样直写共享 backing，不调用 setter。

初始化器读取属性时不走直访：已允许的读取（例如 `@onready var n: int = ($Child as HpNode).hp`，或另一个静态属性）照常调用目标属性的 getter。

### 6.3 init helper return 合同

object-valued init helper 的 return path 当前固定为：

- `_return_val` 仍是 helper 的发布 return slot
- 若返回值来自本地 owning object slot，return path 会把该 slot move 到 `_return_val`
- move 后必须清空源 slot，避免 `__finally__` auto-destruction 在 caller 消费前提前释放返回对象

这条合同直接覆盖了以下高频写法：

- `var node: Node = Node.new()`
- `var obj: Object = Node.new()`
- `var rc: RefCounted = RefCounted.new()`
- `var worker: Worker = Worker.new()`

---

## 7. 边界与非目标

property initializer 当前仍只是 frontend body-phase 的最小支持岛，不是完整 member-initializer semantic domain。

当前明确未闭合的边界包括：

- 同 class non-static property / method / signal / `self` 的可见性与初始化时序
- declaration order / default-state / cycle-aware member initialization semantics
- property `:=` 推导回写

因此，不得把以下事实混写：

- “property-init helper 已有真实 lowering body”
- “constructor-time apply 已有统一 first-write 语义”
- “完整实例初始化模型已经完成”

`@onready` 的 ready-time apply 已由 backend 闭合（`onready_class_implementation.md`）；ready-time 求值的 initializer 表达式支持面在 §2 边界之上追加一条句法例外——合法 `@onready` 岛内 `$`/`%` node literal 及显式表达式 receiver 的实例成员后缀已解除 compile gate（见 `frontend_node_literal_implementation.md`），direct `self`、隐式 self 裸成员与同类实例成员的裸访问边界均未改变。

---

## 8. 回归锚点

涉及本文档合同的修改，至少要继续覆盖以下回归锚点：

- `FrontendLoweringFunctionPreparationPassTest`
  - preparation 阶段的 property-init scaffold 仍保持 shell/scaffold 中间态
- `FrontendLoweringBuildCfgPassTest`
  - `PROPERTY_INIT` graph publication
- `FrontendLoweringBodyInsnPassTest`
  - property initializer lowering
  - 缺失 published fact 的 fail-fast
- `FrontendLoweringPassManagerTest`
  - 默认 pipeline 终态下 property-init helper 拥有真实 CFG/LIR body
- `CCodegenTest`
  - shell-only helper fail-fast
  - frontend-lowered helper / backend default helper 的 owner 边界
  - constructor-time apply body 继续由 Java 侧统一生成
- `CBodyBuilderPhaseCTest`
  - property initializer first-write direct-field semantics
  - object ptr conversion / ownership consume
  - object return move into `_return_val`
- `FrontendLoweringToCProjectBuilderIntegrationTest`
  - property initializer frontend lowering -> C project build/runtime 正向链路
  - `Node` / `Object <- Node.new()` / `RefCounted` / gdcc object-valued property initializer runtime

---

## 9. 架构反思

本区域已经沉淀出的长期结论是：

- property initializer 应被视为 class-level implicit helper，而不是 backend 临时补洞逻辑
- `PROPERTY_INIT` 的关键不是单独发明一套 lowering 机制，而是让它复用统一的 function-shaped lowering scaffold
- pre-pass shell/scaffold 中间态与默认 pipeline executable 终态必须分开描述，不能混成同一合同
- backend 必须只消费“已 lowering 的 helper”或“backend 自己生成的默认值 helper”，不能再兼任补洞者
- constructor-time backing-field apply 与 helper return 是两层独立 contract，不能再重新混写成一条模板赋值语句
- object return publish 与 local auto-destruction 若不显式区分 move 语义，最容易在 property initializer 这类隐式 helper 上重新出现提前销毁问题

后续若继续扩张 property initializer 语义，应继续保持以下顺序：

1. 先冻结 compile gate / published fact / ownership 合同
2. 再冻结 CFG graph 与 function context 形状
3. 最后扩张 body lowering 与 backend 消费面

不得反过来用 backend 或模板层的局部补洞去倒逼 frontend lowering 补状态。
