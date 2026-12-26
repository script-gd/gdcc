# 显式 C 继承布局合同

> 本文档作为 backend 显式 C 继承布局实现的长期事实源。  
> 只保留当前代码已经落地的合同、约束、测试锚点、长期风险与工程反思，不记录阶段性实施流水账。

## 文档状态

- 状态：Implemented / Maintained
- 范围：
  - `src/main/java/gd/script/gdcc/backend/c/**`
  - `src/main/c/codegen/**`
  - `src/test/java/gd/script/gdcc/backend/c/**`
- 更新时间：2026-09-06
- 上游对齐基线：
  - Godot ClassDB 继承关系决定 source-visible / runtime-visible 继承层级
  - GDExtension extension instance 回调会把同一个实例指针传给 GDCC 父类/子类方法路径
- 关联文档：
  - `doc/gdcc_c_backend.md`
  - `doc/module_impl/backend/call_method_implementation.md`
  - `doc/module_impl/backend/cbodybuilder_implementation.md`
  - `doc/module_impl/backend/backend_ownership_lifecycle_contract.md`

## 当前最终状态

### 核心实现落点

- GDCC wrapper struct 布局：
  - `src/main/c/codegen/template/entry.h.ftl`
- per-class object pointer helper 与 create/bind 链路：
  - `src/main/c/codegen/template/entry.c.ftl`
  - `src/main/c/codegen/include_common/gdcc/gdcc_helper.h`
- 模块类 base-before-derived 拓扑顺序（struct 定义与 ClassDB 注册共用）：
  - `src/main/java/gd/script/gdcc/backend/c/gen/CCodegen.java`
    - `computeInheritanceClassOrder(...)`
    - `computeStaticInitClassOrder(...)`
- 最近 native ancestor 解析与 helper 符号渲染：
  - `src/main/java/gd/script/gdcc/backend/c/gen/CGenHelper.java`
    - `resolveNearestNativeAncestorName(...)`
    - `renderGdccObjectPtrHelperName(...)`
- GDCC/Godot 对象指针表示转换与 GDCC 上行转换：
  - `src/main/java/gd/script/gdcc/backend/c/gen/CBodyBuilder.java`
    - `convertPtrIfNeeded(...)`
    - `valueOfCastedVar(...)`
- `CALL_METHOD` receiver / owner 转换：
  - `src/main/java/gd/script/gdcc/backend/c/gen/insn/CallMethodInsnGen.java`

### 当前已锁定的实现结论

- GDCC 类 wrapper 使用显式 `_super` 链：
  - 根 GDCC 类直接持有 `GDExtensionObjectPtr _object`
  - 非根 GDCC 类的首字段是父类 wrapper：`Parent _super`
- 父类子对象必须位于偏移 0，保证从 GDCC 子类到 GDCC 父类的 C-level 上行路径可证明。
- GDCC -> Godot object pointer 转换必须通过 per-class helper：
  - `<Class>_object_ptr(<Class>* self)`
  - `gdcc_object_to_godot_object_ptr(value, <Class>_object_ptr)`
- GDCC 子类不保证存在直接 `_object` 字段，任何新代码都不能重新依赖 `self->_object` 作为通用对象指针访问方式。
- `*_class_create_instance(...)` 构造最近 native ancestor，不构造直接 GDCC 父类。
- `godot_object_set_instance(...)` 与 `godot_object_set_instance_binding(...)` 只在最派生 GDCC 创建路径执行一次。
- 普通 GDCC 上行转换生成可证明的 `_super` 链。以下适配点依赖偏移 0 的 wrapper 布局，不是通用的类型转换：
  - [vtable](virtual_override_vtable_implementation.md) 的 `m_` 列由 trampoline 将引入者的 self 下转为最终覆写者。`b_` 列的 `$dispatch` 只把 `p_instance` 作为引入者指针读取表，原指针交给选中的 owner wrapper 构造 fat self。
  - 引擎虚回调同样保留原始 `p_instance`。`_ready$virtual` 的专用 `ptrcall` 适配器将它作为当前类 wrapper 传入组合函数。
  - [onready](onready_class_implementation.md) 内部有三处 wrapper 转换：根适配器转到实际类、按需初始化转到物理根、组合函数转到用户 `_ready` 的声明类。
