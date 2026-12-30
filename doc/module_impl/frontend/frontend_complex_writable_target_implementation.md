# Frontend Complex Writable Target Implementation

> 本文档作为 frontend “复杂可写目标 / mutating receiver writeback” 实现的长期事实源。  
> 只保留当前代码已经落地的合同、约束、测试锚点与长期风险，不记录阶段性实施流水账。

## 文档状态

- 状态：Implemented / Maintained
- 范围：
  - `src/main/java/gd/script/gdcc/frontend/lowering/cfg/**`
  - `src/main/java/gd/script/gdcc/frontend/lowering/pass/body/**`
  - `src/main/java/gd/script/gdcc/frontend/lowering/**`
  - `src/main/java/gd/script/gdcc/frontend/sema/**`
  - `src/main/java/gd/script/gdcc/backend/c/gen/**`
  - `src/main/c/codegen/include_common/gdcc/gdcc_helper.h`
- 更新时间：2026-12-29
- 关联事实源：
  - `doc/module_impl/frontend/frontend_rules.md`
  - `doc/module_impl/frontend/frontend_dynamic_call_lowering_implementation.md`
  - `doc/module_impl/frontend/frontend_lowering_cfg_pass_implementation.md`
  - `doc/module_impl/frontend/frontend_lowering_(un)pack_implementation.md`
  - `doc/gdcc_type_system.md`
  - `doc/gdcc_c_backend.md`

若以下任一合同发生变化，至少要同步更新：

- 本文档
- `frontend_rules.md`
- `frontend_dynamic_call_lowering_implementation.md`
- `frontend_lowering_cfg_pass_implementation.md`
- `gdcc_type_system.md`
- `gdcc_c_backend.md`
- 与 writable route / alias / runtime gate 直接相关的源码注释

## 当前最终状态

### 核心实现落点

- CFG frozen surface：
  - `FrontendWritableRoutePayload`
  - `AssignmentItem`
  - `CallItem`
  - `DirectSlotAliasValueItem`
- body lowering shared support：
  - `FrontendWritableRouteSupport`
  - `FrontendAssignmentTargetInsnLoweringProcessors`
  - `FrontendSequenceItemInsnLoweringProcessors`
  - `FrontendBodyLoweringSession`
- shared family / mutability support：
  - `FrontendWritableTypeWritebackSupport`
  - `FrontendCallMutabilitySupport`
- backend / runtime support：
  - `CBodyBuilderAliasSafetySupport`
  - `LoadPropertyInsnGen`
  - `StorePropertyInsnGen`
  - `gdcc_variant_requires_writeback(...)`

### 已锁定的实现结论

- ordinary CFG value 仍以 `valueId -> slotId` 为主路径；complex writable route 是并列合同，不是第二套求值器。
- `AssignmentItem` 与 `CallItem` 当前都可以承载单个 frozen writable-route payload。
- assignment final store 已经只消费 payload；legacy `targetOperandValueIds` 只保留 source-order sequencing 与 compound current-value read。
- 精确调用与动态方法调用共用接收者求值，只有精确调用可能需要方法调用后的回写。
- direct-slot mutating receiver 当前允许发布 alias-backed receiver value，但 surface 保持严格收口，不泛化为普通 identifier/self read。
- 赋值等写入经 `Variant` 载体反向提交时，按层门控并将后续指令接到 continuation block。
- backend 对 destroyable non-object overwrite 已经区分 `PROVEN_NO_ALIAS` 与 `MAY_ALIAS`，`MAY_ALIAS` 路径使用 stable carrier，避免提前销毁。

## 1. 模型边界

### 1.1 writable route 的职责

writable-route payload 只负责冻结“如何把 leaf mutation 写回 owner chain”，不负责表达式求值本身。职责边界必须保持为：

- CFG items 表达 source-order 求值、值发布与普通数据流。
- writable-route payload 表达 root / leaf / reverse-commit route。
- body lowering 只能消费已冻结 payload，不得回退为 AST replay。
- backend 不负责重建 frontend owner provenance。

这条边界不能被打破。若 payload 开始承载求值解释，或 lowering 重新解释 AST target / receiver，最终一定会重新形成双账本漂移。

CFG builder 内部的 opaque route helper 可以返回非空 carrier record，用来同时保留“是否存在 writable
route payload”和当前 identifier/self 的 published binding。这个 carrier 不是 payload 本身：`FrontendBinding`
只作为 builder 局部 provenance，`FrontendWritableRoutePayload` 仍然是唯一可交给 `CallItem` /
`AssignmentItem` 的写回合同。`CONSTANT` 等 read-only binding 可以有 binding provenance，但其 payload 必须为
`null`，表示普通值可读但没有 writable provenance。

