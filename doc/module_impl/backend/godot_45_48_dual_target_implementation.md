# Godot 4.5 与 4.8 双目标版本支持：实施计划

## 0. 文档状态

- 状态：**步骤 1–7 已完成。步骤 4–7 的独立审阅与复审（C、D）均已结束，两位复审者均通过。步骤 8 的文档整合尚未实施。**
- 本文是实施计划。实施完成后，长期合同并入各模块文档（清单见 §6 步骤 8），本文改写为双目标版本的事实源。
- 关联文档：
    - [`virtual_override_vtable_implementation.md`](virtual_override_vtable_implementation.md)：vtable 规划、布局与 engine virtual 转发（§3、§5、§8 将被改写）。
    - [`onready_class_implementation.md`](onready_class_implementation.md)：onready 组合 `_ready`（§5.4 将被改写）。
    - [`hot_reload_implementation.md`](hot_reload_implementation.md)：注册与注销顺序、方法重绑定。
    - [`explicit_c_inheritance_layout_contract.md`](explicit_c_inheritance_layout_contract.md)：偏移 0 转换的受控例外清单。
    - [`godot_binding_implementation.md`](godot_binding_implementation.md)：生成绑定与绑定工具。
    - [`backend_build_system_implementation.md`](backend_build_system_implementation.md)：运行时头文件抽取与共享目录。
    - [`gd3_editor_integration_implementation.md`](../editor_addon/gd3_editor_integration_implementation.md)：§7.1 类元数据、§7.2 `class_name` 擦除。
    - [`cli_implementation.md`](../cli/cli_implementation.md)、[`rpc_api_implementation.md`](../api/rpc_api_implementation.md)、[`json_rpc_service_implementation.md`](../api/json_rpc_service_implementation.md)：版本选项与协议枚举。

已由用户确认的决定：

- 分发采用本文 §3 的方案。
- 类元数据方法统一命名为 `_gdcc_get_metadata_<类名>`（§3.7）。
- 引擎中未写入 API 导出的隐藏成员不做特殊处理，由用户文档提醒不要使用这类名称（§4.4.2）。
- 内部调用与解释器在默认值上的差异不在本次范围内。
- 4.8.0 目标不跟随 4.8 的语言语义变化（§5）。
- 移动资源目录，共享头文件目录按版本分开（§4.2）。
- 默认目标是 4.5.1，CLI 和插件都能手动切换；插件运行在 4.8 及以上的编辑器中时，默认使用 4.8.0 目标（§4.6）。
- 用户类之间的成员撞名由前端报错，两个目标都适用（§4.4.1）。`_static_init`、实例方法覆写、信号与信号同名除外。
- 4.8.0 目标中，方法与引擎非虚方法同名时报错；与引擎属性、信号、常量、枚举（含枚举值）同名时只警告（§4.4.2）。
- 在 4.8 引擎上，名字已被祖先占用的方法打印警告并跳过注册（§4.3）。代价是同一个产物的注册结果随运行引擎的版本变化，且每个方法注册前最多多做五次 ClassDB 查询。
- 多平台共用的描述文件以最后一次构建的目标为准（§4.5）。
- 修改 `.github/workflows/ci.yml`、`README*.md`、`help/*` 之前，先提醒用户并取得授权。

## 1. 目标与非目标

目标是三种组合都能正确工作：

| 编译目标 | 运行引擎 | 要求 |
|---|---|---|
| 4.5.1 | 4.5.x | 行为与现状一致（§3.6 列出的有意变化和 §4.4.1 新增的报错除外） |
| 4.5.1 | 4.8 | 能加载和热重载，行为与在 4.5.x 上一致（§4.3 列出的撞名限制除外） |
| 4.8.0 | 4.8 | 同上，并能使用 4.8 新增的 API |

4.8.0 目标的库不能在 4.5.x 上加载，由 `compatibility_minimum` 拦截。

非目标：

- 不处理内部调用与解释器在默认值上的差异（子类覆写带不同默认值时，内部调用补父类默认值）。
- 不支持 4.6、4.7 作为编译目标。4.5.1 目标的库在这两个版本上的行为不在验收范围内。
- 不迁移 4.8 中标记弃用但仍存在的接口（`classdb_register_extension_class5`、`classdb_construct_object2` 等）。
- 不修改内部调用的多态闸门。gdcc 编译代码之间的调用仍按现有规则直调或走 `m_` 列（§3.5）。

## 2. 事实依据

以下结论都来自 4.5.2 与 4.8.0 官方二进制的实测，或对应版本的引擎源码。

### 2.1 4.8 拒绝重复的成员名

4.8 的 `GDType` 为每个类保存一张成员表，方法、信号、属性、整数常量和枚举共用同一个命名空间，子类创建时继承父类的全部条目。`bind_method`、`add_signal`、`add_property`、`bind_integer_constant` 遇到已有名字就打印 `Object 'X' already has member 'Y'` 并放弃注册（`core/object/gdtype.cpp`）。4.5 只在同一个类内部查重，唯独信号会连祖先一起检查。

gdcc 现在让每个类都注册自己的方法，所以在 4.8 上凡是覆写都会失败，从引擎侧调用时得到父类实现。

引擎虚函数存放在另一张表里，不占成员名。因此 `_process`、`_ready` 等仍可在一条类链上注册一次，但同一条链上第二次注册同样失败。

另外，一个类一旦有子类注册，自身的成员表就定型，之后不能再加成员。现有的“先父类、后子类，每个类注册后立即绑定方法”的顺序已满足这一点，必须保持。

### 2.2 方法注册被拒绝后，热重载会崩溃

编辑器版引擎为了支持热重载，在 `extension->methods` 中另存一份“方法名到方法对象”的表。撞名时两处的处理不一致：

1. 注册：`_register_extension_class_method` 新建方法对象，**先**记入 `extension->methods`，再交给 ClassDB。
2. 拒绝：`GDType::bind_method` 发现名字已被占用，打印错误并释放该对象，返回失败。返回值没有人检查，`extension->methods` 中留下指向已释放内存的指针。
3. 下一次热重载：`prepare_reload` 遍历这张表，对每个指针写入 `is_reloading = true`，即写入已释放的内存。
4. 重新注册：在同一张表中找到旧指针，调用 `try_update` 就地更新，继续读写这块内存。

释放的内存是否已被别处占用取决于运行情况，所以崩溃发生在第几次热重载并不固定。第一次加载不会崩溃。导出模板不维护这张表，导出后的游戏不受影响。截至 2026-12-24，上游主干仍是这段逻辑。

崩溃的条件是**有方法被拒绝注册**，与方法是不是 static 无关。属性和信号被拒绝时只打印错误，它们不记入这张表。下面每一类都单独建一个工程，在编辑器模式下连续热重载 20 次。4.5.2 上全部成功，4.8 上的结果：

| 写法 | 被拒绝的名字 | 不处理 | 注册前检查并跳过（§4.3） |
|---|---|---|---|
| 父子类同名 static 方法 | 方法 | 崩溃 | 20 次成功 |
| 父类 static、子类实例方法，或反过来 | 方法 | 崩溃 | 20 次成功 |
| 父子类都声明 `var hp` | `_field_getter_hp`、`_field_setter_hp` 和属性 `hp` | 崩溃 | 20 次成功 |
| 子类方法与父类变量或信号同名 | 方法 | 崩溃 | 20 次成功 |
| 方法与引擎的方法（含覆写 `get_index` 这类非虚方法）、属性、信号、常量或枚举同名 | 方法 | 崩溃 | 20 次成功 |
| 父子类都声明 `_static_init` | 方法 | 崩溃 | 20 次成功 |
| 父子类都声明同名信号 | 信号 | 20 次成功 | 20 次成功 |
| 变量与引擎的属性或方法同名 | 属性 | 20 次成功 | 20 次成功 |
| 子类变量与父类方法同名 | 属性 | 20 次成功 | 20 次成功 |
| 同一个类中，方法与信号或变量同名 | 信号或属性 | 20 次成功 | 20 次成功 |
| 实例方法覆写、`_process`、`_ready`（按 §3 分发） | 无 | 20 次成功 | 20 次成功 |

