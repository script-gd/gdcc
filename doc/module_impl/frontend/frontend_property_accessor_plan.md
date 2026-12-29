# 自定义属性 getter / setter 实施计划

本计划覆盖 GDScript 的自定义属性访问器：内联 `get:` / `set(v):` 块，以及 `get = f` / `set = g` 具名访问器。

行为以 Godot 4.8 为准，4.5.2 与 4.8 两个目标生成同一套语义。下文标 **[实测]** 的结论来自 Godot 4.8 stable 与 4.5.2 stable 的脚本探针，两个版本结果相同（另有说明的除外）；标 **[源码]** 的结论来自 GDCC 当前代码；标 **[待验证]** 的尚未确认。

---

## 1. 目标、范围、现状

### 1.1 目标

- 实例属性与静态属性支持内联与具名访问器（只写一端或两端都写）。
- 继承与覆盖、复合赋值、值类型与容器写入的行为与 Godot 一致。
- 所有赋值（包括不涉及访问器的现有代码）按 Godot 的求值顺序执行。
- 任何阶段上，还不支持的写法都是编译错误，不允许静默地生成错误行为。

分四个阶段交付：

1. 属性初始化器与访问器体分开分析；每个自定义访问器（`get`、`set` 各算一个）报一条清楚的编译错误。
2. 声明、签名、作用域、类型和访问器体的完整分析；编译门仍然拒绝。
3. 实例属性放开。
4. 静态属性、较宽松的类型与签名放开。

### 1.2 非目标与现有限制

非目标：

- `var x := ...` 的类型推断（现状不变）。
- `super.prop`。
- 让会挂起的 `await` 出现在访问器里（编译错误）。
- 复制 Godot 中“与访问器同名的 lambda 也直接读写存储”的行为。
- 新增 LIR 指令（只给四个现有指令加一个可选参数，见 D3）。

现有限制（本计划不改）有两项。

**父类 `_init` 中不能经覆盖的访问器读写子类字段。** 覆盖访问器函数是支持的，但父类 `_init` 执行时子类字段还没有初始化，内存也不清零（`entry.c.ftl` 构造函数 [源码]）。父类 `_init` 不得经覆盖读写子类尚未初始化的字段；编译器不检查。父子类成员初始化顺序不改，见 `virtual_override_vtable_implementation.md` §4。

**静态属性不能经 `Variant` 接收者或引擎 `get` / `set` 访问**。静态属性有意不注册到 ClassDB（`frontend_static_var_implementation.md`）。对 `var d: Variant = self` 和静态属性 `count` [源码，未实跑]：

- `d.count`、`d.count = 1` 打印运行期错误，当前函数提前返回（`variant_get_named` / `variant_set_named` 失败路径）。
- `d.get("count")` 得到 `null`，`d.set("count", 1)` 不生效。
- Godot 中这些写法会调用访问器 [实测]。

### 1.3 现状 [源码]

gdparser 0.8.1 在 `VariableDeclaration.accessors()` 中给出访问器：`PropertyReferenceAccessor`（具名）或 `PropertyBlockAccessor`（内联体，setter 带一个参数）。GDCC 目前**没有读取这个字段**，因此：

```gdscript
var hp: int:
    set(v):
        hp = clampi(v, 0, 100)

func f():
    hp = 999   # 现在编译通过，但写入 999：访问器被静默忽略
```

- 属性一律得到后端合成的默认访问器 `_field_getter_hp` / `_field_setter_hp`（`CCodegen.generateDefaultGetterSetterInitialization`）。
- 带初始化器的属性（如 `var hp: int = 10:`），访问器体会随声明子树一起被遍历，报出与真实原因无关的错误（例如对 setter 参数 `v` 报 `sema.binding`）。

另有一个与访问器无关、但会被访问器触发的问题：返回类型不是 `void` / `Variant` 的函数如果有路径走到末尾，lowering 阶段会抛出内部异常（`FrontendCfgNodeInsnLoweringProcessors` 对裸 return 的检查），没有诊断。内联 getter 很容易写出这种代码。

---

## 2. 行为合同

### 2.1 何时调用访问器，何时直接读写存储

属性 `x` 有自定义访问器时：

| 写法与位置 | 行为 | 依据 |
| --- | --- | --- |
| 实例属性：`obj.x`、`self.x`、`Variant` 接收者的 `obj["x"]`、引擎 `set` / `get` | 调用访问器 | [实测] |
| 静态属性：能静态解析的 `x`、`ClassName.x`、`instance.x` | 调用访问器 | [实测] |
| 静态属性：经 `Variant` 接收者或引擎 `set` / `get` | 现有限制，见 §1.2 | [源码] |
| 裸 `x`（含 `x[0]`、`x.size()`、`x.append()` 中的读取），位于 `x` 的 getter 内（读） | 直接读存储 | [实测] |
| 裸 `x`，位于 `x` 的 setter 内（写） | 直接写存储 | [实测] |
| 裸 `x`，方向相反（getter 内写、setter 内读） | 调用访问器 | [实测] |
| getter 内把 `self.x` 当值读（`return self.x`、`self.x.size()`、`self.x.append()`、`var a = self.x[0]`） | 编译错误 `Must use 'x' instead of 'self.x' in getter.` | [实测] |
| setter 内 `self.x = ...`、`self.x += ...` | 编译错误（同上，setter） | [实测] |
| getter 内 `self.x += ...`、`self.x = ...` | 允许，读和写都调用访问器 | [实测]（`+=`） |
| 访问器内 `self.x.y = ...`、`self.x[i] = ...`（含复合赋值） | 允许，读和回写都调用访问器 | [实测] |
| 访问器内 `other.x`、`var me = self; me.x` | 调用访问器 | [实测]（`other.x`） |
| 访问器内的 lambda 里读写 `x` | 调用访问器 | [实测] |
| 访问器内 `self["x"]`、`get("x")`；辅助函数里的裸 `x` | 调用访问器 | [实测] |

- “`x` 的访问器”指**实际执行的那个函数**：内联访问器、具名函数，或派生类对具名函数的覆盖。派生类覆盖 `set_x` 后，覆盖体内裸 `x = v` 直接写继承来的字段 [实测]。
- 具名访问器函数被直接调用时，里面的裸 `x` 仍然直接读写存储 [实测]。
- 同一个函数可以作为多个属性的访问器，对每个属性分别适用上表 [实测]。
- `self.x` 的编译错误对内联、具名、派生覆盖函数都适用 [实测]。

例：

```gdscript
var p := Vector2.ZERO:
    set(v):
        calls += 1
        if v.x > 0:
            self.p.x = 0      # 读 → getter；回写 → setter（会再进一次，calls == 2）
        else:
            p = v             # 直接写存储
```