### 1.2 payload shape

当前 payload 冻结为：

- `routeAnchor`
- `root = RootDescriptor(kind, anchor, valueIdOrNull)`
- `leaf = LeafDescriptor(kind, anchor, containerValueIdOrNull, operandValueIds, memberNameOrNull, subscriptAccessKindOrNull)`
- `reverseCommitSteps = List<StepDescriptor(kind, anchor, containerValueIdOrNull, operandValueIds, memberNameOrNull, subscriptAccessKindOrNull)>`

当前允许的 kind 集合为：

- `RootDescriptor`
  - `DIRECT_SLOT`
  - `SELF_CONTEXT`
  - `STATIC_CONTEXT`
  - `VALUE_ID`
- `LeafDescriptor`
  - `DIRECT_SLOT`
  - `PROPERTY`
  - `SUBSCRIPT`
- `StepDescriptor`
  - `DIRECT_SLOT`
  - `PROPERTY`
  - `SUBSCRIPT`

### 1.3 payload 不变量

- payload 只能引用在到达使用处的每条路径上都已发布的 value id。来源可以是更早的 `SequenceNode`（下标或右值含分支时），不要求同一序列；静态路由的接收者还须来自该静态属性的读取。由 `FrontendCfgGraph.validateWritableRouteContracts` 校验。
- payload 不能表达 AST fallback、备用求值路径或“需要时再重读”。
- `SUBSCRIPT` leaf/step 当前固定只支持一个 key operand。
- `AttributeSubscriptStep` 的 access family 必须在 publication 阶段冻结，不能在 body lowering 按 prefix 类型事后猜。
- 命名容器先取得属性值，再处理元素。静态属性用 `LoadStaticInsn`，静态解析出的非静态 GDCC 脚本属性（含声明为 `Variant` 的）用 `LoadPropertyInsn`，动态命名路径使用 `VariantGetNamedInsn`。外层是否需要提交按载体单独判断，不因内层写入就无条件回写属性。
- `StaticPropertyCommitStep` 只能作为 terminal step；non-terminal static step 必须 fail-fast。
- `DIRECT_SLOT` commit step 只允许出现在 `CallItem` payload 上，且必须同时满足：root/leaf 都是 `DIRECT_SLOT`、step 位于最外层（terminal，即 `reverseCommitSteps` 下标 0）。descriptor 本身不得携带 container / operand / member / access-kind 字段。

## 2. Assignment 与 compound assignment 合同

### 2.1 final store 只消费 payload

assignment / compound assignment 的 final store 必须只消费 `AssignmentItem.writableRoutePayload`。当前已明确禁止：

- 再从 target AST 重放 tail-step
- 再从 `targetOperandValueIds` 重建 store route
- 与旧的 ad-hoc writeback helper 并行存在

`targetOperandValueIds` 的剩余职责只有两个：

- 保持 target 子表达式的 source-order 求值
- 支撑 compound assignment 的 current-value read

### 2.2 compound assignment 的固定形状

compound assignment 继续保持如下 read-modify-write 结构：

1. 求值需要冻结的前缀。
2. 求值 RHS（直接读取活字段的右值在使用时才读）。
3. 求值末端下标并取当前叶值。
4. 计算 compound binary result 并写回同一叶。
5. 逐层判断是否向外提交。

哪些前缀在右值之前冻结、赋值根何时可以延后读取，见 §2.5。

不得新增：

- 额外 getter / subscript get
- 额外 `VariantGet*`
- 提前或重复的 pack/unpack

### 2.3 reverse commit 的 carrier-threaded 语义

reverse commit 不是“把同一个 written-back value 重复 store 到所有 outer owner”。当前必须保持逐层 carrier 语义：

- `writeLeaf(...)` 返回的是最内层 outer owner 的 current carrier。
- reverse commit 按从内到外的顺序消费 `reverseCommitSteps`。
- 每一步都必须返回“下一层 outer owner 的 current carrier”。
- 外层 step 不能复用 leaf 阶段的 carrier。

示例 `self.items[i].x += 1` 的正确传播顺序是：

1. leaf write：把 `x` 写进 `element`，carrier = `element`
2. step 1：把 `element` 写回 `items[i]`，carrier = `items`
3. step 2：把 `items` 写回 `self.items`

