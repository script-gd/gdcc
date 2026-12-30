# LOAD_PROPERTY / STORE_PROPERTY 实现说明

`load_property` / `store_property` 按名称读写实例属性。**字段在哪个类、实际调用哪个方法、引擎按什么名字注册**是三个不同的问题。字段和访问器签名属于属性声明类；实际执行的方法由接收者和覆盖关系决定；引擎注册可能另用适配函数。

相关合同：[Low IR](../../gdcc_low_ir.md)、[HIR 共享指令](hir_shared_instruction_implementation.md)、[方法调用](call_method_implementation.md)、[CBodyBuilder](cbodybuilder_implementation.md)、[对象布局](explicit_c_inheritance_layout_contract.md)、[所有权](../../gdcc_ownership_lifecycle_spec.md)。静态属性见 [load_static / store_static](load_static_implementation.md)。

## 1. 先解析属性，再选择行为

`LoadPropertyInsnGen` / `StorePropertyInsnGen` 检查变量、目标槽和类型，调用 `BackendPropertyAccessResolver.resolveInstanceOwner`。对象属性由 `ScopePropertyResolver` 沿继承链取最近声明。分支看**属性声明类**，不是接收者静态类型。已知类上找不到属性、继承环、继承链中途缺少元数据或不支持的 owner 都是编译错误，不回退到动态查找。

| 解析结果 | 普通读写 | 末尾带 `"raw"` |
| --- | --- | --- |
| GDCC 实例属性 | 调用真实 getter / setter（含合成的默认端） | 直接读写声明类字段 |
| 引擎属性，包括 GDCC 类继承的引擎属性 | 按引擎方法元数据调用，索引属性传入固定索引 | 拒绝 |
| 内建类型成员 | 使用对应内建 getter / setter | 拒绝 |
| 接收者是元数据未知的对象 | `godot_Object_get` 后拆箱，或装箱后 `godot_Object_set` | 拒绝 |

内建和引擎属性仍校验 `isReadable()` / `isWritable()`；引擎 API 缺省这两个字段时按 `true` 处理。已知属性按 `checkAssignable(propertyType, resultType)` 校验读、按 `checkAssignable(valueType, propertyType)` 校验写。访问器本身的类型转换是另一段边界，不能反过来放宽指令的类型检查。

## 2. 显式访问存储

```text
$n = load_property "hp" $self "raw"
store_property "hp" $self $v "raw"
```

`"raw"` 是可省略、带引号、区分大小写的最后一个操作数。这里只允许 GDCC 实例属性，静态属性没有实例字段，必须用静态指令。前端按每一层、每一方向单独决定是否带标记：同方向访问器（含覆盖）内的裸名可以直访字段，显式 `self.hp`、其他对象的 `hp` 和 lambda 都不因此直访。例如在 getter 里写 `p.x = 1`，读取裸 `p` 可直读，若需回写 `p` 仍调用 setter。初始化器应用走独立的字段写入路径，不调用 setter。

**手写 LIR 迁移**：后端不再根据当前函数名、接收者类型或 `$self` 推断直访。访问器里的普通指令也会调用访问器，省略 `"raw"` 可能导致递归。`CCodegen` 为未声明的一端生成 `_field_getter_<属性>` / `_field_setter_<属性>`，函数体用 `"raw"`；同前缀的内联访问器则执行用户函数体，不能仅凭前缀绕过调用。

`renderGdccFieldExpr` 先把接收者上转到声明类包装类型，再从该类的 live pointer 访问字段。派生类继承的字段位于 `_super` 链上，不能在最外层结构体直接取同名字段。接收者的表示转换统一走 `renderReceiverValue` / `CBodyBuilder.valueOfCastedVar`。需要的对象存活检查在 LIR 中先于属性指令。

## 3. 普通指令的分派与注册

`CGenHelper.propertyGetter` / `propertySetter` 按**属性和方向**缓存 `CPropertyAccessor`。真实方法从属性声明类按名唯一解析，实例签名去掉合成的 `self` 后，getter 无参且非 `void`，setter 恰有一个参数；静态性须一致且不可变参。缺失或歧义的具名方法是错误。单条指令独立生成、尚无默认函数定义时，仅 `_field_getter_` / `_field_setter_` 对应方向的实例端可由属性类型推导默认签名。

`BackendPropertyAccessResolver.resolveGdccAccessor` 与 `call_method` 遵循同一分派规则：

- 没有虚表槽，直接调用属性声明类的方法，不扫描派生类。
- 有槽且接收者静态类型下仍可能出现覆盖，调用引入类的虚表槽。查表和首参数共用上转后的借用视图，不另增减引用。
- 有槽但没有更深的覆盖，直调该接收者可见的最近实现，而非强制调用声明类方法。覆盖方法和被覆盖方法的签名仍须一致。

`getter_func` / `setter_func` 始终指向真实方法。`entry.c.ftl` 为 ClassDB 绑定属性时才取 `registrationName`。通常直接注册真实方法（覆盖仍使用既有的 `$dispatch` 入口）；以下情况由 `CCodegen.preparePropertyAccessor` 在声明类**逐端**生成可注册的 `_gdcc_prop_get_<属性>` / `_gdcc_prop_set_<属性>`：

