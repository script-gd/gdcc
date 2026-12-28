# Frontend 函数参数重新赋值实施计划

> 在生成函数体 LIR 之前，从已经确定的写入路径找出可能被改写的参数。只为这些参数建普通局部变量，在函数入口复制一次。保留原参数、调用约定和后端对借用变量的拒写检查。

## 文档状态

- 状态：待实施。以 `b0716f36` 的源码为基线；本文是计划，不替代已落地的事实源。
- 同时解决两类问题：`n = 1`、`n += 1` 等重新绑定编译失败；值类型参数的字段写入（含嵌套写回）误改调用者。
- 不处理 Packed 数组经强类型入口丢失共享、有参 `_init`、`float` 与整数混合运算。不新增下标、属性访问器、调用或类型转换语法。
- 依据：`doc/module_impl/common_rules.md`、本目录 `frontend_rules.md`、`frontend_complex_writable_target_implementation.md`、`frontend_lowering_cfg_pass_implementation.md`、`frontend_lambda_implementation.md`、`frontend_await_implementation.md`、`frontend_parameter_default_implementation.md`；`doc/module_impl/backend/assign_insn_implementation.md`、`doc/gdcc_ownership_lifecycle_spec.md`、`doc/gdcc_low_ir.md`、`doc/gdcc_c_backend.md`、`doc/test_suite.md`。

## 1. 问题与验证边界

```gdscript
class_name ParameterExample
extends Node

func next_value(n: int) -> int:
    n += 1
    return n

func change_origin(t: Transform2D) -> float:
    t.origin.x = 1.0
    return t.origin.x
```

**实测基线。** 分开编译两个函数，避免第一个失败掩盖第二个。Godot 4.5.2 和 4.8 解释执行，初值为 7 时，按 `[返回值, 调用者原变量对应的值]` 记录，分别是 `[8, 7]`、`[1, 7]`。已有 GDCC 产物编译前者报 `Cannot assign to reference variable 'n'`；后者的同类写入在强类型调用扩展时得到 `[1, 1]`，动态调用正常。`Vector2.x`、`Basis.x.x` 也观察到同类泄漏。这里的“强类型”指接收者和实参类型均已知且精确匹配，不能只把动态调用的返回值转成目标类型。

两个引擎都实测了下列规则：

- 外层 `seed` 初值 7，第一次构造闭包后加一，再构造闭包再加一，最后调用两者，得到 `[7, 8, 9]`；中间闭包再构造一层时，内层读到中间闭包保存的值。
- `Array`、`PackedInt32Array` 初值 `[7]`，先改元素为 9，再重绑到新容器并写 2，函数内看到 2，调用者看到 9。共享的是原容器的内容，不是参数槽。
- 已有扩展的真正挂起、恢复路径未复现普通函数的参数拒写。静态 `Vector2`、`String` 下标赋值目前会被前端拦下，不能用作本功能的正例；用受支持的 `Variant` 下标或含值类型元素的容器覆盖。

已有产物还复现了普通函数、lambda 自有形参及命名 setter 函数体的写入拒绝；同一 callable 中 `for n`、`match` 的 `var n` 遮蔽参数 `n` 均在 `sema.variable_binding` 报错。历史扩展对照和本次语法探针使用的是已有构建产物，不代表当前提交重建后的结果。以下源码位置已按基线核对；实施时从当前源码重现，不能把预期行为当作通过记录。

**源码推断。** Java 路径以下相对 `src/main/java/gd/script/gdcc/`，测试类相对 `src/test/java/gd/script/gdcc/`。

1. `frontend/sema/analyzer/FrontendVariableAnalyzer.bindParameter` 把 AST `Parameter` 作为声明身份；`CallableScope` 允许参数赋值。`lir/LirFunctionDef.addParameter` 则建立同名 `ref=true` 的输入槽，这两个事实都合理。
2. `FrontendBodyLoweringSession.resolveDirectWritableRootSlot` 原样返回 `binding.symbolName()`。裸赋值经 `FrontendWritableRouteSupport` 发 `assign`，命中 `backend/c/gen/CBodyBuilder.targetOfVar`；即便绕过这里，`assignVar` 还会走 `checkTargetAssignable`。
3. 字段写入可直接调用 `StorePropertyInsnGen` 的 setter，不产生对参数的 `assign`。强类型入口 `ptrcall` 可能把调用者的结构体地址交给函数，最后的 setter 就写进该地址。只处理裸赋值或仅改 `AssignInsnGen` 都不够。