### 2.2 初始化器

- 字段默认值、构造期初始化、`@onready` 的就绪赋值都**直接写存储，不调用 setter** [实测]。与现有 `_field_init_` 合同一致。
- 静态变量的默认值和初始化器同样直接写存储 [实测]。
- Godot 中初始化器读另一个属性会调用它的 getter [实测]。GDCC 现有限制保持不变：初始化器中不能经隐式或直接的 `self` 读取实例属性（`FrontendPropertyInitializerSupport` [源码]）。已经允许的路径仍然允许并调用 getter，例如 `@onready` 初始化器里经显式接收者的 `($Child as HpNode).hp`（`$Child` 本身是 `Node`，需要转换到声明属性的类型；`FrontendChainReductionHelper` [源码]）；读取静态属性在步骤 11 之后调用 getter。
- 有 setter 但没有初始化器时，不会为了默认值调用 setter。

### 2.3 写入方式与回写

一次链式写入（如 `self.items[i].x = 1`）从内到外逐层回写。**每一层单独按它写回的那个值决定**：

| 本层写回的值 | 是否回写 |
| --- | --- |
| 值类型（`Vector2`、`Transform3D` 等） | 回写 |
| 共享类型（`Array`、`Dictionary`、`Object`、`Packed*Array`） | 不回写（原地修改已经生效） |
| 静态类型 `Variant` | 按运行期类型决定（现有 `gdcc_variant_requires_writeback` 与上两行一致 [源码]） |
| 例外：静态类型已知的**引擎属性**上的 `Packed*Array`（`poly.polygon[0] = v`） | 保持现有写回，见 `packed_array_implementation.md` §6 |

对有自定义访问器的属性 `p`：

| 写法 | `p` 是值类型 | `p` 是共享类型 |
| --- | --- | --- |
| `p = e` / `p += e` | 调用 setter | 调用 setter |
| `p.field = e`、`p[i] = e` | get → 修改 → set | 只 get，不 set |
| `p.append(e)` 等修改方法 | 无此类方法 | 只 get，不 set |

- 经无类型变量写引擎属性里的 `Packed*Array` 元素（`var d: Variant = poly; d.polygon[0] = v`）**不生效**，与 4.8 一致 [实测]。GDCC 现在会生效，步骤 3 改变这一行为。
- 回写不能省略成“无所谓”：共享容器回写旧引用会覆盖右值里重新赋的新值 [实测]：

  ```gdscript
  var items: Array[int] = [1]
  func swap() -> int:
      items = [9]
      return 7
  # var old = items; self.items[0] = swap()  →  old == [7]，items == [9]
  ```

- **版本差异**：`Packed*Array` 元素写入，4.5.2 解释器会再回写一次（自定义 setter 被调用），4.8 不会 [实测]。按 4.8 实现。

### 2.4 求值顺序

所有赋值改为 Godot 的顺序 [实测]，包括不涉及访问器的现有代码：先算目标链的前缀（含中间读取和中间下标），再算右值，最后算末端下标；复合赋值随后读当前值、运算、写入。

| 语句（`arr` 为带 getter 的属性） | Godot | GDCC 当前 [源码] |
| --- | --- | --- |
| `obj().n += rhs()` | obj, rhs, get n, set | obj, get n, rhs, set |
| `obj().v.x += rhs()` | obj, get v, rhs, set | 相同 |
| `obj().arr[key()] += rhs()` | obj, get, rhs, key | obj, key, get, rhs, 再 get 后写 |
| `self.arr[key()] = rhs()` | get, rhs, key | key, rhs, get |
| `arr[key()] = rhs()`（裸名） | get, rhs, key | get, key, rhs |
| `local[key()] += rhs()` | rhs, key | key, rhs |
| `local[k1()][k2()] = rhs()` | k1, rhs, k2 | k1, k2, rhs |

**裸名读活的存储，前缀读快照。** 右值若重新赋值了容器本身，两者结果不同 [实测]（`rhs()` 把 `a` 换成 `[2]` 并返回 9）：

| 目标 | 结果（旧数组, 当前值） |
| --- | --- |
| `a[0] = rhs()`：裸名、实例成员、没有 getter（含只有 setter） | `[1], [9]`：右值之后才读 `a` |
| 同上，位于 `a` 自己的 getter 内 | 同上 |
| `a` 有 getter，或写成 `self.a[0]`、`h.a[0]`、`d.a[0]`（`Variant`） | `[9], [2]`：右值之前读一次 `a` |
| 静态属性，裸名或 `self.` | `[9], [2]` |

值类型同理：无 getter 的 `v = Vector2(3, 4)`，`rhs()` 把 `v` 改成 `(7, 8)` 并返回 2，则 `v.x += rhs()` 得 `(9, 8)`，`self.v.x += rhs()` 得 `(5, 4)`。引擎属性按“有 getter”处理：`position.x += rhs()` 得 `(5, 4)` [实测]。

“活的存储”只指裸名这一层，并且在实际用到时才读，末端下标也能重绑它：`a = [1]`，`key()` 把 `a` 换成 `[2]` 并返回 0，`a[key()] += 7` 后旧数组是 `[1]`、`a` 是 `[9]` [实测]。链上已经求出的中间结果（如 `a[0][1]` 中的 `a[0]`）都是快照。

### 2.5 签名与错误

| 项目 | Godot [实测] | GDCC |
| --- | --- | --- |
| 具名访问器函数的查找范围 | 只在本类，父类方法报 `not found` | 相同 |
| setter 参数 | 恰好 1 个（可以带默认值） | 相同 |
| setter 带可变参数 `...rest` | 通过 | 编译错误 |
| getter 参数 | 0 个；带默认值的参数不行 | 相同 |
| 覆盖访问器函数时去掉父类的参数默认值 | 错误 | 相同 |
| getter 返回类型 / setter 参数类型与属性类型不兼容（`String` vs `int`，父类给子类类型的属性） | 编译错误 | 相同 |
| 类型可兼容但不完全相同、无类型参数或返回值 | 通过 | 阶段 3 编译错误，阶段 4 支持（见下） |
| getter `-> void` | 编译错误（`Variant` 属性上通过） | 编译错误（含 `Variant` 属性） |
| 读取 getter 结果 | `-> float` 给 `int` 属性时读到 float | **按属性声明类型转换**（与 Godot 不同） |
| setter 返回非 `void` | 通过，结果丢弃 | 阶段 3 编译错误，阶段 4 支持 |
| 实例属性配 `static func` 访问器 | 通过 | 编译错误 |
| 静态属性配实例函数访问器 | 解析通过，运行时失败 | 编译错误 |
| 子类覆盖静态属性的访问器函数 | 通过 | 编译错误 |
| 访问器中 `await` | 通过 | 会挂起的 `await` 编译错误 |
| 缺少返回路径 | `Not all code paths return a value.` | 见下 |
| 子类重新声明父类属性 | 错误 | 现有 `FrontendMemberCollisionCheck` 已报错 |

