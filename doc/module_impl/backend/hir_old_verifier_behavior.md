# 旧 HIR verifier 行为清单

本文记录移除语义准入检查前的验证行为。下文的“当前”、API、符号记法和测试均指该历史快照。现行结构检查、XML 文法和语义边界见 [HIR 与共享指令实现说明](hir_shared_instruction_implementation.md)。

下文的属性访问器规则（包括静态属性不能链接访问器、访问器签名检查）同样是历史记录。现行 HIR 只检查访问器引用的符号拼写，不检查签名，也不校验 `"raw"` 参数的适用范围；现行属性访问合同见 [load_property / store_property](load_store_property_implementation.md)。

下列 Java 文件名相对于 `src/main/java/gd/script/gdcc/hir/`。反例用真实指令名和 API；`%v:T` 表示携带类型 `T` 的新 `HirDef`，使用 `%v` 表示读取同一 ID 的 `HirUse`，`Object[C]` 表示 `new GdObjectType("C")`。除注明 CFG、模块或 XML 的例子外，假定输入是同函数入口参数，结果 ID 已分配且唯一，单块函数正确以 `return` 终结；只破坏表中一项。指令写法为简记，不是 XML wire 语法。`默认 registry` 指 `HirInstructionFacts.fromClassRegistry(new ClassRegistry(ExtensionApiLoader.loadDefault()))`；指定合成 facts 的例子不要求引擎恰有该声明。

## 1. 验证什么时候发生

- **`HirFunction.java` / `HirFunctionBuilder.java`**：首次 `freeze(facts)`（以及 builder 的 `finish(facts)`）对同一函数检查类型、CFG、SSA、指令合同；无参使用 `HirInstructionFacts.empty()`，不加载 registry。普通验证失败抛 `InvalidHirFunctionException`，保留编辑，builder 可修正后重试。`takeEditableFunction()` 不验。未被模块 pin 的已冻结函数再次 `freeze` 直接返回，即使 facts 已变。要重验独立函数，先 `thaw()`；只冻结 HIR 结构，不深冻 `GdType` 或 facts。
- **`HirModuleBuilder.java` / `HirModule.java`**：`finish(external)` 检查体来源、pin 调用方已冻结体、收局部类并链接声明，再用同一模块 facts 冻结自建体或复验调用方体，最后核对声明与体签名。失败没有部分发布，pin 在 `finally` 释放；体 verifier 的错误包装成 `InvalidHirModuleException`。`HirModule.readValidated(facts, consumer)` 走同一校验，回调只在验证通过后、仍 pin 的窗口内执行。
- **`verify/HirFunctionVerifier.java`**：独立函数的类型根只做类型图检查，Object 名仅需非空白；传入的 facts 仍用于具体指令。模块体的类型根（包括嵌套 Object）还检查名称拼写和歧义，不要求类存在。`validateStructure(view)` 是不验支配的包内入口，不是发布路径。

### `HirFunction` / `HirFunctionBuilder`：先于 freeze 的编辑门槛

| 检查 | 典型反例 | 为什么在这里拒绝 |
| --- | --- | --- |
| 编辑状态与重入 | 对已冻结的 `f` 调用 `appendInstruction(entry, new NopInsn<>())`；或一个算子 facts 回调在 `f.freeze(facts)` 中调用 `f.thaw()` | 非 `EDITABLE` 不可写；验证中、复制调用方列表中也不可重入编辑、冻结或解冻。 |
| 函数域、已注册 ID | 把 `g.allocateValue("x")` 的 ID 用作 `f` 中 `literal_int` 的结果或 `return` 的 use；把 `g` 的块作为 `f` 的 `HirEdge` 目标 | 安装时拒绝外域，即使显示名相同；已分配但尚未定义的本域值允许前向引用，由 freeze 检查。 |
| 块放置与编辑位置 | 对同一 `entry` 两次 `addBlock`；对只 `allocateBlock` 的块 `appendInstruction`；`moveBlock` 的下标等于块数 | 不重复放置；写入需要已放置块及有效位置。`setEntryBlock` / 边可以先引用已注册但尚未放置的块。 |
| 终结槽 | `appendInstruction(entry, new ReturnInsn<>(null))`；在 `HirFunctionBuilder` 两次 `setTerminator` | 普通列表拒绝终结指令；builder 只初次设终结，`HirFunction.setTerminator` 本身允许替换。 |
| 一次性包装 | `finish()` 成功后再调用 builder 的 `allocateValue()` | builder 已移交该函数；即使函数后来解冻，builder 也不会恢复。 |

## 2. `verify/HirFunctionVerifier.java`：CFG、SSA 和简单指令

