# HIR 与共享指令实现说明

## 文档状态

- 状态：`Active`
- 文档类型：规范 / 事实源
- 更新时间：2026-12-16
- 适用范围：共享指令 API、HIR 模块与 SSA、结构验证、XML v1、推断类型和生命周期约定。
- 关联规范：[LIR](../../gdcc_low_ir.md)、[类型系统](../../gdcc_type_system.md)、[LIR intrinsic](../../gdcc_lir_intrinsic.md)、[后端生命周期](../../gdcc_ownership_lifecycle_spec.md)。

## 1. 架构与边界

HIR 是按类组织的模块。函数体是扁平的基本块 CFG，以 SSA 值表示计算，以块参数和入边实参表示合流。HIR 不使用 LIR 的可写槽、`ref` 或清理块。默认编译路径仍是 frontend → LIR → C，`CompileTaskRunner` 直接将前端产物交给 `CCodegen.prepare`。HIR 不是该路径的中间步骤。

| 边界 | 可以依赖的事实 |
| --- | --- |
| 函数冻结 | 当前 CFG、SSA 定义与读取、支配关系、类型图形状和指令结构通过检查。 |
| 模块发布 | 声明结构完整，函数体与所属声明绑定一致。**不保证继承、成员解析或调用正确。** |
| XML 往返 | 保留 v1 可表示的结构和注解键值，不保证原始文本、ID 拼写或注解顺序不变。往返不做额外的语义验证。 |
| 语义消费 | 类型相容性、实际载荷、所有权和运行效果须有独立依据。严格类型域、候选相容性和生命周期验证器尚未实施。 |

### 1.1 实现入口

以下路径相对 `src/main/java/gd/script/gdcc/`。

| 入口 | 职责 |
| --- | --- |
| `insn/`、`enums/GdInstruction.java` | 指令能力、阶段、操作数、结果、opcode 和函数域身份 |
| `lir/LirInstructionOps.java` | LIR 结果槽、操作数投影与指令比较 |
| `hir/HirFunction.java`、`hir/HirFunctionBuilder.java`、`hir/HirInstructionReads.java` | 原地编辑、构建、枚举普通指令的读取位置 |
| `hir/HirModuleBuilder.java`、`hir/HirModuleLinker.java`、`hir/HirModule.java` | 声明、体签名一致性、原子发布与受检读取 |
| `hir/verify/` | `HirFunctionVerifier` 检查函数结构，`HirTypeVerifier` 检查和比较类型图，`HirSymbolVerifier` 检查符号字符 |
| `hir/codec/` | `HirXmlCodec` 读写整模块；`HirXmlTypeCodec` 和 `HirInstructionCodec` 分别处理类型和指令 |
| `hir/HirInferredTypeMetadata.java` | 绑定到模块对象和函数体代际的内存注记 |

### 1.2 共享指令的类型边界

`Instruction<P>` 的阶段参数决定操作数表示，`HirInstruction<P>`、`LirInstruction<P>` 和各自的终结接口决定具体类可用于哪一层。共享类同时实现两个接口不表示实例可以跨层传递。构建器、容器和消费者使用精确的 `<Phase.Hir>` 或 `<Phase.Lir>`，不靠名称、原始类型或强制转换分派。

- `Use<P>` 表示读取，`Def<P>` 表示结果。LIR 的 `LirSlot` 兼具两种角色；HIR 的 `HirDef(id, type, ownership)` 与 `HirUse(id, mode)` 分离。`HirEdge` 保存目标和有序实参，`LirEdge` 只保存标签。
- `results()` 返回按指令语义排列的不可修改列表。`result()` 对零结果返回 `null`，单结果返回唯一的定义，多结果抛出异常。指令多结果不改变函数单返回约定。
- HIR 变长实参和捕获逐项读取 `HirUse`，不展开 `VarargOperand`，不接受属性冒充值。安装时隔离可变列表，保留次序和重复项。LIR 保留自身的列表与文本合同。
- `Opcode.opcodeName()` 提供规范助记符。`GdInstruction` 的 `ReturnKind` 和操作数布局服务于 LIR，不决定 HIR 形状。`LirInstructionOps.checkEquals` 比较 opcode、结果槽和操作数投影，不包含生命周期 provenance，不能作为 HIR 等价判定。