重复声明 `var` 会崩溃，是因为 gdcc 为每个实例属性注册一对取值和赋值方法，它们的名字由属性名派生。

崩溃的触发条件在正常使用中就能满足：gdcc 生成的描述文件默认 `reloadable = true`，gdcc 前端目前接受上表的全部写法。4.8 新增的引擎成员还会让 4.5 上没有问题的代码撞名，例如 `CanvasItem.draw_ellipse`、`Control.get_maximum_size`。

处理分两层：用户类之间的撞名由前端报错（§4.4.1），与引擎成员的撞名由运行时跳过（§4.3）。后者不能只靠编译期检查，因为 4.5.1 目标的产物也要在 4.8 上运行，而编译时看不到 4.8 新增的成员。

### 2.3 4.5 上也有同源的分发缺陷

GDScript 用父类类型的变量持有子类实例时，编译器按静态类型取得父类的方法绑定，直接调用它：

```gdscript
var b: CallBase = ClassDB.instantiate("CallChild")
b.who()   # CallBase.who 返回 1，CallChild.who 覆写后返回 2
```

| | 4.5.2 | 4.8 |
|---|---|---|
| 现状 | 1（错误） | 1（错误） |
| 本方案 | 2 | 2 |

所以分发修复对两个目标都有价值，不需要按版本分叉模板。

### 2.4 原型验证结果

模板原型在两个引擎上的回归结果（同一批用例，插件与打包数组用例单独一轮）：

| | 4.5.2 现状 | 4.5.2 原型 | 4.8 现状 | 4.8 原型 |
|---|---|---|---|---|
| 运行时用例 443 个 | 0 失败 | 0 失败 | 9 失败 | 1 失败 |
| 插件与打包数组用例 65 个 | 0 失败 | 0 失败 | 6 失败 | 同样的 6 失败 |

原型在 4.8 上的输出中 `already has member` 计数为 0。剩余 7 个失败都与注册无关：1 个是 `char(0)`，2 个是打包数组写回，来自 4.8 的语义变化（§5.1）；4 个是编辑器界面用例（§7.3）。

插件用例还暴露过原型的一个缺陷：对 `_init` 一律不生成入口，导致覆写 `ScriptLanguageExtension._init` 的类编译失败。§3.2 的例外规则由此而来。

热重载时改变方法的归属也已验证：把方法从子类移到父类、再移回去，交替 8 次，新建实例和重载前就存在的实例在两个引擎上都返回当前版本的结果。

### 2.5 4.8 目标的生成链路可用

- 绑定工具对 4.8 的 API 数据，除 `generate-fixed` 外全部成功；`generate-fixed` 只被版本检查拦住，所需的 14 个绑定在 4.8 中都存在。
- 用 4.8 的 API、生成头文件和原型模板走完整编译链路，`Vector2.inverse()`、`Basis.is_orthonormal()` 和 `AccessibilityServer` 都能编译并在 4.8 中得到正确结果。同一源码用 4.5.1 目标编译会按预期报“找不到成员”。
- 两版生成头文件的差异集中在 `godot_abi.h`、`godot_builtin.*`、`godot_interface.*`、`godot_global_*`。手写的 `gdcc/**` 不使用任何 4.8 才有的接口，也没有使用被 4.8 移除的接口。
- 引擎虚函数签名在两版之间有 7 处实质变化。6 处是在末尾追加参数，或把 `const void*` 改成具体指针，4.5.1 目标的库在 4.8 上不会读错参数。另一处是 `OpenXRExtensionWrapper._set_instance_create_info_and_get_next_pointer`，新参数加在**开头**；它的参数含 `void*`，gdcc 前端本来就拒绝这种签名，因此不会生成出错误的代码。4.8.0 目标由前端按 4.8 的签名检查，不需要额外处理。

### 2.6 4.8 库误加载到 4.5 时干净失败

把 4.8.0 目标的库配上 `compatibility_minimum = "4.5"` 放进 4.5.2：引擎报告缺少接口函数 `mem_alloc2`，扩展初始化返回错误，进程不崩溃。因此描述文件写错版本不会造成内存问题，不需要额外的运行时防护。

## 3. 分发设计（两个目标共用）

### 3.1 原则

一个多态方法在一条类链上只向 ClassDB 注册一次，由引入 slot 的类注册。引擎调用进来后，先按实例的 vtable 选出最终覆写者，再执行该覆写者自己的包装函数。参数个数检查、默认值填充和协程转换都写在包装函数里，所以它们自然属于最终覆写者。

```
引擎 ──► <I>_<m>$dispatch ──► 实例 vtable 的 b_<m> ──► 最终覆写者的包装函数 ──► <D>_<m>
gdcc ──► 直调 <D>_<m>，或经实例 vtable 的 m_<m>（不变）
```

### 3.2 绑定入口

```c
typedef struct {
    GDExtensionClassMethodCall call_func;
    GDExtensionClassMethodPtrCall ptrcall_func;
    void* userdata;
} gdcc_bound_entry;
```

| 符号 | 数量 | 用途 |
|---|---|---|
| `<C>_<m>$bound` | 每个需要入口的方法一个 | 该类自己的包装函数和 userdata（有默认值时是 `$default_ud`，否则是实现地址） |
| `<I>_<m>$dispatch` | 每个 slot 一个，属于引入者 | 注册到 ClassDB 的转发入口，不解释参数 |
| `<C>_<m>$virtual` | 只在需要额外行为时 | 引擎虚函数通道专用（§3.4） |

生成规则：

- 非 hidden、非 lambda 的方法生成 `$bound`。
- `_init` 不注册到 ClassDB：构造由构造链完成。**例外**：`ScriptLanguageExtension`、`PhysicsServer2DExtension`、`PhysicsServer3DExtension` 有名为 `_init` 的引擎虚函数，覆写它们时仍需 `$bound` 供虚函数通道使用。判据是 `checkVirtualMethod(classDef, func)`。
- vtable 的每个 slot 从一列变成两列：`m_<m>`（内部调用，不变）与 `b_<m>`（`const gdcc_bound_entry*`）。两列由同一个规划器条目生成，始终指向同一个最终覆写者。abstract 空位两列都是 `NULL`。

### 3.3 ClassDB 注册

| 方法在本类中的角色 | 注册内容 |
|---|---|
| 引入 slot | `$dispatch` |
| 覆写祖先的 slot | 不注册 |
| 与多态无关 | `$bound` |
| `_init` | 不注册 |

`gdcc_bind_method*` 的 `void* function` 形参改为 `const gdcc_bound_entry* entry`，其余参数元数据不变。覆写方法的签名由规划器保证与引入者严格一致，因此引入者登记的参数和返回类型对所有覆写者都成立。

gdcc 本来就不把默认值登记到 ClassDB，因此缺参调用的结果不变：静态类型的调用在 GDScript 解析时报参数过少，动态调用由最终覆写者的包装函数补默认值。

### 3.4 引擎虚函数通道

`get_virtual_call_data` 返回值统一为 `const gdcc_bound_entry*`，所有类共用一个 `gdcc_class_call_virtual_entry`，它只做 `entry->ptrcall_func(entry->userdata, ...)`。每个类各自的 `_class_call_virtual_with_data` 和其中的逐级比较全部删除。

父类转发保留在 `get_virtual` 一侧：本类没有匹配时，父类是 gdcc 类就调用父类的 `get_virtual`，否则返回 `NULL`。

只有两种行为需要 `$virtual` 入口，因为它们不能出现在显式调用中：

