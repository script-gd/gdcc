# Frontend 函数参数重新赋值实施计划

> 在生成函数体 LIR 之前，从已经确定的写入路径找出可能被改写的参数。只为这些参数建普通局部变量，在函数入口复制一次。保留原参数、调用约定和后端对借用变量的拒写检查。

## 文档状态

- 状态：六步全部完成并通过独立审阅，未提交。收尾回归 863 项及其余 170 项引擎脚本均通过。设计依据 `b0716f36`，步骤 1 从 `0f45d0b3` 开始实施。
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

**验证范围。** 实现后的 C、引用计数、动态分支和三种调用结果见第 4 节实测记录。没有把“每次强类型调用都走 `ptrcall`”或“每个非 const 方法都实际改值”当成前提。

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

同一函数内按名查槽。Godot 4.5.2、4.8 与 GDCC 都拒绝 lambda 内的 `var`、`const`、`for` 迭代名和 `match` 绑定遮蔽当时可见的参数或外层局部声明，隔多层也一样。改名的捕获来源一定是 `Parameter`，参数在所在函数内全程可见；同名的 lambda 形参可以遮蔽它，但也会截断该名的捕获传递。后声明的外层变量、初始化目标本身、兄弟块的局部均不是可见来源。因此，进入 lowering 后，局部名不可能命中本函数的参数副本或改名捕获。会话先按源码名查参数映射，再查捕获映射，均未命中则保留原名。

- 使用独立前缀 `cfg_param_<n>`。先收集本轮各函数壳 `getVariables().keySet()`、已发布的 `LocalDeclarationItem` 槽、`for` 源迭代槽和状态/next 槽、`match` 绑定槽；保留所有源名字，包括只在内层 lambda 中出现的名字。按 context 列表和原参数顺序单调分配，遇占用跳过，立即占用。与既有 `cfg_tmp_`、`cfg_merge_`、`cfg_boundary_`、`cfg_writable_` 等生成前缀分离。不能只查当前函数：若内层已有参数或局部 `cfg_param_0`，外层副本改用它会使内层捕获槽重名。
- 先算完所有参数，再给 lambda 壳安排捕获。若一个捕获的来源确为已复制的声明，把该层 **LIR 捕获名**改成相同的 `cfg_param_<n>`；后续转捕获沿用该 id。项数、顺序、类型、`self`、源码身份和调用点上下文不变。只对有变更的壳，先核对现有捕获与已发布计划的原名及顺序，快照原列表后 `clearCaptures()`，按原序用 `addCapture(new LirCaptureDef(...))` 同步建立捕获及其变量。不要在已有指令引用旧 id 后重建壳，也不要按计划覆盖有误的壳从而掩盖原有校验。
- `LambdaConstructItem` 仍携带源码槽名。`FrontendLambdaConstructInsnLoweringProcessor.lower` 核对合成函数壳和捕获数量，按各 operand 的名字在外围函数中查物理槽，**用同一份映射后的序列**比对目标壳并生成 `ConstructLambdaInsn`。内层对 `CAPTURE` 的读写指向内层槽，不访问外层变量。物理 id 相等不意味着共享槽，`ConstructInsnGen.emitConstructLambda` 仍在每次构造时按值取快照，`CCodegen.emitLambdaCapturePrologue` 仍在调用时物化捕获。
- 这样前端的计数与名序校验、后端 `ConstructInsnGen.java:347-411` 的同名查找和类型校验均保留。`CHrxIdentityCatalog.buildLambdaSchemaDesc` 取有序类型，不依赖临时名。不扩充 LIR 格式，不靠后端解析变量名前缀。
- 协程以 `FrontendBodyLoweringSession.isTargetFunctionCoroutine()` 同源的 `analysisData.coroutineFunctions().contains(targetFunction)` 判定。普通函数和 lambda 的壳分别由 skeleton pass 和 `buildLambdaContext` 标记。跳过该函数**自有形参**的副本，读写仍经现有帧字段；若它捕获了非协程外层的副本，仍须做上述捕获映射。反过来，从协程捕获参数仍用原名，`valueOfVar` 从帧读。仅含可直通的 `await` 不等于协程，不能按语法跳过。

### 2.3 入口、读写和引用计数

1. 保留 `FrontendBodyLoweringSession.run` 的变量声明阶段。用 `LirFunctionDef.createAndAddVariable` 在源局部和各类 CFG 槽声明后建立同类型、`ref=false` 的普通局部；不能用同名同类型即复用的 `ensureVariable` 代替唯一性分配。
2. 在 `createBlocks()` 之后、`lowerBlocks()` 之前，仅有副本时增加独立 LIR 前置块（例如 `cfg_arg_entry`，若 `hasBasicBlock` 已占用则顺次避让），按参数顺序发 `AssignInsn.lir(副本, 原参数)`，以 `GotoInsn.lir(graph.entryNodeId())` 结束，再 `setEntryBlockId` 指向前置块。不要向原 CFG 入口直接插初始化，不改任何原边。后端仍是 `__prepare__ → 前置块 → 原入口`；循环回边及 `continue` 只到原图，提前返回也必经一次前置块。无副本时原入口和变量集合不变。
3. 默认实参仍由精确调用点或动态 argc 包装函数补齐，业务函数拿到完整参数后才执行上述复制。`PARAMETER_DEFAULT_INIT`、`PROPERTY_INIT` 不创建参数副本，也不在包装函数复制。保留参数顺序、`default_value_func`、变参标志和虚方法注册。
4. 会话按 §2.2 的源码名选槽。`FrontendOpaqueExprInsnLoweringProcessors` 标识符读取、`resolveDirectWritableRootSlot` 和按 binding 查找存储类型的路径都经它。`resolveDirectWritableLeafSlot`、`resolveWritableContainerSlot`、`materializeWritableRouteRoot`、`materializeWritableLeaf`、反向提交和 `slotIdForValue(SOURCE_SLOT_ALIAS)` 由此统一。`materializeCallReceiverLeaf`、成员读取和显式容器 value id 仍消费已冻结的值，不能为了换槽重算 receiver、key、RHS 或实参。初始化指令是唯一显式读取原始已复制参数的位置。
5. 对直接接收者保留 CFG 的 `maybePublishDirectSlotReceiverAlias` 及实参无重绑定证明。alias 在新槽原地执行，禁止再补自赋值。若未能发布 alias，`appendCallReceiverCommitSteps` 将原来只准 `LOCAL_VAR` 的资格扩展到**需要隔离的 `PARAMETER` 根**，仍要求 root/leaf 均为 `DIRECT_SLOT`、may-mutate、非 Packed，且不扩展 `CAPTURE`。即使没有新副本，协程参数的对应目标也已是可写帧字段。局部变量原有资格不变。`FrontendWritableRouteSupport.reverseCommitWithRuntimeGate` 对 `Variant` 继续按 `gdcc_variant_requires_writeback` 分支，值类型提交回局部或帧，引用类型沿用共享；嵌套 receiver 沿用原有逐层提交。合法实参求值不能重绑定本次调用的接收者槽，闭包按值捕获，重入或挂起不会暴露该槽。若将来允许实参重绑定，必须重新评估快照写回。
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