先验类型根，再验图、收集所有 `results()` 定义、验入口、解析 use 和边实参，随后验支配和指令合同。显示名不参与身份比较。

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 块身份及终结槽（防御性复查） | 手工 `HirVerificationView` 把同一块放两次、提供不在 `blockNames()` 的块，或把 `ReturnInsn` 放进 `instructions()` | 块须注册且唯一，终结指令只能在终结槽；正常编辑 API 更早挡住这些输入。 |
| 入口存在且已放置 | 只 `allocateBlock("entry")`、`setEntryBlock(entry)`，未 `addBlock(entry, …)`；或未选入口 | 没有可用的入口块。 |
| 每块有终结；每条边是有效的 `HirEdge` | `entry` 已放置但未设终结；另例 `entry` 的终结为 `new GotoInsn<Hir>(null)` | 前者缺终结；后者有终结但缺边。`go_if` 的真、假边各自必需。 |
| 边目标已放置 | `entry` `goto` 到已分配但未放置的 `next` | 已注册不等于有目标块。 |
| 每条边的实参数量与顺序类型 | `join(%x:int, %y:bool)`：真边 `join(%i,%b)`，同目标假边 `join(%i,%f)`（`%f:float`）；若只传 `%i` 则是数量错误 | 真、假边分别检查；假边第 2 项必须精确为 `bool`，不以另一条边通过为准。 |
| 入口无前驱 | `entry → loop → entry`，两块均无参数 | 回边不能指向入口；可指向非入口循环头。 |
| 所有块可达 | `entry` 直接 `return`，另有 `dead → dead` | 有块内前驱的死环仍不可从入口到达。 |
| SSA 定义注册且唯一 | 用入口 `%p:int` 的 ID 再定义 `literal_int`；或 `String.substr`（两个 `int` 实参）的 `ret` 和 `post` 复用同一 `String` ID | 参数及所有结果共用一个定义表；防御性视图也不接受未注册定义。 |
| 入口参数严格对应签名 | `HirFunctionSignature([int], void)` 却放 `entry(%p:float)`，或入口无参数 | 参数数量及逐项结构类型必须相同，没有隐式转换。 |
| 读槽必须是一个已定义的 `HirUse` | `return` 读只经 `allocateValue("x")` 分配的 ID；`new GoIfInsn<>(null, yes, no)`（两边有效）；`ConstructBuiltinInsn` 实参列表含 `new AttributeOperand.FloatValue<Hir>(1.0)` 或 `new VarargOperand<Hir>(List.of())` | 未定义、未注册、缺必需 use 或不是 `HirUse` 都拒；变长列表逐项检查，不展开 `VarargOperand`。`ConstructContainerLiteralInsn` 自己先拒非 `Use`，不要用它例示 freeze 的列表检查。 |
| 同块定义必须先于使用 | `%x:int = literal_int 1` 之前先 `pack_variant %x`；或 `binary_op` 用自己的结果 ID | 定义存在不等于此处可读；块参数从块开始可读，指令结果不支配同一指令。 |
| 跨块定义必须支配 use | `entry` 以 `bool` 分到 `yes/no`，只在 `yes` 定义 `%x:int`，两边汇入 `join`，`join` 直接 `return %x` | `no` 路径不经过定义。 |
| 边实参在发送点求值 | `entry` 向 `join(%p:int)` `goto join(%p)`，`%p` 是目标自己的参数 | 数量和类型都对，但目标参数不支配 `entry` 的终结点。 |
| 条件类型 | `go_if %i`，`%i:int`，其余 CFG 正确 | 必须精确 `bool`，不做真值转换。 |
| 返回形状及类型 | `void` 体 `return %i`；`-> int` 体 `return` 或 `return %f`（`float`） | `void` 只允许无值，非 `void` 必须给严格同型值。 |
| 必需结果与精确字面量类型 | `new LiteralBoolInsn<Hir>(null, true)`；`%r:StringName = literal_string "a"` | 必需结果须为 `HirDef`；`literal_int/bool/float/string/string_name/node_path` 分别只定义 `int/bool/float/String/StringName/NodePath`。 |
| 字符串类字面量载荷 | 结果为 `String` 的 `new LiteralStringInsn<>(r, null)` | string、string_name、node_path 的字符串不能为 Java `null`；不是在此处验证某个 NodePath 是否存在。 |
| `literal_null` / `literal_nil` | `%r:Variant = literal_null`；`%r:Object[Node] = literal_nil` | 前者只产 Object；后者只产 `Nil` 或 `Variant`。 |
| 行号标记 | `line_number 0` | 行号须正；另一个普通标记 `nop` 没有额外语义检查。 |
| `assert` 的条件与消息 | `assert %i`（`int`）；`assert %b %msg`（`bool, StringName`） | 条件须 `bool`，可缺消息，有则须 `String`。 |
| Object 守卫及空值查询 | `assert_object_live %v`（`Variant`）；`%r:int = object_is_null %n`（`Object[Node]`） | 两者的输入必须为 Object；`object_is_null` 还须定义 `bool`。守卫不证明存活。 |
| Variant 查询与写回谓词 | `%r:int = get_variant_type %i`（`int`）；`%r:int = variant_is_nil %v`（`Variant`）；`%r:bool = variant_type_requires_writeback %i`（`int`） | 三者输入都是 `Variant`；输出依次为 `int`、`bool`、`bool`。 |
| `get_class_name` | `%r:int = get_class_name %i`（`int` 输入） | 错在结果应是 `String`，不是源必须为 Object；此处没有额外的源类型门槛。 |
| `pack_variant` / `unpack_variant` | `%r:Variant = pack_variant %v` 或 `%r:Variant = unpack_variant %v`，`%v:Variant`；独立函数 `pack_variant` 读 `Object[bad-name]` | `pack` 的结果、`unpack` 的输入必须是 `Variant`，相对一侧须是支持的具体载荷，不能再是 `Variant`。后一例类型根只查非空白，但载荷谓词还查 Object 拼写。 |
| `post` 形状 | `new CallMethodInsn<Hir>(ret, null, "substr", receiver, args)`（默认 registry、`String` receiver、两个 `int`，`ret:String`）；或 `%post:int = variant_set_indexed %v %i %rhs`（`Variant,int,Variant`） | `call_method`、`dyn_call_method` 和四条 `variant_set*` 均必须有新 `post`，且与 receiver 精确同型。保留返回才有 `(ret, post)`；XML 多余结果由 codec 拒绝。 |
| 局部范围迭代器的读 | 先执行 `call_intrinsic "gdcc.for_range_iter.init"`（三个 `int`），再 `pack_variant %iter` | `FOR_RANGE_ITER` 只能作块参数或 intrinsic 结果；普通指令中只允许由 intrinsic 读取，也可同型经边传递，不能进函数签名或复合类型。 |

`assert_object_live` 不是其他指令的门槛：已合法的 Object `call_method`、`load_property`、`store_property`、`construct_signal`、`construct_callable` 没有守卫、守卫在前驱块、守卫读了不同 ID 或中间有其他指令，均不因此拒绝。显式守卫仍检查自己的 use 和 Object 输入，验证不会插入或移动它。

## 3. 类型图、类型字段及相容性

### `verify/HirTypeVerifier.java` / `verify/HirModuleTypeVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 图中的类型必需存在 | 在合法的 `GdCallableType` 上设 `returnType = null`，再作为签名参数；或用 `new GdArrayType(null)` | 缺复合类型成员，不是未知类。`Callable.arguments == null` 本身合法，表示未知参数列表。 |
| 类型图无环 | `c = new GdCallableType()`，再令 `c.arguments = List.of(new GdArrayType(c))` | Array/Dictionary、Packed、Callable、Signal 都遍历子图；只拒沿当前访问路径回到同一实例，共享子图不拒。 |
| `void` 的位置 | 将 `new GdArrayType(VOID)` 作为函数返回类型 | `void` 只可直接作函数或 Callable 返回，不可作签名参数、SSA 值或嵌套成员。 |
| 内部及不支持的类型形状 | SSA 参数给 `GdccCoroStateType.CORO_STATE`；或将 `GdccForRangeIterType.FOR_RANGE_ITER` 放进函数签名 | 无该位点的具名 HIR 合同。范围迭代器的局部例外按单例身份，不接受新建的同类实例。 |
| Object 名的域 | 独立函数签名用 `new GdObjectType(" ")`；模块属性用 `new GdObjectType("int")`；模块体的签名嵌套叶 `Object[Clash]` 被 facts 标为歧义 | 首例空白；模块另查 canonical Object 拼写、非 builtin 和歧义。`Object[RuntimeOnly]` 名字合法且 facts 未知时可声明。 |
| 向量维度 | 参数用 `new GdFloatVectorType(5)` | 只接纳标准 2、3、4 维。 |
| Packed 数值宽度 | 参数用 `new GdPackedNumericArrayType(PrimitiveSize.SIZE_16, INT)` | 只接纳 int 8/32/64、float 32/64，缺宽度同样拒。 |
| Packed 向量元素族 | 参数用 `new GdPackedVectorArrayType(new GdIntVectorType(2))` | 类型对象可建，但 HIR 只接纳 float 向量或 `Color`。 |
| 不直接嵌套 typed 容器 | `Array[Array[int]]` 或 `Dictionary[Array[int], int]` | Array 元素、Dictionary 键和值不能直接为 typed Array/Dictionary；bare 容器、Packed 或 Callable/Signal 内的合法签名不是该限制。`Dictionary[Variant, int]` 仍是 typed。 |
| 结构相等，而非显示名或赋值相容 | `goto` 传入的 Callable 的 `arguments == null`，目标参数是 `arguments = List.of()`，其余字段相同 | 结构比较区分 Callable 参数状态、次序、返回、`nativeCallable`，也比较 Signal 参数、Object 原名、向量/Packed 结构和容器成员。两个独立实例的 `int` 可以同型。 |