- 非 `@tool` 类的 `_process`、`_physics_process`：编辑器中直接返回。
- 链上有 onready 初始化的 `_ready`：执行组合实现。

### 3.5 内部调用不变

内部调用是否经过 vtable，仍只由 `CallMethodInsnGen` 的闸门决定：接收者是 gdcc 类、方法非 static、且 `isPolymorphicCall` 为真。`b_` 列只由 `$dispatch` 读取，内部调用不使用它。最终覆写者、兄弟分支、未被覆写的方法、`super` 与 static 仍直调。对比现状与原型的生成代码，方法体逐字节相同。

### 3.6 对外行为变化

以下变化对两个目标都生效：

1. GDScript 用父类类型变量调用覆写方法时，得到子类实现（§2.3）。
2. 覆写方法只登记在引入者上。`ClassDB.class_has_method(Child, m)` 仍为真，但带 `no_inheritance = true` 时变为假；`class_get_method_list(Child, true)` 同理。插件的帮助跳转（`gdcc_lookup_service.gd3`）使用了这个参数，结果是定位到引入方法的父类，这与引擎内建类的表现一致，不需要修改。
3. 用户声明的 `_init` 不再出现在 ClassDB 方法列表中。
4. 元数据方法改名（§3.7）。

### 3.7 类元数据方法

每个类都有一个合成的静态元数据方法。父子类共用同一个名字必然撞名，而 static 方法没有实例，无法分发。规则只有一条：名字统一为 `_gdcc_get_metadata_<类名>`，`<类名>` 是注册到 ClassDB 的名字，内部类即 `Outer__sub__Inner` 形式。

- 类名唯一，所以方法名在整条类链上唯一。`_gdcc_` 前缀已被前端保留，不会与用户代码冲突。
- 名字由 `CClassMetadataSupport` 按类生成，替换现有的单一常量 `METADATA_FUNCTION_NAME`。模板不做特殊处理。
- 运行时只需一次查找：`ClassDB.class_has_method(X, "_gdcc_get_metadata_" + X)` 为真，即表示 `X` 自身由 gdcc 编译，不会误命中父类。

插件读取前必须先做上述检查。静态调用一个不存在的方法，4.5.2 只打印错误，4.8 会抛出 `SCRIPT ERROR` 并中断当前函数。

旧版本 gdcc 编译的库没有新名字，插件会把它们当作“无元数据”，不擦除 `class_name`。这是安全方向，重新构建后恢复。不保留对旧名字的查找。

旧库在 4.8 编辑器中加载时，元数据方法和覆写方法已经被拒绝注册，留下了 §2.2 的失效记录。新库在注册前的检查管不到它们：从旧库切换到新库的那一次热重载，引擎仍会对失效记录写入一个标记，随后把记录删除。实测从旧库热重载到新库共 39 次（每次独立启动编辑器，部分加了内存扰动），没有崩溃，切换后再重载 5 次也正常，但不能排除偶发问题。用户文档因此建议：已有工程升级 gdcc 后，先关闭 4.8 编辑器再完成第一次构建。

## 4. 版本轴设计

### 4.1 单一来源

`GodotVersion` 是版本差异的唯一来源：

```java
V451("4.5.1", true, "4.5", false),
V480("4.8.0", true, "4.8", true);
// version, isStable, compatibilityMinimum, uniqueClassMemberNames
```

- `getShortVersion()` 继续决定资源名：`extension_api_480.json`、`include_480`。
- `find(String text)` 解析用户输入，接受完整版本号；`4.8` 是官方发布名，作为 `4.8.0` 的等价写法。返回 `null` 表示不支持。
- `find(ExtensionHeader header)` 从 API 数据识别版本。
- `ClassRegistry` 构造时从 `api.header()` 取得版本并公开 `godotVersion()`；无法识别时为 `V451`，供手工构造 API 的测试使用。前端诊断和 `GodotBindingProvidedSymbols` 都从这里取版本，不增加平行参数。
- CLI、API 与 RPC 的默认目标保持 4.5.1，已有调用方不受影响。插件的默认规则见 §4.6，它总是显式发送目标版本。

### 4.2 资源布局

```
src/main/c/codegen/
  include_common/gdcc/**     手写与 vendored，两个目标共用（由 include_451/gdcc 移动而来）
  include_451/godot/**       生成
  include_480/godot/**       生成
  template/**                两个目标共用（由 template_451 移动而来）
src/main/resources/
  extension_api_451.json
  extension_api_480.json
```

`CProjectBuilder` 按 `projectInfo.godotVersion()` 选择 `godot/**` 的来源，与 `gdcc/**` 抽取到同一个目标目录，生成代码里的 `#include` 和两个 `-I` 目录都不变。

共享目录必须区分版本：`GDCC_SHARED_INCLUDE` 或同级 `shared-include` 下改用 `<共享目录>/<短版本号>/`。原因是抽取会覆盖内容不同的同名文件，两个目标的工程同时构建时会读到对方的头文件。项目内的 `include/` 不分版本：同一工程同时只有一个构建，切换版本时直接覆盖。

PCH 缓存和 TU 缓存的键已包含头文件内容，不需要加版本分量。

### 4.3 撞名方法在 4.8 引擎上跳过注册（两个目标共用）

§3 解决了实例方法覆写和元数据方法，§4.4.1 在前端拦住用户类之间的撞名。剩下两种情况仍会让方法在 4.8 上无法注册：与引擎祖先的成员同名，以及父子类各写一个 `_static_init`。强行注册会引入 §2.2 的崩溃，处理方式是不交给引擎：

- `gdcc_bind_method*` 注册前，若运行引擎不低于 4.8 且名字已被占用，就打印一条包含类名和方法名的警告并返回。
- 引擎版本用 `get_godot_version2` 取得，它从 4.5 起提供，两个目标都能用。低于 4.8 时不查询，注册行为与现状相同。
- 4.8 及以上在每个类注册后先查一次 `ClassDB.class_exists`。热重载改变原生父类时，引擎会提示重启并拒绝该类，但注册接口没有返回值。若类不存在，跳过该类的成员绑定，避免 `class_has_enum` 为每个方法报 `Parameter "type" is null`，也不把拒绝注册误报为成员撞名。
- 是否占用由 ClassDB 查询：`class_has_method`、`class_has_signal`、`class_has_integer_constant`、`class_has_enum`，以及 `class_get_property_getter` 返回非空。查询对象是正在注册的类本身，它创建时已继承祖先的全部成员。热重载时成员表同样是新建的，不会残留上一版本的条目。
- 上述类存在性查询和五个成员查询均使用固定绑定，各方法的 hash 在两版 API 中相同。

判断放在运行时而不是编译期，原因是同一个 4.5.1 产物要在两种引擎上运行，而 4.5 的 API 数据不包含 4.8 新增的成员。

跳过后，静态解析的调用（直调或 vtable）仍然正确，按名字查找的调用得不到用户的实现：

| 情况 | 按名字查找的调用在 4.8 上的结果 |
|---|---|
| 方法与引擎祖先的方法同名 | 调用到引擎的方法。参数相符时得到引擎的结果，否则报参数错误 |
| 方法与引擎祖先的属性、信号、常量（含枚举值）、枚举同名 | 报方法不存在。`class_has_method` 为假 |
| 父子类都声明 `_static_init` | `Child._static_init()` 得到父类实现。gdcc 不自动调用该方法，编译代码中的显式调用是正确的 |

“按名字查找”不只来自 GDScript 和引擎。gdcc 编译代码中的 `call()`、接收者类型为 `Variant` 的调用、把方法取成 `Callable` 再调用，也走这条路。例如在 `Node2D` 子类中定义 `func draw_ellipse() -> int`，4.8 上 `self.draw_ellipse()` 返回正确结果，而 `self.call(&"draw_ellipse")` 命中引擎的同名方法并报参数过少；`func get_index() -> int` 则不报错，直接返回引擎的结果。4.5.2 上都得到用户的实现。