**尚待验证。** 实现后的 C、引用计数、动态分支和三种调用结果须按第 4 节实测。没有把“每次强类型调用都走 `ptrcall`”或“每个非 const 方法都实际改值”当成前提。

## 2. 设计合同

### 2.1 判定“可能被写”

由 `frontend/lowering/pass/FrontendLoweringBodyInsnPass.run` 在全部 `FrontendLoweringBuildCfgPass` 结果可用后、第一条函数体指令生成前，按 `FunctionLoweringContext` 计算。只消费 `requireFrontendCfgGraph()`、`analysisData` 已发布的绑定、调用与 lambda 计划、函数壳的参数类型。**不重扫赋值 AST、不重新解析类型或调用、不从 C 指令猜写入。** 函数与 lambda 分图处理；有条件分支、循环或提前返回时取图内所有 `SequenceNode.items()` 的并集，不做路径可达性优化。

对 `AssignmentItem.writableRoutePayload()` 以及有 `writableRoutePayloadOrNull()` 的 `CallItem` 查看 `root`。只接受 `DIRECT_SLOT` 且 `root.anchor()` 是绑定为 `PARAMETER` 的标识符。先用绑定确定声明，再按**本函数**的参数名取得槽类型；不能按字符串搜索整个类。`VALUE_ID`（如调用返回值）、`SELF_CONTEXT`、`STATIC_CONTEXT`、显式 `self`、局部变量和 `CAPTURE` 均不算参数写入。

| 已发布路径 | 是否建立局部副本 | 理由 |
|---|---|---|
| `AssignmentItem` 的 leaf 为 `DIRECT_SLOT` | 一律建立，不按类型筛掉 | `n = rhs`、`n += rhs`、`p = p`、对象赋空、容器换绑都写槽。两种赋值最终都由 `FrontendCfgGraphBuilder.buildAssignmentCommit` / `buildCompoundAssignmentCommit` 发布同一种提交项 |
| leaf 为 `PROPERTY` / `SUBSCRIPT`，包括 `v.x`、`t.origin.x`、`p[0].x` | 根据**根参数声明类型**判定，不看最后字段的类型 | 直接写隐式 owner 时可能没有任何 `reverseCommitSteps`；嵌套时则可能在最后一层写回根 |
| `CallItem`，`FrontendCallMutabilitySupport.mayMutateReceiver(resolvedCalls().get(callAnchor))` 为真 | 与成员写同一根类型规则，覆盖 alias、snapshot、嵌套接收者以及无返回槽的语句调用 | `Variant` 动态派发不能仅凭方法名推断只读。内建方法以 API 的 `is_const` 为准 |
| 普通读取、仅传作参数、构造闭包、已知 const 调用、静态调用 | 不建立 | 此处没有写当前参数的路径 |

根类型规则复用 `FrontendWritableTypeWritebackSupport.requiresReverseCommitForCarrierType(type, DIRECT_SLOT)`，这里问的是**根槽的值是否需要隔离**，不是是否发布某一个反向提交步骤。值语义 builtin 与 `Variant`（含无类型形参）为真；`Array`、`Dictionary`、对象、Packed 和原始标量为假。不要用仅排除 Packed 的 `requiresDirectSlotSnapshotCommit` 替代这个判定。`Array[Vector2]` 内元素写回数组，而不是换绑参数；反之 `t.origin.x` 的叶子是 `float`，根 `Transform2D` 仍必须隔离。

只要同一声明命中过一次，整个函数的读写都用副本，含首次写之前、未走写分支的路径和捕获操作。显式 `Variant` 的 `values.size()` 也属“可能写”，会复制；静态 `Array.size()` 不会。只读零开销的断言针对**可证明没有参数写入**的函数，不对动态方法名做白名单。

`for` 迭代槽、`match` 绑定槽自身不是写参数的证据，同一 callable 非法遮蔽沿用原诊断。不同函数、同名 lambda 形参按声明身份隔离。`self` 是隐式接收者，不在显式参数集合；普通静态函数没有隐式首参。虚方法重写、信号回调、命名 setter 中的普通函数体按同一规则处理，不改方法签名。信号声明本身没有函数体；`CCodegen` 合成的 `_field_setter_*` 只读 `value`。现有内联 `set(value):` 的 suite 不生成这段用户函数体，本次不把它当作已支持的 setter 正例。

### 2.2 统一槽位与 lambda