## 2. 模块、函数与验证

### 2.1 函数域与控制流

`HirFunctionDomain` 分配 `ValueId` 和 `BlockId`。身份按引用区分，不能跨函数使用。分配不等于定义；显示名可缺省或重复，不能用于绑定。块的放置顺序不代表执行顺序，入口由 `entryBlockId` 指定。

- 每块有有序参数、普通指令和单独的终结槽。入口存在且无前驱，所有块必须可达。循环使用非入口块作为循环头。
- 块参数和每个指令结果在函数内分别唯一定义。同一指令的多个结果同时定义，均不能作为该指令的输入。同块读取必须晚于定义，跨块定义必须支配使用点。
- 边实参在**发送方终结点**读取，数量与目标块参数相等。即使 `go_if` 两臂同目标，也要分别保留和检查实参。只执行选中边，从同一时点取值并行绑定；回边绑定下一次迭代，不能顺序覆盖尚未读取的输入。
- 冻结检查入口数量、终结形状、目标、读取、支配和必需字段，不比较入口或边的逐项类型，不验证 `go_if` 条件是 `bool`，也不判断返回值有无及类型是否符合声明。这些仍是生产者的语义责任。

### 2.2 编辑、冻结与失效

| 操作 | 行为 |
| --- | --- |
| `HirFunction.create(...)` | 创建可编辑函数，可暂缺入口、终结或存在前向引用。编辑时检查身份归属和指令位置。 |
| `freeze()` | 对当前图执行 `validateHirFunction`。成功冻结原对象；失败保留编辑并恢复可编辑态。已冻结且未被固定时直接返回，不重验。 |
| `thaw()` | 原地解冻并更换代际标识。编辑态再次解冻无变化。旧分析结果不能因复用 ID 或再次冻结而恢复有效。 |
| `HirFunctionBuilder.finish()` | 成功冻结并移交同一函数，失败可修正重试。`takeEditableFunction()` 不验证，直接移交编辑态。两种移交成功后构建器均退役。 |

块和函数暴露只读的实时视图，不是独立快照。`moveBlock` 只调整放置顺序；替换签名、删除定义或块不会自动改写引用。调用方负责修复引用、串行访问及保持共享类型稳定。验证、复制外部列表和模块固定期间禁止重入编辑、冻结或解冻。

### 2.3 声明与发布

`HirModule` 保存非空白模块名和有序的 `HirClass`。类保存规范类名、父类名、来源、标志、注解和各自有序的信号、属性、函数。空模块和无成员类合法。类名在模块内唯一；同类同种成员名、同一函数或信号的形参名、同一声明的注解 key 分别唯一。

HIR 按 Unicode 码点判定空白：满足 `Character.isWhitespace`、`Character.isSpaceChar` 或等于 `U+0085` 即为空白。非空白字段（模块名、lambda 身份和已提供的上下文等）必须至少含一个非空白码点，保留原文；规范符号不得含空白。此规则不扩展 XML 语法、指令分隔符或类型文本中允许的空格。

**符号按原文保存，不在发布时解析。** `findClass` 只查本模块。只要名字格式和结构合法，继承 `int`、未知父类、继承环、缺失的抽象实现、错误的 receiver、默认项、访问器或 helper 引用都可以保留。不得由发布成功推断继承关系、成员存在或 ABI 可用。创建、冻结、发布和 XML 读写不要求外部注册表。

1. `HirModuleBuilder.addClass` 登记声明。抽象函数无体；具体函数恰有一个来源：已冻结的调用方函数体，或按 owner 和函数名注册的 `defineBody` 回调。回调只在写体期间使用 `BodyEditor`。
2. `finish()` 冻结自建体，重新验证挂入的冻结体，不替调用方改变冻结状态。同一调用方函数体不能绑定两个声明。全部检查成功才发布模块。
3. 声明与体签名只在 XML 中保存一份。函数名、协程位、lambda 角色、捕获数、完整输入类型与持有角色、返回类型与角色必须对应。**体签名和入口块的 `HirDef` 列表不是同一份数据**，入口角色的编码例外见 §6。
4. `HirModule.readValidated(consumer)` 同步重验并在回调期间固定全部函数体，拒绝重入，异常退出也释放固定。声明列表不可修改，但共享 `GdType` 没有深冻结，函数体在窗口外仍可解冻。依赖已验证结构的模块消费者使用此入口。