4.8 的 ClassDB 无法表示这类声明，gdcc 不能给出更好的结果。限制写入用户文档，建议改名。

**不能改为把撞名方法注册成 virtual。** `classdb_register_extension_class_virtual_method` 只登记签名说明，不接收函数指针；`Object::callp` 与 `ClassDB::get_method` 只查成员表，不查 virtual 表；非调试版引擎中该注册是空操作。实测把方法注册成 virtual 后：

| 调用 | 不撞名的方法改注册为 virtual（4.5.2 与 4.8 相同） | 4.8 上撞名的方法注册为 virtual |
|---|---|---|
| `obj.call("m")`、编译代码中的 `self.call("m")` | 报方法不存在 | 与跳过注册相同 |
| GDScript 静态类型调用 `obj.m()` | 解析通过，运行时报方法不存在 | 解析通过，运行时参数不符。跳过注册时在解析期就能报错 |
| 父子类同名 static 方法，`Child.make()` | 不适用 | 与跳过注册相同，仍得到父类实现 |

需要动态分发的实例方法已由 §3 解决：父类登记的 `$dispatch` 按实例选出子类实现，对引擎来说等同于虚函数。

属性和信号撞名时保持引擎原有的报错，它们不会引起崩溃，后果如下：

| 情况 | 4.8 上的后果 |
|---|---|
| 信号与 gdcc 父类的信号同名 | 无影响。4.5 同样拒绝第二次注册，两版的连接和发射都正常 |
| 信号与引擎祖先的其他成员同名，如 `Node2D` 子类声明 `signal draw_ellipse` | 信号不存在，连接和发射都失败，gdcc 编译代码内部也不能用。4.5.2 上正常 |
| 属性与引擎祖先的成员同名 | 属性没有登记，不出现在检查器中，也不随场景保存 |

### 4.4 编译期诊断

只有会登记到 ClassDB 的成员才参与检查：方法、实例属性、信号。`static var`、`const` 不登记，维持现有规则。`_init` 和 lambda 不检查。

#### 4.4.1 用户类之间的撞名（两个目标都报错）

| 声明 | 与谁同名 | GDScript 自身 | 诊断 |
|---|---|---|---|
| static 方法 | gdcc 祖先的 static 方法 | 允许 | 错误 |
| static 方法 | gdcc 祖先的实例方法，或反过来 | 报错 | 错误 |
| 实例属性 | gdcc 祖先的实例属性、方法、信号 | 报错 | 错误 |
| 方法 | gdcc 祖先的实例属性、信号 | 报错 | 错误 |
| 信号 | gdcc 祖先的方法、实例属性 | 报错 | 错误 |
| 方法 | 同一个类的实例属性、信号 | 报错 | 错误 |

“GDScript 自身”一列在 4.5.2 与 4.8 上结果相同。除第一行外，这些写法本来就不是合法的 GDScript，gdcc 目前放行属于漏检。

对现有合同的影响：gdcc 目前允许子类重复声明祖先的实例属性（`frontend_static_var_implementation.md` §3.1），此后改为报错。后端按最近一层解析属性的规则不变。

不报错的情况：

- 实例方法覆写 gdcc 祖先的实例方法。
- 信号与 gdcc 祖先的信号同名。现有合同明确允许，两版引擎的行为一致（§4.3）。
- `_static_init`。GDScript 中每个类各有一份并分别执行，父子类都声明是正常写法，因此不适用第一行，由 §4.3 兜底。

对现有代码的影响很小：`src/test/test_suite` 的 646 个类和编辑器插件源码都没有命中。Java 测试内嵌的脚本中，除使用保留前缀、本来就被拒绝的成员外，只有 `CompletionServiceTest` 的一个夹具命中（父类 static、子类实例方法同名）。

#### 4.4.2 与引擎成员的撞名（只对 4.8.0 目标）

引擎祖先占用的名字包括非虚方法、属性、信号、整数常量、枚举名和**枚举值**。引擎虚函数不占名字，天然不命中。

枚举值要单独查：引擎把它们登记为整数常量，但 API 导出的 `constants` 不含枚举值，只在 `enums[].values` 中列出。例如 `func PROCESS_MODE_INHERIT()` 会撞名，而 `Node` 的 `constants` 里没有这个名字。`ClassRegistry` 已有常量和枚举值两种继承链查询，但它们只接受引擎类作为起点，传入 gdcc 类会得到空结果。检查时先沿继承链找到最近的引擎祖先，再从那里查询。

| 声明 | 引擎成员 | GDScript 4.8 自身 | 诊断 |
|---|---|---|---|
| 方法 | 非虚方法 | 默认报错，签名一致时也是如此 | 错误 |
| 方法 | 属性、信号、常量、枚举、枚举值 | 允许 | 警告：静态解析的调用仍正确，按名字查找的调用报方法不存在 |
| 实例属性 | 任意 | 与属性同名时报错，与方法同名时允许 | 错误：属性不会登记，编辑器中的修改和场景里保存的值都会丢失 |
| 信号 | 信号以外的成员 | 与属性同名时报错，与方法同名时允许 | 错误：信号不存在，连接和发射都失败 |

信号与引擎信号同名已由现有规则报错，不变。

4.5.1 目标不做这部分检查，保持现有行为：产物在 4.5.x 上与现状相同，在 4.8 上由 §4.3 处理。

用 4.8 的 API 数据扫描现有测试夹具、示例工程和插件源码，没有声明命中上表。

API 导出中没有的隐藏成员（下划线开头的引擎内部方法，如 `Camera2D._update_scroll`）不检查，由用户文档提醒不要使用这类名称。

#### 4.4.3 检查时机与恢复

检查在所有类的成员都填充完之后进行，与现有的 `validateStaticPropertyHierarchyConflicts` 同一时机。类别沿用 `sema.class_skeleton`，错误级别会阻止编译。

检查不移除成员，也不跳过子树。否则子类的方法被删掉后，补全和跳转会静默落到父类的同名方法上，方法体内的其他错误也不再显示。

### 4.5 描述文件

`compatibility_minimum` 取自 `GodotVersion.compatibilityMinimum`，三个写入方都要改：`GdextensionMetadataFile`、`GodotProjectPublisher`、插件的 `gdcc_project_manager.gd`。

项目模式下多个平台共用一个 `bin/gdcc.gdextension`，只有一个 `compatibility_minimum`。规则是写入**本次构建**目标的值，不记录每个平台库的目标版本。混用时的后果可控：先建 4.5.1 再建 4.8.0，最低版本变为 4.8，旧平台的库仍能在 4.8 上运行；反过来则旧平台的 4.8.0 库在 4.5 上初始化失败并给出引擎错误（§2.6），重新构建该平台即可。

### 4.6 选择入口

- CLI：`--gde 4.5.1 | 4.8.0`，默认 `4.5.1`。文件和项目模式均遵守此默认值，不继承插件的 `gdcc/build/godot_version`。用 CLI 构建依赖新 API 的项目时须指定 `--gde 4.8.0`。错误提示列出全部支持的版本。
- API / RPC：`CompileOptions.godotVersion` 已存在，枚举多一个 `V480`，协议结构不变。
- 插件：新增项目设置 `gdcc/build/godot_version`，枚举 `AUTO,4.5.1,4.8.0`，默认 `AUTO`，构建工具栏提供相同选项，并显示 `AUTO` 实际对应的版本。
    - `AUTO` 取不高于编辑器版本的最高目标：4.5 到 4.7 的编辑器用 4.5.1，4.8 及以上用 4.8.0。
    - 采用 `AUTO` 而不是让默认值随编辑器变化，是因为 Godot 不保存与默认值相同的设置。若默认值会变，用户在 4.5 中明确选择的 4.5.1 不会写入 `project.godot`，换到 4.8 编辑器后就会变成 4.8.0。
    - 该设置同时用于诊断模块和构建副本，使编辑器诊断与构建看到同一份 API。
    - 编辑器低于 4.8 而设置为 4.8.0 时，构建前拒绝并说明原因，因为产物无法在该编辑器中加载。