#### 步骤 1 实测记录

`FrontendParameterStoragePlan.collectWritableParameters` 从各函数已发布的 CFG 按声明身份收集需要副本的形参，不接入指令生成。首次运行上述命令，`FrontendParameterStoragePlanTest` 通过 6 项、`FrontendVariableAnalyzerTest` 通过 41 项。真实脚本覆盖赋值与去重、成员和下标写回、动态与非 const 接收者、共享内容与换绑、只读路径、同名 lambda、循环及匹配绑定、真挂起与直通 `await`。两个遮蔽反例都在 `sema.variable_binding` 被拒绝。

补强用例后单独运行 `script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest`，7 项全部通过。两轮 JUnit XML 均无失败、错误或跳过。新增核对：lambda 同时写本层 `n` 和捕获的 `captured` 时，只选中本层 `n`，外层集合为空；lambda 写 `n` 后等待信号时无需副本；对 `box.payloads.push_back(seed)`，`payloads` 同为 `Variant`，具体对象根不入选，`Variant` 根只选中 `box`。

按第 4 节的命令在 Linux x86-64 上依次清除 `test` 输出并运行两版引擎。每版的 `GdScriptUnitTestCompileRunnerTest` 均通过 3 项（资源列表和两组实际编译运行的脚本），无失败、错误或跳过。以下记录来自各次 JUnit XML 的 `[parameter-baseline]` 行，单元格依次为 **返回值 / 调用者在调用后看到的完整值**。每条入口都重新创建实参。

| 引擎 / API | 脚本、操作和初始值 | 强类型 | 动态 | GDCC 内部 |
|---|---|---|---|---|
| 4.8 / 4.8.0 | `values.gd`，`change_x`，`(7, 3)` | `1.0 / (1, 3)` | `1.0 / (7, 3)` | `1.0 / (7, 3)` |
| 4.8 / 4.8.0 | `shared.gd`，`grow`，`[7]` | `2 / [7]` | `2 / [9, 10]` | `2 / [9, 10]` |
| 4.5.2 / 4.5.1 | `values.gd`，`change_x`，`(7, 3)` | `1.0 / (1, 3)` | `1.0 / (7, 3)` | `1.0 / (7, 3)` |
| 4.5.2 / 4.5.1 | `shared.gd`，`grow`，`[7]` | `2 / [7]` | `2 / [9, 10]` | `2 / [9, 10]` |

两版均复现强类型 `Vector2` 写穿，步骤 5 应改为断言调用者仍见 `(7, 3)`。强类型 Packed 不共享是既有差异，只用于逐版本对照，不把 `[7]` 固化为正确结果。**步骤 5 对照后必须移除**两份验证脚本中的 `[parameter-baseline]` 打印和 `GdScriptUnitTestCompileRunnerTest` 中配套的临时输出筛选，保留行为断言。

### 步骤 2：把参数和捕获放在同一套布局里（2 个文件）

扩充步骤 1 的两个文件，新增批量 `plan(...)`、参数槽/捕获槽查询及捕获壳应用逻辑，按 §2.2 实现。先用测试调用，不提前改生产流程。只在有命中时收集保留名和准备重映射。先保留原名序校验，再按原顺序重建受影响的捕获；不要改变未命中的壳。