## 3. 类型与推断信息

### 3.1 类型图与语义域

`checkShape` 检查必要成员、对象名和类型图环。按当前访问路径检测环，允许共享子树；这与类声明的继承环无关。`sameShape` 按结构比较，不依赖 Java 单例、`getTypeName()` 或可赋值性。对象按规范类名，向量和 Packed 按种类、维度或宽度，容器、Signal 和 Callable 按成员递归比较。Callable 还区分 `nativeCallable`、未知参数与已知零参。

**严格类型域是语义约定，不是当前完整的验证能力。**

- `void` 仅用于函数或 Callable 返回。向量只允许 int/float 的 2、3、4 维。Packed 数值支持 int 8/32/64 位、float 32/64 位，另有浮点 Vector2/3/4、Color 和 String。
- typed Array 的元素、typed Dictionary 的键和值不能直接是 typed Array 或 typed Dictionary。裸容器、Packed 和通过签名间接组合不受此限制。当前 `void` 属性、`Array[Array[int]]` 等仍可往返。
- `GdCompilerType` 可在内存中表示。内部类型与 intrinsic 的允许位点、效果、初始化、复制与清理取决于各自合同。能表示不等于能装箱、公开为脚本 ABI 或写入 XML。例如范围迭代器可作为 SSA 值，但没有 v1 编码。
- 未知类按原名保存。类型提供者保证的有向相容关系不是已经解析的父链，不能据此做重载排名、静态分派或优化。

### 3.2 推断类型侧车

`HirInferredTypeMetadata` 不改声明类型，不参与 XML，也不自动推断。`Site.Property` 按本地 owner 和属性名定位，`Site.Parameter` 按声明形参的零起位置定位（含实例 receiver，不含捕获），`Site.Value` 使用具体体内实际定义的 `ValueId`。声明形参和对应的入口 SSA 值是独立位点。

`collect(module, fill)` 在受检读取中收集候选，回调结束关闭收集器；`attach(batch)` 核对所有函数体代际并一次性消费批次。`Snapshot.find` 对合法但未注记的位点返回 `null`，非法位点或失效快照报错。任一体解冻使整个批次和快照失效。共享类型或依赖事实变化前丢弃批次并调用 `invalidate()`；候选列表隔离，元素仍借用原对象。

当前只检查位点、非空集、类型图形状和结构判重。**候选相容性验证尚未实施**：可信的 `Variant` 候选须是具体值载荷（含 `Nil`），不能是 raw `Variant`、`void`、内部状态或非值元类型。其他声明只接受结构同型或符合有向子类关系的 Object，不做数值提升或容器协变。附加成功本身不能用于收窄类型。

## 4. 指令矩阵

HIR 有 **59** 个具体指令类，LIR 有 **57** 个，两者共享 **50** 个。下表列出 HIR 的结构结果数和输入顺序。`0/1` 表示结果可选；`1/2` 表示 `post` 必需，保留普通返回值时顺序为 `(ret, post)`。语义列描述正确程序的约定，不代表冻结时已经证明。

### 4.1 与 LIR 共享具体类的 50 条