- `CALL_METHOD` 在 GDCC 子类 receiver 调用 GDCC 父类 owner 方法时，必须复用上述安全上行路径，不能退回裸 C cast。
- `entry.h` 的 wrapper struct 定义与 `entry.c` 的 ClassDB 注册都按模块继承拓扑 base-before-derived 生成（`inheritanceOrderedClassDefs`），不直接使用原始 `module.classDefs` 顺序；module 顺序由源文件顺序决定，可以是 derived-first。

## 长期合同

### 1. wrapper 布局合同

- 根 GDCC 类 struct 继续直接包含 `_object` 字段。
- 非根 GDCC 类 struct 的第一个字段必须是父类 wrapper，字段名固定为 `_super`。
- `_super` 字段必须保持首字段位置，不能被调试字段、metadata 字段或当前类字段挤到后面。
- 根段额外持有两个共享字段（派生类经 `_super` 链访问，不得逐派生类各放一份）：
    - `const void* _vtable`（仅当整个继承层级含至少一个 vtable slot 时存在；见 `virtual_override_vtable_implementation.md`）。
    - `uint8_t _gdcc_flags`（恒存在）：共享生命周期位域——bit0 为热重载 exactly-once 析构守卫（字面 `1` 读写，`& 1` / `|= 1`），bit1 `GDCC_FLAG_ONREADY_DONE`、bit2 `GDCC_FLAG_CTOR_COMPLETE`、bit3 `GDCC_FLAG_HAS_ONREADY` 为 onready 状态位；访问经 `_super` 链表达式（`CGenHelper.renderGdccFlagsAccessExpr` / `renderDestructedFlagAccessExpr`，与 vtable 字段访问同一模式），见 §8 与 `onready_class_implementation.md`。
- 当前类字段继续放在当前 wrapper 层；父类字段访问必须通过 `_super` 链或父类 helper。
- 任何修改 struct 模板的变更都必须同时验证：
  - 多级继承前缀布局仍稳定
  - per-class object pointer helper 仍能从任意子类层取到根 `_object`
  - GDCC 子类调用 GDCC 父类方法时不需要裸 cast

### 2. object pointer helper 合同

- 每个 GDCC 类必须生成：
  - `<Class>_object_ptr(<Class>* self)`
  - `<Class>_set_object_ptr(<Class>* self, GDExtensionObjectPtr obj)`
- 根类 helper 直接读写 `self->_object`。
- 子类 helper 必须沿 `_super` 链委托到父类 helper。
- GDCC -> Godot object pointer 转换固定通过：
  - `gdcc_object_to_godot_object_ptr(value, <Class>_object_ptr)`
- 禁止新增对旧式“所有 GDCC wrapper 都有直接 `_object` 字段”假设的依赖。
- helper 是指针表示转换边界，不承担 ownership transfer；retain/release 规则继续由 `backend_ownership_lifecycle_contract.md` 约束。

### 3. instance 创建合同

- `*_class_create_instance(...)` 必须用最近 native ancestor 调用 `godot_classdb_construct_object2(...)`。
- 最近 native ancestor 的定义是：沿 GDCC 继承链向上查找第一个非 GDCC 父类。
- 祖先解析必须 fail-fast：
  - 继承链循环
  - 父类定义缺失
  - 找不到任何 native ancestor
- 创建路径顺序保持：
  1. construct native object
  2. allocate GDCC wrapper
  3. set object pointer through `<Class>_set_object_ptr(...)`
  4. initialize `_vtable` field when the hierarchy carries slots
  5. explicitly init the root `_gdcc_flags` byte（`godot_mem_alloc` 不置零）：链事实为真写 `GDCC_FLAG_HAS_ONREADY`，否则写 `0`
  6. bind extension instance
  7. bind instance binding
  8. send post-initialize notification when required
- extension instance / binding 绑定只属于最派生创建路径；父 wrapper 作为子对象存在，不再单独创建或重复绑定。