用一个 body pass 内的只读布局，按 AST `Parameter` **对象身份**关联副本，按函数分别持有“原参数名 → 局部槽”和“原捕获名 → 本层捕获槽”。现有 `FrontendVariableAnalyzer.defineCaptureGuarded`、`FrontendSuiteResolver.fillCaptureType` 保留 `LambdaCaptureEntry.sourceDeclaration()`；转捕获的 `sourceKind` 可以是 `CAPTURE`，不能只查第一层 `PARAMETER`。不要改 `analysisData`、源参数名、`LirParameterDef`、调用 ABI 或捕获时机。

- 使用独立前缀 `cfg_param_<n>`。先收集本轮各函数壳 `getVariables().keySet()`、已发布的 `LocalDeclarationItem` 槽、`for` 源迭代槽和状态/next 槽、`match` 绑定槽；保留所有源名字，包括只在内层 lambda 中出现的名字。按 context 列表和原参数顺序单调分配，遇占用跳过，立即占用。与既有 `cfg_tmp_`、`cfg_merge_`、`cfg_boundary_`、`cfg_writable_` 等生成前缀分离。不能只查当前函数：若内层已有参数或局部 `cfg_param_0`，外层副本改用它会使内层捕获槽重名。
- 先算完所有参数，再给 lambda 壳安排捕获。若一个捕获的来源确为已复制的声明，把该层 **LIR 捕获名**改成相同的 `cfg_param_<n>`；后续转捕获沿用该 id。项数、顺序、类型、`self`、源码身份和调用点上下文不变。只对有变更的壳，先核对现有捕获与已发布计划的原名及顺序，快照原列表后 `clearCaptures()`，按原序用 `addCapture(new LirCaptureDef(...))` 同步建立捕获及其变量。不要在已有指令引用旧 id 后重建壳，也不要按计划覆盖有误的壳从而掩盖原有校验。
- `LambdaConstructItem` 仍携带源码槽名。`FrontendLambdaConstructInsnLoweringProcessor.lower` 把每个变量 operand 按当前外围函数布局映射成物理 id，`SELF_SLOT` 不映射；**用同一份映射后的序列**比对目标壳并生成 `ConstructLambdaInsn`。内层对 `CAPTURE` 的读写指向内层槽，不访问外层变量。物理 id 相等不意味着共享槽，`ConstructInsnGen.emitConstructLambda` 仍在每次构造时按值取快照，`CCodegen.emitLambdaCapturePrologue` 仍在调用时物化捕获。
- 这样前端的计数与名序校验、后端 `ConstructInsnGen.java:347-411` 的同名查找和类型校验均保留。`CHrxIdentityCatalog.buildLambdaSchemaDesc` 取有序类型，不依赖临时名。不扩充 LIR 格式，不靠后端解析变量名前缀。
- 协程以 `FrontendBodyLoweringSession.isTargetFunctionCoroutine()` 同源的 `analysisData.coroutineFunctions().contains(targetFunction)` 判定。普通函数和 lambda 的壳分别由 skeleton pass 和 `buildLambdaContext` 标记。跳过该函数**自有形参**的副本，读写仍经现有帧字段；若它捕获了非协程外层的副本，仍须做上述捕获映射。反过来，从协程捕获参数仍用原名，`valueOfVar` 从帧读。仅含可直通的 `await` 不等于协程，不能按语法跳过。

### 2.3 入口、读写和引用计数