| 指令 | HIR 结果数 | 输入与语义 |
| --- | --- | --- |
| `literal_bool`, `literal_int`, `literal_float` | 1 | 布尔、64 位整数或双精度浮点载荷。 |
| `literal_string`, `literal_string_name`, `literal_node_path` | 1 | 已解码字符串，不是源码词素。 |
| `literal_null`, `literal_nil` | 1 | 无输入；对象空引用与 Nil 不混同。 |
| `unary_op`, `binary_op` | 1 | 运算符及一个操作数或有序左右值。 |
| `get_variant_type`, `variant_is_nil`, `object_is_null`, `get_class_name` | 1 | 一次读取，分别查询类型标签、Nil、对象空值或类名。 |
| `object_cast` | 0/1 | 类名、源值；保留显式目标和实际有无结果，不补结果。 |
| `builtin_cast`, `is_instance_of` | 1 | 目标类型文本、源值。 |
| `pack_variant`, `unpack_variant` | 1 | 显式装箱或解箱一个值，不据此推断载荷。 |
| `construct_builtin`, `construct_container_literal` | 1 | 有序实参或元素；字典键值交错。 |
| `construct_array` | 1 | 可选元素 hint。 |
| `construct_dictionary` | 1 | 键、值两个独立 hint 槽，缺省写 `-`。 |
| `construct_object` | 1 | 实际构造类名，与结果声明分开保存。 |
| `construct_signal`, `construct_callable` | 1 | 接收者、成员名；绑定不等于调用。 |
| `construct_standalone_callable` | 1 | kind、owner、名称；Java 构造和 XML 读取均要求 utility 的 owner 为 `""`，不将纯空白规范化为空串。原生回调 ABI 不由结构验证保证。 |
| `call_global`, `call_intrinsic` | 0/1 | 名称、有序实参；不按名称推导结果数或检查白名单。 |
| `call_static_method` | 0/1 | 所属类、方法名、有序实参。 |
| `call_method` | 1/2 | 方法名、接收者、实参；仅 `post` 或 `(ret, post)`。 |
| `variant_get`, `variant_get_keyed`, `variant_get_named`, `variant_get_indexed` | 1 | 接收者、选择子。名称也是 SSA 值，保留原寻址和失败行为。 |
| `variant_set`, `variant_set_keyed`, `variant_set_named`, `variant_set_indexed` | 1 | 接收者、选择子、写入值；正常交付同型 `post`，外层提交另写。 |
| `load_property`, `store_property` | 1、0 | 引号内属性名、实例接收者，写时再给值，末尾可选 `"raw"`；不同于值更新。 |
| `load_static`, `store_static` | 1、0 | owner、静态成员名，写时再给值，末尾可选 `"raw"`。 |
| `goto`, `go_if`, `return` | 0 | 终结指令：一条边；条件与真、假边；可选返回值。 |
| `nop`, `line_number` | 0 | 无字段或正整数源码行号。 |
| `assert`, `assert_object_live` | 0 | 条件及可选消息，或对象；保留显式检查和失败效果，不是终结指令。 |

`"raw"` 是带引号、区分大小写的存储访问标记，仅用于 GDCC 脚本属性，实例与静态指令必须匹配属性种类。
引擎属性、内建成员、动态接收者、单例、常量和枚举不支持此标记。省略时，实例读写调用对应访问器
（含默认访问器），静态属性没有对应访问器时才读写存储。HIR XML 默认不写该字段。
迁移手写 LIR 时，访问器体内直接读写自身字段也必须显式加 `"raw"`；仅写 `self` 不会绕过访问器，可能递归调用自身。

### 4.2 HIR 专属具体类的 9 条

| 指令 | HIR 结果数 | 输入与语义 |
| --- | --- | --- |
| `call_super_method` | 0/1 | `HirCallSuperMethodInsn`：词法类、方法名、接收者、实参，无 `post`。 |
| `construct_lambda` | 1 | `HirConstructLambdaInsn`：owner、目标函数名、有序捕获，形成独立闭包。 |
| `with_property` | 1 | 属性名、旧值、替换值；产生新值，不写根位置。 |
| `dyn_call_method` | 1/2 | 方法名、接收者、实参；仅 `post` 或 `(ret, post)`。 |
| `variant_type_requires_writeback` | 1 | 读取当前层的 Variant，产生控制显式提交的布尔值。 |
| `await_signal` | 1 | 信号；等待发射，不接管信号。 |
| `await_coroutine` | 2 | 状态；正常交付 `(result, post)`，规范形显式 `take`。 |
| `copy_value` | 1 | 取得独立一份，不可用 `take` 读取源。 |
| `drop_value` | 0 | 只接受 `take`，结束所交出的份。 |