### 3.1 热重载 recreate 合同（`hot_reload_implementation.md`）

- 每个可创建类（含隐藏的协程状态类——引擎无豁免，缺一整个扩展被禁 reload）必须生成 `<C>_class_recreate_instance(void* p_class_userdata, GDExtensionObjectPtr p_object)` 并填入 creation info 的 `recreate_instance_func`。
- recreate 语义（引擎 `Object::reset_internal_extension` 将返回值直接赋给 `_extension_instance`）：
    - **必须 `return self`（wrapper 指针）**，禁止 `return p_object`。
    - 做：分配 wrapper → `<C>_set_object_ptr(self, p_object)` → 写 `_vtable`（与 create 共用 `renderVtableFieldInitExpr`——重绑到本代静态表）→ `_gdcc_flags = GDCC_FLAG_CTOR_COMPLETE | GDCC_FLAG_ONREADY_DONE`（链事实为真时加 `GDCC_FLAG_HAS_ONREADY`；不查询类名、不执行 onready 初始化器）→ `godot_object_set_instance_binding`（与 create 相同的 library/callbacks）→ `<C>_class_init_fields(self)`。
    - 不做：不调 `classdb_construct_object2`（Godot 对象存活）；不调 `godot_object_set_instance`（引擎自挂 `_extension`，实例跟踪跨 reload 存活）；不发 POSTINITIALIZE；不做 RefCounted 初始化；不调 `<C>_class_constructor`、不跑 `_init`。
- `<C>_class_init_fields(<C>* self)`：recreate 专用递归字段初始化 helper——base-first 递归父段后执行本类非 static 属性的 init apply helper；非 onready 属性维持真实 initializer apply，onready-with-init 属性只重放类型默认值（真实 initializer 仍推迟到 ready 路径）；不调 `_init`。constructor 不复用它（`_init` 调用与父递归在 constructor 中交错，无法因式分解）。
- 协程状态类 recreate 采用 RELOADED_SHELL 惰性壳（见 `gdcc_runtime_lib.md` 协程 header 条款）：wrapper 整体 `memset` 置合法默认值 → `gdcc_coro_state_header_init`（新代 descriptor）→ `reloaded_shell = true` → coro token binding（`gdcc_coro_binding_token()`，禁止照抄 class_library）。
- 属性恢复由引擎在 recreate 后经 property setter 完成；仅在 `_init` 中赋值的字段保持 initializer 值（用户合同）。

### 4. `RefCounted` 创建边界合同

- `RefCounted` 初始化不能硬编码进共享 `*_class_create_instance(...)`。
- 通过 Godot / GDScript 创建继承 `RefCounted` 的 GDCC 类时，初始引用计数由 Godot 自身创建路径负责。
- C backend 显式创建继承 `RefCounted` 的 GDCC 类对象时，生成代码负责在外层补齐初始化：
  - 非 `RefCounted` 目标继续直接调用 `XXX_class_create_instance(NULL, true)`
  - `RefCounted` 目标先调用 `XXX_class_create_instance(NULL, false)`
  - 然后对返回值执行 `gdcc_ref_counted_init_raw(..., true)`
- 这条边界必须继续保持 shared create hook 与 Godot/GDExtension 自身创建路径解耦。

### 5. GDCC 上行转换合同

- 普通 GDCC 值转换只支持可证明的上行转换。回调和 vtable 的偏移 0 适配点见上文「当前最终状态」。
- 可证明条件必须来自 `ClassRegistry#checkAssignable(from, to)` 以及完整的 GDCC 父链解析。
- 生成表达式必须使用 `_super` 链，例如：
  - `&($child->_super)`
  - `&($child->_super._super)`
- 裸 C cast 不能用于表达 GDCC 子类到 GDCC 父类转换。
- 以下情况必须 fail-fast：
  - source / target 不是可证明的 GDCC 上行关系
  - 继承链循环
  - 父类定义缺失
  - 目标父类不在 source 的 GDCC 父链上
- engine/native object 表示转换与 GDCC wrapper 上行转换是不同边界，不能用一个裸 cast 同时表达两者。

