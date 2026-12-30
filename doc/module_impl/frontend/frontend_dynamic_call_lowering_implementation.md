# Frontend Dynamic Call Lowering Implementation

> Updated: 2026-04-11
>
> 本文档是 frontend `DYNAMIC` method-call lowering 的事实源。
> 不再记录阶段性步骤、完成进度或实施流水账；若合同变化，应直接改写当前状态。

## 1. 维护合同

- 本文档覆盖 shared semantic、compile gate、CFG builder、body lowering 与 backend 之间关于 dynamic method call 的长期合同。
- 本文档只描述“当前已冻结并由代码实现承担”的事实，不描述历史修复步骤。
- 若以下任一事实发生变化，至少要同步更新：
  - 本文档
  - `frontend_rules.md`
  - `frontend_lowering_cfg_pass_implementation.md`
  - 与 call / chain / compile-check / typed-boundary 直接相关的代码注释

---

## 2. 当前支持面

frontend 当前正式支持的 dynamic call surface 是：

- `FrontendResolvedCall(status = DYNAMIC, callKind = DYNAMIC_FALLBACK)`
- receiver route 必须是 instance-style runtime value
- call lowering 继续复用现有 `CallItem` 与 `CallMethodInsn`
- 这条复用合同只冻结 call instruction surface，不再把 receiver 语义冻结成“永久 direct pass-through”

这条路由覆盖的典型来源包括：

- 未声明类型或显式 `Variant` receiver 上的方法调用
- runtime-open object receiver 上的方法调用
- `PackedInt32Array`、`Array`、`Dictionary` 等运行时值先流入无类型变量，再调用成员方法

典型示例：

```gdscript
func ping(v):
    return v.size()
```

```gdscript
func ping(worker):
    return worker.ping()
```

以下内容不属于当前合同：

- type-meta / static / global dynamic fallback
- callable-value invocation
- 新增 dynamic-call 专用 LIR 指令

---

## 3. Published Fact 合同

### 3.1 Call route 真源

`analysisData.resolvedCalls()` 发布的是 callable route fact，而不是 call result type 的唯一真源。

对 dynamic call 来说，这张表冻结的是：

- 该调用已经被 frontend 接受为 runtime-open route
- callable name 已冻结
- receiver family 已冻结

它不承担以下职责：

- 为 `DYNAMIC` call 提供 exact callable signature
- 作为 `DYNAMIC` call result type 的唯一真源

### 3.2 Call result type 真源

call result type 的正式真源是 call anchor 对应的 `analysisData.expressionTypes()`。

因此：

- `RESOLVED` call 继续发布 exact result type
- `DYNAMIC` call 继续发布 `Variant`
- body lowering 不得回退为从 `resolvedCall.returnType()` 为 `DYNAMIC` call 二次推导结果类型

### 3.3 接收者只求值一次

`CallItem.receiverValueIdOrNull` 冻结已求值的接收者，`CallMethodInsn` 直接使用这个值。带 writable payload 的调用必须有独立接收者值，不能按 payload 重读属性或重算下标。隐式 `self` 的调用回退不是直接槽别名。

- `DYNAMIC_FALLBACK` 保留 `mayMutateReceiver` 对直接槽别名、参数副本的保守判断。显式 `self` 可以用别名；局部、参数、捕获变量只有在后续实参可证明不会重绑时才发布 `DirectSlotAliasValueItem`。捕获别名指向 lambda 自己的槽。普通读取不走别名；嵌套调用等不安全实参要求先取接收者快照。
- **动态调用不回写接收者。** 即使 payload 记录了根与叶，`reverseCommitSteps` 也为空，不能提交外层，不能按方法名猜 `const`，也不发 `gdcc_variant_requires_writeback`。`p.length()`、`p.position.length()`、`d.p.length()` 不调用 setter；`p.dot(k())` 中 `k()` 重绑 `p` 后，原快照不得覆盖新值。
- 两个目标中修改内容的内建方法作用于共享容器（包括全部 Packed 数组），不需要把容器重新存回属性。`Callable.bindv` 返回新值；`Signal.connect/disconnect` 修改连接，不修改句柄。这两种精确接收者也不因非 const 标记而触发回写。
- 精确调用仍由已解析签名、接收者可变性和各层载体共同决定是否提交。赋值是独立路径：`p.x += rhs()`、`poly.polygon[0] = v` 等仍按写入层判断，不能把动态**方法调用**的规则套到它们上。

call-route / dispatch 的长合同仍以本文档为准；receiver-side writable chain / writeback 的长合同由 `frontend_complex_writable_target_implementation.md` 约束。

---

## 4. Lowering 合同

### 4.1 Lowering-ready call 状态

compile gate、CFG builder 与 body lowering 对 call 的 lowering-ready surface 必须保持一致：

- `RESOLVED` -> lowering-ready
- `DYNAMIC` -> lowering-ready
- `BLOCKED` / `DEFERRED` / `FAILED` / `UNSUPPORTED` -> 不得进入 executable-body lowering

若这些非 lowering-ready 状态仍流入 body lowering，应作为 invariant violation fail-fast。

### 4.2 `DYNAMIC_FALLBACK` 继续复用 `CallMethodInsn` surface

dynamic route 的 lowering 当前冻结为：

- `DYNAMIC_FALLBACK` 的 call emission 继续 lower 为普通 `CallMethodInsn`
- receiver 必须是 `FrontendReceiverKind.INSTANCE`
- `methodName` 继续使用已发布的 `callableName`
- 不得把该路由改写成 `CallStaticMethodInsn`
- 不得把该路由改写成 `CallGlobalInsn`
- 不得新增 `CallDynamicMethodInsn` 一类的新指令来承接它
- `CallMethodInsn` 使用已经求值的接收者；动态调用结束后保持当前 block，不提交接收者。