- `reservesNamesAcrossNestedScopes`：外层局部、内层参数、`for` 或 `match` 合法绑定占用候选名，生成 id 全部避让，重复编译布局一致。多参数与同名独立函数不串槽。
- `mapsCapturedParameterByDeclaration`：外层改 `seed`，直接捕获、转捕获和兄弟 lambda 对应同一物理名；同名内层自有形参独立；混有 `self` 及其他局部时原顺序、类型不变。协程 lambda 只映射来自普通外层的捕获。对故意错序或多出的捕获仍报错，不用重建掩盖错误。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest,FrontendLoweringFunctionPreparationPassTest,FrontendLambdaLoweringTest
```

#### 步骤 2 实测记录

`FrontendParameterStoragePlan.plan` 批量规划，`parameterSlots` 与 `captureSlots` 只返回需要改名的条目。`applyCaptureSlots` 先校验全部受影响的壳，再按原序重建捕获和同名变量。目前只由测试调用。

- 使用合法的 `cfg_param_0` 等源名占用局部、循环迭代、匹配绑定、内层形参及局部、另一个函数的参数。两个同名参数和另一写入参数分得不同副本，均避开保留名，重新解析同一脚本所得布局一致。
- 直接捕获、转捕获和兄弟 lambda 跟随同一份外层声明；内层同名自有形参及其下层捕获使用独立副本。混合 `self`、其他局部和外层参数时，顺序、类型和 lambda 身份元数据不变。协程 lambda 仍映射普通外层副本，自有参数仍用帧；普通 lambda 捕获协程参数时保留原名。
- 错序、多出或缺少捕获时，应用布局失败且未改动同批的壳。已有函数体时拒绝改名，无命中时保留原变量及捕获。这里仅验证新副本名的避让，不更改既有 CFG 临时槽的命名规则。

首次执行上述定向命令的 JUnit XML：`FrontendParameterStoragePlanTest` 13 项、`FrontendLoweringFunctionPreparationPassTest` 32 项、`FrontendLambdaLoweringTest` 26 项，合计 71 项通过，无失败、错误或跳过。

审阅后补测了非法壳：取消第二个壳的 lambda 标记，修订前第一个壳已改名、第二个壳已清空才报错；改为预检 `isLambda()` 后，两个壳的捕获列表和变量表都保持原样。转捕获同时覆盖只转发和中间层改写 `seed`，确认重建的捕获属于本壳且变量 `ref=false`。单独重跑 `script/run-gradle-targeted-tests.sh --tests FrontendParameterStoragePlanTest`，14 项通过，无失败、错误或跳过。

步骤 2 复审：两名审阅者均确认非法壳导致部分改写的中风险问题已解决。D 批准；A 仍建议断言副本编号递增、在测试里按 AST 身份选取 lambda。未采纳这两项测试建议：它们会固定实现方式，未发现合法输入会因此产生错误。生产代码仍按声明身份映射，测试验证名称避让、重复规划一致及捕获归属。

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

#### 步骤 3 实测记录

`FrontendLoweringBodyInsnPass` 先检查整批分析快照，计算布局并应用捕获名，再逐函数生成 LIR。普通可写参数复制到非 `ref` 的同类型局部；前置块按声明顺序复制并跳向原入口。原参数仍为 `ref`，逐条核对除入口复制外没有对它的读取或写入。首句为 `while` 的用例中，前置块与 `continue` 都跳到原循环头，没有任何指令跳向前置块。只读函数不增加变量或改变入口；静态 `Array[int]`、对象属性和 Packed 内容变更不复制参数。

`sourceSlotId` 统一处理标识符读、直接写根、绑定存储类型查询及外围函数的捕获实参。对 `t.origin.x += 1.0`，最后的 `origin` 存回副本；`indexed[next_key()] = next_value()` 的 key 和 RHS 各调用一次。`p: Variant` 调用 `p.append(seed)` 直接使用副本，不自写回；`p.append(next_item(seed))` 在实参求值前取快照，发布唯一终端 `DIRECT_SLOT` 步骤。运行时 gate 的 apply 分支写回副本，skip 分支不写，两者汇合。信号挂起协程走相同 gate，目标是帧中的原参数槽 `p`。捕获接收者不新增提交。lambda 构造前后、转捕获、本层参数、协程双向捕获及捕获计数和顺序错误均有端到端 lowering 用例。

接入生产逻辑后先跑原有 442 项，5 项失败。逐例修正的是 `FrontendLoweringBodyInsnPassTest` 对**物理槽**的预期，不改脚本行为或返回值预期：

- `runKeepsDynamicConstLikeDirectSlotReceiverOnAliasSurface`：无类型 `values.size()` 不能证明只读，接收者从原 `values` 改为入口唯一复制的目标；仍无接收者临时槽或自回写。
- `runLowersDynamicInstanceCallsIntoCallMethodInsnWithVariantResultSlot`：动态 `worker.ping()` 接收者从原 `worker` 改为副本，返回槽仍为 `Variant`。
- `runLetsDynamicCallResultsCrossTypedCallBoundariesThroughOrdinaryUnpack`：传给 `take_i` 的动态 `worker.size()` 改用副本，解包关系不变。
- `runLowersVariantDynamicMemberAssignmentIntoVariantNamedSet`：`host.marker = value` 的具名写入从借用的 `host` 改为其副本。
- `runLowersVariantDynamicMemberCompoundAssignmentThroughVariantNamedRoute`：`host.count += 1` 的具名写入也改用副本；读仍用冻结临时槽，并验证其来源正是该副本。

补强用例期间，一份协程 lambda 样例丢弃 `await` 结果触发两条警告；改为接收结果，不放宽零诊断要求。初审前上方 7 个测试类通过 451 项（按命令顺序为 14、93、245、29、17、33、20）。下方 13 个补充类通过 170 项。两轮均核实 JUnit XML，无失败、错误或跳过。

```bash
script/run-gradle-targeted-tests.sh --tests FrontendBodyLoweringSupportTest,FrontendLoweringFunctionPreparationPassTest,FrontendLoweringBuildCfgPassTest,FrontendLoweringPassManagerTest,FrontendCallMutabilitySupportTest,FrontendWritableTypeWritebackSupportTest,FrontendCfgGraphBuilderForLoopTest,FrontendCfgGraphBuilderMatchTest,FrontendContainerLiteralInsnLoweringTest,FrontendTypeTestInsnLoweringTest,FrontendCastInsnLoweringTest,FrontendSuperCallLoweringTest,FrontendAssertLoweringTest
```

按第 4 节的 4.8 命令单独执行 `cleanTest` 后，用 Godot 4.8、API 4.8.0 和 Zig 0.16.0 实编实跑两组基线脚本，连同资源列表共 3 项通过，无跳过。核对 XML 中 6 行输出：

- `change_x`：强类型、动态、GDCC 内部都返回 `1.0`，调用者都保留 `(7, 3)`。步骤 1 的强类型写穿已不再出现。
- `grow`：三入口都返回 `2`，强类型调用者仍见 `[7]`，动态与内部都见 `[9, 10]`，与步骤 1 一致。此处未修复 Packed 的已知差异，也不代替步骤 5 的两版完整对照。

#### 步骤 3 审阅修订

GDCC 原先允许 lambda 块内的局部名与外层参数或局部名相同。现在与 Godot 4.5.2 和 4.8 一致，在变量分析阶段按声明顺序检查，冲突由 `sema.variable_binding` 报错，不能进入 lowering。恢复按名查槽，移除为区分同名局部与捕获而增加的绑定种类分派、构造时查子 lambda 计划和六个不再合法的 lowering 用例。拒绝和合法边界改由 `FrontendVariableAnalyzerTest` 覆盖。

原捕获计数、名序负例继续保留。补充 `p.append(await tick)` 的真挂起用例，检查帧参数快照先于挂起、恢复值用于调用、整个函数恰有一条从快照回到帧槽的提交且只在 apply 分支。alias 用例只约束副本的初始化、读取与写回，不限制其他 `assign` 的数量。

撤去上述六例前，合并运行上方两组 20 个类，627 项全部通过，其中 `FrontendLambdaLoweringTest` 35 项、`FrontendLoweringBodyInsnPassTest` 245 项，无失败、错误或跳过。额外用该 gate 断言检查 `p.append(await tick)` 的真实 LIR：原图通过，内存中向汇合块再追加一条 `$p = assign $cfg_tmp_v0` 后被拒绝（期望 1 条，实得 2 条）。重新 `cleanTest` 并执行 Godot 4.8 早期对照，3 项通过，6 行结果与初审前相同。

**旧问题的复现与现状**：外层不写 `seed` 时，旧版的捕获与块内局部会共用原名槽。在 `0f45d0b3` 用原 `FrontendLambdaLoweringTest.prepareFullPipelineContexts` 验证：

```gdscript
func make(seed: int) -> Callable:
    return func(flag: bool) -> int:
        if flag:
            var seed: int = 40
        return seed