### 6. `CALL_METHOD` receiver 合同

- `CALL_METHOD` 继续先由 `checkAssignable(...)` 校验 receiver 能赋给 owner。
- GDCC receiver -> engine/native owner 时，必须先通过 per-class object pointer helper 取得 Godot raw pointer，再按目标 owner 表示转换。
- GDCC 子类 receiver -> GDCC 父类 owner 时，必须通过 `valueOfCastedVar(...)` 生成 `_super` 链表达式。
- 该路径不允许回退到：
  - 裸 C cast
  - 旧式通用 `_object` 宏
  - 假设所有 GDCC wrapper 物理形状相同的临时转换

### 7. 模块类拓扑顺序合同

- `CCodegen.computeInheritanceClassOrder()` 产出模块全部类的 base-before-derived 拓扑序：
  - 类绝不先于其模块内父类出现（唯一顺序合同）。
  - 父类在模块外（engine/native 根）不构成约束。
  - 每轮按 module（`LirModule.classDefs`）顺序发出所有父类已就位的类，同一输入产出唯一确定结果；但被父链阻塞的类可能晚于 module 中位于其后且无继承关系的类，不保证无关类保持 module 相对序。
  - frontend 已在 lowering 前拒绝继承环；backend 遇到环必须 fail-fast，不得静默输出无序 C。
- 以下两处消费该顺序，禁止改回原始 module 顺序：
  - `entry.h.ftl` 的 wrapper struct 定义循环：非根 wrapper 以值嵌入父 wrapper（`Parent _super`），父 struct 定义必须先完整，否则 C 编译报 incomplete type 字段错误。
  - `entry.c.ftl` 的 ClassDB 注册循环：Godot 在 `_register_extension_class_internal` 中要求父 extension class 已注册（否则报 `non-existing parent class` 并放弃注册），并在注册时绑定父/子 extension 指针对。
- `deinitialize()` 的类注销消费该顺序的**严格逆序**（`inheritanceOrderedClassDefs?reverse`）：Godot 拒绝在派生 extension 类仍在继承时注销基类（`Attempt to unregister class while other extension classes inherit from it`），且 reload 重注册以"先注销"为硬前置；隐藏的协程状态类先于用户类、按其生成序的严格逆序注销。类注销段位于 **static backing 销毁之后、runtime registry 销毁之前**（本 deinitialize 同时服务正常退出路径——引擎在正常退出时注销类**不会**清理 `_extension`，static 持有的实例若晚于注销释放将经悬空指针析构（UAF），故 static 销毁必须在前；reload 时 free_instance 在注销段内部执行，字段析构链因此不得依赖 static backing，registry 仍未销毁）。
- static init 两段式全局初始化（见 `frontend_static_var_implementation.md` §5.2）复用同一拓扑序过滤含 static var 的类，不再维护独立排序实现。

### 8. 字段析构 exactly-once 合同

- 正常删除和 reload 均在 `free_instance_func` 析构字段。普通类 PREDELETE 不析构字段：Godot 反向 PREDELETE 先通知 extension，随后 Node 才退树并调用 `_exit_tree`，字段必须保留到这些回调完成。reload 经 `Object::clear_internal_extension` 直接调用 `free_instance_func`，不依赖 PREDELETE。
- 析构固定拆分为两层（命名不得更改）：
    - `<C>_class_destruct_fields(<C>* self)`：**无守卫**的字段析构链——析构本类 destroyable 非 static 字段后递归 `<super>_class_destruct_fields(&self->_super)`（derived→base）。守卫禁止放在链式函数入口，否则派生类置位后父类段被截断、父类字段全部泄漏。
    - `<C>_class_destructor(<C>* self)`：**唯一带守卫的入口**——`self == NULL` 或根 `_gdcc_flags` bit0 已置位（`& 1` 测试）则直接返回；否则 `|= 1` 置位（只改 bit0，不动兄弟 onready 位）并调用 `<C>_class_destruct_fields(self)`。