### 2.4 gate 语义

gate 只回答“当前 carrier 是否需要写回当前这一层”，因此必须绑定 current carrier，而不是绑定 leaf 初值或 step 文本。

必须保持：

- gate 观察的是当前层的 current carrier slot。
- 若 gate 返回 `false`，只跳过当前层 writeback。
- 跳过当前层时仍要把 carrier 提升到下一层 outer owner。
- 更外层 reverse commit 仍继续执行。

### 2.5 求值顺序与赋值根

所有赋值（含没有访问器的代码）按这个顺序：目标链前缀（含中间读取和中间下标）→ 右值 → 末端下标 → 读当前值 → 运算 → 写入。最后三步中的读值和运算只用于复合赋值。例如 `obj().n += rhs()` 依次执行 `obj`、`rhs`、读 `n`、写 `n`；`local[k1()][k2()] = rhs()` 依次执行 `k1`、`rhs`、`k2`。

目标前缀只读一次，链上已经求出的中间结果（如 `a[0][1]` 中的 `a[0]`）都是快照。右值或下标里的三元、短路表达式会切换 CFG 序列，冻结值必须在新序列中仍然可用。

**赋值根是否读活的存储，与普通读分开判定。** 只有裸名脚本实例成员可能用活根（`FrontendPropertyAccess.liveAssignmentRoot`），且须同时满足：

- 本次读取不调用 getter（没有 getter，或在自身 getter 内带 `"raw"`）。
- 本次提交不会走自定义 setter（没有 setter、写带 `"raw"`，或属性静态类型是 `Array`、`Dictionary`、对象、`Packed*Array`）。

其余一律在右值之前取快照，包括 `self.x`、`h.x`、静态属性。`Variant` 不算已知共享类型：只要提交会经过自定义 setter，即使当前装着数组也先取快照。

`a = [1]`，`rhs()` 把 `a` 换成 `[2]` 并返回 `9`，执行 `a[0] = rhs()`（结果列为旧数组、当前值）：

| 目标 | 结果 |
| --- | --- |
| 裸名实例 `Array`，没有 getter（含只有 setter） | `[1]`、`[9]`：右值之后才读 `a` |
| 同上，位于 `a` 自己的 getter 内 | 同上 |
| 本次读取调用 getter，或写成 `self.a[0]`、`h.a[0]`、`d.a[0]`（`d: Variant`） | `[9]`、`[2]`：右值之前读一次 |
| 静态属性，裸名或 `self.` | `[9]`、`[2]` |

实例属性 `p = Vector2(3, 4)`，`reset()` 把 `p` 改成 `(7, 8)` 并返回 `2.0`，执行 `p.x += reset()`：

| 场景 | `p` |
| --- | --- |
| 没有访问器；只有 getter 且在自身 getter 内；只有 setter 且在自身 setter 内 | `(9, 8)` |
| 只有 setter 且在普通函数内（`p: Variant` 装同一向量也一样）；`self.p.x`；静态属性；引擎属性 `position.x` | `(5, 4)` |

只有 setter 的 `items: Variant = [3, 4]`，`items[0] += reset()`（`reset()` 把 `items` 换成 `[7, 8]` 并返回 `2`）之后，旧数组是 `[5, 4]`，`items` 仍是 `[7, 8]`，setter 只在 `reset()` 内调用一次。

活根到实际用到时才读，末端下标也能改绑它：`a = [1]`，`key()` 把 `a` 换成 `[2]` 并返回 `0`，`a[key()] += 7` 之后旧数组是 `[1]`，`a` 是 `[9]`。

深层回写沿用同一判定，只在提交根的下一层时刷新活根，不重算中间结果：

- `t.origin.x += rhs()` 的 `origin` 始终是快照。没有访问器时，右值替换了 `t`，新 `basis` 保留，`origin.y` 仍取旧快照。
- 要经过 setter 的 `Transform3D` 根不刷新：`rhs()` 换掉的 `basis` 被快照覆盖。
- `Array[Vector2]` 是共享根，即使在自身 getter 内，`points[0].x += swap()` 也把快照中的新元素提交到换入的新数组。

**直接作为右值的字段**：没有 getter 的实例字段 `x` / `self.x`（或自身 getter 内的裸 `x`）到使用时才读取。`x = 3`，`key()` 把 `x` 改成 `7` 并返回 `0`，`a[key()] = x` 写入 `7`，`+=` 也加 `7`。`h.x`、`x + 0`、`x if pick else 0` 和静态字段仍用算键之前的值。