1. 保留 `FrontendBodyLoweringSession.run` 的变量声明阶段。用 `LirFunctionDef.createAndAddVariable` 在源局部和各类 CFG 槽声明后建立同类型、`ref=false` 的普通局部；不能用同名同类型即复用的 `ensureVariable` 代替唯一性分配。
2. 在 `createBlocks()` 之后、`lowerBlocks()` 之前，仅有副本时增加独立 LIR 前置块（例如 `cfg_arg_entry`，若 `hasBasicBlock` 已占用则顺次避让），按参数顺序发 `AssignInsn.lir(副本, 原参数)`，以 `GotoInsn.lir(graph.entryNodeId())` 结束，再 `setEntryBlockId` 指向前置块。不要向原 CFG 入口直接插初始化，不改任何原边。后端仍是 `__prepare__ → 前置块 → 原入口`；循环回边及 `continue` 只到原图，提前返回也必经一次前置块。无副本时原入口和变量集合不变。
3. 默认实参仍由精确调用点或动态 argc 包装函数补齐，业务函数拿到完整参数后才执行上述复制。`PARAMETER_DEFAULT_INIT`、`PROPERTY_INIT` 不创建参数副本，也不在包装函数复制。保留参数顺序、`default_value_func`、变参标志和虚方法注册。
4. 会话提供一个源槽解析入口。`FrontendOpaqueExprInsnLoweringProcessors` 标识符读取、`resolveDirectWritableRootSlot` 和按 binding 查找存储类型的路径都经它。`resolveDirectWritableLeafSlot`、`resolveWritableContainerSlot`、`materializeWritableRouteRoot`、`materializeWritableLeaf`、反向提交和 `slotIdForValue(SOURCE_SLOT_ALIAS)` 由此统一。`materializeCallReceiverLeaf`、成员读取和显式容器 value id 仍消费已冻结的值，不能为了换槽重算 receiver、key、RHS 或实参。初始化指令是唯一显式读取原始已复制参数的位置。
5. 对直接接收者保留 CFG 的 `maybePublishDirectSlotReceiverAlias` 及实参无重绑定证明。alias 在新槽原地执行，禁止再补自赋值。若未能发布 alias，`appendCallReceiverCommitSteps` 将原来只准 `LOCAL_VAR` 的资格扩展到**需要隔离的 `PARAMETER` 根**，仍要求 root/leaf 均为 `DIRECT_SLOT`、may-mutate、非 Packed，且不扩展 `CAPTURE`。即使没有新副本，协程参数的对应目标也已是可写帧字段。局部变量原有资格不变。`FrontendWritableRouteSupport.reverseCommitWithRuntimeGate` 对 `Variant` 继续按 `gdcc_variant_requires_writeback` 分支，值类型提交回局部或帧，引用类型沿用共享；嵌套 receiver 沿用原有逐层提交。
6. 只复用 `assign` 和现有局部变量生命周期。`CCodegen` 默认初始化及清理不接管借用参数；副本按普通局部初始化。`String`、`Variant`、容器等走既有稳定化、复制及旧值销毁。对象换值沿 `CBodyBuilder.emitObjectSlotWrite` 保存旧胖指针，写入后按 BORROWED 规则取得新引用，再释放旧引用；保留非 RefCounted 对象现有规则。`p = p` 走正常 RHS 读取，不能先销毁再读。提前返回与正常退出共用原清理路径。返回值按**实际返回槽**处理，满足 `resolveMovedObjectReturnSource` 才转移所有权，否则按原规则保有返回值并清理局部；不能假定 `return p` 一定直接返回局部，可能先生成读取临时量。无新增手工 retain、release 或析构指令。

### 2.4 Packed 的边界

仅 `a[i] = x` 或 `a.append(x)` 不给静态 Packed 参数额外建槽、不追加直接快照回写。如果同一函数还会 `a = other`，在入口**只复制 Variant 持有者**，换绑前仍与进入函数时的持有者共享内容，之后只改新目标。不能做深拷贝、往返原生 Packed 结构或改绑定注册。动态 `call_func` 及 GDCC 内部原本共享的路径必须继续共享。强类型 `ptrcall` 在进入函数前已从原生结构重建 Variant，这里的副本不能恢复它与 GDScript 实参的共享。以该路径现状为对照记录，不把已知偏差写成长期正确语义。

## 3. 实施顺序和单元验收

每步依赖前一步，按顺序实施。每批不超过 8 个文件，新增文件计入。下列类名未注明包时按同名 `.java` 查找，新增文件注明目录。新增测试名表示拟新增用例，不表示已有。仅在对应步骤完成且定向测试通过后继续。Linux 仓库根目录执行，JDK 25；`script/run-gradle-targeted-tests.sh` 已传 `--no-daemon --info --console=plain`。不改构建脚本。实施前按 `AGENTS.md` 并行委派相关文档、代码、测试的只读探索，完成后主代理复读关键部分；相关测试较多时分配明确的定向命令，不并发占用同一构建目录。

### 步骤 1：记录未修复基线，冻结写入集合（7 个文件）

先按第 4 节注册新测试组，只加入 `values.gd`、`shared.gd` 两对编译/验证脚本和测试工厂（5 个文件）。**此时不放任何裸参数赋值**。在两个引擎执行第 4 节的 `cases` 命令，要求实际运行两组脚本，按版本和调用入口分别记录：