前两条复用 `GdInstruction` 身份，不复用 LIR 字段；其余七条使用 `HirOpcode`。LIR 的 7 个专属具体类中，`CallSuperMethodInsn` 和 `ConstructLambdaInsn` 是同名异形，另外 `assign`、`destruct`、`try_own_object`、`try_release_object`、`await` 没有同名 HIR 指令。HIR 的 `post`、并行传边和持有标记不是 LIR 可写槽或 provenance。

### 4.3 扩展指令时的同步点

- 在 `insn/` 明确阶段能力、opcode、结果顺序和操作数角色，维护 sealed `permits`。仅 LIR 的槽操作不应通过复用助记符进入 HIR。
- 在 `HirInstructionReads` 枚举每次普通读取，变长参数也逐项保留。核对 `HirFunction` 的安装隔离和 `HirFunctionVerifier` 的形状检查；终结指令还要覆盖后继、边实参及发送点支配。
- 在 `HirInsnCoreForms` 或 `HirInsnMemberForms` 注册一份双向字段定义。writer 按 opcode、reader 按助记符查同一行。验证字段次序、错误结果数、独立手写输入与规范输出，不经 LIR parser 或投影中转。

## 5. 指令语义与生命周期

本节规定生产者、转换器和优化器应遵守的语义。当前实现保存这些信息并检查指令形状，**没有逐路径生命周期验证、ARC 优化或 HIR 执行后端**。

### 5.1 定义、读取与交接

`trivial` 无资源责任，`owned` 持有一份可独立转交或结束的责任，`borrowed` 依赖其他持有、存储版本或调用保证。类型决定如何复制和清理，不能单凭类型推断持有角色。

| 使用形式 | 含义 |
| --- | --- |
| `$v` | 借读或传平凡值。任何指令的裸读都不会自动结束旧名、隐式复制或转交持有。 |
| `consume{$v}` | 本路径严格末用，不转交或释放。后续不能用旧名读取、传边、返回或清理；原有责任仍须有可用载体。 |
| `take{$v}` | 将一份有效的 `owned` 交给接收位置，结束发送方旧名。转交本身不增减引用。 |

`copy_value` 取得独立一份，不接管源；`drop_value` 结束交来的份。前者拒绝 `take`，后者强制 `take`，这是已实现的形状检查。其他位置的末用和接管要求尚未验证，不能把缺少标记解释为指令隐式消费。

- 末用约束所有可行后继。同一指令多次读一个值时，末用在相关读取完成后生效。互斥分支可以各写 `take{$v}`；同一条边上两个接管位置需要两份。未传给后继不等于自动释放。
- 借用须覆盖实际使用期。元素覆盖、重入、外部保存和挂起都可能使借用失效。写入前先稳固输入，在实际提交点交接并结束旧份，不能通过额外调用 getter 恢复旧值。
- 失败发生在交接前由发送方负责，交接后由接收方负责。部分完成只清理已初始化且尚未交出的份。没有正常结果时不能伪造 `post` 或重读已结束的旧名。

### 5.2 调用与返回

`call_method` 保留已知实例分派，包括可变 builtin 方法；`dyn_call_method` 表示 Variant 或 Object 的动态分派，不是静态解析错误的回退。实参按原顺序求值一次。动态结果的具体声明不证明实际载荷；保留返回和直接丢弃原始返回的物化、错误与清理效果不同。

