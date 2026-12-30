# Frontend Property Accessor Implementation

> 本文档是自定义属性 getter / setter 的事实源，记录当前合同、已知差异与代码位置。
> 实例属性与静态属性都支持自定义访问器。

## 1. 维护合同

以下内容由其他文档承载，本文只链接：

- `"raw"` 操作数、访问器分派、注册适配函数、类型转换与失败出口、所有权：[load_property / store_property](../backend/load_store_property_implementation.md)
- 指令文本格式：[Low IR](../../gdcc_low_ir.md)；HIR 字段：[HIR 共享指令](../backend/hir_shared_instruction_implementation.md)
- 按层回写与复合赋值顺序：[complex writable target](frontend_complex_writable_target_implementation.md)
- 访问器返回槽与缺返回检查：[type check analyzer](frontend_type_check_analyzer_implementation.md)
- 初始化器：[property init lowering](frontend_property_init_lowering_implementation.md)
- 静态属性的存储、读写与生命周期：[static var](frontend_static_var_implementation.md)、[load_static / store_static](../backend/load_static_implementation.md)
- 访问器体上的注解：[annotation](frontend_annotation_implementation.md)

行为以 Godot 4.8 为准，4.5.1 与 4.8 两个编译目标使用同一套语义；4.5.1 目标用 Godot 4.5.2 验证。

## 2. 支持面

- 内联 `get:` / `set(v):`，以及具名 `get = f` / `set = g`；两端须同为内联或同为具名。只写一端时，实例属性的另一端使用合成的默认访问器，静态属性的另一端直接访问共享存储。
- 静态属性的具名访问器须是本类的 `static func`。访问器按声明类静态绑定，子类访问继承的属性仍执行声明类的实现；子类声明同名静态函数是编译错误。
- 子类可以覆盖实例属性的具名访问器函数。覆盖后，引擎 `get` / `set`、基类类型访问和内部访问都执行子类实现。
- 同一个函数可以作为多个属性的访问器。
- `@export`、`@onready` 实例属性可以带访问器。
- 内联访问器生成的 `_field_getter_<属性>` / `_field_setter_<属性>` 对源码查找和补全不可见，不能调用，也不能用作 `get = ` / `set = ` 的目标。

### 2.1 签名规则

具名访问器只在声明属性的类中查找。诊断类别为 `sema.class_skeleton`。

| 写法 | 结果 |
| --- | --- |
| getter 带参数（包括有默认值的参数），setter 参数个数不是 1 | 错误 |
| setter 唯一参数带默认值 | 接受 |
| 访问器函数带 `...rest` | 错误 |
| 访问器与属性的静态性不一致（实例属性配 `static func`，静态属性配实例函数） | 错误 |
| 静态属性用 `_static_init` 作访问器 | 错误 |
| getter `-> void`（包括 `Variant` 属性） | 错误 |
| 同名函数有多个 | 错误 |
| getter 返回类型不能转为属性类型，或属性类型不能转为 setter 参数类型 | 错误 |
| 对象类型的 setter 参数是属性类型的子类 | 接受，实际传入时检查 |
| setter 返回非 `void` | 接受，结果丢弃 |
| 覆盖函数与父类签名不一致，或去掉了父类的参数默认值 | 错误 |

“能转换”指现有前端边界允许的转换，加上 `float` → `int`。例如 `bool` 与数值、`NodePath` 与 `String`、浮点向量 → 整型向量、`Array` 与 `Packed*Array` 不接受。`Variant` 属性的两端都是具名函数时，两端声明还要匹配：对象类型要求 setter 参数与 getter 返回类型相同或是其派生类；其他类型只要一个方向能转换。

运行期转换的处理与失败后的控制流见 [load_property / store_property §4](../backend/load_store_property_implementation.md)。

## 3. 访问语义

### 3.1 何时调用访问器

实例属性 `x` 有自定义访问器时：

