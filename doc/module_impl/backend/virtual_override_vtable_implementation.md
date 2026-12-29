# GDCC 虚函数覆写 / vtable / CALL_SUPER_METHOD 实现

## 0. 文档状态

- 状态：**已实施，长期事实源**。vtable 规划与 C 布局、实例初始化、engine virtual 父类转发、`CALL_METHOD` 多态分发、`CALL_SUPER_METHOD`（后端 + 前端 super 语法）全部落地。
- 本文只描述当前代码事实与长期合同，不记录实施过程；修改相关代码时必须同步修订本文。
- 关联文档：
    - `doc/module_impl/frontend/frontend_super_call_implementation.md`：前端 super 语法合同（绑定 / 语义 / lowering）。
    - `doc/module_impl/backend/explicit_c_inheritance_layout_contract.md`：wrapper `_super` 偏移 0 嵌入布局与禁裸 cast 合同。
    - `doc/module_impl/backend/hot_reload_implementation.md`：recreate 必须重写本代 `_vtable`。
    - `doc/module_impl/backend/call_method_implementation.md`：`CALL_METHOD` 分派模式总表。
    - `doc/module_impl/frontend/frontend_engine_virtual_override_implementation.md`：engine virtual 覆写的前端精确签名合同。
    - `doc/gdcc_low_ir.md`：`call_super_method` 指令语义。
    - `doc/module_impl/frontend/superclass_canonical_name_contract.md`：canonical 类名与模块边界。
    - [多版本 Godot 编译目标](multi_godot_target_implementation.md)：ClassDB 名称约束与运行时注册。

## 1. 术语与角色定义

- **polymorphic method**：GDCC 类 `C` 的实例方法 `m` 是 polymorphic，当且仅当模块内存在 `C` 的真后代类声明了同名且签名兼容（§2）的实例方法。只有 polymorphic 方法占 vtable slot。
- **slot / introducer / final overrider**：slot 是一个 polymorphic 方法的 vtable 身份，由首次需要它的类（introducer）引入；某类的 slot 条目指向 final overrider——从该类沿链向上到 introducer 之间最近的非排除声明。
- **层级（hierarchy）**：一个 GDCC 根类（直接继承 engine 类的类）及其模块内全部后代。
- 角色谓词（全文只允许用这套词汇描述类的 vtable 角色）：
    - `slotted(C)`：`slots(C)` 非空（含继承 slot）；
    - `introducesSlot(C)`：`C` 自己追加了至少一个新 slot；
    - `pass-through(C)`：slotted 但既不引入也不覆写任何 slot；
    - **旁支（side branch）**：层级含 slot 但 `!slotted(C)`；**整层无 slot**：层级无任何 slot。旁支与整层无 slot 都不得称为 pass-through。
- **两条 `_super` 链严格互斥**（混淆会生成不存在的成员访问）：

| 链 | 成员类型 | 是否跳过非 introducer 类 | 用途 |
|---|---|---|---|
| wrapper `_super` | 永远是**直接父类** wrapper | 否 | 结构体嵌入、accessor 取根 `_vtable` 字段、fat self 上行 |
| vtable `_super` | **最近 introducer 祖先**的 vtable typedef | 是 | vtable typedef 前缀嵌入、slot 继承 |

## 2. vtable 规划合同（`CVtablePlanner`）

`src/main/java/gd/script/gdcc/backend/c/gen/CVtablePlanner.java`：纯分析（不发射 C），构造期完成全部规划并 fail-fast；经 `CGenHelper.vtablePlanner()` 暴露只读查询。