**类型兼容分三层**，不能混为一谈：

1. **声明兼容**（能不能写这个访问器）：参数或返回类型是 `Variant`，或按下面的表能与属性类型转换。父类类型给子类属性是错误 [实测]。
2. **两端相互匹配**：属性类型是 `Variant` 且两端都是具名函数时，两端声明还要匹配。对象类型要求 setter 参数类型与 getter 返回类型相同或是其派生类：`B extends A`，`get() -> B` 配 `set(v: A)` 报错；`get() -> A` 配 `set(v: B)` 通过（实际传入 `A` 时运行期报错）。这个方向只用于本项检查。非对象类型如 `get() -> int` 配 `set(v: String)` 报错，配 `set(v: float)` 通过 [实测]。
3. **调用时转换**（阶段 4）：声明通过不代表运行期一定成功。

下表是访问器签名与属性类型之间**全部允许的组合**（getter：返回值 → 属性类型；setter：属性类型 → 参数类型）：

| 实际值 → 目标类型 | 处理 |
| --- | --- |
| `float` → `int` | 向零截断（`-2.7` → `-2`） [实测] |
| GDCC 现有边界已支持的转换（`int` → `float`、同维整型向量 → 浮点向量、`String` ↔ `StringName`） | 同现有规则 |
| 现在就能直接赋值的方向（子类 → 父类、`Array[int]` → `Array` 等） | 直接传递 |
| 静态类型 → `Variant` | 装箱 |
| `Variant` → 静态类型 | 按实际值查本表，通过后拆箱 |
| 父类 → 子类（属性类型 `A`，setter 参数 `B`） | `null` 允许；活的实例必须确实是 `B` |

- 声明类型已能看出组合不在表内（`bool` 与数值、`NodePath` 与字符串、浮点向量 → 整型向量、`Array` 与 `Packed*Array` 等）是编译错误。
- 只有运行期值能看出（未标注类型的访问器）时，在转换点按同一张表检查，不在表内按转换失败处理。
- 会复制出新值的转换（`Variant` 里装着 `Array` 给 `Packed*Array`）不允许。现有普通拆箱会从 `Array` 构造一个独立的 `Packed*Array`（`InsnGenSupport` [源码]），所以必须在普通拆箱之前拦截。

**转换失败**是运行期错误（现有约定：`GDCC_PRINT_RUNTIME_ERROR` 后返回默认值），不得静默得到 0：

- setter：调用前检查，失败时 setter 不执行。
- getter：检查的是返回值，getter 已经执行过一次，它的副作用保留。
- 退出层次：内部读写退出执行转换的当前函数；引擎 `get` / `set` 只退出注册适配函数，`get` 返回属性声明类型的默认值，外部调用者照常继续。

**本表只管属性类型与访问器签名之间这一段。** `Variant` 赋给有类型属性（`var bad: Variant = "bad"`，`n = bad`，`n: int` 带 setter）的前一段沿用 GDCC 现有的普通赋值规则，本计划不改：lowering 在赋值处直接按属性类型拆箱（`materializeFrontendBoundaryValue` → `unpack_variant`），后端除 `Packed*Array` 外不做类型预检，交给 Godot 的 `Variant` 转换 [源码]。现有普通拆箱将这里的 `"bad"` 转为 `0`，不报转换错误 [源码]；接入自定义 `int` setter 后应收到 `0` [待编译产物验证]；Godot 则不调用 setter 并退出当前函数 [实测]。

**缺少返回路径**按 Godot 的结构规则判定 [实测]：

- 一个语句块中任一语句算返回，整个块就算返回。
- `return` 算返回。`if` 要有 `else`，且每个 `if` / `elif` / `else` 分支都返回。
- `match` 要每个分支都返回，且有一个**无 guard** 的通配或绑定分支（`_`、`var bound`；`0, _` 这样的多模式也算）。`_ when n > 0` 不算。
- 循环和 `assert(false)` 不算。

诊断对象：

- 返回类型既非 `void` 也非 `Variant` 的函数、lambda 和内联 getter。
- **源码中标注了 `Variant` 的访问器**，与 Godot 一致：声明 `-> Variant` 的具名 getter、具名 setter 和覆盖函数；属性标注 `: Variant` 时的内联 getter。
- 其他声明 `-> Variant` 的普通函数和 lambda 保持现状（返回 `null`）。
- 未标注的访问器走到末尾（含 `var x:`、`var x = 1:` 的内联 getter）、显式的裸 `return` 仍然合法。骨架把未标注类型同样解析为 `Variant` [源码]，所以检查要看源码标注和访问器身份。

---

## 3. 设计决策

### D1 属性的访问器就是一个普通函数，`getter_func` / `setter_func` 直接指向它

- 具名访问器：`getter_func = "g"`、`setter_func = "s"`，指向用户函数。
- 内联访问器：生成普通实例（或静态）函数 `_field_getter_<属性>` / `_field_setter_<属性>`，函数体来自源码。`_field_getter_` / `_field_setter_` 前缀已保留（同 `_field_init_`，见 `frontend_rules.md`），不会与用户方法撞名。
- 未写的那一端：保持现状，由 `CCodegen` 合成默认访问器（只为实例属性、且 `getterFunc` / `setterFunc` 为空时合成 [源码]）；静态属性未写的一端直接访问存储。
- `LirPropertyDef.getterFunc` / `setterFunc` 已能序列化（`DomLirParser` / `DomLirSerializer` [源码]），属性格式不变。LIR 的唯一格式变化是 D3 的可选参数。

对比过“单一入口”方案（`getter_func` 总是指向合成的 `_field_getter_x`，由它转调用户函数）。后端不再需要识别“当前函数是谁的访问器”（D3），所以单一入口不会引入新的序列化数据；但它给每个具名访问器多加一个转发函数和一层调用，前端还要另记真实函数才能决定 `raw`。直接指向真实函数两者都不需要，因此仍选直接指向。只有签名不完全匹配（D6）或访问器名与引擎成员同名（D4）时（阶段 4）才生成仅供引擎注册使用的适配函数。

### D2 绑定位置

在 `FrontendClassSkeletonBuilder` 所有类成员填充完之后解析访问器（具名访问器可能声明在属性之后）。签名检查也放在这里，报 `sema.class_skeleton`。