| 写法与位置 | 行为 |
| --- | --- |
| `obj.x`、`self.x`、引擎 `get` / `set`、`Variant` 接收者 | 调用访问器 |
| 裸 `x`，在 `x` 的 getter 内读 | 直接读存储 |
| 裸 `x`，在 `x` 的 setter 内写 | 直接写存储 |
| 裸 `x`，getter 内写或 setter 内读 | 调用访问器 |
| 辅助函数或 lambda 里的裸 `x`、`get("x")`、`other.x` | 调用访问器 |

“`x` 的访问器”指实际执行的函数：内联体、具名函数，或派生类对它的覆盖。具名访问器被直接调用时规则不变。与访问器同名的 lambda 不会像 Godot 那样绕过访问器。

静态属性的裸名规则相同；`x`、`ClassName.x`、`instance.x` 以及访问器内的 lambda、辅助函数都调用访问器。`ClassName.x` 从不直读存储，在自己的访问器里使用会递归。经 `Variant` 接收者或引擎 `get` / `set` 不能访问静态属性（§5.3）。

初始化器（含静态初始化器）、`@onready` 就绪赋值直接写存储，不调用 setter（没有初始化器时也不会为默认值调用它）；初始化器里读取其他静态属性或其他对象的属性会调用 getter。

### 3.2 访问器体的限制

- getter 里把 `self.x` 当值读，或 setter 里写 `self.x`，报 `Must use 'x' instead of 'self.x' in getter.`（或 `setter`）。别名、其他接收者、辅助函数和 lambda 不受此限。
- 访问器不能挂起：会挂起的 `await` 报 `Property accessors cannot suspend.`。
- 缺少返回路径：返回槽不是 `Variant` 的 getter，以及显式标注 `Variant` 的 getter、setter、覆盖函数，每条路径都要 `return`。未标注的访问器走到末尾合法。

### 3.3 读取时机与回写

- 有 getter 的属性作为链前缀时，先调用一次 getter，再计算下标和右值。
- 裸实例属性作为赋值目标时，只有本次读取不调用 getter，且回写不经过自定义 setter 或静态类型是共享类型（`Array`、`Dictionary`、对象、`Packed*Array`），才在右值之后读取当前值；否则在右值之前取快照。例如只有 setter 的 `p: Vector2 = Vector2(3, 4)`，在普通函数里 `p.x += reset()`（`reset()` 把 `p` 换成 `(7, 8)` 并返回 `2.0`）得 `(5, 4)`。`self.x`、`other.x`、静态属性一律取快照。静态属性的下标（`a[k()]`、`C.a[k()]`、`self.a[k()]`、`h.a[k()]`）先取容器再算键，没有 getter 也一样。完整规则见 [complex writable target §2.5](frontend_complex_writable_target_implementation.md)。
- 值类型经 `x.field = v`、`x[i] = v` 修改后调用 setter；`Array`、`Dictionary`、`Object`、`Packed*Array` 原地修改，不调用 setter。
- 静态解析出的实例属性即使声明为 `Variant`，`obj.x[i]` 的读取与回写也走属性指令。

## 4. 实现位置

| 阶段 | 位置 |
| --- | --- |
| 绑定与签名检查 | `FrontendPropertyAccessorBinder`、`FrontendPropertyAccessorBinding` |
| 内联访问器的作用域与分析 | `FrontendScopeAnalyzer`、`FrontendVariableAnalyzer`、`FrontendSuiteResolver`、`FrontendInlineAccessorSupport` |
| `self.x`、挂起、缺返回检查 | `FrontendTypeCheckAnalyzer` |
| 编译门 | `FrontendCompileCheckAnalyzer.checkPropertyAccessors` |
| 内联访问器的 lowering 单元 | `FrontendLoweringFunctionPreparationPass`，函数名 `_field_getter_<属性>` / `_field_setter_<属性>` |
| `"raw"` 与读取时机 | `FrontendPropertyAccess`、`FrontendCfgGraphBuilder`、`FrontendWritableRouteSupport` |
| 后端分派与默认访问器 | `LoadPropertyInsnGen`、`StorePropertyInsnGen`、`LoadStaticInsnGen`、`StoreStaticInsnGen`、`CPropertyAccessor`、`PropertyAccessorCall`、`CCodegen` |
| 编辑器补全与悬停 | `FrontendSnapshotCompletionService` |