`HirModuleTypeVerifier.checkValueType/checkReturnType` 把同一类型规则用于属性、信号/函数参数、声明返回及指定的外部类型。`sameType`、`allowsObjectUpcast` 和 `isBindableInstanceName` 只返回判定，由调用方决定是否拒绝。例如 `new` 不是可绑定实例名，不等于模块不能含一个名为 `new` 的合法声明。

### `verify/HirTypeInstructionVerifier.java`：`object_cast` / `builtin_cast` / `is_instance_of`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 类型字段格式和歧义 | `is_instance_of "Array[bad-name]" %v`、`is_instance_of "Array[Array[int]]" %v`（`Variant`）；或 registry 同时有 builtin `Vector2` 和脚本类 `Vector2`，测试 `"Array[Vector2]"` | 目标只解析单个类型原子或一层 `Array[T]` / `Dictionary[K, V]`；外层不 trim、叶两侧可去普通空格，控字符、歧义、非法拼写、`void`/`null` 不能作为测试/转换目标。 |
| `object_cast` 只取 Object 类名 | `object_cast " Node " %v` 或 `object_cast "int" %v`（`Variant`，不接结果） | 不补名字，不把 builtin 或不合法名字当未知 Object。 |
| `object_cast` 输入及关系 | `object_cast "RuntimeOnly" %i`（`int`）；默认 registry 下 `object_cast "Resource" %n`（`Object[Node]`），即使不接结果 | 输入只接 Object、Variant、Nil；Object 双向关系均被已知信息排除时拒。 |
| `object_cast` 有结果时必须精确 | `%r:Object[Node] = object_cast "RuntimeOnly" %v`（`Variant`，无该类事实） | 结果应为 `Object[RuntimeOnly]`，不是任意父类或 `Variant`；不接结果合法。 |
| `builtin_cast` 的目标和转换路线 | `%r:Variant = builtin_cast "Variant" %i`（`int`）；`%r:Vector2 = builtin_cast "Vector2" %b`（`bool`） | 目标必须是运行时 builtin（非 Object、Variant、Nil）；bool 到 Vector2 没有允许的转换路线。 |
| `builtin_cast` 的源载荷 | 独立函数把 `Array[Object[bad-name]]` 用 `builtin_cast "Array"` 转为 bare Array | 本可走同族，但非 Variant 源还须可装箱；坏 Object 叶在这一步被拒。 |
| `builtin_cast` 跨族 vs 同族结果 | `builtin_cast "Array[int]"` 从 `Variant` 输到 `Array[float]`；`builtin_cast "Array"` 从 `Array[int]` 输到 `float` | 跨族要求结果精确为目标；同族允许不同型参但结果仍须本族。`Array[int] → "Array" → Array[float]` 或 plain Callable 改具体签名不因型参差异拒绝。 |
| `is_instance_of` 结果 | `%r:int = is_instance_of "Variant" %v`（`Variant`） | 结果须 `bool`。目标 `"Variant"` 合法，不在此处折成常量。 |
| `is_instance_of` 的 `Nil` 限制 | `%r:bool = is_instance_of "Nil" %v`（`Variant`），或目标改成 `"Dictionary[String, Nil]"` | Variant 输入没有 `Nil` 单型测试路线；typed 容器测试不能区分 Nil 叶和 Variant。 |
| `is_instance_of` 的 Object 源拼写 | 独立函数以 `Object[bad-name]` 为输入、以 `"Node"` 为目标并产 `bool` | Object 对 Object 的测试还校验源名；不是要求找到源类或完整继承链。 |

**有向 Object 相容性：** `allowsObjectUpcast(源, 目标, facts)` 先排除非法或歧义名字。若沿已知父边找到目标则通过；若源链中途缺事实、在查询步数界内无法完成，或目标没有父类事实，则接受声明关系但不当成已证距离。`findObjectUpcastDistance` 只返回已证距离，否则 `-1`；父链查询最多走 1,024 步，不是模块的全图继承验证。例：默认 registry 下 `Node2D → Node` 可证，`Resource → Node` 不相容；`Node → RuntimeOnly`（目标真正未知）可在允许的有向相容位置使用，不可据此排重载优先级。不允许该相容性的 SSA 边、入口和返回仍要求精确同型。单一非 Object 名称在 registry 中被占用，不等于 `isAmbiguousTypeName`；文本叶不会一律用名称占用结果排除符号 Object（真正要已知 owner 的路由另查）。

**`verify/HirCallValueCompatibility.java`** 不抛业务错误。调用、属性或静态访问方把 `false` 当不匹配：先按结构同型，相应槽可沿 Object 上转及同族 Array/Dictionary 成员递归；目标成员 `Variant` 是通配，顶层 `Variant` 不是隐式装箱目标。例如实参 `Dictionary[String, float]` 不满足 `Dictionary[Variant, int]`（值侧不匹配），而 `Array[int]` 可传给 bare Array。`isProvenCompatible` 不接受未证的 Object 上转，只供多候选筛选判断能否排名。

**`verify/HirVariantTypeSupport.java`** 只给出载荷/容器能力：`Variant` 直接传递、不是 pack/unpack 的具体载荷，`Nil` 可以是载荷；Object 叶检查名字形态，不查父链，容器查允许的 ABI 叶（裸容器/Packed 等可作叶），Packed 向量按结构映射标签。例：独立函数能表示 `Array[Object[bad-name]]` 这个类型根，但把它送进 `pack_variant` 会被调用方拒绝；同一位置的 `Array[Object[RuntimeOnly]]` 不因没 registry 事实而拒绝。该谓词不证明运行时值或 Callable/Signal 的实际签名。

## 4. 分指令族的准入检查

### `verify/HirOperatorVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 算子存在且元数对应 | `new UnaryOpInsn<>(r, GodotOperator.ADD, v)`，`v` 和 `r` 都是 `Variant`；算子为 `null` 也拒 | `ADD` 是二元；动态路线不绕过元数检查。 |
| 静态签名按原左右顺序 | 默认 registry 下 `IN(Array, int) → bool`（相反的 `IN(int, Array)` 有签名）；或 `NEGATE(Object[Node]) → Variant` | 无适用静态签名，不交换操作数，也不因结果是 `Variant` 而走动态。 |
| 静态结果及元数据 | 默认 registry 下 `ADD(int, int) → float`；合成 facts 把 `LESS(int, int)` 签名返回报成 `int`，或直接把 `ADD(int,int)` 的签名返回报成 `void` | 前者不等于 `int` 签名结果；原始类型比较必须公布 `bool`；元数据结果也先验类型图与值型再精确比对。`NOT(bool)` 直接要求 `bool`。 |
| Nil / 双 Object 的比较快捷分支 | `LESS(Object[Node], Object[Object]) → bool` | 非动态时，这两类比较只支持 `EQUAL/NOT_EQUAL` 并产 `bool`。 |
| 动态输入和结果载荷 | 在独立函数里，`ADD(Variant, Object[bad-name]) → Variant` 或 `NEGATE(Variant) → Object[bad-name]` | 二元另一侧和具体结果分别至少可装箱、解箱。合法的未知 Object 名、容器型参或带签名结果不因未知实际载荷拒绝。 |