内联访问器函数在骨架阶段只建壳并登记签名；可执行入口在步骤 5 与作用域、参数类型、返回槽一起接入。需要扩展只接受 `FunctionDeclaration` / `LambdaExpression` 的位置，例如 `FrontendParameterStoragePlan`（setter 参数可能被重新赋值或修改）和 lowering 准备阶段。

### D3 自身访问器规则：前端决定，用可选参数 `"raw"` 表达

`load_property` / `store_property` / `load_static` / `store_static` 各加一个可选的末尾参数 `"raw"`，表示直接访问存储、不调用访问器。没有它就总是经访问器（实例属性未写的一端是合成的默认访问器；静态属性某端没有访问器时访问存储）。不新增 opcode。

```
$a = load_property "hp" $self "raw"
store_property "hp" $self $v "raw"
$a = load_static "C" "count" "raw"
store_static "C" "count" $v "raw"
```

Java 侧在四个指令 record 上用一个小枚举表示，不用布尔值。文本格式上它是可选的 `STRING` 操作数：四个指令的 `operandKinds()` 末尾追加 `OperandKind.STRING`，下限不变，两个 load 取 2–3、两个 store 取 3–4；`ParsedLirInstruction` 只接受缺省或精确的 `"raw"`。解析器已支持可选尾部（`destruct` 的来源参数）[源码]。HIR 复用同一组 record [源码]，HIR 指令编解码也要加这个可省略字段（缺省时不写出，文件版本号不变）。

**前端发出 `"raw"` 的条件**（同时满足）：

1. 源码是裸名 `x`，不是 `self.x`、`me.x`、`ClassName.x`。
2. 当前函数是 `x` **同方向**的访问器，或在声明类的派生类中覆盖了它（函数名等于 `getter_func` / `setter_func`，当前类是声明类或其子类，静态性与属性一致）。
3. 当前函数不是 lambda。

读和写分别判断：getter 里对值类型属性写 `x.a = 1`，读带 `raw`，回写不带，调用 setter。链中只有裸名这一层可能带 `raw`。

**逐层判断**：路由根的锚点必须等于本层叶子或提交步骤自己的锚点，且该锚点是属性标识符；不能把根上的判断沿链复制。例：`n` 的 setter 里 `other.n = v + 1`（`other: C` 是实例字段），根仍是 `SELF_CONTEXT`，但 `n` 这一层不能带 `raw`，两个对象的 setter 各调用一次 [实测]；`other.values[0]` 的预读同理。`DIRECT_SLOT` 根也可能是局部变量或形参。

**来源信息**：`receiver == "self"` 不能区分来源（显式 `self.x` 写入也归一成它 [源码]）。裸名读取在标识符处理器里直接可知；写入和回写靠路由根：`SELF_CONTEXT` 是裸实例名，`DIRECT_SLOT` 是显式 `self`；静态裸名是 `STATIC_CONTEXT` 且根锚点就是属性本身。现在叶子和提交步骤的 record 不带这项信息，要从根描述传进去（含命名容器的预读和回写）。显式 `self` 的现有 lowering 不变。

**后端**只按参数行事：删除 `isLoadingInsideGetterSelf` / `isStoringInsideSetterSelf`。现有判定有两个问题 [源码]，随删除消失：同类型的其他接收者被当成 `self`；派生类覆盖的访问器里裸 `x` 递归。`"raw"` 只允许用在 GDCC 脚本属性上；静态属性上的 `load_property` / `store_property`（属性解析只按名查找，静态属性没有实例字段 [源码]）、引擎属性、内建类型成员、类型未知的动态接收者，以及 `load_static` 的单例、常量、枚举等一律报错。

带 `"raw"` 访问字段时仍要先把接收者上转为**声明类**的包装类型（可复用 `BackendPropertyAccessResolver` 的上转）。现在的写法按接收者静态类型渲染 `->x`，而派生类结构体把父类字段放在 `_super` 里，生成的 C 无法编译。

`CCodegen` 为实例属性合成的默认访问器必须发 `"raw"`，否则调用自身。

### D4 内部调用按虚方法分派

`load_property` / `store_property` 调用具名访问器时，走与 `call_method` 相同的虚分派，使派生类覆盖生效。现在后端直接调用 `<声明类>_<函数名>` [源码]，对默认访问器没有问题，对可覆盖的具名访问器则是错误的。子类没有更深覆盖时可以静态直调，但要选**最近的实现**。

引擎入口（`set` / `get` / 编辑器 / 场景加载）的分派无需改动：注册走 `renderRegistrationEntry`，被覆盖的方法由引入类注册 `$dispatch` 入口 [源码]。

一个例外：访问器函数名与引擎基类的属性、信号、整型常量或枚举同名时（例如 `CanvasItem` 子类里 `var shown: bool: get = visible`，或函数名为 `NOTIFICATION_READY`），现有规则只给警告，但该方法不会注册到 ClassDB，属性注册随之失败。这项运行期占名检查只在 4.8+ 启用（`entry.c.ftl` 的 `member_db` [源码]），编译期规则对两个目标一样：步骤 9 报编译错误；步骤 10 有了注册用适配函数后改为用适配函数注册。

### D5 按层决定回写

- `FrontendWritableRouteSupport` 的每个回写步骤单独按它写回的值决定（§2.3 第一张表）。元素写回容器、容器写回属性是两层；现在中间命名下标步骤把“重新读容器、写元素、`VariantSetNamedInsn` 写回属性”打包在一起（`SubscriptCommitStep` [源码]），要拆开。
- `VariantRoute` 同时承载动态接收者和静态已知的引擎属性（`poly.polygon[0]`，因为 `FrontendSubscriptAccessSupport` 只让 GDCC 实例容器走 typed 路径 [源码]），不能按路径类型一律门控，要保留来源信息。
- `FrontendWritableTypeWritebackSupport` 中脚本属性上的 `Packed*Array` 改为不回写（方法调用与赋值两条路径）。`reverseCommitWithRuntimeGate` 现在对赋值路径一律按 `GENERIC` 判定 [源码]，只有静态已知的引擎属性层保留这一行为。
- `appendNamedBaseWriteback` 的动态路径加运行期门控。

这修改了现有合同：`InstanceContainerSubscriptCommitStep` 目前无条件回写（`packed_array_implementation.md` §6 称脚本属性与元素路径的回写“冗余无害”）。§2.3 的例子说明它并非无害。

**前缀只读一次。** 现在命名容器在读、写、回写时各自重新读取（`materializeNamedMemberScratch` [源码]）。目标前缀应当只读一次，之后复用；裸名无 getter 的成员在右值之后读活的存储（§2.4）。冻结的前缀值要能跨分支使用：右值或下标里的三元、短路表达式会切到新的 CFG 序列，而现有路由合同要求引用的值在本序列内发布（`validateWritableRouteContracts` [源码]）。做法是把冻结值存到跨序列的槽、在本序列重新取用（或证明定义支配且合流值完整），**不能直接删掉校验**。