- `values.gd` 只测 `Vector2` 初始 `(7, 3)` 的 `v.x = 1.0`。确认强类型路径确实复现泄漏，动态及内部路径得到 `[1, 7]`。未复现时先查静态类型、生成 C 和调用分派，不把未覆盖的入口作为通过证据。
- `shared.gd` 提供 `grow(p: PackedInt32Array) -> int`：依次 `p[0] = 9`、`p.append(10)`、`return p.size()`。三入口各传全新的 `[7]`，记录返回值和调用者整个数组。动态及内部应为 `2` 和 `[9, 10]`；强类型检查返回 `2`，记录实际数组，不锁死入口差异。旧版不能编译 `p = other`，因此只有不换绑的 `grow` 作修复前后直接对照。
- 验证脚本为这两条对照输出带固定前缀的观测行，临时在测试工厂的 `compileAndValidate` 返回后从 `result.runResult().combinedOutput()` 只打印这些行。基线阶段按上述要求核对，保留两版结果到步骤 5；不在长期测试里断言必须出现泄漏或不共享。

在 `frontend/lowering/pass/body/` 新增 `FrontendParameterStoragePlan.java` 及测试目录同包的 `FrontendParameterStoragePlanTest.java`。先提供按函数收集声明的纯分析方法，按 §2.1 消费 CFG，不接入指令生成。将根类型判定集中为已有 `DIRECT_SLOT` 类型规则，避免 CFG 与 body 用两张白名单。测试从真实脚本跑到 `FrontendLoweringBuildCfgPass`，不用仅凭字符串构造的假路由。

- `collectsAssignmentAndMutationRoots`：裸 `=`、复合赋值、同一参数多次写、嵌套 `Transform2D.origin.x`、`Variant` 下标、动态调用和 `Signal.connect` 命中预期声明且去重；`Array`、`Dictionary`、对象、Packed 只改内容不命中，增加换绑后命中。
- `isolatesCallablesAndReadOnlyPaths`：静态类型的只读、仅转发、`Array.size()`、只被捕获的参数不命中；动态 `.size()` 保守命中。分支内一次写也命中，内外 callable 的同名参数互不影响。真正协程不分配副本。
- 保留 `FrontendVariableAnalyzerTest` 的诊断合同；用 `for n in range(2)`、`match` 的 `var n` 对同名参数验证 `sema.variable_binding`，不同名时只把循环体、分支内显式写入的参数计入集合。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest,FrontendVariableAnalyzerTest
```

### 步骤 2：把参数和捕获放在同一套布局里（2 个文件）

扩充步骤 1 的两个文件，新增批量 `plan(...)`、参数槽/捕获槽查询及捕获壳应用逻辑，按 §2.2 实现。先用测试调用，不提前改生产流程。只在有命中时收集保留名和准备重映射。先保留原名序校验，再按原顺序重建受影响的捕获；不要改变未命中的壳。

- `reservesNamesAcrossNestedScopes`：外层局部、内层参数、`for` 或 `match` 合法绑定占用候选名，生成 id 全部避让，重复编译布局一致。多参数与同名独立函数不串槽。
- `mapsCapturedParameterByDeclaration`：外层改 `seed`，直接捕获、转捕获和兄弟 lambda 对应同一物理名；同名内层自有形参独立；混有 `self` 及其他局部时原顺序、类型不变。协程 lambda 只映射来自普通外层的捕获。对故意错序或多出的捕获仍报错，不用重建掩盖错误。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest,FrontendLoweringFunctionPreparationPassTest,FrontendLambdaLoweringTest
```

### 步骤 3：原子接入 body lowering 与接收者写回（8 个文件）

生产文件相对 `frontend/lowering/`：

1. `pass/FrontendLoweringBodyInsnPass.java`：`run` 先对全部 contexts 计算布局并应用捕获名，再创建各 session。不能只在处理到 lambda 自己时改壳，外围指令已经先生成。
2. `pass/body/FrontendBodyLoweringSession.java`：传入对应布局，按 §2.3 增加声明、独立入口和统一槽查询。保留现有双参构造供单 context 测试使用，单函数路径也走同一分析，不设置绕过写入判定的开关。
3. `pass/body/FrontendOpaqueExprInsnLoweringProcessors.java`：标识符取值使用会话的槽查询，不改属性名、方法名或常量解析。
4. `pass/body/FrontendSequenceItemInsnLoweringProcessors.java`：按 §2.2 校验并发射映射后的捕获 operands。保留 `mutatingReceiverRouteOrNull` 对已发布 receiver 的消费方式。
5. `cfg/FrontendCfgGraphBuilder.java`：调整 `isLocalVarDirectSlotRoute` 的命名及资格判断，`appendCallReceiverCommitSteps` 按 §2.3 只补应有的直接快照提交。此改动与槽接入同批，避免提交到借用槽。

测试文件相对 `frontend/lowering/`：