- 两种实例调用都要求接收者显式 `consume` 或 `take`，裸读在规范形中非法。正常的 `post` 与接收者同型，延续角色和期限；`take` 的份由 `post` 交还。Object 保持同一身份，不能把可观察的原址修改改成私有副本写回。
- `ret` 和 `post` 分别记账。丢弃调用结果或调用返回 `void` 的非协程方法时，只有 `post`。精确调用实例协程并保留状态时，结果为 `(ret, post)`；即使协程的完成类型为 `void`，`ret` 仍是协程状态。
- `call_super_method` 显式保存原词法类、方法名和 `self` 或其别名。从词法类的直接父类向上，遇到首个声明该名字的类即停，只在该类内匹配，不做虚分派或动态回退。接收者不要求末用，无 `post`。内联不能改变词法类。
- 生命周期规范形只允许 `trivial` 或 `owned` 形参。`borrowed` 形参能在 Java 和 XML 中保留，但应由生命周期验证器拒绝。实例 `self` 为首项，非平凡时为本次执行独立取得一份，不占用调用者的 `post`。
- 初始生成的非平凡普通实参逐项 `take`；原份还需使用时先 `copy_value`。仅经证明安全的借读可以省去交接，动态调用仍保留 `take`。调用操作负责外部 ABI 适配，不能把调用点的 `take` 当作原生形参必接管的证明。
- 先稳固返回值再清理其他局部。独立持有可 `return take{$v};`，借用不能脱离即将失效的来源。指令结果无人读取不等于可以省略调用或清理。

### 5.3 更新、转换与运行时检查

- `store_property` 写 Object；`with_property` 对静态值语义 builtin 的具名成员产生独立新值，不修改旧值或根位置。嵌套更新由内向外逐层提交。
- `variant_set*` 正常产生同型 `post`，允许裸接收者。值语义保留旧值，共享载荷的别名可见修改。通用寻址的整数键不必然是下标；`named` 用 `StringName` 值，`indexed` 用整数。失败不发布结果；内部拒写但正常续行时保留报错及实际载体。
- 仅在原本有条件写回的层，对该层当前 `Variant` 执行 `variant_type_requires_writeback`，用 `go_if` 控制提交。外层不得复用内层判词，也不能省去必需提交，例如修改 getter 返回的 Packed 副本后写回属性。
- 一元 Variant 或二元任一侧为 Variant 时保留动态求值，不能以动态分派掩盖静态错误。`object_cast` 保留未知目标；`builtin_cast` 可显式调整同族签名或容器参数；`is_instance_of` 保留运行时测试。`construct_object` 的实际类与结果声明分开，例如构造 `Sprite2D` 而声明为 `Node2D`。
- `assert_object_live` 是显式检查，不是保活，也不是实例调用、成员访问或绑定的相邻前置条件。保留失败、提前返回和副作用顺序。

### 5.4 Lambda 与协程

`HirFunctionDecl.lambda()` 非空即为 lambda，与捕获数、名字、`isCoroutine` 和 `meta` 独立。生产者将其建模为所属类下独立的隐藏静态函数，不另加实例 receiver。入口按捕获前缀、声明形参排列：有 `c` 个捕获时，形参 `i` 对应入口 `c + i`。捕获的词法 `self` 必须排首位，嵌套闭包逐层传递，不跨函数使用 SSA 身份。

```text
$saved = copy_value $x;
$cb = construct_lambda "Counter" "read" take{$saved} $n;
$ret, $next = call_method "call" consume{$cb};
```

构造时显式给出所属类和目标名，即使同类或零捕获也不省略。上例环境接管 `$saved`，原字符串 `$x` 仍可用，平凡值 `$n` 按值保存。每个非平凡捕获都由环境拥有；每次进入函数体另取独立一份，不搬空环境。构造不执行目标，也不启动协程。`$next` 是调用后的 Callable，不是协程状态。

捕获按目标布局顺序绑定，不按 SSA 显示名或类型推导。热重载依赖原始捕获顺序和可选 `HirLambdaMeta`，不能从优化后的使用顺序重算；同型捕获交换位置也会改变语义。

`isCoroutine` 来自签名，不由 `await` 推断；声明返回类型描述最终完成值。精确协程调用即使同步完成也交付直接状态。`Callable.call` 则返回 `Variant`，只有实际挂起时才装入本次状态，正常完成时装箱实际结果。动态等待按实际载荷分流，普通非等待值直通，外部对象另行适配，不能仅凭 `completed` 信号认定内部状态。