一元输入为 `Variant`，或二元至少一侧为 `Variant`，即走动态分支；`NEGATE(Variant) → Variant` 或 `→ int` 不要求静态算子签名。

### `verify/HirConstructionVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| `construct_builtin` 的结果及输入 ABI | `%r:Object[Node] = construct_builtin`；另例用合法 `int` 结果、输入为独立函数的 `Array[Object[bad-name]]` | 必须是有 builtin 标签的结果（`Nil` 可以），Object/Variant 不可；所有容器实参先验可表示性。 |
| typed Array/Dictionary 与 Packed 的构造形状 | `construct_builtin` 产 `Array[int]` 却接一个 bare Dictionary；产 `PackedInt32Array` 却接 `PackedFloat64Array` | typed 容器只准零参或一同类容器；Packed 只准零参、一 Array 或一精确同型 Packed，且 Packed 仍查签名。 |
| 精确、唯一的 builtin 签名 | 默认 registry 下 `Vector3` 构造传 `(float, float, int)`；合成 facts 对零参 `Vector3` 给两条空签名 | 不做数值提升；没有唯一精确签名就拒，除非符合指定的平铺 `float` shim（如 `Transform2D` 六个 `float`）。坏签名如 `null` 或参数类型图非法也拒。bare Array/Dictionary 形参可接 ABI 支持的同族。 |
| builtin Callable/Signal 拷贝 | 默认 registry 下从 `Callable[(int) → bool]` 拷贝却定义 `Callable[(int) → int]` | 同族拷贝按引擎签名承接，但结果必须保留源的完整签名。普通 `(Object, StringName)` builtin 构造匹配的是该备用签名，不逐个核验真实成员绑定。 |
| `construct_array` 与 `construct_dictionary` 的结果族 | `new ConstructArrayInsn<>(rDict, null)`，`rDict` 为 bare Dictionary；或 `ConstructDictionaryInsn` 产 Packed | 前者只接 Array/Packed，后者只接 Dictionary。 |
| 空构造的 hint | `new ConstructArrayInsn<>(rIntArray, null)`；`ConstructDictionaryInsn` 的结果为 `Dictionary[String, int]`，hints 是 `"String", null`；给 `PackedInt32Array` 的 `construct_array` 传 `"int"` | 缺省是 `Variant`，不给结果反推；非空 hint 是 exact 类型叶、逐侧精确对比。Packed 不许 hint，改查零参 builtin 签名。 |
| 新容器的 ABI 与 Nil | `construct_builtin` 零参，结果 `Dictionary[String, Nil]` | 类型根可表示，但新建 typed 容器的编码分不清 Nil 与 Variant。`construct_array/dictionary` 和容器字面量同样检查新容器。 |
| 容器字面量形状 | `construct_container_literal` 产 `Dictionary[String, int]` 却只给一个 `String` key；另例产 `PackedInt32Array` | 字典按 key/value 交替，须偶数；该指令只产 Array/Dictionary。 |
| 容器字面量各槽 | `construct_container_literal` 产 `Array[int]`，元素 `%f:float`；或产 bare Array，元素为独立函数的 `Object[bad-name]` | typed 每槽精确同型，bare 的值须为 Variant 或可装箱。 |
| `construct_object` 的目标 | `"int"`、`" Node "`，或默认 registry 下 `"Input"`；另例 facts 给 `AbstractHirClass` 标为抽象 | 目标必须能读作无歧义 canonical Object 名；有类声明才核对 `isAbstract` / `isConstructible`，不能用未知目标冒充已知可构造。 |
| `construct_object` 的结果 | 默认 registry 下 `%r:Object[Sprite2D] = construct_object "Node2D"`，或 `%r:int = construct_object "RuntimeOnly"` | 结果须为 Object，且方向为实际构造类到结果的父类型，不可已知下转或无关类型。`"Sprite2D"` 产 `Object[Node2D]` 可过；实际类 `"RuntimeOnly"` 未知时也可保留原目标和合法的 Object 结果。 |

### `verify/HirCallVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 全局名称和调用路线 | `call_global "godot_absf"`（`float`）；`call_global "gdcc_variant_requires_writeback"`（`Variant`）；`call_global "load"`（`String`） | 禁 `godot_` 和旧写回 helper；语法合法的 synthetic utility 也必须有直达路线，`load` 没有。 |
| 外部 utility 签名与 hash | `call_global "absf"`，`float → float`，但用空 facts 或只提供 `UtilityTarget(signature, 0)` | 需要精确扩展声明和有效无符号 32 位非零 hash；还要验签名。 |
| `range` 特例 | `call_global "range"` 给四个 `Variant`、结果为 bare Array | synthetic `range` 仅收一至三个 `Variant`。 |
| 已物化固定实参、显式变参 | 默认 registry 下 `String.substr` 只给一个 `int`，即使声明另一个有默认值；`call_global "print"` 给 `Variant, int` | 当前直接调用检查全部 `fixedTypes`，不按 `requiredFixedCount` 补默认；允许的额外实参也必须为 `Variant`。 |
| 普通实例/静态的起点及角色 | `call_method "late_method"` 的 receiver 为未知 `Object[RuntimeOnly]`（有同型 `post`）；默认 registry 下 `call_static_method` 从 `"Node"` 找 `"get_name"` | 普通实例需已知 Object/builtin；静态也须解析 owner、只查询静态组。不存在可用候选就拒，不降级为动态。具体 builtin receiver 不必重解文本 owner，例如同名脚本类撞 `Array` 时普通实例 `Array.size` 仍可走 builtin，文本静态 owner `"Array"` 则歧义。 |
| 直接候选的 owner 和 ABI | 以 `Node2D.get_name` 为例，合成 facts 只给 `Node` 的 engine 候选但 `ownerDistance = -1`、`methodHash = 0` 或 `hasDirectCallAbi = false`；外部 GDCC 的协程候选也不适用 | 检查所属域、距离和直接 ABI，过滤协程。builtin/engine 需非零 method hash；builtin 还需距离为 0 且元数据 owner 与 receiver 族一致。不是重新证明 facts 的整条父链。 |
| 变参 ABI 限制 | 唯一 GDCC 方法候选声明 `isVararg=true`，调用恰好给完固定参数；或者合成 `call_global` utility 的变参签名含 `PackedInt32Array` 固定参数 | GDCC 直调不支持变参路线；utility/builtin 变参拒 Packed 参数/返回（builtin 实例还查 receiver），不能推广到 engine 的同一条限制。 |
| 签名类型和直接槽 ABI | 合成 `findStaticMethodCandidates("JSON", "f")` 返回一个 hash 非零的 engine 直调声明，返回 `Array[Array[int]]`，调用端丢弃返回 | 仍验声明类型，即使不接结果，本例先在类型图拒。通过类型图后，直接容器参数/返回还查 typed 容器 ABI，不为 bare 形参所承载的实际叶或 Callable 的子签名另做传参 ABI。 |
| 唯一候选与排名 | 合成两个同优先级的 `Node.get_name()` 候选，一个返回 `StringName`、一个返回 `String`；或给 `f(Node)` / `f(Node2D)` 传未知 `Object[RuntimeOnly]` | 类型合适的候选先比近 owner、非变参、特异度；不按结果消歧，也不靠未知相容关系排名。两个相容候选中只要有一个靠未证关系才适用，就不进入排名。 |
| 返回接收方向及 void | 默认 registry 下 `Node.queue_free` 保留一个 `bool ret`（`post:Object[Node]` 正确）；`Node.get_name` 保留 `String ret` | 不可接收 `void`，其他返回按声明类型到结果类型单向相容。不接 `ret` 合法。 |
| `dyn_call_method` 的名称和 receiver | `new DynCallMethodInsn(null, post, "late_method", receiver, List.of())`，`receiver` 和 `post` 均为 `String`；另例两者为 `Variant` 但名字是 `" late_method"` | 名字仍须合法标识符，receiver 只接 Variant/Object。除此之外不查询候选、不证明 `ObjectLate` 回退、不按形参核对实参，不额外检查 `ret` 物化路线；通用 SSA、类型根和 `post` 检查仍生效。 |
| `call_intrinsic` 的封闭签名表 | `call_intrinsic "missing_intrinsic"`；`"c_int_to_float"` 给两个 `int` 或定义 `int`；`"gdcc.for_range_iter.next"` 给 `int` | 只接受四个数值转换（int→float、2/3/4 维 int 向量→同维 float 向量），以及 `gdcc.for_range_iter.init(int,int,int) → iter` / `next(iter) → iter`，参数数量、顺序及结果逐项精确。 |