- 插件自带的原生库固定用 4.5.1 目标构建，一份产物同时用于 4.5 和 4.8 编辑器。

## 5. 4.8 的语言语义变化

### 5.1 已确认的两处

| 行为 | 4.5 | 4.8 | 上游原因 |
|---|---|---|---|
| 内建属性的打包数组索引写，如 `polygon2d.polygon[0] = v` | 写回属性 | 不写回，改动丢失 | `Variant::is_type_shared` 把打包数组列为共享类型，编译器因此不再生成写回（提交 `6d06b3a7d`） |
| `char(code)` 的合法范围 | `0` 到 `2^32 - 1` | 拒绝 `0`、代理项和大于 `0x10FFFF` 的值 | `gdscript_utility_functions.cpp` 收紧校验 |

脚本属性的索引写在两版中结果相同，不受影响。

### 5.2 处理

两个目标都保持 gdcc 现有语义，不按目标版本分叉：

- 索引写：写这行代码的意图就是修改属性，保留写回能满足它；分叉会让同一份源码在两个目标上静默得到不同结果。代价是 4.8.0 目标与 4.8 解释器在这一点上不一致。
- `char`：只影响本来就无效的输入，`String.chr` 在两版引擎上对 `0`、代理项和越界值的返回相同。

这两处差异写入用户文档。

## 6. 实施步骤

每步完成后都应处于可编译、定向测试通过的状态。改动按不超过 8 个文件分批提交补丁。代码注释不得引用本文或待办事项。

步骤 3 完成后，RPC 协议就能接受 `V480`，但描述文件、编译期诊断和入口分别在步骤 4 到 6 才完成。**步骤 7 验收之前不发布包含 `V480` 的版本**，不为中间状态增加临时开关。

运行引擎测试前必须确认 `GODOT_BIN` 指向存在的文件。路径无效时这些测试会静默跳过，**跳过数不为预期值即视为未验收**。

### 步骤 1：分发入口、vtable 双列与元数据方法改名

进展：两列与统一入口已接入，元数据改名和插件检查已完成。4.5.2 元数据、擦除和项目端到端试跑 9 项通过（含三层链、内部类及没有元数据的扩展类）。审阅前的 4.5.2 回归共 27 个测试类、539 项，538 通过，只有要求 4.6+ 的 `lspLookupProxiesHoverAndDefinition` 按预期跳过。4.8 引擎回归 347 项，343 通过、0 跳过，仅 §7.3 的 4 个编辑器基线用例失败。两次回归均使用 4.5.1 目标。

元数据改名与分发必须一起交付，否则 4.8 上仍会有撞名。

改动：

- `CGenHelper`：在 vtable 区段旁新增“绑定入口”区段，作为 `$bound`、`$dispatch`、`$virtual` 符号、userdata 表达式与注册角色的唯一发布点；`renderVtableInstanceInitializer` 直接输出两列。模板中重复三处的“有默认值取 `$default_ud`，否则取实现地址”收敛到这里。
- `entry.h.ftl`、`entry.c.ftl`：按 §3.2 到 §3.4 修改，删除每类的 `_class_call_virtual_with_data`。
- `CCodegen.validateFileScopeSymbolsDisjoint`：移除 `_class_call_virtual_with_data` 后缀；登记 `gdcc_bound_entry` 与 `gdcc_class_call_virtual_entry`，步骤 2 另登记 `gdcc_class_member_taken`。按实际生成条件登记 `$bound`、`$dispatch`、`$virtual` 及相应的 `_call`、`_ptrcall` 适配函数。源码标识符不能含 `$`，但合成函数可以：`Probe.score(bound: int = 1)` 的默认值辅助函数与 `Probe__default.score()` 的绑定入口都会生成 `Probe__default_score$bound`。
- `CClassMetadataSupport`：按 §3.7 生成名字。`FrontendSyntheticPropertyHelperSupport` 的保留前缀提示文字同步新形式。
- `gdcc_class_name_eraser.gd3`：先用 `class_has_method` 检查，再读取元数据。

需要更新的文本断言：

- 分发：`CCodegenTest`（engine virtual 转发与默认值 userdata 段）、`CCodegenOnreadyTest`（`_ready` 分派段）、`CVtableCodegenTest`（实例初始化串）、`CPortabilitySurfaceTest`（若涉及）。
- 元数据：`ApiCompileClassMetadataTest`、`CCodegenTest`、`CCodegenEngineMethodBindHeaderTest`、`EditorAddonScriptLanguageEngineTest`、`ProjectCompileEndToEndTest`。

只允许因符号形态变化而改断言，断言所保护的语义必须保留。

新增测试：

- `CBoundEntryCodegenTest`：普通方法和协程的三层链上引入者注册 `$dispatch`、覆写者不注册、兄弟分支与无关方法注册 `$bound`；分开验证默认值 userdata、`_init` 不注册及非 tool `_process` 的 `$virtual`。协程启动和返回结果由下面的脚本实测。
- `CBoundEntryRuntimeTest`：编译完整生成的 C，直接调用 `get_virtual` 验证 `ScriptLanguageExtension` 和两种 `PhysicsServer*Extension` 的 `_init` 命中本类 `$bound`，普通构造器和未知方法不命中。使用 `entry` 作为 slot 引入类名、`userdata` 作为带 `@onready` 的子类名，覆盖分发函数和 `_ready` 适配函数中的 typedef 遮蔽。
- 运行时夹具 `runtime/virtual/dispatch_from_script_static_type.gd`，分三组：
    - 传入全部参数：以父类类型、子类类型、`Variant`、`call()`、`Callable` 五种方式调用普通方法和协程覆写，都得到子类实现。
    - 动态缺参：以 `Variant`、`call()`、`Callable` 三种方式调用，都由子类的默认值补齐。
    - 静态缺参：GDScript 解析失败，与改动前相同。该脚本单独加载，不与前两组放在同一个文件里。
- 运行时夹具：显式调用 `_process`、`_ready` 与引擎回调共存，沿三层链验证。
- `GodotEditorHotReloadIntegrationTest`：把方法在父类和子类之间来回移动，交替热重载，新建实例和已有实例都得到当前版本的结果。
- 元数据：三层链和内部类各自的 `source_path` 指向自身源文件；有 gdcc 父类的类能擦除 `class_name`；没有元数据的扩展类不擦除，且不产生脚本错误。

验收：

- [x] 上述测试与 `CallMethodInsnGenTest`、`CVtablePlannerTest`、`CallMethodInsnGenEngineInheritanceTest`、`GdScriptEngineVirtualOverrideRuntimeTest`、`GdScriptUnitTestCompileRunnerTest` 在 4.5.2 上全部通过。审阅后的原生入口、注册角色、绑定与构建补测共 173 项，全部通过、0 跳过。最后修正 `_ready` 适配函数后，4.5.2 批次通过原生探针 1 项、onready 生成 79 项、引擎虚函数 20 项，4.8 上同一组引擎虚函数 20 项全部通过。
- [x] 同一批引擎测试在 4.8 上通过，输出中 `already has member` 计数为 0。唯一允许的失败是 `CallGlobalInsnGenEngineTest` 的 `char(0)`，它在步骤 7 解决。
- [x] `EditorAddon*` 引擎测试在 4.5.2 上 0 失败；在 4.8 上除 §7.3 的 4 个用例外全部通过。
- [x] `direct_calls` 场景的 13 个用户方法体与改动前逐字节相同，内部调用没有新增间接。该对照在启用步骤 2 的父子 static 同名诊断之前完成。
- [x] 三种 C 编译后端都能编译生成代码（现有各后端集成测试通过）。