- `await_signal` 不接管信号。零、单、多参数分别交付 `Variant(nil)`、该参数或参数数组。
- `await_coroutine` 只接受内部状态或装有状态的 Variant，规范形必须 `take`。正常交付 `(result, post)`；直接状态得到声明完成值（`void` 为 `Variant(nil)`），装箱状态得到 Variant。`post` 与输入同型且指向同一状态，可再次等待。直接状态只可移动，不可复制。
- 协程启动时将本次执行持有的输入交给帧，不等到首次挂起。挂起不是退出。完成时先稳固结果、清理局部，再发布缓存；重复等待从缓存独立交付，不搬空缓存。
- A 等待 B 并挂起时，先让 B 的等待记录持有 A，再释放 A 为本次等待持有的 B，避免为将来的 `post` 反向保活。正常恢复须在 B 有效时取得 `post` 所需持有。恢复和取消只能一方接管登记；取消清理未交付的份，不发布正常结果或执行用户续体。

### 5.5 转换与优化约束

跨层转换不能只替换助记符。类在同一 `ClassRegistry` 中保持规范身份，不重复注册；消除 SSA 须保留并行传边、接收者写回、闭包目标和原始求值顺序。LIR 的槽清空不是 HIR 的 `post`，不能直接替代。当前没有生产 LIR ↔ HIR 转换器。

复制容器持有不等于深复制内容，Variant 按实际载荷管理引用，非引用计数对象的句柄副本不能保活对象。移动或消除取得与释放前，须证明路径上的来源有效，并保持共享身份、写时复制、重入、弱引用、析构、错误、取消和清理顺序。仅凭引用计数净变化为零或结果未使用不足以证明等价。启用生命周期优化时不保证 `get_reference_count()` 的具体读数。

## 6. HIR XML v1

### 6.1 模块和身份

`HirXmlCodec.read(InputStream)` 读取完整 UTF-8 XML 1.0 模块，禁止 DTD 和外部资源。先检查直属结构，再预收声明和函数内身份、绑定读取与边，最后经模块构建器发布。`write(HirModule, OutputStream)` 在受检读取中完整编码后再写入调用方流；验证或编码失败不输出前缀，外部 I/O 失败不保证回滚。两者均不关闭调用方流。

| 位置 | 数据约定 |
| --- | --- |
| `<hir version="1" name="…">` | 有序 `<class_def name="…" super="…">`，可带 `is_abstract`、`is_tool`、`source_file`、`source_class_name`。 |
| 类成员 | `<signals>`、`<properties>`、`<functions>` 各至多一次。信号有参数表；属性保存 `type`、`is_static` 和可选 `init_func`、`getter_func`、`setter_func`。类及成员可直接带 `<annotation key="…" value="…"/>`。 |
| `<function>` | 名称、静态/抽象/变参/隐藏/协程/lambda 标志、`<parameters>`、`<return_type>`。形参可带 `default_value_func`。只有 lambda 可带 `<captures>` 和 `<meta>`；零捕获规范写 `<captures/>`。元数据要求非空白 `source_identity_key`，可选 `call_site_context` 存在时也须非空白。 |
| 具体函数体 | `<variables>` 只列指令结果，每个结果恰有一项，不含块参数。`<basic_blocks entry="…">` 中每块有独立的 `<parameters>` 和 `<instructions>`。抽象函数不写这两个体容器。 |
| `ownership` | 形参、捕获、非 `void` 返回、非入口块参数和指令结果必填。信号参数、属性、`void` 返回和嵌套类型不带。入口参数写 `type` 但不写角色，读取时依次继承捕获和形参角色。 |

程序化入口角色与体签名不同仍可冻结、发布，但 writer 拒绝丢失该差异。入口类型独立编码。布尔标志缺省为 `false`，规范输出只写 `true`。拒绝未知字段、重复单例、额外命名空间和结构节点内的非空白文本。

块和值在函数内各有自己的 ID 空间。ID 为 `[A-Za-z_][A-Za-z0-9_]*` 或 `[0-9]+`，按原文区分。writer 按块序分配 `b0…`，每块先参数后指令结果分配 `v0…`，注解按 key 排序。往返按新旧身份对应比较结构、类型、可选字段和读取位置，不比较输入 ID、对象引用或原始字节。

### 6.2 类型文本

