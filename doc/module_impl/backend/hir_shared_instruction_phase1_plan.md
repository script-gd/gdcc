# 共享指令、HIR CFG 与模块 XML：第一阶段实施计划

状态：实施进度见下节。本文不变更现有 LIR、类型系统或 C 后端规范。

## 实施状态

S02 至 S05 已按顺序完成，S02 与 S03 未并行实施。S06 至 S09 的行记录当时的验收结果，不作当前生命周期约定。现行修订见 §3.1 与 §5.3，各阶段进度以本表为准；未列阶段尚未实施。验收门禁见 §5。

| 阶段 | 日期 | 状态与证据 |
| --- | --- | --- |
| S01 基线 | 2026-12-01 | 已验收，两位独立审阅者复核通过，无未关闭的中高风险或阻塞项。干净 `8bf9ebbb` 的 E1–E8 为 1381 通过；修正只读视图误用后的独立补测重跑为 3 通过；初审修订的单次定向验证为 4 通过。三轮采信结果均 0 失败、0 错误、0 跳过，分开统计。未改生产代码。[LIR 兼容基线](#lir-兼容基线)。 |
| S02 机械迁包 | 2026-12-01 | 已验收，两位独立审阅者通过，未要求修订。迁移 68 个生产文件、11 个同包合同测试文件，调整 143 个调用方；79 个搬迁文件除 `package` 声明外不变，旧 Java 引用为 0，57 个 opcode 与旧 `LirInstruction` 根接口不变。冻结树一次实跑 30 个定向选择器，E1/E3/E4/E5/E8 分别 103/209/261/237/80，共 890 通过；另计 3 个独立行为对照全部通过，均 0 失败、0 跳过。E3 的 11 个套件均在新包。S03 顶层 `Operand` 的 E1/E2 合拢门禁留待下一阶段。 |
| S03 公共角色准备 | 2026-12-01 | 已验收，两位独立审阅者复核通过，无未关闭的中高风险或阻塞项。交付公共阶段、操作数角色、函数域及值/块身份和中立 `Opcode`，仅新增 14 个生产文件和 1 个公开 API 合同测试文件，未切换旧消费者。初验旧 1110 个 Java 文件与 S02 逐字一致；最终复验树的 4 个旧指令文件仅有 Javadoc 排版或注解换行，Java 语句未变，其余 1106 个原样。四处排版来源未确认，保留且不计交付。两种树分别实跑 E2 19 项加新合同 5 项、合拢 E1 103 项加 E2 19 项；各自去重后 127 项通过，均 0 失败、0 跳过，不跨轮合计。未发布 HIR CFG 或运行 N4。 |
| S04 原子切换强类型 LIR | 2026-12-01 | 已验收，两位独立审阅者复核通过，无未关闭的中高风险或阻塞项。五根、57 叶、10 族及 LIR 投影、前端和 C 均已切换；4 条启用 HIR、46 条定型未准入、7 条固定 LIR。复审修订区分可选槽的缺席 ID 与真实字符串 `"null"`，只移除确实不可达的检查，实测 C 诊断优先级。JDK 25 全重编通过，冻结的 687 个生产源 `-Xlint:rawtypes,unchecked` 零诊断，真实产物的 1 正例、13 个目标负例符合预期。修订后 E1–E8 分别 105/19/212/261/237/284/191/80，共 1389 项；另计 A 10、B 267、Pack 15，合计 1681 次执行，0 失败、0 错误、0 跳过；不与初审前的 1663 次累加。验收时 Java 改动未提交；未跑全套、Zig/Godot 或 N4。 |
| S05 LIR 投影与变长兼容 | 2026-12-01 | 已验收，两位独立审阅者复核通过，无未关闭的中高风险、阻塞项或架构待决。仅改 4 个测试文件；N1 对 57 个 canonical mnemonic 各验证构造、真实 codec 与投影一次，共 69 项（57+3+9）。五条 call 样例各执行一次，均可检出错序；method 保留重复，global 的结果与函数名不同。三个新增非变量参数负例通过真实 C 生成入口验证。最终 E1/E2/E3/E6/N1/Super 分别 105/19/212/286/69/2，共 693 次执行全部通过，0 失败、0 错误、0 跳过，不与初审前同数累加。687 个生产源与 S04 相同，默认前端 → LIR → C 不变。S06–S14（含生产 HIR CFG/XML）不在本轮；未跑全套或 Zig/Godot。 |
| S06 数据结构和内部构造 | 2026-12-02 | 已验收，两位原审阅者复核通过，D1–D3/B2 已关闭，无未关闭的中高风险或阻塞项。新增 4 个包私有生产文件及 1 份 N2 正反行为测试，覆盖四条启动指令、顺序、身份归属和草稿快照。R2 当轮 5/5 通过，0 失败、0 错误、0 跳过，不与初审轮次累加。未公开未验证函数，未运行 N4。 |
| S07 类型图和结构校验 | 2026-12-02 | 已验收，两位原审阅者复核通过，D1–D4/B1 已关闭，无未关闭的中高风险、阻塞项或架构待决。共 6 个 Java 增量文件，验证类型域和防环、合法共享与深图的正反例、有界失配诊断、定义及控制流结构、逐边及终结形态。R3 当轮 N2 48/48 通过，0 失败、0 错误、0 跳过，不累加早轮。唯一缺终结诊断先于后续读取，保留 IDE 无法跨步骤推导非空的提示，不加重复检查。未做支配或公开验证发布，未运行 N4。 |
| S08 支配校验和发布入口 | 2026-12-02 | 已验收，两位原审阅者复核通过，D1、D2 已关闭，无未关闭的中高风险或阻塞项。共 6 个 Java 增量文件。`finish()` 是唯一公开验证发布入口；发布后结构不可变，不承诺底层类型对象不可变。验证非拓扑块序下的支配固定点和发送点 use，并拒绝只由汇合点首前驱定义的返回值。R2 当轮 N2 57/57 通过，含 9 个包外用例，0 失败、0 错误、0 跳过，不累加初审轮次。未运行 N4。 |
| S09 生产阶段隔离 | 2026-12-02 | 已验收，两位原审阅者复核批准实际终版 R4，B1/D1 已关闭。只新增 1 个 N4 测试文件，生产源码不变。单文件格式化返回后首查与 R3 相同；归档前后续核对发现 9 处空白差异，来源未确认，保留实际字节。R4 源码与 R3 不同，但重编的测试 class 和 javac 夹具模板均逐字相同。R4 当轮 N4 30/30（29 个单点编译负例各定位唯一预期错误，另有 1 个 parser 用例；包外编译正控另记）、E2 19/19，均 0 失败、0 错误、0 跳过，不累加早轮。 |
| 最小 HIR 生命周期修订 | 2026-12-02 | 已验收，两位原审阅者批准实际 R4。交付同一函数原地编辑、完整验证冻结和显式解冻，只冻结 HIR 结构。R4 当轮 N2 66/66（含 18 个包外用例）、N4 34/34、E2 19/19，均 0 失败、0 错误、0 跳过，不累加早轮。性能沿用相同生产产物的 R2 实测，非 R4 新测：64/4096 条普通指令样本中，暖态解冻与同结果 ID 的单点替换各测得 0 B/op；完整复冻仍读全图并分配临时工作集，不代表其他编辑零分配。 |
| S10 字面量、运算、类型及守卫 | 2026-12-03 | 已验收，两位原审阅者批准实际 R3。新增 22 个现有指令类的 HIR 准入，验证 `ADD` 计数回环与同块读写次序。需要时显式传只读 facts；Object 事实校验最多走 1,024 个类（含根）。Variant → 具体类型按 §3.1 由用户保证载荷，不新增运行时检查。R3 当轮 N2/N3/E3/E5/E7 分别 71/101/212/240/191，共 815 通过；另有 codec 57（含 `get_class_name`）和前端定向 14，合计 886/886，均 0 失败、0 错误、0 跳过，不累加早轮。未新增 C `get_class_name` 分发，未验收 S11 或后续阶段。 |
| S11 构造、绑定和调用 | 2026-12-03 | 已验收，两位原审阅者批准实际 R3，本阶段准入无未关闭的中高风险或阻塞项。新增 8 个构造/绑定和 4 个调用叶，累计 38 个 HIR 准入；复用只读签名，安装时隔离变长实参，冻结逐项核验 SSA。对象专用绑定与调用保留紧邻同 ID 守卫，普通 Object 加名称的 builtin 构造不附加专用绑定校验。R3 当轮 N2/N3/E3/E6/facts/legacy 分别 74/153/212/286/27/54，共 806/806，均 0 失败、0 错误、0 跳过，不累加早轮。R2→R3 分列 4 个授权修复文件与 18 个来源未确认的额外字节变化，后者原样保留并随实际树验证，不计为授权修复。保留 `absf` 的 HIR 绑定正例；§4 的 standalone utility C 回调执行 ABI 仍未修，留待独立阶段，绑定与 C 生成测试不代表原生执行验证。未改变 native C、ABI 或默认 LIR，未验收 S12。 |
| S12 索引、属性和静态访问 | 2026-12-03 | 已验收，两位原审阅者批准实际 R3。新增 8 个索引、2 个属性和 2 个静态访问叶，累计 50 个 HIR 准入，另有 7 个固定 LIR。读取按可证的完整类型或基族约束结果，动态载荷按 §3.1 由调用方负责；属性 Object 路线保留紧邻同 ID 守卫，拒绝未适配的 ABI。修正非单例 Color 元素映射到既有 PackedColorArray 标签，实际 C 生成对照显示相同 guard 与物化路径，不代表原生执行。R3 当轮 N3/E5/E6/E7/facts/legacy/compat 分别 212/240/288/191/42/3/59，共 1,035/1,035，均 0 失败、0 错误、0 跳过，不累加早轮。R1 锁后 15 个来源未确认的额外字节变化按后续实际树取证，不归因；R2→R3 仅 5 个授权 Java 路径变化。未改变 native C 或 ABI，未解锁 S11 遗留的 standalone utility 执行。§5.4 至此完成，不实施或验收 §5.5、模块 XML 或 S13。 |
| S12a 模块声明与受检发布 | 2026-12-08 | 已验收，两位原审阅者批准实际 R2（1,198 个 Java 文件，指纹 `a0086698…`）。交付模块、类和成员声明、只读局部与外部事实链接及原子发布；自建体按模块事实冻结，调用方已冻结体按同一事实完整复验且不改变其状态。D1 保留继承抽象义务并核最近可绑定实例声明；D2/B1 仅以外部事实证明外部静态字段类型，B2 拒同一 caller 函数体绑定两个声明，B3 不把未知名称当作可用；D3/D4 的定向反例已复核。R2 当轮 N5/N2/N3/E2/E6/E7 分别 39/74/211/19/288/191，共 822/822；另三辅助类独立 55/55，均 0 失败、0 错误、0 跳过，不累加早轮。未实施 S12b/S12c 的 XML 读写，未接入默认 frontend → LIR → C 管线；LIR/C 回归不代表原生执行验收。 |
| S12b 规范 XML 写出 | 2026-12-08 | 已验收，两位原审阅者批准实际 R3。交付独立 UTF-8 writer，写前重验并在完整编码后才向调用方流提交；所有类型仅用 `type` 字符串，按结构保留 Callable/Signal 与容器语义；缺省显示名和显式空串不折叠，50 个准入 opcode 的指令字段由同一份定义写出。R3 当轮 N6/N5 为 10/39，共 49/49；四辅助类 N2/N3/operand/shared 为 83/211/5/69，独立 368/368；共 417/417，均 0 失败、0 错误、0 跳过，不累加早轮。D1 为用户接受的限制，不是修复：极端共享签名图展开超出表示容量或可用内存时可在提交前失败，不保证提前诊断。D6a 为非阻塞维护建议，未改。未交付或验收 S12c reader、往返、默认管线接入或原生执行。 |
| S12c 整模块 XML 读取与往返 | 2026-12-08 | 已验收，两位原审阅者批准实际 R2。交付严格 UTF-8 XML v1 reader：先检查整模块结构、预收声明，再绑定函数内块和值身份，以同一 HIR 指令定义构造 record 并复用 S12a 受检发布；独立手写 XML、程序化写→读→写及手写读→写→读通过。R2 保留调用方 EOF 异常对象和流所有权，区分空默认命名空间与额外命名空间绑定，正文形状先于外部事实检查并保留显示名解码原因。R2 当轮 N7/N5/N6/E1 分别 77/39/10/105，共 231/231；独立辅助 N3/operand/shared 为 211/5/69，共 285/285；合计 516/516，0 失败、0 错误、0 跳过，不累加早轮。至此仅完成 §5.5；未验收 S13/S14、默认管线或原生执行。 |

## 1. 目标与边界

- 将 `gd.script.gdcc.lir.insn` 的 **57 条具体指令**迁到 `gd.script.gdcc.insn`，保留每条现有 LIR opcode 的具体实现、文本和运行语义。按 §4 逐条确定 HIR 资格：有可表达、可校验的语义形态就纳入一期，不只迁移示例集合；迁包本身不赋予 HIR 资格。
- 新建可供后续编译器代码直接使用的扁平基本块 SSA HIR，不是测试夹具，也不是 Sea of Nodes。使用目标块参数和每条入边的实参表示合流；`goto`、`go_if` 各自只有一个两层共用的具体 record，边类型分层。
- 交付生产 `HirModule` 及公开的 XML v1 读取和写出 API。每个文档保存整个模块，包括多个类、函数声明和具体函数的 SSA CFG；不以单函数片段或调试打印代替，不承诺单函数文件入口。可读格式沿用 LIR XML 布局与指令行风格，但两者不互读。
- 不改默认编译管线。前端仍输出现有 `LirModule`，现有 frontend CFG 的多生产者合流槽不改写；`CompileTaskRunner` 仍把 LIR 直接交给 `CCodegen.prepare`。后续才设计 LIR → HIR → LIR，包括槽提升、边复制、SSA 消除和生命周期还原。本期不做转换、优化、CLI 接线、C 后端 HIR 接入、LIR 文本或构建配置改动。

## 2. 共享指令 API 与既有 LIR 的边界

**现状。** `lir/LirInstruction.java` 暴露字符串结果、`GdInstruction` 及展平的 `Operand`，`lir/insn/` 的族接口继承它。`VariableOperand` 不区分读入值、写入接收者或消费所有权，`BasicBlockOperand` 只有目标标签。函数变量表持有槽位类型、`ref` 等信息。`ReturnKind` 是 opcode 元数据，不等于 Java 可空性或当前 parser 的拒绝策略。

**提议。** 在 `gd.script.gdcc.insn` 放 `Instruction<P>`、`LirInstruction<P>`、`HirInstruction<P>`、阶段和操作数角色、迁移后的族接口与具体指令。`lir` 保留自己的函数、块、变量表、文本读写和校验器；新 `gd.script.gdcc.hir` 持有 HIR 模块、类与函数、基本块和校验器，`hir` 下的独立 codec 负责 §3 的模块格式。现有族接口继续按职责分组，改为参数化；未逐条确认的家族成员不能仅因实现同一族接口就继承 HIR 资格。将既有 LIR 控制流族接入 LIR 终结接口，现有三个终结指令同时实现 HIR 终结接口；将来 HIR 专用终结指令不必加入该 LIR 族。

类型关系示意（省略元数据和 Java 声明细节）：

```text
LirInstruction<P>, HirInstruction<P> <: Instruction<P>
LirTerminator<P> <: LirInstruction<P>; HirTerminator<P> <: HirInstruction<P>
LiteralIntInsn<P>(Def<P> result, long value) : LirInstruction<P>, HirInstruction<P>
BinaryOpInsn<P>(Def<P> result, GodotOperator op, Use<P> left, Use<P> right) : 同上
GotoInsn<P>(Edge<P> target) : LirTerminator<P>, HirTerminator<P>
GoIfInsn<P>(Use<P> condition, Edge<P> yes, Edge<P> no) : 同上
ReturnInsn<P>(@Nullable Use<P> returnValue) : 同上
AwaitInsn : LirInstruction<Lir>
LirSlot(id) : Use<Lir>, Def<Lir>
HirUse(id) : Use<Hir>; HirDef(id, GdType type) : Def<Hir>
LirEdge(label) : Edge<Lir>
HirEdge(targetBlockId, List<HirUse> args) : Edge<Hir>
```

- 标记接口表达**语义资格**，同一个 `P` 表达该实例的阶段。`LiteralIntInsn<Hir>` 虽实现 `LirInstruction<Hir>`，也不能传给 LIR 消费者。块构造列表、普通指令读写入口（包括可变列表、`listIterator().add/set`）和终结槽均保持精确类型：LIR 用 `LirInstruction<Lir>` / `LirTerminator<Lir>`，HIR 用对应的 `<Hir>`。LIR parser 只构造 `<Lir>`，serializer、LIR 校验器、frontend LIR 生产方和 C 指令消费方不接收 `Instruction<?>`。用模式匹配解构，不允许 raw type、先转 `Object` 再恢复阶段、或新增 unchecked 跨层转换；不得扩大 C 现有 opcode 分发的 unchecked 范围。`Phase`、`Use`、`Def`、`Edge`、`Operand` 及指令/终结能力接口封闭，直接分支在公共包；将来新增 HIR 指令时显式维护 `permits`。独立 Java 25 探针已验证同参数双标记无需包装对象；尚未验证全仓迁移。
- `Use<P>` 表示读入值身份并实现 `Operand<P>`，`Def<P>` 表示结果位置；LIR 可让一个槽实现两种角色，HIR 引用只含身份，类型只在定义上声明。receiver、索引、写入值、捕获和会消费的槽由具体指令区分。属性保留原有具体类型，作为变长列表元素时用带 `P` 的属性项。`ConstructBuiltin`、`ConstructContainerLiteral`、`ConstructLambda` 和五种 `Call` 的 record 组件统一用 **`List<Operand<P>>`**，递归 vararg 元素同样带 `P`。保留各构造器既有的早检、复制或允许共享列表的行为：填充容器仍复制并立即拒绝非 `Use` 元素；`ConstructLambda` 仍按原规则复制；其他原本后端才拒绝的 LIR 非变量参数仍可构造，不转移异常时点。HIR 冻结验证时逐项拒绝可准入指令变长列表内的任何非 `HirUse`（包含 `VarargOperand` 和 literal），不展开或跳过；如需隔离可变列表，在安装该 HIR 指令的写入边界用同一 record 复制该列表，不在每次冻结重建全图，不改变 LIR 的列表别名行为。调用者已有 `List<HirUse>` 时经不同名的工厂或显式列表转换传入，不能新增与 canonical `List<Operand<P>>` 擦除冲突的重载。
- **旧 LIR API 迁移。** 公共 `result()` 返回可空的 `Def<P>`；旧字符串 `resultId()`、展平 `operands()`、`checkEquals(...)` 迁入精确接受 `LirInstruction<Lir>` 的 `LirInstructionOps`。投影提取槽 ID、裸标签、属性和原有次序，serializer 仍单独追加 provenance；C 在精确 LIR 指令上解构后取槽 ID。不把 HIR 边展平。未使用的 `ControlFlowInstruction`、`NewDataInstruction` 的 `getAs*Insn()` 强转方法删除。`ControlFlowInstruction<P>` 继承 `LirTerminator<P>`；`LirBasicBlock` 终结读写、`ControlFlowIntegrityValidator`、`CCodegen` 和 `ControlFlowInsnGen` 同步使用 `LirTerminator<Lir>`，解构后的目标由 `LirEdge.label()` 取得。`exception/LirInsnSerializationException.java` 继续持有失败指令，类型收窄为 `LirInstruction<Lir>`。字符串适配仅走显式 `LirSlot`/`LirEdge` 或固定返回 `<Lir>` 的工厂（如 `LiteralIntInsn.lir(String, long)`）；不新增泛型字符串构造器、不创建第二套 HIR record 或指令 wrapper。
- 公共 `Instruction<P>.opcode()` 返回中立 `Opcode`，其规范文本名由 `Opcode.opcodeName()` 提供。现有 `GdInstruction` 实现它，保留 LIR `ReturnKind`、操作数模式、次序和文本；`LirInstruction<P>` 协变返回 `GdInstruction`。`Opcode` 允许将来新增非 LIR 的身份，实际 HIR-only 指令仍须列入生产 sealed 层次，不加入 LIR enum。本期没有生产 HIR-only opcode。HIR 按具体能力及准入表判定，不以有同名 token 为准。LIR parser 从 `GdInstruction` 取表，`ParsedLirInstruction` 维持穷举分派；serializer 只接 `LirInstruction<Lir>`；C 注册表仍用 `GdInstruction` 和 `<Lir>` 消费者。不能靠包名、opcode 字符串或 marker 的通配符 `instanceof` 公用分派。
- 延续 LIR 的 `resultId` 语义，包括历史宽松文本：有的 `REQUIRED` opcode 在 parser 层仍可缺结果，`assert` 的文本结果前缀会被丢弃，`await` 的缺结果仍报错。HIR 冻结验证时单独执行 §3–4 的结果规则，不把 HIR null/type 校验前移到通用 LIR 构造器。生命周期 provenance 是独立字段；保持 LIR serializer 的显式投影以及 strict/compat 验证，不用共有的 `opcode/result/operands` 三元组重建。保留既有 LIR `checkEquals` 的去重含义，不用它替代包含 provenance 的语义回归断言。保留 `NopInsn` 等现有可观察的比较行为。
- **HIR codec 边界。** XML 直接构造或解构 `HirInstruction<Hir>` 及其阶段角色，只共享词法中确实无阶段含义的工具（如 `StringUtil` 字符串转义），不经 LIR 中转或另造一套指令实体。不用 `GdInstruction` 的 LIR operand/return 元数据决定 HIR 的格式与准入，不调用 `LirInstructionOps`、旧 LIR parser 或 C dispatcher。

## 3. 生产 HIR 模型、校验与模块 XML

### 3.1 函数 CFG 和验证

**结构。** 函数具有有序块集合、显式入口块 ID 和函数签名（有序入参类型、返回类型）。每块有有序参数、按执行顺序存放的普通指令和独立的终结槽。冻结时入口必须存在；入口块参数就是函数的输入定义，数目和类型须与签名逐项相同，不能另建输入定义。冻结时每块恰有一个末尾终结指令；可编辑态可暂缺入口、终结指令或其他待修结构。

**函数生命周期。** 同一个 `HirFunction` 是 CFG 的唯一结构 owner。`create(...)` 直接创建未验证的 `EDITABLE` 函数，可前向引用。原 builder 只作一次性构建门面：`finish()` 对同一函数完整验证并冻结，成功后返回原对象且 builder 永久退役；失败保留编辑，builder 可修正后重试，也可用 `takeEditableFunction()` 显式移交同一未冻结函数后退役。移交不验证，调用方不得把它当已验证结果；builder 不随函数解冻而复活。此规则取代 S08 当时唯一公开发布入口和独立快照的语义，不改其历史验收。

- `freeze()` 在可编辑态对当前图执行完整验证（`validateHirFunction` 及 §4 合同），成功后进入冻结态并返回同一函数。冻结态再次调用 `freeze()` 直接返回原对象，不重新验证。验证失败后恢复可编辑态，保留本次编辑，不回滚、不生成半验证结果。诊断保留函数、块、指令位置或真/假边与实参位置，以及实际/期望信息。冻结后只有显式 `thaw()` 才能恢复编辑；解冻后旧验证和依赖旧内容的分析不再有效。已处于可编辑态时，`thaw()` 不改变状态或内容。验证中和复制调用方传入的块参数列表期间，均拒绝同线程重入写、冻结或解冻。编辑、读视图、冻结、解冻及消费由调用方串行安排，不承诺并发。
- 所有结构写均经同一 owner 的状态和归属门禁，冻结或验证中不能绕过。`setSignature(HirFunctionSignature)` 替换不可变签名对象，可与 `setBlockParameters(entry, …)` 配对做参数精简；两步间暂时不匹配可保留，未修复则不能冻结。`moveBlock(BlockId id, int newIndex)` 的下标是移动后块放置顺序中的零基位置，只重排块清单，保留原块对象、ID 与入口；不重建块载荷。编辑不改函数名或函数域身份，也不自动重写其他位置的引用。
- 函数和块对外提供活的只读结构视图，列表、迭代器或已保留的句柄不能绕过写门禁；同一函数的旧引用能看到显式解冻后的编辑，不是永久独立快照。不承诺原迭代器在结构编辑后还能继续遍历。调用者的外部可变结构列表在写入边界隔离；单点编辑只碰相应结构，冻结/解冻不重建整图或复制未改块与指令。完整 verifier 可读取全图并分配临时分析数据。以验证后函数为输入的消费入口须确认 `isFrozen()`，拒绝编辑态，不静默冻结输入。

**类型和身份。** SSA ID 是函数所属的值身份，不是名字或槽 ID；块 ID 查找也局限于本函数。构造时保留函数归属、拒绝外函数的值/块身份，不把相同的显示名或局部编号视为同一身份。每个定义携带一个 `GdType`，从块参数和指令结果统一建 `ID → (定义点, 类型)` 表；引用不重复声明类型。不引入 `ref`、协程帧或 iterator 状态。冻结仅约束 HIR 结构，不深冻 `GdCallableType` 等底层 `GdType`，不改变既有类型别名。

**冻结时的外部事实。** `freeze(HirInstructionFacts)` 和 `finish(HirInstructionFacts)` 显式接收只读查询，用于依赖的 canonical 类和父链、名称歧义和有序运算符签名；无参 `freeze()` / `finish()` 使用空事实，不隐式加载元数据，需要而缺失的事实按指令合同拒绝。`HirInstructionFacts.fromClassRegistry(...)` 是调用方已加载 registry 的活只读查询视图，不写入 registry；函数不保留该视图，也不侦测事实变化。所有被消费的外部类型、类或运算符事实须自冻结验证到消费结束保持不变。更换相关事实前停止依赖旧结论的消费，随后显式 `thaw()`，并以新事实 `freeze(...)` 成功后再用；已冻结函数即使收到不同 facts 也直接返回同一对象，不重验。需要证明完整 Object 父链的 S10 路线按 exact canonical 名逐级查至已知根，拒绝缺失、歧义、环或超过 1,024 个类（含根）；该上限不施加给无需查类事实的普通 CFG 位置。

- **先校验类型图。** 校验签名、块参数、指令结果及所用的外部签名类型时，先遍历 Array/Dictionary 元素或键值、Packed 元素、Signal 参数和 Callable 参数/返回，再做比较或递归渲染。用对象身份跟踪**当前递归路径**以拒绝环（包括可变 `Callable` 经 `Array` 回到自身），不拒绝合法共享子树；诊断记录位置和类型族，不对有环对象调用 `equals`、`hashCode` 或 `getTypeName()`。任意深度禁止 compiler-only；`void` 只在函数或 Callable 的返回位置合法，不是值或容器成员。保留 Callable 的 `arguments == null`（未知参数）与已知空列表的区别；其他不合法空值拒绝。
- **HIR v1 类型域。** 向量只承认标准 int/float 的 2、3、4 维结构；Packed 数值元素只承认 int 的 8、32、64 位（8 对应 `PackedByteArray`）和 float 的 32、64 位；Packed 向量元素只承认 float `Vector2`/`Vector3`/`Vector4` 或 `Color`，另有 `PackedStringArray`，共十种 Packed 族。按结构识别，不要求 Java 单例。不因 Java 构造器可创建 `Vector5`、Packed int16/float8 或 Packed 整型向量，或 ABI 把未知宽度转成默认值，就接纳它们。typed `Array` 的元素、typed `Dictionary` 的键和值不得直接是 typed `Array` 或 typed `Dictionary`；元素为 `Variant` 的 `Array`、键值均为 `Variant` 的 `Dictionary` 是 bare，单侧 `Variant` 的 `Dictionary` 仍为 typed。bare 容器和 Packed 不受这一直接嵌套限制；不能因此禁止 Callable/Signal 签名内的合法容器。S07 定义的 HIR 局部门禁用于模块中所有类型位点（包括无体签名、属性、signal 和深层成员），程序化发布、reader、writer 同用。此域只约束 HIR，不改全局类型/ABI；可声明的复合类型不等于某个 opcode 有相应运行期/ABI 路线。
- **再比较精确语义类型。** 边、入口和返回使用 HIR 局部的结构比较，不直接依赖 `GdType.equals`：如两个不同的 `new GdIntType()` 仍同型。经确认无状态的类型按具体种类比较；Object 比 canonical 类身份；向量比数值种类和维度；Packed 比族、元素 kind/宽度或元素结构；Array/Dictionary、Signal 参数和 Callable 签名逐成员递归，Callable 也比较 `nativeCallable` 和未知参数状态。未知类型形态拒绝。不得用对象引用、只比 `getTypeName()` 或改用 `checkAssignable`；不全局更改或 intern 现有类型。需要跨 CFG 边转换时须先用已有明确语义的指令物化，无适用指令的组合暂不接纳。

**校验顺序。**

1. 查块 ID 唯一、入口存在、普通指令与终结指令位置正确、所有边目标存在。为每条边保留其发送块和后继位置（包括同源同目标的真/假两条边），先校验实参数量等于目标参数数量。入口没有 CFG 前驱；一期拒绝所有不可达块（包括不可达环），循环用非入口块作为循环头。
2. 收集所有定义并拒绝单函数范围内的重复身份，包括不同块的参数、参数与指令结果碰撞。当前无可直接复用的支配计算，不能用 LIR `ControlFlowIntegrityValidator` 代替。在最小 HIR 内由已校验的终结边建立前驱，入口支配集仅含自身，其余初始化为所有可达块，反复将各块更新为「各前驱支配集交集加该块」直至稳定；仅此处可按前驱块折叠重复边。逐条校验普通操作数、调用/构造变长值列表、条件、返回值及每条边的实参均引用已定义身份。边按各自目标参数顺序校验精确类型。同块参数在普通指令前可用；指令结果只在其后可用，不能作为该指令自身输入。跨块引用要求定义块支配使用点所在块。
3. 终结边实参在**发送边的终结点**被使用，而不是在接收块中使用。回边引用循环头的参数或发送块内此前已定义的值可合法；不能引用只在目的块新定义、且不支配发送点的值。`go_if` 只接受 `bool`，不做 truthiness；`return` 在 `void` 函数中必须无值，其余必须有与签名严格同型的值。
4. 执行 §4 的逐 opcode 合同；遇到 LIR-only、未识别形态、类型/名称事实不足或结果缺失时拒绝，不退回 LIR 规则。支持的有副作用指令保持原来顺序、运行失败行为和对象/容器身份。显式 CFG 仅描述正常控制转移；可失败操作的失败终止不是普通块分支，也不是可删的效果，不在 HIR 显式复制 C `__finally__`。SSA 许可不代表操作纯、没有别名、不会失败或可复制/可删除。此模型不分析内存 SSA、引用计数和生命周期安排。

**`Variant` → 具体类型的转换。** 对显式 `unpack_variant`、以 `Variant` 为输入的 `builtin_cast`、`binary_op` 动态求值器的结果，以及 §4 四种 `variant_get*` 在已准入但读取值型不能唯一静推时直接物化结果的路线，用户负责实际载荷与合法声明匹配。编译器和运行时按这个前提工作，只保留各路线已有的最小兜底，不新增运行时检查、不改 C/ABI。动态索引读取不插入额外的 `unpack_variant`，保留 `valid`、适用的 OOB 及失败行为；声明为 Nil 不额外保证实际载荷是 Nil。冻结仍查 ID、定义、支配、指令形状、静态类型域，以及该声明确有可表示、受支持的转换路线；需要名称的目标须可解析且无歧义。不因现有检查不能证明 Object 子类、容器元素或键值参数、Callable 参数/返回/`nativeCallable` 或 Signal 签名（含零参数）就拒绝合法路线。既有 tag、基族或对象检查不证明更细的载荷形状或绑定签名。例如有合法类型与 ABI 时，显式解箱可声明 `Variant` → `Array[int]` 或 `Variant` → `Node`；这与 `is_instance_of` 的实际类型测试、显式 `object_cast` 的独立分类和运行判定不同，也不放宽非 `Variant` 来源的静态同族改签限制或已知索引值型的独立校验。

**对象存活前置条件。** 对已有 hard-fail 语义的 typed Object 路线（§4 的对象实例调用、属性读写、专用 `construct_signal` 和 `construct_callable` 的 Object 实例绑定），HIR 要求所有实参已物化，且同一块中紧前一条是检查**同一 SSA 接收者 ID**的 `assert_object_live`。不按 `%self` 显示名或 RefCounted 类型推导豁免，不跨任何指令或边沿用先前检查，不插入/移动守卫。普通 `construct_builtin` 的 `Callable(Object, StringName)`、`Signal(Object, StringName)` 不是上述专用绑定，不要求此守卫，也不产生专用绑定已验证的结论。`object_is_null`、类型测试/cast、Variant 索引的 `valid` 失败及 builtin receiver 也不应用此规则。此约束只管新 HIR，不修改已有 LIR 守卫或求值顺序。

**直接构造函数的 CFG 夹具（模型示意，不是 §3.4 的 XML）。**

```text
fn choose(%flag: bool) -> int:
  entry(%flag: bool): go_if %flag, yes(), no()
  yes():  %one: int = literal_int 1; goto join(%one)
  no():   %two: int = literal_int 2; goto join(%two)
  join(%r: int): return %r

fn repeat(%again: bool) -> int:
  entry(%again: bool):
    %zero: int = literal_int 0; %one: int = literal_int 1; goto head(%zero)
  head(%i: int): go_if %again, step(), exit(%i)
  step(): %next: int = binary_op ADD %i %one; goto head(%next)
  exit(%r: int): return %r

同一目标的不同入边：go_if %flag, join(%a, %b), join(%b, %a)
（发送块先定义两个 int，join 有两个 int 参数，两条边分别保留顺序。）
```

反例：`no → join()` 少传实参、改传两个实参或传 `float`；`no` 直接传仅由 `yes` 产生的 `%one`；首条入边用尚未支配它的 `%i`；`%next` 自用或在定义前读；重用 `%r` 作第二个结果；非法跳回入口；找不到目标、无终结指令或 `return` 参数与签名不符。同目标正例要从**已冻结函数的终结指令**读回相同目标，以及真边 `[%a, %b]`、假边 `[%b, %a]` 的实际 SSA ID 次序；再只将假边第 2 项改成 `float`，要求诊断定位假边和该实参位置。对应的 LIR 仍为 `goto join` / `go_if $flag yes no`，没有块参数、边实参或新语法。

### 3.2 模块声明、链接与发布

`HirModule` 持有模块名及有序 `HirClass`。类以 canonical 名为键，持有父类引用和各自有序的 signal、property、函数。保留声明和体的所属关系，不变成无 owner 的模块扁平函数表。合法空模块、无成员类可原样保存；**抽象函数必须无体且非静态，owner 必须为抽象类**。抽象函数只持有签名和元数据，不合成入口或空 CFG。其余函数必须有符合 §3.1 的已验证且仍冻结的函数体，最小空操作体仍有入口块和 `return;`，不能把无块或无 terminator 降格为声明。

| XML 元素及位置 | 一期完整保留的声明数据 |
| --- | --- |
| `<hir>` | `name` 为模块自有名称（非空白，不代替任何类名）；直属类序列。 |
| `<class_def>`（`hir` 下） | 必需 `name`、`super`（canonical 类/父类名），`is_abstract`、`is_tool`，可选 `source_file`、`source_class_name`（逻辑来源路径、源类名，均不充当符号）；直接注解、`<signals>`、`<properties>`、`<functions>`。 |
| `<signal>`（`signals` 下） | `name`、直接注解、必需 `<parameters>` 及有序 `<parameter name="…">` 的类型；不接受信号默认值 helper。 |
| `<property>`（`properties` 下） | `name`、类型、`is_static`、直接注解及可选同 owner 的 `init_func`；只有实例属性可声明 `getter_func`、`setter_func`。缺省不合成或执行 helper。 |
| `<function>`（`functions` 下） | `name`、`is_static`、`is_abstract`、`is_vararg`、`is_hidden`、直接注解、必需 `<parameters>`（有序 `<parameter name="…">`，类型和可选 `default_value_func`）、`<return_type>`；按有无体附 §3.3 的 CFG。签名包括实例 receiver，按下述规则解释，不改名或删参数。 |
| `<annotation key="…" value="…"/>` | class/signal/property/function 的直属数据，key 唯一，value 为自由字符串（含空串）；不把它当类型/指令准入事实或 backend 执行指令。 |

布尔标志可省，默认 `false`，显式值只允许 `true`/`false`；规范写出只写 `true`。类成员容器各至多一个，空容器规范省略；函数、块及 signal 的 `<parameters>` 为空时仍写空元素。同 owner 同类别的成员名不得重复（不引入重载）；参数名在声明签名内唯一。这个模型不保存源码 AST、脚本常量/枚举声明、lambda 捕获及热重载元数据、协程声明/令牌、LIR `ref`、槽/计数器、C 合成清理状态、backend 默认初始化标记或未知扩展。如果输入要求这些未支持的字段或语义（包括 `is_lambda`、`is_coroutine`、`captures`、lambda `meta`），给出所在类/成员的错误并拒绝整个模块，不删除成员、不把标志改成 `false`。`line_number` 是普通 HIR 指令，类的可选来源路径独立保存，不要求读取源文件。

**签名与 helper。** 局部 HIR 实例函数首项必须是精确同型的 Object owner receiver，可以叫 `receiver` 或其他合法名字，且不得有默认值。调用或绑定候选携带来源和实参起始索引：局部实例恰好略过首项一次，局部静态从第 0 项开始；外部候选仍按已有 resolver 的合同，不再剥离一次。投影只给 resolver，不删除签名、CFG 参数或名字，不能证明 lexical `self`。其余所有显式用户形参都是固定参数；`default_value_func` 只能形成连续后缀。`is_vararg` 只允许合同认可的额外实参，不标记任一显式形参为源码 rest，也不推断最后一项、增加槽或丢掉默认项。依赖区别源码 rest 身份的声明无法用 v1 表达；例如 `a=helper, b` 不能因 `is_vararg=true` 就把 `b` 当 rest 而通过。调用仍须显式物化固定实参。

引用的 helper 必须是在**同一 owner** 查到的有体、非抽象函数，不允许在目标上再声明默认参数或变参。返回和参数按 §3.1 精确结构类型核对，不用可赋值或名字前缀代替角色校验：

| 引用角色 | HIR v1 的目标签名和约束 |
| --- | --- |
| 属性 `init_func` | hidden，与属性静态性相同；实例只接 owner receiver，静态零参；返回该属性类型。 |
| 参数 `default_value_func` | hidden，返回该参数类型。静态拥有函数仅可用零参静态 helper；实例拥有函数可用零参静态 helper，或只接 owner receiver 的实例 helper。 |
| 实例属性 `getter_func` / `setter_func` | 非 hidden、非静态的可绑定一般方法；getter 只接 owner receiver，返回属性类型；setter 接 receiver 和一个同型值参数，返回 `void`。静态属性禁止两种引用，仍可有合格的静态 `init_func`。 |

这是 HIR 子集的声明链接合同，并非现有 LIR reader/生成器已作这些检查。手写 LIR 允许默认 helper 返回可赋值但不同型等宽松情形，不因此改变。这里不执行 helper、不补实际调用参数，也不令 GDCC 属性指令路线准入。

**链接与事务边界。** 公共模块 builder 及 XML reader 共用同一完成入口。先收全部 canonical owner，排除局部重名、外部 GDCC、engine、builtin/基础类型（含容器、已知类型/enum）、以及既有 compiler 保留域的碰撞。保留 `compiler::` 类型域与 `_gdcc_coro_state_…__coro__…` 等内部类身份，不把裸 `GdccCoroState` 的展示文字误判为保留类，也不禁合法 canonical `Outer__sub__Inner`。再建立局部声明视图解析父类、成员与签名，允许引用文档中后写的类和成员。`super` 必须是已知的 canonical Object 类，不是 `Vector2` 等 builtin、enum 或类型名匹配的猜测；拒绝继承环与未知符号。对本模块具体类，沿已验证父链检查可见的抽象实例契约：每个须有可绑定的具体实例实现，按去掉 receiver 的参数/返回精确结构类型与变参标志核对，不得以静态/hidden 同名函数充数；尚未实现或缺少必要外部事实则拒绝。抽象类可保留未实现声明。只校验声明契约，不建 vtable 或补合成体。

**模块作用域的最小查询面。** 引擎、builtin、utility 与适用的外部 GDCC 事实由调用方提供只读查询。局部声明和外部事实合成隔离视图，不要求先注册模块；不继承 final `ClassRegistry`、不造假 `LirClassDef`、不写入再移除、不调用 binder、`CCodegen.prepare` 或 emitter。按下列读契约适配既有查询或为确需处增加窄入口（避免与现有传 `null` 的签名歧义），保留 LIR 现有签名和判定：

| 窄查询/回调 | 使用范围与拒绝条件 |
| --- | --- |
| exact canonical Object 查询（分类、父类、abstract/构造事实）及父链关系 | 供 `construct_object`、`object_cast`、成员父链及 typed 容器。构造要求已知可构造非抽象类；按 §4 核对准确结果，不能用空事实、源类别名或 `trim` 让目标通过。 |
| `(起点, 成员种类, 名称)` 的解析及实参匹配 | 返回实际声明 owner、成员与完整签名，供方法、signal、属性查找。局部候选用上述 receiver 投影，外部沿原规则；把 HIR 兼容谓词交给匹配阶段，不先让 LIR 展示名相等决定候选。查到 GDCC 声明不放开 accessor 路线。 |
| 继承静态目标查询（保留起点及 declaring owner） | `construct_standalone_callable` 复用 `StandaloneCallableSpecSupport` 的静态目标事实，可抽只读的静态查找回调；`static_gdcc` 要求起点与声明 owner 都为 GDCC，`static_engine` 要求实际声明 owner 为已知 engine（可经 GDCC 子类访问继承成员），utility 走精确外部 utility 查询。计数/vararg/hash 不代表参数类型，完整 Callable 签名仍须由声明证明。`load_static`/`store_static` 的 GDCC 静态属性路线沿本地及外部父链取实际最近静态属性，同名非静态不遮断，保留原指令起点；原已准入的外部读取按原只读事实；只有已证可写的 GDCC 静态存储可写，singleton/常量不因此可写。 |
| `TypedContainerAbiSupport` 的已知 Object leaf 谓词 | 外部 Engine 或已知 GDCC（含局部声明）才满足对象叶身份；无事实不使用 preview，也不扩大 typed 容器 ABI 的其他条件。 |

兼容谓词先用 §3.1 结构同型，仅在 §4 明许处沿该父链作 Object 上转，或对 Array/Dictionary 的成员沿既有容器协变规则递归（如目标成员为 Variant）；其他槽仍精确同型，不以 `getTypeName()` 相等短路 Callable/Signal 或它们的容器。`ExplicitCastSupport` 的 HIR 适配同样以结构同型和对象父链关系为输入；不改变旧 LIR 的 `checkAssignable`、签名匹配或 cast 判定。

**指令自身的 String 类型字段。** 保留原 typed record 的 String 字段。`object_cast` 等类名只取无歧义的 canonical Object 名；`builtin_cast`/`is_instance_of` 的目标与容器 hint 使用明确有限的语法：无歧义 builtin 或 exact canonical 类名，或原路线认可的单层 `Array[T]` / `Dictionary[K, V]`，逐个用局部加外部事实解析允许的叶，不收嵌套 typed 目标、外层空白、别名、猜名或未知类。`construct_array` 的 `Later` hint 是**元素**，不是 `Array[Later]`；字典 hint 各解析一侧。结果或已知声明不替空 hint、错误的显式拼写或不完整的类型字段补信息。`Callable`/`Signal` 简写如为原路线所接受，只表示可确定的 plain 形态；富签名不得用显示串重建或从结果倒推。类型解析成功后仍查 §4 的指令、ABI 与结果合同；例如复杂签名可在 XML 声明保存但不是合法的嵌套 typed 容器构造。现有字段不能表达或事实不能证明的形态拒绝，不改 record 形状来冒充支持。

该视图只提供声明与已知事实，不证明 lexical `self`、accessor 调用角色、捕获或所有权，§4 的非准入路线不变。

每个具体函数先预分配本函数块、块参数和指令结果身份再绑定实际 use/边。模块构造或 XML 读取过程中自建的函数须在声明事实就绪后显式按 §3.1 和 §4 验证冻结；接收调用方提供的函数时，检查其 `isFrozen()` 并按模块事实校验，不替调用方静默冻结或解冻。模块形状、符号链接与所有函数全通过才返回发布对象，失败不给出部分模块或未验证体，也不修改调用方的函数或事实。模块防御复制类/成员与声明元数据的列表；函数 CFG 与实参遵循 §3.1 的生命周期，不因进入模块而变成永久快照。使用已验证函数前仍检查其冻结状态，外部类型事实变化后重新校验。程序化发布和 XML 载入对同一语义无不同的豁免。

### 3.3 HIR XML v1

**外壳。** UTF-8 XML 1.0；根为 `<hir version="1" name="模块名">`，直接子项为有序 `<class_def>`。不接受 `<ir>`、函数片段、其他版本或额外命名空间。按 §3.2 和下文的父子层次读取直属元素；未定义的属性、子元素、扩展、重复单例元素和结构节点里的非空白裸文本均拒绝。元素缩进无语义，属性顺序不影响读取。不需外部 XSD。

**符号、wire ID 与自由文本。** 声明名及引用（含 canonical `name`/`super`、Object 类型名、函数/成员/参数、helper）和注解 key 不是 wire ID；例如 `_default_m$n` 和 `_default_s_m$n` 可作合法 helper 名。符号和 key 非空、不含空白（包括 XML 会归一化的 Tab/CR/LF），并按角色核对命名/精确符号合同；大小写敏感，不 trim、不转换 C 名，不走自由文本转义。S12a 程序化发布与 reader 共享同一个原始符号门禁，writer 写前也重验：逐 Unicode **码点**检查 XML 1.0 可表示域，拒 NUL、非法 C0、孤立代理、U+FFFE/U+FFFF；允许符合命名规则的合法增补字符。只作 XML 自身的属性转义（如注解 key 中 `&`/`<`）；指令中的符号在读完行内转义后验其角色，不把整段类型字段的分隔符当符号的一部分。

自由字符串（模块 `name`、来源、注解 `value` 和显示名）先用下述行内转义，不加包围引号，另将普通空格写成 `\u0020`，再做 XML 转义。这样 XML 解码所得属性不应有任何 XML 空白（包括归一化得到的空格）；反向解码保留空格、Tab/CR/LF、反斜线、XML 不能直写的 UTF-16 码元及空串与缺省的区别。坏转义或未转义的 XML 空白拒绝。该自由载荷和指令中的字符串 literal **不**受原始符号码点门禁。

**生产 IO。** 提供整模块 `read(InputStream, facts)` 与 `write(HirModule, OutputStream, facts)`，调用方管理流。reader 禁止 DTD、外部实体、XInclude、外部 schema 或其他外部资源访问；先验 XML 外壳/直属结构，再按 §3.2 完成两级声明预收和函数绑定/校验，不信任文档自称已校验或已解析的路由。writer 只接已发布模块，拒绝包含未冻结函数的输入，不静默冻结或解冻。写前用同一事实边界重新校验类型图、函数 CFG、链接及可表示性；校验/编码失败不输出合法模块前缀；I/O 失败另报，不能承诺外部流的事务回滚。语法错误用 XML 位点或 `<instructions>` 文本内的 1 起物理行/UTF-16 列，模型错误带模块/owner/函数/块/指令或真/假边与实参序位；`line_number` 不替代诊断位置。自定义异常按 §5 的通用约定。

**函数与块。** `<function>` 下 `<parameters>` 给出有序签名参数，`<return_type>` 给出返回类型；具体函数另有 `<variables>` 和 `<basic_blocks entry="块ID">`（至少一个直属 `<basic_block>`）。`<variables>` 的直属 `<variable id="值ID">` 每项只为一条实际指令结果提供类型，可选 `name` 是显示名。它不声明可写槽，也不产生另一份定义。缺条目、孤立条目、重复条目、同一指令结果 ID 重复定义或把块参数放进结果表均拒绝。每个 `<basic_block id="块ID">` 有自己的 `<parameters>`（直属 `<parameter id="值ID">`，逐项带类型）和 `<instructions>`。入口块参数按顺序与函数签名精确同型，只此一份输入 SSA 定义。块及块参数可带可选 `name`，与结果显示名一样不得用作绑定键。声明无体时不写 `<variables>` 或 `<basic_blocks>`，不把缺块的具体函数当声明。

**指令行。** `<instructions>` 只接受直属文本或 CDATA，按原次序拼接，不取其他后代。空白行可跳过并计行；每个非空物理行只写一条，token 间可用空格或 Tab，必须有尾部 `;` 且之后只许空白。不接受行内或行尾注释。值读写都用 `$id`，有结果时写 `$id = mnemonic ...;`，无结果只有 `mnemonic ...;`，不能接受然后丢弃错误的结果前缀。块 ID 与值 ID 是同一函数内的两个独立名字空间，wire ID 认 `[A-Za-z_][A-Za-z0-9_]*` 或纯数字 `[0-9]+`（原样比较，不作数值转换）；参数/结果共享值名字空间。不接受跨函数限定 ID。块 ID 不加 `$`，边固定写 `target($arg1,$arg2)`，无实参写 `target()`；括号边记法内部没有空白。`goto` 带一条边，`go_if` 为条件、真边、假边；每次边出现独立解析并保留有序参数，不能按目标去重。`return;` 与 `return $value;` 分别表示无值和有值。LIR 仍只用裸标签。

普通指令沿用 canonical mnemonic 和具体字段次序，操作数为带 `$` 的 SSA use、布尔、整数、浮点、双引号属性或有序 SSA use 尾部，由对应 HIR 指令形态决定。整数为有符号十进制 `long`（更窄组件检查范围）；浮点直接读为 `double`（十进制可带符号、小数或指数），非有限值只用 `NaN`、`Infinity`、`-Infinity`，有限记法溢出拒绝。写出用 `Double.toString`，保留 `-0.0`，不承诺 NaN 的 JVM 位载荷。运算符用双引号里的 enum 名。字符串先由 XML 解码，再按 `StringUtil` 的行内转义解码（`\\`、`\"`、`\n`、`\r`、`\t`、`\uXXXX`）；写出先行内转义，再由 XML writer 转义标记字符。不沿用 LIR 的分号截断、浮点窄化、兼容别名、缺结果宽容或生命周期 provenance。

用一处双向 HIR 分派定义每种已注册生产形态的字段、构造和解构；它受 sealed 能力及 §4 准入约束，不另抄 50 条白名单。未注册、LIR-only、缺少或多出字段以及未准入的形态不回退 LIR。SSA 变长尾部逐项写出并按原顺序还原；`$c = construct_standalone_callable "utility" "" "absf";` 的 owner 字段不可省。先解码，再在送入共享 record **之前**检查 `owner.isEmpty()`，拒绝 `" "`、`"\u0020"`，不能用 LIR 兼容构造器的 `isBlank()` 归一化吞掉原输入；utility 名不作 `godot_` 归一化。`variant_*_named` 的名称是 SSA use，`load_property`/`store_property` 的名称是引号属性。可选结果有无分别往返，例如 `object_cast` 无结果仍经有效性校验，不替它补结果；四条转换 intrinsic 必须有结果。`construct_dictionary` 固定两个独立 hint 槽（key、value），未加引号的 `-` 代表缺省，和引号中的 `"Variant"` 或 `""` 不同，后两者照合同校验；支持 `$d = construct_dictionary "StringName" -;` 和 `$d = construct_dictionary - "StringName";`，分别匹配 `Dictionary[StringName,Variant]` 与 `Dictionary[Variant,StringName]`。不经 LIR 跳过 null 的展平，不从结果类型猜目标、owner 或 hint。

**类型。** 每个类型位点必须恰有一个非空 `type` 属性；函数和 Signal 声明已有的 `<parameters>`、`<parameter>` 及函数 `<return_type>` 承载元素不变。没有类型子元素、类型表或前向类型 ID；拒绝旧 `<type kind="…">` 子树，包括与 `type` 属性同时出现的情况。下列文法匹配 **XML 属性解码后** 的完整字符串；字面量大小写精确，分隔符 `, ` 固定为逗号加一个 ASCII 空格，不接受外层或其他额外空白、别名或尾随文本。

```text
Type      := Leaf | "Object[" CanonicalClass "]"
           | "Array[" Type "]" | "Dictionary[" Type ", " Type "]"
           | "Callable[" Arguments ", " Type ", " Boolean "]"
           | "Signal[" [ Types ] "]"
Arguments := "unknown" | "[" [ Types ] "]"
Types     := Type { ", " Type }
Boolean   := "true" | "false"
```

- **固定叶。** `bool`、`int`、`float`、`Nil`、`Variant`、`void`、`RID`、`String`、`StringName`、`NodePath`、`Color`、`AABB`、`Basis`、`Plane`、`Quaternion`、`Rect2`、`Rect2i`、`Projection`、`Transform2D`、`Transform3D`，六个标准向量 `Vector2`、`Vector3`、`Vector4`、`Vector2i`、`Vector3i`、`Vector4i`，十个 Packed `PackedByteArray`、`PackedInt32Array`、`PackedInt64Array`、`PackedFloat32Array`、`PackedFloat64Array`、`PackedVector2Array`、`PackedVector3Array`、`PackedVector4Array`、`PackedColorArray`、`PackedStringArray`，以及 bare `Array`、`Dictionary`。按 §3.1 结构映射，不依赖 Java 单例或展示串。bare 只写 `Array` 或 `Dictionary`，不接受 `Array[Variant]`、`Dictionary[Variant, Variant]`；单侧 `Variant` 明写，例如 `Dictionary[String, Variant]`。`Array[int]`、`Dictionary[String, int]`、`Array[Array]` 合法；`Array[Array[int]]` 和 `Dictionary[String, Array[int]]` 违反 §3.1 直接嵌套门禁。
- **对象。** `Object[Later]`、`Object[Object]` 的类名须符合现有 Unicode canonical 类名及原始符号合同，并由模块或外部事实证实是不歧义的 exact canonical Object。不 trim、不改大小写、不转换 C 名，不猜未知类，也不借 LIR 别名、builtin 或 enum 解析替代此查询。`Object[Vector2]` 不合法；`Object` 裸名不是类型叶。canonical 类名不含文法分隔符。类型字符串不增加引号或自定义转义层，由 XML 层独立转义属性；不套自由文本的 `\u0020` 或行内转义规则。
- **签名。** `Callable[unknown, int, false]` 和 `Callable[[], int, false]` 分别是未知参数与已知零参，不能折叠；`Callable[[int, String], void, true]` 有两个有序参数，返回类型及 `native` 布尔恒显式。`Signal[]` 为零参，`Signal[int, String]` 为两个有序参数。两者都不接受裸名。签名可组合，例如 `Callable[[Signal[Array[int], Object[Later]]], Dictionary[String, int], true]`；类型内的参数没有声明名。此文法不改变 §3.2 指令 String 类型字段的有限语法。

所有类型位点及深层成员继续执行 §3.1：`void` 仅用于函数或 Callable 返回位，禁止 compiler-only、未知类型、无事实 Object 及直接 typed 容器嵌套。程序化类型图仍拒绝当前路径成环；合法共享子树按每次出现编码。解构和比较不使用展示串。

**规范写出与等价。** 保留模块、类、成员、块、参数与指令的模型顺序；无顺序语义的注解按 key 排序，属性按固定 schema 次序写出。每个函数按块序分配 `b0、b1…`，按块序先计其参数、再计其指令结果分配 `v0、v1…`；结果类型表按定义顺序写出。原 wire 拼写不作为语义数据，显示名若有仍独立保存。在同一套外部事实下，读回的新函数域按上述对应关系逐一比较声明与可选字段、结构类型、精确指令字段、CFG/入口和边序位；不用 Java 引用、LIR `checkEquals` 或任意输入字节判等。规范输出再次读写后稳定。

### 3.4 可直接读取的整模块 XML

本例使用调用者提供的 `Object` 等正常引擎/builtin 事实，不预注册 `First` 或 `Later`。`First.pick` 使用后写的 `Later.seed` 与 `Later` 类型；`Later.pick` 同名但独立，也使用局部 `entry`、`a`。本例还包含一个带 `ADD` 的回边和一个无体声明；它是 S12c 的输入，不是 S08 的种子 CFG 测试。

```xml
<?xml version="1.0" encoding="UTF-8"?>
<hir version="1" name="demo">
  <class_def name="First" super="Object" source_file="res://demo.gd">
    <annotation key="note" value="a\u0020b\t\r\n&lt;&amp;\\\u0000"/>
    <functions>
      <function name="pick" is_static="true">
        <parameters>
          <parameter name="flag" type="bool"/>
          <parameter name="a" type="int"/>
          <parameter name="other" type="float"/>
          <parameter name="later" type="Object[Later]"/>
        </parameters>
        <return_type type="int"/>
        <variables><variable id="seed" type="int"/></variables>
        <basic_blocks entry="entry">
          <basic_block id="entry">
            <parameters>
              <parameter id="flag" type="bool"/>
              <parameter id="a" type="int"/>
              <parameter id="other" type="float"/>
              <parameter id="later" type="Object[Later]"/>
            </parameters>
            <instructions>
              $seed = load_static "Later" "seed";
              go_if $flag join($a,$seed) join($seed,$a);
            </instructions>
          </basic_block>
          <basic_block id="join">
            <parameters><parameter id="x" type="int"/><parameter id="y" type="int"/></parameters>
            <instructions>return $x;</instructions>
          </basic_block>
        </basic_blocks>
      </function>
    </functions>
  </class_def>
  <class_def name="Later" super="Object" is_abstract="true">
    <signals>
      <signal name="updated"><parameters><parameter name="value" type="int"/></parameters></signal>
    </signals>
    <properties><property name="seed" type="int" is_static="true"/></properties>
    <functions>
      <function name="pick" is_static="true">
        <parameters><parameter name="a" type="int"/><parameter name="again" type="bool"/></parameters>
        <return_type type="int"/>
        <variables><variable id="one" type="int"/><variable id="next" type="int"/></variables>
        <basic_blocks entry="entry">
          <basic_block id="entry">
            <parameters><parameter id="a" type="int"/><parameter id="again" type="bool"/></parameters>
            <instructions>
              $one = literal_int 1;
              goto head($a);
            </instructions>
          </basic_block>
          <basic_block id="head">
            <parameters><parameter id="i" type="int"/></parameters>
            <instructions>go_if $again step() exit($i);</instructions>
          </basic_block>
          <basic_block id="step">
            <parameters/>
            <instructions>
              $next = binary_op "ADD" $i $one;
              goto head($next);
            </instructions>
          </basic_block>
          <basic_block id="exit">
            <parameters><parameter id="r" type="int"/></parameters>
            <instructions>return $r;</instructions>
          </basic_block>
        </basic_blocks>
      </function>
      <function name="inspect" is_abstract="true">
        <parameters>
          <parameter name="receiver" type="Object[Later]"/>
          <parameter name="payload" type="Callable[[], Dictionary[String, int], true]"/>
        </parameters>
        <return_type type="void"/>
      </function>
    </functions>
  </class_def>
</hir>
```

上例 `payload` 是 native、已知零参、返回 `Dictionary[String, int]` 的 Callable。把该类型中的 `[]` 单独改成 `unknown[]`，须报类型字符串格式错误；把返回类型单独改成 `Dictionary[String, Array[int]]`，须拒绝直接 typed 容器嵌套。把第一条 `go_if` 的假边单独改成 `join($seed,$other)`，必须定位 `First.pick` 的假边第 2 实参 `float` 对 `int`，不能只比较两边目标。只把 `note` 的 `\t` 改为非法 `\q` 则拒绝该注解。原正例读回后验证两个 `pick` 的值/块域不同、同目标边的有序实参分别反向、回边指向 `head` 且实参是 `$next` 的定义。

## 4. 57 条现有 opcode 逐项矩阵

以下均**迁移且保留 LIR**。**共享**：两层 record，HIR 执行所列基础合同。**限形共享**：同一 record 具备两层资格，但只有所列、可校验的用法才能通过 HIR 冻结验证。**仅 LIR（缺模型）**：明确指出当前 HIR 缺少的语义；**仅 LIR（未证实）**：计划不宣称永远不可共享。未列形态不能靠默认宽松分支进入；资格与效果无关。值类型均指 §3 的定义类型，结果必需/无结果服从表中合同；显式可选结果单列。

名称/签名从 §3.2 的模块声明与外部只读事实、既有 scope 查询规则取得（如 `ScopeSignalResolver`、`ScopeMethodResolver`、`ScopePropertyResolver`）。只复用或抽出无 `CBodyBuilder` 依赖的语义查询，不为 HIR 构造 `LirVariable`、调用 emitter、重跑 frontend binder 或相信调用者填写的「不回写」标志。无事实、目标不唯一或需要猜测动态分派则拒绝；矩阵明确列出的 Variant 求值/索引保留其原有动态失败合同。类归属不补已验证的访问器角色、捕获或 lexical `self`。

CFG 边/入口/返回、构造或 cast 的精确结果、intrinsic 签名使用 §3 的结构同型。普通调用和明确采用声明类型的属性/静态存储按**该指令既有**的值兼容规则判定：结构同型之外，可在合同允许处接收可证明的 Object 上转和既有容器协变（如 `Node2D` 实参传给 `Node`、`Array[int]` 传给 `Array`），SSA 值本身的类型不变。`Variant` 固定参数或变参尾必须已显式 `pack_variant`，不得凭兼容规则自动装箱；只有已有明确 pack 合同的索引、plain 容器写入等可按合同把可装箱值作为输入。其他 widening/conversion 不在校验器补做，既有 C 行为不变。

| Canonical opcode | 一期判定 | HIR 合同，或不共享的实质原因 |
| --- | --- | --- |
| `literal_bool`, `literal_int`, `literal_float` | 共享 | 结果分别精确为 `bool`、`int`、`float`，属性分别为 `boolean`、`long`、`double`；不重解释常量载荷。 |
| `literal_string`, `literal_string_name`, `literal_node_path` | 共享 | 结果分别为 `String`、`StringName`、`NodePath`；属性是已解码字符串。物化可有资源生命周期，不因此变成纯值常量折叠规则。 |
| `literal_null`, `literal_nil` | 共享 | 无输入；前者要求 Object 结果，后者要求 Nil 或 Variant，保留 Null 与 Variant Nil 区别。 |
| `construct_builtin` | 限形共享 | 结果为已知 builtin，参数是有序 SSA 值。接受 `ClassRegistry` builtin 元数据精确签名；另将 `CBuiltinBuilder` 的四条可共用签名提到生成器无关的只读查询：`Transform2D`、`Transform3D`、`Basis`、`Projection` 分别用 6、12、9、16 个 `float`，不复制表或改 C 发射。`Callable(Object, StringName)` 和 `Signal(Object, StringName)` 都按普通 builtin 构造验证：检查实参、合法结果声明及类型域，按 builtin 族匹配真实精确构造元数据。名称可以是运行时 SSA 值；即使结果声明含具体签名，也不要求紧邻守卫，不解析成员名，不证明或还原绑定签名，不等同于已验证的专用绑定。typed 容器/packed 按各族既有参数与 ABI 条件校验。测 `Vector3(float, float, float)`、四条 shim、错误 arity 和未物化的 `int` 参数；typed/packed 及两种普通 Object 加名称构造各有正例。 |
| `construct_array`, `construct_dictionary` | 共享 | 各自保留现有空构造及类型提示校验。按结果类型验证 Array/Dictionary family 与 hint；Packed 只走 `construct_array` 且不得有 hint。保留 typed ABI 边界。 |
| `construct_container_literal` | 共享 | 结果只能是 `Array`/`Dictionary`，不含 Packed；按结果类型决定 family。已物化元素/键/值有序，字典键值交错且偶数，空表合法；typed slot 类型应已匹配，plain Variant 容器可接受可 pack 的值。测字典顺序、奇数、Packed。 |
| `construct_object` | 限形共享 | 名称解析为已知可构造的 Object 类，结果为对应类型，语义是有顺序的新对象分配；不把 C 的 retain 或 `ref` 槽作为 SSA 数据。拒绝未知或不可构造的类。 |
| `construct_signal` | 限形共享 | Object 实例、§3 紧邻守卫、名称经 `ScopeSignalResolver` 解析。用 `GdSignalType.from` 推导有序类型并与结果结构同型（空列表真的是零参）。测 `Node.child_entered_tree(Node)`；拒绝同一已知 signal 声称零参或 `String` 参数。 |
| `construct_callable`, `construct_standalone_callable` | 限形共享 | 绑定的是实例或已知 standalone 目标，不是一次零实参调用。实例支持 Object（§3 守卫）及已知 builtin，拒绝 Variant/static/utility 假 receiver。Standalone 分别核对 `utility`（空 owner、真实扩展 utility、非零 utility hash）、`static_gdcc` 与 `static_engine` 的 owner/kind/声明。两者都保留普通 `Callable`（默认 Variant 返回、`arguments == null`、非 native）；有具体签名时必须由唯一且可表示的声明证明参数、返回和 native 标志，不靠结果倒推重载，不猜 vararg/native。测成员绑定、`utility "" "absf"` 的真实声明、具体签名及非零 hash，以及目标相同但伪造参数/返回/native 的拒绝；合成语言 utility 不具有 standalone 绑定资格。**执行限制（不阻塞 HIR 绑定）：** 现有 C runtime 的 standalone utility 回调用 Variant 参数及结果槽直传要求原生存储的 ptr utility，ABI 错配未修。通过该回调执行 standalone utility 不属于本阶段支持路线；直接 `call_global` 和 `static_gdcc` / `static_engine` standalone 不受此限制。 |
| `construct_lambda` | 仅 LIR（缺模型） | 捕获按 lambda 函数 shell 和 ABI 顺序，对应捕获按值写入 userdata、销毁及身份元数据；模块虽持有类和函数声明，本期不建模 closure 捕获及创建 ABI。 |
| `destruct`, `try_own_object`, `try_release_object` | 仅 LIR（缺模型） | 目标槽、所有权及 provenance 限制涉及 `__finally__`/内部槽和临时身份；一般 SSA use 不能表达对该槽的管理操作。 |
| `unary_op`, `binary_op` | 限形共享 | 静态路线按操作符 arity、现有有序元数据签名和既有特化确认结果；不使用 emitter 解析。准入至少一侧为 Variant 的现有 `binary_op` 动态 evaluator，操作符须为受支持的二元操作，另侧可 pack。结果可保留 Variant，或按 §3.1 通过已有 ABI 物化为合法的具体声明类型；保留 evaluator 的既有失败或结果检查，不把检查当作完整载荷证明，也不当作静态直算。声明为 Nil 时保留既有 NIL tag 兜底，再物化为 Nil。正例 `NOT(bool) → bool`、`ADD(int,int) → int`、`ADD(Variant,int) → Variant`、`IN(Variant,int) → bool`；负例错 arity、错误静态结果、不可 pack 的输入或无结果物化路线。 |
| `variant_get`, `variant_get_keyed` | 限形共享 | 有结果，receiver 和 key 是已有的 Variant 或可 pack 的值；接受已知支持该寻址形式的 receiver 或保留现有 Variant 动态查找。`keyed` 对 typed Dictionary 校验已物化的键类型。四种 `variant_get*` 共用结果规则：可保留 Variant；有唯一可证完整值型时，具体结果须严格结构同型；否则按 §3.1 直接声明有既有解箱 ABI 的合法具体类型，且不得超出可证基族。若能证明命名读取只能命中方法，具体结果须为 Callable，签名仍由调用方保证。数据成员与方法并存而无唯一基族时保持动态；不把坏或遗漏元数据当作不存在某条路线。具体结果中每个 Object 声明须有完整 canonical 父链，这不验证实际载荷。不从结果反推 handler、命中成员或完整签名，保留 `valid` 和运行时失败，不静态折叠任意 get。 |
| `variant_get_named`, `variant_get_indexed` | 限形共享 | 同属受序读取，按上述共用结果规则验证：不能以动态载荷信任接受与已知值型不符的具体结果。`named` 的名称是 `StringName` SSA 值，`indexed` 的索引为 `int`；独立检查各自寻址路线的 receiver 和已物化操作数。保留 `valid`、失败和 indexed OOB；测试拒绝字面量属性代替名称 SSA 值、`float` 当索引。 |
| `variant_set`, `variant_set_keyed` | 限形共享 | 无结果。`set` 接受 Object/Array/Dictionary 的引用身份路线，`keyed` 接受 Object/Dictionary，不回写 receiver 槽；typed key/value 必须已按声明物化，plain 容器和 Object 动态访问保留对应 pack 与 `valid` 检查。测 Object keyed 与 Dictionary keyed，拒绝 keyed Array、Variant carrier 或值语义回写。 |
| `variant_set_named`, `variant_set_indexed` | 限形共享 | `named` 接受 Object/Dictionary，名称必须是 `StringName` SSA 值；`indexed` 接受 Array/Dictionary 和已确证的 Packed 家族，索引为 `int`，值匹配已知元素或 typed 键值类型。plain 容器可输入可装箱的值。正例 Dictionary named 与共享 Packed/Array indexed；负例 `String` 名称、typed 键值错型、Variant 或 `Vector2` receiver。均保留顺序及运行时失败，不宣称任意 key 或索引必然有效。 |
| `get_variant_type`, `variant_is_nil`, `object_is_null` | 共享 | 分别检查 `Variant → int`、`Variant → bool`、`Object → bool`；查询不等于编译期已知，保持对象存活/空值区别。 |
| `get_class_name` | 共享（规范层） | 普通值输入、`String` 结果，按 `doc/gdcc_low_ir.md` 区分静态类型名、Variant 动态类型名和 Object 类名，保留读取效果。当前 LIR codec 可构造，但现有 C 分发未注册；验证 HIR 形状、HIR XML 和 LIR codec，不新增 C 支持、不声称可生成 C。 |
| `object_cast` | 限形共享 | 先解析 canonical Object 目标，用 `ExplicitCastSupport.classify` 只接受 `IDENTITY`、`OBJECT_UPCAST`、`OBJECT_RUNTIME_CAST`；有/无结果均先检查（`Node → Resource` 两者皆拒）；有结果则严格匹配目标。无结果是已验证 no-op；运行时 cast 失败才返回 canonical null，成功保留实例和所有权类别。正例同型、上下转及 Variant/Nil → Object。 |
| `builtin_cast` | 限形共享 | 目标必须是现有 cast 合同接受的 runtime builtin，复用 `ExplicitCastSupport.classify` 的 `BUILTIN_RUNTIME_CAST` 分类（不接受 Nil 目标），必有结果且与目标按结构严格同型（含容器参数）。以 Variant 为输入时适用 §3.1 的载荷前提，不因无法证明目标的细分载荷而拒绝合法路线；不从结果倒推目标。`Array[T]` / `Dictionary[K, V]` 参数只约束目标和结果的静态声明；运行沿用 LIR 的容器基族 cast，不检查、补写或改写 typed metadata，也不保证实际元素、键或值类型符合声明。非 Variant 来源仍按静态分类，不借同族 cast 更改 Callable/Signal 签名。保留失败及 Packed 同族显式 cast 的 COW copy，不降级为恒等赋值，不改现有 C/ABI。 |
| `is_instance_of` | 限形共享 | `bool` 结果，解析静态目标类型；保留对象 null 和 typed 容器动态元数据测试。不是 `call_global "is_instance_of"`；不把稳定 LIR 本应折叠的 Variant 目标当新的 HIR 优化需求。 |
| `pack_variant`, `unpack_variant` | 限形共享 | 分别由可装箱的普通类型到 Variant，以及由 Variant 到具有既有解箱路线的合法具体类型；显式 `unpack_variant` 不以 Variant 为目标。解箱按 §3.1 信任调用方，不把声明的细分属性当成已验证的载荷事实；只保留该路线已有兜底及所有权合同。Nil 有既有专门物化：显式解箱忽略输入并构造 canonical Nil，不检查输入 tag；不因此开放 `builtin_cast` 的 Nil 目标。拒绝 compiler-only 或无 ABI 支持的目标，测错误 source/target。 |
| `goto`, `go_if`, `return` | 共享 | 共用同一个 record/各 opcode。阶段边与函数校验按 §3；`return` 的值是输入而非指令结果。条件归一化已发生在消费前。 |
| `call_global` | 限形共享 | 使用真实扩展 utility 的 canonical 名称和签名，以及有真实直调路径的合成 `len`、`char`、`ord`、`range`、`is_instance_of`；从现有 `CGenHelper` 路由表提取只读的可直调事实供两层复用，不复制映射或改 LIR 符号路由。HIR 拒绝 `load`（即使查到签名）、`godot_*` 别名和 backend 内部 `gdcc_variant_requires_writeback`。固定实参须全部已物化，不补默认值；支持声明为 vararg 的 `print`、`range` 等，尾部实参须 Variant（`range` 为 1–3 个）。void 不得有结果；合法的非 void 弃置仍执行调用和清理。测试 `len` 的显式装箱、Variant 变参、无结果和上述名称/参数负例。 |
| `call_method`, `call_static_method` | 限形共享 | 只接受已解析且可核验的非协程目标，固定实参全部显式提供；实例路线包括已知 Object（§3 紧邻守卫）和 metadata 可证无 receiver 槽写回的 exact builtin `isConst`，如 `Vector3.rotated(Vector3, float) → Vector3`；静态使用 canonical owner。依已确认签名校验变参、实参与结果，不做隐式转换或动态 fallback。测 builtin 正例、值 receiver 写回、Variant、缺省参数、错类型和协程拒绝。 |
| `call_super_method` | 仅 LIR（缺模型） | 需要调用方 lexical class、合法 `self` 及其父类链；模块中的声明 owner、继承边及普通函数签名不证明该调用点的 lexical 语义，不能降级为普通 instance call。 |
| `call_intrinsic` | 限形共享 | 明确白名单：已证明有正常值合同的 `c_int_to_float` 和三个同维度整数向量转浮点向量 intrinsic，各一实参、各自精确结果且必需。拒绝未知名称及 compiler-only iterator；不把 backend registry 的全部项直接开放给 HIR。 |
| `await` | 仅 LIR（缺模型） | 非终结指令，但可能挂起；协程状态路径消费一个 owned 引用并清空原槽，需要帧和 move-only 类型合同。单一 SSA 结果不能表示这些效果。 |
| `load_property`, `store_property` | 限形共享 | 对象路线只准解析出的 **engine 声明 owner**、可验证的 getter/setter 及其签名/bind（例 `Node.name`），配合 §3 紧邻守卫；不是只看 receiver 类型。允许 receiver 继承属性，现有发射只把 fat receiver 对齐到属性声明 owner，因此拒绝访问器声明 owner 不同且无相应 ABI 适配的路线。Object 属性的 setter formal 须与属性声明类型同型：现有发射按属性声明类型适配值，不按不同的 setter formal 再适配；声明可赋值不证明 ABI 可用。不改默认 C。读取还准入已核实的 builtin 只读 component（例 `Vector2.x → float`），写入不准该值语义路线。GDCC 声明属性依调用方所属类/函数和 accessor 角色区分直读写 backing field 与普通调用，HIR 声明归属不验证 accessor 身份或 backing field 路由，所以**两路均暂不准入**；有可信 caller/route 后再审。测 engine read/write、builtin read，及缺 getter/setter/bind、动态 fallback、GDCC owner 与 builtin write 拒绝。 |
| `load_static`, `store_static` | 限形共享 | 已确认的 owner/member 和读取/写入类型，保持静态存储身份；可读取已知 `@GlobalScope` singleton，不给 singleton/常量添加写入资格。`store_static` 仅接受可写 GDCC 静态字段。GDCC 静态字段声明为 `Nil` 时没有既有 backing storage ABI，读取和写入均拒；这不限制其他指令的合法 Nil 值。拒绝未知路由。 |
| `assign` | 仅 LIR（缺模型） | opcode 定义的是写入既有槽，目标身份及首次写/覆盖可能影响释放和销毁，即使标量也不是定义新存储。当前 HIR 没有可写槽；本期不将 `assign` 改名为 SSA copy，也不做标量槽提升。后续如需槽写或纯 SSA copy，要先定义相应独立合同。 |
| `nop`, `line_number` | 共享 | 无结果，后者行号是正整数元数据；保留顺序和源码定位关系，不引入新的 LIR 行号规则。 |
| `assert`, `assert_object_live` | 共享 | 无结果且不是显式终结指令。前者接受 `bool` 条件、可选 `String` 消息；后者仅接受 Object liveness guard。保留失败终止和顺序，不按无结果丢弃；不在 HIR 建 C 的清理块。 |

准入交付门禁：共享项逐 opcode 至少一个合法的 HIR 构造用例，限形项的**每个列明子路线**都要有正例，相邻被排除的分支类别要有负例，不能只有 `instanceof` 测试。对象前置条件另测同 ID 紧邻守卫、错误 ID、缺守卫、只在前驱守卫、守卫与使用间含调用，及 builtin/空值查询无需守卫。以 canonical token 校验 57 条一一对应，逐条检查 LIR 的构造/解码及 HIR 资格；LIR-only 的代表编译负例锁住精确边界，并逐项核查标记。若发现与当前语义冲突，停在该项、记录证据和实际阻挡，不放宽校验或用代表集冒充矩阵交付。

### 4.1 固定 LIR 的七条指令

以下七条现有指令固定为非泛型 LIR 叶，只实现 LIR 指令能力，不接入本期 HIR：

| Opcode / 指令类 | 固定为 LIR 的原因 |
| --- | --- |
| `assign` / `AssignInsn` | 写入已有槽；首次写与覆盖的清理、所有权行为不同，不是 SSA 定义。 |
| `construct_lambda` / `ConstructLambdaInsn` | 依赖有序捕获和闭包 userdata 的构造、销毁 ABI。 |
| `destruct` / `DestructInsn` | 销毁指定槽的载荷，受 provenance 与 `__finally__` 等位置规则约束。 |
| `try_own_object` / `TryOwnObjectInsn` | 尝试取得槽中对象的引用，成功时增加引用计数；非引用计数对象无操作。受 provenance 与槽位约束。 |
| `try_release_object` / `TryReleaseObjectInsn` | 尝试释放槽中对象的引用，成功时减少引用计数；非引用计数对象无操作。受 provenance 与清理位置约束。 |
| `call_super_method` / `CallSuperMethodInsn` | 按调用点的词法类、`self` 和父类链精确解析，不能用普通成员调用代替。 |
| `await` / `AwaitInsn` | 可能挂起并在等待完成后恢复；协程状态路线会移动 owned 引用并清空源槽。 |

其余 50 条已在 S04 定型为泛型叶：`literal_int`、`goto`、`go_if`、`return` 已接通 HIR 类型能力；另 46 条在 S04–S05 尚未准入，按 S10–S12 分批接入矩阵列明的形态。`get_class_name` 虽未注册 C 生成器，仍属规范层共享，不计入这七条。限制针对现有指令叶，不排除以后为槽写、闭包、生命周期、父类调用或协程另行设计 HIR 节点。

## 5. 实施顺序与验收

**依赖导航：** 基线 `S01` → 并行准备 `S02 + S03` → LIR 切换 `S04 → S05` → 生产 HIR `S06 → S07 → S08 → S09` → 最小 HIR 生命周期修订 → 逐族准入 `S10 → S11 → S12` → 模块与 XML `S12a → S12b → S12c` → 覆盖与联合验收 `S13 → S14`。`S02`、`S03` 可并行准备，旧操作数的 import 由 S02 统一调整；两者合拢后，先跑 **E1、E2** 通过生产和测试编译，再进入 S04。同一工作树的测试按顺序跑。

以下每行是**可编译检查点**，不是一次补丁；每次补丁最多改 5 个文件。一个依赖闭包可分多次编辑，在该检查点收齐生产和测试调用方后才要求编译与运行验收，不把中间微批当绿点。每阶段未达标即停在本行，记录失败的入口、最小输入、预期与实际，在当前阶段修好并重跑该行门禁；不加临时/长期的旧 API 转发壳、第二套实现、raw type 或 unchecked 跨层转换绕过，不放宽失败断言。`E` 为既有测试组，`N` 为拟新增测试类，其命令见 §5.7。没有产出相应类或子路线前，不运行或声称覆盖它。

### 5.1 固定基线

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S01 基线** / 无 | 对照 `GdInstruction.java`、具体指令、旧 `LirInstruction`、块/函数、codec、frontend、C 及测试。记录 opcode→实现清单、8 种操作数表示、代表性块文本和 DOM 重读结构、固定 LIR/C fixture 的规范化输出与诊断，不备份源码或整个构建产物。 | 跑 **E1–E8**，记录命令、退出状态、失败/跳过及证据；核对 57 个唯一 token（含多行的 `construct_standalone_callable`）及其具体实现。固定 LIR 的标签/顺序、缺结果/provenance 异常边界、可变列表语义，以及 C 初始化、返回和清理。既有失败先区分基准问题，不把它当迁移通过。 |

#### LIR 兼容基线

这是 S01 迁移前的行为对照；以下用现存的类名和方法名定位入口。文本只比较指令正文，DOM 比较重读结构，C 只比较实际生成的函数体片段与明确的顺序，不要求整份 XML 或 C 字节一致。

- **DOM 与规范文本。** `DomLirSerializerTest.serialize_module_preservesExplicitEntryBlockOrderAndLegacyInstructionText` 从首读、writer 实际输出和重读分别检查 `entry="1"` 和块次序 `2, 1`，不将入口块提前。块 `2` 仅为 `return;`；块 `1` 保留相同的两个后继。旧整数形状的浮点 `16777217` 经单精度路径写为 `1.6777216E7`；无分号可读，分号后尾文不写出。块 `1` 的规范正文（含尾换行）为：

  ```text
  $0 = literal_float 1.6777216E7;
  $1 = literal_string "a<&\u0000b";
  try_release_object $obj "USER_EXPLICIT";
  go_if $cond 2 2;
  ```

- **LIR 读写与拒绝层。** `LifecycleInstructionProvenanceParserTest` 经 `SimpleLirBlockInsnParser` 和 `SimpleLirBlockInsnSerializer` 验证 `AUTO_GENERATED`、`INTERNAL`、`USER_EXPLICIT` 的规范显式写法逐字往返。旧文本省略 provenance 时读为 `UNKNOWN`；S05 的 N1 另证显式 `"UNKNOWN"` 与省略等价，写出时省略该字段。校验器 compat 接受 `UNKNOWN`、strict 拒绝（`LifecycleInstructionRestrictionValidatorTest`）。`SimpleLirBlockInsnParserTest` / `SimpleLirBlockInsnSerializerTest` 固定 `-0.0`、`1e-320`、INF/NAN 等旧形态和字符串转义。坏转义抛 `LirInsnParsingException`（开引号第 21 列）；`$0 = unknown_op 1;` 报 `Unknown opcode`（第 1 行第 6 列）；`goto Infinity;` 报 `Expected label identifier`；无效 provenance 报 `Unknown lifecycle provenance`。`DomLirParserTest.parse_rejectsInstructionAfterTerminatorWithinBasicBlock` 钉住 `return;` 后有普通指令时的 `IllegalStateException`（`terminator`）。
- **投影与变长列表。** E3 合同固定 `assert` 文本的结果前缀被丢弃，缺结果的 `await` / `builtin_cast` 报 `requires a result`。S01 源码盘点另区分 `assign` / `pack_variant` / `unpack_variant` 的内层 NPE 经公开 parser 包装、Dictionary 单侧 hint 不保留 key/value 的独立位次、`checkEquals` 不比较独立 provenance，而不同 `NopInsn` 实例可按投影比较相等。`ConstructBuiltin` 和五条 call 保留列表别名，lambda 和填充容器复制列表；非变量的填充容器项在构造时拒绝，builtin/call 的对应拒绝仍在 C 消费端。投影和变长边界的独立行为门禁见 S05 的 N1 和 C 用例。
- **块迭代入口。** `LirBasicBlockTest.instructionsIterator_insertsBeforeTerminatorButDoesNotReplaceInstructions`：`getInstructions()` 是实时只读视图，迭代器 `add` / `set` 抛 `UnsupportedOperationException`；`instructions()` 的迭代器可在终结指令前插入，原只读视图可见，越过终结指令再插入抛含 `terminator` 的 `IllegalStateException`，`set` 仍不支持。
- **前端与 C 真实入口。** `FrontendLoweringBodyInsnPassTest` 中短路和异型条件臂写入同一 `cfg_merge_*` 槽，异型 int/float 臂经 `c_int_to_float`，不是 SSA 块参数。`FrontendAwaitInsnLoweringTest` 和 `AwaitInsnGenTest` 分别验证 Signal 先构造、协程 state 槽不被重复销毁、冗余 void await 不发 `AwaitInsn`，以及 C 的 `identify` → `$state = NULL;` → `gdcc_coro_await_state(` 顺序。`FrontendLoweringToCProjectBuilderIntegrationTest.lowerFrontendOnreadyNodeLiteralGeneratesC` 经真实 frontend lowering 和 `CCodegen.prepare/generate`，从生成文件列表读取 `entry.c` 的 UTF-8 内容，验证节点查找 → 存活守卫 → 属性读取、default/ready 分开。
- **C 初始化、清理与分发。** `CCodegenTest.generateCreatesDefaultPropertyInitHelperWhenInitFuncIsUnset` 验证缺省时合成 hidden 初始化器，构造函数调用的 helper 直接写字段；`CBodyBuilderPhaseCTest.AssignmentSemanticsTests.testPrepareBlockNonObjectAssignSkipsDestroy` 验证 `__prepare__` 的 String 首写不销毁旧值。`CPhaseAControlFlowAndFinallyTest` 验证 void 经 `__finally__` 退出，owned 返回写 `_return_val` 且不释放返回槽，清空源槽先于对该槽的自动清理；非 void 的 finally 返回别的槽抛 `InvalidControlFlowGraphException`（`_return_val`）。`CAssignInsnGenTest` 的 move-only 复制、ref 槽赋值均由 C 拒绝。`CLoadPropertyInsnGenTest.gdccGetterUsesFieldAccessInsideGetter` 强化后核对同一临时值的 **复制 → 销毁旧目标 → 赋值**，不递归调用 getter。`CConstructInsnGenTest.unregisteredOpcodeFailsDispatchInsteadOfSkipping` 仍对 `get_class_name` 抛 `UnsupportedOperationException`，不是 codec 拒绝。

**S01 实测（2026-12-01，三轮分开）。** 干净 `8bf9ebbb` 按 §5.7 运行 E1–E8，分别通过 **102/18/209/261/237/283/191/80**，48 份当轮套件 XML 合计 **1381/1381**。独立补测误用只读迭代器的首次夹具失败不计入正式轮；只修夹具后，DOM、迭代器和 String 首写同选择器重跑 **3/3**。审阅修订后再定向运行这三项及 getter 顺序，共 **4/4**。三个采信轮次均 0 失败、0 错误、0 跳过，不累加。未执行全套、Zig/Godot 或 N1，也不把旧实测当作 S02 后迁移、HIR 或后续 API 改名的验收证据。

### 5.2 迁包与 LIR 切换

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S02 机械迁包** / S01 | 把 `lir/insn/` 的 57 条指令和同包族/辅助类型迁到 `gd.script.gdcc.insn`，改齐生产/测试引用和同包合同测试的包声明、路径；旧 `lir.LirInstruction` 语义不改。`ParsedLirInstruction.java` 同时使用 `LirInstruction.*` 和指令包 wildcard；若迁包后沿用两个 wildcard，S03 的顶层 `Operand` 会使 `List<Operand>` 歧义。本步逐项显式导入所需指令，显式导入旧 `LirInstruction.Operand` 或写全限定，保留到 S04。`SimpleLirBlockInsnSerializer.java` 的裸 `Operand` 同样保持显式的旧类型引用；逐处检查 codec 测试，已有 `LirInstruction.VariableOperand` 限定名的引用不属于此类冲突。 | 跑 **E1、E3、E4、E5、E8**；对照 S01 的 opcode 和实现，仅包名改变，canonical 文本、分支顺序和 C 基准不变。合拢门须验证 S03 顶层 `Operand` 已在树中时 codec 无歧义且仍用旧嵌套类型，不造新旧包装层。检查旧点号包名和 `lir/insn` 路径无活跃 Java 引用；文档引用由 S13 区分当前与历史。 |
| **S03 公共角色准备** / S01 | 在共享包增加阶段、值/结果/边角色、参数化操作数和中立 `Opcode`。一并定型 `HirUse`/`HirDef` 所用的值句柄及 `HirEdge` 所用的块句柄：值句柄和块句柄是不同的名义类型，各携带不透明函数域令牌和域内身份，显示名不参与身份。三个最小载体与供 S06 受控跨包分配的入口在 `gd.script.gdcc.insn`，不以尚未落地的 `hir` 函数、块或 builder 为组件类型。只增加公共类型，不接旧消费者、不建平行指令树；依赖叶子的 sealed 能力接口留到 S04。 | 跑 **E2** 带动生产和测试编译；核对组件签名能独立解析，槽/SSA、值/块句柄和裸边/带实参边各用不同角色，LIR 裸边不含实参；不等待 S06 的 HIR 实现。合拢按导航补跑 **E1、E2**，确认旧 parser、块和 C 没有半切换或名称歧义；此步不算生产 HIR 类型隔离验收。 |
| **S04 原子切换强类型 LIR** / S02、S03 | 同一检查点切换 `GdInstruction implements Opcode`、公共 `Instruction<P>.opcode()` 和 `LirInstruction<P>` 的 `GdInstruction` 协变返回、两层封闭能力接口及 57 个叶子。§4 中最终可共享的 50 类一次定型泛型组件/构造 API（含仍为类的 `NopInsn`）；7 类固定为 LIR。此时只给 `literal_int`、`goto`、`go_if`、`return` 接通 HIR 能力，其余 46 类待逐族加 marker/permits 和准入，不再次改 LIR 字段/构造。删无仓内调用的 11 个 `getAs*Insn()`。① 投影和去重闭包同步 `LirInstructionOps`、serializer、`LirInsnSerializationException`、`CInsnGen`/`CBodyBuilder`、C 代码预扫描、`backend/c/gen/insn/TemplateInsnGen.java`、`backend/c/gen/CHrxIdentityCatalog.java`、`lir/validation/LifecycleInstructionRestrictionValidator.java`。② 三条 terminator 同步 `LirBasicBlock`、`ParsedLirInstruction`、CFG validator、frontend、`ControlFlowInsnGen`、`CCodegen` 和 `backend/c/gen/CClassMetadataSupport.java` 的合成入口。 | 两个闭包和用例一起编译，立即跑 **E1–E8**，不运行尚未新增的 N 类。查旧根接口/活投影无残留；确认分支标签顺序、构造和调用、属性/静态读写、终结槽、`_return_val`、`__finally__`、序列化异常载荷与去重投影均保持。任一旧门禁失败就在此修复，不能降到 S05 或因仅编译通过继续。 |
| **S05 LIR 投影与变长兼容** / S04 | 在现有回归已通过的基础上建立 **N1**，为所有已迁移 opcode 固定 `LirInstructionOps` 的定长/变长字段、codec 展平、结果与 provenance，对比逻辑语义等价而非一律用 record `equals`。 | 跑 **E1–E3、E6、N1**。57 条 LIR 构造、解码与投影一一核对；断言容器 literal 非变量在构造时以含 `VariableOperand` 的诊断拒绝，而 `ConstructBuiltin` 和 call 的旧坏参数仍可构造、由对应 C 生成器拒绝；保留 `ConstructBuiltin` 与五条 call 的 LIR 列表别名。复核 `assert` 丢结果、`await`/`builtin_cast` 缺结果异常、`assign`/`pack_variant`/`unpack_variant` 内层 NPE 经公开 parser 包装、浮点旧别名和整数形状转换、`NopInsn` 比较方式、已定位的 `listIterator().set` 仍抛 `UnsupportedOperationException`。canonical 文本及重读结构对照基准，不要求 XML 字节或后端专用标记往返一致。 |

### 5.3 最小生产 HIR CFG

下表保留 S06–S09 各阶段当时的交付和门禁；其中 S08 的一次性快照和发布语义仅作历史对照，现行生命周期由表后的独立修订及 §3.1 约束。

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S06 数据结构和内部构造** / S05 | 在 `hir` 建函数签名、入口、块、块参数和内部 builder；每个 builder 分配函数域身份，并分配、登记 S03 已定义的值/块句柄，验证同域归属；按有序普通指令和独立终结槽收集 draft。建立 **N2** 同包测试，但未完成校验前不对外发布函数。 | **N2** 从内部入口构造只使用四条启动指令的函数草稿，读取顺序、已分配身份和终结槽；同一展示名可对应不同身份，外函数同名值/块不能伪装本函数身份。不存在取走未验证的生产 `HirFunction` 的公用路径。 |
| **S07 类型图和结构校验** / S06 | 在内部 verifier 先执行 §3.1 的类型图防环、compiler-only/void 和标准 HIR 类型域门禁，再收集定义与类型、校验入口、目标、每条边和终结形态；建立供下一步求支配的已校验前驱。 | **N2** 从草稿和类型验证入口覆盖：异实例 `int`、标准非单例向量/Packed 和嵌套同型通过；非标准向量维度、Packed 宽度/元素组合、canonical 类不符、Signal/Callable 签名或未知对空不符拒绝。覆盖共享子树、类型环、合法 Callable 返回 `void`、非法值 `void`、嵌套 compiler-only（含只返回入口参数的反例）。拒绝重复定义、未知目标、缺 terminator、入口有前驱、不可达环、错条件/返回、实参数量和精确类型不符；诊断指到函数/块/边或实参。 |
| **S08 支配校验和发布入口** / S07 | 补支配、同块定义顺序和发送方终结点的边 use 校验。提供包外可用的构建和唯一验证发布 API：`finish` 经 §3 的 `validateHirFunction` 成功后才返回结构不可变的 `HirFunction`，失败给出诊断，不暴露 draft 或可绕过验证的公用构造器。未就绪形态继续拒绝。 | 跑 **N2**，从包外夹具只经公开 API 通过菱形、同目标双边和最小回边（`step` 直接 `goto head(%i)`）。从发布对象读回真/假 `[%a,%b]`/`[%b,%a]`；只改假边第 2 项为入口 `float`，断言诊断对应该边和位置。拒绝跨分支不支配引用及入边提前引用头参数，失败不能取得函数；修改 builder/边列表不影响发布结果。此时普通指令只有不读值的 `literal_int`，自用/同块先读后定义的生产负例到 S10，变长快照到 S11。 |
| **S09 生产阶段隔离** / S08 | 建立 **N4**，编译真实生产 API 的正负例，覆盖两层块列表、追加/列表迭代器、终结槽、边、LIR 投影与 C 消费签名，以及从包外调用发布 API 的可见性。 | 跑 **N4、E2**。用 `ToolProvider`、`--class-path <path> -proc:none --release 25 -Xlint:rawtypes,unchecked -Werror`，按生产/实际依赖类的 `CodeSource` 组路径，夹具不直接导入仅 compileOnly 的注解。先用同 imports/classpath 编译包外构造两层的正例，再定位负例目标行的类型诊断。区分共享 record 实例串层、槽/SSA 混装、HIR 边/指令传给 LIR/C，以及真实 LIR-only `AssignInsn`、`AwaitInsn` 入 HIR 的代表编译拒绝。另查测试 `Opcode` 不能作为 `GdInstruction` 键、未注册 mnemonic 不入 LIR parser；不用缺类、sealed 假节点或生产哨兵取得假通过。 |

**独立生命周期修订（S09 之后、S10 之前）。** 按 §3.1 交付同一函数的编辑、验证冻结和显式解冻，不引入实际优化 pass，不实施模块或 XML，不改默认 LIR/C。复跑 **N2、N4、E2**，以最终源码与产物的实测、双审及相对 S09 终版的独立增量验收；保留原有类型、CFG、支配和阶段隔离的正反覆盖，只替换与新合同冲突的旧快照断言。N4 继续使用同包外模板的编译正控和单点、精确诊断负例，不能以缺类或先编译失败抵数。

- **包外 N2。** 通过正式公开 API 分别走直接创建、builder 成功 `finish()` 与显式移交；核对同一函数及块/值身份、调用方列表隔离、旧只读视图能看见解冻后的局部编辑，且列表/迭代器不能写。冻结拒绝结构变更，退役 builder 即使函数解冻也不能再写。冻结失败保留编辑，可修正复冻；覆盖重入写、同展示名的外域身份；以解冻后改边使旧支配失效，验证复冻失败且坏编辑仍在，局部修复后再次成功。不能以提前拒写代替完整验证。签名试验只改入口参数时冻结应失败，换签名后同对象通过；块移动后顺序改变而入口、原块和 ID 不变；两个入口均测冻结时拒绝。
- **存储与性能取证。** 用最终真实生产 classes 从包外按 64/4096 条普通指令两个规模，各用 3 个顺序独立的新 JVM。逐进程记录首次冻结；对 `thaw` → 单点替换 → 完整 `freeze` 分别记录首轮和预热 8 轮后的 12 轮稳态时间；能取得时另测分配，否则报告限制。核对同一函数/块、稳定 ID、未改指令；用独立两块哨兵核对未改块，用坏编辑失败后可修复的反例核对真实重验，加实际存储调用链，区分入口列表复制、临时验证工作集与无谓的整图/未改块复制。只承诺局部编辑不重建整张图；块移动允许调整块清单，冻结允许全图校验，不把身份相等当作无临时复制的证明，不设虚假的固定时限或未实测的加速比。

### 5.4 按矩阵逐族准入

本组只在 S04 已定型的泛型指令上接通剩余 46 类的 HIR marker/`permits`、准入和测试，三步分别新增 **22 + 12 + 12**，不重写 LIR 字段或构造。冻结验证对未交付或不能证明的形态继续拒绝；阶段通过仅确认本行已交付的子路线，矩阵在 S13 合并核对。

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S10 字面量、运算、类型及守卫** / 最小 HIR 生命周期修订 | 按 §4 完成剩余 literal、unary/binary、type/cast/pack/unpack、`nop`、`line_number`、`assert`、`assert_object_live`，建立 **N3**。此步上线 `binary_op ADD`，不让基本 CFG 依赖此族。`get_class_name` 在此交付规范层 HIR；模块 XML 在 S12b/S12c。 | 跑 **N2、N3、E3、E5、E7**，完成 §3 的 `ADD` 计数回环以及下述同块顺序负例；覆盖静态运算与 Variant evaluator 独立路线、cast 有/无结果、错误类型/arity，以及两个 assert 非终结和原位置。按 §3.1 分测显式解箱（含 `Array[int]`、`Node`、Nil）、Variant 来源 `builtin_cast`（含合法参数化目标、错结果声明）与动态 evaluator 的具体结果（含 Nil），区分合法声明和无 ABI 支持的目标；不得把冻结当作已检查细分载荷。`get_class_name` 用 HIR 结构/类型与 LIR codec 正例，不期待 C 生成；S13 复核既有 C 未注册拒绝。守卫与 typed Object 消费方的相邻性留到 S11/S12。 |
| **S11 构造、绑定和调用** / S10 | 接通 §4 构造/调用可用子路线和共享只读签名，复用精确 cast/元数据合同，不把 closure、lexical `super` 或协程状态接入。首次接通实际 HIR 变长指令，安装时隔离调用方列表，冻结时逐项验证 `HirUse`。区分普通 builtin 构造与需验证成员及签名的专用绑定，不重写二者或更改既有 LIR/C；在条件可证时转为专用构造可由后续优化 pass 实现，不在本阶段。§4 的 standalone utility 调用 ABI 留待独立阶段修复，不改 native C、ABI 或默认 LIR 行为。 | 跑 **N3、E3、E6**；逐子路线检验构造/shim、容器、专用 Signal/Callable 绑定签名、utility 与 exact builtin/Object 调用及四个转换 intrinsic；拒绝错签名、错误名称/owner、非准入会变更 receiver 的路线。保留 standalone utility 绑定正例；HIR 绑定与 C 生成测试都不算原生执行验证，未来 HIR lowering 或执行消费不得据此宣称或开放该执行路线，须待独立 ABI 修复与原生验证。两种普通 Object 加名称构造分别用运行时 `StringName`、合法的具体结果声明和无守卫做正例，保留精确构造参数和结果类型域的负例。修改构造/调用传入的原参数列表，断言同一函数中的实参不受影响；拒绝变长 attribute、递归 vararg 和非 SSA 输入。对要求守卫的 typed Object 路线（含专用对象绑定）测紧邻同 ID、错误 ID、缺守卫、仅前驱有守卫，以及守卫与解引用间插入已启用的有副作用调用。 |
| **S12 索引、属性和静态访问** / S11 | 接通 §4 的可证 `variant_get/set`、property 和 static 路线，验证 receiver/key/name/index 与读写效果；沿用 typed Object 前置条件，不凭类归属补 accessor 角色。 | 跑 **N3、E5–E7**。验证各读写路线的结果及无结果写入，包括 Dictionary named、Object keyed、静态存储、engine property read/write 和 builtin component 只读。四种 GET 分测动态保留 Variant 和直接声明有既有 ABI 的具体结果，保留 valid/OOB/失败；已知值型的错型结果必须拒绝。拒绝依赖 GDCC accessor 上下文、值语义回写、未准入的动态 receiver 或类型错配；对属性 Object 路线验证紧邻守卫、允许同声明 owner 的继承访问、拒绝无适配的 receiver 或 Object setter ABI，builtin 路线不误要求守卫。 |

**S10 / N2 同块顺序负例。** 两个函数分别以 `entry(%one: int)` 为入口，返回 `int`，结果和 `ADD` 操作数均同型、所有 ID 最终均已定义、各有合法末尾终结指令。用真实 `binary_op` 通过现行公开入口构造并执行 `freeze()`：

- 自用：`%x = ADD %x %one; return %x`。
- 先读后定义：`%y = ADD %x %one; %x = literal_int 1; return %y`。

均须因同块定义顺序拒绝，诊断指到实际 `ADD` 的 `%x` use，不能以未知 ID、类型不符、opcode 尚未开放或终结错误代替。

### 5.5 HIR 模块及 XML 读写

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S12a 模块声明与受检发布** / S12 | 建 §3.2 模块/类/成员、统一完成入口、局部 owner/签名/ABI 窄查询与只读外部事实。程序化发布就执行 §3.3 的符号门禁；全模块类型位点复用 S07 的类型域。此时不依赖 XML。建立 **N5**。 | 跑 **N5、N2、N3、E2、E6、E7**。从公开 builder 构造两类、多函数与后置父类/成员，核验下表所有模型正负条件、空模块/抽象声明/具体空操作体及元数据不丢。最后一个体失败不发布且 caller 事实不变；对调用方提供的未冻结体拒绝，不自动改其状态；不能以预注册局部类绕过验收。 |
| **S12b 规范 XML 写出** / S12a | 建 §3.3 生产 writer 和从实际 HIR 字段到 v1 的类型、指令和元数据编码，不经 LIR。建立 **N6**，独立于 reader。 | 跑 **N6、N5**。程序化发布模块与人工规范 golden 对照（类/语义序列、无体声明、模块成员/元数据、SSA 类型单一来源、逐边实参、ID 规范化）。所有类型只写 `type` 属性；核对非单例向量/Packed 的标准叶、bare 容器、单侧 Variant、exact Object、组合 Callable/Signal 与未知/已知零参。测两个单边字典 hint、空 owner、精确浮点/负零/非有限值、合法增补符号和自由文本/行内字符串的双层转义。缺省与空串不折叠；写前拒绝未冻结函数，不改其状态；保留写前重新校验，拒绝变更后非法或不可表示的模块/类型（含直接 typed 容器嵌套），不能用未建 reader 的往返冒充验收。 |
| **S12c 整模块 XML 读取与往返** / S12b | 建安全 XML reader、直属结构和物理行 parser，按预声明顺序解析整个模块；在构造前验原始行内字段，装出精确的 HIR record，在完整声明事实下验证冻结自建函数并复用 S12a 发布。建立 **N7**。 | 跑 **N7、N5、N6、E1**。直接读取 §3.4 手写 XML（不由 writer 生成），再用下表同一套逐轴语义做整模块读入正负例。正例核对前类解析后类、同名函数/局部域、逐边顺序、回边、无体声明与合法组合类型字符串；验证 `$0` 值和数字块输入读回后规范写 `vN`/`bN`。跑程序化写→读→写、手写读→写→读。测空模块/无成员类、错根/版本/扩展、DTD 禁止且不查外部资源、坏转义、非法类型字符串/直接 typed 容器嵌套、非法结果/重复 ID、未知目标/use/opcode 和后一个函数失败；失败定位实际点，不发部分模块、不改 caller 事实。旧 E1 不过或新读写有字段丢失就停。 |

**模块查询与格式的同形夹具（N5 / N7）。** 使用早写的 `First`、后写的 `SubLater extends Later` 和 `Later`，caller 只提供外部事实、不预注册文件内类。N5 用程序化整模块，N7 用等价手写 XML；每次只替换一个字段或声明产生负例。仅 XML 原字段的测试在 N7 执行。

| 轴 | 最小正例与相邻拒绝 |
| --- | --- |
| 符号与类型 | 默认 helper `_default_m$n`/`_default_s_m$n`，合法增补字符、包含 `&`/`<` 的 annotation key 与自由 value 里的 NUL/反斜线发布后原样保留，N7 再验证 XML 转义往返。将声明或引用/注解 key 改为含 NUL、非法 C0、孤立代理、U+FFFE/U+FFFF 或空白时，程序化发布/读取拒绝，不能等到 writer；N7 也试非法 XML 字符引用、行内解码产生的坏符号。仅在签名处，标准向量/Packed 通过，`Vector5`、Packed int16/float8、Packed 整型向量等拒绝；XML 不支持这类叶名或伪造结构 kind。 |
| 继承与抽象声明 | 合法的后置 Object 父类、抽象仅声明与具体子类匹配实现通过；`super=Vector2`/enum/未知、同内置/外部重名、内部保留域、继承环拒绝。将实现删去、改为 static/hidden 或只改变用户签名即拒；有体抽象函数、非抽象类的抽象声明、无体具体函数均拒。 |
| receiver、默认项与 helper | `Later.m(receiver:Later,n:int)` 以同 ID 紧邻守卫和仅一个 `int` 实参调用；`[Later,int]` 多传 receiver 拒绝；静态签名不剥首参。保留 `is_vararg=true` 加固定可选尾缀，拒 receiver 默认或非连续尾缀。链接静态属性的 hidden 零参 init、实例属性的可绑定 getter/setter、实例拥有函数的零参 static 与仅带 receiver 两种 default helper；改单个目标成继承/外类、有默认或变参、错误 hidden/静态性/返回型（包括可上转但不同型）或静态属性加 setget 均拒。 |
| 对象与 String 类型字段 | `construct_object` 指向后写可构造 `Later`；改抽象/未知类拒。`construct_array` 用元素 hint `Later`，`construct_dictionary` 用 `StringName`/`Later` 两槽；只改为未知叶、错误整容器 hint 或嵌套 typed 即拒。`builtin_cast` 和 `is_instance_of` 各有 `Variant` 输入、目标 `Array[Later]` 的正例；cast 仅证明目标合法和结果声明结构同型，往返不证明实际容器的 typed metadata，`is_instance_of` 保留独立的运行时类型测试语义。未知或不能无歧义还原的目标、错误结果或靠结果补富签名拒；`object_cast` 的 `SubLater`→`Later` 通过，换不相关类型拒。 |
| 静态、绑定与精确匹配 | 通过 `SubLater` 调用/绑定继承自 `Later` 的静态函数，验证实际 owner 和全签名；错误 kind、非静态或伪造 Callable 参数/native 拒。读写继承的已知 GDCC static（同名非静态不遮断），但只剩非静态或目标不可写时拒写。普通调用允许已证 `SubLater`→`Later` 和合同内容器协变；两个展示名相同而 Callable/Signal 签名不同的容器不靠名字匹配。N7 另测 utility 原 owner `""` 通过、`" "` 和 `"\u0020"` 在 shared record 构造前拒绝。 |

### 5.6 覆盖和联合停止门禁

| 阶段 / 前置 | 实施目标与产出 | 验收标准 |
| --- | --- | --- |
| **S13 全量 opcode 账本** / S12c | 对照 S01 和 §4 核对 LIR 总表、HIR 能力、准入合同及 HIR XML 覆盖，检查仍指向旧包的活动文档引用。将缺口定位到对应族修复，不扩大 §4。 | 跑 **N1–N7、E1、E3、E6**；57/57 无遗漏、重复或新增，资格合计 **21 共享 + 1 规范层共享 + 28 限形共享 + 7 仅 LIR**，所有 57 条都有 LIR codec 对应。50/50 HIR opcode 逐条有正例且 XML 编解语义等价；每条列明的限形子路线有能往返的正例与相邻读入负例。7/7 仅 LIR 均在 HIR reader 拒绝，逐项核对 marker 并保留代表性编译拒绝，未注册 mnemonic 也拒。`get_class_name` 可往返 HIR XML，不纳入 C 成功集；`CConstructInsnGenTest.unregisteredOpcodeFailsDispatchInsteadOfSkipping` 保持既有拒绝。 |
| **S14 联合验收** / S13 | 使用独立旧 LIR fixtures、真实 frontend → LIR → C 入口和生产 HIR 模块 IO 闭合验收。比对 S01 的同一输入，C 每次用独立 `LirModule` 进入 `CCodegen.prepare/generate`，不复用其已原地修改的模块。HIR 不进默认管线。 | 跑 **E1–E8、N1–N7**。LIR 对照 canonical 文本及重读结构；C 对照固定 fixture 的函数体/顺序、槽、`__prepare__` 首写、`__finally__` 清理与 `_return_val`，不比较含 `Instant.now()` 的非确定文本。HIR 对照手写整模块和程序化模块，比较 fresh ID 对应下的完整语义及规范输出稳定性，并核对任一校验失败不发布、消费不静默冻结、两层格式不互读。**E8** 保留不依赖 Zig/Godot 的真实前端冒烟；额外引擎测试如运行则报告实跑/跳过。记录首个不同的模块/owner/字段、token、块、边或 C 片段；任一基准漂移、未覆盖项或边界绕过未解，不交付。 |

### 5.7 定向测试命令与实施约定

在仓库根目录运行。**E1–E8 为 48 个既有选择器**，只验证既有行为；**N1–N7 为 7 个拟新增类**，后三个覆盖生产 HIR 模块及 XML。拟新增类只在相应阶段落地后运行。以下是实施门禁，本计划未执行这些测试。

```sh
# E1：现有 LIR 文本、DOM 与 provenance
script/run-gradle-targeted-tests.sh --tests SimpleLirBlockInsnParserTest,SimpleLirBlockInsnSerializerTest,DomLirParserTest,DomLirSerializerTest,LifecycleInstructionProvenanceParserTest
# E2：现有 LIR 块、控制流、ABI 与生命周期校验
script/run-gradle-targeted-tests.sh --tests LirBasicBlockTest,ControlFlowIntegrityValidatorTest,LirPublicAbiValidatorTest,LifecycleInstructionRestrictionValidatorTest
# E3：现有 11 个指令合同类
script/run-gradle-targeted-tests.sh --tests AssertInsnContractTest,AwaitInsnContractTest,BuiltinCastInsnContractTest,CallSuperMethodInsnContractTest,ConstructCallableInsnContractTest,ConstructContainerLiteralInsnContractTest,ConstructSignalInsnContractTest,ConstructStandaloneCallableInsnContractTest,IsInstanceOfInsnContractTest,LiteralNodePathInsnContractTest,ObjectCastInsnContractTest
# E4：现有前端 LIR 构造
script/run-gradle-targeted-tests.sh --tests FrontendLoweringBodyInsnPassTest,FrontendAwaitInsnLoweringTest
# E5：现有 C 控制流、运算和生命周期
script/run-gradle-targeted-tests.sh --tests CCodegenTest,CPhaseAControlFlowAndFinallyTest,CAssignInsnGenTest,COperatorInsnGenTest,IndexStoreInsnGenTest,AwaitInsnGenTest,LifecycleProvenancePropagationTest
# E6：现有 C 构造、调用、字面量与索引读
script/run-gradle-targeted-tests.sh --tests CConstructInsnGenTest,CContainerLiteralInsnGenTest,CallGlobalInsnGenTest,CallIntrinsicInsnGenTest,CallMethodInsnGenTest,CallStaticMethodInsnGenTest,CNewDataInsnGenTest,IndexLoadInsnGenTest
# E7：现有 C 类型、属性、静态存储、守卫
script/run-gradle-targeted-tests.sh --tests BuiltinCastInsnGenTest,ObjectCastInsnGenTest,IsInstanceOfInsnGenTest,CLoadPropertyInsnGenTest,CStorePropertyInsnGenTest,CLoadStaticInsnGenTest,CStoreStaticInsnGenTest,AssertInsnGenTest,AssertObjectLiveInsnGenTest
# E8：现有真实前端到 C 的冒烟
script/run-gradle-targeted-tests.sh --tests CCodegenOnreadyTest,FrontendLoweringToCProjectBuilderIntegrationTest.lowerFrontendOnreadyNodeLiteralGeneratesC

# N1：迁移合同（S05 起，S13 补齐资格核对）
script/run-gradle-targeted-tests.sh --tests SharedInstructionContractTest
# N2：HIR 函数（S06 起为内部用例，S08 起覆盖公开入口；独立修订补原地编辑与冻结生命周期）
script/run-gradle-targeted-tests.sh --tests HirFunctionValidationTest
# N3：HIR 指令准入（S10 起逐族加入用例）
script/run-gradle-targeted-tests.sh --tests HirInstructionAdmissionTest
# N4：生产阶段类型隔离（S09 起）
script/run-gradle-targeted-tests.sh --tests SharedInstructionPhaseTypingTest
# N5：生产 HIR 模块声明、链接、原子发布（S12a 起）
script/run-gradle-targeted-tests.sh --tests HirModuleValidationTest
# N6：HIR XML writer 与独立 golden（S12b 起）
script/run-gradle-targeted-tests.sh --tests HirXmlWriterTest
# N7：手写 HIR XML、reader 与模块往返（S12c 起）
script/run-gradle-targeted-tests.sh --tests HirXmlReaderTest
```

影响面以实际引用为准：首轮旧 FQN 检索约 67 个生产 Java 文件、104 个测试 Java 文件有直接引用，不是文件移动数或修改上限。实施使用 Java 25、JUnit 5，按 `AGENTS.md` 在实现前并行探索文档和调用方；测试可按互不争用的模块并行分工，不并发占用同一构建输出。Linux 使用上述定向 wrapper（含 `--no-daemon --info --console=plain`），不跑全量 clean build，不改 Gradle 或 `module-info.java`（当前无旧包导出）。Java 文件改前用 `get_file_problems`，IntelliJ 调用都传 `projectPath`。按既有风格编码；编码、每批至多 5 文件的微批及并行分工期间不调用 IDEA 格式化、Optimize Imports 或其他会弹格式化模态框的命令。每项任务的全部编码与审阅修订完成后，由协调者指定一人统一进行一次格式化，仅限该项改动；没有合适的批量操作就报告限制，不拆成多次模态请求，不全仓格式化，已冻结阶段不补做。自定义异常按 `doc/module_impl/common_rules.md` 放在 `exception` 并继承 `GdccException`。注释用自洽的 `///`，record 用类型级 `@param`，不引用计划阶段或待办；未落地的方案不写进现有事实源。

## 核对基准

- `doc/gdcc_low_ir.md` §§Overview、Instructions、Control Flow、Coroutine、Instruction Usage Restrictions、Syntax；`doc/gdcc_type_system.md` §§Compiler-only Types、Compatibility & Promotion、Mutating Receiver Writeback；`doc/gdcc_lir_intrinsic.md` §§LIR Surface、Backend Registry；`doc/gdcc_ownership_lifecycle_spec.md` §§3.2–3.5、3.9–3.10。
- `doc/gdcc_c_backend.md` 的 prepare/finally 约束；`doc/module_impl/backend/construct_container_literal_implementation.md`、`operator_insn_implementation.md`、`implicit_conversion_implementation.md`、`gdscript_language_functions_implementation.md` 的当前合同。现有 frontend CFG 与非 SSA 合流约束见 `doc/module_impl/frontend/frontend_rules.md`。
- 源码位置均以仓库为基准：`src/main/java/gd/script/gdcc/lir/parser/`、`lir/validation/`、`frontend/lowering/`、`backend/c/gen/CCodegen.java`、`backend/c/gen/CBodyBuilder.java`（省略重复的 Java 根包前缀）。`CompileTaskRunner.java` 位于同一根包的 `api/task/`，本期保持其前端产出到 `CCodegen.prepare` 的直连。
- XML 与链接对照：`lir/parser/DomLirParser.java`、`DomLirSerializer.java`、`SimpleLirBlockInsnParser.java` 的现有 LIR 表示；`scope/ClassRegistry.java`、`scope/resolver/` 和 `type/` 的实际查询与组件，不以 LIR 文本作为 HIR 类型/声明全量合同。