### 步骤 2：消除撞名引起的热重载崩溃

进展：已接入用户成员检查，生成 20 项固定绑定，运行时按实际引擎版本检查类是否存在及成员占用。`check-fixed` 扫描实际目录时另发现头文件名、宏拼接前缀、接口初始化函数及引擎枚举值误报，已区分预处理片段并补齐实际提供的符号，扫描通过。

改动：

- 前端新增独立的成员撞名检查类，由 `FrontendClassSkeletonBuilder` 在成员填充完成后调用。本步骤只实现 §4.4.1，不依赖版本轴。`frontend_rules.md` 与 `diagnostic_manager.md` 同步，并写明信号之间同名的现有合同不变。
- 固定绑定表增加 §4.3 的六个 ClassDB 查询，用绑定工具重新生成 `godot_fixed_binding.h/.c`。`FixedGodotBindingsTest` 断言的符号全集从 14 个变为 20 个，同步更新。
- 手写运行时头文件中增加占用检查；`entry.h.ftl` 的 `gdcc_bind_method*` 在注册前调用它。

新增测试：

- 前端：§4.4.1 表中每一行一个用例，另加跨一层无声明的中间类、内部类、源文件顺序为子类在前。不报错的三种情况各一个用例，另加无继承关系的类中的同名成员。实例属性遮蔽父类 `static var` 的现有用例保持通过。
- 前端恢复：对撞名的子类方法运行完整语义分析，方法体内另有一处类型错误。同时得到撞名诊断和方法体内的类型诊断，且编译被阻止。补全测试只能证明成员还在，不能证明方法体仍被分析。
- 热重载：一个类的方法同时与引擎的方法（4.5 已有的 `get_index` 与 4.8 新增的 `draw_ellipse` 各一）、属性、信号、常量、枚举、枚举值同名，且父子类都声明 `_static_init`，连续热重载 20 次。
- 同一用例对照两类调用。静态解析的调用在两个引擎上都得到子类实现。按名字查找的调用（GDScript、`call()`、`Variant` 接收者、`Callable`）在 4.5.2 上得到子类实现，在 4.8 上按 §4.3 的表逐类断言：与引擎方法同名时得到引擎的结果或参数错误，与引擎其他成员同名时报方法不存在，`_static_init` 得到父类实现，并出现对应警告。`Callable` 用 `Callable(obj, &"position")` 按名字构造，因为 `obj.position` 会先解析成属性。

验收：

- [x] 前端用例通过，诊断定位到子类声明，文本包含两侧类名与成员种类。`CompletionServiceTest` 与 `FrontendClassSkeletonTest` 不修改断言即通过。
- [x] `src/test/test_suite` 全部夹具与编辑器插件源码编译时不出现新增撞名诊断。4.5.2 回归覆盖 253 个单元脚本及清单校验、14 个 benchmark 编译、插件 `.gd3` 整体编译。
- [x] `FixedGodotBindingsTest` 通过，`check-fixed` 不报告缺失符号。
- [x] 热重载用例在两个引擎上都完成 20 次重载，进程正常退出。4.8 上每个撞名方法都有警告，输出不含 `already has member`。修正分发入口后，两版引擎的 60 个运行时脚本和 2 个热重载用例分别全部通过。
- [x] 对照：步骤 1 产物未加检查，同一用例（`src/test/resources/collision` 的 8 个撞名方法）在 4.8 上第一次加载就对每个撞名方法报 `already has member`，证明用例有效。不以崩溃作为判据，因为崩溃发生在第几次重载并不固定。
- [x] 对撞名方法，`ClassDB.class_has_method(C, m, true)` 在 4.5.2 上仍为真，证明注册行为没有改变；在 4.8 上为假。
- [x] 步骤 1 的运行时夹具在 4.8 上不出现撞名警告，证明没有误报。

### 步骤 3：版本轴与资源布局

进展：目录按独立批次移动，未执行 Git 提交。已从 4.8 官方二进制导出 API 和接口头，生成六组绑定；版本识别、共享头分目录和 RPC 枚举已接入。独立 JustClang 探针在 4.8 上加载成功，校验了 `Vector2.inverse()` 的数值、`Basis.is_orthonormal()` 正反例及 `AccessibilityServer.is_supported()`。探针使用手写描述文件，产品描述文件的版本选择仍在步骤 4。迁移后包含双版本原生编译、生成物一致性、前端诊断及共享目录交替构建的定向测试共 464 项通过、0 跳过。

改动：

- 用独立的纯移动提交完成 `include_451/gdcc` 到 `include_common/gdcc`、`template_451` 到 `template`，同时更新引用这些路径的测试与文档。
- `GodotVersion`、`ClassRegistry.godotVersion()`、`ExtensionApiLoader`（`loadDefault()` 改为 `loadVersion(V451)` 的委托，去掉重复缓存）。
- `CProjectBuilder`：按版本抽取，共享目录加版本子目录。
- `GodotBindingProvidedSymbols`：缓存改为按版本，接口头与 API 都取自注册表的版本。
- `FixedGodotBindings`：两个版本共用一张表，版本号只影响文件头标签；去掉只有一个实现的抽象层。
- `GodotBindingTool`：`--gde` 接受全部支持的版本，帮助文本同步；无全局常量时的注释改为使用实际版本号。`check-fixed` 省略 `--header` 时，现在按“`godot` 与 `gdcc` 同级”推断接口头，资源拆分后不再成立，改为从 `include_<短版本号>/godot` 推断。
- 新增 `extension_api_480.json` 与 `include_480/godot/**`。前者取自 4.8.0 官方二进制的 `--dump-extension-api`，`gdextension_interface.h` 取自同一二进制的 `--dump-gdextension-interface`，其余全部由绑定工具生成。

需要更新的断言与合同：

- `CProjectBuilderSharedIncludeTest`：断言的共享路径加版本子目录。
- `RpcJsonCodecTest`：`GodotVersion` 的协议取值表是全集断言，加入 `V480`；`json_rpc_service_implementation.md` 的枚举取值表同步。
- `FixedGodotBindingsTest`：接口头推断的正反用例改用新布局；验证两个版本的符号集合和生成结果，不依赖特定版本的实现类。
- `GodotBindingToolAbiSupportTest`：不支持版本的用例改用两个版本之外的取值。

新增测试：

- `ExtensionApiLoader` 先后加载两个版本，联合类型映射不冲突，两份 `ClassRegistry` 互不影响；交替验证仅在 4.8 接口头提供的 `godot_mem_alloc2`，避免 API 的 builtin 符号掩盖缓存串用。
- `check-fixed` 拒绝不存在或非目录的扫描根，避免旧路径在迁移后空扫描通过。
- 生成物与仓库一致性断言（`GodotBuiltinGeneratorTest`、`FixedGodotBindingsTest`、`GodotInterfaceGeneratorTest`）对两个版本参数化。
- 两个目标的工程共用同一个共享目录并交替构建，各自的 `godot_abi.h` 内容正确。

验收：

- [x] 纯移动前后用同一三层覆写工程对照：4 个生成文件及 46 个抽取文件逐字节相同（仅忽略 `compiled_at`）。旧版 `HashSet` 在不同 JVM 启动方式下会改变包装函数顺序，已改用声明收集顺序。对照两侧使用相同的有序渲染器。
- [x] 对比步骤 2 的版本，4.5.1 的 18 个绑定生成文件逐字节一致。Variant 转换表沿用仓库已有顺序，避免 `Map.ofEntries` 跨进程随机重排声明和定义。
- [x] `check-fixed` 在省略 `--header` 时对两个版本都通过。
- [x] `Vector2.inverse()`、`Basis.is_orthonormal()`、`AccessibilityServer` 用 `V480` 编译成功；用 `V451` 编译时报“找不到成员”，不进入代码生成。

### 步骤 4：CLI、API 与描述文件