- `<C>_class_free_instance` 先判 `!(_gdcc_flags & 1)` 再调 `<C>_class_destructor`，最后 `godot_mem_free(self)`；普通类 notification 不触发字段析构。
- 根标志由 create（§3）与 recreate 显式初始化（`godot_mem_alloc` 不置零）：create 写 `GDCC_FLAG_HAS_ONREADY`（链事实为真）或 `0`，recreate 写 `GDCC_FLAG_CTOR_COMPLETE | GDCC_FLAG_ONREADY_DONE`（+HAS）——两点的非 destructed 位语义不同，不得互换。
- 协程状态类**不接入**该标志：其 PREDELETE 只做 cancel（不析构 frame 字段），字段清理由其 `free_instance` 唯一承担，引擎对每条路径恰好各调一次 free_instance，天然 exactly-once。
- 析构路径不得新增对 `GD_STATIC_S`/`GD_STATIC_SN` 惰性创建的依赖（reload 时 free_instance 在 deinitialize 类注销段内执行，届时 registry 尚未销毁，现有路径可工作，但不得新增依赖以防御未来顺序调整）；字段析构链与协程字段清理**不得依赖 static backing**（static 销毁在类注销段之前，注销段内 free_instance 执行时 static 已销毁——它们只触碰 self 字段）；**Object 字段/capture/参数的释放一律经 `instance_id` → ObjectDB（`gdcc_object_live_ptr`），禁止经 fat ptr 缓存的 GDCC wrapper 取 raw object**——reload 批量 clear 的实例遍历顺序任意，被引用实例的 wrapper 可能已先释放而其 Godot 对象仍因强引用存活，解引用缓存 wrapper 即 UAF（wrapper 生命 ≠ 对象生命）。

## 与 Godot 的对齐点

### 1. ClassDB 继承关系不是 C struct 布局

Godot 运行时看到的类继承关系来自 ClassDB 注册信息。  
C struct 布局只决定 backend 自己传入 extension method callback 的实例指针能否被安全解释。

因此 backend 必须同时满足两条独立约束：

- ClassDB 注册继续发布正确的 `class_name` / `parent_class_name`
- GDCC wrapper 的 C-level 前缀布局能支撑父类方法读取父 wrapper 字段

### 2. ClassDB 注册顺序与 struct 定义顺序是同一个拓扑约束

- Godot 侧：`_register_extension_class_internal` 要求父 extension class 已经注册（`extension_classes.has(parent_class_name)`），否则报 `Attempt to register an extension class ... using non-existing parent class ...` 并放弃注册；注册成功时还会把子类挂到父类的 `children` 列表。
- C 侧：子类 wrapper 以值嵌入父 wrapper，父 struct 定义必须先完整。
- 两者由同一个 `inheritanceOrderedClassDefs`（base-before-derived）满足；frontend 保证无环，backend 对环 fail-fast。

### 3. extension instance 指针在父/子路径间共享

GDCC 子类对象调用父类方法时，Godot 仍会把同一个 extension instance 交给 callback。  
如果父类方法把该指针解释为父 wrapper，而子类 wrapper 不以前缀形式嵌入父 wrapper，就会重新打开布局未定义行为风险。

### 4. Godot object pointer 是 wrapper 内部事实，不是通用字段名合同

`_object` 只存在于根 GDCC wrapper 层。  
非根 wrapper 通过 `_super` 链间接持有同一个 Godot object pointer，因此所有 Godot object pointer 访问都必须走生成 helper。

## 回归测试基线

- `src/test/java/gd/script/gdcc/backend/c/gen/CCodegenTest.java`
  - 子类 struct 包含父类 `_super` 前缀字段
  - 每个类生成 object pointer getter/setter helper
  - `create_instance` 构造最近 native ancestor
  - 多级 GDCC 继承链仍稳定构造同一个 native ancestor
  - extension instance / binding 在最派生 create path 中各绑定一次
  - derived-first module 输入下 struct 定义与 ClassDB 注册仍为 base-before-derived；同 pass 就绪的无关类保持 module 相对序（被父链阻塞的类不在此列）
  - static init 序为全类拓扑序的 static 子序列：经无 static 中间类的传递祖先仍约束顺序，无关 static 类不保证保持 module 相对序
  - 模块内继承环 fail-fast