```

旧 LIR 构造闭包时传 `$seed`，壳的捕获列表为 `[seed]`。真分支先执行 `$cfg_tmp_seed_0 = literal_int 40; $seed = assign $cfg_tmp_seed_0;`，两支汇合后都执行 `$cfg_tmp_v2 = assign $seed;` 并返回它。因此 `make(7)` 产生的闭包在 `flag` 为真时按旧 LIR 会返回 40，而非 7。仅把该行改成 `var seed: String = "hello"`，旧版在 `declareSourceLocalSlots` 调用 `ensureVariable` 时抛出 `Variable 'seed' already exists with type int, expected String`。现在两种写法都在局部声明处被拒绝，不再生成有歧义的 LIR。

### 步骤 4：验证 C 生成阶段的写入目标和清理关系（2 个测试文件）

不改后端生产代码。按可观测性区分三类，避免靠匹配 C 源码或固定生成槽名证明语义：

- **留在步骤 4**：`backend/c/gen/CParameterAssignmentCodegenTest.java` 从真实 GDScript 经前端和 `CCodegen.generate()`，检查生成阶段保留的结构化 LIR。引擎看不到 `Vector2.x`、`Transform2D.origin.x` 的最终 setter 具体写哪个槽、借用输入是否被纳入析构、`String`、`Variant`、Packed、`RefCounted` 的持有局部是否只在公共退出块清理一次。对普通 `Node` 不作引用计数清理。`CAssignInsnGenTest.java` 新增手工 LIR 负例，直接写真实 `LirParameterDef` 仍须抛 `InvalidInsnException`，原因是 `Cannot assign to reference variable`。
- **移到步骤 5**：`isolatesBorrowedInput` 的原值和返回值，`retainsAndReleasesObjectLocal` 的自赋、覆盖、赋空、早退、返回原对象或新对象时的身份和引用计数，`keepsSpecialEntryContracts` 的静态首参、`_process`、信号、命名 setter、默认值求值次数、普通函数与 lambda 等待前后及直通 `await` 的行为。只有实际调用才能验证调用者看到的值、引擎入口分派和对象在返回后的生存期。
- **复用已有覆盖**：步骤 3 的只读、`self`、默认值 helper、协程和捕获用例；`CAssignInsnGenTest` 的自赋、对象写槽顺序和普通 ref 拒绝；`ObjectValueLifecycleCharacterizationTest`、`CBodyBuilderPhaseCTest` 与 `CPhaseAControlFlowAndFinallyTest` 的返回槽发布、移动或保有、公共退出与清理规则；`ConstructLambdaInsnGenTest` 的捕获数量和单项错名负例、`FrontendLambdaLoweringTest` 的双项倒序负例，以及 `CCoroutineStateClassCodegenTest.coroutineBodyBuilderShouldMapParametersToFrameFields`。不再重复断言 C 语句顺序。

```bash
script/run-gradle-targeted-tests.sh --tests CParameterAssignmentCodegenTest,CAssignInsnGenTest,ConstructLambdaInsnGenTest,CCoroutineStateClassCodegenTest,FrontendLoweringBodyInsnPassTest,FrontendAwaitInsnLoweringTest,ObjectValueLifecycleCharacterizationTest,CBodyBuilderPhaseCTest,CPhaseAControlFlowAndFinallyTest,FrontendLambdaLoweringTest,FrontendParameterStoragePlanTest
```

#### 步骤 4 实测记录

`CParameterAssignmentCodegenTest` 新增 8 项。经 `CCodegen.generate()` 后，从准备块的后继找到借用参数对应的局部，不依赖副本编号。`Vector2` 的 `x` 和 `Transform2D` 的 `origin` 最终写入该局部。四种持有型参数各走早退和正常返回，参数副本及实际持有返回值的局部均只在 `__finally__` 清理一次；借用形参、普通 `Node` 副本与合成 setter 的输入不进清理。这些断言检查生成阶段的 LIR，不解析 C 文本，也不代替引擎中的返回值、对象身份与引用计数检查。

首次执行上述命令，11 个测试类共 505 项通过，按命令顺序为 8、18、11、9、245、20、19、109、17、35、14 项，含嵌套类，JUnit XML 无失败、错误或跳过。按方法名或 `@DisplayName` 逐项核对 27 个已有用例及新增的 `assignShouldFailWhenTargetIsBorrowedParameter`。`ConstructLambdaInsnGenTest.captureCountMismatchFailsFast` 检查数量，`captureNameOrderMismatchFailsFast` 检查单项错名（`offset` 代替 `seed`）；将 `seed, offset` 两项倒序的是 `FrontendLambdaLoweringTest.bodyInsnRejectsWrongCaptureOrderBeforeRemapping`。`assignShouldFailWhenTargetIsRefVariable`、`coroutineBodyBuilderShouldMapParametersToFrameFields` 均未改动。

另做内存变异验证，不将变异写入仓库。8 个原始样例通过；49 种改坏的 LIR 均被新断言拒绝：删除入口副本或让它指回借用槽，删除最终 setter 或令其写入输入，漏掉或重复析构，在早退或普通返回前额外析构，漏掉返回局部的清理，错误销毁借用形参、合成 setter 的输入或 `Node` 副本。新负例还分别改为合法局部写入和源变量不存在的非法写入，前者因未抛异常、后者因异常原因不符而被拒绝。

#### 步骤 4 审阅修订

初版只检查参数副本和返回局部，漏掉 `value = other` 中读入 `other` 的右值局部。实际生成结果未见漏清或重复清理。仅修正测试：四个 `replace_*` 样例先核对入口副本与 `value` 同类型且不为 `ref`，再对该类型的所有非 `ref` 局部逐个检查，清理位置必须恰为 `[__finally__]`；所有借用形参均不得被清理。不依赖临时槽名或数量。

执行 `script/run-gradle-targeted-tests.sh --tests CParameterAssignmentCodegenTest`，8 项通过，无失败、错误或跳过。四个样例各在内存中删除一次右值局部的 `DestructInsn`，再单独重复一次该指令：初版 8 个变异均未发现，修订后 8 个均被拒绝。另将各自入口复制目标改为错误的 `int` 类型，4 个变异也均被拒绝；恢复原图后全部通过。

## 4. 步骤 5：引擎对照（依赖步骤 4，7 个文件）

沿用步骤 1 的两对脚本，补齐下表用例，再增加 `entry_points.gd` 一对。在 `src/test/test_suite/unit_test/` 的 `script/parameter_assignment/` 和 `validation/parameter_assignment/` 各有三个同名脚本。在 `test_suite/GdScriptUnitTestCompileRunnerTest.java` 按字典序扩充 `EXPECTED_SCRIPT_PATHS`，步骤 1 即增加 `scriptPathsWithPrefix("parameter_assignment/")` 和 `@TestFactory compilesAndValidatesParameterAssignmentScripts()`，复用 `compileAndValidateBundledUnitScripts`。每个编译脚本声明唯一 `class_name`，首类 `extends Node`。验证脚本通过 `__UNIT_TEST_TARGET_NODE_NAME__` 找到节点，仅全部断言通过才打印 `__UNIT_TEST_PASS_MARKER__`。

先用相同的 `grow`、相同强类型局部变量和相同命令逐版本复测，比较步骤 1 的返回值、数组长度和各元素。强类型与对应基线一致才算未退化；若有差异，先定位并区分共享恢复与新增错误。动态与内部必须保持 `2` 和 `[9, 10]`。换绑例单独验收：调用者仍指向原容器，不能看到新容器的 2；原元素是否可见 9 与该版本 `grow` 的旧容器观测一致。完成比较后移除临时观测打印，保留正常断言，再跑最终三组脚本。

三种入口的断言都用新建的调用者变量，调用后再分别读取结果和原变量，不用字面量代替可观察的实参：

1. **强类型接收者直接调用**：验证脚本把节点 `as` 到具体扩展类，并声明与形参匹配的局部实参。例如 `var v: Vector2 = Vector2(7, 3)`，单独保存 `target.change_x(v)` 的结果，再读 `v.x`。不能经 `Object.call`、`Variant` 数组拆参或通用无类型 helper 测此路径。此处按源码调用方式区分，不能据此推断引擎一定走 `ptrcall`。
2. **动态**：同一对象用 `target.call(&"change_x", v)`，其他方法同理。
3. **GDCC 内部**：编译脚本额外提供无参入口，内部声明同样的局部实参并直接调用目标方法，返回结果和调用后的原变量（或其可观察字段）；验证脚本逐项核对。不要把第三种写成 GDCC 内部再调用 `Object.call`。

| 文件与场景 | 验收标准 |
|---|---|
| `values.gd`：上述三个入口逐项覆盖 `n = 1`、`n += 1`、循环加三次、含提前返回的分支，`String` 换绑，`Variant` 与无类型参数的 `+=` | 初值 7 时依次 `[1, 7]`、`[8, 7]`、`[10, 7]`；提前返回分支 `[7, 7]`、写分支 `[8, 7]`；字符串返回新值而原值不变；动态数字 `[8, 7]` |
| `values.gd` 的 `String`、`Variant` 与 `shared.gd` 的 Packed：自赋、覆盖与早退 | 早退时返回原值。执行 `value = value` 后、覆盖前先记录内容，再换绑并返回两次观察的结果，分别等于原值和新值；调用者原值不变。与下方先修改 Packed 内容再换绑的共享对照分开。`String` 和 Packed 直接赋 `null` 会被语义阶段拒绝，不作正例 |
| `values.gd`：三个入口覆盖 `v.x = 1.0`、`v.x += 1.0`、`t.origin.x = 1.0`、`b.x.x = 2.0`、`Variant` 装 `Vector2` 写 `.x` 与 `[0]` | 前三项初值 7，分别 `[1, 7]`、`[8, 7]`、`[1, 7]`；单位 `Basis` 得 `[2, 1]`；两种动态写均 `[1, 7]`。并检查未修改的另一分量 |
| `values.gd`：三入口覆盖 `p: Variant` 装 `Transform2D` 的 `p.origin.x = 1.0` | 初始 `origin` 为 `(7, 3)`；函数返回 `1.0`，调用者仍见 `(7, 3)`。此例检查动态嵌套字段的值类型写回，不替代直接接收者的快照测试 |
| `shared.gd`：三个入口覆盖 `Array`、`Dictionary`、`Resource` 内容修改后换绑；`Variant` 装容器；Packed 的 `grow` 及另一个换绑函数 | 原元素 7 改 9，再换绑新容器并写 2，应得 `[2, 9]`；对象新旧身份分离，原对象保留换绑前的属性修改。静态 `PackedInt32Array` 的动态与内部调用同样检查 `[2, 9]`；强类型按上文对照原容器，单独检查函数返回 2。四种容器及 `Resource` 均在调用前保存别名，换绑调用后另用 `is_same(别名, 调用者变量)` 核对身份，不以内容相等替代 |
| `shared.gd`：三入口分别对 `p: Variant` 装 `Array` 调用 `p.append(seed)` 和 `p.append(next_item(seed))`。`next_item` 计数加一后原样返回 `seed` | 每次用 `[7]`、`seed = 10`，两者都返回长度 2，调用者数组均为 `[7, 10]`，计数增量分别是 0、1。前者走 alias，后者因实参含调用而走 snapshot，`Array` 经运行时 gate 跳过回写。配合步骤 3 同形 LIR 断言检查实际分支及 apply 目标，不能仅根据数组共享推断 gate 已生成 |
| `shared.gd`：对象生命周期 | 独立持有两个 `RefCounted`，分别测试自赋、换值、赋空、提前返回、返回对象；接收结果时检查对象身份和原对象仍可用，清空结果后两个对象的引用计数分别回到调用前基线。重复调用排查引用累积。计数不可省略：生成阶段的清理指令即使正确，也不能排除运行时多保留了一次引用 |
| `shared.gd`：`Variant` 装 `RefCounted` 后赋空 | 保留调用者的对象和装有它的 `Variant`，记录计数基线。函数内将 `value: Variant` 赋 `null`，返回结果应为空；调用者的 `Variant` 仍指向原对象且对象可用。保持与基线相同的持有关系，清空临时结果后检查引用计数回到基线 |
| `entry_points.gd`：三入口调用包含 lambda 的普通函数 | 初值 7，两个构造时机的闭包分别返回 7、8，外层结束值 9，调用者仍为 7；中间闭包转捕获返回 8。另测两版 Godot 均接受的同名 lambda 形参：内层从 7 写到 8，外层此时仍为 7，再独立写到 9，调用者仍为 7。另测改写参数后构造的 lambda：内部 `offset = 2` 与随后声明的外部 `offset = 40` 独立；捕获 8，外层参数终值 9，返回 `[10, 40, 9]`，调用者仍为 7 |
| `entry_points.gd`：可销毁的参数副本被 lambda 捕获 | 独立持有两个不同的 `RefCounted` 并分别记录引用计数。在 `value: RefCounted` 从第一个对象换绑到第二个对象前后各构造一个捕获 `value` 的闭包。外层返回后反复交替调用，前者始终返回第一个对象，后者始终返回第二个。清空调用结果、两个 `Callable` 以及存放它们的返回容器后，两个对象的计数必须分别回到各自基线 |
| `entry_points.gd`：换绑前、后构造的闭包各自独立持有捕获对象 | 分两轮，每轮新建两个对象，记录本轮目标对象的 `get_instance_id()` 与 `weakref`。清空调用者、容器及其他强引用，第一轮只保留 `pair[0]`，第二轮只保留 `pair[1]`。弱引用仍有效，调用返回对象的实例 ID 不变。清空返回值和最后一个 `Callable` 后，`weak.get_ref()` 必须为空。此例与调用者持有对象的计数对照互补 |
| `entry_points.gd`：同一个 `f(n: int = next_default()) -> int` 内执行 `n += 1` 后 `return n`；`next_default()` 每次增加计数并返回 7 | `target.call(&"f")` 和 GDCC 内部直接 `f()` 均返回 8，计数各增加 1；显式传局部 `n = 23` 返回 24，计数不变，调用者仍为 23。检查的是补齐的那个参数，而不只是默认表达式的求值次数 |
| `entry_points.gd`：静态方法、信号与命名 setter | 静态首参 7 改写后返回 8，调用者仍见 7。信号实参 7，回调内记录 8，发射者仍见 7。保留 `var assigned: int: set = store_value` 声明，显式调用 `store_value`，验证其函数体执行 `value += 1` 后记录 8，原实参仍为 7。不用内联 setter 代替，不把属性写入视为能分派给该函数 |
| `entry_points.gd`：引擎实际逐帧调度 `_process(delta: float)` | 节点入树并启用处理后由引擎调度，跨帧检查回调次数确实增长，且回调内 `delta = 0.0` 后记录的值为 0。不以脚本直接调用 `_process` 或初始零值代替 |
| `entry_points.gd`：普通函数和 lambda 分别真正挂起 | 各自传入 7，先加一再 `await` 自定义信号。两例都在发射前确认已记录 8 且未完成，发射后再加一记录 9，调用者原变量仍为 7。`make_waiter` 还将外层参数从 40 改为 41 后构造协程 lambda，随后改为 42；调用者仍见 40，lambda 在挂起前与恢复后均读到构造时的 41 |
| `entry_points.gd`：非协程直通 `await` | 等待同步返回的值，调用返回时已完成参数改写并取得结果，无需发信号；核对调用者原值不变 |

引擎先跑 4.8.0 API + Godot 4.8，再跑 4.5.1 API + Godot 4.5.2。预先设置 `GODOT_48`、`GODOT_45` 为本机两个可执行文件的绝对路径，确认 Zig 可用。切换前清除 `test` 任务输出，避免沿用另一个引擎的结果；不做全量 clean build。运行前协调共享构建目录的使用。检查每版都实际编译、运行当步全部脚本（基线两组，最终三组），`SKIPPED`、仅命中缓存、缺引擎、缺 Zig 或未输出通过标记都不能算引擎验收通过。

```bash
cases=GdScriptUnitTestCompileRunnerTest.listsExpectedBundledUnitScripts,GdScriptUnitTestCompileRunnerTest.compilesAndValidatesParameterAssignmentScripts
script/run-gradle-targeted-tests.sh -g cleanTest &&
  GODOT_BIN="$GODOT_48" GDCC_TEST_GODOT_TARGET=4.8.0 script/run-gradle-targeted-tests.sh --tests "$cases"