`isBuiltinConst` 不决定普通 `call_method` 是否准入，例如默认 registry 的 `PackedInt32Array.set(int,int)` 走普通调用。直接调用也不拿 `isBindable` 当条件：非抽象的 hidden GDCC 声明仍可直调；对抽象 GDCC 候选，只有抽象类上的可见实例声明可提供虚调用路线，抽象静态候选不可用。

### `verify/HirBindingInstructionVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| `construct_signal` 入口和声明 owner | `ConstructSignalInsn` 在 `Variant` receiver 上绑 `"ready"`；或合成 facts 指向一个没有 Object 声明的 signal owner | receiver 和实际声明 owner 都要有已知 Object 类，名称须合法且信号须查到。 |
| Signal 准确签名 | 默认 registry 下 `Node2D` 上绑继承来的 `"child_entered_tree"`，结果 `new GdSignalType()` | 真实签名有一个 `Node` 参数；验声明图后精确比对，空表不是未知签名。 |
| `construct_callable` 的接收者及唯一近目标 | `Variant` receiver 绑 `"set_name"`；或合成 facts 给同一 `Node` 距离 0 的两个 `"set_name"` 候选 | 需要已知 Object 或支持的 builtin。宣告 owner/距离不符也拒；等距多个不看结果消歧。 |
| 选中声明可绑定 | 同一个已知 GDCC 类的最近 `run()` 声明为 hidden（候选 `isBindable=false`）；协程同样不行 | 不绑最近的不可绑定声明，不往较远 owner 回退。 |
| 绑定结果是 plain 或精确签名 | 默认 registry 上绑定 `Node.set_name` 却声明 `Callable[() → void]`；绑定变参 utility `print` 却声明精确参数的 Callable | `set_name` 有 `StringName` 参数；变参只收 plain Callable（参数未知、返回 Variant、`nativeCallable=false`）。即使只接 plain，也先验目标声明的类型图。 |
| standalone utility | `ConstructStandaloneCallableInsn(r, UTILITY, "", "is_instance_of")`，用默认 registry | standalone 需要真实扩展 utility 和有效 hash，不收 synthetic。owner 必须为空；Java record 已前置拒绝非空白 owner（纯空白会规范化为 `""`），XML 则拒非空串，勿归给 freeze。 |
| standalone static | 默认 registry 下用 `STATIC_GDCC` 绑 `FileAccess.open`；或 `STATIC_ENGINE` 去绑 gdcc 声明 | `static_gdcc` 要求起点和实际声明都为 GDCC；`static_engine` 要求实际声明为 engine，起点可以是其 GDCC 子类。未知起点不行。 |

### `verify/HirIndexAccessVerifier.java`

以下的 `get*` 是四条 `variant_get*` 指令，`set*` 是四条 `variant_set*`；setter 的新 `post` 另由函数 verifier 检查。

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 通用寻址操作数 | `variant_get` 对 bare Dictionary 以 `Object[bad-name]` 作 key（独立函数）；`variant_set_keyed` 写入同样不能装箱的 RHS | 通用/keyed 的 key、receiver 和写入值必须能由 Variant API 承载；`Variant` 本身可直传。 |
| 专用寻址操作数 | `variant_get_named` 用 `String` 当 name；`variant_set_indexed` 用 `Variant` 当 index，receiver 也是 `Variant` | 专用 named 只接 `StringName`、indexed 只接 `int`，不因 receiver 动态而放宽。 |
| Object / Variant 路线 | `variant_get_indexed` 或 `variant_set_indexed`，receiver `Object[Node]`、index `int` | Object 接 generic/keyed/named，不接专用 indexed；静态 `Variant` receiver 四条路线都可保留。 |
| typed Dictionary 的 key | `variant_get_keyed` 从 `Dictionary[String,int]` 用 `StringName` 读；`variant_get` 从 `Dictionary[Variant,int]` 用 `StringName` 读 | typed 字典通常要求 key 精确同型。named/indexed 给 `Variant` 键的字典可用固定寻址构成 key；setter 另外允许 `Variant` key，不能反推 getter 也放宽。 |
| builtin 读取确有寻址证据 | 用空 facts `variant_get_named` 读 bare Array 上的 `StringName`；`variant_get_keyed` 从 `Vector2` 读（任意可装箱 key） | builtin 仅可走已支持 indexed/named 或 generic 中能落到这些路线的 key；Array/Packed 的数值索引可由结构提供元素型，其他路线依赖元数据。 |
| 确知读取型或方法载体 | `%r:float = variant_get_indexed %arr %i`，`%arr:Array[int]`、`%i:int`；默认 registry 下 `%r:int = variant_get_named %s %name`，`String,StringName` | 已知元素/共同组件类型要求精确，另允许 `Variant`；只有方法的 named 读取只能产 Callable 或 Variant，不核对运行时方法名或签名。 |
| 动态读取具体结果 | 在独立函数以 `Variant` 作 receiver，`variant_get_indexed` 用 `int`，结果 `Object[bad-name]` | 未知读取型允许显式结果，但具体结果仍要有载荷路线，并过带 facts 的类型检查。 |
| 序列的 setter 寻址 | `variant_set` 写 `Array[int]` 却用 `float` key；`variant_set_keyed` 写 `PackedInt32Array` 用 `int` key | Array/Packed/String 只走 indexed 或数值/动态 key 的 generic；typed Array 已知的 generic key 只接 `int`，`Variant` key 可保留。 |
| 值语义写入的寻址限度 | `variant_set_named` 写 `String`（name `StringName`、RHS `String`）；`variant_set_indexed` 写 `StringName`（index `int`、RHS `String`） | `String` 不是 named 写目标，`StringName` 不在写入 receiver 分支。向量可用 named/indexed 或对应的 generic 地址，不支持专用 keyed。 |
| 已知写入槽的 RHS | `variant_set_named` 写 `Vector2` 的组件，name 为 `StringName`、RHS 为 `int`；`variant_set_indexed` 写 `String` 却给 `StringName` | 已知槽要求精确型（前例 `float`、后例 `String`）；`Variant` RHS 可留给运行期。typed Dictionary 的值侧若声明 `Variant`，具体 RHS 仍须先物化为 Variant。 |