## 5. 已知差异与限制

### 5.1 访问器行为

- **getter 结果按属性类型转换。** `var n: int: get = read`，`func read() -> float: return 2.5`：读 `n` 得到 `2`，Godot 得到 `2.5`。
- **无类型值赋给有类型属性。** 按普通赋值拆箱，不做预检。`var bad: Variant = "bad"; n = bad`（`n: int` 带 setter）时 setter 收到 `0`；Godot 报错且不调用 setter。
- **部分类型组合是编译错误**（§2.1），Godot 允许。未标注类型的访问器在运行期检查。
- **Packed 元素写入**（4.5.1 目标，用 Godot 4.5.2 验证）。`data[0] = 3`（`data` 有 setter）编译后不调用 setter；4.5.2 解释器会调用。见 [packed array](../backend/packed_array_implementation.md)。
- **父类 `_init`。** 父类 `_init` 中经覆盖的访问器读写子类字段时，字段尚未初始化，编译器不检查。见 [virtual override §4.1](../backend/virtual_override_vtable_implementation.md)。
- **非 `@tool` 类在编辑器中。** 编辑器查看或修改属性时会执行访问器；GDScript 不执行。
- **跨版本加载。** 4.5 目标产物在更新版本引擎上，若访问器函数名与新增引擎成员重名，属性可能注册失败。

### 5.2 求值顺序

以下是 GDCC 与 Godot 现有的顺序差异，带访问器时可观察到：

| 示例 | Godot | GDCC |
| --- | --- | --- |
| `obj().take(k())` | 先 `k()` | 先 `obj()` |
| `n + change()`，`change()` 修改成员 `n` | 用新的 `n` | 用旧的 `n` |
| `h.a[k()]`，`a` 是没有 getter 的实例属性 | 先读 `h.a` | 先 `k()` |
| `a[index].x += change_key()`，`change_key()` 修改成员 `index` | 用新的 `index` 回写 | 用旧的 `index` 回写 |

因此 `self.g.append(k())` 中 getter 与 `k()` 的先后与 Godot 不同。

### 5.3 其他限制

- 静态属性不能经 `Variant` 接收者或引擎 `get` / `set` 访问，Godot 会调用访问器。见 [static var §3.4](frontend_static_var_implementation.md)。
- `self["x"]` 不支持（与访问器无关）；可先赋给无类型变量 `d`，再用 `d["x"]`。
- 命令行分析结果不展示访问器函数体。
- Godot 4.8 的 `.gd3` 插件使用内置 GDScript LSP。`get:`、`set(v):` 与 `func f():` 后仅有空白时均无候选，输入标识符前缀后可补全。独立的 [Java 快照补全](frontend_lsp_foundation_implementation.md) 使用 gdparser 0.8.2，已支持内联访问器冒号后的同行空白位置。

## 6. 回归测试

- 绑定与签名：`FrontendClassSkeletonTest`
- 访问器体与编译门：`FrontendTypeCheckAnalyzerTest`、`FrontendCompileCheckAnalyzerTest`
- Lowering：`FrontendLoweringBuildCfgPassTest`、`FrontendLoweringBodyInsnPassTest`、`FrontendLoweringFunctionPreparationPassTest`
- 后端：`CLoadPropertyInsnGenTest`、`CStorePropertyInsnGenTest`、`CLoadStaticInsnGenTest`、`CStoreStaticInsnGenTest`、`CCodegenTest`
- 端到端：`test_suite/unit_test/{script,validation}/accessor/`