### 4.3 参数与结果边界

exact route 与 dynamic route 的参数物化边界必须继续分离：

- exact `RESOLVED` route
  - body lowering 可以读取 selected callable signature
  - fixed parameter 与 vararg tail 继续走 ordinary boundary materialization
- `DYNAMIC_FALLBACK` route
  - body lowering 不读取 exact callable signature
  - body lowering 不为参数臆造 fixed parameter type
  - 已求值的 argument slot 直接透传给 `CallMethodInsn`
  - packed 实参的存储本身即 Variant-backed：传参即共享身份，callee 的 mutation 对调用方天然可见，不需要也不允许追加任何 snapshot/commit step
  - receiver 侧若已被 CFG 发布为 writable access-chain payload，则由独立 writable-route logic 处理，不属于 ordinary argument boundary 合同

dynamic call 的 published result slot 继续固定为 `Variant`。

若这个 `Variant` 结果随后流入强类型 assignment / fixed call parameter / return boundary：

- frontend 继续复用 ordinary boundary helper 做后续 `UnpackVariantInsn`
- 允许的 typed-boundary conversion 仍以 `frontend_implicit_conversion_matrix.md` 为唯一真源
- call instruction emission 本身不得内嵌这类后续 typed-boundary unpack

---

## 5. Backend 边界

backend dynamic dispatch 继续承担 runtime-open 调用的运行时职责：

- 运行时方法查找与分派
- 为 dynamic call route 生成实际调用代码
- 以 `Variant` 形式发布 dynamic call 的直接结果

frontend body lowering 不承担以下职责：

- 为 `DYNAMIC` call 重新做 overload 选择
- 为 `DYNAMIC` call 恢复 fixed callable signature
- 在 call emission 阶段把 dynamic route 重新收紧成 exact route

frontend 重新介入的位置只有两个，而且都必须受已发布事实约束：

- 当 dynamic call 已发布的 `Variant` 结果继续跨越 ordinary typed boundary 时，frontend 负责插入对应的普通 boundary `(un)pack`
- 接收者求值与别名选择由 CFG 冻结；frontend 不为调用结果重建接收者、重做分派或补做回写。

---

## 6. Fail-closed / Fail-fast 合同

以下情况必须保持明确失败，而不是 silent fallback：

- call anchor 缺失已发布的 `FrontendResolvedCall`
- `DYNAMIC_FALLBACK` 不使用 instance receiver route
- call anchor 缺失已发布的 `expressionTypes()` result fact
- compile gate 本应拦截的非 lowering-ready call 状态仍流入 body lowering

换言之，dynamic call 支持的是“明确发布为 runtime-open 的 instance method route”，不是“body lowering 临场猜一个能跑的回退路径”。

---

## 7. 回归锚点

涉及本文档合同的修改，至少要继续覆盖以下回归锚点：

- `FrontendLoweringBodyInsnPassTest`
  - `runLowersDynamicInstanceCallsIntoCallMethodInsnWithVariantResultSlot`
  - `runLetsDynamicCallResultsCrossTypedCallBoundariesThroughOrdinaryUnpack`
  - `runKeepsDynamicConstLikeDirectSlotReceiverOnAliasSurface`
  - `runKeepsDynamicDirectSlotSnapshotWithoutWriteback`
  - `runReadsDynamicPropertyAgainAfterCallWithoutWriteback`
  - `runUnpacksDynamicPropertyCallResultWithoutReceiverWriteback`
  - `runKeepsExplicitVariantPropertyCallOnItsSnapshotWithoutWriteback`
  - `runUsesDynamicCallResultAsKeyWithoutWritingBackEitherReceiver`
  - `staticVariantReceiverCallsUseEachLoadedValueWithoutStoringItBack`
  - `runFailsFastWhenSyntheticDynamicFallbackDoesNotUseInstanceReceiverRoute`
  - `runSkipsWritebackForBuiltinEnginePropertyPackedReceiverMutatingCall`（7a：内建引擎属性 packed mutating-call 不写回）
  - `runKeepsBuiltinEnginePropertySubscriptWritebackOnAssignmentRoute`（7c：内建引擎属性下标赋值写回保留）
- `FrontendWritableRouteSupportTest`：脚本 Packed 属性共享修改不重绑；精确引擎 Packed 属性的方法不写回，下标赋值要写回。
- `FrontendLoweringToCProjectBuilderIntegrationTest`
  - `lowerFrontendDynamicInstanceCallRoutesBuildNativeLibraryAndRunInGodot`
  - `lowerFrontendDynamicVariantReceiverWritebackBuildNativeLibraryAndRunInGodot`
- `FrontendCompileCheckAnalyzerTest`
  - `DYNAMIC` call 不得被误判为 compile blocker

---

## 8. 架构反思

本区域已经沉淀出的长期结论是：

- dynamic call 的关键不是新增更多 lowering 分支，而是冻结 upstream published fact 合同
- body lowering 只消费 graph + published semantic facts，不能回退成第二套 call resolver
- route fact 与 result type fact 必须分离建模：`resolvedCalls()` 管 route，`expressionTypes()` 管 result type
- ordinary typed-boundary conversion 与 runtime-open dynamic dispatch 是两条并列合同，不能混写成同一层责任
- 动态分派与可写路径是两件事。接收者可以通过别名原地修改共享内容，但不重新赋值。

后续若要扩张 dynamic call surface，必须继续按以下顺序推进：

1. 先冻结 shared semantic / compile gate / published fact 合同
2. 再冻结 CFG item surface
3. 最后接 body lowering 与 backend

不得反过来用 lowering 侧的局部实现去倒逼 semantic side table 临时补洞。