### D6 阶段 4 的适配与静态属性

**签名不完全匹配**：`getter_func` / `setter_func` 仍指向用户函数。

- 内部调用点（`load_property` / `store_property` / `load_static` / `store_static` 调用访问器处）：按 §2.5 的转换表检查并转成形参类型，按函数真实返回类型接收，再检查并转成属性类型。丢弃 setter 返回值时用安全的释放路径（`callAssign(..., discardRef())`，不能用 `callVoid`，它会泄漏非 void 结果 [源码]）。
- 引擎注册：`CCodegen` 为这种属性合成一个签名与属性类型一致的适配函数，仅用于 `add_property`。适配函数按同一张表检查和转换后，对真实访问器**走虚分派**（它没有用户方法的虚表槽，不能直接调基类实现）。
- 覆盖函数之间仍须与基类函数签名完全一致（现有虚表规则，`CVtablePlanner.checkGdccOverrideSignature` [源码]）。两个函数各自与属性类型兼容但彼此不同（基类 `float`、子类 `int`）要在前端报错。

**静态属性**：

- `load_static` / `store_static` 目前总是访问存储 [源码]。改为：没有 `"raw"` 且该端有自定义访问器时调用访问器，否则访问存储。调用和类型转换都在这两个指令里完成。
- 静态默认值与初始化器段直接写 backing 变量（`generateStaticInitializersBody` [源码]），不受影响。
- 按 D3，同方向访问器里的裸 `x` 带 `"raw"`；`ClassName.x` 是普通访问，在那里会递归直到栈溢出，与 Godot 一致 [实测]。
- `static var items: Variant` 上的 `items.append(7)` 现在在运行期门控之前就抛异常（静态叶子提升后违反终端合同，`validateStaticWritableRouteTerminalContract` [源码]）。步骤 3 处理：允许所需的单个终端提交进入运行期门控，或对已证明无需写回的调用不生成提交。
- 覆盖静态属性的访问器函数是编译错误（Godot 按访问所用的类或当前实例的类选择函数 [实测]，GDCC 的静态调用是静态绑定的）。

### D7 所有权

访问器是普通函数，参数和返回值沿用现有调用约定。属性字段仍由对象持有；直接访问走现有的字段槽写入语义（`gdcc_ownership_lifecycle_spec.md`）。唯一新增的所有权路径是丢弃非 `void` setter 结果（D6）。

---

## 4. 实施步骤

每一步单独审阅、单独通过测试、可单独合并。编译门（`FrontendCompileCheckAnalyzer`，类别 `sema.compile_check`）决定什么能编译：步骤 1–7 期间拒绝所有自定义访问器属性，之后按形状逐步放开。拒绝点是**属性声明**，因此被拒绝的属性根本不会产出代码，动态访问也无从绕过。

端到端脚本放在 `src/test/test_suite/unit_test/{script,validation}/accessor/`，登记到 `GdScriptUnitTestCompileRunnerTest.EXPECTED_SCRIPT_PATHS`，并为 `accessor/` 增加自己的测试工厂 `compilesAndValidatesAccessorScripts`（只登记路径不会执行脚本）。引擎用例在两个目标上跑：`GDCC_TEST_GODOT_TARGET=4.8.0`（Godot 4.8，API 4.8.0）和 `4.5.1`（Godot 4.5.2，API 4.5.1），配合对应的 `GODOT_BIN`。这两个环境变量不是 Gradle 测试任务的输入，只换它们可能被判为 up-to-date 而不执行；仓库的定向测试脚本不接受 `--rerun`，所以两个目标都直接用 `./gradlew test --rerun --tests "GdScriptUnitTestCompileRunnerTest.compilesAndValidatesAccessorScripts" --no-daemon --info --console=plain`，并确认两次测试工厂都确实执行了。

### 步骤 1：隔离初始化器，拒绝所有自定义访问器（阶段 1）

- 目的：不再静默忽略访问器。
- 改动：
  - 以 `VariableDeclaration` 为根遍历初始化器的地方只走 `value()`，不进入 `accessors()`（例如 `FrontendStatementResolver.resolvePropertyInitializer` 以声明为根、`FrontendBodyOwnerProcedures.walkRootBounded` 只剪 lambda；注解收集、编译门）。实现时逐个列出并检查所有按 `getChildren()` 遍历声明的位置。
  - 编译门为每个访问器报一条错误，锚定在访问器节点上；实例、静态、有无初始化器都要报。
  - 现有脚本 `parameter_assignment/entry_points.gd` 声明了 `var assigned: int: set = store_value`，会被拒绝。把这条绑定移到编译拒绝测试，脚本保留对 `store_value` 直接调用的参数隔离断言；步骤 9 还原绑定。不得跳过整个 `parameter_assignment` 组。
- 仍拒绝：全部。
- 验收：`FrontendCompileCheckAnalyzerTest`：内联/具名、静态、有无初始化器、setter 参数名与成员同名；单端恰好一条、双端恰好两条诊断，没有附带的 `sema.binding` 等误报。`GdScriptUnitTestCompileRunnerTest.compilesAndValidatesParameterAssignmentScripts` 通过。
- 依赖：无。

### 步骤 2：缺少返回路径的诊断

- 目的：消除类型函数走到末尾时的内部异常。
- 改动：`FrontendTypeCheckAnalyzer` 中按 §2.5 的结构规则检查非 `void`、非 `Variant` 的函数与 lambda，报 `sema.type_check`。CFG 同时修正多模式通配（只改 `isUnconditionalCatchAll` 不够）：同一 section 只生成到第一个无条件命中的顶层模式为止；跨 section 用同一判定查找无 guard 的兜底，不只看最后一个；兜底之后的死分支不得留下指向未发布合流节点的边或末尾裸返回。已有显式裸 `return` 诊断或已损坏的根不重复报；不扩成完整 CFG 分析。内联 getter 与访问器的 `-> Variant` 规则在步骤 5 接入。lowering 的异常保留作内部断言。
- 验收：`FrontendTypeCheckAnalyzerTest` 覆盖 §2.5 的各形状（含带 guard 的通配、`var bound`、缺返的 `elif`），以及普通 `-> Variant` 函数不报；`0, _`、`_, 0`、非末尾兜底要在 `FrontendCfgGraphBuilderTest` 和 `FrontendLoweringBodyInsnPassTest` 中走完 CFG 与 body lowering；原会崩溃的最小脚本得到一条诊断。
- 依赖：无。