**非赋值下标**（含用下标结果调用修改方法）不套用赋值根判定：

- 没有 getter 的实例属性，`a[k()]`、`self.a[k()]` 及其上的 `.append(7)` 在 `k()` 之后读 `a`。
- 本次读取要调用 getter 时，`g[k()]`、`self.g[k()]` 先调一次 getter，再算键。
- 静态类型查不到成员的动态接收者 `d.g[k()]` 保持动态顺序：先算键，再取容器。
- 静态属性一律先取容器，再算键：`a[k()]`、`C.a[k()]`、`self.a[k()]`、`h.a[k()]` 相同，没有 getter 也一样。`k()` 改绑 `a` 不改变本次读取的容器。

依据 Godot 赋值编译（[4.8](https://github.com/godotengine/godot/blob/4.8-stable/modules/gdscript/gdscript_compiler.cpp#L1073-L1090)、[4.5.2](https://github.com/godotengine/godot/blob/4.5.2-stable/modules/gdscript/gdscript_compiler.cpp#L1069-L1086)）：带 setter 且不在自身 setter 内、静态类型不是共享类型的成员先复制到临时值。与 Godot 现存的顺序差异见[属性访问器 §5.2](frontend_property_accessor_implementation.md)。

回归：`test_suite/unit_test/{script,validation}/accessor/` 下的 `assignment_order.gd`、`assignment_roots.gd`、`live_and_snapshot.gd`、`branching_targets.gd`、`static_order.gd`、`static_routes.gd`，以及 `FrontendLoweringBuildCfgPassTest`。

## 3. Mutating receiver call 合同

### 3.1 published surface

complex writable target 不引入新的 call item 或新的 call instruction。当前冻结为：

- `CallItem` 继续承载 ordinary call surface
- 若 receiver 还需要 post-call writeback，则同一个 `CallItem` 额外挂载一个 writable-route payload
- `CallMethodInsn` 继续是 exact / dynamic instance route 的唯一 call instruction surface

### 3.2 receiver leaf materialization

对 payload-backed call，`receiverValueIdOrNull` 当前是 dedicated receiver leaf value 的强合同：

- exact route 优先直接复用已发布的 receiver value slot
- payload-backed call 若缺失 dedicated `receiverValueIdOrNull`，视为 invariant violation
- body lowering 不会再按 payload 临时重读 leaf

也就是说，若某条 mutating receiver 需要“真实源 slot”而不是普通 temp，它必须在 CFG publication 阶段就作为 dedicated value surface 发布出来。

### 3.3 接收者和回写分别决定

- 精确调用和 `DYNAMIC_FALLBACK` 都复用已求值的接收者并发出 `CallMethodInsn`。即使保留根和叶的来源信息，也不意味着需要提交。
- 动态调用的 `reverseCommitSteps` 为空。`mayMutateReceiver` 对共享内容的修改保持保守，以保留直接槽别名和参数副本；body lowering 不为动态调用构建回写链，也不对它发运行期门控。
- 精确调用仍按声明可变性和每层载体判断。`Callable.bindv` 返回新值，`Signal.connect/disconnect` 修改连接而非句柄，所以即便元数据不是 `const`，这两种接收者也不回写。对确需提交的精确调用，外层 `Variant` 与赋值路径一样按载体门控。

### 3.4 continuation block 合同

runtime-gated reverse commit 可能插入 `apply / skip / continue` block，因此 body lowering 的 processor / registry / sequence-item 调度面必须显式线程化当前 block。

当前冻结为：

- `reverseCommitWithRuntimeGate(...)` 返回 active continuation block
- 后续 sequence item 必须继续附着到该 returned block
- call lowering 不得假设“所有后续 lowering 永远挂在原 lexical block 上”

### 3.5 direct-slot snapshot receiver 的写回合同

direct-slot mutating receiver 有两条执行路线：

- **alias 路线**：alias publication 成功，receiver value 直接绑定源 slot（`&$local` 原位修改），`reverseCommitSteps` 保持为空，禁止再补任何写回（自赋值会制造 destroy-then-copy 风险）。
- **snapshot**：无法证明后续实参满足 §4.3 时，调用使用的是 `cfg_tmp_*`。`appendCallReceiverCommitSteps(...)` 仅在精确调用可能修改接收者、root 与 leaf 均为 `DIRECT_SLOT` 且满足以下条件时追加 terminal `DIRECT_SLOT` step：
  - `LOCAL_VAR` 有写回资格；`PARAMETER` 还要求**声明类型**满足 `requiresReverseCommitForCarrierType(type, DIRECT_SLOT)`，即需要隔离的值类型或 `Variant`。`CAPTURE` 没有此资格。
  - 接收者类型已知时还须满足 `requiresDirectSlotSnapshotCommit(...)`。`Packed*Array` 的快照与源槽共享数组身份，无需写回。

body lowering 按已发布的 step 执行：静态共享类型跳过，`Variant` 由 `gdcc_variant_requires_writeback(...)` 决定，需写回时发射 `AssignInsn(rootSlot, tempCarrier)`。参数的目标是普通函数的局部副本或协程帧字段，不是借用的输入槽；副本的建立条件见 [CFG lowering](frontend_lowering_cfg_pass_implementation.md) §6.5。直接给参数换绑与修改共享内容不同：即使是 `Array`、`Dictionary`、对象或 Packed 参数，换绑也只改变本次调用的绑定。

**边界**：实参求值不能重绑定当前接收者槽。赋值不是合法实参表达式，闭包按值捕获，重入和挂起也不会暴露该槽。Packed 的共享只针对已进入函数的持有者；强类型 `ptrcall` 从原生参数重建包装函数局部的 `Variant`，元素修改不会传回调用者。`call` 和 GDCC 内部调用保留共享。

## 4. Direct-slot alias publication 合同

### 4.1 允许的 alias root

当前 direct-slot mutating receiver alias 只允许以下 surface：

- `SelfExpression`
- `IdentifierExpression + LOCAL_VAR`
- `IdentifierExpression + PARAMETER`
- `IdentifierExpression + CAPTURE`

以下 surface 当前明确不在 alias root 支持面：

- `IdentifierExpression + SELF`
- `receiverValueIdOrNull == null` 时由 call execution fallback 提供的 implicit self receiver

它们的语义必须区分：

- `SelfExpression`
  - 是显式语法节点
  - 可作为 alias root
  - 安全性来自 `self` slot 不可被用户代码重绑定
  - 若它作为 supported assignment target 的 receiver prefix，semantic 阶段必须已经发布该具体 `SelfExpression` 的 `expressionTypes()` fact，CFG / body lowering 只消费该 frozen fact
- `IdentifierExpression + SELF`
  - 在当前代码库中不是合法 published surface
  - analyzer 只会对显式 `SelfExpression` 发布 `SELF`
  - 若它泄漏到 builder 或 body lowering，必须 fail-fast
- implicit self receiver
  - 只发生在 call execution fallback
  - 没有 dedicated receiver value id
  - 不属于 alias publication surface

### 4.2 ordinary read 与 alias read 的分层

当前有意保持以下分层：

- ordinary identifier/self read 继续发布为普通 value surface
- direct-slot mutating receiver 才允许发布 `DirectSlotAliasValueItem`
- `DirectSlotAliasValueItem` 不是“通用 direct-slot read”，而是“保留 live source slot 绑定的专用 receiver value”

这保证 alias 不会静默渗透到普通 read 路线。

显式 `self` 的 assignment-target prefix 只把已经复现并落地的 direct property route 纳入合同：

- `self.<property> = value` 可以形成 `RootDescriptor(kind = DIRECT_SLOT, anchor = SelfExpression)` 与 `LeafDescriptor(kind = PROPERTY, memberName = <property>)`。
- 该 route 依赖 sema 已发布的 `SelfExpression` type fact；writable-route payload 不负责补推 receiver type，也不负责恢复 `IdentifierExpression + SELF`。
- `self.transform.origin = value`、`self.payloads[i] = value`、`self.<property> += value` 分别属于 nested owner route、container mutation、compound read-modify-write 合同；它们不能因为 direct `self.<property> = value` 已闭合而被隐式纳入同一验收面。

### 4.3 identifier-backed alias 的 no-rebinding 约束

`LOCAL_VAR` / `PARAMETER` / `CAPTURE` root 只有在后续实参全部属于 proven no-rebinding 子集时才允许 alias publication。

当前分类原则是：

- proven safe：
  - `IdentifierExpression`
  - `LiteralExpression`
  - `SelfExpression`
  - 由上述节点递归组成且没有 effect-open surface 的 unary / binary / cast / type-test / conditional / property / subscript read
- fail-closed snapshot fallback：
  - `AssignmentExpression`
  - `CallExpression`
  - `AttributeCallStep`
  - 任何当前尚未被显式证明 safe 的 future/unknown form

这条合同的重点不是“显式扫描到了哪些节点名”，而是：

- 只有已经被 builder 明确证明不会重绑定同一 direct-slot root 的参数子树，才允许 live-slot alias 穿过参数求值阶段
- 一旦未来新增 rebinding form，若它没有进入 safe 分类，就必须默认回退 snapshot，而不是静默穿透 alias

回退 snapshot 后，是否发布 terminal `DIRECT_SLOT` step 由 §3.5 决定。

### 4.4 CAPTURE 的当前结论

`CAPTURE` 已进入 lambda storage 合同（`construct_lambda` + capture block 拷贝），并作为
`DirectSlotAliasRootKind.CAPTURE` 放行 direct-slot alias root：

- capture-backed identifier 的 mutating receiver 可以发布 alias，alias 绑定 lambda 自身的捕获槽
- 对 capture 名的**赋值**仍保持 copy-on-capture（不 rebound 外层槽），不在 alias 范围内
- packed 捕获经 Variant 持有者拷贝与外部变量共享数组身份，mutating call 的变更双向可见（与解释器一致）

## 5. writeback family 与 runtime helper 合同

### 5.1 静态 family matrix

`FrontendWritableTypeWritebackSupport` 是“哪些 statically known carrier family 需要 reverse commit”的 frontend 共享真源；对 `Packed*Array` 的回答按 route provenance（`WritebackRouteProvenance`）分流，不再只按 family 二值。

当前固定为：

- `false`（与 route 无关）
  - `Array`
  - `Dictionary`
  - `Object`
  - primitive family
- `true`（与 route 无关）
  - struct value-semantic builtin family（`String`、`Vector*`、`Color` 等）
  - `Variant`
- `Packed*Array`（按 provenance）
  - `false`：直接槽、静态属性、脚本属性、容器元素、动态属性及引擎属性上的方法调用。
  - `true`：`GENERIC`，即赋值给已知引擎属性上的 Packed 副本，例如 `poly.polygon[0] = v`。
- `requiresDirectSlotSnapshotCommit(...)` 只排除 Packed；参数根还须通过 §3.5 的声明类型判定。

`Variant` 在静态 helper 中返回 `true` 的含义不是“必定写回”，而是“静态阶段还不能证明该 carrier 属于 shared/reference family，需要交给 runtime helper 继续细分”。

### 5.2 runtime helper

`gdcc_variant_requires_writeback(...)` 是 backend-owned runtime helper，职责只限于回答“当前 `Variant` carrier 这一层是否需要 outer-owner writeback”。

当前矩阵固定为：

- 返回 `false`
  - `NIL`
  - `BOOL`
  - `INT`
  - `FLOAT`
  - `ARRAY`
  - `DICTIONARY`
  - `OBJECT`
  - 全部 10 个 packed kind（`PACKED_BYTE_ARRAY` / `PACKED_INT32_ARRAY` / `PACKED_INT64_ARRAY` / `PACKED_FLOAT32_ARRAY` / `PACKED_FLOAT64_ARRAY` / `PACKED_STRING_ARRAY` / `PACKED_VECTOR2_ARRAY` / `PACKED_VECTOR3_ARRAY` / `PACKED_COLOR_ARRAY` / `PACKED_VECTOR4_ARRAY`）——Variant-backed 共享身份无需写回；`PACKED_VECTOR4_ARRAY` 必须显式列出，不得落入 default
- 返回 `true`
  - `String`
  - `StringName`
  - `NodePath`
  - `Vector*`
  - `Rect*`
  - `Plane`
  - `Quaternion`
  - `AABB`
  - `Basis`
  - `Transform*`
  - `Projection`
  - `Color`
  - `RID`
  - `Callable`
  - `Signal`
- 对未列举 future `Variant` kind 默认返回 `true`（冻结合同：未知 kind 保守 true，防止新增 value-semantic family silent false-negative）

### 5.3 helper 的边界

runtime helper 不参与：

- callable resolution
- receiver provenance 重建
- owner route 解释

它只回答当前 `Variant` carrier family 的 writeback gate。property leaf / method result / ordinary local 的 provenance 仍由 frozen writable-route payload 决定。

## 6. Backend alias-safety 合同

### 6.1 `PROVEN_NO_ALIAS` 与 `MAY_ALIAS`

backend 对 destroyable non-object slot write 已集中收口到 `CBodyBuilderAliasSafetySupport.classifyNonObjectSlotWriteAliasSafety(...)`。

当前原则是：

- `PROVEN_NO_ALIAS`
  - 只覆盖当前代码库能直接证明的窄集合
  - 允许继续使用 direct-copy-to-slot 快路
- `MAY_ALIAS`
  - 任何无法稳定证明 no-alias 的组合都必须落到这里
  - 包括 direct self-assign、`ref=true` parameter 间接别名、address-bearing source、`ExprTargetRef` 等 open provenance surface

### 6.2 `MAY_ALIAS` 路径的强制顺序

`MAY_ALIAS` 路径至少必须满足：

1. 先从 `source_ptr` 复制出 stable carrier
2. stable carrier 完成后才允许 destroy old target
3. destroy old target 后再把 stable carrier 写入 target
4. stable carrier 被 target consume 后不得再按普通 temp destroy 一次

这里的 stable carrier 必须是真独立 owner，不能是浅层 struct copy。

### 6.3 当前已明确防住的错误

当前实现已经明确防止以下错误重新出现：

- `destroy(target); target = copy(&target);`
- “先 copy 到普通 temp，再在 target 接管后 destroy temp”导致的二次销毁
- backing-field getter / self-setter 场景重新退化为 shallow temp materialization

## 7. Godot 对齐边界

### 7.1 `Packed*Array` provenance 比 family 更重要

是否需要 writeback，不能只看“当前 carrier 是不是 `Packed*Array`”。当前必须继续区分：

- 内建引擎属性 mutating-call route（`ENGINE_PROPERTY_CALL`）
  - 例如 `poly.polygon.push_back(...)`
  - **不写回**：引擎 getter 返回副本，解释器中该 mutation 同样不持久；gdcc 严格对齐（这是有意的行为变更，旧的 property writeback 已移除）
- 内建引擎属性赋值 route（`GENERIC` / assignment）
  - 例如 `poly.polygon = p`、`poly.polygon[0] = v`
  - 写回保留：read-modify-write 语义，解释器中持久
  - `InstancePropertyCommitStep.engineProperty` 标记已知引擎属性，`ReverseCommitRouteOrigin` 区分修改方法和赋值。
- GDCC 脚本属性 route（`SCRIPT_PROPERTY`）
  - 例如 `self.payloads.push_back(...)`
  - 不写回，共享存储已改变。把旧引用存回会触发 setter，也可能覆盖重绑后的值。
- Array/Dictionary 中的 Packed 元素：不重新存回该元素。
- method result route
  - 例如 `curve.get_baked_points().push_back(...)`
  - 不得写回到原 receiver
- ordinary local route（`DIRECT_SLOT`）
  - 例如 `var pts = poly.polygon; pts.push_back(...)`
  - 只修改 local，不反向写回 property
  - 实现上对应 §3.5 的两条路线：alias 成功时原位修改 local；alias 被拒绝走 snapshot 时，packed 的 snapshot 与源 slot 共享身份，mutation 直接可见，无需 commit step；struct 值语义 carrier 仍需把变更后的 temp 写回 local slot。二者都不产生 property store

同一个 runtime family 若 provenance 不同，Godot 语义就可能不同。runtime gate 只能判断当前层 carrier family，不能替代 provenance。

### 7.2 动态方法不重绑接收者

`self.payloads.push_back(seed)`、`box.payloads.push_back(seed)` 先读一次属性，再用读取值调用方法；共享数组就地修改，不再把旧引用存回 `payloads`。`Variant` 值上的 `p.length()`、`p.position.length()` 以及 `d: Variant` 上的 `d.p.length()` 也不向任何一层提交。

这与赋值不同。`p.x += 2.0` 在 `p` 装着 `Vector2` 时修改了分量，需要把向量写回；`p.dot(k())` 未修改向量，若 `k()` 改绑 `p`，写回会覆盖新值。运行期门控只检查载体种类，不判断方法是否修改了载体，不能用于决定动态方法回写。

## 8. 长期风险与后续工程提醒

### 8.1 accessor / setter 重入风险

在 setter 内调用 `self.p.length()` 只读属性。如果动态调用把未修改的值再交给 setter，可能造成无穷递归。是否直接访问存储由前端针对当前属性、当前方向及裸名来源发出 `"raw"`，不能由后端用函数名或接收者槽名猜测。

### 8.2 payload 双账本风险

payload 若重新承载求值解释，或 body lowering 恢复 AST replay，就会重新制造“ordinary items 一套、payload 一套”的双账本漂移。这条边界必须持续防守。

### 8.3 runtime helper 覆盖面风险

`gdcc_variant_requires_writeback(...)` 对未列举 future `Variant` kind 的默认策略必须保持保守 `true`。若改成保守 `false`，新增 value-semantic family 会 silent false-negative。全部 10 个 packed kind 已显式列入 `false` 组（含 `PACKED_VECTOR4_ARRAY`）；新增 packed-like kind 时不得依赖 default 分支“顺带正确”，必须显式分类。

### 8.4 性能与 code size 风险

对 `Variant` 载体按层回写会增加分支和 block 数量。当前的开销控制手段必须保持：

- 只对 runtime-open `Variant` carrier 发 gate
- statically shared/reference carrier（`Object`/`Array`/`Dictionary`）直接 fast-skip；packed 按 §5.1 的 provenance 静态答案走 fast-skip 或 inline writeback
- statically 仍需 commit 的 carrier 直接 inline writeback
- 动态方法调用根本不进入回写路径，不为它发 gate 或额外分支。

## 9. 回归测试基线

至少要继续覆盖以下测试面：

- frontend CFG / body lowering
  - frozen writable-route payload shape
  - assignment payload-only final store
  - carrier-threaded reverse commit
  - static gate 只看 current carrier type + route provenance
  - 赋值中的 `Variant` 载体按层门控并衔接 continuation block
  - direct-slot alias publication 的 happy / negative path（含 `CAPTURE` root 放行）
  - 精确调用的直接槽快照、终端提交位置和 Packed 豁免；动态方法在别名和快照两种情况下均无提交
  - Packed：脚本属性和容器元素不回写，已知引擎属性的方法不写回，下标赋值保留
  - `IdentifierExpression + SELF` fail-fast
  - assignment / call 不得重复 getter / subscript get / pack / unpack
- backend / codegen
  - `gdcc_variant_requires_writeback(...)` helper emission
  - value-semantic / shared family matrix（10 个 packed kind 全 `false`，含 Vector4）
  - non-object slot write `PROVEN_NO_ALIAS` / `MAY_ALIAS`
  - 访问器内按方向使用 `"raw"` 的存储访问
- integration
  - typed property-backed mutating receiver
  - `Variant` 属性上的动态调用只读接收者，不触发 setter 或覆盖实参求值时换入的新值
  - ordinary local/parameter direct-slot snapshot receiver（含 loop + nested-call argument 场景）
  - `PackedInt32Array`（runtime gate `false`）与 `String`（runtime gate `true`）两条 runtime helper 路线
  - 内建引擎属性：mutating-call 不持久 / 下标赋值持久的双跑锚定
  - key/index side effect route

当前代码库中已被明确用作锚点的测试类包括：

- `FrontendWritableRouteSupportTest`
- `FrontendLoweringBodyInsnPassTest`
- `FrontendBodyLoweringSessionTest`
- `FrontendCfgGraphTest`
- `FrontendLoweringToCProjectBuilderIntegrationTest`
- `CBodyBuilderPhaseCTest`
- `CAssignInsnGenTest`
- `CParameterAssignmentCodegenTest`
- `CLoadPropertyInsnGenTest`
- `CStorePropertyInsnGenTest`
- `CGenHelperTest`

## 10. 非目标

当前实现明确不做：

- 把 writable route 提升成公共 LIR place/reference model
- 为 dynamic call 新增专用 LIR instruction
- 让 backend 从 call/property/index instruction 反推 frontend owner route
- 把 capture 名的**赋值**提升为 rebound 外层槽（copy-on-capture 保持）
- 用阶段性计划文档继续充当长期事实源

## 工程反思

1. complex writable target 的核心不是“多几个 store 指令”，而是把 value evaluation 与 owner-route writeback 明确拆成两层合同。
2. direct-slot alias publication 必须保持极窄 surface；一旦把它泛化成普通 identifier/self read，就会很快引入难以证明的 rebinding 与 alias 漂移。
3. runtime gate 只能回答 family，不能回答 provenance。property route、method result route、ordinary local route 的区分必须继续由 payload 冻结。
4. backend alias-safety 不能只修 direct self-assign；只有把 `PROVEN_NO_ALIAS` / `MAY_ALIAS` 明确收口到 shared support，才能防住后续更隐蔽的间接别名回归。
5. 实现文档必须只保留当前事实、长期约束与风险边界；实施步骤、完成记录与临时验收应留在提交历史，而不是继续污染事实源。
