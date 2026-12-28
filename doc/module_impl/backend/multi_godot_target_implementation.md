# 多版本 Godot 编译目标

**编译目标**决定分析和构建使用的 API、绑定及扩展的最低版本。**运行引擎**决定加载时的 ClassDB 行为。例如，以 4.5.1 为目标的库加载到 Godot 4.8 时，仍按 4.8 的规则注册成员。

## 1. 目标与选择入口

`GodotVersion` 定义目标，`CompileOptions.godotVersion` 将选择传给分析与构建。

| Godot API | CLI `--gde` | Java / JSON-RPC | 资源后缀 | `compatibility_minimum` |
|---|---|---|---|---|
| 4.5.1 | `4.5.1` | `V451` | `451` | `4.5` |
| 4.8.0 | `4.8.0` 或 `4.8` | `V480` | `480` | `4.8` |

[CLI](../cli/cli_implementation.md)、[API](../api/rpc_api_implementation.md) 和 [JSON-RPC](../api/json_rpc_service_implementation.md) 默认使用 4.5.1。[编辑器插件](../editor_addon/gd3_editor_integration_implementation.md) 默认按编辑器版本选择项目目标，诊断和构建共用该选择。

当前开发目标为 4.8.0。CI 只使用 Godot 4.8，并显式设置 `GDCC_TEST_GODOT_TARGET=4.8.0`。
4.5.1 只作历史兼容维护，需要时在本机复验。这不改变上述默认值。

`--gde` 选择 API，`--target web-wasm32` 选择平台，二者互不替代。Web 导出要用配套的编辑器和模板。
一个描述文件只有一个最低版本，切换 API 后须重建全部目标。见 [Web 发布与导出](wasm_target_implementation.md#4-发布与导出)。

## 2. API 与构建资源

`ExtensionApiLoader` 按目标加载 API，`ClassRegistry` 从 API 头识别版本。[绑定生成](godot_binding_implementation.md#按目标生成绑定)使用同版 API 与接口头。[构建系统](backend_build_system_implementation.md)按目标隔离生成的绑定，复用运行库和模板。

## 3. 方法归属与分派

两个目标共用[同一套分派机制](virtual_override_vtable_implementation.md)。多态方法只由引入它的类向 ClassDB 注册一次，实际实例决定最终实现。

| 调用来源 | 分派方式 |
|---|---|
| gdcc 静态解析 | 直调或经 vtable 的 `m_` 列调用，默认值取自静态解析的声明。 |
| ClassDB | 普通方法注册 `$bound`，多态方法经 `$dispatch` 读取 `b_` 列，使用最终覆写者的包装函数和默认值。 |
| 引擎虚回调 | 从最派生类向上查找绑定入口，经 `ptrcall` 调用。 |

静态方法没有实例可供分派。[类元数据访问器](../editor_addon/gd3_editor_integration_implementation.md#71-编译期类元数据)以注册类名区分父子类。

## 4. 名称冲突

**编译期。** 两个目标都检查顶层注册名与引擎类名的冲突，以及 GDCC 类链上的方法、实例属性和信号重名。4.8.0 目标还检查引擎祖先占用的成员名。具体诊断和覆写规则见[前端诊断](../frontend/diagnostic_manager.md)。

**加载期。** Godot 4.8 及以上的 ClassDB 在继承链上共用成员名。gdcc 对已占用的方法名发出警告并跳过注册，原因见[热重载](hot_reload_implementation.md#方法归属与重绑定)。静态解析的调用仍使用编译时选定的路径；按名调用只能找到已有方法，或报告方法不存在。

**信号归属。** 两个目标都禁止重声明引擎祖先的信号。GDCC 父子类的同名信号可以通过编译，但两版引擎都只保留父类的注册和参数签名。

## 5. 语言语义与验证

两个目标共用语言语义。与 Godot 4.8 解释器的差异见[打包数组的属性写回](packed_array_implementation.md)和 [`char` 的字符替换](gdscript_language_functions_implementation.md#2-共享语言语义)。[测试矩阵](../../test_suite.md#godot-targets-and-engines)按编译目标与运行引擎分别组合。