### 步骤 3：求值顺序与按层回写

- 目的：§2.3、§2.4；D5。对现有无访问器代码的行为修正。
- 改动：
  - `FrontendCfgGraphBuilder`：前缀 → 右值 → 末端下标 → 读当前值 → 运算 → 写入。前缀（含命名容器，静态与 `Variant` 接收者也一样）只读一次；裸名无 getter 的实例成员在右值之后读。冻结值跨分支可用（D5）。
  - `FrontendWritableRouteSupport` 与 `FrontendWritableTypeWritebackSupport`：按层决定回写；脚本属性与元素层的共享值不再回写；动态路径门控（`d.polygon[0] = v` 不再生效）；静态已知引擎属性保持写回。
  - `buildTypeMetaHeadMemberStep`：链首解析为 GDCC 静态属性时，保留 `STATIC_CONTEXT` 根和可提升的 `PROPERTY` 叶（根锚点是类名，属性锚点是成员步骤）；常量、方法引用仍用值根。现在它走值根，`C.p.x += 2`（`p: Vector2`）只改临时值、不发 `store_static` [源码]。
  - 同时放开静态叶子的终端提交合同（`validateStaticWritableRouteTerminalContract`，做法见 D6 末尾静态 `Variant` 一条）：否则上一项会让静态 `Variant` 上的 `C.v.append(7)` 由能用变为抛异常。
- 验收：
  - `FrontendCfgGraphBuilderTest` 按 §2.4 的行断言顺序；右值和下标含三元、短路时路由校验通过。
  - `FrontendLoweringBodyInsnPassTest` 中要求重读和回写的断言改为一次读取、无共享回写；typed 引擎写回、动态引擎不写回、内外两层的结果和次数。
  - 更新 `FrontendWritableTypeWritebackSupportTest.packedCarrierAnswerDependsOnRouteProvenance`（脚本属性、元素层）和 `FrontendWritableRouteSupportTest` 中要求 Packed 脚本属性回写的用例（如 `reverseCommitKeepsPackedScriptPropertyStepForMutatingCallGate`、静态快路径用例）。保留：元素本身写入容器、静态已知引擎 `Packed*Array` 下标写回这两类正例。
  - 端到端（同时建立 `accessor/` 测试工厂）：副作用顺序、§2.4 的活/快照对照、右值与末端下标重绑容器的例子、三元与短路下标；`dictionary_float_key_roundtrip.gd` 一类的 Packed 回归加别名观察和嵌套下标。
  - 普通静态属性（无访问器）：`C.p.x += 2` 后存储值更新；静态 `Variant` 上 `C.v.append(7)` 与裸 `v.append(9)` 得 `[7, 9]`。
  - getter 次数在步骤 8 验证。
- 依赖：无。

### 步骤 4：访问器绑定与签名检查（阶段 2，之一）

- 目的：骨架记录访问器与其函数。
- 改动：`FrontendClassSkeletonBuilder` 解析具名访问器、建内联函数壳并登记签名、设置 `getterFunc` / `setterFunc`、按 §2.5 检查声明兼容和两端兼容（阶段 4 才支持的情形记录下来，由编译门拒绝）。访问器函数带 `...rest`、具名 getter 标注 `-> void`（含 `Variant` 属性）、实例属性配 `static func` 访问器在这里直接报错，任何阶段都不放开；覆盖函数同样检查。覆盖访问器函数的派生类方法做同样检查，并检查默认值未被去掉。**本步不登记可执行入口**：此时还没有作用域和参数，`FrontendSuiteResolver` 会对未知 owner 抛异常。
- 仍拒绝：全部（编译门）。
- 验收：`FrontendClassSkeletonTest`：找不到函数、父类函数、参数个数与默认值、类型不兼容、两端不匹配（对象类型正反两个方向）、表外组合、static 不匹配、先用后声明、同一函数用于两个属性；`...rest`、`Variant` 属性的 `get() -> void`、实例属性配 `static func` 各一例；对每个样例跑完整的 `analyzeForCompile`，只出现预期诊断。
- 依赖：步骤 1。

### 步骤 5：访问器体分析（阶段 2，之二）

- 目的：访问器体和普通函数体一样分析。
- 改动：内联访问器的可执行入口与作用域一起接入：`FrontendInterfacePhase`、`FrontendScopeAnalyzer`、`FrontendVariableAnalyzer`（setter 参数类型取属性类型，getter 返回槽取属性类型）、`FrontendSuiteResolver`、lambda identity、类型检查、缺少返回（含访问器的 `-> Variant`）、循环控制、注解使用、LSP 快照的 suite 查找。新增诊断：
  - §2.1 的 `self.x` 同方向错误。
  - 访问器中会挂起的 `await`。在协程固定点之后按实际函数判断（`FrontendSemanticAnalyzer` 中固定点之后；`FrontendBodyOwnerProcedures` 的协程 owner 映射需要认识内联访问器），不能按 AST 里出现 `await` 就拒绝。
- 仍拒绝：全部。
- 验收：`FrontendScopeAnalyzerTest`、`FrontendVariableAnalyzerTest`、`FrontendSuiteResolverTest`、`FrontendTypeCheckAnalyzerTest`、`FrontendLoopControlFlowAnalyzerTest`：访问器体内的解析、类型错误、缺少返回、`self.x` 允许与拒绝的各形状；`await absi(v)` 允许（可带现有的 `sema.redundant_await` 警告；`abs` 返回 `Variant`，现在按动态调用保守拒绝，保持不变）、直接和间接挂起拒绝、只构造异步 lambda 允许。
- 依赖：步骤 2、4。

### 步骤 6：`"raw"` 参数与虚分派（阶段 3，之一）

- 目的：D3 的指令与后端部分、D4。
- 改动：
  - LIR：四个指令 record 与枚举、`GdInstruction`、`ParsedLirInstruction`、`LirInstructionOps`（序列化）、`HirInstructionReads`、`HirFunctionVerifier`、`HirInsnMemberForms`（HIR 编解码）。
  - 后端：`LoadPropertyInsnGen`、`StorePropertyInsnGen`（及其 `BackendPropertyAccessResolver`）按 D3 处理 `"raw"` 并删除两个自身访问器判定；`LoadStaticInsnGen`、`StoreStaticInsnGen` 接受静态属性上的 `"raw"`（行为同现状）、拒绝其他来源；`CCodegen` 默认访问器发 `"raw"`。