- **GDCC↔GDCC 签名兼容**（`checkGdccOverrideSignature`，不复用 `VirtualMethodInfo.checkOverrideSignature`——后者不查 coroutine 且只跳单侧 self）：两侧均非 static / hidden / lambda；vararg 形状一致；coroutine 标记一致；各自去掉 leading `self` 后参数个数、参数类型、返回类型**严格相等**（类型等值，不用 assignability）。协变返回放宽属未来工作。
- **排除项**：`_init`、static、hidden、lambda 方法不占 slot、不参与 polymorphic 判定、不触发冲突；排除声明会**断开覆写链**（其下同名方法视为全新声明，不是覆写）。
- **fail-fast（D1）**：后代声明同名但签名不兼容的未排除实例方法 → `CodegenException`（含两类名与方法名），因为该声明否则会被装进祖先 slot 并按错误签名调用。具体（非 abstract）类的继承 slot 最终无实现 → `CodegenException`；abstract 类自身保留 `NULL` 条目。排除声明断开覆写链后，更深的同名 polymorphic 新声明若与仍存活的继承 slot 撞名 → `CodegenException`（同一 vtable struct 不能有两个同名字段，须改名其一）。继承环 → `IllegalStateException`。
- **容错规则**：GDCC 父边仅当父类**同时**在模块列表与 `ClassRegistry` 中注册时才承认；否则该类按**层级根**处理（继承前缀为空，不抛错——自身仍可因模块内真后代覆写而引入 slot）。生产路径在 `CCodegen.prepare` 先注册整个模块，但大量测试直接 `new CGenHelper(...)`，registry 不完备。
- **slot 分配**（按 base-before-derived 序逐类）：`slots(C)` 以 `slots(parent)` 的有序拷贝为前缀（前缀兼容由此保证）；兼容覆写复用继承 slot；polymorphic 新声明按声明顺序追加。兄弟分支诱导的继承 slot 必须留在 pass-through 类上——不得改写成"只保留本类子树用到的 slot"，否则旁支实例会以 `NULL` 表值被间接调用空解引用。
- **调用点谓词**（`isPolymorphicCall(receiverTypeName, methodName)`）：receiver 静态类型 `T` 的模块内**真后代**覆写该方法时才需要间接分发。它同时覆盖去虚条款：`T` 是最终覆写者（无真后代再覆写）→ 直调。两个不得用作闸门的谓词：`m ∈ slots(O)` 过宽（兄弟分支与最终覆写者都携带继承 slot）；`O` 的后代覆写 `m` 过宽（receiver 静态类型已收窄到 `T` 的子树）。
- **单向蕴含不变量**：`isPolymorphicCall(T, m)` 命中 ⇒ `findVtableSlot(O, m)` 必非空（`O` 是从 `T` 出发的最近声明者）；反向不成立，**禁止用 `findVtableSlot` 命中充当间接分发闸门**。
- 完备性依据：GDCC 类的父类只能是同模块 GDCC 类或 engine 类，模块内后代闭包即全部可能覆写者。

## 3. vtable C 布局与方法注册

`entry.h.ftl` 定义表类型，`entry.c.ftl` 生成实例和适配函数。只有引入 slot 的类拥有 `gdcc_<C>_vtable` 类型和 `<C>_class_vtable` 访问器。表的首成员按值嵌入最近引入者祖先的表，继承的 slot 保持原有偏移。访问器沿 **wrapper** 的 `_super` 链读取根段的 `const void* _vtable`，得到当前引入者对应的前缀。

### 3.1 一个 slot，两列入口

两列由同一个 `CVtablePlanner` 条目生成，选择同一最终覆写者；抽象空位两列均为 `NULL`。

| 字段 | 调用方 | 内容 |
|---|---|---|
| `m_<方法>` | gdcc 内部的多态调用（§6） | 引入者签名的函数指针。引入者自己的实现可直接填入，覆写实现通过 trampoline 适配。协程使用 start thunk。 |
| `b_<方法>` | ClassDB 的 `$dispatch` | 指向最终覆写者 `$bound` 的 `const gdcc_bound_entry*`，包含 `call_func`、`ptrcall_func` 和对应的 `userdata`。 |

`gdcc_<D>_vslot_<方法>` 将引入者的 fat self 转为覆写类 `D` 的 fat self。该转换依赖 [wrapper 首成员布局](explicit_c_inheritance_layout_contract.md)。发射顺序为基类在前、派生类在后，保证派生表能引用祖先定义的 trampoline。

引入 slot 的类创建自己的表实例。只覆写的类用最近引入者的表类型创建新实例；pass-through 类直接共享最近非 pass-through 祖先的表实例。

### 3.2 ClassDB 注册

- 引入者按声明签名注册 `$dispatch`，覆写者不重复注册。子类可继承该方法，但只查询本类的方法清单时看不到覆写声明。
- `$dispatch` 按实例读取 `b_<方法>`，将实参交给最终覆写者的 `call_func` 或 `ptrcall_func`。参数校验、默认值和协程包装属于该实现。
- 无 slot 的可绑定方法直接注册 `$bound`。构造器 `_init` 不作为普通方法注册；若它同时覆写原生虚函数，仍有供引擎回调使用的绑定入口。