未验证实际 key、组件名、下标边界、写入是否成功或写回/别名行为。混合或不齐的 named facts 若仍能证明有路线，只放宽到动态结果；不等于没有证据也准入。

### `verify/HirPropertyAccessVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 名称、receiver 与声明域 | 默认 registry 下 `load_property "position"` 从 `Object[Node]` 读；或 `load_property " name"`；`store_property "x"` 写 `Vector2` | 精确合法成员名和可证目标。读走已知 builtin 组件或已知 Object 的 engine 声明；写只走 Object/engine。GDCC accessor/backing field 不因此准入，局部同名声明可阻断 engine 查找。 |
| 方向与访问器存在 | 向默认 registry 的 `Node.multiplayer` 写 `MultiplayerAPI`；或可读 `EngineOwner.payload:int` 的 `PropertyTarget` 不带 getter（也可给 `methodHash=0`） | 不可写或未证明本方向可用；读取和写入独立。builtin 组件读不要求 Object getter。 |
| 访问器 owner、固定形状及索引 | 合成 facts：`EngineChild.payload:int` 的 getter 由 `EngineParent` 声明；另例 owner 正确、固定 index `0`，getter 却无参数，或第一项为 `float` | 属性与访问器须同 declaring owner；不接受 vararg，须有正确的固定参数，metadata 提供的 index 必须占 `int` 槽，不是另一个 SSA use。 |
| 属性与访问器声明类型有效 | 合成 `PropertyTarget` 声明 `payload:Array[Array[int]]`，指令结果为合法的 bare Array | 即使结果自身合法，属性声明与相应用途的访问器值类型仍需过类型图和容器 ABI。 |
| getter 返回和 load 结果方向 | 合成 `payload:int` 的 getter 返回 `String`；或默认 registry 的 `Node.owner`（`Node`）读成 `Node2D` | 先核 getter 返回到属性声明，再核声明到 load 结果；都是有向相容，不能缩窄已知 Object 类型。 |
| setter 返回、ABI 形参和 store RHS | 合成 `payload:Object[Node]` 的 setter 返回 `int`、形参为 `Object[Node]`；另例返回 `void`，形参却为 `Object[Object]`（RHS 都是 `Object[Node]`）；或默认 registry 下给 `Node.name`（`StringName`）写 `String` | setter 必须 `void`；Object 属性类型与 setter 值形参必须精确同型，不因可上转就通融。其他属性用相容判定；写入值须已符合属性类型。 |
| `with_property` 的范围 | `with_property "x"` 用 `Variant` receiver（即使载荷为 `Vector2`）；或以 `Vector2` 为 receiver 但 facts 明示同名冲突；默认 registry 下更新 `Vector2` 不存在的 `"z"` | 只接非 Variant、非 Object、非容器、非 Nil 的非歧义具体 builtin 值。还要有精确成员声明，不要求可写标志、getter 或 setter。 |
| `with_property` 的结果和 RHS | 默认 registry 下 `Vector2.x` 用 `int` RHS，结果是 `Vector2`；或 RHS `float`、结果 `Vector3` | RHS 按成员声明走相容规则（这里要求 `float`）；结果由函数 verifier 强制与 receiver 精确同型，不是写回旧 ID。 |

### `verify/HirStaticAccessVerifier.java`

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| owner / member 拼写与实际目标 | `load_static " Node" "NOTIFICATION_ENTER_TREE"`；或合成 facts 查 `Child.count` 却返回 `startOwner="Base"` | 除特殊 `@GlobalScope`，owner 须是无歧义 canonical 名段；成员亦须精确，返回的目标必须保留原查询起点。 |
| 目标种类与 owner/类型相符 | 合成 facts 把 `@GlobalScope.Engine` 报为 `SINGLETON` 但类型为 `int` | singleton 须为全局直接的已知 engine Object；全局整数/枚举和各类枚举项须为 `int`。builtin 路线须直接；engine 常量/枚举的起点与声明均为 engine；GDCC 字段的两端均为 GDCC。 |
| 静态存储的类型与物化 | 合成 facts 把已知 GDCC 类的 `stamp` 报成 `GDCC_FIELD`、类型 `Nil`；或默认 registry 下把 `Vector3.BACK` 读成 `Variant` | GDCC 字段不能用 Nil 拷贝，声明容器也要支持 ABI。builtin 常量结果必须精确同型，其他 load 路线按声明到结果相容。 |
| 写目标与写入值 | `store_static "Error" "OK" %i`（`int`，默认 registry）；或 `store_static "Owner" "count" %v`，已知 `int` 静态字段却给 `Variant` | 只有可写 GDCC 静态字段可写；也不在这里补转换。 |

## 5. 模块发布和链接的拒绝点

### `HirModuleBuilder.java` / `HirModule.java`：体来源、生命周期及签名

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 作者键唯一且有对应声明 | 两次 `defineBody("Owner", "run", …)`；或只给 `Owner.missing` 提供作者，`Owner` 没有此函数 | 重复体作者或未绑定作者，不能静默取其一或丢弃。 |
| 抽象声明无体，具体声明恰有一个来源 | 抽象 `run` 有作者；具体 `run` 既有已冻结 `body` 又给 `defineBody`，或两者皆无 | 在链接前拒绝；空操作体也需要合法入口和 terminator。 |
| 调用方体已冻结且独占 | 将未冻结的 `HirFunction.create("run", …)` 放入声明；或让 `A.run` 和 `B.run`（两个静态同签名声明）共用同一冻结对象 | 不自动冻结调用方体；也不能把同一 CFG 对象绑定给两个声明。 |
| 受检读取重入与 pin | `module.readValidated(facts, m -> m.readValidated(facts, …))`，或在回调中对已 pin 的体 `thaw()` / `freeze()` | 同一模块不能递归受检读取；体 pin 期间不能解冻/再次冻结或被另一个发布过程 pin。 |
| builder 与作者的编辑窗口 | `defineBody` 的回调调用同一模块 builder 的 `addClass`；或保存回调的 `BodyEditor` 并在返回后 `allocateBlock()` | `finish` 进行中不能重入同一个 builder；编辑器也只在作者回调期间有效。 |
| 自建体和来料体用同一 facts | 独立冻结体用空 facts 允许 `%b:bool = is_instance_of "Clash" %v`（Variant）；用声明了同名冲突的外部 facts 发布该体 | 不沿用普通 `freeze` 的旧结论，模块复验在指令目标处拒绝。自建体作者若传外域 ID，编辑异常也会带成员位置报错。 |
| `HirModuleLinker.checkBodySignature` | 静态 `Owner.run(int) → void` 绑定已独立验证的 `run(float) → void`；或绑定同签名但名字 `other` 的体 | 声明与体名、签名参数数目、逐项参数类型和返回必须精确相同。 |