改动：`GdccCommand`（`--gde` 解析、说明与错误提示）、`GdextensionMetadataFile`（`render`、`write`、`renderMultiPlatform` 增加版本参数）、`GodotProjectPublisher`（从 `CompileResult.compileOptions` 取版本）、所有测试调用点。

新增测试：`--gde 4.8.0` 与 `--gde 4.8` 等价；不支持的版本返回用法错误并列出可选值；两种目标的 `compatibility_minimum`；同一描述文件先后发布两个目标时取最后一次的值，其他平台的库条目保留；切换目标后分析快照失效并按新 API 重新分析。

验收：

- [x] `GdccCommand*Test`、`GodotProjectPublisherTest`、`GdextensionMetadataFileTest`、`RpcJsonCodecTest`、`ApiCompileOptionsTest`、`ProjectCompileEndToEndTest` 通过。连同两个引擎测试工具的回归，共 161 项通过，0 跳过。切换目标后旧快照的版本落后于模块，重新分析同一份 `Vector2.inverse()` 源码时诊断随目标变化。
- [x] 命令行 `--gde 4.8.0` 编译工程，4.8 中 `Vector2(2, 4).inverse()` 输出 `(0.5, 0.25)`；同一产物在 4.5.2 中报 `GDExtension only compatible with Godot version 4.8.0 or later`。
- [x] 项目设置明确选择 4.8.0 时，CLI 省略 `--gde` 仍取 `V451`，显式 `--gde 4.8` 取 `V480`。帮助和项目模式集成测试已明确此边界。

### 步骤 5：4.8.0 目标与引擎成员撞名的诊断

改动：在步骤 2 的检查类中加入 §4.4.2，`GodotVersion.uniqueClassMemberNames` 为假时不执行这部分。`frontend_rules.md` 与 `diagnostic_manager.md` 同步。

新增测试（每项都对 `V480` 断言诊断、对 `V451` 断言不新增诊断）：

- 警告：方法与引擎属性、信号、常量、枚举、枚举值（`PROCESS_MODE_INHERIT`）同名。枚举值用例中间隔一个 gdcc 父类。
- 错误：覆写引擎非虚方法（`get_index`、`draw_ellipse`）；变量与引擎属性、方法、枚举值同名；信号与引擎方法、枚举值同名（`Node2D` 子类声明 `signal draw_ellipse`）。其中一例断言方法体内的其他错误仍然报出。
- 两个版本都无诊断：引擎虚函数覆写；`_init`；`_static_init`。

验收：

- [x] 双目标前端用例及 4.8 重载用例共 33 项通过，0 跳过。诊断定位到用户声明，文本包含两侧类名与成员种类，方法体继续检查。
- [x] `CollisionChild` 的 5 类警告及两例非虚方法在 4.8 首次加载和 20 次重载时各跳过注册 21 次。启用诊断前，以 `V480` 编译 `Node2D` 子类，4.8 的 `add_property` 对 `position`、`get_index`、`PROCESS_MODE_INHERIT`，`add_signal` 对 `draw_ellipse`、`PROCESS_MODE_ALWAYS` 各报一次 `already has member`。全部夹具留给步骤 7 验收。

### 步骤 6：编辑器插件

进展：已接入项目设置、构建工具栏、诊断模块与构建副本。两版真实编辑器均验证了 `AUTO`、显式保存、源码不变时切换诊断，以及分析中、创建模块中切换目标。4.5.2 单独隔离 gdcc 标记，因为该编辑器的 GDScript 语言服务器也会拒绝 `Vector2.inverse()`；4.8 同时启用两路诊断。4.5.2 拒绝构建 4.8.0 且不创建构建目录。插件自带库继续用 4.5.1。

改动：

- `plugin.gd`（注册设置）、`gdcc_build_toolbar.gd`（选项）、`gdcc_project_manager.gd`（写入 `godotVersion` 与 `compatibility_minimum`，拒绝在低版本编辑器中构建高版本目标）。
- `gdcc_module_lifecycle.gd3`：创建诊断模块后先设置目标版本，成功后才进入就绪状态。
- 切换目标时复用现有的通道重置（`service_reset_channel`）。源码文本没有变化，缓存按源码版本判断仍是“最新”，只重新分析不会刷新编辑器里的错误标记。通道重置会让在途结果失效、清空缓存与镜像记录、重新上传全部源码，合并后按“新可读”触发编辑器重新校验，因此不需要给缓存键增加版本分量。
- 切换目标时服务端地址不变，旧模块由现有的“同名模块已存在则删除重建”路径处理，不得再排队删除它，否则迟到的删除请求可能删掉刚重建的模块。有两处会排队：切换入口不调用 `_abandon_owned_module`；`_on_diag_create_done` 收到过期的创建成功回调时，只在发送地址与当前地址不同的情况下才排队。
- 同端点重置保留模块所有权，过期创建成功也记入所有权；若重建前卸载，仍需删除。构建中修改目标时，等本次构建结束再应用最新设置；源码同步后及编译副本准备完毕后检查诊断会话，防止重连后误用同名的新模块。
- 解决 §7.3 的 4 个用例。

新增测试：`AUTO` 在 4.5 编辑器中得到 4.5.1，在 4.8 编辑器中得到 4.8.0；明确选择的 4.5.1 会保存到 `project.godot`，换到 4.8 编辑器后仍是 4.5.1；设置为 4.8.0 时诊断模块接受 4.8 才有的 API，设置为 4.5.1 时报错；**不修改源码**，来回切换设置，当前标签页的错误标记随之出现和消失；分析进行中切换设置，旧结果不写入缓存；创建诊断模块的请求尚未返回时切换设置，最终只留下新目标的模块，且没有针对它的删除请求；构建副本携带相同版本；描述文件的最低版本正确；4.5 编辑器选择 4.8.0 时构建被拒绝且不产生文件。

验收：

- [x] `EditorAddon*` 在两版上均无遗留失败。首轮各有两个本地化失败，补齐动态 `AUTO` 翻译和 `Godot Version` 属性名清单后，两个引擎分别复测目录、工具栏和目标切换 8 项，全部通过。
- [x] 4.8 图形编辑器实测：打开明确设置为 4.5.1 的项目，`inverse()` 标红；切换至 4.8.0 后标记消失，原脚本未修改，构建成功并注册 `TargetProbe`。已录制切换过程。
- [x] 4.8 新增竞态回归：修复前构建同步时改目标会跳过构建，改目标立即卸载会遗留模块。修复后本次 4.8 构建成功，随后诊断切到 4.5.1；真实 RPC 暂停创建响应后切换，仅有同名冲突的创建、删除、重建三次请求，卸载后查询返回模块不存在。

### 步骤 7：测试矩阵与基线

改动：

- `GodotGdextensionTestRunner` 提供引擎版本查询（运行一次 `--version` 并缓存），供断言按引擎版本取值或跳过。
- `GdScriptUnitTestCompileRunner` 从环境变量 `GDCC_TEST_GODOT_TARGET` 读取编译目标，未设置时为 `4.5.1`。选择环境变量是因为它和 `GODOT_BIN` 一样能直接传到测试进程，而定向测试脚本不接受 `-D` 参数，构建脚本也不转发系统属性。为避免“以为测了 4.8.0，实际测的是 4.5.1”：
    - 值无法识别时抛异常，不回退到默认值；
    - 目标高于运行引擎时测试失败，而不是跳过；
    - 描述文件的 `compatibility_minimum` 随目标变化，运行前断言两者一致；
    - 每次运行后等标准输出和错误输出均读取完毕，再断言不含 `already has member`。普通 `run` 仍可在停止信号到达时立即返回。