包装函数如何取得方法的默认值见[默认值绑定](godot_binding_implementation.md#gdcc-注册方法的参数默认值绑定合同)。

## 4. 实例创建与 `_vtable` 初始化

`<C>_class_create_instance`（`entry.c.ftl`）在 `godot_mem_alloc` 之后、POSTINITIALIZE 通知（触发用户 `_init` 的构造链）之前写入 `_vtable`，保证 `_init` 内的虚调用已经走有效表。四分支（与角色谓词一一对应，RHS 由 `CGenHelper.renderVtableFieldInitExpr` 给出）：

1. 整层无 slot → 根类无 `_vtable` 字段，不生成赋值；
2. 旁支 → 写 `NULL`（命中 slot 的调用其 introducer 必 slotted，本类实例的方法解析不会落到任何含 slot 的 owner，NULL 永不被读）；
3. `slotted(C)` 且（引入或覆写）→ 写 `&gdcc_<C>_vtable_inst`；
4. pass-through → 写最近非 pass-through 祖先解析到的同一表值（**禁止写 NULL**：该实例经祖先静态类型间接调用时会真实读取此字段）。

字段访问链沿 **wrapper 链**求值（镜像 `_set_object_ptr` 递归）。每个类的 create_instance 写入**按本类解析**的表值——实例化哪个类就由哪个类的 create_instance 执行，父类 create_instance 不参与。`<C>_class_recreate_instance` 必须用同一 `renderVtableFieldInitExpr` 写入本代静态表；pass-through 同样禁止写 `NULL`。

### 4.1 限制：父类 `_init` 中不能读写子类字段

有效的虚表不代表子类字段可用。父类 `_init` 里调用被子类覆写的方法时，执行的是子类实现，但该方法（及它调用的代码）**不得读写子类的实例字段**。编译器不检查这一点。

原因（`entry.c.ftl`）：`<C>_class_constructor` 先递归执行父类构造器（包括父类 `_init`），返回后才首次写入本类字段；`godot_mem_alloc` 不清零内存。

```gdscript
class Base:
    func _init() -> void:
        setup()

    func setup() -> void:
        pass

class Child extends Base:
    var text: String = "ready"

    func setup() -> void:
        print(text)  # 错误：Child.new() 执行到这里时 text 尚未写入
```

## 5. 引擎虚回调

引擎从实例的最派生扩展类取得回调。查找和调用分开进行，不经过 ClassDB 的 `$dispatch`：

1. `<C>_class_get_virtual_with_data` 按名选择本类的虚函数入口。未命中时沿 GDCC 父类逐级查找，到原生父类边界返回 `NULL`，由引擎处理。
2. 查找结果是 `gdcc_bound_entry` 的地址。所有类共用 `gdcc_class_call_virtual_entry`，由它将入口中的 `userdata` 和引擎参数交给 `ptrcall_func`。

通常查找返回 `$bound`。[非 `@tool` 类的帧回调](../frontend/frontend_annotation_implementation.md#56-tool-帧循环-gate-合同)和 [onready 组合入口](onready_class_implementation.md)使用专门的 `$virtual`，把引擎回调行为与显式调用分开。

## 6. `CALL_METHOD` 多态分发合同

落点：`src/main/java/gd/script/gdcc/backend/c/gen/insn/CallMethodInsnGen.java`（`emitKnownSignatureCall` / `emitPolymorphicCall`）、`CBodyBuilder`（`callVoidVtableSlot` / `callAssignVtableSlot` / `requireVtableSlotCalleeExpr`）、`CGenHelper.isPolymorphicCall` / `findVtableSlot` / `renderVtableSlotCalleeExpr`。

- **闸门**：`resolved.mode() == GDCC && !resolved.isStatic() && helper.isPolymorphicCall(receiverVar.type(), methodName)`，且必须位于 coroutine 分流**之前**（polymorphic coroutine slot 也走 vtable）。static 经实例语法调用维持 warn 直调，不查 vtable；ENGINE / BUILTIN / 动态路由完全不变。
- **间接路径**：
    1. receiver 物化**一次**为 slot **introducer** `I` 的 fat self 临时变量（`renderReceiverValue` 复用既有 `_super` 链安全 upcast；`I` 是 receiver 静态类型的祖先，assignable 恒成立）——避免 callee 与首参双重求值，且 slot 函数指针的 self 是 `I` 的 fat 类型，owner/子类 fat 无法通过 C 类型检查；
    2. callee 表达式 `<I>_class_vtable($vt_recv.ptr)->m_<method>`：accessor 与 slot 成员同在 introducer 层段，调用点**不做任何 vtable `->_super` 导航**；
    3. 缺参补全 / vararg / 结果写入复用直调共享流程，首参为 `$vt_recv`；实例 `default_value_func` 仍收**原始 receiver** 按 **owner** 类型渲染（缺省参数属于静态解析出的 owner 签名）；
    4. coroutine 命中后走 start thunk 间接变体，结果目标仍是 `compiler::GdccCoroState`。
- **`CBodyBuilder` vtable slot API**：callee 由 `requireVtableSlotCalleeExpr(slot, vtRecv, args)` 内部构造并 fail-fast 校验（`vtRecv` 必须承载 introducer fat 类型、调用首参与 `vtRecv` 为同一对象）——调用者只提供 slot 与物化 temp，callee 与首参单一来源派生。与 `callVoid`/`callAssign` 的差异仅两点：不做 `recordUsedGodotBindingCall`（callee 是 vtable 槽成员表达式而非 `godot_*` binding 符号）；对象返回按内部 FAT_PTR 产物处理（vtable 槽指向内部 GDCC 函数，等价于直接 GDCC 调用的 `PtrKind.FAT_PTR` 路径）。
- receiver→introducer 的 fat upcast helper 经 `CObjectFatPtrCollector` 既有通道收集（receiver 静态类型与 introducer 类型都是模块类/变量类型），无需专门机制。
- 去虚正确性锚点：最终覆写者 receiver 直调；兄弟分支 receiver 直调（slot 存在但调用点不间接）；pass-through 实例经祖先静态类型间接调用读共享表值，不空解引用。

## 7. `CALL_SUPER_METHOD` 合同

落点：`src/main/java/gd/script/gdcc/backend/c/gen/insn/CallSuperMethodInsnGen.java`、`BackendMethodCallResolver.resolveSuper`；前端合同见 `doc/module_impl/frontend/frontend_super_call_implementation.md`。

- **词法 super**：前端通过 `ReductionRequest.bindingLookup` 识别尚未写入稳定表的 `super` 绑定。`resolveSuper` 从词法当前类的直接父类开始解析，接收者仍是当前实例。
- **词法解析入口**（前后端共用，目标零漂移）：`ScopeMethodResolver.resolveNearestDeclaredInstanceMethod` 沿父链向上，**遇到第一个声明该方法名的 owner 即停止**，仅在该 owner 的候选内做参数匹配；参数不适用的近端声明必须报错，不得跳过它绑定参数恰好适用的远端声明（Godot `get_function_signature` 的 stop-at-first-declarer 语义）。普通链式实例解析（`resolveInstanceMethod`）是"先按参数适用性过滤、再按 owner 距离取最近"，**不得**用于 super。
- **fail-closed**（编译期错误，不做运行时回退）：`DynamicFallback` / `Failed`（含无父类、父链缺方法）→ `invalidInsn`；解析到 static 目标 → `invalidInsn`（super 是实例语义，比 `CALL_METHOD` 的 warn 更严）；`super._init` 由共享 resolver 的 constructor-route 守卫拒绝（GDCC 构造器自动链式调用父类 `_init`，显式调用会双跑）。前端同样 fail-closed，且不产生 `super(...)` 显式构造调用形态。
- **生成**（`CallSuperMethodInsnGen`，注册于 `CCodegen.INSN_GENS`）：GDCC owner → 共享发射器直调 `<Owner>_<m>`，**永不查 `isPolymorphicCall`、不走 vtable**（super 固定父类实现，即使目标持有 polymorphic slot）；ENGINE owner → exact engine helper；coroutine owner → start thunk 直调（static coroutine 异常 IR 守卫与 `CALL_METHOD` 一致）。receiver（`$self`）经 `renderReceiverValue` 沿 `_super` 链 upcast 到 owner；缺参补全 / vararg / void / 结果写入与 `CALL_METHOD` 零差异复用。共享发射器 `emitResolvedCall` 约定 super 路径 `indirect == null`，禁止在该共享流上加 vtable 闸门。
- lowering 侧不变量：super receiver 恒为当前类 `self` 别名（链式 = super 标识符 opaque 物化，裸调用 = 隐式 self 槽），无逆提交 writeback；lambda 内 super 捕获 enclosing self。

## 8. 命名与符号注册合同

命名分两层（冻结，与 `gdcc_facing_class_name_contract.md` 的既有分层一致）：

| 层 | 类名分量 | 适用符号 | 例子（inner class `Outer__sub__Inner`） |
|---|---|---|---|
| Godot / identity / wrapper | **raw canonical**（含 `__sub__`，与 `struct <Class>`、`<C>_object_ptr` 同层） | vtable typedef / 实例 / accessor / trampoline / `_vtable` 字段 | `gdcc_Outer__sub__Inner_vtable`、`Outer__sub__Inner_class_vtable` |
| fat_ptr / upcast helper | **`cIdentifier()` 归一**（连续下划线折叠），一律经 `helper.renderObjectFatPtrStorageType(...)` 渲染，禁止手写拼接 | slot 签名 self 类型、trampoline 体内 fat 类型、`$vt_recv` 声明类型 | `gdcc_Outer_sub_Inner_fat_ptr` |

| 符号 | 形态 | 说明 |
|---|---|---|
| vtable 类型 | `gdcc_<C>_vtable` | typedef，compiler 前缀 |
| vtable 实例 | `gdcc_<C>_vtable_inst` | `static const` |
| accessor | `<C>_class_vtable(<C>* self)` | 仅引入 slot 的类生成 |
| trampoline | `gdcc_<D>_vslot_<m>` | `static` |
| 结构体字段 | `_vtable` | 根类，`const void*` |
| slot 字段 | `m_<方法>`、`b_<方法>` | 只在引入者的表中声明 |
| 实现入口 | `<C>_<方法>$bound` | 方法所属类的包装函数和 userdata |
| ClassDB 分派入口 | `<I>_<方法>$dispatch` | 引入者生成，配套 `_call`、`_ptrcall` |
| 虚回调专用入口 | `<C>_<方法>$virtual` | 仅 §5 两类适配，配套 `_ptrcall` |

`CCodegen.validateFileScopeSymbolsDisjoint` 按生成条件登记上述入口和适配函数，并保留 `gdcc_bound_entry`、`gdcc_class_call_virtual_entry`、`gdcc_class_member_taken`。合成的默认值函数与绑定入口共用文件级命名空间。

## 9. 回归测试基线

- `CVtablePlannerTest`、`CVtableCodegenTest`：slot 分配、前缀布局、两列的最终覆写者、抽象空位及协程。
- `CBoundEntryCodegenTest`、`CBoundEntryRuntimeTest`、`CCodegenTest`：单次注册、入口符号、父类查找、虚 `_init`、帧回调和默认值。
- `CallMethodInsnGenTest`、`CallSuperMethodInsnGenTest`、`CallSuperMethodInsnContractTest` 及前端 super 测试：内部多态调用与词法 `super`。
- `GdScriptUnitTestCompileRunnerTest` 的 `runtime/virtual/` 夹具覆盖继承和混合分派，`dispatch_from_script_static_type.gd` 验证解释器通过父类静态类型调用子类方法。`GodotEditorHotReloadIntegrationTest` 覆盖重载后引入者变动。

## 10. 已知限制与非目标

- 跨 GDCC module 的父类不支持（`superclass_canonical_name_contract.md`）。
- 运行时挂载的 GDScript 子类覆写不进入编译期 vtable。`Object.call()` 可以先命中脚本实例；gdcc 静态解析的直调和 `m_` 列调用只考虑模块内的实现。
- 无 `final` / 禁止覆写语义（类型系统未定义）。
- 引擎非虚方法不进入虚回调通道。与引擎成员重名时的诊断和注册规则见[多版本目标](multi_godot_target_implementation.md)。
- `super(...)` / `super._init(...)` 显式父类构造调用不支持，GDCC 构造器自动链式调用父类 `_init`。

## 11. 后续扩展接缝（abstract 方法的脚本动态覆写）

若未来允许 GDCC abstract 方法被运行时 GDScript 脚本子类动态覆写（落地时另立文档），既有接缝与已知冲突：

- **已有接缝**：vtable 间接调用点（所有 polymorphic 调用统一走 `<I>_class_vtable(...)->m_x(...)`，是唯一拦截点）；trampoline 层（每（覆写类 × slot）一对，是把下行转型换成动态分派的天然位置）；abstract slot 的 `NULL` 条目（脚本桥 trampoline 的安装位——脚本子类实例仍走抽象类的 create_instance，`_vtable` 指向抽象类表，届时该条目不得为 NULL）；engine 侧动态调用（`Object::call` 优先查 script instance）天然能到达脚本覆写。
- **已知冲突（落地时必须修改，无预留开关）**："具体类 + 未实现 abstract slot → planner fail-fast"规则会拒绝"实现由脚本提供"的程序，届时改为生成脚本桥 trampoline（经 `godot_Object_call` 分派，未 attach 脚本时报运行时错误）；polymorphic 判定（需模块内真后代声明）对 abstract 方法要放宽为"abstract 方法恒视为 polymorphic"；脚本覆写不进入 vtable 的边界只覆盖普通方法，该特性是对 abstract 方法的最小开口。