1. getter 返回类型或 setter 参数类型与属性类型不完全相等，或 setter 返回非 `void`。即使静态类型间可直接赋值，注册签名也要与属性一致。
2. 具名方法与当前目标 API 的引擎祖先属性、信号、整数常量、枚举或枚举值同名。例如 `CanvasItem` 派生类用 `visible()` 读 `shown`，即使签名精确，也不能依赖引擎按 `visible` 找到这个方法。

适配函数的 getter 返回属性类型，setter 接收属性类型并返回 `void`。函数体只含一次**不带 `"raw"`** 的对应属性指令和返回，复用同一套分派、转换和清理，不把适配函数名写回属性。直接调用用户方法不会经过它。占名判断不合并其他版本的 API：旧目标产物在较新引擎上若撞上新增名称，整个属性可能注册失败，应按新目标重新编译或改名。

## 4. 转换与失败出口

`PropertyAccessorCall` 在执行指令的函数中转换。getter **先调用一次**，按真实返回类型接收，再转为属性类型；setter **先从属性类型转到参数类型**，成功才调用。普通赋值在进入指令前的转换不变。例如将 `Variant("bad")` 赋给 `int` 属性，已有普通拆箱可能先得到 `0`；若属性本身是 `Variant` 且 setter 参数为 `int`，则在调用前拒绝字符串。

| 输入 → 目标 | 处理 |
| --- | --- |
| 可直接赋值，如子类 → 父类、`Array[int]` → `Array` | 按现有 `checkAssignable` 直接传递 |
| `float` → `int` | 交给引擎 `godot_new_int_with_Variant`，有限范围内向零截断；不自行定义溢出或非有限值的行为 |
| `int` → `float`、同维整型向量 → 浮点向量、`String` ↔ `StringName` | 使用已有数值转换或内建构造函数 |
| 静态类型 → `Variant` | 装箱 |
| `Variant` → 静态类型 | 检查实际类型和所需元数据，再按允许的组合拆箱 |
| 对象父类属性 → 子类 setter 参数 | 允许 `null`；活对象必须是目标类或其子类，不能把类型不匹配当作 `null` |

静态声明不兼容时前端报错；只有实际值才能判定时，后端执行运行期检查。有类型 `Array` / `Dictionary` 的 `Variant` 载荷须精确匹配目标元数据；无类型容器目标接受同种容器。例如静态 `Array[Node2D]` 可按已有协变规则给 `Array[Node]`，装入 `Variant` 后则不匹配，给 `Array` 仍可。`Packed*Array` 只接受同种载荷，不能让 `Variant(Array)` 走普通拆箱中会创建独立 Packed 数组的路径。

失败时输出 `GDCC_PRINT_RUNTIME_ERROR`，并经 `__finally__` 离开执行转换的函数。getter 已有的副作用保留；setter 不执行。

| 入口 | 失败后 |
| --- | --- |
| 内部读、写 | 当前函数 `returnDefault()`，不执行后续语句；默认值取决于当前函数返回类型 |
| 引擎 `get` | 适配函数返回属性类型默认值；有类型容器取 `__prepare__` 中尚未写入的结果槽，保留元数据 |
| 引擎 `set` | 仅结束适配函数，外部调用者继续执行，和 `get` 一样 |

例如 `p: Variant` 存 `Vector2`、setter 接收 `int`。`self.p[0] = 3.0` 的属性已静态解析，预读和回写用属性指令，元素仍按 `Variant` 操作；回写失败退出赋值所在函数。若 `d: Variant = self`，`d.p[0] = 3.0` 通过引擎回写，仅退出注册适配函数；这一点与解释器退出调用者不同。

## 5. 所有权

- `"raw"` 读用 `valueOfAddressableExpr` 从已有字段地址复制，写用 `targetOfExpr`，两者都走 `assignVar`。对象槽按“保存旧值 → 赋值 → 仅对借用源增引用 → 释放旧值”处理。
- 需要销毁的值类型若可能别名，先构造稳定副本，再销毁旧槽并转移副本；不能浅拷贝后又销毁源临时量。Packed 字段存储为 `godot_Variant`，通过 `godot_new_Variant_with_Variant` / `godot_Variant_destroy` 共享和释放持有者。
- 转换临时量由 `destroyOwnedTemp` 清理。getter 的原始结果在成功和失败路径各释放一次，setter 的转换实参在调用后释放。非 `void` setter 用 `callAssign` 或 `callAssignVtableSlot` 配 `discardRef()`，即使结果不用也必须释放，不能退化成 `callVoid`。

## 6. 回归入口

- `CLoadPropertyInsnGenTest`、`CStorePropertyInsnGenTest`：显式字段与普通调用对照、最近实现、虚表分派、转换与清理、引擎和内建成员校验。
- `BackendPropertyAccessResolverTest`、`LoadStorePropertyInsnGenEngineInheritanceTest`：最近声明、未知元数据回退、错误的继承链、跨层字段和引擎属性。
- `CCodegenTest`：默认端不递归、同一方法供多个属性使用时按端注册、重复生成不改写真实绑定。
- `GdScriptUnitTestCompileRunnerTest.compilesAndValidatesAccessorScripts`：`accessor/` 下的双版脚本，覆盖内部与引擎入口、派生覆盖、占名、容器、引用计数及失败后的控制流。