- 其余写死 `V451` 的测试不改。
- `CallGlobalInsnGenEngineTest`：以引擎为参照的字符集合在 4.8 上去掉已被引擎拒绝的取值，被去掉的取值改为直接断言 gdcc 自身的约定。
- `PackedArrayReferenceSemanticsDualRunTest`：基线文件增加按引擎版本覆盖的条目，只有 `BUILTIN_PROPERTY_SUBSCRIPT_WRITE` 在 4.8 上有不同的解释器期望值；gdcc 的期望值不变。
- 新增 `Godot48TargetEngineTest`：以 `V480` 编译并在 4.8 中验证 §2.5 的新 API、成员覆写、热重载各一例，以及 §5.2 的两项语义（`char(0)` 等取值的结果、打包数组索引写会写回）。引擎低于 4.8 时跳过。

验收：见 §7.2 的矩阵。另外，全部夹具以 `V480` 编译时没有因 §4.4.2 的诊断失败；出现警告的逐个说明其在 4.8 上的注册结果。

进展：已接入运行引擎版本探测、显式测试目标、兼容性与注册检查。4.8 上 `char`、打包数组双跑及目标选择正反例通过。`V480` × 4.8 完整一轮 256 项通过，0 跳过（含 253 个脚本夹具、目录与目标选择检查，以及覆盖新 API、覆写、重载、两项语言语义的引擎用例）。没有引擎成员撞名诊断或跳过注册警告。

- [x] 补跑 4.8 新 API、字符、打包数组和 20 次撞名重载用例通过。4.8 真实引擎探针在停止信号前连续输出 100 条信息，修复前 12 次中有 1 次遗漏末尾诊断，修复后 12 次均收齐，每次都读到 5 条预设的注册冲突。另有独立测试验证停止信号后的延迟错误输出。

### 步骤 8：文档

- 改写：`virtual_override_vtable_implementation.md` §3、§5、§8、§9；`onready_class_implementation.md` §5.4；`explicit_c_inheritance_layout_contract.md` 的转换例外清单；`hot_reload_implementation.md` 中方法归属变化与撞名跳过的说明；`gd3_editor_integration_implementation.md` §7.1、§7.2。
- 增补：`godot_binding_implementation.md` 与 `doc/gdcc_runtime_lib.md`（双版本生成流程与命令）、`backend_build_system_implementation.md`（资源布局与共享目录）、`cli_implementation.md` §4.4、§4.5、§5；`gdscript_language_functions_implementation.md` 与 `packed_array_implementation.md`（§5 的语义取舍）；`doc/test_suite.md`（目标与引擎矩阵）；`frontend_static_var_implementation.md` §3.1（实例属性不再允许与祖先的实例属性同名）。
- 用户文档 `README*.md`、`help/cli-usage*.md`：版本选项、4.8 上的撞名限制、不要使用下划线开头的引擎内部名称、升级 gdcc 后第一次构建前关闭 4.8 编辑器。这些文件在授权修改范围之外，动手前需取得许可。
- 本文改写为事实源，删除步骤与决策过程。

验收：

- [ ] 文档中不再有 `template_451`、`include_451/gdcc`、`_class_call_virtual_with_data`、无后缀的 `_gdcc_get_metadata` 的失效引用。
- [ ] 每份改写的文档与代码逐条核对一致。

## 7. 验证策略

### 7.1 资源约束

- 所有引擎测试共用一个 C 编译缓存与共享头文件目录，避免每个工程各存一份。
- 每轮测试前后检查磁盘。`tmp/` 超过 25 GB 或磁盘剩余低于 120 GB 时中止。单轮完整引擎回归的实测峰值约 5.4 GB。
- 引擎路径与编译目标都不是 Gradle 的任务输入。切换时先运行 `cleanTest` 清除测试结果，否则会被判为最新而不执行。不运行完整的 `clean`。

### 7.2 验收矩阵

| 编译目标 × 引擎 | 范围 | 标准 |
|---|---|---|
| 4.5.1 × 4.5.2 | 全部引擎测试 | 0 失败 |
| 4.5.1 × 4.8 | 全部引擎测试 | 0 失败；`already has member` 为 0，专门验证撞名的用例除外 |
| 4.8.0 × 4.8 | `GdScriptUnitTestCompileRunner` 驱动的全部夹具，加 `Godot48TargetEngineTest` | 0 失败，0 跳过 |

本轮记录（每次切换均先 `cleanTest`，非全库 `clean`）：

- 4.5.1 × 4.5.2：590 项，首轮 586 通过、2 个本地化失败、2 个预期跳过（要求 4.6+ 的 LSP lookup 与要求 4.8+ 的 `Godot48TargetEngineTest`）。
- 4.5.1 × 4.8：590 项，首轮 588 通过、2 个相同的本地化失败、0 跳过。未发现 `already has member`。
- 两轮本地化修复均按步骤 6 定向复验，未整轮重跑两组 590 项。审阅修复后，4.8 定向回归 81 项、编辑器补测 9 项，4.5.2 定向回归 48 项，均为 0 失败、0 跳过。两版均覆盖诊断恢复、构建副本、超时重建、目标切换和输出收集。
- [x] 4.8.0 × 4.8：启用完整输出收集后重新执行全部 256 项，0 失败、0 跳过。描述文件最低版本为 `4.8`，未出现 `already has member` 或跳过注册警告。

插件用例在 4.8 上运行时，插件自带的库仍是 4.5.1 目标，示例工程按 `AUTO` 使用 4.8.0 目标。另保留一个明确选择 4.5.1 目标的构建用例。

第三行的运行方式：

```bash
./gradlew cleanTest --no-daemon --info --console=plain
GODOT_BIN=<4.8 可执行文件> GDCC_TEST_GODOT_TARGET=4.8.0 \
  script/run-gradle-targeted-tests.sh --tests GdScriptUnitTestCompileRunnerTest,Godot48TargetEngineTest
```

### 7.3 插件测试基线

4.8 上原有 4 个编辑器基线失败。复现后保留原有布局和行为断言，调整测试环境和控件访问：

| 用例 | 失败步骤 | 原因 | 处理 |
|---|---|---|---|
| `lspOutlinePopulatesEditorMembers` | `editor_outline` | 4.8 的成员大纲由 `ItemList` 改为 `Tree`（上游提交 `cd3ee9d56`），测试按 `ItemList` 查找 | 测试按引擎版本查找对应控件，并确认大纲内容和跳转行号正确 |
| `dockCompileCopiesDiagnosticsModule` | `mixed_editors` | 4.8 合并了文本与着色器编辑器（`65e5dfd48`）。测试模拟“打开”对话框后，文本文件没有出现在已打开的编辑器中 | 通过 `EditorInterface.edit_resource` 打开 JSON 文本资源，检查混合标签页 |
| `buildToolbarSharesProjectManagerAndNavigatesSettings` | `popup_reopen_size` | 无头视口过小，重开时弹窗比请求尺寸 342 × 300 多出 6 像素，内容高 288 而非 282 | 使用 1440 × 900 的测试视口，原 ±1 像素断言、鼠标点击和提示文本断言通过 |
| `setupInstallsAndValidatesCachedCompilersWithoutBlockingEditor` | `window_bounds` | 无头根窗口仅 64 × 64，向导最小尺寸 336 × 204，无法满足高度不超过窗口 80% 的断言 | 使用 1280 × 720 测试视口，保留全部边界断言 |

### 7.4 CI

建议在 `.github/workflows/ci.yml` 的 Linux x64 上增加一个使用 4.8.0 引擎的任务，运行上表后两行。其他平台仍只跑 4.5.1。工作流文件在授权修改范围之外，动手前需取得许可。

## 8. 待确认事项

设计决策已全部确认，见 §0。以下文件在授权修改范围之外，动手前需逐次提醒用户并取得授权：`.github/workflows/ci.yml`（步骤 7）、`README*.md` 与 `help/*`（步骤 8）。

`build.gradle.kts` 已把 `src/main/c/codegen` 整体作为资源目录，不需要修改。