### `HirModuleInstructionFacts.java#create`：这里会直接拒绝

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 局部类身份有效、唯一、不占编译器保留域 | `HirClass` 的名称给 `null`、`"Bad-Name"`，或两次声明 `"Owner"`；另例 `_gdcc_coro_state_Owner__coro__run` | 拒缺名、非法名、重复或 `compiler::` / 协程内部保留类名。合法 `"Outer__sub__Inner"` 不因嵌套名而拒。 |
| 不能占 builtin 或外部名字 | 声明 `class Vector2 extends Node`；或用默认 registry 再声明 `class Node extends Object` | 前者撞严格类型名，后者的外部占用查询返回 `OCCUPIED`（也可撞外部 GDCC 或已加载的全局 enum）。 |
| `UNKNOWN` 不是可用 | `Owner extends Node`，facts 能找到 `Node`，但 `exactCanonicalNameStatus("Owner") == UNKNOWN` | 只有 `AVAILABLE` 可声明；这与能在类型位点引用未知 `Object[Owner]` 不矛盾。 |

### `HirModuleLinker.java`：声明和 helper

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 模块名 | `new HirModuleBuilder(" ").finish(facts)` | 模块名不能为空白。 |
| 声明与引用符号 | `new HirSignal("time changed", List.of(), List.of())`，另例 `new HirAnnotation("a\0b", "")` | 成员、参数、注解 key 和引用符号不能为空，不能有空白或无效 XML 字符。普通成员符号不一律套用类名的 canonical 标识符规则。 |
| 直接父类 | `Owner extends int` 或 `Owner extends MissingParent`（类名未占用，默认 registry） | 父类名须合法、非保留，且该**直接**名字须查到 engine/GDCC Object 声明；不把别名或未声明的 Object 名当父类。后写的局部类可通过。 |
| 名称唯一范围 | `Owner` 有两个同名 `"run"` 函数；或一个 signal 有两个同名参数，或同一实体重复标注 `"tag"` | 同 owner 同类别、同签名内部、同实体的注解 key 分别判重，不引入函数重载。 |
| 注解值 | `new HirAnnotation("tag", null)` | 值不能缺失，但可为空串。 |
| 声明位点的类型 | `new HirProperty("payload", new GdArrayType(new GdArrayType(INT)), false, List.of(), null, null, null)` | 链接应用模块类型验证器；属性/信号参数/函数参数是值，返回才可直接 `void`，无体也要验。 |
| 抽象声明自身的形状 | 抽象类上声明抽象静态 `run`（无体）；或具体类上直接声明无体抽象实例方法 | 抽象函数必须非静态、无体且属于抽象类。这不同于判断具体子类是否完成继承来的抽象实现。 |
| 实例 receiver | `Owner extends Node` 的实例 `run` 以 `Object[Node]` 而非 `Object[Owner]` 为第 0 项，或给合法 receiver 设 `default_value_func` | 必须有与 owner 精确同型的第一个参数、且无默认值；不要求它叫 `self`。 |
| 默认参数连续后缀 | 具体静态 `run(a:int=makeA, b:int)`（具备合法 `makeA`），即使 `isVararg=true` | 一旦有默认 helper，后续每个固定参数都须有默认 helper；不把末项猜成 rest。 |
| helper 的声明位置和通用形状 | `Owner.count.init_func="makeCount"` 只在父类声明；或同 owner 的 `makeCount` 自己为 vararg/有默认参数 | 不继承查 helper；目标必须具体、有体来源、非 vararg 且无默认。 |
| `init_func` 的角色和类型 | 静态 `count:int` 绑定 hidden 实例 `makeCount(self:Owner) → int`；另例同静态性、零参却返回 `float` | 初始化 helper 必须 hidden，同静态性，只含必要的 receiver，返回精确属性型。 |
| `default_value_func` 的角色和类型 | 静态 `run` 的 `count:int` 绑定 hidden 实例 `makeCount(self:Owner) → int`；或绑定 hidden 静态零参 `makeCount() → float` | 静态 owner 函数只可用 hidden 零参静态 helper；实例函数也可用 hidden receiver-only helper，返回精确参数型。 |
| 属性访问器的角色和类型 | 静态 `count` 声明 `getter_func`；实例 `count:int` 的 getter hidden，或 setter 是 `writeCount(self:Owner,n:float) → void` | 静态属性不能链接访问器。实例 getter/setter 必须是可绑定非 hidden 的普通实例方法（不含 `_init` / `new`），参数为 receiver / receiver 加同型值，返回为属性型 / `void`。 |

**不主动验继承实现：** `Owner extends KnownParent` 可发布，即使已知直接父类的再上一层未知；发布不为继承正确性遍历父链，也不主动查 `findAbstractInstanceContracts`。例如抽象基类声明 `run() → int`，结构合法的具体子类没声明 `run`，或者声明了有合法体的 `run() → float`，均不因此拒绝。验证具体成员指令时仍可因没有足够证据而拒；这不是抽象实现发布门槛。

## 6. facts、只读视图和诊断辅助不是额外门槛

除上文模块事实 `create` 明确抛错外，以下是数据入口或查询。表中是**查询结果及可能的消费方**，不是各类独立地拒绝模块。