script/run-gradle-targeted-tests.sh -g cleanTest &&
  GODOT_BIN="$GODOT_45" GDCC_TEST_GODOT_TARGET=4.5.1 script/run-gradle-targeted-tests.sh --tests "$cases"
```

#### 步骤 5 实测记录

在改动脚本前按上面的顺序逐版执行 `cleanTest` 和两项定向入口。两版各通过资源列表和当时的两组脚本，JUnit XML 均为 3 项，失败、错误、跳过均为 0。`grow` 在每版的强类型、动态和内部入口依次是 `2 / [7]`、`2 / [9, 10]`、`2 / [9, 10]`，与步骤 1 的返回值、数组长度和各元素均一致。`change_x` 三种入口在两版上都返回 `1.0`，调用者均保持 `(7, 3)`，强类型写穿不再复现。

比较后移除临时打印和 Java 输出筛选。最终脚本要求强类型 `grow` 返回 2，不将不共享固化为正确语义；另一次换绑调用必须返回 2，调用者保留单元素旧数组，元素与同次运行的 `grow` 旧容器一致。动态与内部调用必须保留共享内容。三入口中每个实参都在调用前单独建立，先记录返回值，再检查原变量；值类型对照包含未改写分量。

两版引擎的实测分派与源码调用形式不一一对应。`change_x(v: Vector2)` 等具体类型形参在接收者和实参类型精确时，直接调用走 `ptrcall`；`increment_variant(n: Variant)` 和 `increment_untyped(n)` 等 `Variant` 或无类型形参即便直接调用也走 `call`。这些用例验证直接调用的可见行为，不算作 `ptrcall` 覆盖。

用两版 Godot 直接解释三组脚本，均得到通过标记。同名 lambda 形参可独立改写，依次观察到内层 8、外层仍为 7、外层改写后为 9，调用者仍为 7。对照探针在 lambda 分支中用块局部、`for` 变量、`match` 绑定遮蔽外层参数，两个解释器均报同名参数错误；这些场景由 GDCC 分析器拒绝，不列作 Godot 正例。

命名 setter 只验证显式调用时形参被隔离。另用 `var assigned: int: set = store_value`、`var stored: int = -1`，在 `store_value` 中执行 `value += 1; stored = value`，在普通方法内执行 `assigned = 7` 后读取 `[assigned, stored]`。两版解释器均得 `[0, 8]`；两版 GDCC 解析与前端诊断均为空，生成时选用 `_field_setter_assigned` 直接写字段，编译运行均得 `[7, -1]`。该差异属于属性分派，不在参数赋值改动范围内。

再次按上面的命令分版本清除 `test` 输出，编译并运行完整三组。Godot 4.8 / API 4.8.0、Godot 4.5.2 / API 4.5.1 各通过 4 项：脚本注册表、`entry_points.gd`、`shared.gd`、`values.gd`，每版 JUnit XML 均为失败 0、错误 0、跳过 0。未再输出基线打印。

两版均通过以下生命周期检查：独立持有两个对象，记录基线；强类型与动态调用各重复四轮早退、自赋、换值、赋空与 `Variant` 赋空，清空返回引用后计数均恢复。捕获测试重复四轮，每轮交替调用换绑前后的闭包三次，释放结果与闭包后计数恢复。初版只验证换绑后的闭包能独立持有对象，审阅后补上换绑前的一侧。

JUnit XML 不直接保留成功用例的引擎日志，且运行器在收到 `Test stop.` 时记录的退出码可能仍为 `-1`。另逐脚本重用运行器给出的 Godot 命令，读取完整输出并等待进程自然退出。两版合计 6 次均输出通过标记、`Test stop.` 和卸载信息，退出码均为 0，无 `ObjectDB` 泄漏警告。

另在 Godot 4.8 / API 4.8.0 上清除 `test` 输出，运行 `GdScriptUnitTestCompileRunnerTest.compilesAndValidates*Scripts` 中的 `Lambda`、`Coroutine`、`DefaultArgs`、`Member`、`TypeTest`、`Subscript`、`Scene` 七组。JUnit XML 的脚本路径与注册表逐项一致：`lambda/` 20、`coroutine/` 22、`default_args/` 6、`member/` 20、`type_test/` 6、`subscript/` 4、`scene/` 5，合计 83 项，失败、错误、跳过均为 0。包含 `scene/get_node_lambda_await_scene.gd` 和四个 Packed 专项：`member/packed_call_func_identity.gd`、`member/packed_ref_full_usage.gd`、`subscript/packed_array_mutation_roundtrip.gd`、`type_test/packed_type_test.gd`。

#### 步骤 5 审阅修订

本轮只修改测试脚本和计划。`shared.gd` 在直接、动态、内部三种调用之前都为 `Array`、`Dictionary`、装有数组的 `Variant` 和 `PackedInt32Array` 保留别名。验证脚本逐项检查 `is_same`、返回值和原容器内容，区分「仍是同一容器」与「另一个内容相同的副本」。`check_last_owner` 分两轮只留下换绑前或换绑后的闭包。每轮均新建两个对象，分别用可清空的局部变量持有，清空数组和两个变量后核对弱引用与返回对象的实例 ID，最后清空结果和闭包，确认弱引用失效。

在 Godot 4.8 和 4.5.2 解释器中逐项变异，不改仓库中的被测代码。修订前，两版都漏过了内部入口返回四种容器的 `.duplicate()` 以及换绑前闭包仅保留弱引用；换绑后闭包仅保留弱引用则原先就能发现。修订后，每版三种调用各替换四种容器，共 12 个变异逐个触发相应的身份错误；换绑前、后闭包各改为只保留弱引用，分别触发闭包 0、1 的存活错误。两版共 28 个变异均未输出通过标记，未变异的三组脚本在两版解释器均通过。

按本节命令逐版先执行 `cleanTest`，再运行脚本注册表和三组编译验证。Godot 4.8 / API 4.8.0、Godot 4.5.2 / API 4.5.1 均通过 4 项，失败、错误、跳过均为 0。两版的 12 处 `is_same` 检查均通过，包括强类型 Packed。

## 5. 步骤 6：同步已实现合同并复核（依赖步骤 5，至多 8 个文档）

依据已验证的行为更新以下事实源：

- `frontend_complex_writable_target_implementation.md`：替换 §3 中“parameter rebinding 整体尚未支持”和仅 `LOCAL_VAR` 直接提交的断言，区分参数副本、帧、捕获与 Packed。
- `frontend_lowering_cfg_pass_implementation.md`、`frontend_rules.md`：同步 direct-slot snapshot 资格、alias、入口块、源名到物理槽的映射和只读例外。
- `frontend_lambda_implementation.md`、`frontend_lowering_func_pre_pass_implementation.md`：区分 preparation 原名、body 阶段捕获名与按值快照，明确壳顺序与类型不变。
- `frontend_await_implementation.md`、`frontend_parameter_default_implementation.md`：记录帧排除条件和补齐参数后才复制的时序。
- `doc/test_suite.md`：加入新组和三种调用的验收入口。无需改 LIR 语法或借用所有权规则。

### 步骤 6 实测记录

按下方命令及 `ref`、参数不可写、`parameter` 与 `rebind` / `assign` 等关键词核对现有实现。补正捕获槽 alias、快照写回与入口复制的区别，核对相关测试类、方法及路径；`git diff --check` 通过。中英文 README 和 `help/` 未见相关限制说明。范围外的 `scope_architecture_refactor_plan.md` 仍写捕获 alias 未开放，未改动。

另核对并修正了失效引用：CFG 文档中的参数槽类型测试应为 `FrontendBodyOwnerProceduresVarTypePostTest`，不是 `FrontendVarTypePostAnalyzerTest`。lambda 文档中原有的 `buildExecutableBodyFailsFastWhenReceiverBindingIsCaptureAliasRoot` 已不存在；`FrontendCfgGraphBuilderTest.buildExecutableBodyPublishesDirectSlotAliasForCaptureReceiver` 验证捕获别名，`excludesCapturedParameterFromDirectSlotSnapshotCommit` 验证无直接快照写回。`ConstructLambdaInsn` 的路径是 `src/main/java/gd/script/gdcc/insn/ConstructLambdaInsn.java`，其捕获操作数由后端按 `LirSlot` 校验。

Godot 4.8 / API 4.8.0 下，将上文定向命令的 28 个单元测试类去重后，与 `GdScriptUnitTestCompileRunnerTest.listsExpectedBundledUnitScripts`、`GdScriptUnitTestCompileRunnerTest.compilesAndValidatesParameterAssignmentScripts` 合并为一次 `script/run-gradle-targeted-tests.sh --tests` 调用。逐份核对 49 份 JUnit XML，28 个单元类共 859 项，脚本注册表与参数组三项脚本共 4 项，合计 863 项通过，失败 0、错误 0、跳过 0。

另外在 Godot 4.8 / API 4.8.0 上补跑其余 14 组引擎脚本，170 项全部通过，无失败、错误或跳过。逐条比对 JUnit XML 与注册表，路径恰为 256 项中扣除已有 83 项回归和 3 项参数脚本后的集合。

### 总审阅修订

`make_waiter` 在外层参数为 41 时构造协程 lambda，再把参数改到 42。调用者保持 40，挂起前与恢复后捕获值均为 41，lambda 自有形参仍依次读到 8、9。`Resource` 在三个入口都与调用前别名比较身份，另保留新旧对象分离和属性变更检查。`FrontendBodyLoweringSession` 双参构造器仅补充适用范围说明；跨函数捕获需要整批规划并先应用捕获映射，调用方式和实现未变。

两版 Godot 解释器均通过三组原脚本。变异只在内存中应用：内部入口将调用者的 `Resource` 换成同名新对象，旧断言在两版均漏过，修订后均报告身份错误。单独把挂起前或恢复后的捕获读数加一，各触发对应断言。两版共 6 个变异均未输出通过标记。

修订后分别执行 `cleanTest` 和第 4 节的定向测试。Godot 4.8 / API 4.8.0 与 Godot 4.5.2 / API 4.5.1 的注册表和三组脚本均通过，每版 4 项，失败、错误、跳过均为 0。

验收：逐条对照步骤 1 至 5 的有效测试结果；例如 `FrontendLambdaLoweringTest` 的名序应与捕获章节一致，`CAssignInsnGenTest` 仍拒绝写参数，三入口例子与实际返回值一致。执行 `git diff --check` 和以下检索，逐处核对是否仍错误地把 `PARAMETER` 与 `CAPTURE` 一概排除，保留真正仅适用于捕获或旧行为说明的陈述。

```bash
rg -n 'parameter rebinding|DIRECT_SLOT|SOURCE_SLOT_ALIAS|capture.*slot' doc/module_impl/frontend
```

代码注释遵守 `AGENTS.md`：只在原因不直观处解释不变量，例如为何前置块不能成为回边目标、为何转捕获保留声明身份、为何 alias 不再写回。说明必须自成一体，不引用本计划、步骤号、任务号或待办；文档注释用 `///`，record 字段在类型级 `@param` 描述。不要用修改测试预期掩盖失败。若真实输入证明必须改变调用 ABI、借用规则或捕获模型，先记录最小示例、成因链和影响，提交决策，不在本方案内自行扩大改动。