- `src/test/java/gd/script/gdcc/backend/c/gen/CBodyBuilderPhaseCTest.java`
  - GDCC 多级上行转换生成 `_super` 链
  - 非上行或不可证明转换 fail-fast
  - GDCC -> Godot pointer conversion 使用 per-class helper
- `src/test/java/gd/script/gdcc/backend/c/gen/CallMethodInsnGenTest.java`
  - GDCC 子类 receiver 调 GDCC 父类 owner 方法使用 `_super` 链
  - 不出现裸 cast 回退路径
- `src/test/java/gd/script/gdcc/backend/c/gen/CallMethodInsnGenEngineTest.java`
  - GDCC receiver -> engine/native owner 先经 helper 转换到 Godot raw pointer
- `src/test/java/gd/script/gdcc/backend/c/build/CallMethodInsnGenEngineInheritanceTest.java`
  - GDCC 子类调用父类静态 owner 方法
  - 动态 receiver 通过 generated helper 转成 Godot raw pointer
  - Godot runtime 侧 `child is Base` / `ClassDB.is_parent_class(...)` 可见性
- `src/test/java/gd/script/gdcc/backend/c/build/FrontendLoweringToCProjectBuilderIntegrationTest.java`
  - 跨文件 extends 且子类源文件先于父类的模块：zig 编译通过（struct 定义拓扑序），ClassDB 注册 base-before-derived
  - 引擎侧实例化跨文件子类、`is` / `is_class` / `ClassDB.is_parent_class(...)` 行为
  - 继承方法分派（子类实例调父类 owner 方法、base 类型参数接收派生实例的安全上行分派）

依赖 Zig / Godot 运行环境的集成测试必须保持环境不可用时跳过，不得误报失败。

## 长期风险与维护提醒

1. struct 模板改动最容易破坏 `_super` 首字段不变量；任何 wrapper 字段调整都必须覆盖多级继承生成测试。
2. helper 看似只是小型 inline 函数，但它是“非根类没有直接 `_object` 字段”这一事实的唯一收口点；绕过 helper 会让子类路径重新依赖错误布局假设。
3. 最近 native ancestor 解析错误会让 `godot_classdb_construct_object2(...)` 构造 GDCC 父类名，进而破坏 Godot 创建链路。
4. 把 `RefCounted` 初始化塞进 shared create hook 会让 Godot/GDExtension 自己的创建路径和 C backend 显式构造路径混在一起。
5. 重新引入裸 C cast 可能让简单单级继承样例看起来通过，但在多级继承或父类字段访问时重新打开未定义行为风险。
6. `CALL_METHOD` receiver 转换同时涉及 static owner、runtime object pointer 和 wrapper layout，后续维护时必须分别验证这三层，不要用单个 cast 表达全部语义。

## 工程反思

1. ClassDB 继承和 C struct 继承是两套不同机制；只修正注册关系不能证明 callback instance 指针安全。
2. 生成式 C 后端里，布局不变量应尽量体现在模板和 helper 名称上，而不是靠调用点记住字段细节。
3. “能编译的 cast”不是“语义正确的上行转换”。对于 GDCC wrapper，必须让表达式形状直接体现 `_super` 路径。
4. create/bind 链路必须明确“谁负责构造 native object、谁负责绑定 extension instance、谁负责引用计数补齐”；三者混在一个 helper 里会让 Godot 创建路径和 C 显式创建路径互相污染。
5. 阶段计划文档不应长期充当事实源；最终实现文档必须只保留当前合同、回归锚点和仍有长期价值的边界说明。

## 非目标

- 修改 Godot ClassDB 注册语义
- 修改 `class_name` / `parent_class_name` 的来源规则
- 支持 GDCC 子类到父类之外的任意 wrapper reinterpret cast
- 把 GDCC/Godot pointer conversion 做成 ownership transfer 边界
- 在 `CALL_METHOD` 中引入第二套 receiver 上行转换实现
- 修改 Gradle 配置、构建脚本或测试执行策略