6. `cfg/FrontendCfgGraphBuilderTest.java`：对 `p: Variant` 的 `p.append(next_item(seed))` 验证普通 snapshot 和唯一终端 `DIRECT_SLOT` step；安全实参的 alias、静态 Packed、捕获和 const 调用均不多加 step。保留参数表达式只求值一次。
7. `FrontendLoweringBodyInsnPassTest.java`：新增 `copiesWritableParametersOnce`、`keepsReadOnlyParametersBorrowed`、`routesParameterReceiverThroughLocal`。检查前置块、原入口、回边、参数仍为 ref、副本非 ref 且同类型；逐指令检查原参数只作入口赋值源。覆盖裸写、复合、嵌套字段、下标、分支提前返回、循环和包含调用的 key/RHS。对 `runKeepsDynamicConstLikeDirectSlotReceiverOnAliasSurface` 改为验证 alias 用副本、仍无 receiver temp 或自回写；`Array[int].push_back`、静态 `.size()`、对象属性和 Packed 的无副本断言保留。动态 snapshot 检查 gate 的 apply 分支写副本、skip 不写。
8. `FrontendLambdaLoweringTest.java`：检查 lambda 自有参数、构造前后两次捕获、转捕获和协程交叉，`ConstructLambdaInsn` 实参、目标壳名和内层读写 id 对齐，原名序与计数负例仍失败。未改名的原参数签名、默认值元数据保持原样。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest,FrontendCfgGraphBuilderTest,FrontendLoweringBodyInsnPassTest,FrontendLambdaLoweringTest,FrontendBodyLoweringSessionTest,FrontendWritableRouteSupportTest,FrontendAwaitInsnLoweringTest
```

### 步骤 4：锁定生成 C、生命周期和特殊入口（至多 4 个测试文件）

不为本功能改后端生产代码。在 `backend/c/gen/` 新增 `CParameterAssignmentCodegenTest.java`，从 GDScript 经实际 frontend 和 `CCodegen` 生成函数体；在同目录 `CAssignInsnGenTest.java` 补一条直接给真实 `LirParameterDef` 写值的手工 LIR 负例。按需在 `frontend/lowering/FrontendLoweringBodyInsnPassTest.java`、`frontend/lowering/pass/body/FrontendAwaitInsnLoweringTest.java` 补特殊入口：

- `isolatesBorrowedInput`：`Vector2.x` 与 `Transform2D.origin.x` 的最后 setter 目标是局部，不是输入地址。对可销毁的 `String`、`Variant`、Packed 测普通 `assign`、自赋值、覆盖及提前返回，清理局部而不销毁借用输入。只读方法生成 C 无额外参数局部或初始化。
- `retainsAndReleasesObjectLocal`：`RefCounted` 自赋、换值、赋空、早退、直接返回和返回新值，按 §2.3 检查旧值保存、新值取得和旧值释放次序以及实际返回槽的转移或保有；普通 `Node` 不套 RefCounted 释放。以已有局部变量同种操作作结构参照，运行时另按第 4 节验证。
- `keepsSpecialEntryContracts`：静态首参、`_process(delta: float)` 内 `delta = 0.0`、信号回调、命名 setter 函数的 `value += 1` 均进入普通参数路径；不为 `self`、默认值 helper、合成属性 setter 建副本。真挂起的函数和 lambda 在等待前后写帧，直通 `await` 的非协程仍建副本。
- `CAssignInsnGenTest.assignShouldFailWhenTargetIsRefVariable` 原样通过，新负例抛 `InvalidInsnException` 且消息含 `Cannot assign to reference variable`。原 `ConstructLambdaInsnGenTest` 错名/数量校验和 `CCoroutineStateClassCodegenTest.coroutineBodyBuilderShouldMapParametersToFrameFields` 保持通过。

```bash
script/run-gradle-targeted-tests.sh --tests CParameterAssignmentCodegenTest,CAssignInsnGenTest,ConstructLambdaInsnGenTest,CCoroutineStateClassCodegenTest,FrontendLoweringBodyInsnPassTest,FrontendAwaitInsnLoweringTest
```

## 4. 步骤 5：引擎对照（依赖步骤 4，7 个文件）

沿用步骤 1 的两对脚本，补齐下表用例，再增加 `entry_points.gd` 一对。在 `src/test/test_suite/unit_test/` 的 `script/parameter_assignment/` 和 `validation/parameter_assignment/` 各有三个同名脚本。在 `test_suite/GdScriptUnitTestCompileRunnerTest.java` 按字典序扩充 `EXPECTED_SCRIPT_PATHS`，步骤 1 即增加 `scriptPathsWithPrefix("parameter_assignment/")` 和 `@TestFactory compilesAndValidatesParameterAssignmentScripts()`，复用 `compileAndValidateBundledUnitScripts`。每个编译脚本声明唯一 `class_name`，首类 `extends Node`。验证脚本通过 `__UNIT_TEST_TARGET_NODE_NAME__` 找到节点，仅全部断言通过才打印 `__UNIT_TEST_PASS_MARKER__`。

先用相同的 `grow`、相同强类型局部变量和相同命令逐版本复测，比较步骤 1 的返回值、数组长度和各元素。强类型与对应基线一致才算未退化；若有差异，先定位并区分共享恢复与新增错误。动态与内部必须保持 `2` 和 `[9, 10]`。换绑例单独验收：调用者仍指向原容器，不能看到新容器的 2；原元素是否可见 9 与该版本 `grow` 的旧容器观测一致。完成比较后移除临时观测打印，保留正常断言，再跑最终三组脚本。

三种入口的断言都用新建的调用者变量，调用后再分别读取结果和原变量，不用字面量代替可观察的实参：

1. **强类型**：验证脚本把节点 `as` 到具体扩展类，并声明精确类型的局部实参。例如 `var v: Vector2 = Vector2(7, 3)`，单独保存 `target.change_x(v)` 的结果，再读 `v.x`。不能经 `Object.call`、`Variant` 数组拆参或通用无类型 helper 测此路径。
2. **动态**：同一对象用 `target.call(&"change_x", v)`，其他方法同理。
3. **GDCC 内部**：编译脚本额外提供无参入口，内部声明同样的局部实参并直接调用目标方法，返回结果和调用后的原变量（或其可观察字段）；验证脚本逐项核对。不要把第三种写成 GDCC 内部再调用 `Object.call`。

| 文件与场景 | 验收标准 |
|---|---|
| `values.gd`：上述三个入口逐项覆盖 `n = 1`、`n += 1`、循环加三次、含提前返回的分支，`String` 换绑，`Variant` 与无类型参数的 `+=` | 初值 7 时依次 `[1, 7]`、`[8, 7]`、`[10, 7]`；提前返回分支 `[7, 7]`、写分支 `[8, 7]`；字符串返回新值而原值不变；动态数字 `[8, 7]` |
| `values.gd`：三个入口覆盖 `v.x = 1.0`、`v.x += 1.0`、`t.origin.x = 1.0`、`b.x.x = 2.0`、`Variant` 装 `Vector2` 写 `.x` 与 `[0]` | 前三项初值 7，分别 `[1, 7]`、`[8, 7]`、`[1, 7]`；单位 `Basis` 得 `[2, 1]`；两种动态写均 `[1, 7]`。并检查未修改的另一分量 |
| `values.gd`：三入口覆盖 `p: Variant` 装 `Transform2D` 的 `p.origin.x = 1.0` | 初始 `origin` 为 `(7, 3)`；函数返回 `1.0`，调用者仍见 `(7, 3)`。此例检查动态嵌套字段的值类型写回，不替代直接接收者的快照测试 |
| `shared.gd`：三个入口覆盖 `Array`、`Dictionary`、`Resource` 内容修改后换绑；`Variant` 装容器；Packed 的 `grow` 及另一个换绑函数 | 原元素 7 改 9，再换绑新容器并写 2，应得 `[2, 9]`；对象新旧身份分离，原对象保留换绑前的属性修改。静态 `PackedInt32Array` 的动态与内部调用同样检查 `[2, 9]`；强类型按上文对照原容器，单独检查函数返回 2 |
| `shared.gd`：三入口分别对 `p: Variant` 装 `Array` 调用 `p.append(seed)` 和 `p.append(next_item(seed))`。`next_item` 计数加一后原样返回 `seed` | 每次用 `[7]`、`seed = 10`，两者都返回长度 2，调用者数组均为 `[7, 10]`，计数增量分别是 0、1。前者走 alias，后者因实参含调用而走 snapshot，`Array` 经运行时 gate 跳过回写。配合步骤 3 同形 LIR 断言检查实际分支及 apply 目标，不能仅根据数组共享推断 gate 已生成 |
| `shared.gd`：对象生命周期 | 独立持有两个 `RefCounted`，分别测试自赋、换值、赋空、提前返回、返回对象；接收结果时检查对象身份和原对象仍可用，清空结果后引用计数回到调用前基线。重复调用排查引用累积；不在持有返回引用时比较计数 |
| `entry_points.gd`：三入口调用包含 lambda 的普通函数 | 初值 7，两个构造时机的闭包分别返回 7、8，外层结束值 9，调用者仍为 7；中间闭包转捕获返回 8。另测 lambda 自己的参数从 7 写到 8，外层同名参数不变 |
| `entry_points.gd`：同一个 `f(n: int = next_default()) -> int` 内执行 `n += 1` 后 `return n`；`next_default()` 每次增加计数并返回 7 | `target.call(&"f")` 和 GDCC 内部直接 `f()` 均返回 8，计数各增加 1；显式传局部 `n = 23` 返回 24，计数不变，调用者仍为 23。检查的是补齐的那个参数，而不只是默认表达式的求值次数 |
| `entry_points.gd`：静态方法、信号与协程 | 静态首参 7 改写后返回 8，调用者仍见 7。信号实参 7，回调内记录 8，发射者仍见 7。协程先加一再 `await` 自定义信号，发射前确认已进入等待、未完成，发射后再加一记录 9，原变量仍为 7 |

引擎先跑 4.8.0 API + Godot 4.8，再跑 4.5.1 API + Godot 4.5.2。预先设置 `GODOT_48`、`GODOT_45` 为本机两个可执行文件的绝对路径，确认 Zig 可用。切换前清除 `test` 任务输出，避免沿用另一个引擎的结果；不做全量 clean build。运行前协调共享构建目录的使用。检查每版都实际编译、运行当步全部脚本（基线两组，最终三组），`SKIPPED`、仅命中缓存、缺引擎、缺 Zig 或未输出通过标记都不能算引擎验收通过。

```bash
cases=GdScriptUnitTestCompileRunnerTest.listsExpectedBundledUnitScripts,GdScriptUnitTestCompileRunnerTest.compilesAndValidatesParameterAssignmentScripts
script/run-gradle-targeted-tests.sh -g cleanTest &&
  GODOT_BIN="$GODOT_48" GDCC_TEST_GODOT_TARGET=4.8.0 script/run-gradle-targeted-tests.sh --tests "$cases"