类型位点使用单一 `type` 属性。按 XML 解码后的完整字符串匹配，大小写敏感，分隔符是逗号和一个 ASCII 空格。

```text
Type      := Leaf | CanonicalClass
           | "Array[" Type "]" | "Dictionary[" Type ", " Type "]"
           | "Callable[" Arguments ", " Type ", " Boolean "]"
           | "Signal[" [ Types ] "]"
Arguments := "unknown" | "[" [ Types ] "]"
Types     := Type { ", " Type }
Boolean   := "true" | "false"
```

- `HirXmlLeafTypes` 定义固定叶及其精确结构。裸容器写 `Array`、`Dictionary`，不写 `Array[Variant]`、`Dictionary[Variant, Variant]`；单侧 Variant 明写，如 `Dictionary[String, Variant]`。
- 对象直接写规范类名，如 `Object`、`Node2D`、`Outer__sub__Inner`、`Array[Later]` 中的 `Later`。优先识别内建叶和签名，其余非保留合法 Unicode 标识符按原名构造 `GdObjectType`，无需查类。`Vector2` 是内建向量，`Vector5` 是对象名。拒绝 `Object[Later]`，也拒绝把与固定叶、`Callable`、`Signal` 或 `GdccCoroState` 同名的对象写成歧义文本。
- `Callable[unknown, int, false]` 与 `Callable[[], int, false]` 分别为参数未知和已知零参；返回类型和 native 标志必须显式。`Signal[]` 为零参。裸 `Callable`、`Signal` 不是声明类型。指令中的类型目标是独立文本，不用声明类型文法反推。
- `GdccCoroState` 只可作为块参数或指令结果的整个类型，不用于声明签名、属性或复合类型成员。其他无损编码缺失的类型拒绝写出。

### 6.3 指令行与转义

每个非空物理行一条指令，以 `;` 结束，不支持行尾注释。读取位置写 `$v`、`consume{$v}` 或 `take{$v}`，结果前缀写 `$v =` 或 `$ret, $post =`。标记内不允许空白或嵌套。边写 `target()` 或 `target($x,take{$y})`，括号内无空白。`go_if` 依次给出条件、真边、假边。错误位置按物理行和 UTF-16 列从 1 起算。

- 规范符号非空，区分大小写，不 trim、不含空白或 XML 非法码点。类型目标允许 ASCII 空格。`construct_standalone_callable` 的 utility owner 显式写 `""`；字典 hint 的 `-` 与引号内的文本不同。
- 字符串先做 `StringUtil` 行内转义，再做 XML 转义。自由属性（模块名、来源、显示名、注解值、lambda 身份与上下文）另将空格写作 `\u0020`，区分缺省和空串。字符串 literal 不受符号规则限制。
- 运算符写带双引号的枚举名，整数按十进制读取，浮点直接按 `double` 读写，保留 `-0.0`。非有限值仅接受 `NaN`、`Infinity`、`-Infinity`，拒绝有限记法溢出。

完整样例：[模块与 CFG](../../../src/test/resources/hir/writer/module-cfg.xml)、[类型](../../../src/test/resources/hir/writer/types.xml)、[闭包](../../../src/test/resources/hir/reader/lambda.xml)、[持有与传边](../../../src/test/resources/hir/reader/lifecycle.xml)、[等待与合流](../../../src/test/resources/hir/writer/lambda-waits.xml)。样例验证表示能力，不等于生命周期规范形。

## 7. 定向回归

在仓库根目录按改动范围选择测试。共享接口变化同时核对两层的类型隔离和 LIR 投影；XML 变化同时核对手写读取、独立写出预期与重复往返。

```sh
script/run-gradle-targeted-tests.sh --tests SharedOperandRoleTest,SharedInstructionContractTest,SharedInstructionPhaseTypingTest
script/run-gradle-targeted-tests.sh --tests HirFunctionValidationTest,HirFunctionResultsTest,HirModuleValidationTest,HirStructuralPublicationTest,HirInferredTypeMetadataTest
script/run-gradle-targeted-tests.sh --tests HirXmlReaderTest,HirXmlWriterTest,HirXmlLifecycleTest
```