- 单独合并：步骤 7 之前前端不发 `"raw"`。没有自定义访问器时，前端产出代码的行为不变（用户成员不能使用 `_field_init_` / `_field_getter_` / `_field_setter_` 前缀）。手写 LIR 中不带 `"raw"` 的自身访问改为调用访问器。
- 要改的现有测试（手写访问器加 `"raw"`）：
  - `CLoadPropertyInsnGenTest.gdccGetterUsesFieldAccessInsideGetter`、`gdccVariantGetterCopiesBackingFieldByAddress`。
  - `CStorePropertyInsnGenTest.gdccSetterStoresFieldDirectlyInsideSetter`、`gdccVariantSetterCopiesDirectlyIntoBackingField`、`gdccObjectSetterUsesUnifiedLifecyclePath`、`gdccSetterSelfPropertyReassignForRefCountedKeepsFieldLifecycleOrdering`；`setterSelfFastPathShouldNotTriggerWhenOwnerIsParentClass` 改为区分有无 `"raw"`（无：调用父类 setter；有：经 `_super` 写字段）。
  - `LoadStorePropertyInsnGenEngineInheritanceTest.getterSelfOnEngineInheritedClassShouldRunWithObjectLifecycleOrder`、`setterSelfOnEngineInheritedClassShouldRunWithObjectLifecycleOrder` 的手写函数。
  - 保留 `SharedInstructionContractTest.storage()` 原有每个 opcode 一行，另建四个带 `"raw"` 的参数化往返用例，不放进 `cases()`（否则报重复样例）。不带 `"raw"` 的 HIR XML 样例不改。
- 验收：解析与序列化往返（含非法值）、HIR 编解码往返；两级继承链上带 `"raw"` 的直接读写，生成的 C 能编译；实例指令测试（`CLoadPropertyInsnGenTest`、`CStorePropertyInsnGenTest`）覆盖不带 `"raw"` 时访问器内 `self` 也调用访问器、虚分派调用形状；静态指令本步只验合法来源有无 `"raw"` 都访问存储（访问器分派对照在步骤 11）；四个指令覆盖每类非法 `"raw"` 来源（含静态属性上的 `load_property` / `store_property`）；`CCodegenTest` 断言默认访问器带 `"raw"`、不调用自身（`CParameterAssignmentCodegenTest.generatedSetterDoesNotDestroyItsBorrowedValue` 现在发现不了递归，一并加断言）。引擎脚本 `validation/abi/object/nullable_arguments.gd` 直接调用 `_field_setter_stored`，应继续通过。
- 依赖：无（可与步骤 1–5 并行）。

### 步骤 7：前端 lowering（阶段 3，之二）

- 目的：内联访问器能生成正确的 LIR。
- 改动：`FrontendLoweringFunctionPreparationPass`（内联访问器作为 `EXECUTABLE_BODY` 单元）、CFG 构建与 body lowering、`FrontendParameterStoragePlan`；按 D3 为实例属性发 `"raw"`（静态裸名在步骤 11，限定前缀从不带；标识符处理器与写路由；访问器函数取步骤 4 设置的 `getterFunc` / `setterFunc`）；裸实例属性带自定义 getter 时按快照处理（读取带 `"raw"` 时仍读活的存储；静态属性前缀按 §2.4 一律快照）。
- 发射点：`FrontendIdentifierOpaqueExprInsnLoweringProcessor.lower`（裸名读）；`FrontendMemberLoadInsnLoweringProcessor.lower`（显式限定读，不带 `"raw"`）；`FrontendWritableRouteSupport` 的 `materializeLeafReadInto`、`writeLeaf`、`appendReverseCommitStep`、`materializeNamedMemberScratch`、`appendNamedBaseWriteback`。单例与资源加载不带 `"raw"`。
- 仍拒绝：全部。
- 验收：`FrontendLoweringFunctionPreparationPassTest`、`FrontendLoweringBuildCfgPassTest`、`FrontendLoweringBodyInsnPassTest`、`FrontendWritableRouteSupportTest`：`"raw"` 的有无（裸名、`self.x`、反方向、lambda、派生覆盖、非访问器函数；getter 里值类型 `x.a = 1` 读带、回写不带）、裸名带 getter 与不带 getter 的读取时机、setter 参数重新赋值。现有用例不需要改。编译门仍拒绝，测试共享分析结果逐 pass 调用，不开生产旁路。
- 依赖：步骤 3、4、5、6。

### 步骤 8：放开实例属性的内联访问器（阶段 3，之三）

- 目的：第一批可用的自定义访问器。
- 改动：编译门只放开实例属性且访问器全部为内联（另一端缺省）的情形。放开的内联访问器体要进入编译门现有的函数体检查（含嵌套 lambda）；现在 `handleVariableDeclaration` 只走初始化器 [源码]，不做这一步，访问器体里尚不支持的写法会漏到 lowering。
- 仍拒绝：任何具名访问器（含一端内联一端具名）、静态属性。
- 验收：编译门正反用例（含访问器体内放一个当前不支持的写法，得到 `sema.compile_check` 而不进入 lowering）；`accessor/` 端到端覆盖 §2.1–§2.4 中 GDCC 支持且与内联访问器有关的行（含 getter 内 `self.x += 1` 的 get/set 次数、前缀 getter 只调一次），以及其他类访问、子类实例访问、动态访问（`Variant` 接收者的读写与 `obj["x"]`、`set` / `get`，含共享容器原地修改不调 setter、值类型仍回写）、`@export`、`@onready`（含经 `($Child as HpNode).hp` 读内联 getter，getter 返回值与存储值不同，以证明确实调用了）、`RefCounted` 值的释放。两个目标都跑；`Packed*Array` 元素写入在两个目标的**编译产物**上都断言 setter 调用次数为 0。4.5.2 解释器的那次额外调用只记录为差异。
- 依赖：步骤 7。

### 步骤 9：放开实例属性的具名访问器与覆盖（阶段 3，之四）

- 目的：具名访问器、签名完全匹配的情形。“完全匹配”指：getter 声明返回类型等于属性类型，setter 参数声明类型等于属性类型且返回 `void`（属性类型为 `Variant` 时允许省略类型标注）。setter 的唯一参数可以带同类型默认值。派生类覆盖函数同样要求完全匹配。
- 仍拒绝：其他签名（注意 `func set_x(v: int):` 省略 `-> void` 时返回类型是 `Variant`，也要等阶段 4）、额外的可选参数、getter 的可选参数、覆盖签名与基类不一致或去掉默认值（前端诊断）、访问器名与引擎成员同名（D4）、静态属性、静态访问器函数。
- 改动：编译门（具名访问器函数体的 `"raw"` 已由步骤 7 处理）。还原 `parameter_assignment/entry_points.gd` 的 `set = store_value` 绑定，另测经属性赋值分派：先把 `stored` 清零，`target.assigned = 7` 后 `stored == 8`。
- 验收：端到端覆盖：带默认值的 setter（`x = 5` 得 5，直接 `put()` 得默认值）；派生覆盖（引擎 `set`、基类类型访问、内部裸名写继承字段）；基类访问器被子类覆盖后经基类、子类、引擎 `get` 读都得到子类结果，没有更深覆盖时静态直调最近实现；覆盖函数里调用 `super.set_x(v)`（`super` 调用已有 `runtime/virtual/super_method_dispatch.gd`，这里测与属性的组合）；一个函数服务两个属性；直接调用访问器函数。`...rest`、`Variant` 属性的 `get() -> void`、实例属性配 `static func` 在本步放开具名访问器后仍各报编译错误（编译门测试各一例）。两个目标都跑。
- 依赖：步骤 8。