script/run-gradle-targeted-tests.sh -g cleanTest &&
  GODOT_BIN="$GODOT_45" GDCC_TEST_GODOT_TARGET=4.5.1 script/run-gradle-targeted-tests.sh --tests "$cases"
```

## 5. 步骤 6：同步已实现合同并复核（依赖步骤 5，至多 8 个文档）

仅在行为和验收都落地后更新事实源，本轮不修改它们：

- `frontend_complex_writable_target_implementation.md`：替换 §3 中“parameter rebinding 整体尚未支持”和仅 `LOCAL_VAR` 直接提交的断言，区分参数副本、帧、捕获与 Packed。
- `frontend_lowering_cfg_pass_implementation.md`、`frontend_rules.md`：同步 direct-slot snapshot 资格、alias、入口块、源名到物理槽的映射和只读例外。
- `frontend_lambda_implementation.md`、`frontend_lowering_func_pre_pass_implementation.md`：区分 preparation 原名、body 阶段捕获名与按值快照，明确壳顺序与类型不变。
- `frontend_await_implementation.md`、`frontend_parameter_default_implementation.md`：记录帧排除条件和补齐参数后才复制的时序。
- `doc/test_suite.md`：加入新组和三种调用的验收入口。无需改 LIR 语法或借用所有权规则。

验收：逐条对照步骤 1 至 5 的有效测试结果；例如 `FrontendLambdaLoweringTest` 的名序应与捕获章节一致，`CAssignInsnGenTest` 仍拒绝写参数，三入口例子与实际返回值一致。执行 `git diff --check` 和以下检索，逐处核对是否仍错误地把 `PARAMETER` 与 `CAPTURE` 一概排除，保留真正仅适用于捕获或旧行为说明的陈述。

```bash
rg -n 'parameter rebinding|DIRECT_SLOT|SOURCE_SLOT_ALIAS|capture.*slot' doc/module_impl/frontend
```

代码注释遵守 `AGENTS.md`：只在原因不直观处解释不变量，例如为何前置块不能成为回边目标、为何转捕获保留声明身份、为何 alias 不再写回。说明必须自成一体，不引用本计划、步骤号、任务号或待办；文档注释用 `///`，record 字段在类型级 `@param` 描述。不要用修改测试预期掩盖失败。若真实输入证明必须改变调用 ABI、借用规则或捕获模型，先记录最小示例、成因链和影响，提交决策，不在本方案内自行扩大改动。