| 文件 | 职责和典型边界 |
| --- | --- |
| `HirInstructionFacts.java` / `verify/HirInstructionFactsFactory.java` | 接口与工厂；借用已加载 registry，不写入。`empty().findObjectClass("Node")` 是 `null`，不代表 `Node` 名歧义。`CallSignature(fixedTypes=[int], requiredFixedCount=2, …)` 的构造会早拒，那是 facts record 自身形状，不是 HIR 函数准入。 |
| `verify/ClassRegistryHirInstructionFacts.java` | 实现 exact 占用、歧义、直接父类、静态有序算子查询并分派其他查询。空 registry 对普通名字给 `UNKNOWN`；同时有 engine 与 GDCC `Node` 时，`findObjectSuperclass("Node")` 不给一个猜测的父类。静态算子元数据无唯一可用的结果时返回 `null`，由算子 verifier 决定。 |
| `verify/RegistryHirTypeFacts.java` | 读 exact Object 定义、构造标志、Signal 及外部签名的类型/enum。`SignalInfo` 参数元数据缺失或重复声明同名信号时不给 `SignalTarget`，不是让结果签名反推。外部 `"enum::Missing"` 不凭显示名擦成 `int`；合法未知 Object 叶可以保留。普通 Object 成员遍历可返回已读的前缀，不把它当完整链。 |
| `verify/RegistryHirMethodFacts.java` | 只取相应实例/静态候选（不取 `_init` / `new`），标记 ABI、可绑定性、协程及实际 owner。外部 `CallWorker.compute` 即使去掉 lambda 标志，残留 capture 仍使它无普通调用 ABI。已知 `KnownParent.visit` 可在父链随后缺事实时返回；`findCompleteInstanceMethodCandidates` 则返回 `null`（不完整）。匹配的外部 GDCC 签名坏了（如返回 `Array[Array[int]]`）可使整组普通候选为 `[]`，而不是只丢坏重载。 |
| `verify/RegistryHirAbstractMethodFacts.java` | 仅供显式查询抽象契约和最近声明；完整父链或方法表缺失时返回 `null`，例如 `KnownParent` 的下一祖先未注册。不会在模块发布时主动查它或补实现。 |
| `verify/RegistryHirConstructorFacts.java` | 提供固定签名、不挑重载。比如 `Vector3` 元数据重复 constructor index 或参数类型和原 ABI 名不一致，查询返回 `[]`；后续才由构造 verifier 决定有无其他路线。空签名表不同于其中有一条零参签名。 |
| `verify/RegistryHirUtilityFacts.java` | 读真实 utility、默认值后缀、参数和返回类型，以及无符号 hash；例如合成 `ExtensionUtilityFunction` 把默认参数放到必需参数前，返回 `null` 而不是补参数。hash 是否可用于调用/绑定由各 verifier 查。 |
| `verify/RegistryHirBuiltinAccessFacts.java` | 独立读 indexed 元素和 named 证据；如仅有 `x/y:float` 及已知空方法表可证明共同组件类型，有坏成员或未知方法表则不会声称同样精确；若还证明了某条 named 路线，可给 `MIXED_OR_UNKNOWN`，否则不给事实。无有效 indexed 元数据不妨碍另一个 named 查询。 |
| `verify/RegistryHirPropertyFacts.java` | 读最近组件或 engine 属性、两方向真实访问器，不用结果类型猜重载。比如 `payload:int` 的 getter hash 为 0，仍可返回 property 和合法 setter，getter 单独为 `null`；遇到更近的 GDCC 同名属性不回落。若旧 resolver 无法表达 setter 的未知 Object 形参，可重读唯一真实声明，但不能借此猜重载；坏 union hint 或不合的类型/签名也不给相应证据。 |
| `verify/RegistryHirStaticFacts.java` | 区分 singleton、常量/枚举及真正 GDCC 静态字段。比如 `Vector3.BACK` 声明为 `Vector3` 但初始化串含非数值的分量，不证明 builtin 常量路线；重复成员或坏元数据也不猜另一个赢家。近处静态声明遮断远处目标，同名实例字段不遮断。 |
| `HirModuleInstructionFacts.java` 的查询部分 | 合成本模块与真实外部声明，局部实例方法只略过首项 receiver 一次、静态不略过。局部同名属性（不论静态性）遮断外部实例属性但不提供 GDCC accessor；静态字段查询则只认最近的同名静态字段。外部静态 GDCC 字段先用外部 facts 验类型：`Array[Array[int]]` 查不到路线，合法未知叶 `Object[RuntimeOnly]` 不因未知而丢失。局部查询遇局部父链回环时不给结果；这是查询防护，不是提前扫继承图。 |
| `verify/HirVerificationView.java` / `HirInstructionReads.java` | 前者只暴露块、签名和注册 ID 的只读输入；后者枚举普通 use（如 `binary_op` 先左后右，`assert` 不枚举缺省消息）。访客负责查身份、定义及支配。直接传 `ReturnInsn` 给 `forEachRead` 是误用 helper，会抛 `IllegalArgumentException`，不是独立发布检查。 |
| `verify/HirTypeDescription.java` | 只渲染已验类型图，例如把重复引用显示成 `#n=` / `#n`，并区分 Callable 的 `unknown` 与 `[]`；诊断不新增拒绝条件。 |

## 7. 两个相邻但独立的边界

**`HirInferredTypeMetadata.java`（可选侧车）** 不参加普通冻结、发布或 XML。`collect` / `attach` 用模块的受检读取窗口，另外判断：

| 检查 | 典型反例 | 拒因 |
| --- | --- | --- |
| 位点和候选存在 | 对 `Site.Value("Owner", "run", id)` 提交时，`id` 只有分配、从未定义；或对合法属性 `Site.Property("Owner", "payload")` 提交空列表 | 位点须是准确的本地声明、签名下标或已定义 SSA ID（包括各个多结果）；空集不代表未知。`Snapshot.find` 对**合法但未注记**位点才返回 `null`。 |
| 候选形状、相容性和重复 | `Variant` 属性提交 `[Variant]`；`int` 属性提交 `[float]`；或提交两个独立的 `new GdIntType()` | 候选要有合法值型，Variant 只收具体型；其他同型或 Object 有向相容，不做容器协变/数值转换，按结构判重。已验证声明的同一类型对象可直接复用（含局部范围迭代器）；不调用 ABI 载荷谓词。 |
| 生命周期 | 在 `collect` 回调结束后调用其 `Collector.put`；同批次第二次 `attach`；在任意模块体 `thaw()` 并重冻后查旧 `Snapshot.find`；显式 `invalidate()` 后再查 | 分别是收集器已关闭、批次已用、函数代际已过期、快照已失效；重用相同 SSA ID 不恢复侧车。facts/借用类型内部变化不是自动检测项。 |

**`codec/HirXmlCodec.java`**：`read` 先读 XML 声明和结构，通过 `HirModuleBuilder.finish(facts)` 受检发布；指令行由 `HirXmlBodyReader` 在作者回调内解码，不是 verifier 自己解析。例如在合法函数的 `<instructions>` 内把 `nop;` 改成 `$x = nop;`（`$x` 有变量声明）是 codec 的结果形状拒绝；`assign`、`call_super_method` 等 LIR-only 或未知 opcode 也进不了 HIR 指令层。反过来，手写 `src/test/resources/hir/reader/section-6-6.xml` 的 `$r = object_cast "RuntimeOnly" $value;`（`$value:Variant`、`$r:Object[RuntimeOnly]`）能进入 verifier；只改目标为 `"OtherClass"` 会因 SSA 结果与目标不同而拒，缺类事实不是拒因。`write` 先经 `readValidated` 并完整编码，再交付给调用方流；XML 自己的拼写、布局或编码拒绝不算函数或模块 verifier 规则。

核对方法：沿当前源码分支及 Java record 构造器追踪拒绝点，并对照 `src/test/java/gd/script/gdcc/hir/` 的 `HirFunctionValidationTest`、`HirInstructionAdmissionTest`、各 `*AdmissionCases`、`HirModuleValidationTest` 的各类用例、`HirRegistryInstructionFactsTest`、`HirInferredTypeMetadataTest` 和手写 XML。此清单为静态核对，未运行 Gradle 或 native；准入不证明运行时载荷、成功分派、真实对象存活、抽象实现完备或后端能回降。