### 步骤 10：较宽松的类型与签名（阶段 4，之一）

- 目的：D6 前半。
- 改动：按 §2.5 做调用点的检查、转换、失败路径与结果丢弃；`CCodegen` 合成注册用适配函数（同时用于 D4 的重名情况）；编译门放开。覆盖函数签名一致性仍按 D6 检查。`obj.p[i]` 的 `p` 已静态解析为 GDCC 实例属性时，即使声明为 `Variant`，命名容器的预读和必要的回写也分别走 `load_property` / `store_property`，下标本身仍按 `Variant` 操作；最终下标和嵌套提交同此规则，真正动态的接收者仍走引擎。现在这类属性走 `VariantGetNamed` / `VariantSetNamed`（`FrontendSubscriptAccessSupport.isResolvedTypedInstanceContainerMember` 排除了 `Variant` [源码]）；步骤 10 若保留这条路由，setter 侧的转换失败只会退出注册适配函数。若复用 typed 路由，除这个判定外，`FrontendWritableRouteSupport` 中两处显式拒绝 `Variant` 容器的检查（typed 实例容器的下标叶子与 `InstanceContainerSubscriptCommitStep`）也要改。
- 验收：`CCodegenTest`、后端指令生成器测试；端到端：无类型 `set(v)`、`float` → `int` 正负小数、装拆箱、无返回类型 getter、非 `void` setter（含返回 `RefCounted` 不泄漏）、父类 → 子类参数（子类、`null`、活的非 `B`）、`Array[int]` → `Array` 允许、表外声明组合编译错误、未标注 getter 返回表外类型和 `Variant(Array)` → `Packed*Array` 运行期失败、`Variant` 属性上 `String` 给 `int` 参数失败。转换失败按四个入口分别验收（内部读、内部写、引擎 `get`、引擎 `set`）：访问器执行次数、后续语句是否执行、返回值。`var p: Variant = Vector2.ZERO: set = put`、`put(v: int)` 时 `self.p[0] = 3.0`：回写转换失败，setter 不执行，赋值所在函数返回默认值。访问器名与引擎属性、整型常量同名时 `get` / `set` 可用。覆盖场景两条入口都断言得到子类结果：基类 `var n: int: set = put`、`put(v: float) -> void`，子类同签名覆盖，经基类类型变量写和引擎 `o.set("n", 5)`。放宽签名后，`...rest`、`Variant` 属性的 `get() -> void`、实例属性配 `static func` 仍各报编译错误（各一例）。
- 依赖：步骤 9。

### 步骤 11：静态属性（阶段 4，之二）

- 目的：D6 后半。
- 改动：`LoadStaticInsnGen`、`StoreStaticInsnGen`、静态复合与容器回写（D5，链首路由已在步骤 3 修正，预读和回写不带 `"raw"`）、前端对静态裸名按 D3 发 `"raw"`（限定前缀从不带）、编译门放开静态属性的内联与具名静态访问器；覆盖静态访问器、实例函数访问器报错。
- 验收：`CLoadStaticInsnGenTest`、`CStoreStaticInsnGenTest`（含有无 `"raw"` 的分派对照）、`FrontendLoweringBodyInsnPassTest`；带访问器的静态 `p: Vector2` 上 `C.p.x += 2`：getter 一次、setter 一次、存储值更新；端到端：`x`、`ClassName.x`、子类名访问、实例访问、访问器内裸名（lowering 测试另断言同方向的 `ClassName.x` 不带 `"raw"`）、静态初始化不调用 setter；`static var items: Variant = []` 上 `items.append(7); C.items.append(9)` 得 get 2 次、set 0 次、`[7, 9]`；限定调用的类型转换（`-> float` getter 给 `int` 属性得截断值）和转换失败；静态访问器函数放开后，实例属性配 `static func` 仍报错，静态访问器的 `...rest` 与 `Variant` 属性的 `get() -> void` 也报错（各一例）。两个目标都跑。
- 依赖：步骤 10。

---

## 5. 风险

- 热重载与场景加载通过注册的 setter 恢复值，setter 的副作用会执行（`hot_reload_implementation.md`、`explicit_c_inheritance_layout_contract.md`）。
- 编辑器中（非 `@tool` 脚本）GDScript 与 GDCC 扩展类是否执行访问器、两者是否一致 [待验证]，步骤 8 时检查。
- 手写或外部生成的 LIR 若靠“访问器内 `self`”直接访问字段，步骤 6 之后会递归。
- 步骤 3 改变现有代码的求值顺序和回写，会影响现有 CFG 与 lowering 测试的期望。
- 步骤 1 的遍历点如果漏掉一处，访问器体仍可能混入初始化器分析；测试要覆盖 setter 参数名与类成员同名的情形。

---

## 6. 完成后要更新的文档

- `frontend_static_var_implementation.md`：静态访问器不再排除；访问器合成与 load/store 规则。
- `frontend_annotation_implementation.md`：访问器上的注解处理现状。
- `frontend_property_init_lowering_implementation.md`：初始化直接写存储的合同改为引用本文结论。
- `frontend_rules.md`：`_field_getter_` / `_field_setter_` 也用于内联访问器。
- `frontend_complex_writable_target_implementation.md`：按层回写与求值顺序。
- `frontend_type_check_analyzer_implementation.md`：原写明不做 missing-return 分析。
- `frontend_lowering_cfg_pass_implementation.md`：typed fallthrough 的说明。
- `backend/load_store_property_implementation.md`、`backend/load_static_implementation.md`：`"raw"` 的语义与限制、虚分派、静态访问器调用。
- `doc/gdcc_low_ir.md`：四个指令的可选 `"raw"` 参数。
- `backend/hir_shared_instruction_implementation.md`：HIR 指令字段。
- `backend/packed_array_implementation.md` §2、§6：脚本属性与元素路径不再回写，动态路径按 4.8。
- `backend/hir_old_verifier_behavior.md`：访问器签名合同与静态访问器。
- 本计划内容归入对应实现文档后删除。
