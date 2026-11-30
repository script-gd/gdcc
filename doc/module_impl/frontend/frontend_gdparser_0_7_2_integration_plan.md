# GDCC 前端集成 GDParser 0.7.2 修复与适配实施计划

> **文档状态**：正式实施计划（架构决策已确认，分批独立审阅收敛中）
> **目标仓库**：`/home/superice/projects/gdcc`（分支 `feat/frontend/pure-java-parser`，基线提交 `017f2e6e`）
> **上游依赖目标**：`com.github.SuperIceCN:gdparser:0.7.2`（对应 tag `0.7.2` / commit `fbe1369`，含 PR #2 `0e6164b` 落地的 `R1`–`R5` 全部修复；JitPack 构建已验证就绪）
> **上游关联文档**：`/home/superice/projects/gdparser/doc/gdparser-0.7.1-issues-fix-plan.md`（`R6` GDCC 集成要求）

---

## 1. 背景、核心决策与工程治理约束

### 1.1 为什么必须直接对接 `0.7.2`

- `gdparser` 的 `0.7.1` tag（`8b19f6b`）停留在 `R1`–`R5` 合入之前，不包含 `RecoveredInfixExpression`、Key-Only 字典 Match Pattern（`DictEntry.value() == null`）、`VariableDeclaration.recoveryAnnotations`、106 个 `DiagnosticCodes` 与 `RecoveryLink(owner, facet)` 精确归属契约，也不包含 8-kind 纯 Java `CompletionContext`。
- `0.7.2`（`fbe1369`）已发布至 GitHub Release 并完成 JitPack 构建与拉取验证，完整导出 `dev.superice.gdparser.frontend.gdscript` 包（`GdScriptParserFacade`、`DiagnosticCodes`、`CompletionContext` 等）。GDCC 侧集成以 **`0.7.2`** 为唯一目标版本。

### 1.2 已确认的核心架构契约

1. **解析诊断类别契约（精确透传 `AstDiagnostic.code()`，零前置丢弃）**：
   - `GdScriptParserService` **100% 保留** `GdScriptParserFacade.parse(source)` 产出的全部诊断，绝不在解析阶段预先丢弃任何 `AstDiagnostic`（防止 `CompileTaskRunner:220-234` 在存在解析错误提前返回、参数默认值岛内 Lambda、受损跳过子树或被解析器丢弃的重复参数场景下发生静默漏报）。
   - 非空白的 `AstDiagnostic.code()`（`0.7.2` 注册的 106 个 `parse.*` 稳定诊断码）直接映射为 `FrontendDiagnostic.category()`；仅当 `code == null || code.isBlank()` 时回退至 `"parse.lowering"`；解析器运行期未捕获异常仍映射为 `"parse.internal"`。
   - 保持 `FrontendDiagnostic` 5 字段 record、JSON-RPC 载荷结构与编辑器插件渲染格式（`[gdcc <category>] <message>`）完全兼容，生产代码中基于 `category.startsWith("parse.")` 的既有判定继续成立。
2. **8-Kind 补全枚举与候选契约（完整扩展公开分析 API）**：
   - 在 `gd.script.gdcc.api.analysis.CompletionContextKind` 中新增 `PARAMETER_NAME`、`SUITE_START`、`EXPECTED_KEYWORD`（对齐 `gdparser 0.7.2` 全部 8 种上下文）；在 `gd.script.gdcc.api.analysis.CompletionCandidateKind` 中新增 `KEYWORD`。
   - 路由规则（**`view.parseFailed()` 在调用 `COMPLETION_FACADE` 重解析之前最先短路返回 `(UNKNOWN, queryRangeAt(byteOffset, byteOffset), List.of())`**，杜绝 `parse.internal` 崩溃源在补全时重抛运行期异常）：
     - `CALL_ARGUMENT`、`PARAMETER_NAME`（如 `func f(|): pass`、`func f(x: Array[Inner, |): pass`、`signal s(a, |)`）、`UNKNOWN` → 在光标跳过子树门控**之前**直接返回 `List.of()`；
     - `EXPECTED_KEYWORD`（`0.7.2` 定义为中缀 `not` 后期待 `"in"` 的槽位，如 `var ok = (x not |)`、`x is Foo not |`、`x not \\\n|`）→ **在光标跳过子树门控之前**直接返回 `List.of(new CompletionCandidate("in", CompletionCandidateKind.KEYWORD, null, null))`（不依赖语义侧表事实，避免被外层受损语句 `skippedSubtreeRoots` 清空）；
     - `SUITE_START`（`0.7.2` 定义为函数、构造器 `_init` 或已发布可执行 `LambdaExpression` 头部冒号**同一逻辑行**的空体槽位，含跨显式 `\` 续行与续行后整行注释/空行的延续空隙如 `func f(seed: int): \\\n# trivia\n\t|`；普通换行缩进的 `func f():\n\t|` 与行尾注释换行的 `func f(): # note\n\t|` 在 `0.7.2` 均为 `UNKNOWN`）→ **在光标跳过子树门控之前**转入专用宿主锚定：通过 `COMPLETION_FACADE.tokenize(source)` 取光标前最后一个显著 token 并校验其为 `GdTokenType.COLON` 且 `[colonToken.endByte(), byteOffset)` 通过双态 `isSameLogicalLineGap` 校验（未进入显式 `\` 续行态时仅允许 `' '`、
       `'\t'` 与紧跟 `"\n"`/`"\r\n"` 的 `'\\'`，遇到 `'#'` 行尾注释或未转义换行立即返回 `false`；仅在显式 `\` 续行态内才允许跳过纯空白行与以 `'\n'` 结束且不覆盖 `byteOffset` 的 `#` 整行注释，杜绝行尾注释或未闭合括号跨行借用冒号），以 `colonToken.startByte()` 在快照 `unitIndex.nodeAt` 上定位可调用体宿主并核验该冒号确实直接引导该宿主的 `body()`（拦截被丢弃重名参数默认值内 Lambda 误落到外层函数），核验宿主不在 `skippedSubtreeRoots` 且（若为 `LambdaExpression`）在 `snapshot.analysisData().lambdaPlans()` 中确有已发布计划（统一排除类属性初值、参数默认值及块内局部 `const` 初值等未录制 Lambda）后，以 **`colonToken.startByte()`** 作为声明顺序可见性枢轴（排除函数末尾 `var cb = func(seed):|` 正在初始化的自身变量 `cb`）枚举 `BlockScope` 可见符号，并追加可调用体顶层语句起始关键字（`pass`、`return`、`var`、`const`、`if`、`for`、`while`、`match`、`assert`，类型为 `CompletionCandidateKind.KEYWORD`，不含仅循环内合法的 `break`/`continue`）；
     - `MEMBER_ACCESS`、`IDENTIFIER`、`TYPE_POSITION` 完整保留既有 `locateCursorNode` + `isInsideSkippedSubtree` 门控（`TYPE_POSITION` 候选继续严格只含 `CompletionCandidateKind.TYPE`）。
3. **源码语法违规与手工 AST / 新鲜 `DiagnosticManager` 保底的下游单归属去重契约**：
   - **结构抑制与诊断抑制严格解耦**：某语法结构是否因解析受损而禁止发布有效骨架/元数据（如受损 `enum`、缺名内部类 `class:`、裸语句级 `LambdaExpression`、受损类级 `const`/`var`、受损 `@tool`/`@export*`、受损参数默认值），一律以 AST 结构形态与同代侧表 `parseRecoveriesByOwner`（及显式恢复节点）为准，绝不依赖 `DiagnosticManager` 是否恰好保存着解析期诊断；
   - **诊断去重与恢复接管一律绑定当前活跃 `DiagnosticManager` 快照五字段验证**：`claimParseRecovery(recovery, coveringDiagnostic)` 记录实际覆盖该恢复项的阻塞 `FrontendDiagnostic`，下游各 Sema 阶段（含跨两阶段调用的恢复感知类型槽位解析）与编译门仅当当前活跃 `DiagnosticManager` 快照中**确实存在**与该原始 `parse.*` 恢复项或已登记 `coveringDiagnostic` **五字段完整相等**（`ERROR` 级别、`category`、`message`、`sourcePath`、`range`）的活跃诊断时才视为已覆盖并抑制重复发射（确保 `@tool\n@tool(1)` 等同码同区间不同消息的双解析错误在切到新空管理器重放时两条均完整恢复、不因首条重放吞掉第二条），同时**无条件保留所有内部状态与元数据保护动作**（如 `FrontendChainReductionHelper` 的 `FAILED` 侧表、`FrontendParameterDefaultMetadataOwner` 的 `violatingParameters` 剔除与 `_default_` 占位回收）；
   - **双公开入口与全量源单元统一收尾**：共用收尾辅助 `ensureUncoveredParseDiagnosticsReported(analysisData, diagnosticManager)` 从原始单元列表 `analysisData.effectiveSourceUnits()`（含未进 `sourceClassRelations` 的 `parseFailed` 单元与 `owner == null` 无宿主错误）出发，在 **`FrontendSemanticAnalyzer.analyze` 返回前**与 **`FrontendCompileCheckAnalyzer.analyze` 最前端（先重放 `analysisData.diagnostics()` 中当前管理器缺失的同代已发布语义阻断诊断，再补齐未覆盖解析错误，最后拍摄 `publishedDiagnostics` 快照）**各执行一次：对 `parseFailed` 单元核验当前快照是否已有该文件 `"parse.internal"` 错误（缺失则补发 1 条无宿主阻断错误），对非失败单元核验每条 `ERROR` 级 `FrontendParseRecovery` 是否已有经当前快照验证的覆盖诊断（缺失则直接按 `recovery.range()` 重放 1 条原始 `parse.*` 错误，**绝不改写 `claimedParseRecoveries()` 中已有的语义接管映射**，绝不伪造 AST `Node`，也不在普通 `analyze` 中跑完整编译门）。由此无论复用 `FrontendModule`、还是对源码或无恢复手工 AST（如手工循环外 `break`）在 `analyze(A)` 后将 `analysisData` 配全新空管理器 `B`（乃至 `A -> B -> A` 交替）传入 `FrontendCompileCheckAnalyzer`，均保证零静默放行、零重复报错。
4. **统一编译期常量求值路径（方案 C + `EvaluationPolicy` 能力扩展）与 `R6.2` 字面量边界契约**：
   - **`match` 字典模式常量键统一走 `FrontendConstantEvaluator`（禁止求值器外旁路回退）**：在 `GdConstantValue` 新增 `NullValue`、`StringNameValue`、`NodePathValue` 三个不可变载荷 record（**严格保持 `GdConstantValue.isSupportedConstantType(GdType)` 返回值不变**，防止三者被 `FrontendConstantEvaluator.isBuiltinConstantType` 误判为几何内建类型并保持 `const N: StringName = "name"` / `StringName("x")` 既有契约零回归）；在 `EvaluationPolicy.Capability` 新增 `NULL_LITERAL`、`STRING_NAME_LITERAL`、`NODE_PATH_LITERAL` 并提供 `EvaluationPolicy.matchConstant()`（保持 `general()` 与 `enumPrePass()` 原能力集不变）；扩展 `FrontendLocalConstLookupContext` 支持任意表达式锚点、具名全局枚举链（`Side.SIDE_LEFT`）与内建类枚举成员（`Vector2.AXIS_X`）；`match` 字典键 `entry.key()` 统一经 `EvaluationPolicy.matchConstant()` 求值并按节点身份存入 `constantFacts()`（不污染纯结构 `FrontendMatchPlan`，非恒定键唯一由 `FrontendTypeCheckAnalyzer` 报 `"Expression in dictionary pattern key must be a constant."`），CFG 通过新增 `ConstantValueItem` 直接物化折叠后常量喂给 `MatchHasKeyItem` / `MatchElementFetchItem`，LIR `materializeConstantValue` 补齐 `LiteralNilInsn` / `LiteralStringNameInsn` / `LiteralNodePathInsn`。
   - **`R6.2` 最小有符号整数（`L-01`）与单引号/三引号 `StringName`、`NodePath` 全链路对齐**：针对 `0.7.2` 将 `-9223372036854775808` / `-0x8000000000000000` 解析为 `UnaryExpression("-", LiteralExpression("integer", <2^63 幅值>))` 且对超界整数字面量零解析诊断的契约，由 Sema 表达式定型预认领合法一元负号下的 `2^63` 幅值字面量为 `RESOLVED(int)`、将未被外层一元 `-` 合法消费的超界整数字面量定型为 `FAILED`（发 `sema.expression_resolution` 阻断进 CFG），并在 `FrontendCfgGraphBuilder.buildValue` 直接发射 `IntConstantItem(unary, Long.MIN_VALUE, ...)`、在 `FrontendExportAnnotationSupport` 放行 `-9223372036854775808`；同时统一扩展 `StringUtil.decodeGdStringLexeme`（`&` 分支）与 `decodeNodePathLexeme`（`^` 分支）委托 `decodeStringBody` 支持 `'`/`"` 单行与 `'''`/`"""` 三引号字面量。

### 1.3 非目标与模块边界

- **保留 `tree.sitter` JPMS 模块映射**：不移除 `/home/superice/projects/gdcc/build.gradle.kts:259-262` 对 `tree-sitter-0.26.3.jar -> tree.sitter` 的 `extraJavaModuleInfo` 映射，因为 `gdparser 0.7.2` 的 `module-info.java` 为兼容已弃用参考路径仍声明了 `requires tree.sitter;`，删除该映射会导致模块图解析失败。
- **保留 `--enable-native-access=ALL-UNNAMED`**：`/home/superice/projects/gdcc/build.gradle.kts:91,112,126` 仍被后端/插件测试中的 `libtcc` FFM 调用依赖，保持不变。
- **`src/main/java/module-info.java` 无需改动**：已声明 `requires gdparser;`，`gdparser 0.7.2` 已导出 `dev.superice.gdparser.frontend.gdscript`。

### 1.4 仓库工程治理硬约束（遵循 `gdcc/AGENTS.md`）

1. **权限门禁**：修改 `build.gradle.kts` 前必须先获用户显式授权；未经明确要求绝不执行 `git commit`。
2. **分批补丁上限**：单次补丁修改文件数**严禁超过 5 个**，所有实施阶段严格按 `≤ 5` 文件拆批。
3. **测试纪律**：仅通过 `script/run-gradle-targeted-tests.sh --tests ...` 运行定向测试或 `./gradlew classes --no-daemon --info --console=plain` 检查编译，**严禁**执行耗时数小时的全量 `./gradlew clean build`；测试失败必须排查实现根因，禁止弱化断言掩盖缺陷。
4. **文档与注释纪律**：在对应代码修改完整落地并通过定向测试前，不改写 `frontend_rules.md` 等 source-of-truth 文档；代码注释使用 `///` Markdown 自解释风格，不引用计划文档编号；record 字段注释统一使用顶层 `@param`。

### 1.5 集成后前端数据流总览

```mermaid
flowchart TD
    SRC[GDScript Source] --> PS[GdScriptParserService]
    PS -->|Facade.parse| AMR[AstMappingResult]
    AMR -->|100% code passthrough| DM[DiagnosticManager]
    AMR -->|AST + RecoveryLinks| FSU[FrontendSourceUnit]
    FSU --> IDX[parseRecoveriesByOwner]
    IDX --> SKEL[ClassSkeletonBuilder]
    IDX --> ERR[ErrorSubtreeAnnotator]
    SKEL --> SEMA[Scope / Var / ParamDefault / Body / Type / Loop]
    ERR -->|selective skip| SEMA
    IDX -->|downstream dedup| SEMA
    SEMA --> GATE[CompileCheckAnalyzer]
    ERR -->|skip gate| GATE
    GATE --> SNAP[ModuleAnalysisSnapshot]
    SNAP -->|2nd parse offset + ranges only| COMP[SnapshotCompletionService]
```

---

## 2. 按成因与修复点分布的根因分析

> 下文所有 GDCC 路径均相对于 `/home/superice/projects/gdcc/`。

### 2.1 成因簇 RC-1：解析与补全入口仍耦合已弃用 tree-sitter 管线

| 修复点文件 | 精确位置 | 现状与问题成因 | 目标修复动作 |
|---|---|---|---|
| `build.gradle.kts` | `:63` | 依赖固定为 `com.github.SuperIceCN:gdparser:0.6.0` | 获显式授权后升级至 `0.7.2`；保留 `:259-262` `tree.sitter` 映射与 `:91,112,126` `--enable-native-access` |
| `src/main/java/gd/script/gdcc/frontend/parse/GdScriptParserService.java` | `:17-80` | 持有 `GdParserFacade` + `CstToAstMapper`，调用 `parseCstRoot` + `map`，将所有诊断写死为 `"parse.lowering"` 并丢弃 `code`/`recovery`；旧单测 `GdScriptParserServiceDiagnosticManagerTest:126` 直接调用双参 tree-sitter 构造器并用 `TSLanguage` 反射注入异常 | 切换至无状态 `GdScriptParserFacade`；新增包级函数式后端构造器 `GdScriptParserService(Function<String, AstMappingResult> parseBackend)` 作为无反射故障注入缝；100% 透传 `AstDiagnostic`（非空白 `code()` 映射为 `category`，空白/null 回退 `"parse.lowering"`）；将 `AstMappingResult.diagnostics()` 的**全部条目**（含 `recovery() == null` 的独立词法/语法错误）采集为同代 `FrontendParseRecovery` 存入 `unit.parseRecoveries()` |
| `src/main/java/gd/script/gdcc/api/analysis/FrontendSnapshotCompletionService.java` | `:10-11, 64, 89, 808-816` | 引用已弃用 `infra.treesitter.GdParserFacade` 与 5-kind `infra.treesitter.CompletionContext` | 切换至 `frontend.gdscript.GdScriptParserFacade` 单例与 8-kind `frontend.gdscript.CompletionContext` |

---

### 2.2 成因簇 RC-2：新 AST 节点与字段契约变更引发编译阻断、NPE 与类型误判

#### RC-2A：`RecoveredInfixExpression` 破坏密封 `Expression` 分支穷尽性与编译门覆盖（P0 编译阻断 + 编译门防护）

- **成因链路**：
  `gdparser 0.7.2` 在密封接口 `Expression` 的 `permits` 中新增 `RecoveredInfixExpression(@NotNull Expression operand, @NotNull String operator, @NotNull ErrorExpression problem, @NotNull Range range)`（承载 `x as`、`x is`、`x is not`、`x ?` 等右侧截断的中缀恢复节点，`getChildren()` 返回 `List.of(operand, problem)`）。
  1. `FrontendExpressionSemanticSupport.java:1041-1099`（`resolveRemainingExplicitExpressionType`）是全仓唯一无 `default` 的 `Expression` 穷尽分支，升级 `0.7.2` 后直接编译失败。
  2. 在 `FrontendCompileCheckAnalyzer` 中，`walkStatements`（`:624-628`）与 `handleExpressionStatement`/`handleVariableDeclaration`/`handleReturnStatement`/`handleAssertStatement`（`:363-428`）当前**未检查 `skippedSubtreeRoots`**；且对于诸如 `var x := value as + 1` 的输入，截断类型解析诊断挂在 `VariableDeclaration` 上，其 range 与内层 `value`、`RecoveredInfixExpression`、`BinaryExpression` 均不相等（而 `findPublishedDiagnosticAt:1299` 要求精确 range 相等）。若不在编译门同时接入 `skippedSubtreeRoots` 短路与 `RecoveredInfixExpression` 显式收口，即使 `FrontendExpressionSemanticSupport` 返回 `unsupported`，编译门仍会深入 `operand` 产出次生伪阻断诊断。
- **修复点**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExpressionSemanticSupport.java`、`FrontendContainerLiteralSemanticSupport.java` 与 `FrontendAssignmentSemanticSupport.java`：
     - 在 `resolveRemainingExplicitExpressionType`（`:1041-1099`）新增显式分支，严禁把 `operand()` 的类型冒充为整个损坏表达式的结果类型：
       ```java
       case RecoveredInfixExpression recoveredInfix -> rootOutcome(
               FrontendExpressionType.unsupported(
                       "Parser recovered infix expression '" + recoveredInfix.operator()
                               + "' cannot participate in expression typing"
               )
       );
       ```
     - **最终诊断窗口（`finalizeWindow == true`）下不因前序子表达式失败而遮蔽后续独立操作数诊断**：
       - `FrontendExpressionSemanticSupport.resolveBinaryExpressionType`（`:802-806`）、`resolveSubscriptExpressionType`（`:699-703`）、`resolveConditionalExpressionType`（`:936-974`，在条件分支稳定后若左臂失败仍继续解析右臂；条件本身不稳定时保持原短路契约以对齐 `FrontendExpressionSemanticSupportTest:1492`）与 `resolveCallArgumentTypes`（`:1601-1650`，记住首个实参 `dependencyIssue` 后继续按固定形参期望类型解析后续实参，最后返回 `CallArgumentResolution(List.of(), firstIssue)`）；
       - `FrontendContainerLiteralSemanticSupport.resolveArrayExpressionType`（`:110-119`）与 `resolveDictionaryExpressionType`（`:165-190`）：当 `finalizeWindow == true` 时记住首个元素或键值依赖失败 `firstIssue`，继续按容器元素/键值期望类型解析其余元素与条目，最后返回 `propagated(firstIssue)` 且 `planOrNull = null`（绝不发布受损容器计划，兼容 `FrontendContainerLiteralSemanticSupportTest:159-177`）；`finalizeWindow == false` 的预览/重载探测窗口一律保留原即时早退。由此保证 `super.payload + (1 + "a")`、`[super.payload, 1 + "a"]`、`{"a": super.payload, "b": 1 + "a"}`、`take(super.payload, 1 + "a")` 完整暴露全部独立语义错误且无容器/父表达式根回声。
     - `FrontendAssignmentSemanticSupport.resolveAttributeTarget`（`:500-528`）显式新增 `case MissingAttributeStep _ -> AssignmentTargetResult.failed(..., false, "Assignment target ends with a missing member name...")`（替代落入 `default -> unsupported`），并在 `FrontendBodyOwnerProcedures.resolveAssignmentExpressionType`（`:2590-2608`）按 `result.rootOwnsOutcome()` 写入 `rootOwnsExpressionDiagnostics`，使 `self. = 2` 仍解析右值 `2`、保留 `self` 类型事实，且不叠加根级 `AssignmentExpression` 回声。
  2. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendCompileCheckAnalyzer.java`：
     - **编译门最前端基于单次入口快照的 `O(1)` 索引同步恢复上游语义阻断与未覆盖解析诊断**：在 `analyze(analysisData, diagnosticManager)` 入口、校验 `var priorDiagnostics = analysisData.diagnostics()`（`:70`）之后且拍摄最终不可变 `var publishedDiagnostics = diagnosticManager.snapshot()` **之前**，先对当前管理器拍摄一次初始快照，构建调用期局部 `HashSet<FrontendDiagnostic>`：用 record 的 `equals`/`hashCode` 同时比较 `severity`、`category`、`message`、`sourcePath`、`range`。语义重放、原始恢复项和已登记的接管诊断共享此集合；每次追加成功立即入集，不逐项拍快照。顺序执行以下两步后才拍最终 `publishedDiagnostics`：
       1. 先扫描 `priorDiagnostics`：**同时排除编译门自身产出的 `"sema.compile_check"`（`COMPILE_CHECK_CATEGORY`，由本轮扫描重新生成）与全部 `"parse.*"` 解析类别诊断（即 `d.category().startsWith("parse.")`，将 `"parse.*"` 的恢复权 100% 交由第 2 步统一处理，防止中间管理器 `B` 将重放的原始 `parse.*` 写回 `analysisData.updateDiagnostics(B.snapshot())` 后再以持有 `sema.*` 接管诊断的原管理器 `A` 调用编译门时把原始 `parse.*` 重复拷入 `A`）**；对其余非解析、非编译门上游阻塞诊断（`severity == ERROR` 或属于 `NON_ERROR_BLOCKING_DIAGNOSTIC_CATEGORIES`），按**完整 5 字段 `FrontendDiagnostic` 相等（`Objects.equals`，含 `message`，保留同合成区间上手工 `break` 与 `continue` 两条不同消息）**查询局部 5 字段索引——若尚未存在完全相同诊断（且若其登记为某条 `FrontendParseRecovery` 的语义接管诊断，该恢复项对应的完整原始诊断也不在集合中），则重放至 `diagnosticManager` 并同步写入该集合；同时在 `reportCompileBlock`（`:1268`，**含 `skipPublishedConflictDedup == true` 的 `Worker.new(seed)` 分支**）抑制与 `publishedDiagnostics` 完全同值的 `COMPILE_CHECK_CATEGORY` 自身重复诊断；
       2. 紧接着对 `analysisData.effectiveSourceUnits()` 调用共用的 `ensureUncoveredParseDiagnosticsReported`（传入同一增量集合，只检查 `contains(new FrontendDiagnostic(ERROR, recovery.code(), recovery.message(), sourcePath, recovery.range()))` 或集合是否包含该项非空的实际 `claimed` 诊断，重放原始 `parse.*` 时绝不改写 `claimedParseRecoveries()`），统一恢复任何未获活跃覆盖（无论直接 `parse.*` 还是 `claimedParseRecoveries()` 中活跃 `sema.*`）的 `FrontendParseRecovery`；`parseFailed` 没有恢复项，独立按文件检查 `ERROR` 级 `"parse.internal"`（从活跃及先前快照各一次按文件归集，不逐文件重扫）；对缺失活跃记录的失败单元，若 `priorDiagnostics`（`analysisData.diagnostics()`）中已存有该文件原始 `"parse.internal"` 错误则原样重放以保留 `"Unexpected parser failure: ..."` 异常原因消息，仅当两侧快照均无记录时才合成默认 `"parse.internal"` 错误。
     - **显式接纳 `MissingAttributeStep` / `UnknownAttributeStep` 锚点并消除单链双报**：由于 `FrontendBodyOwnerProcedures.publishAttributeStepExpressionTypes`（`:1949`）为保留 `v.` / `super.` 接收者补全事实而将 `MissingAttributeStep` 的 `FAILED` 定型写入 `expressionTypes`，在 `requireExpressionTypeAnchor`（`:1181`）与 `describeExpressionTypeAnchor`（`:1228`）显式支持 `MissingAttributeStep` 与 `UnknownAttributeStep`（消除 `IllegalStateException`），并在 `compileAnchorForExpression`（`:1085`）当 `compileSurfaceNodes.contains(attributeExpression)` 且末步为 `MissingAttributeStep` / `UnknownAttributeStep` 时统一收敛到末步锚点，防止同一残缺属性链在整链与末步标记上各报一次。
     - **已跳过子树剪枝与跨表传播消音**：向 `AstWalkerCompileCheckVisitor` 传入 `sourceClassRelation.unit()`、`analysisData.skippedSubtreeRoots()`、`analysisData.parseRecoveriesByOwner()`、`analysisData.claimedParseRecoveries()` 与 `analysisData.propagatedFailureOrigins()`。
       - 在 `walkStatements`、`handleElifClause`、`handleMatchStatement`（直接扫描被跳过的 `MatchSection`）、属性初始化入口以及 **`walkAcceptedParameterDefaultRoots`（`:592`，在 `expressionTypes.containsKey(defaultRoot)` 之前拦截被跳过的默认值根，同时核对所属 `Parameter` 在 `"parameter.default"` 上的恢复项活跃覆盖以兼容 `func f(x=):`）**遇到 `skippedSubtreeRoots` 节点时，仅在 `publishedDiagnostics` 尚无覆盖该子树或所属槽位恢复项的阻塞错误时调用 **`reportCompileBlock`** 补发唯一一条 `sema.compile_check`，随后剪枝返回。
       - 在 `scanExpressionTypeCompileBlocks()`、`scanResolvedMemberCompileBlocks()`、**`scanResolvedCallCompileBlocks()`（`:896`）**与 `scanSuperPositionCompileBlocks()` 中统一查询 `analysisData.propagatedFailureOrigins().get(anchor)`（承载 `(primaryAnchor, originRecovery)`）：若 `originRecovery != null` 且经 `findActiveCoveringDiagnostic` 核实已在 `publishedDiagnostics` 中覆盖（如 `v.` / `super.` 的 `parse.attribute.missing_name` / `parse.super.missing_name` 虽锚在点后 token 而非零宽 `MissingAttributeStep`，但所属恢复项已在当前快照激活），直接跳过；否则当 `primaryAnchor != anchor` 且（`hasPublishedConflictingDiagnosticAt(primaryAnchor)` 或 `compileSurfaceNodes.contains(primaryAnchor)`）时直接让渡给唯一主锚点，彻底消除外层 `.hp` 属性步骤、下标、调用与容器回声。
     - 抽取 `walkExpression` 与 `walkAwaitExpression`（`:696`）共用的受损表达式根守卫：若直接表达式为 `RecoveredInfixExpression`（或位于 `skippedSubtreeRoots`），仅在 `publishedDiagnostics` 无对应阻塞诊断覆盖时调用 `reportCompileBlock(expr, ...)` 并立即返回、绝不下钻 `operand()`；同时**不**将 `RecoveredInfixExpression` 加入 `isPropagatedValueOperandCovered`。
  3. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendErrorSubtreeAnalyzer.java:76-79`：将 `RecoveredInfixExpression` 与 `ErrorExpression`、`UnknownExpression` 并列识别为受损表达式，直接标入 `nearestRecoveryRoot` 并短路返回。

#### RC-2B：字典 Match Pattern 的 Key-Only 条目（`DictEntry.value() == null`）5 处 NPE 与统一编译期常量键求值/物化闭环

- **成因链路**：
  1. **Key-Only 空值 NPE**：Godot 4 支持字典模式仅断言键存在性（如 `match dict: {"a", "b"}:`、`{1 + 2, ..}`）。`gdparser 0.7.2` 将无冒号的模式条目表示为 `DictEntry(key, null, range)`（普通 `DictionaryExpression` 字面量仍保证 `value != null`）。GDCC 现有 5 处字典模式处理点直接对 `entry.value()` 调用 `Objects.requireNonNull`，触发运行期 NPE（`FrontendAnalysisInspectionTool.java:772-792` 使用非空 `current` 引用比较，已核查安全）。
  2. **内联复合常量键与特殊字面量键断链**：Godot 4.5.2（`--check-only` 实测 `rc = 0`）允许字典模式键使用任意编译期常量表达式（如 `{1 + 2, ..}`、`{-9223372036854775808: _}`、`{null: _, &"ok": _, ^"Node": _}`、`{Side.SIDE_LEFT: _, Side.SIDE_LEFT + 1: _, Vector2.AXIS_X: _}`、`{(&"a" if true else &"b"): _}`），而普通字典字面量 `FrontendContainerLiteralSemanticSupport.tryConstantKey`（`:441-486`）也已支持 `null` / `string_name` / `node_path` 常量键折叠。但当前 `FrontendMatchSupport.isConstantPatternOperand`（`:120-158`）仅认 `LiteralExpression`、已绑定 `CONSTANT`/`LITERAL` 标识符与末步 `CONSTANT` `AttributePropertyStep`：导致 `{1 + 2, ..}` 等复合常量键在 `FrontendTypeCheckAnalyzer.visitDictionaryPatternKey`（`:865-878`）被误拒 `"Expression in dictionary pattern key must be a constant."`，在 `FrontendCfgGraphBuilder.buildMatchDictionaryEntryTest`（`:1119-1123`）触发 `IllegalStateException`，且若直接走 `buildValue`（`:2092-2100`）会生成运行期二元运算而非折叠后的常量键 `3`。同时按已确认架构决策，**严禁在求值器外做旁路兼容回退，必须统一走拓展后的 `FrontendConstantEvaluator`**。
- **精确修复点**：
  1. **Key-Only 条目 `entry.value() == null` 5 处空安全收口**：
     - `src/main/java/gd/script/gdcc/frontend/sema/FrontendMatchSupport.java:234-238`（`collectPatternBindingsInto`）：仅当 `entry.value() != null` 时递归收集子模式绑定变量；
     - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendStatementResolver.java:218-221`（`resolveMatchPattern` `case DICTIONARY`）：始终解析并求值 `entry.key()`，仅当 `entry.value() != null` 时递归调用 `resolveMatchPattern(context, section, entry.value())`；
     - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendTypeCheckAnalyzer.java:849-857`（`visitMatchPattern` `case DICTIONARY`）：始终执行 `visitNestedCastExpressions(access, entry.key())` 与 `visitDictionaryPatternKey(access, entry.key())`，仅当 `entry.value() != null` 时构造子 `FrontendMatchPatternPlan` 递归校验值模式；
     - `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendCompileCheckAnalyzer.java:559-563`（`walkMatchPatternForCompileSurface` `case DICTIONARY`）：始终 `walkExpression(entry.key())`，仅当 `entry.value() != null` 时调用 `walkMatchPatternForCompileSurface(entry.value())`；
     - `src/main/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilder.java:1127-1146`（`buildMatchDictionaryEntryTest`）：生成 `has(key)` 分支测试后，若 `valuePattern == null`，将 `has(key)` 的真分支直接连向 `trueTargetId`（在多条目字典如 `{"a", "b": var y}` 中即下一条目测试入口块），跳过 `classifyPatternRoute`、`emitMatchElementFetch` 与 `buildNestedMatchPatternTest`；闭合模式 `size() == entries.size()` 与开区间 `{..,}` `size() >= entries.size()`（`:993-1000`）保持不变（普通字典字面量在 `FrontendContainerLiteralSemanticSupport` 与 `FrontendCfgGraphBuilder:2674` 维持 `entry.value()` 非空校验）。
  2. **`GdConstantValue` 扩展与 `isSupportedConstantType` 高危陷阱防护**（`src/main/java/gd/script/gdcc/frontend/constant/GdConstantValue.java`）：
     - 在密封接口 `GdConstantValue` 新增三个不可变 record（存储经 `StringUtil` 解码后的运行时载荷）：
       - `NullValue()` → `type()` 返回 `GdNilType.NIL`；
       - `StringNameValue(@NotNull String value)` → `type()` 返回 `GdStringNameType.STRING_NAME`；
       - `NodePathValue(@NotNull String value)` → `type()` 返回 `GdNodePathType.NODE_PATH`。
     - **关键不变量：`isSupportedConstantType(@NotNull GdType type)` 必须保持现有返回值完全不变**（仅 `BOOL`、`INT`、`FLOAT`、`STRING` 与 12 个受控几何内建类型返回 `true`，对 `Nil`、`StringName`、`NodePath` 继续返回 `false`）：
       1. `FrontendConstantEvaluator.isBuiltinConstantType`（`:1861-1867`）定义为 `GdConstantValue.isSupportedConstantType(type) && !(Bool|Int|Float|String)`，一旦放开三者，一元/二元求值会把它们当作受控几何内建送入 `computeUnary:1356` / `computeBinary:1506` 抛 `IllegalStateException`；保持 `false` 则在 `requireUnaryOperandType` / `requireBinaryOperandTypes:1220` 被干净拒绝为 `Evaluation.Rejected`；
       2. 保持该不变量可确保 `const` 声明类型检查（`FrontendConstSkeletonTest:251-271` 锁定的 `const N: StringName = "name"` 拒绝）与构造函数白名单（`FrontendConstantEvaluatorTest:1116` 锁定的 `StringName("x")` 拒绝）零回归。
  3. **`EvaluationPolicy.matchConstant()` 与 `FrontendConstantEvaluator` 字面量分支接入**（真实路径 `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/EvaluationPolicy.java` 与 `FrontendConstantEvaluator.java`）：
     - 在 `EvaluationPolicy.Capability`（`:57-88`）新增 `NULL_LITERAL`、`STRING_NAME_LITERAL`、`NODE_PATH_LITERAL` 三个能力位；**保持 `EvaluationPolicy.general()`（`:28-47`，13 项）与 `EvaluationPolicy.enumPrePass()`（`:52-54`，仅 `INT_ARITHMETIC`）原能力集完全不变**（确保 `FrontendConstantEvaluatorTest:707-708` 锁定的 `general()` 拒绝 `null` 与 `string_name` 零回归）；新增 `EvaluationPolicy.matchConstant()`，在 `general()` 基础上开启上述 3 项字面量能力；
     - 在 `FrontendConstantEvaluator.evaluateLiteral`（`:167-219`）与 `checkLiteral`（`:642-688`）的 `default -> rejectedLiteral(literal, env)` 之前接入 `"null"`、`"string_name"`、`"node_path"`：当对应 `Capability` 未开启时仍委托 `rejectedLiteral` 保原诊断文案；开启时分别产出 `NullValue()`、经 `StringUtil.decodeGdStringLexeme` 解码的 `StringNameValue` 与经 `StringUtil.decodeNodePathLexeme` 解码的 `NodePathValue`（词法畸形捕获 `IllegalArgumentException` 转 `Evaluation.Rejected`），并顺手将 `evaluateUnary:235` 与 `checkUnary:712` 的私有 `isMinValueMagnitudeLexeme:1725` 统一替换为 `StringUtil.isGdLongMinMagnitudeLexeme`（保持 `INT_ARITHMETIC` 与 `LONG_MIN_LITERAL` 策略门不变）。由此分组括号与同类型 GDScript 条件表达式（如 `(&"a" if true else &"b")`，`checkConditional:818` 使用 `sameExactType`）自动走通，无需任何求值器外旁路。
  4. **`FrontendLocalConstLookupContext` 专用 `forMatchDictionaryKey` 模式与枚举命名空间补齐**（`src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendLocalConstLookupContext.java`）：
     - **专用 `match` 字典键工厂与普通局部 `const` 严格隔离**：将内部可见性枢轴收敛为 `int visibilityAnchorStartByte` 并增加 `boolean allowMatchEnumNamespaces` 标志——原 `VariableDeclaration` 构造器（供普通局部 `const` 调用，`FrontendBodyOwnerProcedures:485`）保持 `allowMatchEnumNamespaces = false` 与 `initializer.range().startByte()` 完全不变（**确保普通局部 `const` 与类级 `const` 对 `Side.SIDE_LEFT` / `Vector2.AXIS_X` 的既有边界完全对称、零连带变更**）；新增静态工厂 `FrontendLocalConstLookupContext.forMatchDictionaryKey(@NotNull Expression keyRoot, @NotNull Scope keyScope, @NotNull FrontendSuiteContext context)` 置 `allowMatchEnumNamespaces = true` 并以 `keyRoot.range().startByte()` 过滤块内后声明同名局部符号；
     - **具名全局枚举链（仅 `allowMatchEnumNamespaces == true` 开启，如 `Side.SIDE_LEFT`、`Side.SIDE_LEFT + 1`、`Corner.CORNER_TOP_LEFT`、`Error.OK`）**：由于 `ClassRegistry` 位于作用域父链顶端且 `ClassRegistry.resolveValueHere`（`:512-517`）会将 `"Side"` 作为 `ScopeValueKind.GLOBAL_ENUM`（`declaration = ExtensionGlobalEnum`）直接返回 `FOUND_ALLOWED` 进入 `toOutcome`（`:107-109`，不会落到 `resolveGlobalOrNamespace`），当 `allowMatchEnumNamespaces == true` 时同步在 **`toOutcome`（`:199-209`）的 `case GLOBAL_ENUM` 分支**（当 `value.declaration() instanceof ExtensionGlobalEnum globalEnum` 时）与 `resolveGlobalOrNamespace`（`:255-256` 无作用域兜底分支）返回 `new LookupResult.ResolvedNamespace(globalEnum)`，并在 `resolveMember`（`:120`）中对 `ExtensionGlobalEnum` 命名空间按成员名解析为 `ResolvedConstant(new GdConstantValue.IntValue(enumValue.value()))`（对齐 `FrontendChainReductionHelper.reduceGlobalEnumStaticLoad:1022-1050`；块内同名局部遮蔽与 `isBlocked` 优先级保持不变，裸枚举名 `Side`/`Error` 仍被 `checkIdentifier` 拒为非值命名空间、`Error(1)` 仍被 `checkCall:965` 拒为非内建构造；`Variant.Type.TYPE_NIL` 在前序 `FrontendChainReductionHelper` 已定型为 `FAILED` 并由 `sema.member_resolution` 独占诊断）；
     - **内建类枚举成员（仅 `allowMatchEnumNamespaces == true` 开启，如 `Vector2.AXIS_X`、`Vector2.AXIS_X + 1`、`Vector3.AXIS_Y`）**：`LookupContext.super.resolveMember` 与 `FrontendBuiltinConstantDecoder` 保持不变，仅当 `allowMatchEnumNamespaces == true` 且 `LookupContext.super.resolveMember` 对 `GdType` 命名空间返回 `Unknown` 时回退查询 `classRegistry.findBuiltinClassEnumValueInHierarchy(builtinType.getTypeName(), memberName)` 并映射为 `IntValue`（对齐 `FrontendChainReductionHelper:1071-1082`）；`Other.State["IDLE"]` 等 `AttributeSubscriptStep` 在 `applyCheckedStep:939-944` 天然 `Rejected`，继续维持非常量键契约。
  5. **侧表 `constantFacts` 唯一真源、无旁路校验与 `ConstantValueItem` CFG/LIR 物化闭环**（保持 `FrontendMatchPlan` 纯结构无类型契约不变）：
     - **值模式与字典键严格分流，彻底杜绝求值器外旁路**：保留 `FrontendMatchSupport.isConstantPatternOperand` 专供值模式（`FrontendCfgGraphBuilder:1199` 及值模式测试）不变；为字典模式键新增专用读取入口 `FrontendMatchSupport.resolvedDictionaryPatternKeyOrNull(@NotNull FrontendAnalysisData analysisData, @NotNull Expression keyExpression)`（**仅当 `analysisData.constantFacts().get(keyExpression) instanceof Evaluation.Resolved resolved` 时返回 `resolved.value()`，否则一律返回 `null`，绝不回退旧 AST 形状判定**）及 `isConstantDictionaryPatternKey`；在 `FrontendStatementResolver.OwnerProcedures` 新增默认空实现方法 `default void runMatchDictionaryKeyConstResolution(@NotNull FrontendSuiteContext context, @NotNull MatchSection section, @NotNull Expression keyRoot) {}`（保持 `FrontendSuiteResolverTest` 中 5 个 `OwnerProcedures` 测试替身事件序列不变），在 `resolveMatchPattern` `case DICTIONARY` 执行 `runSupportedRoot(context, entry.key())` 后立即调用；
     - **`FrontendBodyOwnerProcedures.runMatchDictionaryKeyConstResolution`**：取 `scopesByAst().get(section)`（空则回退 `context.currentScope()`）构造 `FrontendLocalConstLookupContext.forMatchDictionaryKey(keyRoot, keyScope, context)`，调用 `FrontendConstantEvaluator.evaluate(keyRoot, lookup, EvaluationPolicy.matchConstant())`，并通过 `context.typedEnvironment().putConstantFact(FrontendSemanticStage.CONST_RESOLUTION, keyRoot, evaluation)` 按 `keyRoot` 节点身份写入 `constantFacts()`（`FrontendPublishedFactTypeGuard.checkConstantFacts:51-57` 自动校验无 `GdCompilerType` 泄漏；**不写 `FrontendConstTypeUpdate`，也不发 `sema.constant_resolution`**）；
     - **诊断单归属与编译门隔离**：`FrontendCompileCheckAnalyzer.scanConstResolutionCompileBlocks`（`:778-821`）仅扫描 `compileSurfaceNodes` 中 `kind() == CONST` 的 `VariableDeclaration`，因此字典键的 `Evaluation.Rejected` 绝不会触发伪造的 const 槽位阻断；`FrontendTypeCheckAnalyzer.isConstantMatchKey`（`:894-899`）直接委托 `FrontendMatchSupport.isConstantDictionaryPatternKey(analysisData, key)`，使非恒定稳定键唯一由 `visitDictionaryPatternKey:865-878` 发出 `"Expression in dictionary pattern key must be a constant."`（上游已 `FAILED` 的键因 `isStablePublishedFact == false` 不叠加回声）；
     - **CFG `ConstantValueItem` 与 LIR `materializeConstantValue` 严格闭环**：对齐 `IntConstantItem` 新增 `src/main/java/gd/script/gdcc/frontend/lowering/cfg/item/ConstantValueItem.java`（`public record ConstantValueItem(@NotNull Expression anchor, @NotNull GdConstantValue value, @NotNull String resultValueId) implements ValueOpItem`，紧凑构造器校验非空与 `FrontendCfgGraph.validateValueId(resultValueId, "resultValueId")`，**显式实现 `@Override public @NotNull String resultValueIdOrNull() { return resultValueId; }` 与 `@Override public @NotNull List<String> operandValueIds() { return List.of(); }`**）并加入 `ValueOpItem.java`（`:24-30`）密封 `permits`；在 `src/main/java/gd/script/gdcc/frontend/lowering/FrontendBodyLoweringSupport.java`（`requireProducedValueMaterialization:303`）登记 `case ConstantValueItem item -> new CfgValueMaterialization(item.value().type(), CfgValueMaterializationKind.TEMP_SLOT, null)`；在 `FrontendSequenceItemInsnLoweringProcessors.java` 注册 `FrontendConstantValueInsnLoweringProcessor` 委托同包 `session.materializeConstantValue(...)`；在 `FrontendBodyLoweringSession.materializeConstantValue`（`:1728-1739` 无 `default` 穷尽 switch）补齐 `NullValue -> LiteralNilInsn`、`StringNameValue -> LiteralStringNameInsn`、`NodePathValue -> LiteralNodePathInsn`；在 `FrontendCfgGraphBuilder.buildMatchDictionaryEntryTest`（`:1119-1126`）调用 `FrontendMatchSupport.resolvedDictionaryPatternKeyOrNull(requireAnalysisData(), entry.key())`——**若为 `null` 直接抛 `IllegalStateException`（零 `buildValue` 旁路回退）**，否则直接发射 `ConstantValueItem(entry.key(), resolvedValue, resultValueId)` 喂给 `MatchHasKeyItem`（及非空子模式的 `MatchElementFetchItem`），使 `{1 + 2, ..}` 等所有字典模式键统一物化折叠常量。

#### RC-2C：带空白、续行符或括号内注释 trivia 的推导类型标记（`: =` / `:\t=` / `: \\\n=`）误判

- **成因链路**：
  `GdScriptParser.inferredTypeRef`（`:7688-7691`）通过 `slice(colonToken.startByte(), equalToken.endByte()).strip()` 构造推导类型 `TypeRef`。除空格与制表符（`: =`、`:	=`）外，`GdTokenizer:633-663` 还允许 `:` 与 `=` 之间跨反斜杠续行（`var x : \` + `\n` / `\r\n` + `= 1`）或在多行括号上下文中包含行尾 `#` 注释。`FrontendDeclaredTypeSupport.isInferredTypeRef`（`:29-34`）当前仅判断 `":=".equals(...)`，会把上述合法推导标记当作显式未知类型名查询注册表，导致局部/类级 `const` 直接被 `FrontendConstDeclaredTypeSupport:63-75` 拒绝、局部变量退化为 `Variant` 并产生伪 `sema.type_resolution` 警告。
- **修复点**：
  - `src/main/java/gd/script/gdcc/frontend/sema/FrontendDeclaredTypeSupport.java:29-34`：统一更新 `isInferredTypeRef(@Nullable TypeRef typeRef)`，严格对齐 `GdTokenizer`（`:633-663, 1016-1048`）的词法规则：仅裁剪词法器支持的空白（`' '`、`'\t'`、`'\n'`、成对 `"\r\n"`），要求首字符为 `':'`、末字符为独立在注释与转义之外的 `'='`，且两者之间仅允许：`' '`、`'\t'`、`'\n'`、成对 `"\r\n"`、后紧跟 `"\n"` 或 `"\r\n"` 的续行反斜杠 `'\\'`、以及以 `'\n'` 结束（允许内部含 `'\r'`，且该 `'\n'` 必须位于末尾 `'='` 之前）的 `'#'` 行注释：
    ```java
    if (typeRef == null) {
        return false;
    }
    var raw = typeRef.sourceText();
    var start = 0;
    var limit = raw.length();
    while (start < limit && isTokenizerWhitespace(raw.charAt(start))) {
        if (raw.charAt(start) == '\r') {
            if (start + 1 >= limit || raw.charAt(start + 1) != '\n') {
                return false;
            }
            start += 2;
        } else {
            start++;
        }
    }
    while (limit > start && isTokenizerWhitespace(raw.charAt(limit - 1))) {
        var trailing = raw.charAt(limit - 1);
        if (trailing == '\n') {
            limit--;
            if (limit > start && raw.charAt(limit - 1) == '\r') {
                limit--;
            }
        } else if (trailing == ' ' || trailing == '\t') {
            limit--;
        } else {
            return false; // Unpaired trailing '\r'.
        }
    }
    if (limit - start < 2 || raw.charAt(start) != ':' || raw.charAt(limit - 1) != '=') {
        return false;
    }
    var end = limit - 1;
    for (var i = start + 1; i < end; ) {
        switch (raw.charAt(i)) {
            case ' ', '\t', '\n' -> i++;
            case '\r' -> {
                if (i + 1 >= end || raw.charAt(i + 1) != '\n') {
                    return false;
                }
                i += 2;
            }
            case '\\' -> {
                if (i + 1 < end && raw.charAt(i + 1) == '\n') {
                    i += 2;
                } else if (i + 2 < end && raw.charAt(i + 1) == '\r' && raw.charAt(i + 2) == '\n') {
                    i += 3;
                } else {
                    return false;
                }
            }
            case '#' -> {
                i++;
                while (i < end && raw.charAt(i) != '\n') {
                    i++;
                }
                if (i >= end) {
                    return false;
                }
                i++;
            }
            default -> {
                return false;
            }
        }
    }
    return true;
    ```
    （其中 `isTokenizerWhitespace(ch)` 仅匹配 `' '`、`'\t'`、`'\r'`、`'\n'`。）
  - 由此精确接受 `":="`、`": ="`、`":\t="`，以及跨 `\n`/`\r\n` 的续行与多行括号内以 `\n` 收尾的 `#` 注释（含内部 `\r` 的 `": #a\rb\n="`），同时严格拒绝末尾 `=` 落在注释或裸反斜杠内的畸形手工 `TypeRef`（如 `": # ="`、`":#comment="`、`":\\="`、`":\f="`、`":=="`、`": int ="`）。

#### RC-2D：`VariableDeclaration.recoveryAnnotations` 新增子节点的遍历隔离

- **成因链路与修复措施**：
  `gdparser 0.7.2` 为 `VariableDeclaration` 新增第 8 组件 `List<AnnotationStatement> recoveryAnnotations` 并拼入 `getChildren()`（保留 7 参构造器，`sourceNodeType` 仍为 `"variable_statement"` / `"const_statement"`）。`FrontendAnnotationCollector` 仅扫描语句序列顶层 `AnnotationStatement` 故不会误绑定；在 `FrontendErrorSubtreeAnalyzer` 中显式将 `variableDeclaration.recoveryAnnotations()` 内的每个 `AnnotationStatement` 标入 `skippedSubtreeRoots()`，确保 `FrontendAnnotationUsageAnalyzer` 及后续遍历器完全跳过这些恢复残留注解。

#### RC-2E：`R6.2` 64 位有符号最小整数（`L-01`）与超界整数字面量在执行体/导出注解/CFG 中的崩溃与误拒闭环

- **成因链路**：
  `gdparser 0.7.2`（`L-01`）将 `-9223372036854775808`、`-0x8000000000000000`、`-9_223_372_036_854_775_808` 解析为 `UnaryExpression("-", LiteralExpression(kind = "integer", sourceText = <2^63 幅值>))`，且对裸 `9223372036854775808`、`0x8000000000000000`、`0xFFFFFFFFFFFFFFFF`、`99999999999999999999999999` 均保留为 `LiteralExpression(kind = "integer")` 原文本、不发解析诊断（字面量数值溢出归属 GDCC Sema）。当前 GDCC 存在三处断链：
  1. **执行体与 `match` 值模式 LIR 崩溃**：`FrontendChainHeadReceiverSupport.resolveLiteralType`（`:469`）无条件把任意 `"integer"` 定型为 `GdIntType.INT`，放行进入 CFG；`FrontendCfgGraphBuilder.buildValue`（`:2081-2089`）对 `UnaryExpression` 先递归 `unaryExpression.operand()` 生成 `OpaqueExprValueItem(LiteralExpression("9223372036854775808"))`，再在 `FrontendOpaqueExprInsnLoweringProcessors.requireGdIntegerLiteral`（`:236-239, 491-501`）调用 `StringUtil.parseGdIntegerLexeme`（`Long.valueOf` 有符号溢出返回 `null`）直接抛 `IllegalStateException("... malformed integer literal lexeme: 9223372036854775808")`——导致合法 `return -9223372036854775808`、`match v: -9223372036854775808:` 与非法裸 `9223372036854775808` 全部在降级期崩溃；
  2. **`@export_range` 最小整数误拒**：`FrontendExportAnnotationSupport.evaluateNumberArgument`（`:215-240`）对负数分支同样调用有符号 `StringUtil.parseGdIntegerLexeme`，导致 `@export_range(-9223372036854775808, 0)` 被误判为 `"must be a number literal"`；
  3. **超界整数字面量缺失 Sema 阻断**：遵循 `frontend_const_implementation.md` 统一 64 位有符号整数算术契约（`FrontendConstantEvaluatorTest:105` 已锁定裸 `9223372036854775808` 溢出拒绝），未被直接外层一元 `"-"` 合法消费的超界整数字面量必须在 Sema 定型阶段报错阻断，绝不能漏入 CFG/LIR。
- **修复点**：
  1. `src/main/java/gd/script/gdcc/util/StringUtil.java`：抽取共用无符号 `2^63` 幅值判定辅助 `isGdLongMinMagnitudeLexeme(@NotNull String rawLexeme)`（基于 `parseGdUnsignedIntegerLexeme(rawLexeme)` 非空且无符号值恰等于 `Long.MIN_VALUE`，共享十进制/十六进制/八进制/二进制与合法单下划线语法，自动拒绝 `9223372036854775808_`、`0x_8000000000000000` 等畸形分隔符）与 `isGdLongMinUnary(@NotNull UnaryExpression unaryExpression)`（运算符为 `"-"` 且直接子操作数为满足 `isGdLongMinMagnitudeLexeme` 的 `"integer"` 或不含小数点 `"number"` `LiteralExpression`）；
  2. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExpressionSemanticSupport.java` 与 `FrontendBodyOwnerProcedures.java`：
     - 在 `FrontendExpressionSemanticSupport.resolveLiteralExpressionType`（`:258-268`）对 `"integer"`（及不含 `"."` 的 `"number"`）调用 `StringUtil.parseGdIntegerLexeme(literalExpression.sourceText())`：若返回 `null`，返回 `rootOutcome(FrontendExpressionType.failed("Integer literal '" + literalExpression.sourceText() + "' is malformed or overflows 64-bit signed int"))`；
     - 在 `FrontendBodyOwnerProcedures.BodyExpressionResolver.computeExpressionType`（`:2212-2280`）**无论预览窗口（`finalizeWindow == false`，供前序 `runChainBinding` 实参求值消费）还是最终定型窗口（`finalizeWindow == true`）**自顶向下求值 `UnaryExpression` 时，若命中 `StringUtil.isGdLongMinUnary(unaryExpression)`，先将该直接子 `LiteralExpression` 记入 `claimedLongMinOperands`（使其在两窗口及编译门 `compileSurfaceNodes` 扫描中均稳定发布 `FrontendExpressionType.resolved(GdIntType.INT)`，且对局部 `const C = -9223372036854775808` 不触发任何上游错误从而顺利进入 `runConstResolution`），并将外层 `UnaryExpression` 定型为 `RESOLVED(GdIntType.INT)`；反之未被预认领而定型为 `FAILED` 的超界整数 `LiteralExpression`（如裸 `9223372036854775808`、`+9223372036854775808` 的子操作数、`0xFFFFFFFFFFFFFFFF`、`99999999999999999999999999`）**在预览与定型双窗口中均立即登记** `recordPropagatedFailureOrigin(literalExpression, literalExpression, null)`，且当外层 `UnaryExpression` / `BinaryExpression` / `SubscriptExpression` / `CallExpression` / `ConditionalExpression` 及 `reduceAttributeExpression` 中的 `AttributeCallStep` / `AttributeSubscriptStep`（如 `self.take(9223372036854775808)`、`self.take(+9223372036854775808)`）传播已登记 `propagatedFailureOrigins()` 的子/实参失败时统一置 `rootOwnsExpressionDiagnostics.put(outerExpr, false)` 并继承 `recordPropagatedFailureOrigin(outerNode, origin.primaryAnchor(), origin.originRecovery())`（不改变普通未登记标识符如 `missing_identifier if flag else 1` 既有二元式重归属契约）；同时在 `FrontendCompileCheckAnalyzer.scanConstResolutionCompileBlocks`（`:778-821`）中，当局部 `const` 初值 `variableDeclaration.value()` 携带已在 `publishedDiagnostics` 中活跃覆盖的 `FrontendPropagatedFailureOrigin`（如 `const BAD = +9223372036854775808`）时让渡给该 `primaryAnchor` 不再叠加声明级 `sema.compile_check`（而初值不在 `propagatedFailureOrigins` 中的 `const BAD = [1]` 完整保留 `FrontendLocalConstResolutionTest:1106-1123` 的声明级 `sema.compile_check`），确保 `+9223372036854775808`、`self.take(+9223372036854775808)` 与 `const BAD = +9223372036854775808` 在 `analyze` 与 `analyzeForCompile` 下均**仅在字面量精确区间（不含 `+`）发出唯一 1 条阻断错误**（字典键 `{9223372036854775808: _}` 因 `isStablePublishedFact == false` 亦不叠加 `sema.type_check` 回声）；
     - **整数链头不能绕过校验。** `FrontendChainHeadReceiverSupport.resolveHeadReceiver` 的直接 `LiteralExpression` 分支目前调用 `toResolvedLiteralReceiver`。让它和普通表达式共用整数词法与范围校验（含不带 `.` 的兼容 `number`）；有效字面量保持原路径。无效链头经现有 `FallbackExpressionReceiverResolver` 回到 `FrontendChainReductionFacade.headReceiverSupport()` 注入的 `expressionTypeResolver.resolve(expression, false)`：执行体预览用 `resolveExpressionDependency` 登记数字本身为 `primaryAnchor`，后置检查读取已发布事实。即使后置未取得失败事实，也只返回同因 `FAILED`，不回落为 `RESOLVED(int)` 或继续查找派生成员。带一元符号的接收者保持普通表达式路径，合法最小值不能按裸幅值拒绝。
     - **保留归约实际选中的依赖。** `FrontendChainReductionHelper.resolveArgumentTypes` 在预览及 deferred 重试的每个非成功返回点将当前原始 `Expression` 存入 `ArgumentResolution.dependencyOperand`（成功为 `null`），不改变求值或重试顺序。`unresolvedCallDependencyTrace`（含普通及 `super` 调用）和 `unresolvedSubscriptDependencyTrace` 把该节点带到 `StepTrace.dependencyOperand`。其他 trace 通过兼容旧签名的构造器传 `null`。步骤仍保留真实 route，例如 `INSTANCE_METHOD`；下标的属性查找若先失败，不得借用尚未被选择的下标实参。不要从原因字符串、区间或任意失败子节点猜测来源。
     - **来源先于报告。** `BodyExpressionResolver.reduceAttributeExpression` 在每次取得 reduction 后（包括 facade 缓存命中），在返回给 `publishReduction` 之前完成一次按 AST 身份记忆的后序处理。先处理归约实际依赖的内链（包括 facade 内部已缓存的链头）与选中实参；表达式同步回调须在返回类型、缓存该表达式类型前完成其来源登记。随后按步骤顺序取来源：显式 `dependencyOperand` 查该实参；否则有 `upstreamCause` 时，空 `sourceStepIndex` 指本链的原始 `base()`，非空索引指已处理的对应步骤。**只复制实际源节点已有的来源**，不为无记录错误创建来源；链结果继承决定其失败的步骤/接收者。去重与访问缓存以本次分析/求值窗口为界，不将预览未取得的来源永久记为已处理。不得等前序遍历稍后访问内链才补记，也不得为找来源重新求值未选中的参数。
     - `publishReduction` 保留 `putResolvedMember` / `putResolvedCall`；在各自的 `reportMemberTrace` / `reportCallTrace` **调用前**，按步骤已登记的数字主锚点跳过同源报告，不要求 route 为 `UPSTREAM_FAILED`，不依赖主诊断已发布。编译门扫描成员、调用、步骤类型及外层表达式的失败事实时按当前节点查同一侧表，再按 RC-2A 核验/让渡主锚点，而非比较步骤区间与数字区间。不得将 `FAILED` 一律静音；`assignmentTargetPrefixExpressions` 也不得抑制数字的主诊断。
     - **赋值明确回传被选择的一侧。** 在 `FrontendAssignmentSemanticSupport.resolveAssignmentExpressionType` 的 contextual 重载提供窄回调 `onSelectedDependency(Expression)`，旧签名委托空回调。仍先分析右值，再在既有 `targetIssue != null` 返回点回传 `assignmentExpression.left()`；仅在后续 `dependencyIssue != null` 返回点回传 `right()`。赋值自身错误不触发回调。`BodyExpressionResolver` 暂存该原始节点，最终窗口先完成现有目标定型；预览和最终窗口均确保选中的链已完成上述来源登记。于赋值类型缓存/发布前，若选中节点在 identity 表有来源，则 `recordPropagatedFailureOrigin(assignmentExpression, origin.primaryAnchor(), origin.originRecovery())`；否则遵守原 `rootOwnsOutcome()`。保留根 `FAILED` 和两侧独立错误，不按消息或 `!rootOwnsOutcome()` 推断归属。无需改 receiver、赋值目标结果或表达式类型模型。
     - **普通下标写入的左值没有读表达式根事实。** 保持 `finalizeSubscriptAssignmentTargetExpressionTypes(..., false)`。在写目标解析内部用调用期局部回调保留实际选中的依赖：`resolveSubscriptTarget` 的 `baseIssue` 分支选原始 `subscriptExpression.base()`；`resolveArgumentTypes` 的私有 `CallArgumentResolution` 在首个非成功返回点保留原始 `argument`，在 `argumentResolution.issue() != null` 返回处分配给真正的下标写目标。属性下标写入仅在属性已通过且确由索引失败时使用同一规则。类型元对象、冻结常量、只读或下标操作本身不合法等目标自身错误不选索引。最终外层选中 `targetIssue` 时，先由上述回调选中的节点查其已登记的来源，写入**原始左值**的 identity 表，再由左值传给赋值根；若写目标自身失败，不借用其他操作数的来源。普通属性链仍用其已登记的同源 trace。不改写目标的读写语义，不合成 AST 锚点，也不通过重新对整个左值作读表达式定型来补表。
  3. `src/main/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilder.java:1746-1754, 2081-2089`：为 `emitIntConstant` 新增四参重载 `emitIntConstant(cursor, anchor, value, preferredResultValueId)`（通过 `chooseResultValueId(preferredResultValueId)` 保留 `var minimum = -9223372036854775808` 预分配的首选变量槽位 ID，原三参重载委托传 `null`），并在 `buildValue` `case UnaryExpression` 命中 `StringUtil.isGdLongMinUnary(unaryExpression)` 时直接调用该四参重载产出 `IntConstantItem(unaryExpression, Long.MIN_VALUE, resultValueId)`，绝不递归将 `2^63` 幅值子字面量送入 `OpaqueExprValueItem`；
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExportAnnotationSupport.java:228-233`（`evaluateNumberArgument`）：在 `"integer"` 分支当 `parsedInt == null && negative && StringUtil.isGdLongMinMagnitudeLexeme(literal.sourceText())` 时返回 `Long.toString(Long.MIN_VALUE)`（`"-9223372036854775808"`），其余正数超界如 `9223372036854775808` 继续返回 `null` 拒绝。

#### RC-2F：`R6.2` `StringName` / `NodePath` 单引号与三引号字面量解码缺口闭环

- **成因链路**：
  对齐 Godot `gdscript_tokenizer.cpp:849-1141`（`&` 与 `^` 前缀统一接受 `'`/`"` 单引号及 `'''`/`"""` 三引号，`false` 非 raw 转义模式），`gdparser 0.7.2` 对 `&'name'`、`^'Node/Child'`、`&"""b"""`、`^"""a"""` 全部合法解析（`0` 诊断）并原样保留 `sourceText`。但 `src/main/java/gd/script/gdcc/util/StringUtil.java` 中 `decodeGdStringLexeme` 的 `&` 分支（`:579-584`）硬编码要求 `&"` 双引号前缀，`decodeNodePathLexeme`（`:623-629`）硬编码要求 `^"` 前缀与单 `"` 结尾，导致单引号抛 `IllegalArgumentException`、三引号切错引号边界，并被旧测试 `StringUtilTest:306`（`assertMalformedLexeme("&'name'")`）与 `:323-332` 反向锁定。
- **修复点**：
  - `src/main/java/gd/script/gdcc/util/StringUtil.java`（`decodeGdStringLexeme:572-610` 与 `decodeNodePathLexeme:623-629`）：将 `decodeStringBody` 参数化异常工厂 `decodeStringBody(text, quoteIndex, quote, raw, invalidLexemeFactory)`（`decodeGdStringLexeme` 传 `StringUtil::invalidGdStringLexeme` 保 `"Invalid GDScript string lexeme: "` 前缀，`decodeNodePathLexeme` 传 `StringUtil::invalidGdNodePathLexeme` 保 `"Invalid GDScript node path lexeme: "` 前缀，完整保留 `StringUtilTest:324-334, 438-441` 错误消息契约），并严格对齐 `GdTokenizer.string():1275-1305, 1346-1357, 1404-1424` 从 `contentStart` 逐字符扫描闭合分隔符——遇到 `'\\'` 时：若 `i + 1 >= text.length()` 直接抛 `invalidLexemeFactory.apply(text)`，非 `raw` 模式跳过转义码点；若它是物理 CR，扫描器还须跨过紧随的一个源码码点：CRLF 跨过 LF，孤立 CR 后即使是同类引号也跳过；若无后续码点或最终无有效闭合符，走本词素的异常工厂。仅移动扫描游标，不删改交给 `decodeStringContent` 的原始正文。`unescapeQuoted` 仍让反斜杠加 CRLF 不产生载荷，反斜杠加孤立 CR 则保留反斜杠、丢弃 CR，后一码点仍参与载荷解码。其他非 raw 转义仅跳过转义码点（跳过 `\"`、`\'`、`\\` 等转义闭合符，确保 `&"a\"b"`、`^"a\"b"`、`&'a\'b'`、`^'a\'b'` 不被提前截断），`raw` 模式仅当下一字符为 `quote` 或 `'\\'` 时消费 `i++`；遇到未转义 `quote` 时：单引号/双引号模式要求 `i == text.length() - 1`，三引号模式在命中连续 `quote`×3 时要求 `i + 3 == text.length()`（否则均抛 `invalidLexemeFactory.apply(text)`，严拒 `&'a' + 'b'`、`^'a' + 'b'` 等尾部残留词法）；`&` 与 `^` 分支统一校验长度 `>= 3` 且 `text.charAt(1)` 为 `'"'` 或 `'\''` 后以 `raw = false` 委托该共享方法（合法引号边界内的非法转义序列仍由 `unescapeQuoted` 抛转义错误）。
  - 由此普通表达式降级（`FrontendOpaqueExprInsnLoweringProcessors:261-268`）、容器字面量重复键折叠（`FrontendContainerLiteralSemanticSupport.tryConstantKey:463-469`）与 `EvaluationPolicy.matchConstant()` 常量求值一步到位共享同一解码器。

---

### 2.3 成因簇 RC-3：健康外观受损子树、裸 Lambda 迁移与缺名/null 名崩溃链

#### RC-3A：同代解析诊断与 `RecoveryLink(owner, facet)` 全量采集、精确接管追踪与桶级不可变冻结

- **数据结构与不可变契约**：
  1. 新增 `src/main/java/gd/script/gdcc/frontend/parse/FrontendParseRecovery.java`（完整记录同代 `AstMappingResult.diagnostics()` 的全部条目，包括 `recovery() == null` 的独立词法/语法错误，**绝不为无宿主错误伪造 AST `owner`**）：
     ```java
     /// Same-generation parser diagnostic and optional recovery attribution captured by `GdScriptParserService`.
     /// @param code stable `parse.*` diagnostic code (or `"parse.lowering"` fallback when blank)
     /// @param severity mapped frontend diagnostic severity
     /// @param message parser diagnostic message
     /// @param range diagnostic byte/line-column range in the owning unit
     /// @param owner same-generation AST node from `FrontendSourceUnit.ast()`, or `null` when standalone
     /// @param facet recovery facet vocabulary entry from `DiagnosticCodes`, non-null iff `owner != null`
     public record FrontendParseRecovery(
             @NotNull String code,
             @NotNull FrontendDiagnosticSeverity severity,
             @NotNull String message,
             @Nullable FrontendRange range,
             @Nullable Node owner,
             @Nullable String facet
     ) {
         public FrontendParseRecovery {
             Objects.requireNonNull(code, "code must not be null");
             Objects.requireNonNull(severity, "severity must not be null");
             Objects.requireNonNull(message, "message must not be null");
             if ((owner == null) != (facet == null)) {
                 throw new IllegalArgumentException("owner and facet must be both null or both non-null");
             }
         }
     }
     ```
  2. 扩展 `FrontendSourceUnit` 为 `(Path path, String source, SourceFile ast, boolean parseFailed, List<FrontendParseRecovery> parseRecoveries)`：
     - `GdScriptParserService` 对 `AstMappingResult.diagnostics()` 中的**每一条**诊断（无论 `recovery()` 是否非空）均生成对应的 `FrontendParseRecovery` 存入 `unit.parseRecoveries()`；
     - 紧凑构造器执行 `parseRecoveries = List.copyOf(Objects.requireNonNull(parseRecoveries, ...))`，且当 `parseFailed && !parseRecoveries.isEmpty()` 时抛 `IllegalArgumentException`；
     - 保留既有 3 参 `(path, source, ast)` 与 4 参 `(path, source, ast, parseFailed)` 构造器重载（默认传 `List.of()`）；
     - `FrontendDiagnostic` **绝不**携带 `Node owner`。
  3. 在 `FrontendAnalysisData` 新增四项同生命周期通道（均受 `requireWritable()` 保护并在 `freeze()` 中封闭）及快照核验辅助：
     - `List<FrontendSourceUnit> sourceUnits()` + `updateSourceUnits(@NotNull List<FrontendSourceUnit>)` + `effectiveSourceUnits()`：完整保存 `module.units()` 不可变副本（**包含未进入 `FrontendModuleSkeleton.sourceClassRelations()` 的 `parseFailed` 单元**；仅在手工构造最小骨架单测未发布 `sourceUnits` 时回退推导 `sourceClassRelations` 中的单元）；
     - `FrontendAstSideTable<List<FrontendParseRecovery>> parseRecoveriesByOwner()`：按非空 `owner` 节点身份索引同代恢复记录；
     - `Map<FrontendParseRecovery, FrontendDiagnostic> claimedParseRecoveries()` + `claimParseRecovery(@NotNull FrontendParseRecovery recovery, @NotNull FrontendDiagnostic coveringDiagnostic)`（底层 `IdentityHashMap`，对外暴露只读视图）：将每条被接管的恢复记录绑定到**实际覆盖它的阻塞 `FrontendDiagnostic`**（无论是解析期 `parse.*` 还是 Sema 保底 `sema.*`）；提供共用判定 `findActiveCoveringDiagnostic(recovery, analysisData, activeSnapshot, sourcePath)`，**仅当 `activeSnapshot` 当前仍包含与原始恢复项五字段相等 `(ERROR, recovery.code(), recovery.message(), sourcePath, recovery.range())` 的诊断，或包含与已登记 `claimed` 五字段相等 `(ERROR, claimed.category(), claimed.message(), claimed.sourcePath(), claimed.range())` 的活跃诊断时才返回非空**——既确保 `@tool\n@tool(1)` 等同码同区间不同消息的多条解析错误在切到新空管理器 `B` 重放时逐条完整恢复（首条重放不会误覆盖第二条），又确保单条 Sema 保底错误通过显式 `claimParseRecovery` 同时接管同节点多条恢复项时不重放冗余 `parse.*`；
     - `FrontendAstSideTable<FrontendPropagatedFailureOrigin> propagatedFailureOrigins()` + `recordPropagatedFailureOrigin(@NotNull Node node, @NotNull Node primaryAnchor, @Nullable FrontendParseRecovery originRecovery)`（其中嵌套 record `FrontendPropagatedFailureOrigin(@NotNull Node primaryAnchor, @Nullable FrontendParseRecovery originRecovery)`）：统一登记因传播已归属 `super` 失败、`MissingAttributeStep` 缺名接收者失败或未被负号预认领的超界整数 `LiteralExpression` 失败而产生 `FAILED` 事实的步骤与外层表达式（含 `super.payload.hp` 的外层 `AttributePropertyStep`、外层 `AttributeSubscriptStep` / `AttributeCallStep`、`UnaryExpression` 如 `+9223372036854775808`、`BinaryExpression`、`SubscriptExpression`、`CallExpression`、`ConditionalExpression`、容器字面量与 `v.` / `self. = 2` 的 `MissingAttributeStep`），供 Sema 报告层与 `FrontendCompileCheckAnalyzer` 跨表对齐去重。
  4. **入口填充、双公开入口收尾与桶级深度不可变**：
     - 在 `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendSemanticAnalyzer.java` 的 `analyzeShared` 入口（`bootstrap()` 创建 `analysisData` 之后、`classSkeletonBuilder.build(...)` **之前**）调用 `analysisData.updateSourceUnits(module.units())`，并遍历全部非 `parseFailed` 单元的 `unit.parseRecoveries()`：仅对 `recovery.owner() != null` 的条目在临时 `IdentityHashMap<Node, ArrayList<FrontendParseRecovery>>` 中按出现顺序归组，再以 **`List.copyOf(bucket)`** 写入 `analysisData.parseRecoveriesByOwner()`，保证冻结后桶列表深度不可变；
     - **双入口统一收尾 `ensureUncoveredParseDiagnosticsReported(analysisData, diagnosticManager)`**：在 **`FrontendSemanticAnalyzer.analyzeShared` 末尾（`loopControlFlowAnalyzer.analyze` 之后、`analysisData.updateDiagnostics` 之前，无需为普通 `analyze` 运行编译门）** 以及 **`FrontendCompileCheckAnalyzer.analyze` 最前端（紧随 `analysisData.diagnostics()` 同代阻塞诊断重放之后、拍摄 `publishedDiagnostics` 快照之前）** 各执行一次：按序遍历 `analysisData.effectiveSourceUnits()`——若 `unit.parseFailed()`，核验当前快照是否已有该文件 `"parse.internal"` `ERROR`，缺失则优先从已发布的 `analysisData.diagnostics()`（若已发布）原样重放该文件首条 `"parse.internal"` 错误以完整保留 `"Unexpected parser failure: ..."` 原始异常原因，仅当两侧快照均无记录时才在 `(sourcePath, range = null)` 合成 1 条默认 `"parse.internal"` 错误（不创建虚构类或宿主节点）；否则遍历 `unit.parseRecoveries()` 中所有 `ERROR` 条目（含 `owner == null` 的 `")\nvar after = 1\n"`、顶层丢弃的 `signal ()` 与签名级错误），凡 `findActiveCoveringDiagnostic(...) == null` 者直接按 `(recovery.code(), recovery.message(), sourcePath, recovery.range())` 重放 1 条原始解析错误，**且绝不调用 `claimParseRecovery` 覆盖 `claimedParseRecoveries()` 中已有的语义接管记录**（重放出的原始 `parse.*` 本身即由 `findActiveCoveringDiagnostic` 第一条规则直接识别，从而保证未冻结 `analysisData` 在管理器 `A -> B -> A` 交替调用编译门时，`A` 中原有 `sema.*` 接管映射始终有效、两边均保持唯一 1 条错误）。
#### RC-3B：覆盖全部 38 个注册 Facet 的分级门控（严保成员补全、健康兄弟分支与函数体存活不变量）

- **三条核心不变量**：
  1. **成员补全与 `super` 侧表事实豁免不变量**：`DiagnosticCodes.ATTRIBUTE_MISSING_NAME`（如 `var x = v.`、`var dropped = v.`、`return v.`）与 `DiagnosticCodes.SUPER_MISSING_NAME`（如 `super.`）**绝不**触发 `skippedSubtreeRoots()`，确保接收者绑定与类型事实正常发布；`DiagnosticCodes.SUPER_MISSING_CALL`（`super.payload`）与 `DiagnosticCodes.SUPER_MISSING_ACCESS`（裸 `super`）同样豁免跳过，使 `FrontendChainReductionHelper` 照常发布 `FrontendResolvedMember.failed(...)` 侧表事实，由 RC-4C 在值求值与报告层统一收口。
  2. **容器、可调用体签名与纯分隔符头部存活不变量**：容器/头部恢复 facet（`class.body`、`suite.body`、`class.extends`、`function.signature`、`function.name`、`statement.control`、`statement.trailing`）以及可调用体/信号类型槽位 facet（`parameter.type`、`function.return_type`、`signal.parameter`）**绝不**跳过整个类、可调用体或参数；当 `if` / `elif` / `while` / `for` / `match` 头部仅缺失冒号分隔符（`MISSING_SEPARATOR_SUITE_COLON`、`MISSING_SEPARATOR_MATCH_COLON`）且其条件/可迭代对象/模式槽位本身无其他非豁免损伤时，**保留分支体继续分析**，不因单个缺失冒号丢弃健康函数体或分支作用域。
  3. **分支级最小隔离不变量**：当 `ElifClause` 或 `MatchSection` 自身条件/模式/守卫实质受损时，恢复根精确收敛在 **`ElifClause` / `MatchSection` 本身**（而非外层 `IfStatement` / `MatchStatement`），保住同一语句内其他健康分支的语义发布，并同步收口所有下游分支消费端避免 `requireBlockScope` 崩溃。
- **覆盖 `DiagnosticCodes` 全部 38 个注册 Facet 的分级门控表**：

| 恢复归属类别 | 精确匹配条件（覆盖全部 38 个 `facet` 与特例 `code`） | 门控与下游协同动作 |
|---|---|---|
| **1. 补全与 `super` 侧表豁免码** | `code` 为 `ATTRIBUTE_MISSING_NAME`、`SUPER_MISSING_NAME`、`SUPER_MISSING_CALL`、`SUPER_MISSING_ACCESS` | **豁免跳过**（除非同一子树另有非豁免损伤或 `ErrorExpression`/`RecoveredInfixExpression`） |
| **2. 纯头部冒号缺失豁免** | `code` 为 `MISSING_SEPARATOR_SUITE_COLON` 或 `MISSING_SEPARATOR_MATCH_COLON`（可出现在 `if.condition`、`elif.condition`、`while.condition`、`for.iterable`、`match.value`、`match.section`、`suite.body`、`function.signature`） | 若宿主的操作数/模式/迭代器无其他非豁免损伤，**不标入 `skippedSubtreeRoots()`**，保留套件体分析；双入口收尾 `ensureUncoveredParseDiagnosticsReported` 保证新鲜 `DiagnosticManager` 下仍发出单条阻断错误 |
| **3. 容器/签名/控制/尾部恢复（8 facets）** | `facet` 属于 `{"class.body", "suite.body", "class.extends", "function.signature", "function.name", "signal.parameter", "statement.control", "statement.trailing"}`（注：`signal.parameter` 归属 `SignalStatement` 承载信号级闭括号/重名/禁止默认值错误，绝不降级信号内健康参数的声明类型） | **不跳过外层类、信号或可调用体**；健康成员、健康参数类型与函数体照常分析；双入口收尾 `ensureUncoveredParseDiagnosticsReported` 兜底新鲜管理器阻断 |
| **4. 可调用体与参数类型槽位（2 facets + 对应 `type.argument`）** | `facet` 属于 `{"parameter.type", "function.return_type"}`（涵盖普通函数、构造器、信号参数与 `LambdaExpression`），或 `facet == "type.argument"` 且归属在 `Parameter` / `FunctionDeclaration` / `ConstructorDeclaration` / `LambdaExpression` **或其直接持有的叶节点 `TypeRef`** | **不跳过可调用体或参数，同步核查宿主与叶节点 `TypeRef` 且跨阶段严格单一报告者**：由于 `TypeRef` 为无子节点叶 record，在 `FrontendClassSkeletonBuilder`（函数返回值/参数 `:1319`、信号参数）、`FrontendVariableAnalyzer.bindParameter`（`:636`）与 **`FrontendSuiteResolver.fillAndPublishLambdaPlan:306`（Lambda 返回值）** 统一调用恢复感知的 `FrontendDeclaredTypeSupport.resolveTypeOrVariant` 重载——在 `typeRef == null` 判空**之前**直接收集 `owner` 在对应槽位 facet 上的恢复项以及 **`owner` 与非空 `typeRef` 本身**上的全部 `"type.argument"` 非豁免恢复项（无需对叶节点 `TypeRef` 做递归遍历）：若这组槽位恢复项均已有活跃覆盖诊断（含原 `parse.*` 错误，或第一阶段 `FrontendClassSkeletonBuilder` 在空管理器下刚发射并通过 `claimParseRecovery` 一并绑定的 `sema.type_resolution` 错误），则将匹配恢复项全部绑定活跃覆盖后静默返回 `Variant`；若存在未覆盖项则仅发射唯一 1 条阻塞 `sema.type_resolution` `ERROR` 并将该槽位匹配到的**全部**恢复项一并 `claimParseRecovery(recovery, emitted)`，完整保留兄弟参数（如 `func f(x:, y: int): pass` 中的 `y: int`）与函数体分析 |
| **5. 枚举与类级常量结构损伤（4 facets + 对应 `type.argument`）** | `EnumDeclaration` 持有 `"enum.body"` / `"declaration.name"` 或任一 `EnumMember` 持有 `"enum.value"` / `"declaration.name"`（或值含错误节点）；类级 `VariableDeclaration(CONST)` 在声明自身或**直接持有的非空 `declaration.type()` 叶节点 `TypeRef`** 上持有 `{"declaration.name", "constant.type", "constant.value", "type.argument"}` 非豁免恢复或错误初值 | 在 `FrontendClassSkeletonBuilder` 依据 `parseRecoveriesByOwner`（同步直接查询非空 `declaration.type()` 叶节点 `TypeRef` 上的 `"type.argument"`）原子撤回枚举发布（或写入 `rejectedClassConstants` 名称遮罩）并标入 `skippedSubtreeRoots()`；若当前活跃 `DiagnosticManager` 尚无覆盖阻塞错误则补发单条骨架错误，并将匹配到的全部声明/类型恢复项一并 `claimParseRecovery` |
| **6. 类级属性声明损伤（4 facets + 对应 `type.argument`）** | 类体直接成员 `VariableDeclaration(VAR)`：名称空白、含受损节点、或在声明自身及**直接持有的非空 `declaration.type()` 叶节点 `TypeRef`** 上持有 `{"declaration.name", "variable.type", "variable.initializer", "variable.property", "type.argument"}` 非豁免恢复记录 | 在 `FrontendClassSkeletonBuilder` 中对 `buildPrepassNameViews`、**`collectAncestorMemberNames`** 与 `fillClassMembers` 统一复用同一成员准入谓词（同步直接查询非空 `declaration.type()` 叶节点 `TypeRef` 上的 `"type.argument"`）：标入 `skippedSubtreeRoots()`、不向 `LirClassDef` 注册属性；活跃快照无覆盖错误时补发单条骨架错误并将匹配到的全部声明/类型恢复项一并 `claimParseRecovery` |
| **7. 分支级恢复边界（4 facets，归属分支节点时）** | `ElifClause` 在 `"elif.condition"` 上持有非豁免/非纯冒号恢复（或条件含受损节点）；`MatchSection` 在 `{"match.pattern", "match.guard", "match.section", "match.dictionary_pattern"}` 上持有非豁免/非纯冒号恢复（或含空白名 `PatternBindingExpression` / 受损节点） | 仅将该 **`ElifClause` 或 `MatchSection`** 标入 `skippedSubtreeRoots()`（保留外层 `IfStatement`/`MatchStatement` 及兄弟分支）；同步在 `FrontendStatementResolver.resolveElifClause`/`resolveMatchSection`、`FrontendMatchSupport.buildPlan(matchStatement, skippedSubtreeRoots)`、`FrontendVariableAnalyzer`（`handleMatchStatement` **及 `LambdaCaptureSourceScanner` 捕获扫描**）、`FrontendTypeCheckAnalyzer.handleMatchStatement` 与 `FrontendCompileCheckAnalyzer` 中跳过已剪枝分支（编译门对无覆盖快照补发单条 `reportCompileBlock`） |
| **8. 语句级与局部表达式槽位损伤（其余 16 facets + 宿主级 `match.section`/`match.dictionary_pattern`）** | 套件内节点在 `{"declaration.name", "variable.type", "variable.initializer", "variable.property", "constant.type", "constant.value", "for.iterator", "for.iterable", "if.condition", "while.condition", "return.value", "expression", "assert.arguments", "assert.condition", "assert.message", "match.value", "match.section"(归属无缩进体的空 MatchStatement), "match.dictionary_pattern"(归属 MatchStatement/DictionaryExpression), "dictionary.entry", "type.argument"(归属局部声明/ForStatement/CastExpression/TypeTestExpression/RecoveredInfixExpression)}` 上持有非豁免/非纯冒号恢复记录 | 在 `FrontendErrorSubtreeAnalyzer` 将最小外层 `Statement`（若位于参数默认值内则为 `parameter.defaultValue()`）标入 `skippedSubtreeRoots()` |
| **9. 参数默认值岛损伤（1 facet）** | `Parameter` 在 `"parameter.default"` 上持有非豁免恢复记录（如 `func f(x = (1):` 或 `func f(x=):`） | 仅将非空 `parameter.defaultValue()` 标入 `skippedSubtreeRoots()`；`FrontendParameterDefaultMetadataOwner:315` 回收 `_default_` 元数据；`FrontendCompileCheckAnalyzer.walkAcceptedParameterDefaultRoots` 在 `expressionTypes.containsKey` **之前**检查已跳过默认值，并同时核对所属 `Parameter` 的 `"parameter.default"` 恢复项区间与 `defaultRoot` 子树，对无覆盖快照补发单条 `reportCompileBlock` |
| **10. 注解损伤与恢复投影（2 facets）** | `AnnotationStatement` 名称空白、含受损参数表达式、持有 `"annotation.arguments"` 或 `"annotation.target"` 非豁免恢复记录，或来自 `VariableDeclaration.recoveryAnnotations()` | 在 `FrontendClassSkeletonBuilder` 的 **`applyScriptToolAnnotation`（拦截 `@tool(` 或 `@tool(1)\n@tool` 重复受损 `@tool` 污染 `setTool(true)`）**与 **`applyPropertyAnnotations`** 两处统一过滤受损注解并将对应 `AnnotationStatement` 标入 `skippedSubtreeRoots()`；`FrontendAnnotationUsageAnalyzer` 对活跃 `DiagnosticManager` 已覆盖的受损源注解跳过次生位置/参数报错，若活跃 `DiagnosticManager` 无覆盖错误则对每个受损源注解补发唯一一条 `sema.annotation_usage` 错误 |
#### RC-3C：按 AST 结构形态驱动的裸 Lambda 语句双节点跳过与编译/降级序号严格同构

- `0.7.2` 将套件内的 `func(): pass`、`func inner(): pass`、`func _init(): pass` 及分组透传后的 `(func(): pass)` 统一解析为 `ExpressionStatement(LambdaExpression)` 并发出 `parse.lambda.bare_statement`（`RecoveryLink(owner = ExpressionStatement, facet = "expression")`），而无恢复记录的手工 AST 同样可能直接构造 `ExpressionStatement(LambdaExpression)`。
- **按 AST 形状无条件双标记，恢复记录仅控制诊断去重/保底**：在 `FrontendErrorSubtreeAnalyzer` 遍历可执行套件语句时，**直接按 `statement instanceof ExpressionStatement exprStmt && exprStmt.expression() instanceof LambdaExpression bareLambda` 判定（不以存在 `parse.lambda.bare_statement` 恢复记录为前提）**，无条件将该 `ExpressionStatement` 与直接子 `LambdaExpression` 一并标入 `skippedSubtreeRoots()`：
  1. `FrontendScopeAnalyzer` 自动跳过两者，不建 `CallableScope` / `BlockScope`；
  2. `FrontendInterfacePhase` 在语句遍历与 `handleLambdaExpression` 处遵守 `skippedSubtreeRoots` 短路，绝不将源码或手工构造的裸语句 Lambda 记入 `callableOwners`；
  3. `FrontendLambdaIdentityAnalyzer.Walker.walkNode` 与 **`FrontendLoweringFunctionPreparationPass.collectLambdaContexts`（`:385`，维持前序遍历严格同构不变量）** 在相同前序入口检查 `analysisData.skippedSubtreeRoots().containsKey(node)` 短路返回，确保被跳过的裸 Lambda（无论来自源码还是无恢复记录手工 AST）**绝不占用序号、绝不破坏后继合法兄弟 Lambda 的重绑定表对齐**；
  4. **单条诊断闭环定位于 `FrontendSuiteResolver.resolveSuite:148` 的跳过分支（覆盖公开 `analyze`、`analyzeForCompile` 与手工 AST）**：由于 `FrontendSuiteResolver.resolveSuite`（`:148-150`）在调用 `statementResolver.resolveStatement(...)` **之前**就会对 `skippedSubtreeRoots` 中的语句执行 `continue`，裸语句 Lambda 的唯一诊断去重/保底点直接放在 `FrontendSuiteResolver.resolveSuite` 的该早退守卫内（不在 `FrontendStatementResolver` 重复放置）：当被跳过的 `statement` 满足 `statement instanceof ExpressionStatement exprStmt && exprStmt.expression() instanceof LambdaExpression bareLambda` 时，先查询 `exprStmt` 的 `parse.lambda.bare_statement` 恢复项及 `bareLambda.range()` / `exprStmt.range()` 在当前活跃快照中的阻塞覆盖——已覆盖则仅登记 `claimParseRecovery` 后 `continue`；未覆盖（含无恢复记录手工 `ExpressionStatement(LambdaExpression)`，或以新鲜空 `DiagnosticManager` 调用公开 `analyze` / `analyzeForCompile`）则在 `bareLambda.range()` 发射唯一 1 条 `sema.unsupported_binding_subtree` 错误（若存在 `parse.lambda.bare_statement` 恢复项则同步 `claimParseRecovery(recovery, emitted)`，使后续 `ensureUncoveredParseDiagnosticsReported` 与编译门已跳过语句守卫均静默跳过）后 `continue`；
  5. 同时完整保留 `FrontendInterfacePhase` / `FrontendSuiteResolver` 对语句位置 `FunctionDeclaration` / `ConstructorDeclaration` 的手工 AST 防御门。

#### RC-3D：空名/null 名声明与手工 AST 边界防御

| 输入样例 | `0.7.2` 真实 AST 形态 | 当前未防护后果 | 精确修复点与目标行为 |
|---|---|---|---|
| `class:\n\tpass`（真实缺名）与超深嵌套占位 `class Deep:`（`MAX_NESTING_DEPTH`） | 真实缺名：`ClassDeclaration(name = null, ...)` + 自身 `"declaration.name"` 上的 `parse.declaration.missing_name`（`GdScriptParser:4499, 4613`）；<br>超深嵌套占位：`GdScriptParser:3623, 4484-4488` 在打开 `"declaration.name"` 之前返回 `ClassDeclaration(null, null, ...)`，并将 `parse.nesting.depth_exceeded` 归属给外层 `"class.body"`（或独立单元恢复列表） | `FrontendClassSkeletonBuilder:571-572, 665` 与 `FrontendSnapshotCompletionService:798` 触发 NPE；`discoverInnerClassHeaders:1733-1752` 无条件发 `"missing a class name"` `sema.class_skeleton`，既对 `class:` 重复报错，又把超深嵌套的有名字 `class Deep:` 误报为缺名类 | 统一用 `StringUtil.trimToNull(classDeclaration.name())` 判空；`discoverInnerClassHeaders`（传入 `unit` 与 `analysisData`）始终拒绝两类 `null` 名节点并记入 `rejectedSubtreeRoots` -> `skippedSubtreeRoots()`、剔除成员名视图，但**严格区分超深嵌套占位与真实缺名类**：① 若该节点无自身 `"declaration.name"` 恢复项，且所属外层类/单元存在 `parse.nesting.depth_exceeded`（`DiagnosticCodes.NESTING_DEPTH_EXCEEDED`）恢复记录，则判定为深度超限占位——**绝不发射误导性的缺名 `sema.class_skeleton`，也不抢占该深度恢复项**，统一由 `parse.nesting.depth_exceeded` 独占诊断（含新鲜空管理器下由 `ensureUncoveredParseDiagnosticsReported` 原样恢复深度超限错误）；② 否则作为真实缺名类，按自身 `"declaration.name"` 恢复项核验活跃快照覆盖，命中则 `claimParseRecovery` 不重报，未命中（手工无名内部类或空管理器下的 `class:`）则发射唯一 1 条缺名 `sema.class_skeleton` 并登记 `claimParseRecovery` |
| `for in arr:\n\tpass` | `ForStatement(iterator = "", ...)` + `parse.for.missing_iterator` | `FrontendForIterationPlan:45-51` 抛 `IllegalArgumentException` → `INTERNAL_FAILED` | `FrontendErrorSubtreeAnalyzer` 对空白 `iterator` 标入 `skippedSubtreeRoots()`，并在 `FrontendInterfacePhase.recordIteratorDeclaration` 与 `FrontendVariableAnalyzer.bindForIterator` 增加非空白防御 |
| 类级/局部 `var = 1`、`func (): pass`、顶层 `signal ()` 及手工空白名 `SignalStatement` | `var`/`func` 解析产 `name = ""`；`signal ()` 在 `GdScriptParser:8517-8523` 返回 `null` 不入语句列表但其缺名 `ERROR` 完整保留于 `unit.parseRecoveries()`（空白名 `SignalStatement` 仅见于手工 AST） | 空名声明污染骨架/局部槽位；`signal ()` 在新鲜空 `DiagnosticManager` 下若无全单元恢复兜底会漏拦 | `FrontendClassSkeletonBuilder` 统一成员准入谓词与 `FrontendErrorSubtreeAnalyzer` 对空白名声明标入 `skippedSubtreeRoots()` 并跳过注册（活跃快照无覆盖错误时补发单条骨架错误并 `claimParseRecovery`）；`signal ()` 在新鲜管理器下由双入口 `ensureUncoveredParseDiagnosticsReported` 扫描 `unit.parseRecoveries()` 精确阻断 |
| 手工构造局部 `const A`（`value == null`） | 源码解析产 `ErrorExpression`；手工 AST 可能传入 `value == null` | 若绕过前置校验直接构造 `FrontendLocalConstLookupContext` 会抛 NPE | **无需新增生产改动**：唯一生产调用点 `FrontendBodyOwnerProcedures:469-482` 已前置拦截 `initializer == null`、发布 `Evaluation.Rejected` 并发出 `sema.const_resolution` 错误（切勿在 `FrontendVariableAnalyzer` 提前写 `constantFact`，否则会令 `:466` 提前返回漏报错误）；仅在 Phase 5 补充手工 `value == null` 局部 `const` 回归测试锁定该单点归属 |

---

### 2.4 成因簇 RC-4：Parser 诊断与下游 Sema / Compile Gate 的单归属去重闭环

> **核心设计准则**：`GdScriptParserService` 不做任何解析诊断预删除；下游专责报告点统一通过 `findActiveCoveringDiagnostic(recovery, analysisData, activeSnapshot, sourcePath)` 核验该恢复项在当前活跃 `DiagnosticManager` 快照中的真实覆盖——若已存在同源阻塞 `ERROR`（无论是原始 `parse.*` 还是前序 Sema 阶段刚发射并登记的 `sema.*`），则抑制重复报错并登记 `claimParseRecovery(recovery, activeDiag)`；若活跃快照未覆盖（新鲜空 `DiagnosticManager` 或手工 AST），则发射唯一 1 条专责 Sema 错误并调用 `claimParseRecovery(recovery, emittedDiag)`。双入口收尾 `ensureUncoveredParseDiagnosticsReported` 同样实时核验 `claimedParseRecoveries()` 中的覆盖诊断是否仍留在当前传入的 `DiagnosticManager` 快照内，从而既杜绝语义已报错后的二次补发，也杜绝将已有 `analysisData` 配上新空管理器传给编译门时的静默漏报。

| 子场景 | 源码解析主诊断（`0.7.2` Parser） | 下游 Sema / Compile 去重与状态保护细则 | 新鲜 `DiagnosticManager` / 手工 AST 保底 |
|---|---|---|---|
| **RC-4A 循环外 `break` / `continue`** | `parse.syntax.unexpected_token` `"Cannot use \"break\"/\"continue\" outside of a loop."`（`owner = BreakStatement \| ContinueStatement`, `facet = "statement.control"`） | `FrontendLoopControlFlowAnalyzer` 通过 `findActiveCoveringDiagnostic` 检查 `stmt` 的 `"statement.control"` 恢复项在当前活跃快照中的覆盖：命中则 `claimParseRecovery(recovery, activeDiag)` 并跳过重复发射；未命中则发射 `sema.loop_control_flow` 并调用 `claimParseRecovery(recovery, emittedDiag)` | 新鲜空 `DiagnosticManager`（无论 `analyze`、`analyzeForCompile` 还是单独编译门调用）或手工无恢复 AST 均仅产出唯一 1 条阻断错误 |
| **RC-4B 构造器 `_init` / `_static_init` 带值 `return`** | `parse.syntax.unexpected_token` `"Constructor cannot return a value."`（`owner = ReturnStatement`, `facet = "statement.control"`，range 锚定 `return` 关键字） | `FrontendTypeCheckAnalyzer.visitReturnStatement` 将 `ConstructorDeclaration`、`func _init` 以及 **`func _static_init`（即便未写 `-> void`、骨架返回槽位为 `Variant`）** 统一纳入禁止带值返回校验；无论该 `"statement.control"` 恢复项是命中活跃快照去重还是触发整句范围 `sema.type_check` 回退，均调用 `claimParseRecovery(recovery, coveringDiag)`（若后续以全新空管理器单独调编译门，因旧覆盖诊断不在新快照中，`ensureUncoveredParseDiagnosticsReported` 自动在 `return` 范围补回 1 条阻断错误） | 普通函数 `func f() -> void: return 1`、手工 AST 以及用新鲜空 `DiagnosticManager` 调用 `analyze` / `analyzeForCompile` 的 `_init` / 无箭头 `_static_init` 带值返回均仅产出唯一 1 条 `sema.type_check`（单独空管理器调编译门亦至少保留 1 条阻断错误） |
| **RC-4C `super` / 缺名属性链状态保护与跨阶段单锚点传播**（合法 `super.method()` / `super.get_target().hp = 1` / `super.get_target()[0] = 1`；缺名 `v.` / `super.` / `self. = 2`；非法 `super.payload`、`super.payload.hp`、`super.payload[0]`、`obj.take(super.payload)`、`super.payload + (1 + "a")`、`[super.payload, 1 + "a"]`、裸 `super`、`return super`、`super[0]`、`take(super)`、`func f(x = super):`） | `parse.super.missing_call`（锚定属性标识符如 `payload`） / `parse.super.missing_access`（锚定裸 `super`） / `parse.super.missing_name` & `parse.attribute.missing_name`（锚定点后 token） | **① 读写双入口共用链头接收者登记，严保合法 `super` 读写链**：在 `FrontendBodyOwnerProcedures` 抽取 `registerAttributeChainHeadIfNeeded(attributeExpression.base())`，在**普通读取入口 `resolveAttributeExpressionType:2731` 与赋值左值定型入口 `finalizeAttributeAssignmentTargetExpressionTypes:2638` 的最前端（任何 base 求值或 finalized 缓存查询之前）**将 `SUPER` 链头标识符记入 `superChainHeadExpressions`，确保 `super.method()`、`super.get_target().hp = 1`、`super.get_target()[0] = 1`、`super.` 与 `super.payload` 的 `super` 链头始终发布 `RESOLVED(owningClass)` 且绝不误触编译门；仅对既非裸调用 `callee` 又非链头 `base` 的**真正值位置 `SUPER` 标识符**（当 `resolveSuperReceiver` 为 `RESOLVED` 时，保留静态上下文 `sema.binding` 与属性初值 `sema.unsupported_binding_subtree` 不变），发布 `FrontendExpressionType.failed("'super' must be followed by a method call: ...")` 并登记 `recordPropagatedFailureOrigin(superExpr, superExpr, recovery)`：活跃快照已有 `parse.super.missing_access` 时置 `rootOwnsExpressionDiagnostics = false` 并 `claimParseRecovery`，否则发射唯一 1 条 `sema.expression_resolution`（若有恢复项亦 `claimParseRecovery`）；**在参数默认值岛 `func f(x = super):` 中，`FrontendParameterDefaultMetadataOwner.analyzeIsland:358-367` 在 `reclaimDefaultMetadata(island)` 回收 `_default_` 之后、发射 `sema.parameter_default` 之前同步核验岛内是否已存在匹配的解析阻塞诊断（覆盖原管理器下 `errorCount == errorsBefore` 但已有 `parse.super.missing_access` 的场景）或 `errorsAfter > errorsBefore`（覆盖新管理器下刚发 `sema.expression_resolution` 的场景），两条路径均绝不叠加 `sema.parameter_default`**；<br>**② 归约期前置溯源登记（解耦前序 `runChainBinding` 访问顺序）与外层属性/下标/调用步骤消音**：注意 `FrontendBodyOwnerProcedures.runChainBinding`（`:286`）通过前序 `forEachExpression`（`:2046`）先对 `return super.payload.hp` 的外层链或 `obj.take(super.payload)` 的外层调用链执行 `reduceAttributeExpression` + `publishReduction`，而 `FrontendChainReductionFacade.reduce`（`:128`）递归归约内层 `super.payload` 时并不触发内层 `publishReduction`；因此**严禁等到内层 `publishReduction` 才写溯源表**，必须在 **`BodyExpressionResolver.reduceAttributeExpression` 与表达式定型阶段（任何 `publishReduction` / `reportMemberTrace` / `reportCallTrace` 执行之前）递归完成溯源登记**——当归约 `attributeExpression` 时先递归确保其 `base()` 的 `FrontendPropagatedFailureOrigin` 已写入 `analysisData.propagatedFailureOrigins()`（`super.payload` 绑定 `(payloadStep, missingCallRecovery)`，`v.` / `super.` / `self. = 2` 绑定 `(missingStep, missingNameRecovery)`，值位置裸 `super` 在定型时即绑定 `(superExpr, missingAccessRecovery)`），随即在同一归约返回前将因上游该源头失败的外层属性/下标/调用步骤（`return super.payload.hp` 的外层 `.hp` `AttributePropertyStep`、`super.payload.hp[0]` 的 `AttributeSubscriptStep`、`super.payload.call()` 与 `obj.take(super.payload)` 中首个未解析实参来自该源头的 `AttributeCallStep`）及外层 `AttributeExpression` 同步写入 `recordPropagatedFailureOrigin(outerNode, origin.primaryAnchor(), origin.originRecovery())`；随后外层 `publishReduction` 首次运行时即可在 `reportMemberTrace` / `reportCallTrace` 中识别 `primaryAnchor != step` 并抑制外层回声（**完整保留 `FAILED` 侧表事实**），待前序遍历随后访问到内层 `super.payload` 时再由唯一主锚点 `payloadStep` 按活跃快照核验 `parse.super.missing_call` 去重或发射唯一 1 条 `sema.member_resolution` 并 `claimParseRecovery`；同时配合 Batch 2A/2B 在 `finalizeWindow == true` 下继续解析全部独立右操作数、下标、实参与后续容器元素；<br>**③ 编译门跨表对齐**：`FrontendCompileCheckAnalyzer` 支持 `MissingAttributeStep` 锚点并在四张表扫描中统一依据 `propagatedFailureOrigins` 核验 `originRecovery` 活跃覆盖与 `primaryAnchor` 让渡去重 | 原管理器或新鲜空 `DiagnosticManager` / 手工 AST 下，无论调用 `analyze` 还是 `analyzeForCompile`：合法 `super.get_target().hp = 1` 零错误；`v.` / `super.` / `self. = 2` 零 `IllegalStateException`、保留接收者类型且仅 1 条错误；`func f(x = super):` 回收 `_default_` 且仅 1 条错误（原管理器 `parse.super.missing_access`、空管理器 `sema.expression_resolution`）；`super.payload`、`return super.payload.hp`、`super.payload[0]`、`obj.take(super.payload)` 均仅在 `payload` 产出唯一 1 条错误；`super.payload + (1 + "a")` 与 `[super.payload, 1 + "a"]` 精确产出两处独立错误且无外层回声 |
| **RC-4D 函数参数默认值顺序与变长参数默认值**（`func f(a = 1, b):`、`func f(...rest = [2]):`） | `parse.signature.mandatory_after_optional`、`parse.signature.rest_with_default` | 在 `FrontendParameterDefaultMetadataOwner.validateParameterOrder:212-251` 中：**先无条件判定顺序/变长默认值违规并将 `parameter` 加入 `violatingParameters`**（杜绝 `...rest` 或顺序违规参数残留 `_default_` 元数据），随后匹配所属可调用体 `"function.signature"` 桶中落在该参数区间内的具体 `SIGNATURE_MANDATORY_AFTER_OPTIONAL` / `SIGNATURE_REST_WITH_DEFAULT` 恢复项：若活跃快照已覆盖则仅 `claimParseRecovery(recovery, activeDiag)` 不重报；若未覆盖则发射 `sema.invalid_parameter_default_order` 并调用 `claimParseRecovery(recovery, emittedDiag)`（同桶中其他未接管恢复项——如被丢弃的重复参数——仍由双入口 `ensureUncoveredParseDiagnosticsReported` 阻断） | 新鲜空 `DiagnosticManager`（含 `analyze` 与 `analyzeForCompile`）、手工 AST 及跨文件测试均仅产出唯一 1 条阻断错误，绝不在 `]` 处二次叠加 |
| **RC-4E 空枚举与语法受损枚举/类常量** | 空枚举 `enum Empty {}` / `enum {}` 产 `0` 条解析诊断；`enum Broken { A` 产 `MISSING_CLOSER_ENUM` | 空枚举无恢复项且 `members.isEmpty()`，由 `FrontendClassSkeletonBuilder:701` 发出唯一 `sema.enum_declaration`；含 `enum.body` / `enum.value` 恢复项的受损枚举（及受损类级 `const`）一律按 `parseRecoveriesByOwner` 撤回发布/遮罩名称，并在去重或补发骨架错误时对关联恢复项调用 `claimParseRecovery` | 新鲜空 `DiagnosticManager` 下对受损枚举/类常量仅产出唯一 1 条骨架错误，绝不误发布半截成员 `A = 0` |
---

### 2.5 成因簇 RC-5：纯 Java 8-Kind 补全路由、跳过门控分流与同行空套件作用域锚定

- **修复文件**：`CompletionContextKind.java`、`CompletionCandidateKind.java`、`FrontendSnapshotCompletionService.java`（进程内分析 API 独立闭合，无额外 JSON-RPC 序列化或外部 switch 消费方受影响）。
- **关键技术细则**：
  1. **切换纯 Java 无状态入口并前置拦截 `parseFailed` 单元**：
     - 将 `FrontendSnapshotCompletionService:10-11, 64, 89` 的 `GdParserFacade.withDefaultLanguage()` 与 `infra.treesitter.CompletionContext` 替换为 `private static final GdScriptParserFacade COMPLETION_FACADE = new GdScriptParserFacade();` 与 `frontend.gdscript.CompletionContext`；`mapKind`（`:808-816`）扩展为完整 8 分支穷尽映射，严格只消费 `(kind, replaceableRange, receiverRange)` 纯值记录，绝不混用跨代 AST 节点身份；
     - **在调用 `COMPLETION_FACADE.parseCompletionContext(...)` 之前最先检查 `if (view.parseFailed())`**，直接返回 `new CompletionLookupResult(CompletionContextKind.UNKNOWN, unitIndex.queryRangeAt(byteOffset, byteOffset), List.of())`，杜绝曾触发 `parse.internal` 运行期异常的源文本在二次补全解析时重抛未捕获异常而违反补全服务“永不抛异常”契约。
  2. **非光标节点上下文与语义光标上下文的跳过子树门控精确分流**：
     - 在调用 `:97-102` 的 `locateCursorNode` + `isInsideSkippedSubtree` **之前**统一短路 5 类不依赖常规光标节点定位的上下文：
       - `CALL_ARGUMENT`、`PARAMETER_NAME`（如 `func f(|): pass`、`func f(x: Array[Inner, |): pass`、`signal s(a, |)`）、`UNKNOWN` → 直接返回 `List.of()`；
       - `EXPECTED_KEYWORD`（中缀 `not` 后期待 `"in"`，如 `var ok = (x not |)`、`var ok = x not |`、`x is Foo not |`、`x not \\\n|`）→ 直接返回 `List.of(new CompletionCandidate("in", CompletionCandidateKind.KEYWORD, null, null))`；
       - `SUITE_START` → 直接委托 `suiteStartCandidates(snapshot, unitIndex, view.source(), byteOffset)`（内部对经冒号验证的真实宿主执行 `isInsideSkippedSubtree` 校验，避免被外层光标半开区间边界或受损兄弟节点误拦）；
     - 仅 `MEMBER_ACCESS`、`IDENTIFIER`、`TYPE_POSITION` 执行 `locateCursorNode` + `isInsideSkippedSubtree` 门控（且 `TYPE_POSITION` 候选继续严格只含 `CompletionCandidateKind.TYPE`，不混入 `KEYWORD`）。
  3. **`SUITE_START` 词法冒号精确定位、宿主归属验证、可执行 Lambda 边界与 `colonStartByte` 可见性枢轴**：
     - 在 `0.7.2`（`CompletionTokenStream:404-413`）中，`SUITE_START` 精确出现在函数、构造器 `_init` 或 `LambdaExpression` 头部 `:` 同一逻辑行的空体空隙内（含跨反斜杠续行、空行与 `#` 注释行延续的空隙，如 `func f(seed: int):|`、`func f(seed: int): |`、`func f(seed: int): \\\n# trivia\n\t|`、`func f(x = 1]:|`、方法体内 `var cb = func(seed: int):|` 与 `var d = {"f": func(seed: int):|}`；普通未转义换行缩进的 `func f():\n\t|` 在 `0.7.2` 为 `UNKNOWN`）；
     - `suiteStartCandidates` 执行以下 4 步严密判定：
       1. **基于 `GdTokenizer` 的冒号精确定位与双态同一逻辑行空隙复核**：调用 `COMPLETION_FACADE.tokenize(source)` 获取同源词法流（天然复用 `GdTokenizer` 对字符串字面量内 `#`、CRLF 与多字节 UTF-8 偏移的处理），忽略 `EOF` 与顶层布局 token（`NEWLINE`、`INDENT`、`DEDENT`），取满足 `token.endByte() <= byteOffset` 的最后一个显著 token `colonToken`；由于公开独立分词 `tokenize(source)` 在未闭合 `(`/`[`/`{` 括号栈内会抑制 `NEWLINE`/`INDENT`/`DEDENT`（`GdScriptParserFacade:59-64`）且 `GdTokenizer.skipWhitespace:1032-1047` 对行尾 `#` 注释会连同换行一并消费，除校验 `colonToken != null && colonToken.type() == GdTokenType.COLON` 外，还对 UTF-8 字节区间 `[colonToken.endByte(), byteOffset)` 执行显式 `inContinuation` 双态 `isSameLogicalLineGap` 校验——初始 `inContinuation = false`：**当 `!inContinuation` 时，仅允许 `' '`、`'\t'` 以及紧跟 `"\n"` 或 `"\r\n"`（结束位置 `<= byteOffset`）的续行反斜杠 `'\\'`（置 `inContinuation = true`），凡遇到 `'#'` 行尾注释、`'\r'`、`'\n'` 或其他字节立即返回 `false`**（杜绝 `var cb = func(seed: int): # note\n\tvar x:|` 或 `var cb = (func(seed: int): # note\n\t\t|` 借用行尾注释穿透换行）；**仅当已处于 `inContinuation == true` 续行态时**，对齐 `GdTokenizer:658-661, 950-983` 允许行首 `' '`/`'\t'`、纯空白换行（`"\n"`/`"\r\n"`）、以 `'\n'` 结束且结束位置 `<= byteOffset` 的 `#` 整行注释（未在 `<= byteOffset` 前遇到 `'\n'` 说明光标落在注释内，立即返回 `false`）及链式 `'\\'` 续行，其余任何字节返回 `false`，扫描精确抵达 `byteOffset` 返回 `true`；不满足则返回 `List.of()`；
       2. **半开区间起点查找与宿主冒号归属验证（拦截丢弃重名参数内层 Lambda 错配）**：以 **`colonToken.startByte()`**（而非半开区间上界 `colonToken.endByte()`，因拥有冒号头部的可调用体 `range().endByte() >= colonToken.endByte() == colonToken.startByte() + 1`）调用 `unitIndex.nodeAt(colonToken.startByte())` 并沿 `parentOf` 上溯到最近的可调用体候选（`FunctionDeclaration` / `ConstructorDeclaration` / `LambdaExpression`）；随即强制验证该 `colonToken` 确实直接引入该候选宿主的 `body()`——要求 `callableBody.range().startByte() >= colonToken.endByte()`、该宿主全部已保留 `Parameter` 与非空 `returnType` 满足 `range().endByte() <= colonToken.startByte()`，且同源词法流在 `[colonToken.endByte(), callableBody.range().startByte())` 半开区间内**不存在任何其他非布局、非 `EOF` token**（由此将 `func outer(kept, kept = func(inner):| pass): pass`、`func outer(kept, kept = func(inner):|):` 与 `func outer(kept, kept = func(inner):|` 中因重名参数被解析器丢弃而落到外层 `outer` 的伪命中 100% 拦截并返回 `List.of()`）；
       3. **跳过子树与已发布 `lambdaPlans()` 准入门控**：若候选宿主（或其任一祖先，如 `var cb = (1 + func(seed: int):|`）位于 `skippedSubtreeRoots()`，返回 `List.of()`；若宿主为 `LambdaExpression`，直接校验 **`snapshot.analysisData().lambdaPlans().containsKey(lambdaHost)`**（`FrontendSuiteResolver.fillAndPublishLambdaPlan` 仅对经 `FrontendInterfacePhase` 与 `FrontendVariableAnalyzer.bindLambdaInventory` 完整录制并绑定形参的可执行域 Lambda 发布计划）——由此一举将类级属性初值（顶层 `var cb = func(seed: int):|`）、参数默认值（`func outer(ok = func(inner):|):`）以及**块内局部 `const` 初值（`func outer():\n\tconst CB = {"f": func(seed: int):|}`，`FrontendInterfacePhase:363-367` 明确不遍历局部 `const` 初值）**等未发布自身参数清单的 Lambda 100% 排除并返回 `List.of()`，绝不误把外层作用域名称与关键字冒充为缺参 Lambda 的补全结果；
       4. **`colonToken.startByte()` 声明顺序枢轴与关键字合并**：取 `scopesByAst().get(callableBody)`（回退 `scopesByAst().get(callableHost)`），以 **`colonToken.startByte()`**（而非 `byteOffset`）作为 `FrontendVisibleValueEnumerator.enumerateVisibleValues(scope, colonToken.startByte())` 的 `useSiteByteOffset`（解决函数末尾 `var cb = func(seed: int):|` 处 `cb` 的 `declaration.range().endByte() == byteOffset` 导致正在初始化的局部变量 `cb` 自身被提前补出的问题，同时 `CompletionLookupResult.replaceableRange()` 仍保持真实光标处的零宽区间），再复用 `blockedValueNamesHere` 遮罩、`collectClassMethods`、`collectGlobalNamespace`，并以 `"K:" + kw` 键追加顶层语句起始关键字（`pass`、`return`、`var`、`const`、`if`、`for`、`while`、`match`、`assert`，`CompletionCandidateKind.KEYWORD`）。
  4. **未命名内部类空安全过滤**：`collectDirectInnerClasses`（`:797-800`）改用 `var innerName = StringUtil.trimToNull(innerClass.name()); if (innerName != null) { ... }`，彻底消除 `class:\n\tpass` 与超深嵌套占位 `ClassDeclaration(name = null)` 在 `TYPE_POSITION` 补全时的 NPE 及 `"null"` 伪候选。

---

### 2.6 成因簇 RC-6：锁定 `0.6.0` tree-sitter 旧怪癖的单测全集迁移矩阵

| 序号 | 测试文件（相对于 `src/test/java/gd/script/gdcc/`） | 受影响断言点与旧怪癖成因 | `0.7.2` 精确迁移细则 |
|---|---|---|---|
| 1 | `frontend/parse/GdScriptParserServiceDiagnosticManagerTest.java` | `:48,55` 锁 `"parse.lowering"` 与 `"CST structural issue:"`；`:88-121` 锁 `UnknownStatement("constructor_definition")`；`:126,148-151` 调用双参 tree-sitter 构造器并用 `TSLanguage` 反射 | **前置在 Phase 1 同步迁移**（消除全仓唯一的双参旧构造器引用以保障 `testClasses` 编译）：改用包级函数式故障注入构造器验证 `parse.internal`、`parseFailed == true` 与空 `parseRecoveries`；注入无 code 诊断验证 `"parse.lowering"` 回退；真实源码解析验证精确 `DiagnosticCodes.*` |
| 2 | `frontend/parse/FrontendCastParseBehaviorTest.java` | `:29-44` 锁错误优先级 `a + b as float`；`:117-132` 锁 `"parse.lowering"` + `assertTrue(true)` | 断言 Godot 4 正确优先级 `(a + b) as float`；截断 `value as` 断言 `RecoveredInfixExpression` + `MISSING_TYPE_CAST`，删除空洞 `assertTrue(true)` |
| 3 | `frontend/parse/FrontendMatchParseBehaviorTest.java` & `frontend/lowering/cfg/FrontendCfgGraphBuilderMatchTest.java` | `FrontendMatchParseBehaviorTest:259-283` 锁 `{"a", "b"}` 为空字典 + WARNING | 迁移为合法 Key-Only 字典模式（2 个 `DictEntry`、`value() == null`、`0` 诊断）；在 `FrontendCfgGraphBuilderMatchTest` 新增闭合混合模式 `{"a", "b": var y}`（验证 `"a"` 命中连向 `"b"`、缺失走假分支、且仅 `"b"` 发出元素读取与绑定）、**经 `EvaluationPolicy.matchConstant()` + `ConstantValueItem` 折叠键的开放模式 `{1 + 2, ..}` 与 `{null: _, &"ok": _, ^'Node/Child': _, Side.SIDE_LEFT + 1: _, Vector2.AXIS_X + 1: _, (&"a" if true else &"b"): _, -9223372036854775808: _, ..}`**（验证直接发射 `ConstantValueItem` 物化折叠常量喂 `MatchHasKeyItem`、不生成运行期算术/成员加载指令、Key-Only 条目不发 `MatchElementFetchItem`），以及执行体 `var minimum = -9223372036854775808`（保留首选变量结果槽位 ID）与 `return -9223372036854775808` 生成 `IntConstantItem(Long.MIN_VALUE)` |
| 4 | `frontend/parse/FrontendConstParseBehaviorTest.java` | `:107-144` 锁 `static const` 与缺初值 `const X` 产 `ErrorStatement` | 对齐 `0.7.2`：`static const` 报 `"Expected \"func\" or \"var\" after \"static\"."`；`const X` 产 `VariableDeclaration(CONST, value = ErrorExpression)` + `SLOT_CONSTANT_VALUE`；新增跨 `\` 续行 `const C : \\\n = 1` 推导测试 |
| 5 | `frontend/parse/FrontendEnumParseBehaviorTest.java` & `frontend/sema/FrontendEnumSkeletonTest.java` | 锁空枚举 `enum State {}` / `enum {}` 产幽灵成员 + `parse.lowering`；`FrontendEnumSkeletonTest:401-430` 锁 `enum { C_STRING = "x" }` / `enum { C_FLOAT = 1.5 }` 产 2 条解析错误、0 条骨架错误（`0.7.2` 保留非整数初值表达式且零解析错误，诊断所有权回归骨架常量求值） | 空枚举解析断言 0 成员、`0` 解析诊断，骨架断言唯一 `sema.enum_declaration`；将 `FrontendEnumSkeletonTest:401-430` 迁移为保留初值表达式、`0` 条 `parse.*`、每个非整数值各 1 条 `sema.enum_declaration` 错误且 `GOOD = 9` 与 `hp: int` 照常发布；另经公开入口 `FrontendSemanticAnalyzer.analyze`（确保 `parseRecoveriesByOwner` 完成初始化）新增 `enum Broken { = 1 }`（`parse.declaration.missing_name`）单独锁定解析器拥有错误的枚举跳过与去重 |
| 6 | `frontend/parse/FrontendContainerLiteralParseBehaviorTest.java` & `FrontendConditionalParseBehaviorTest.java` | 锁 `"parse.lowering"` 与 `"CST structural issue:"`；`FrontendContainerLiteralParseBehaviorTest:74-84, 160-168` 将表达式位置的 `return [1, 2, ..]` 与 `return {"x": 1, ..}` 当作合法 `openEnded` 字面量（`0.7.2` 仅允许模式内使用 `..`，值位置分别发出 `SLOT_ARRAY_ELEMENT` 与 `SLOT_DICTIONARY_KEY`） | 更新恢复断言为精确 `DiagnosticCodes.*` 与非空 range；将值位置 `[1, 2, ..]` / `{"x": 1, ..}` 迁移为负向解析诊断断言（`openEnded == false`），合法 `openEnded == true` 由 `FrontendMatchParseBehaviorTest` 的模式夹具覆盖 |
| 7 | `frontend/sema/FrontendBareLambdaStatementTest.java` | 源码解析断言 `FunctionDeclaration("<anonymous>")` + `sema.unsupported_binding_subtree`；`:388` `suiteEntryGuardRejectsHandBuiltNestedOwner` 依赖源码解析产出语句位置 `FunctionDeclaration` | 源码解析断言 `ExpressionStatement(LambdaExpression)` + 单条 `parse.lambda.bare_statement`（含 `analyzeForCompile` 零 `sema.compile_check`、新鲜 `DiagnosticManager` 单条兜底阻断）、双节点跳过、后续合法 Lambda 序号与降级准备上下文严格对齐；新增 `(func(): pass)` 测试；将 `:388` 改为直接手工构造嵌套 `FunctionDeclaration` / `ConstructorDeclaration` AST 以继续锁定语句位置声明防御门 |
| 8 | `frontend/sema/FrontendErrorRecoveryIntegrationTest.java` & `frontend/sema/analyzer/FrontendParameterDefaultMetadataOwnerTest.java` | `:142,187,210` 锁旧恢复节点；`:261` 与 `OwnerTest:361,386` 源码解析参数顺序断言 `sema.invalid_parameter_default_order` | 源码解析 `func ping(a = 1, b):` 与 `...rest = [2]` 断言单条 `parse.signature.*` 且 `b`/`rest` 的 `defaultValueFunc == null`、`a` 元数据保留；同时补充手工 AST 用例专门锁定 `sema.invalid_parameter_default_order` 保底与跨文件 `sourcePath` 隔离 |
| 9 | `frontend/sema/analyzer/FrontendLoopControlFlowAnalyzerTest.java` | `:32,60` 源码解析循环外 `break`/`continue` 断言 `sema.loop_control_flow` | 源码解析断言单条 `parse.syntax.unexpected_token`（含参数默认值 Lambda 内 `break` 不漏报）且兄弟函数存活；补充手工 AST 用例锁定 `FrontendLoopControlFlowAnalyzer` 的 `sema.loop_control_flow` 保底逻辑 |
| 10 | `frontend/sema/analyzer/FrontendSuperCallSemanticsTest.java` | `:182,209,421,451,477` 非调用 `super` 断言 `sema.member_resolution` / `sema.compile_check` | 源码解析断言单条 `parse.super.missing_call` / `parse.super.missing_access` 且 `resolvedMember.status() == FAILED`；补充手工 AST 用例锁定 `sema.member_resolution` / `sema.compile_check` 保底 |
| 11 | `api/analysis/CompletionServiceTest.java` | ① `:327` 将函数末尾 `var dropped = v.` 当作空候选反例（`0.7.2` 已保留 `v.` 接收者事实）；<br>② `:204, 646` `cursorInsideSkippedErrorSubtreeReturnsEmpty` 将光标放在 `var x = true if  else false` 的声明名 `x` 上断言 `IDENTIFIER`（`0.7.2` `CompletionTokenStream.isBindingName` 将 `var` 后的绑定名归类为 `UNKNOWN`） | ① `:327` 升级为末尾 `v.` 正向成员补全断言，另增未知接收者 `unknown_recv.` 锁定无事实空候选；<br>② `:204, 646` 改为 `var x = ok if  else false` 并将光标置于跳过初值内的 `ok`（`offset(SKIP_SOURCE, "ok if", 0)`）验证 `IDENTIFIER` + `isInsideSkippedSubtree`；<br>③ 新增未命名内部类 `class:`（`TYPE_POSITION` 零异常且不含 `"null"`）、`SUITE_START`（覆盖 `func f(seed: int): |`、受损签名 `func f(x = 1]:|`、含非 ASCII 前缀与 LF/CRLF 续行注释 `func f(seed: int): \\\n# trivia\n\t|`、方法体内 `var before = 1\n\tvar cb = func(seed: int):|` 与 `var d = {"f": func(seed: int):|}`——断言含 `seed`/`before`/`KEYWORD("pass"/"return")` 且**不含自身变量 `cb`**，并覆盖普通换行 `func f():\n\t|`、行尾注释换行 `func f(): # note\n\t|` 与未闭合括号含行尾注释换行 `var cb = (func(seed: int): # note\n\t\t|` `UNKNOWN` 对照、丢弃重名参数 `func outer(kept, kept = func(inner):| pass): pass` 空候选、参数默认值 `func outer(ok = func(inner):|):` / 类级属性初值 `var cb = func(seed: int):|` / **块内局部 `const` 初值 `const CB = {"f": func(seed: int):|}`** 空候选、以及跳过外层语句 `var cb = (1 + func(seed: int):|` 空候选）、`PARAMETER_NAME`（`func f(|): pass`、`func f(x: Array[Inner, |): pass`、`signal s(a, |)` 空候选）、`EXPECTED_KEYWORD`（同时覆盖 `var ok = x not |` 与光标节点明确落在跳过子树内的 `var ok = (x not |)` 均返回 `KEYWORD("in")`） |
| 12 | `FrontendClassSkeletonTest`、`FrontendBodyOwnerProceduresChainBindingTest`、`FrontendTypeCheckAnalyzerTest`、`FrontendErrorSubtreeAnalyzerTest`、`AnalysisRunnerRecoveryTest`、`ApiAnalyzeTest`、`ApiCompileDiagnosticsTest`、`api/analysis/SnapshotQueryEdgeTest` | 字面量 `"parse.lowering"` / `"CST structural issue"`；`FrontendClassSkeletonTest:751, 774-786` 直接在空 `FrontendAnalysisData.bootstrap()` 上调 `classSkeletonBuilder.build(...)` 并要求 `var nested_bag: Array[Array[int]]` 按 `Variant` 发布属性（`0.7.2` 在 `"type.argument"` 报嵌套集合解析错误，且 `parseRecoveriesByOwner` 由 `FrontendSemanticAnalyzer.analyzeShared` 在 builder 前填充）；`FrontendTypeCheckAnalyzerTest:1231,2315` 强制零解析诊断解析 `func _init(): return 1`；`SnapshotQueryEdgeTest:273` 未覆盖 `parseFailed` 补全 | 更新精确 `DiagnosticCodes.*`；保留 `FrontendClassSkeletonTest:738-790` 直接锁定 6 处未知类型名回退 `Variant`，将 `var nested_bag: Array[Array[int]]`（及 `class:`、`class Deep:` 等源码恢复用例）通过公开入口 **`FrontendSemanticAnalyzer.analyze`** 验证 `nested_bag` 未注册、解析错误唯一且健康兄弟属性照常发布（`FrontendDeclaredTypeSupportTest` 手工 `TypeRef("Array[Array[int]]")` 继续锁定 Sema 保底）；`FrontendTypeCheckAnalyzerTest:1231` 改为 `func rejects_void_value() -> void: return 1` 并专设 `_init` / `_static_init` 去重与保底测试；在 `SnapshotQueryEdgeTest:273` 补充 `parseFailed` 单元补全不触发重解析、稳定返回 `(UNKNOWN, 零宽光标区间, List.of())`；删除无断言探针 `api/TmpDiagDump3Test.java` |
| 13 | `frontend/sema/analyzer/FrontendAnnotationUsageAnalyzerTest.java` & `frontend/sema/FrontendClassSkeletonAnnotationTest.java` | 源码级内层类/成员/尾随 `@tool`、带参 `@tool(1)`、重复 `@tool`、函数内 `@onready var local`、`@onready const` 及坏转义 `@export_file("bad\qescape")` 在 `0.7.2` 已由词法/语法器发出 `parse.annotation.*` / `parse.syntax.unexpected_token` / `parse.lexical.error`，`FrontendClassSkeletonAnnotationTest:335, 402` 断言零诊断、`FrontendAnnotationUsageAnalyzerTest` 断言发 `sema.annotation_usage` | 源码路径断言解析器主诊断且 `FrontendAnnotationUsageAnalyzer` 零重复报错，并**严格按前序是否存在合法顶层零参 `@tool` 区分 `isTool` 元数据**：无合法顶层零参 `@tool` 时（内层类/成员/尾随 `@tool`、单独 `@tool(1)`）断言 `isTool == false`；**前序已有合法顶层 `@tool`、后跟受损重复项时**（如 `@tool\n@tool(1)\nclass_name MixedTool\nextends Node`，两解析错误同码同区间锚在第二条注解，经公开 `FrontendSemanticAnalyzer.analyze` 过滤第二条受损注解后**保持 `isTool == true`**，且从原管理器 `A` 切到空管理器 `B` 调编译门时两条不同消息的解析错误均完整重放）；保留合法位置 `@onready static var`、`extends RefCounted` `@onready`、同属性重复 `@onready`、`@export static var` 及导出类型不兼容继续走纯 `sema.annotation_usage`；同时补充新鲜空 `DiagnosticManager` / 手工 AST 用例专门锁定 `FrontendAnnotationUsageAnalyzer` 的单条 `sema.annotation_usage` 保底 |
| 14 | `frontend/sema/FrontendVariableAnalyzerTest.java` & `frontend/lowering/cfg/FrontendCfgGraphBuilderTest.java` | `FrontendVariableAnalyzerTest:1281-1312` 用强制零解析诊断 helper 解析 `func ping(value: int, value):`（`0.7.2` 发 `parse.signature.duplicate_parameter` 并丢弃第二个参数）；`FrontendCfgGraphBuilderTest:137-159, 4690-4715` 用强制零解析诊断 `parseModule` 解析循环外 `break`/`continue` | 保持健康源码 helper 的零解析诊断严格断言：`FrontendVariableAnalyzerTest` 源码用例断言唯一 `parse.signature.duplicate_parameter` 与首个 `int` 参数绑定保留，另用手工双同名 `Parameter` AST 锁定 `sema.variable_binding` 保底；`FrontendCfgGraphBuilderTest` 先解析健康空函数再向 `buildExecutableBody` 传入挂载了 `BlockScope` 的手工 `BreakStatement` / `ContinueStatement` `Block`，继续锁定 `"loop frame"` 快速失败守卫 |
| 15 | `frontend/sema/analyzer/support/FrontendExpressionSemanticSupportTest.java`、`frontend/sema/analyzer/FrontendBodyOwnerProceduresExprTypeTest.java` & `frontend/sema/FrontendAnalysisInspectionToolTest.java` | ① `self.make_cb()()` / `helper.bind(1)()` 在 `0.7.2` 发 `parse.call.invalid_callee`（归属外层 `ExpressionStatement` `"expression"`，触发语句跳过）；<br>② `FrontendExpressionSemanticSupportTest:2727, 2999-3000` 源码 `value as void` 产 `RecoveredInfixExpression`、`is/as Array[Array[int]]` 在 `"type.argument"` 发 `parse.syntax.unexpected_token` 并跳过局部声明 | ① 源码用例断言 `parse.call.invalid_callee`、语句跳过且零次生 `sema.*`；另基于已解析接收者手工构造无恢复记录 `CallExpression` 锁定 `"Direct invocation of callable values"` `UNSUPPORTED` 路由与 `FrontendAnalysisInspectionTool` 的 `CALL_DERIVED` 报告输出；<br>② `FrontendExpressionSemanticSupportTest` 源码路径断言 4 个合法 `CastExpression` 与 3 个合法 `TypeTestExpression`，专设源码恢复用例验证 `as void`（`RecoveredInfixExpression`）与 `is/as Array[Array[int]]`（跳过局部声明、零次生错误），保留 `:2673, 2954` 手工 `TypeRef` 用例锁定 Sema 自身拒绝分支，并补充 `-9223372036854775808` 正向定型与裸 `9223372036854775808` / `+9223372036854775808`（`analyze` 与 `analyzeForCompile` 下均严格 1 条错误且 range 不含 `+`） / `0xFFFFFFFFFFFFFFFF` 超界 `FAILED` 定型测试 |
| 16 | `util/StringUtilTest.java`、`frontend/sema/FrontendConstSkeletonTest.java` & `frontend/sema/analyzer/support/FrontendExportAnnotationSupportTest.java` | `StringUtilTest:306` `assertMalformedLexeme("&'name'")` 与 `:323-334` 锁死单引号/三引号 `StringName`、`NodePath` 且 `:438-441` 精确断言 `"Invalid GDScript node path lexeme: "` 前缀；`FrontendConstSkeletonTest:544-552` 无 `default` 穷尽 switch `GdConstantValue`；`FrontendExportAnnotationSupportTest` 未覆盖 `@export_range` 最小整数 | 将 `StringUtilTest:306` 迁移为 `&'name'`、`&'a\'b'`、`&"""b"""`、`&'''b'''` 正向解码断言（保留 `:274` `&"Node_2D"` 与 `:304-307` `&hello`、`&"`、`plain` 并新增 `&'a' + 'b'` 尾部残留负向断言），在 `:316-334` 新增 `^'Node/Child'`、`^'a\'b'`、`^"""a/b"""`、`^'''a/b'''` 正向解码断言（完整保留 `^"a/b"`、`^"a\"b"`、`^"\u0041"`、`^""` 正向及 `"a/b"`、`^a/b`、`^"`、`^"unterminated`、`&"name"`、`plain`、`""` 加上新增 `^'a' + 'b'` 的 `"Invalid GDScript node path lexeme: "` 精确消息断言），并执行 Phase 1B 的物理 CR/CRLF 正反例（包括无前缀普通字符串），新增 `isGdLongMinMagnitudeLexeme` 正反测试；在 `FrontendConstSkeletonTest:550` 将 `case GdConstantValue.BuiltinValue _` 替换为 `default -> fail(...)` 以兼容密封扩展；在 `FrontendExportAnnotationSupportTest` 新增 `@export_range(-9223372036854775808, 0)` 渲染 `"-9223372036854775808,0"` 正向断言与裸 `9223372036854775808` 拒绝断言 |

---

## 3. 分步骤实施计划与验收细则（严格遵守每批 ≤ 5 文件）

### Phase 0：依赖升级授权与编译探针（1 个文件，实施前需获用户显式授权）
- **涉及文件（1 个）**：
  1. `build.gradle.kts`（`:63` 由 `0.6.0` 升至 `0.7.2`）
- **阶段验收**：执行 `./gradlew classes --no-daemon --info --console=plain`，确认仅报 `FrontendExpressionSemanticSupport.java` 的 `RecoveredInfixExpression` 穷尽性错误。

### Phase 1：纯 Java 解析入口、全量解析恢复采集冻结、`StringUtil` 词法解码与双入口收尾基础设施（分 2 批，每批 ≤ 5 文件）
- **Batch 1A（4 个生产文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/parse/FrontendParseRecovery.java`（新增：含 `message` 与可空成对 `(owner, facet)`，同时承载有宿主恢复项与 `recovery() == null` 独立解析错误，绝不伪造 AST `owner`；提供基于当前快照验证的 `findActiveCoveringDiagnostic` 与全单元收尾 `ensureUncoveredParseDiagnosticsReported` 辅助）
  2. `src/main/java/gd/script/gdcc/frontend/parse/FrontendSourceUnit.java`（5 组件 record + 3/4 参兼容构造 + `parseFailed` 空列表校验）
  3. `src/main/java/gd/script/gdcc/frontend/parse/GdScriptParserService.java`（`GdScriptParserFacade` + 包级函数式故障注入构造器 + 100% 诊断透传 + 全量 `AstDiagnostic -> FrontendParseRecovery` 提取）
  4. `src/main/java/gd/script/gdcc/frontend/sema/FrontendAnalysisData.java`（新增并在 `freeze()` 中封闭 `sourceUnits()` / `effectiveSourceUnits()`、`parseRecoveriesByOwner()`、`claimedParseRecoveries()` / `claimParseRecovery(recovery, coveringDiagnostic)` 与 `propagatedFailureOrigins()` / `recordPropagatedFailureOrigin`）
- **Batch 1B（5 个文件：入口侧表填充 + 普通 `analyze` 收尾 + `StringUtil` 词法辅助 + 前置编译兼容单测迁移）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendSemanticAnalyzer.java`（在 `analyzeShared` 的 `bootstrap()` 后、`classSkeletonBuilder.build(...)` 前调用 `updateSourceUnits(module.units())` 并以 `List.copyOf(bucket)` 填充 `parseRecoveriesByOwner()`；在 `analyzeShared` 返回前调用 `ensureUncoveredParseDiagnosticsReported(analysisData, diagnosticManager)` 并刷新 `updateDiagnostics`，无需跑编译门即保证普通 `analyze` 对无宿主恢复项与 `parseFailed` 单元零漏报）
  2. `src/main/java/gd/script/gdcc/util/StringUtil.java`（参数化 `decodeStringBody` 异常工厂保留 `"Invalid GDScript string lexeme: "` / `"Invalid GDScript node path lexeme: "` 精确消息契约，沿 `GdTokenizer.string()` 转义规则区分非 raw 的反斜杠加 CRLF 与加孤立 CR（两者均跨过 CR 后一码点，原载荷不变），跳过转义闭合符后校验首个未转义单/三引号闭合于末尾，统一支持 `'`/`"` 单行与 `'''`/`"""` 三引号 `&`/`^` 字面量；新增 `isGdLongMinMagnitudeLexeme` 与 `isGdLongMinUnary` 共用 `2^63` 幅值判定辅助）
  3. `src/test/java/gd/script/gdcc/frontend/parse/GdScriptParserServiceDiagnosticManagerTest.java`（前置消除双参 tree-sitter 构造器调用，验证代码透传、无宿主与有宿主恢复采集、空白回退 `"parse.lowering"`、`parse.internal` 注入与桶不可变契约）
  4. `src/test/java/gd/script/gdcc/util/StringUtilTest.java`（同步迁移 `&'name'`、单/三引号 `StringName`/`NodePath`、`&'a' + 'b'`/`^'a' + 'b'` 尾部残留拒绝及 `isGdLongMinMagnitudeLexeme` 正反边界；令 `P` 分别为空、`&`、`^`，以下标记代表实际控制字符：`P'a\〈CR〉'b'` 解为码点 `[97,92,39,98]`，`P'a\〈CR〉〈LF〉b'` 解为 `ab`；`P'a\〈CR〉'` 与 `P'''a\〈CR〉'''` 均缺有效闭合符，`P'a' + 'b'` 则是有效闭合后有残留。三类负例精确断言对应异常前缀加完整输入；另保留 raw、普通转义与合法三引号对照）
  5. `src/test/java/gd/script/gdcc/frontend/sema/FrontendConstSkeletonTest.java`（前置将 `:544-552` `assertScalarConst` 末尾 `case GdConstantValue.BuiltinValue _` 替换为 `default -> fail("Expected scalar constant value for " + name + " but got " + value.type().getTypeName())`，消除 Batch 2C 扩展 `GdConstantValue` permits 时的 `compileTestJava` 穷尽性阻断）
- **阶段验收**：合入 Batch 2A 消除唯一主代码编译阻断后，运行 `script/run-gradle-targeted-tests.sh --tests GdScriptParserServiceDiagnosticManagerTest,StringUtilTest` 100% 通过。

#### Phase 1 实施状态

- **实施进度**：Batch 1A 四项与 Batch 1B 五项均已实现，唯一主代码编译阻断已由用户授权提前正式修复。新增授权的八进制夹具迁移已通过整组验收与增量双审。Phase 1 已交付，其余阶段不在本次范围内。
  - Batch 1A #1 `FrontendParseRecovery` 已实现六字段 record、`owner`/`facet` 同空约束、按活跃原始或已登记 `ERROR` 五字段完整匹配，基于单次快照增量补报且不改 claim；失败单元按文件复用既有 `parse.internal` 原文。
  - Batch 1A #2 `FrontendSourceUnit` 已实现五组件 record、`List.copyOf` 防御性复制、拒绝 `parseFailed` 携带非空恢复列表，并保留 3/4 参构造。
  - Batch 1A #3 `GdScriptParserService` 已切换纯 Java facade 并提供包级函数注入，保留诊断顺序、级别、消息、range 和 owner 身份；仅 null/空白 code 回退。异常产生单条 `parse.internal`，恢复列表为空。
  - Batch 1A #4 `FrontendAnalysisData` 区分未发布与显式空 `sourceUnits`，支持手工骨架回退；新增 `diagnosticsOrNull` 而保留严格读取入口。恢复及传播侧表按身份索引并冻结，claim 视图只读，冻结后禁止写入。
  - Batch 1B #1 `FrontendSemanticAnalyzer` 在 bootstrap 后、构建骨架前发布完整源单元，按 AST 身份分桶并保序，每桶防御性复制，不为独立诊断伪造宿主；在循环控制校验后、最终快照前补齐解析错误。
  - Batch 1B #2 `StringUtil` 已统一普通、raw、`&`、`^` 单/三引号的边界扫描，要求首个有效闭合恰在词素末尾；非 raw 的反斜杠-CR 跨过后一码点，原正文仍交既有解码器，结构与载荷异常分开。`$`/`%` 行为不变；已新增精确 $2^{63}$ 幅值及直接整数一元负号判定。
  - Batch 1B #3 `GdScriptParserServiceDiagnosticManagerTest` 已迁移到纯 Java 入口，共 10 个定向测试方法；实施者用实际 `0.7.2` JAR 的 JShell 确认了 4 个真实源码输入，不等同于运行 GDCC 测试。
  - Batch 1B #4 `StringUtilTest` 已覆盖四种进制、数值边界和 AST 形状，覆盖 CR/CRLF、单/三引号、提前闭合、正文异常以及普通、`&`、`^` 分支和 raw 对照；保留 `$`/`%` 既有测试。
  - Batch 1B #5 `FrontendConstSkeletonTest` 保留四个标量分支的断言，其余变体均由 `default -> fail(...)` 拒绝，消息含常量名与类型。
  - **正式提前修复**：`FrontendExpressionSemanticSupport` 显式将 `RecoveredInfixExpression` 定型为根所有的 `UNSUPPORTED`，不解析其 operand；`FrontendExpressionSemanticSupportTest` 用真实截断 cast 锁定此行为。其余 Batch 2A 内容仍未实施。
  - **审阅修订**：解析诊断测试只预置有宿主的注解错误，不要求它们必然重放；展示诊断不再要求对象身份，保留完整值及顺序断言。整数词素按进制校验 ASCII 数字与分隔符，signed/unsigned 两入口都拒绝进制前缀后的符号、非 ASCII 数字与超出进制的数字，并保留合法的 $2^{63}$ 幅值边界。
- **已运行的基线验证（2026-11-23）**：干净工作树 `69e8f44e` 已锁定 `com.github.SuperIceCN:gdparser:0.7.2`。运行 `script/run-gradle-targeted-tests.sh --tests GdScriptParserServiceDiagnosticManagerTest,StringUtilTest`，退出码 `1`；`:compileJava` 唯一错误为 `FrontendExpressionSemanticSupport.java:1041` 的密封 `Expression` switch 未覆盖 `RecoveredInfixExpression`（Batch 2A）。未进入测试编译或执行，无测试断言结果。
- **已运行的实现检查**：Batch 1A #1 新文件空白检查无诊断，1A #2–#4、1B #1–#5 的 `git diff --check` 通过。
- **已运行的项目目录验收（2026-11-23）**：直接在 `/home/superice/projects/gdcc` 运行 `script/run-gradle-targeted-tests.sh --tests GdScriptParserServiceDiagnosticManagerTest,StringUtilTest`，退出码 `1`。首个且唯一的编译错误与基线一致：`:compileJava` 在 `FrontendExpressionSemanticSupport.java:1041` 因密封 `Expression` switch 未覆盖 `RecoveredInfixExpression` 而失败。未进入 `compileTestJava`、`:test` 或 JUnit，无测试断言结果。已取消隔离验收；临时目录中的未完镜像未用于测试，不纳入交付。
- **已运行的解除阻断后验证（2026-11-23）**：在项目目录重跑原定两类，退出码 `0`，`GdScriptParserServiceDiagnosticManagerTest` 10 项、`StringUtilTest` 38 项全部通过。另运行 `FrontendConstSkeletonTest.scalarConstantsPublishFrozenValuesAndFacts` 与 `FrontendExpressionSemanticSupportTest.resolveRecoveredInfixExpressionRejectsParsedCastWithoutResolvingOperand`，退出码 `0`，两项均通过。两轮均由新生成的 JUnit XML 核实，零失败、错误或跳过。
- **已运行的阶段验收（2026-11-23）**：审阅修订后在项目目录运行 `script/run-gradle-targeted-tests.sh --tests GdScriptParserServiceDiagnosticManagerTest,StringUtilTest,FrontendConstSkeletonTest.scalarConstantsPublishFrozenValuesAndFacts,FrontendExpressionSemanticSupportTest.resolveRecoveredInfixExpressionRejectsParsedCastWithoutResolvingOperand`。wrapper 和新鲜 JUnit XML 校验均退出 `0`；四个目标分别执行 10、39、1、1 项，合计 51 项全通过，零失败、错误或跳过。
- **已运行的专项复核**：单独执行 `GdScriptParserServiceDiagnosticManagerTest.analyzeRestoresMissingErrorsAndFreezesOwnerBucketsWithoutLosingFailedUnits`（真实 `@tool(1)`、`class_name MixedTool` 输入走公开 `analyze`，未出现 NPE）、`StringUtilTest.decodeQuotedLexemesRequiresFirstUnescapedDelimiterAtEnd`（负例用普通字符串中的显式 `\r`）和 `StringUtilTest.decodeQuotedLexemesKeepsCrAndCrlfPayloadsDistinct`。wrapper 和 JUnit XML 校验均退出 `0`，三项全通过。
- **已运行的整数调用方回归（迁移前）**：signed 消费整数 AST 词素；unsigned 用于最小整数幅值或已去掉负号的引擎常量元数据。已运行常量求值、枚举求值、导出注解、容器键、类常量骨架与 LIR 体降级的 9 个既有方法，8 项通过、1 项失败，wrapper 退出 `1`。`FrontendLoweringBodyInsnPassTest.runLowersIntegerLiteralsAcrossRadixesAndSeparators` 在 `parseModule` 的零解析诊断守卫失败，未进入整数解码或 LIR；直接使用 `gdparser-0.7.2.jar` 独立复现旧夹具 `0o17` 的 `parse.lexical.error` 和 `parse.statement.trailing`，同夹具 `0xF0`、`0b101`、`1_000_000` 均无诊断。
- **已通过的独立审阅**：两位独立审阅者均批准已通过 51 项阶段验收的 Phase 1 实现和正式提前修复，共 11 个文件；批准不覆盖后续八进制源码夹具迁移。
- **用户授权的单文件测试迁移**：`FrontendLoweringBodyInsnPassTest` 将旧源码夹具的 `0o17` 替换为等值十进制 `15`，保留精确 LIR 数值断言，并新增 `parserRejectsOctalSourceAndRetainsFollowingDeclaration`，验证 `0o17` 的解析诊断和后续声明恢复。仅修改测试，不取消词素工具的八进制兼容。
- **已运行的最终项目验收（2026-11-23）**：在 GDCC 根目录用以下命令一次运行。wrapper 和 XML 校验均退出 `0`；同次的 9 份新鲜 JUnit XML 共 61 项（主验收 51 项、调用方 9 项、新增负例 1 项，无重叠），零失败、错误或跳过。保存同次 XML 与 SHA-256 清单于 `tmp/gdparser-0.7.2-phase1-xml-lr73zpl1/`，不纳入源码交付。

  ```bash
  targets=(
    GdScriptParserServiceDiagnosticManagerTest
    StringUtilTest
    FrontendConstSkeletonTest.scalarConstantsPublishFrozenValuesAndFacts
    FrontendExpressionSemanticSupportTest.resolveRecoveredInfixExpressionRejectsParsedCastWithoutResolvingOperand
    FrontendConstantEvaluatorTest.evaluatesIntegerLiteralsAndOperators
    FrontendConstantEvaluatorTest.integerArithmeticWrapsAndPreservesLongMinEdge
    FrontendEnumConstantEvaluatorTest.evaluatesIntegerLiteralsAcrossRadixesAndSeparators
    FrontendEnumConstantEvaluatorTest.rejectsNonIntLiteralsAndMalformedLexemes
    FrontendExportAnnotationSupportTest.evaluateEncodesRangeHintStringFromExplicitArgumentsOnly
    FrontendContainerLiteralSemanticSupportTest.dictionaryDuplicateDetectionUsesDecodedStringAndOctalIntegerValues
    FrontendContainerLiteralSemanticSupportTest.unsupportedIntegerLexemeDoesNotCrashAndIsNotReducible
    FrontendLoweringBodyInsnPassTest.runLowersIntegerLiteralsAcrossRadixesAndSeparators
    FrontendConstSkeletonTest.globalsEngineAndLanguageConstantsResolveInInitializers
    FrontendLoweringBodyInsnPassTest.parserRejectsOctalSourceAndRetainsFollowingDeclaration
  )
  script/run-gradle-targeted-tests.sh --tests "$(IFS=,; printf '%s' "${targets[*]}")"
  ```

- **最终独立双审**：两位审阅者均批准增量测试迁移，独立核对留存的 9 份 XML 与 SHA-256 清单，确认 61 项零失败、错误或跳过。
- **已交付**：共享文件 `deliverables/gdcc-gdparser-0.7.2-phase1.zip`（版本 `1`，165,312 字节，SHA-256 `f61e548c96c2c970ce02877e46e9f87d186be6a8305ed1e94fc633800fea9601`）。包含 12 个白名单源码/测试文件，以及 `verification/` 下的同次 9 份 JUnit XML 与 `sha256.json`，均为相对路径。逐成员核对了共享 ZIP 与工作树或留存证据的字节内容；不包含构建配置、临时镜像、用户工作或其他文件。

### Phase 2：新 AST 契约、统一编译期常量求值扩展、`R6.2` 最小整数与 `ConstantValueItem` 降级全链路适配（分 4 批，每批 = 5 文件）
- **Batch 2A（5 个文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExpressionSemanticSupport.java`（`RecoveredInfixExpression` 显式 `unsupported` 分支 + `resolveLiteralExpressionType` 拦截有符号 64 位超界整数字面量返回 `rootOutcome(failed(...))` + `resolveBinaryExpressionType` / `resolveSubscriptExpressionType` / `resolveConditionalExpressionType`（条件稳定后） / `resolveCallArgumentTypes` 在 `finalizeWindow == true` 下继续分析后续独立操作数/实参）
  2. `src/main/java/gd/script/gdcc/frontend/sema/FrontendDeclaredTypeSupport.java`（严格对齐 `GdTokenizer` 续行 `\n`/`\r\n` 与 `#...\n` 规则的 `isInferredTypeRef` + 直接收集宿主与非空叶节点 `TypeRef` 上的 `"type.argument"` 恢复项、跨骨架与变量绑定两阶段保证单一报告者并批量 `claimParseRecovery` 的恢复感知 `resolveTypeOrVariant` 重载）
  3. `src/main/java/gd/script/gdcc/frontend/sema/FrontendMatchSupport.java`（`collectPatternBindingsInto` 对 `entry.value() != null` 判空 + 保留值模式 `isConstantPatternOperand` 并新增专供字典键、仅认 `constantFacts()` 中 `Evaluation.Resolved` 的 `resolvedDictionaryPatternKeyOrNull` / `isConstantDictionaryPatternKey` + 新增 `buildPlan(MatchStatement, FrontendAstSideTable<Boolean> skippedSubtreeRoots)` 过滤已跳过 `MatchSection`）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendStatementResolver.java`（`OwnerProcedures` 新增默认方法 `runMatchDictionaryKeyConstResolution` 并在 `resolveMatchPattern` `case DICTIONARY` 的 `runSupportedRoot(context, entry.key())` 之后调用 + `entry.value() != null` 判空 + `resolveElifClause` 与 `resolveMatchSection` 遵守 `skippedSubtreeRoots` 短路以防 `requireBlockScope` 崩溃）
  5. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendTypeCheckAnalyzer.java`（`visitMatchPattern` 对 `entry.value() != null` 判空 + `isConstantMatchKey` 委托 `FrontendMatchSupport.isConstantDictionaryPatternKey` + `handleMatchStatement` 跳过位于 `skippedSubtreeRoots` 的 `MatchSection` + `visitReturnStatement` 将 `_init` 与无箭头 `_static_init` 统一纳入禁止带值返回校验并调用 `claimParseRecovery`）
- **Batch 2B（5 个文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendContainerLiteralSemanticSupport.java`（`resolveArrayExpressionType` 与 `resolveDictionaryExpressionType` 在 `finalizeWindow == true` 下记住首个元素/键值依赖失败、继续解析其余元素后传播首个失败且不发布容器计划；预览窗口保留即时早退）
  2. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendAssignmentSemanticSupport.java`（`resolveAttributeTarget` 显式将 `MissingAttributeStep` 定型为非根拥有的 `FAILED` 左值目标，配合 `self. = 2` 单条归属）
  3. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendSuiteResolver.java`（在 `resolveSuite:148` 的 `skippedSubtreeRoots` 早退分支内统一承担已跳过裸语句 `ExpressionStatement(LambdaExpression)` 的活跃快照去重与手工 AST / 空管理器单条 `sema.unsupported_binding_subtree` 保底；在 `fillAndPublishLambdaPlan:306` 将 `LambdaExpression` 及其 `"function.return_type"` / `"type.argument"` 恢复记录接入恢复感知的 `FrontendDeclaredTypeSupport.resolveTypeOrVariant` 重载）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendCompileCheckAnalyzer.java`（基于单次入口快照的共享五字段 `HashSet<FrontendDiagnostic>` 精确匹配原始与接管诊断，先按完整 5 字段相等重放排除 `"sema.compile_check"` 与 `"parse.*"` 外的同代上游语义阻塞诊断，再调用不改写语义接管映射的 `ensureUncoveredParseDiagnosticsReported` 统一恢复未覆盖 `"parse.*"` ，并独立按文件恢复 `parseFailed` 的 `"parse.internal"` 后拍摄 `publishedDiagnostics`；`reportCompileBlock` 即使在 `skipPublishedConflictDedup == true` 时也抑制与 `publishedDiagnostics` 完全同值的编译门自身重复错误；显式支持 `MissingAttributeStep` 与 `UnknownAttributeStep` 锚点；语句/分支/属性初值及 `walkAcceptedParameterDefaultRoots` 接入 `skippedSubtreeRoots` 剪枝；`walkExpression` 与 `walkAwaitExpression` 共用受损根守卫；字典模式 `entry.value() != null` 判空；**包含 `scanConstResolutionCompileBlocks` 在内的五张表扫描统一依据 `propagatedFailureOrigins` 核验活跃覆盖与主锚点让渡去重**，同时保持不在 `propagatedFailureOrigins` 中的 `const BAD = [1]` 声明级编译阻断不变）
  5. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExportAnnotationSupport.java`（`evaluateNumberArgument` 负数整数分支复用 `StringUtil.isGdLongMinMagnitudeLexeme` 放行 `-9223372036854775808`）
- **Batch 2C（5 个文件：统一常量求值扩展，同批闭合 `GdConstantValue` 密封穷尽性）**：
  1. `src/main/java/gd/script/gdcc/frontend/constant/GdConstantValue.java`（新增 `NullValue`、`StringNameValue`、`NodePathValue`；**严格保持 `isSupportedConstantType(GdType)` 返回值不变**）
  2. `src/main/java/gd/script/gdcc/frontend/lowering/pass/body/FrontendBodyLoweringSession.java`（在 `materializeConstantValue:1728` 穷尽 switch 补齐 `NullValue -> LiteralNilInsn`、`StringNameValue -> LiteralStringNameInsn`、`NodePathValue -> LiteralNodePathInsn`）
  3. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/EvaluationPolicy.java`（新增 `NULL_LITERAL`、`STRING_NAME_LITERAL`、`NODE_PATH_LITERAL` 能力位与 `EvaluationPolicy.matchConstant()`，保持 `general()` 与 `enumPrePass()` 不变）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendConstantEvaluator.java`（在 `evaluateLiteral` 与 `checkLiteral` 接入受策略能力位控制的 `"null"`、`"string_name"`、`"node_path"`，并将 `:235, 712` 的私有 `isMinValueMagnitudeLexeme:1725` 统一收敛为 `StringUtil.isGdLongMinMagnitudeLexeme`）
  5. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendLocalConstLookupContext.java`（保持原 `VariableDeclaration` 局部 `const` 构造器行为不变，新增 `forMatchDictionaryKey` 静态工厂并在该模式下于 `toOutcome` `case GLOBAL_ENUM` 与 `resolveGlobalOrNamespace` 双路径放开 `ExtensionGlobalEnum -> ResolvedNamespace` 及其 `resolveMember` 查找、以及 `GdType` 内建类枚举成员 `findBuiltinClassEnumValueInHierarchy` 回退）
- **Batch 2D（5 个文件：CFG/LIR 折叠常量物化与最小整数降级，同批闭合 `ValueOpItem` 密封穷尽性）**：
  1. `src/main/java/gd/script/gdcc/frontend/lowering/cfg/item/ConstantValueItem.java`（新增 `ValueOpItem` record，承载已折叠 `GdConstantValue` 与结果槽位 ID，显式实现 `resultValueIdOrNull()` 与 `operandValueIds()`）
  2. `src/main/java/gd/script/gdcc/frontend/lowering/cfg/item/ValueOpItem.java`（密封 `permits` 加入 `ConstantValueItem`）
  3. `src/main/java/gd/script/gdcc/frontend/lowering/FrontendBodyLoweringSupport.java`（`requireProducedValueMaterialization` 登记 `ConstantValueItem -> CfgValueMaterialization(item.value().type(), TEMP_SLOT, null)`）
  4. `src/main/java/gd/script/gdcc/frontend/lowering/pass/body/FrontendSequenceItemInsnLoweringProcessors.java`（注册 `FrontendConstantValueInsnLoweringProcessor` 委托 `session.materializeConstantValue`）
  5. `src/main/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilder.java`（新增通过 `chooseResultValueId` 选取结果槽位的四参 `emitIntConstant` 重载并在 `buildValue` 对 `StringUtil.isGdLongMinUnary` 直接发射 `IntConstantItem(unary, Long.MIN_VALUE, resultValueId)`；`buildMatchDictionaryEntryTest` 对 `valuePattern == null` 将 `has(key)` 真分支直连 `trueTargetId`，并强制要求 `FrontendMatchSupport.resolvedDictionaryPatternKeyOrNull` 非空后直接发射 `ConstantValueItem` 喂 `MatchHasKeyItem`，零 `buildValue` 旁路回退）
- **阶段验收**：
  - `./gradlew classes testClasses --no-daemon --info --console=plain` **主代码与测试代码零错误编译通过**；
  - `script/run-gradle-targeted-tests.sh --tests GdScriptParserServiceDiagnosticManagerTest,StringUtilTest,GdConstantValueTest,FrontendConstantEvaluatorTest,FrontendConstantMaterializationTest,FrontendBodyLoweringSupportTest,FrontendExportAnnotationSupportTest,FrontendContainerLiteralSemanticSupportTest` 全绿（依赖 `FrontendBodyOwnerProcedures.runMatchDictionaryKeyConstResolution` 接线的 `match` 端到端单测在紧随其后的 Phase 3 合入后验收）。

#### Phase 2 实施记录

- **基线与范围**：Phase 1 已随 `8294b3b8` 进入基线。全量诊断透传与恢复采集、活跃管理器覆盖核验及收尾、`StringUtil` 字面量解码与最小整数谓词均已落地；2A #1 中 `RecoveredInfixExpression -> UNSUPPORTED` 的显式分支与直接测试也已在 Phase 1 完成。下表记录 Phase 2 的实施结果；末尾附最终验证证据。
- **已运行的基线（2026-11-23）**：在干净的 `/home/superice/projects/gdcc` 工作树 `8294b3b8` 运行上方阶段验收所列八类定向命令，wrapper 与本轮 XML 核对均退出 `0`，耗时 25 秒。八个测试类按上方顺序执行 10、39、12、44、15、18、7、22 项，共 167 项全通过，零失败、错误或跳过。试前与试后工作树均干净；现有补全类弃用提示不是测试失败。

| 批次 | 文件与任务 | 实施状态 |
|---|---|---|
| 2A #1 | `FrontendExpressionSemanticSupport`：截断中缀显式 `UNSUPPORTED`；超界整数与最终窗口独立子诊断 | 截断中缀分支已在 Phase 1 完成；本阶段已实施有符号超界根失败、最终窗口记录首个失败并检查后续独立项、预览行为不变，已纳入最终定向验收 |
| 2A #2 | `FrontendDeclaredTypeSupport`：推导标记 trivia、恢复感知类型槽归属 | 已实施双入口、严格 tokenizer trivia、同槽恢复组的活跃覆盖与单一报告，已纳入最终定向验收 |
| 2A #3 | `FrontendMatchSupport`：Key-Only 判空、字典键只读已发布常量事实、跳过分支过滤 | 已实施 Key-Only 空值、按身份过滤分支及专用已解析常量入口；既有值模式不变，已纳入最终定向验收 |
| 2A #4 | `FrontendStatementResolver`：字典键 hook、Key-Only 判空、受损分支短路 | 已实施已标记分支短路、常规键解析后触发接收所属 `MatchSection` 的默认空 hook、保留 Key-Only 行为；未接 Phase 3，已纳入最终定向验收 |
| 2A #5 | `FrontendTypeCheckAnalyzer`：字典键事实、受损分支、构造器返回诊断归属 | 已实施仅接受已发布字典键常量、两处跳过入口，以及构造器、`_init` 和无箭头 `_static_init` 的带值返回诊断接管，已纳入最终定向验收 |
| 2B #1 | `FrontendContainerLiteralSemanticSupport`：最终窗口保留首个失败并检查其余元素、键值 | 已实施并格式化，已纳入最终定向验收 |
| 2B #2 | `FrontendAssignmentSemanticSupport`：缺名成员左值定型与已选失败依赖 | 已实施并格式化，已纳入最终定向验收 |
| 2B #3 | `FrontendSuiteResolver`：已跳过裸 Lambda 单条诊断与 Lambda 返回类型恢复 | 已实施活跃诊断覆盖及认领、单条保底和八参返回类型入口；未改 Phase 3 标注生产者，已纳入最终定向验收 |
| 2B #4 | `FrontendCompileCheckAnalyzer`：活跃诊断精确重放与去重、受损子树剪枝、五表主锚点让渡 | 已实施五字段精确重放、去重、剪枝与五表归属处理，已格式化，生产编译通过，已纳入最终定向验收 |
| 2B #5 | `FrontendExportAnnotationSupport`：导出注解中最小整数边界 | 已实施并格式化，已纳入最终定向验收 |
| 2C #1 | `GdConstantValue`：三种新增载荷，不扩大一般常量类型 | 已实施，已纳入最终定向验收 |
| 2C #2 | `FrontendBodyLoweringSession`：三个新增载荷的精确 LIR 指令 | 已实施三个对应分支，已纳入最终定向验收 |
| 2C #3 | `EvaluationPolicy`：匹配键能力，不扩大普通或枚举策略 | 已实施 `matchConstant()` 三项专用能力，`general()` 与 `enumPrePass()` 能力不变，已纳入最终定向验收 |
| 2C #4 | `FrontendConstantEvaluator`：策略门控、特殊字面量解码、共享整数幅值谓词 | 已实施求值与校验共用三种字面量解码及最小值词法，死臂仍校验，`general()` 未放宽，已纳入最终定向验收 |
| 2C #5 | `FrontendLocalConstLookupContext`：匹配键作用域与枚举命名空间隔离 | 已实施匹配键作用域与位置工厂、两路全局枚举解析及受限内建枚举查找；普通 `const` 不变，未接 Phase 3，已纳入最终定向验收 |
| 2D #1 | `ConstantValueItem`：折叠常量、无操作数、结果槽 ID | 已实施，已纳入最终定向验收 |
| 2D #2 | `ValueOpItem`：加入 `ConstantValueItem` 密封许可 | 已实施，最终主代码与测试代码编译通过 |
| 2D #3 | `FrontendBodyLoweringSupport`：以载荷类型建立 `TEMP_SLOT` 物化 | 已实施，已纳入最终定向验收 |
| 2D #4 | `FrontendSequenceItemInsnLoweringProcessors`：注册常量值项处理器并委托 LIR 物化 | 已实施，已纳入最终定向验收 |
| 2D #5 | `FrontendCfgGraphBuilder`：最小整数直接物化并保持首选槽，Key-Only 真边直连，必须有已发布字典键事实 | 已实施，已纳入最终定向验收 |

- **验收方式**：用不依赖后续阶段的正反定向用例覆盖各批合同，再在 GDCC 根目录串行执行 `classes testClasses`、扩展定向回归和原计划八类验收，逐轮核对 XML。以下是验证、双审与最终 IDEA 清理的记录。
- **首轮生产编译（2026-11-23）**：20 个生产文件齐备后，在 GDCC 根目录执行 `./gradlew classes --no-daemon --info --console=plain`，退出 `0`，耗时 18 秒，实际执行 `:compileJava`。无编译错误；仅有 JVM native-access 与既有补全类弃用提示。因测试仍在编辑，本轮未执行 `testClasses` 或定向测试，不计作最终验收。
- **Batch 2A 候验**：`FrontendExpressionSemanticSupportTest` 的 `resolveIntegerLiteralsRejectsSignedOverflowWithoutPublishingType`、`finalizeExpressionTypingVisitsIndependentOperandsAndKeepsFirstFailure`、`finalizeCallArgumentsContinuesWithSelectedFixedParameterTypes`、`resolveRecoveredInfixExpressionRejectsParsedCastWithoutResolvingOperand`；整类 `FrontendDeclaredTypeSupportTest`、`FrontendMatchSupportTest`；`FrontendSuiteResolverTest.statementResolutionVisitsDictionaryKeysAndHealthySiblingBranches`；`FrontendTypeCheckAnalyzerTest` 的 `checksInitializerReturnsWithAndWithoutLiveParserCoverage`、`checksStableDictionaryKeysUsingOnlyResolvedConstantFacts`、`analyzeChecksReturnCompatibilityAgainstPublishedCallableSlotsAndSkipsUnstableReturnValues`。待合并到最终定向集去重。
- **Batch 2B 候验**：`FrontendContainerLiteralSemanticSupportTest`、`FrontendAssignmentSemanticSupportTest`、`FrontendExportAnnotationSupportTest`、`FrontendSuiteResolverRecoveryTest`、`FrontendCompileCheckRecoveryTest`、`FrontendCompileCheckAnalyzerTest` 已就绪，未运行；容器与导出注解两类已包含在八类验收中。
- **首轮完整编译（2026-11-23）**：在 GDCC 根目录执行 `./gradlew classes testClasses --no-daemon --info --console=plain`，退出 `1`，耗时 17 秒。生产 `:compileJava` 为 `UP-TO-DATE`，`:compileTestJava` 的唯一错误是 `FrontendSuiteResolverRecoveryTest.java:152` 无法解析 `FrontendClassSkeletonBuilder`。本轮未运行定向 wrapper，待修复后继续。
- **Batch 2C 候验**：`GdConstantValueTest`、`FrontendConstantEvaluatorTest`、`FrontendConstantMaterializationTest` 与 `FrontendLocalConstLookupContextTest` 均已补齐用例、未运行；前三类已包含在八类验收中，最后一类需额外定向执行。
- **Batch 2D 候验**：`FrontendBodyLoweringSupportTest` 已含在八类验收中；额外执行 `FrontendCfgGraphBuilderMatchTest` 的 `buildsClosedDictionaryPatternWithKeyOnlyGateBeforeBind`、`buildsOpenDictionaryPatternFromFoldedKeyWithoutLoweringKeyAst`、`rejectsMissingOrRejectedFactEvenForLiteralDictionaryPatternKey`，`FrontendCfgGraphBuilderTest.buildExecutableBodyEmitsMinimumIntegerWithoutMaterializingItsMagnitude`，及 `FrontendLoweringBodyInsnPassTest` 的 `runLowersMinimumIntegerLocalAndReturnAsDirectSignedLiterals`、`runLowersPublishedDictionaryKeyFactsIntoLiteralOperandsForHasAndFetch`。这些用例验证 CFG/LIR 消费已发布事实，不代表 Phase 3C 的实际事实生产已接通。
- **首轮合并验证（2026-11-23）**：补足测试中的 `FrontendClassSkeletonBuilder` 导入后，重跑 `./gradlew classes testClasses --no-daemon --info --console=plain`，实际执行 `:compileTestJava`，退出 `0`（18 秒）。随后的去重 wrapper 覆盖上方八类及 A/B/C/D 定向集，共 29 个 selector，21/21 份预期的新鲜 JUnit XML，执行 351 项，345 通过、6 失败，零错误或跳过；wrapper 退出 `1`，XML 数量、方法与零跳过校验退出 `0`。计划八类执行 179 项，全部通过（干净基线 167 项）。合并定向集尚未通过：
  - **A2 类型槽归属**：`FrontendDeclaredTypeSupportTest.recoveredTypeSlotClaimsOwnerAndLeafErrorsOnceAcrossPhases` 在第 128 行断言失败；两次调用后宿主恢复项登记为活跃原始 `parse.syntax.unexpected_token`，测试期望保留统一的 `sema.type_resolution` 接管。诊断列表断言已通过。
  - **A5 构造器返回**：`FrontendTypeCheckAnalyzerTest.checksInitializerReturnsWithAndWithoutLiveParserCoverage` 在第 78 行第二次使用同一分析器分析时抛出 `Enclosing callable scope has no AST declaration`（`FrontendSuiteResolver.java:491`）；首次有解析覆盖的分支已通过前置断言。
  - **B3 增量修复授权**：`cachedScopeToAstIndex` 与 `lambdaNameCountersByOwningClass` 仅属于一次分析，但旧 `FrontendSuiteResolver` 跨公开分析入口保留两者，使同一分析器第二次解析已记录 Lambda 时读到旧作用域索引，且可能继承旧编号。仅在每轮分析入口清除两个缓存，不改算法、API 或 Phase 3 标注；添加同一实例重复分析回归。尚待落地及定向复验。
  - **A2/A5 复验准备**：A2 更新了槽位覆盖断言，分别检查未全覆盖时的一条统一接管、原始诊断全覆盖时的精确归属及无关恢复项不被认领；A5 的构造器返回用例分离分析实例以验证不同管理器场景，并追加同代类型检查重入去重。均包含在现有 29 个 selector 中；同一分析器跨分析回归由 B3 独立覆盖。尚未重跑。
  - **B4 整类回归：旧解析夹具两项失败**。基线中的 `FrontendCompileCheckAnalyzerTest` 未改：`analyzeForCompileKeepsRootOwnedTypeTestTargetFailureOwnedByExpressionResolution` 第 312 行的夹具实际为 `value is null`（第 317 行），原 `gdparser 0.7.2` 独立 probe 已确认 `parse.missing_type.type_test` 与 `parse.statement.trailing`；`analyzeForCompileKeepsDedicatedGuardForResolvedParameterizedGdccConstructorRegression` 第 879 行的旧夹具有公共前导 8 个空格，触发 `Indent`、`class_name`、`extends` 三条 `parse.syntax.unexpected_token`。两者均在零解析诊断检查失败，未验证到编译门行为；留待 Phase 5E 迁移，不从 29 个 selector 中移除整类。
  - **B4 新编译门专项**：`FrontendCompileCheckRecoveryTest` 本轮 8/8 通过，零失败、错误或跳过；不抵消上述旧整类失败。
  - **D 最小整数**：`FrontendCfgGraphBuilderTest.buildExecutableBodyEmitsMinimumIntegerWithoutMaterializingItsMagnitude` 第 109 行看到十进制/十六进制幅值和一元根的 4 条 `sema.expression_resolution`；`FrontendLoweringBodyInsnPassTest.runLowersMinimumIntegerLocalAndReturnAsDirectSignedLiterals` 第 10082 行同因在 `FrontendCfgGraphBuilder.java:4808` 拒绝 `FAILED` 的一元表达式。两项夹具依赖 Phase 3 的最小值预认领；D 的三个字典 CFG 用例及已发布键事实的 LIR 物化均通过。
  - **D 复验准备**：两个最小整数用例在同一代 AST 上只为一元根提供 `int` 定型事实，不为幅值子项发布成功事实，随后走生产 CFG/LIR。这样可验证 Phase 2 的直接常量物化、不访问幅值及首选槽保留，无需提前接入 Phase 3 Sema 预认领。原有两个 selector 不变，待复跑。
- **第二轮完整编译与 29 selector 复验（2026-11-23）**：`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（24 秒），本轮实际执行 `:compileJava` 与 `:compileTestJava`。沿用同一 29 个 selector，不移除旧整类；wrapper 退出 `1`（12 秒）。21/21 份本轮 XML 的测试数按 selector 对应类顺序为 10、39、13、48、17、20、8、24、4、9、16、1、3、3、14、3、8、106、3、1、2，合计 352 项、350 通过、2 失败，零错误和跳过；XML 清单校验退出 `0`。两项失败仅为上文 B4 旧夹具（`value is null` 和 8 空格前导缩进），原因及行号未变，留 Phase 5E。
  - **本阶段复验通过**：A2 槽位归属、A5 构造器返回及 D 的两个最小整数方法均从失败转为通过。新增 `FrontendSuiteResolverRecoveryTest.reusedSemanticAnalyzerRebuildsLambdaScopesAndRestartsNamingForBothPublicEntries` 通过，整类 3/3；`FrontendCompileCheckRecoveryTest` 保持 8/8。无新失败。合并运行中的计划八类为 179/179；单独的原始八类 wrapper 命令将在记录本次 XML 汇总后运行，不复制或备份 XML。
- **计划八类独立验收（2026-11-23）**：先记录完整 29 selector 的同轮 XML 汇总，再于 GDCC 根目录直接执行上方原始八类 wrapper。wrapper 与本轮 XML 校验均退出 `0`（10 秒），8/8 份预期测试报告，179 项全部通过，零失败、错误、跳过或额外报告。未复制产物或 XML。这验证了计划规定的门槛，不把含两项旧夹具失败的扩展命令标为全绿；独立双审与最后一次 IDEA 清理后复核仍待记录。
- **独立审阅 A**：`review-expert-a` 审阅完整 Phase 2 改动后给出 `APPROVE`，未报告阻塞、高、中或低严重度问题。确认五字段诊断重放、常量策略隔离、CFG 消费同代事实及后续阶段的界限。
- **独立审阅 D**：`review-expert-d` 给出 `REQUEST_CHANGES`，提出四项中等严重度问题，尚待逐项核实与复审：
  - **M1（A）**：已复现管理器 A 持有语义诊断 S → 管理器 B 同时持有原始解析诊断 P 与 S → 再用 A 调用编译门时，重入类型检查会把活跃语义接管改写为 P。修复已落盘，保留活跃 S；S 已失效时允许改用活跃 P。合并复验在原 29 selector 上增加 `FrontendTypeCheckAnalyzerTest.initializerReturnKeepsLiveSemanticClaimAcrossTypeCheckAndCompileManagers` 与 `FrontendTypeCheckAnalyzerTest.initializerReturnReplacesInactiveSemanticClaimWithLiveParserError`；原 A5 入口继续执行。
  - **M2（B）**：原 JShell probe 中，同一 owner 的三处构造调用被错误归到两份源码，得到六条诊断。已修正构造器守卫的源码和剪枝边界；新增测试验证被标记跳过的分支不报告、诊断不会跨文件复制，且保留对未被语法剪枝的 rejected default 的专用守卫。现有整类 `FrontendCompileCheckRecoveryTest` 覆盖新增用例，待合并复验。
  - **M3（C，已延期，待用户裁定）**：实测受损构造器返回的逐项快照复制呈二次增长，单独类型检查 4,000 个 `return` 的累计分配为 738 MiB。拟议方案是在公共 `DiagnosticManager` 加入 checkpoint/增量索引，并调整五个生产文件，涉及底层数据结构与诊断可见性契约，不按局部修复处理。本轮不实施，保留该风险待用户决定；M1、M2、M4 先复验并交原审阅者复核。
  - **M4（D）**：已移除整个 CFG 的 `OpaqueExprValueItem` 总数断言。改按原键 `BinaryExpression` 及左右操作数的 AST 身份验证，不再约束两处返回实现；保留折叠载荷、`has`、不取值等断言。原 D selector 已覆盖，待合并复验。
- **审阅修复复验（2026-11-23）**：M3 未改。`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（24 秒），实际执行生产与测试编译。原 29 个 selector 加 M1 两个方法，共 31 个；wrapper 退出 `1`（12 秒），21/21 份本轮 XML、355 执行、353 通过、2 旧夹具失败、0 错误/跳过，XML 校验退出 `0`，无新失败。原计划八类在本轮为 179/179。M1 两种接管行为均通过（`FrontendTypeCheckAnalyzerTest` 5/5）；M2 的 `constructorGuardStaysInItsFileAndSkipsPrunedAncestorsButStillChecksRejectedDefaults` 及旧 default 守卫相关回归通过（`FrontendCompileCheckRecoveryTest` 9/9）；M4 的 `buildsOpenDictionaryPatternFromFoldedKeyWithoutLoweringKeyAst` 通过（字典 CFG 3/3）。仅 B4 的两项 Phase 5E 旧夹具原因为失败，未移除 selector。待原审阅者复核。
- **原审阅者 D 复核**：定向批准 M1、M2、M4，未发现新阻断。M3 仍开放：等待用户决定是否授权仅在 `DiagnosticManager` 内增加窄查询增量索引（不引入公开 checkpoint），或延期处理。当前未实施任何 M3 改动，暂不启动最终 IDEA 清理。
- **M3 用户裁定与实施范围**：用户已授权实施 `DiagnosticManager` 内部窄查询增量索引，不引入公开 checkpoint；原测量和待决记录保留。C 负责 manager/helper 并按原方法复测，A 负责两个调用点，B 负责 suite 调用点。当前正在实施，尚未验证。待全部落盘后，统一执行正式编译和行为测试，再交原审阅者 D 复审。
  - `DiagnosticManager` 已实现两个分别延迟初始化、增量追加的索引，`report`、`reportAll`、`snapshot` 的实现和顺序/重复语义未变；待编译、行为验证与同法复测。
  - `FrontendParseRecovery` 已增加接收 manager 的重载；既有 `Set` 路径与新增实时查询共用相同的五字段匹配及 `ERROR` 接管规则，待行为验证。
  - `FrontendSuiteResolver` 已改为先核验整个恢复组的活跃覆盖，再对两个候选范围取最早写入的阻塞 `ERROR`；补发后直接使用刚发出的诊断，不重新查询。原整类 selector `FrontendSuiteResolverRecoveryTest` 已包含两个新增回归，覆盖诊断范围以及同一与不同 manager，待复验。
  - `FrontendTypeCheckAnalyzer` 和 `FrontendDeclaredTypeSupport` 已移除逐节点诊断快照；至此 M3 五个生产文件均已落盘。新增 `FrontendTypeCheckAnalyzerTest.initializerReturnsKeepDistinctRangesWithMixedDiagnosticCoverage` 待并入定向验证。此时先运行 `classes` 更新性能测量产物，待直接测试完工且 C 的同法复测结束后，再串行运行正式编译和定向 wrapper，避免干扰测量。
  - M3 生产产物更新：GDCC 根目录 `./gradlew classes --no-daemon --info --console=plain` 退出 `0`（17 秒），实际执行 `:compileJava`；仅有既有弃用和 JVM native-access 提示。生产构建完成后停跑 Gradle，供 C 独立测量。测量结束后，先正式 `classes testClasses`，再复跑原八类及扩展 34 个 selector（31 个原 selector 加上上面的类型检查方法和 `DiagnosticManagerTest`、`FrontendParseRecoveryTest` 两类）。
  - **M3 同法性能复测（C，2026-11-23）**：探针退出 `0`。下列 MiB 为分析调用线程的累计分配量，不是峰值内存或 RSS。单独类型检查在 `N=250/500/1000/2000/4000` 个受损 `return` 时，耗时 ms／累计 MiB 分别为 `0.486/0.161`、`0.892/0.321`、`0.703/0.627`、`1.425/1.146`、`2.622/2.291`；旧 `N=4000` 为 `512.397/738.007`。同样的 4,000 项通过公开 `analyze` 时，从 `629.858 ms / 909.408 MiB` 降到 `103.188 ms / 174.089 MiB`，不据此断言整个公开分析流程线性。固定 1,000 个受损返回、附加诊断量为 `0/1000/3000` 时，旧分配 `46.624/92.583/184.502 MiB` 降为 `0.573/0.620/0.712 MiB`。独立类型检查逐样本断言完整诊断列表与顺序（含 padding），并核对接管数量及类别；公开 `analyze` 只核对诊断与接管的类别和数量，未断言顺序。合法对照均为零。五次样本中位数及复现方法见共享文档 `handoffs/gdcc-m3-diagnostic-index-benchmark.md`。
- **M3 正式编译与扩展复验（2026-11-23）**：`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（21 秒），生产 `:compileJava` 已为最新，实际执行 `:compileTestJava`。34 个 selector 的 wrapper 退出 `1`（12 秒），23/23 份本轮 XML、369 执行、367 通过、2 旧夹具失败、0 错误/跳过，XML 清单校验退出 `0`。无新增失败；仍仅 B4 两项 Phase 5E 旧夹具，未移除过滤器。计划八类在合并运行中为 179/179。
  - **M3 行为覆盖**：`DiagnosticManagerTest` 9/9（实时五字段、重复与快照不变、最早双范围、无效批次不污染）；`FrontendParseRecoveryTest` 2/2（manager 隔离、原始诊断优先及拒绝 warning 接管）；`FrontendDeclaredTypeSupportTest` 9/9；`FrontendTypeCheckAnalyzerTest` 6/6（含混合覆盖与独立范围）；`FrontendSuiteResolverRecoveryTest` 5/5（含两个新增的范围与同/跨 manager 场景）。记录完成后再独立运行原八类，不复制或备份 XML。
- **M3 后计划八类独立复验（2026-11-23）**：保存扩展集的统计与失败明细后，直接执行上方原始八类 wrapper。wrapper 与本次 XML 校验均退出 `0`（10 秒），8/8 份本轮 XML、179/179 通过、0 失败/错误/跳过，无额外报告。未备份产物；原 D 对 M3 的独立复审和最终 IDEA 清理仍待完成。
- **原审阅者 D 第二次定向复审**：给出 `APPROVE`，确认 M1–M4 全部关闭，未发现新增阻断。认可 manager 的增量窄查询、恢复诊断的顺序与同法性能证据。
- **独立审阅 A 最终交叉复核**：对最终增量给出 `APPROVE`，未发现新问题。至此两位独立审阅者均最终批准，M1–M4 全部关闭。仍保留 Phase 5E 的两项旧夹具失败和 Phase 3C 接线边界，不将其视为本次审阅遗留项。
- **最后一次 IDEA 清理与终验**：各实施代理按 A → B → C → D 串行检查 42 个不同 Java 文件，避免 IDE 并发超时；四批完成后再正式编译与定向终验。
  - **A 批 IDEA 清理**：10/10 文件检查成功；改动区内提示 5 → 2，范围内 3 项全部清零。保留的两项是跨类同形诊断认领循环的重复代码提示，不在本次四类清理范围内。三文件小改，未改变行为或触及范围外代码。交接 B 串行检查。
  - **B 批 IDEA 清理**：10/10 文件前后复检成功，7 个待格式化文件均完成。改动区范围内提示 1 → 0（测试 lambda 参数名）；保留新测试中的 13 条测试 NPE 提示和范围外既有提示。交接 C 串行检查。
  - **C 批 IDEA 清理**：13/13 文件扫描成功；4 个测试文件重排成功且没有差异。未改代码。保留 1 条新弱建议，因为将整个既有 `if`/`instanceof` 链转为 `switch` 会超出改动行；另有 10 项确认是基线提示。交接 D 串行检查。
  - **D 批 IDEA 清理**：9/9 文件检查成功；4 个测试文件重排成功且无额外改动。改动区没有准入项；保留 4 条测试 NPE 或有意传 `null` 的提示，两行范围外缩进不改。A → B → C → D 已串行完成，共 42 个不同 Java 文件（10 + 10 + 13 + 9）。
- **最终编译（2026-11-23）**：IDEA 清理结束后，在原 GDCC 工作树执行 `./gradlew classes testClasses --no-daemon --info --console=plain`，退出 `0`（19 秒），`compileJava`、`compileTestJava` 均实际执行，无编译错误。既有弃用及 JVM native-access 提示仍在。
- **最终扩展回归（2026-11-23）**：按前述 34 个 selector 运行定向 wrapper，退出 `1`（12 秒）。在下一轮前核对 23/23 份本轮生成的 JUnit XML、定向方法与新增回归。369 项执行、367 通过、2 失败、0 错误、0 跳过、无额外报告，XML 校验退出 `0`。失败仅有下列两项；过滤器保留，未标为成功：
  1. `FrontendCompileCheckAnalyzerTest.analyzeForCompileKeepsRootOwnedTypeTestTargetFailureOwnedByExpressionResolution`：第 312 行在 helper 的零解析诊断守卫失败，`value is null` 触发 `parse.missing_type.type_test`、`parse.statement.trailing`。
  2. `FrontendCompileCheckAnalyzerTest.analyzeForCompileKeepsDedicatedGuardForResolvedParameterizedGdccConstructorRegression`：第 879 行在 helper 的零解析诊断守卫失败，旧夹具公共前导 8 空格导致 `Indent`、`class_name`、`extends` 三条 `parse.syntax.unexpected_token`。
  两个旧夹具均未走到拟验证的编译门行为，留待 Phase 5E 迁移；无新失败。
- **最终原计划八类独立验收（2026-11-23）**：再单独执行上方原始八类 wrapper，退出 `0`（10 秒）；8/8 份本轮 XML，179/179 通过、0 失败/错误/跳过，XML 校验退出 `0`，无额外报告。逐轮验证 XML 后才启动下一轮，未另存或打包产物。
- **最终产物性能复测**：最终编译和测试结束、Gradle 停止后，在新 JShell 同法复跑，23 个测量点全部通过。下列为 5 次样本中位 `ms / MiB`，MiB 是当前分析线程累计分配量，不是 RSS。4,000 个非法返回的独立 TypeCheck 从旧 `512.397 / 738.007` 降至最终 `2.519 / 2.291`；公开 `analyze` 从 `629.858 / 909.408` 降至 `104.031 / 173.692`。4,000 个合法返回的公开 `analyze` 为 `19.346 / 48.197`、独立 TypeCheck 为 `0.880 / 0.703`。固定 1,000 个非法返回、附加 `0/1000/3000` 条无关 warning，最终独立分配量为 `0.573/0.620/0.712 MiB`。独立路径逐样本核对完整诊断列表和顺序与接管类别、数量；公开路径只核对类别和数量，不据此断言全链路线性。完整规模、合法对照、耗时范围与方法见共享 `handoffs/gdcc-m3-diagnostic-index-benchmark.md`（v2）。
- **最终结论**：Phase 2 实施完毕，正式编译与八类验收通过。A、D 最终均 `APPROVE`，M1–M4 已关闭；IDEA 串行检查了 42 个不同 Java 文件。扩展集的两项旧夹具仍失败，Phase 2 不可独立发布字典匹配键能力。
- **最终工作树核查**：`git diff --check` 退出 `0`，无输出。完整 `git status --untracked-files=all` 已核对；分支与上游一致，无暂存。38 个未暂存修改（37 个 Java 文件及本计划）、5 个新增 Java 文件均在本阶段范围。以下为完整的精简状态；未提交、未打包。

```text
## feat/frontend/pure-java-parser...origin/feat/frontend/pure-java-parser
 M doc/module_impl/frontend/frontend_gdparser_0_7_2_integration_plan.md
 M src/main/java/gd/script/gdcc/frontend/constant/GdConstantValue.java
 M src/main/java/gd/script/gdcc/frontend/diagnostic/DiagnosticManager.java
 M src/main/java/gd/script/gdcc/frontend/lowering/FrontendBodyLoweringSupport.java
 M src/main/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilder.java
 M src/main/java/gd/script/gdcc/frontend/lowering/cfg/item/ValueOpItem.java
 M src/main/java/gd/script/gdcc/frontend/lowering/pass/body/FrontendBodyLoweringSession.java
 M src/main/java/gd/script/gdcc/frontend/lowering/pass/body/FrontendSequenceItemInsnLoweringProcessors.java
 M src/main/java/gd/script/gdcc/frontend/parse/FrontendParseRecovery.java
 M src/main/java/gd/script/gdcc/frontend/sema/FrontendDeclaredTypeSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/FrontendMatchSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendCompileCheckAnalyzer.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendStatementResolver.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendSuiteResolver.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendTypeCheckAnalyzer.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/EvaluationPolicy.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendAssignmentSemanticSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendConstantEvaluator.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendContainerLiteralSemanticSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExportAnnotationSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExpressionSemanticSupport.java
 M src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendLocalConstLookupContext.java
 M src/test/java/gd/script/gdcc/frontend/constant/GdConstantValueTest.java
 M src/test/java/gd/script/gdcc/frontend/diagnostic/DiagnosticManagerTest.java
 M src/test/java/gd/script/gdcc/frontend/lowering/FrontendBodyLoweringSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/lowering/FrontendLoweringBodyInsnPassTest.java
 M src/test/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilderMatchTest.java
 M src/test/java/gd/script/gdcc/frontend/lowering/cfg/FrontendCfgGraphBuilderTest.java
 M src/test/java/gd/script/gdcc/frontend/lowering/pass/body/FrontendConstantMaterializationTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/FrontendDeclaredTypeSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/FrontendMatchSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/FrontendSuiteResolverTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/FrontendTypeCheckAnalyzerTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendAssignmentSemanticSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendConstantEvaluatorTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendContainerLiteralSemanticSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExportAnnotationSupportTest.java
 M src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendExpressionSemanticSupportTest.java
?? src/main/java/gd/script/gdcc/frontend/lowering/cfg/item/ConstantValueItem.java
?? src/test/java/gd/script/gdcc/frontend/parse/FrontendParseRecoveryTest.java
?? src/test/java/gd/script/gdcc/frontend/sema/analyzer/FrontendCompileCheckRecoveryTest.java
?? src/test/java/gd/script/gdcc/frontend/sema/analyzer/FrontendSuiteResolverRecoveryTest.java
?? src/test/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendLocalConstLookupContextTest.java
```

- **后续阶段边界**：Phase 2 提供字典键事实接口与消费、最小整数定型/降级基础及编译门收尾。本阶段不实现 `FrontendBodyOwnerProcedures` 的字典键事实生产、最小整数操作数预认领/来源传播或 Phase 3 的 38-facet 标注。Phase 3C 写入同代字典键事实并完成对应端到端验证，Phase 5E 迁移上列两项旧夹具。补全切换和源文档同步仍在后续阶段。
- **独立发布限制**：单独合入 Phase 2 时，没有生产代码为字典模式键写入同代 `constantFacts`。即使源码 `{"k": _}` 合法，也可能被类型检查拒绝；若绕过编译门直调 CFG，缺失键事实会触发异常。不得增设 AST 形状、运行时求值或其他回退。须等 Phase 3C 接入同代生产者并通过端到端验证，才具备发布这一能力的条件；Phase 2 验收通过不等于可独立发布。

#### Phase 2 后续：提取 GDScript trivia 工具（2026-11-23）

- 将扫描逻辑提取到 `StringUtil`，供推导类型标记、lambda 调用点描述符和补全接收者使用。前两者保留各自的注释、续行及字符串处理规则；补全仍只向后跳过 ASCII 空白。共 4 个生产文件和 4 个测试文件。独立审阅 `APPROVE`，未发现中、高严重度问题。
- 编辑前窄基线 6/6（3 份本轮 JUnit XML）。提取后整跑 `StringUtilTest`、`FrontendDeclaredTypeSupportTest`、`FrontendLambdaIdentityAnalyzerTest`、`CompletionServiceTest`，分别通过 42/42、9/9、25/25、32/33，合计 108/109（4/4 份本轮 XML，wrapper 退出 `1`，0 错误或跳过）。单独复跑原 6 项和新增 5 项，11/11 通过（4/4 份本轮 XML，退出 `0`，0 失败、错误或跳过）。
- 唯一失败是 `CompletionServiceTest.memberAccessOnFactFreeReceiverReturnsEmptyWithoutThrowing` 的空候选断言。真实快照的 JShell 复现中，`dropped = v.` 的 `v` 在字节区间 `[462,463)` 已有 `RESOLVED Vector2`；`resolveReceiverAtEnd` 首次精确命中就返回与公开入口相同的 49 项候选（含 `x`），未走本次改动的回扫。新旧空白谓词对全部 256 个字节值也一致。该失败与旧夹具的「接收者没有事实」假设冲突，不是本次提取引起；未改断言，编辑前窄基线未包含此方法。
- 本轮 8 个实现及测试文件的 `git diff --check` 通过；全工作树另有 26 处范围外尾随空格，未改动。本次验证不替代上方 Phase 2 验收。

#### Phase 2 后续：迁移九项旧失败（2026-11-23）

- 移除五项依赖 Phase 3C 生产者的源码端到端旧例：`FrontendCfgGraphBuilderMatchTest` 的 `buildsDictionaryPatternWithHasKeyGatesAndFetches`、`wildcardDictionaryValueNeedsOnlyTheHasKeyGate`、`nestedDictionaryInArrayRecursesWithOwnMaterializeAndLengthGate`，以及 `FrontendLoweringBodyInsnPassTest` 的 `runLowersDictionaryPatternIntoHasGateAndKeyedFetch`、`runLowersNestedDictionaryInArrayWithBothFetchKinds`。保留并通过显式发布键事实的 CFG/LIR 消费正例、缺失或拒绝键事实的 CFG 负例及普通字典字面量拒绝 Key-Only 的负例；这些测试不替代源码端到端验收。
- 其余四项只改测试：补全旧例拆成 `memberAccessOnUnknownReceiverReturnsEmptyWithoutThrowing` 和 `memberAccessOnTypedReceiverAtFunctionTailListsMembers`；循环外 `break` / `continue` 两例保留原名，用手工 AST 验证缺少循环帧时快速失败；cast 原名保留，使用可被当前解析器识别的夹具，继续断言发布类型、非安全转换警告和未知目标错误。
- 在原 GDCC 工作树用相同 23 个类 selector 复跑：wrapper 退出 `0`（20 秒），23/23 份本轮 JUnit XML，810/810 通过、零失败、错误或跳过。逐类核对方法名单，原 805 个通过方法全部实际执行并通过；另外 5 个迁移后方法通过。HEAD 和暂存区未改变。本记录不改写此前 Phase 2 验收，也不代表 Phase 3C 已接通。

### Phase 3：38-Facet 选择性受损门控、裸 Lambda 编译/降级序号同构、空名防御与下游单归属去重闭环（分 3 批，分别为 5、4、4 个文件）
- **Batch 3A（5 个文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendErrorSubtreeAnalyzer.java`（实现完整 38-facet 分级跳过门控：豁免 `ATTRIBUTE_MISSING_NAME`/`SUPER_MISSING_*` 与纯缺失冒号头部、保持容器/签名/`signal.parameter`/可调用体与参数类型槽位存活、将受损 `ElifClause`/`MatchSection` 精确收敛为分支级恢复根而将无缩进体空 `MatchStatement` 归入语句级跳过、**按 AST 形状 `ExpressionStatement(LambdaExpression)` 无条件同时标记外层语句与直接子 `LambdaExpression`**、标记空白名局部声明/空白迭代器 `ForStatement`、标记受损 `AnnotationStatement` 及 `VariableDeclaration.recoveryAnnotations()`）
  2. `src/main/java/gd/script/gdcc/frontend/sema/FrontendClassSkeletonBuilder.java`（修复 `ClassDeclaration.name() == null` NPE，在 `discoverInnerClassHeaders:1733` 区分 `NESTING_DEPTH_EXCEEDED` 深度超限占位类（仅拒绝结构、不误报缺名）与真实缺名内部类（按 `"declaration.name"` 活跃覆盖去重或单条 `sema.class_skeleton` 保底）；在 `buildPrepassNameViews`、`collectAncestorMemberNames` 与 `fillClassMembers` 统一复用成员准入谓词剔除空白名声明与受损类级 `var`；按 `parseRecoveriesByOwner` 原子撤回受损 `enum`/遮罩受损类级 `const` 并调用 `claimParseRecovery`；在 `applyScriptToolAnnotation` 与 `applyPropertyAnnotations` 过滤受损注解；在函数返回值/参数与信号参数个体 `parameter.type` 处接入单一报告者的恢复感知类型槽位解析）
  3. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendAnnotationUsageAnalyzer.java`（对已标入 `skippedSubtreeRoots` 的源注解按 `findActiveCoveringDiagnostic` 核验覆盖：已覆盖则跳过次生校验，未覆盖则每个受损源注解仅补发单条 `sema.annotation_usage` 错误，并统一调用 `claimParseRecovery`）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendParameterDefaultMetadataOwner.java`（`validateParameterOrder` 先无条件将违规参数记入 `violatingParameters`，再匹配该参数区间内的具体 `SIGNATURE_MANDATORY_AFTER_OPTIONAL` / `SIGNATURE_REST_WITH_DEFAULT` 恢复项决定去重或发 `sema.invalid_parameter_default_order` 并 `claimParseRecovery`；`analyzeIsland` 在回收 `_default_` 元数据后同步核验 `defaultValue` 子树内阻塞解析诊断（含 `func f(x = super):` 的 `parse.super.missing_access`）及所属 `Parameter` 的 `"parameter.default"` 恢复项，绝不叠加 `sema.parameter_default`）
  5. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendLoopControlFlowAnalyzer.java`（通过 `findActiveCoveringDiagnostic` 核验 `BreakStatement`/`ContinueStatement` 的 `"statement.control"` 恢复项覆盖：已覆盖则静默跳过，未覆盖则报 `sema.loop_control_flow`，两种分支均调用 `claimParseRecovery`）
- **Batch 3B（4 个文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendInterfacePhase.java`（语句遍历与 `handleLambdaExpression` 遵守 `skippedSubtreeRoots` 短路、保留手工语句位置 `FunctionDeclaration`/`ConstructorDeclaration` 守卫、空白迭代器防御）
  2. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendLambdaIdentityAnalyzer.java`（在 `Walker.walkNode` 遵守 `skippedSubtreeRoots` 短路，防止源码或手工无恢复裸 Lambda 及受损分支内 Lambda 占用序号）
  3. `src/main/java/gd/script/gdcc/frontend/lowering/pass/FrontendLoweringFunctionPreparationPass.java`（在 `collectLambdaContexts` 相同前序位置同步接入 `analysisData.skippedSubtreeRoots()` 短路，保持与 `FrontendLambdaIdentityAnalyzer` 的严格序号同构）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendVariableAnalyzer.java`（空白循环变量防御、`handleMatchStatement` 跳过未发布 `MatchSection`、`LambdaCaptureSourceScanner` 遵守 `skippedSubtreeRoots` 短路、`bindParameter` 接入复用活跃覆盖接管的恢复感知类型槽位解析以杜绝参数类型双报）
- **Batch 3C（4 个文件）**：
  1. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendChainHeadReceiverSupport.java`（无效直接整数字面量经现有回调取得失败接收者，停止派生成员查找；不修改 facade，不改变合法接收者路径）
  2. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/FrontendBodyOwnerProcedures.java`（实现 `runMatchDictionaryKeyConstResolution` 以 `FrontendLocalConstLookupContext.forMatchDictionaryKey` + `EvaluationPolicy.matchConstant()` 求值字典模式键并写入 `constantFacts` 且不发 `ConstTypeUpdate`/`sema.constant_resolution`；`BodyExpressionResolver` 在 `publishReduction` 前将整数链头或实际选中失败实参的主锚点传播至链与步骤（含赋值目标）；`publishReduction` 保留 trace 的两类事实写入，在 `reportMemberTrace` / `reportCallTrace` 调用前按该步骤继承的数字锚点抑制同源报告；从赋值明确选中的左值或右值取得原始 AST 节点，让 `AssignmentExpression` 根仅继承该节点已登记的 `primaryAnchor`、`originRecovery`，并**在预览与最终定型双窗口**自顶向下预认领 `StringUtil.isGdLongMinUnary` 的 `2^63` 幅值子字面量为 `RESOLVED(GdIntType.INT)`，并对未认领超界整数 `LiteralExpression` 在双窗口立即登记 `propagatedFailureOrigins`、使外层 `+9223372036854775808` 及 `self.take(+9223372036854775808)` 等链式/裸调用步骤在 `publishReduction` 前即继承 `primaryAnchor` 并抑制次生回声；`runMatchPatternResolution` 过滤已跳过 `MatchSection`；`resolveAssignmentExpressionType` 遵守 `result.rootOwnsOutcome()`；在 **`resolveAttributeExpressionType` 与 `finalizeAttributeAssignmentTargetExpressionTypes` 最前端共用 `registerAttributeChainHeadIfNeeded`** 保护合法读写 `super` 链头接收者；**在 `BodyExpressionResolver.reduceAttributeExpression` 与表达式定型阶段（外层 `publishReduction` 报告之前）递归前置写入 `propagatedFailureOrigins()`**，解耦前序 `runChainBinding` 访问顺序；值位置 `SUPER`、`super.<prop>` 第 0 步及 `MissingAttributeStep` 按活跃快照去重或发单条错误并调用 `claimParseRecovery`，外层 `.hp` `AttributePropertyStep`、下标/调用步骤与外层表达式完整保留 `FAILED` 侧表事实并抑制次生回声）
  3. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendChainReductionHelper.java`（由 `ArgumentResolution` 向失败的调用/下标 `StepTrace` 传递实际选中的原始实参，保留旧构造签名与现有路线）
  4. `src/main/java/gd/script/gdcc/frontend/sema/analyzer/support/FrontendAssignmentSemanticSupport.java`（仅由左值/右值依赖失败的既有返回点回传对应原始 AST，普通下标写目标先记录实际失败的基底或索引再传给原始左值，不改变左值优先的分支顺序）
- **阶段验收**：
  - 配合对应单测批次运行 `FrontendErrorSubtreeAnalyzerTest`、`FrontendAnnotationUsageAnalyzerTest`、`FrontendParameterDefaultMetadataOwnerTest`、`FrontendLoopControlFlowAnalyzerTest`、`FrontendLoweringFunctionPreparationPassTest`、`FrontendSuperCallSemanticsTest`、`FrontendMatchSemanticsTest`、`FrontendCfgGraphBuilderMatchTest`、`FrontendLoweringBuildCfgPassTest`、`FrontendBodyOwnerProceduresExprTypeTest`。
  - [x] **Phase 3C 字典键端到端验收**：接好 `runMatchDictionaryKeyConstResolution` 后，恢复或新增并实际运行 `FrontendCfgGraphBuilderMatchTest` 和 `FrontendLoweringBodyInsnPassTest` 的源码至 CFG/LIR 正例。必须由同代分析发布键的 `constantFacts`，测试不得预种或伪造；覆盖普通字典键的 `has(key)` 门控和 keyed fetch、wildcard 只发 `has(key)` 不取值、数组内嵌套字典同时出现 indexed fetch 和 keyed fetch。保留现有显式发布事实的消费测试与缺失事实负例。

#### Phase 3 实施记录

- **基线与范围（2026-11-23）**：在 GDCC 当前原检出、干净 HEAD `24b3730fe8218566d15a9e6243809888f2dfa197`（Phase 2 已提交）执行。暂存项 SHA-256 `628067fe44b5f9e96a682cfb709d48980277d6f09cebcbf4e2b18dc9728a69a0`，原始 index SHA-256 `a664ce4af708f29de974ee4c602d0d57bd122f3d0d8007e44c5f804ff4832d08`。基线前后 HEAD、index 与空状态均一致，两个 `git diff --check`（含 `--cached`）均通过。测试可提前补本阶段行为，Phase 4、Phase 5 和 Phase 5I 正式文档不在本阶段实施范围。
- **已运行基线**：原 wrapper 一次运行上方十个测试类，另加 `FrontendLoweringBodyInsnPassTest`（LIR）。wrapper 退出 `1`（13 秒），11/11 份本轮 JUnit XML 校验退出 `0`。462 项执行、448 通过、14 失败、0 错误或跳过。原十类 229 项中 215 通过，LIR 233/233；各类按上方十类顺序和末尾 LIR 执行 8、28、26、10、31、19、12、15、10、70、233 项。以下为已实测失败，保留在阶段复验，不视为编译阻断。
  - **3A 循环控制，5 项**：`FrontendLoopControlFlowAnalyzerTest` 的 `analyzeReportsBreakOutsideLoopAndKeepsOtherFunctionsAlive`、`analyzeForCompilePreservesSharedLoopControlDiagnosticsWithoutDeferringToCompileGate`、`analyzeResetsOuterLoopDepthAtLambdaBoundary`、`analyzeReportsBreakAndContinueInsideMatchWithoutOuterLoop`、`analyzeReportsContinueOutsideLoopInFunctionBody` 都在 helper 第 277 行的零解析诊断守卫失败。首报为循环外 `break` / `continue` 的 `parse.syntax.unexpected_token`；未到达拟验证的语义归属。分别用真实源码测首报/不重报，用手工 AST 测语义兜底，不放松合法输入的守卫。
  - **3A 默认参数，2 项**：`FrontendParameterDefaultMetadataOwnerTest.mandatoryParameterAfterOptionalIsRejected` 与 `.variadicParameterCannotHaveDefault` 在 helper 第 770 行同类守卫失败，GDParser 已分别首报 `parse.signature.mandatory_after_optional` 和 `parse.signature.rest_with_default`。须核对参数拒绝事实不因去重消失；空管理器保底另验。
  - **3A 注解，1 项**：`FrontendAnnotationUsageAnalyzerTest.analyzeReportsOnreadyOnConstPlacement` 第 189 行期望一条 `sema.annotation_usage`，实为零。用同一夹具独立调用 `parseUnit` 验证解析器已首报 `parse.annotation.invalid_target`：`Annotation "@onready" cannot be applied to a constant.`。
  - **3C 字典键，2 项**：`FrontendMatchSemanticsTest.nonConstantDictionaryPatternKeyReportsGodotMessageWhileLaterSectionPublishesFacts` 第 236 行预期一条，实际变量键与后续 `"ok"` 两条 `sema.type_check`；`.analyzeForCompileReleasesArrayPatternMatch` 第 325 行因字面量键同样缺常量事实而被编译门拒绝。待同代字典键事实生产者接通后复验，不增加 lowering 回退。
  - **3C `super`，4 项**：`FrontendSuperCallSemanticsTest` 的 `bareSuperValueIsRejectedByCompileGate`（228）、`bareSuperSubscriptIsRejectedByCompileGate`（470）、`superAsCallArgumentIsRejectedByCompileGate`（497）期待编译门诊断，实际该类别列表为空；`superAttributeSubscriptStepFails`（443）得到 `parse.super.missing_call` 叠加一条 `sema.member_resolution` 和两条 `sema.expression_resolution`。须分别验证已发布失败事实、活跃解析主报和空管理器单条保底，不能仅减少断言。
- **验证顺序**：各批按实际停写后串行验收。所有相关文件停止写入后，依次运行 `./gradlew classes testClasses --no-daemon --info --console=plain`、原十类及 LIR、固定 Phase 2 的 23 类回归和未重叠的行为补测。每轮先核对实际方法、退出码与新鲜 XML，再运行下一轮；不过滤已知旧失败、不跑全量 `clean build`、不以 Godot 原生套件代替源码到 CFG/LIR 验收。IDEA 使用绝对 `projectPath` 指定 GDCC；同一时刻只执行一个检查或格式化。

| 编号 | 文件／职责 | 实施状态 | 验收 | 复审 |
|---|---|---|---|---|
| 3A #1 | `FrontendErrorSubtreeAnalyzer`：38-facet 与结构跳过 | 生产按 38-facet 与结构门控契约已实现、IDEA 格式化完成；对应测试已实现：独立 38-facet owner/root 身份矩阵、类型槽与合法警告、真实 nested cast 双管理器及兄弟事实、`elif`/`match` 最小剪枝与缺冒号、四种 member/`super` 豁免、裸 lambda 与注解投影 | 已验收：13/13 | 复审通过 |
| 3A #2 | `FrontendClassSkeletonBuilder`：缺名、成员准入、常量和类型槽 | 生产已实现共同成员准入、精确枚举/常量槽位接管、缺名与深度占位区分、注解过滤及类型槽恢复；直接 builder 仅在无恢复桶时补入；测试已实现：真缺名和深度占位双管理器、祖先及成员空名、恢复 return/signal/param 并保留健康 body、部分枚举原子撤回、空/非法枚举单错、恢复 `@tool` 不污染。三测试停写 | 已验收：47/47、25/25、21/21 | 复审通过 |
| 3A #3 | `FrontendAnnotationUsageAnalyzer`：恢复注解首报/保底 | 生产已实现：活跃 owner 与同 AST 注解投影去重、丢弃 accessor suite 的归属查找；测试已实现并停写：0.7.2 解析先报、同码同范围双消息重放、新管理器 `@tool` 保底、手工 const 位置、accessor 双管理器不叠加 | 已验收：30/30 | 复审通过 |
| 3A #4 | `FrontendParameterDefaultMetadataOwner`：参数顺序与默认值岛 | 生产已实现：先记录参数违规，按精确签名码及区间去重；默认岛遇阻断回收；测试已实现并停写：原/空管理器和手工 AST 参数顺序，同槽不同码和同码落在参数外的反例，`super` 默认值与缺默认值的回收及健康兄弟；测试文件 IDEA 后置完成 | 已验收：29/29 | 复审通过 |
| 3A #5 | `FrontendLoopControlFlowAnalyzer`：循环控制单归属 | 生产已实现：`statement.control` 活跃覆盖与 claim；测试已实现并停写：原五例的解析主诊断与无重复，新管理器/手工同区间的独立诊断、合法套件零错；测试文件 IDEA 后置完成 | 已验收：11/11 | 复审通过 |
| 3B #1 | `FrontendInterfacePhase`：接口遍历剪枝 | 生产与行为测试已实现：独立标记语句和 lambda、空 iterator 的 phase/公开入口、手工声明守卫 | 已验收：8/8 | 复审通过 |
| 3B #2 | `FrontendLambdaIdentityAnalyzer`：语义 lambda 序号剪枝 | 生产与行为测试已实现：分支与 lambda body 双根、源码和手工裸 lambda 不占序号 | 已验收：26/26 | 复审通过 |
| 3B #3 | `FrontendLoweringFunctionPreparationPass`：降级 lambda 同构 | 生产与行为测试已实现：实际受损分支不影响健康嵌套 shell，保留旧 fail-fast | 已验收：32/32 | 复审通过 |
| 3B #4 | `FrontendVariableAnalyzer`：迭代器、分支、捕获与参数槽位 | 生产与行为测试已实现：未发布 match section 不报诊断、健康绑定、捕获正反对照、受损参数双管理器各一条 | 已验收：41/41 | 复审通过 |
| 3C #1 | `FrontendChainHeadReceiverSupport`：无效整数字面量接收者 | 生产与行为测试已实现：直接非法接收者及双窗口主锚点，健康最小值对照。最终只读后置见下 | 已验收：83/83 | 复审通过 |
| 3C #2 | `FrontendBodyOwnerProcedures`：双窗口整数字面量、实际依赖来源、`super`/缺名锚点、分支过滤 | 生产与行为测试已实现：字典跳过分支及作用域、`super` 合法读写、嵌套失配与独立兄弟、两种缺名诊断接管 | 已验收：83/83、69/69、26/26、16/16 | 复审通过 |
| 3C #2 字典 hook（子项） | `FrontendBodyOwnerProcedures.runMatchDictionaryKeyConstResolution`：写入同代 `constantFacts`、过滤已跳过 section，不发常量声明更新或诊断 | 已实现子项 | 已验收：16/16 | 复审通过 |
| 3C 字典源码端到端（验收子项） | `FrontendCfgGraphBuilderMatchTest`、`FrontendLoweringBodyInsnPassTest`：同代源码事实到 CFG/LIR，不手工预种 | CFG 三例与 LIR 两例已实现，保留原四个显式事实消费/守卫用例 | 已验收：CFG 18/18、LIR 235/235；源码 5/5、既有消费/守卫 4/4 | 复审通过 |
| 3C #3 | `FrontendChainReductionHelper`：传递实际失败实参 | 生产与行为测试已实现：传递实际失败实参，保留路由，独立缺属性不借索引来源 | 已验收：83/83、69/69 | 复审通过 |
| 3C #4 | `FrontendAssignmentSemanticSupport`：传递选中的左值/右值 | 生产与行为测试已实现：选中 lhs/rhs 的归属、两侧独立错误、普通与属性下标；`super[0] = 1` 写根双报已修。封版后把两项输出回调改成结果字段（原 AST 的左/右依赖及写目标操作数），嵌套定型 resolver 仍为输入 | 已验收：83/83、26/26；后续编译通过，28 类 1155/1155、固定 23 类 818/818，新身份与预览/最终窗口回归均通过 | 复审通过 |

- **3C 字典端到端验收方法**：`FrontendCfgGraphBuilderMatchTest` 的 `buildsSourceDictionaryPatternWithKeyOnlyAndKeyedFetches`、`buildsSourceWildcardDictionaryPatternWithoutFetching`、`buildsSourceNestedDictionaryPatternWithArrayAndDictionaryGates`，以及 `FrontendLoweringBodyInsnPassTest` 的 `runLowersSourceDictionaryPatternIntoHasGateAndKeyedFetch`、`runLowersSourceNestedDictionaryPatternWithBothFetchKinds`。最终两个套件均逐名通过。
- **IDEA 字典测试文件**：CFG 与 LIR 均已格式化。CFG 首次 error 检查完成、零错误；LIR 首次 18 秒 error 检查超时，25 秒有界复查完成、零错误。不以 IDEA 检查代替 Gradle 验收。
- **IDEA 后置暂停**：3C `FrontendChainHeadReceiverSupport`、`FrontendChainReductionHelper` 的 reformat 均在 MCP 层超时，`FrontendAssignmentSemanticSupport` 的进行中 reformat 已取消；三者文件是否因调用而写入尚未确认，不原样重试。3A skeleton、3B 五个行为测试和 3C 完整 BodyOwner 的后置处理待定。先用小文件只读检查确认 IDEA 状态，后续等全文稳定且服务恢复再处理；已授权的冻结生产编译不以 IDEA 为先决条件。 小型只读 `errorsOnly`（目标 6 秒）也在 MCP 层 `Request timed out`，未确认服务恢复。3A 注解、默认参数与循环控制三个生产文件亦留待后置。
- **IDEA 恢复及稳定队列**：先用 GDCC `get_run_configurations` 只读探针确认服务；历史四文件串行前置全成功、无 ERROR 或超时。只对稳定的八文件恢复后置，reformat 均 `ok`、`errorsOnly` 均零错误：`FrontendInterfacePhaseTest`、`FrontendBareLambdaStatementTest`、`FrontendLambdaIdentityAnalyzerTest`、`FrontendLoweringFunctionPreparationPassTest`、`FrontendClassSkeletonBuilder`、`FrontendLoopControlFlowAnalyzer`、`FrontendLoopControlFlowAnalyzerTest`、`FrontendParameterDefaultMetadataOwnerTest`。正在迁移的失败测试和 IdentityHashSet 重叠生产未格式化；3C 旧超时/取消调用仍不原样重试，待新停写交接。未运行 Gradle。
- **3C 行为测试候验**：`FrontendBodyOwnerProceduresExprTypeTest`、`FrontendBodyOwnerProceduresChainBindingTest`、`FrontendSuperCallSemanticsTest`、`FrontendMatchSemanticsTest` 已停写；稳定窗口跑四个完整类，并衔接上列 CFG/LIR。四文件的最终 IDEA 后置在服务恢复后单独处理，不挡 Gradle。
- **首轮冻结生产编译（2026-11-23）**：确认 13 个生产文件全部停写后，在 GDCC 原检出运行 `./gradlew classes --no-daemon --info --console=plain`。退出 `1`（17 秒），在 `:compileJava` 阻断。`FrontendBodyOwnerProcedures.java` 第 2617 行 `resolveArrayExpressionType`、第 2636 行 `resolveDictionaryExpressionType`、第 3010 行 `resolveCallExpressionType` 各有一个重载歧义：`NestedExpressionResolver` 与 `ContextualNestedExpressionResolver` 均匹配。除此没有编译错误；既有 Completion API 弃用提示不是阻断。HEAD `24b3730f`、原始 index、暂存项与 13 个生产文件字节在编译前后均未变。3A 测试仍在编写，未运行 `testClasses` 或任何行为测试。本轮仅记录，等 3C 修复和再次停写后复编。
- **消歧后冻结生产复编（2026-11-23）**：3C 仅将三个 `lookup::resolve` 显式绑定 `ContextualNestedExpressionResolver`（`FrontendBodyOwnerProcedures.java:2619,2640,3016`）。原命令 `./gradlew classes --no-daemon --info --console=plain` 退出 `0`（18 秒）；实际执行 `:compileJava`，上轮三项错误均消失，只余既有弃用/native-access 提示。HEAD `24b3730f`、原始 index 与暂存项 SHA 和基线相同。13 个生产文件在本轮前后逐文件 SHA 一致，路径和 SHA 清单的聚合摘要为 `069683c8f9f21f8bf54ef9b7fefe6f73302403407b8200da993eaf00bb73ac56`。未运行 `testClasses`、定向测试或 IDEA；本轮仅证明生产编译通过。
- **3C 新发现的写入口边界（待修）**：在消歧后重编产物上，`super[0] = 1` 经公开 `analyze` 与 `analyzeForCompile` 都同时产生 `parse.super.missing_access` 和写根 `sema.expression_resolution`，同源错误被双报。仅解冻 `FrontendAssignmentSemanticSupport.java` 和 `FrontendSuperCallSemanticsTest.java` 做定向修正。验证同一源夹具在两入口均只保留一条主诊断、写根仍为 `FAILED` 且归属实际来源，不吞独立左右错误、不影响合法下标写入。等这两文件和 3A 测试全部停写后再统一编译；当前未复跑 Gradle。
- **3C 写入口窄修候验**：仅上述两文件已实现并重新停写；须核对 `FrontendSuperCallSemanticsTest.bareSuperSubscriptWriteKeepsOneFailureAtTheKeywordInBothModes` 和 `.superCallReceiversRemainResolvedForPropertyAndSubscriptWrites` 实际执行，分别覆盖同源失败与合法写链。IDEA 后置仍待恢复。待 3A 最后测试停写再统一 `classes testClasses` 及定向，不单独复跑 `classes`。
- **首轮完整编译及合并定向（2026-11-23）**：全部 13 个生产与 18 个测试文件冻结后，`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（25 秒），实际运行 `:compileJava` 和 `:compileTestJava`。随后一次原 wrapper：阶段十类及 LIR，加 `FrontendClassSkeletonTest`、`FrontendEnumSkeletonTest`、`FrontendClassSkeletonAnnotationTest`、`FrontendInterfacePhaseTest`、`FrontendBareLambdaStatementTest`、`FrontendLambdaIdentityAnalyzerTest`、`FrontendVariableAnalyzerTest`、`FrontendBodyOwnerProceduresChainBindingTest`，共 19 个整类。没有独立改动的集成测试类。wrapper 退出 `1`（14 秒），19/19 份本轮 JUnit XML 校验退出 `0`，728 执行、712 通过、16 失败、0 错误或跳过；阶段十类及 LIR 为 491 项、5 失败。HEAD、原始 index、暂存项与 31 个冻结源码文件在编译和测试前后均未变（路径和 SHA 清单聚合 `8335a4e0f97436c155fc1c364e0a7e893994f3513fe3650549bf42aafae2208c`）。
  - **14 项基线失败都覆盖并通过**：11 项原名保留；原 `bareSuperValueIsRejectedByCompileGate`、`bareSuperSubscriptIsRejectedByCompileGate`、`superAsCallArgumentIsRejectedByCompileGate` 分别迁移为 `bareSuperValuePublishesOneFailureAtTheKeyword`、`bareSuperSubscriptFailsAtTheKeywordWithoutASubscriptEcho`、`superAsCallArgumentFailsAtTheKeywordWithoutACallEcho`，三项也实际通过。同代源字典 CFG 18/18（原 15），LIR 235/235（原 233），五个源码新增及四个既有事实消费/守卫方法全部实际通过；`FrontendMatchSemanticsTest` 16/16，`FrontendSuperCallSemanticsTest` 25/25，包含写入口负例与合法下标/属性写正例。
  - **16 项本轮失败（待归因与复验，不视为阶段通过）**：`FrontendAnnotationUsageAnalyzerTest` 的 `analyzeRejectsToolOnInnerClass`（274）、`analyzeRejectsToolOnMemberAndTrailingPositions`（311）、`analyzeRejectsToolBeforeInnerClassDeclaration`（388），数量预期 1/2/1、实为 2/5/2；`FrontendClassSkeletonAnnotationTest` 的 `buildKeepsInnerClassToolAsRetentionOnly`（338）、`buildAnchorsTrailingToolOnItsOwnAnnotationStatement`（378）、`buildDoesNotMarkToolWithArgumentsOnly`（470）、`buildKeepsToolAndIconOnMemberAsRetentionOnly`（442）、`buildDoesNotMarkToolWrittenAfterMemberAnnotation`（272）、`buildAnchorsToolAfterExportAtListEndOnOwnStatement`（502）失败于 `result.diagnostics().isEmpty()` 断言；`FrontendClassSkeletonTest.phase3PublishesAcceptedTopLevelAndInnerShellsBeforeMemberFilling` 对私有方法旧签名反射失败，`.buildKeepsSharedParseDiagnosticsWithoutDuplicatingThem` 第 1125 行要求所有诊断均为 `parse.lowering`，前序快照与计数相等均通过；`FrontendVariableAnalyzerTest.analyzeReportsCaptureConflictForSelfNamedParameterWithoutThrowing` 和 `.analyzeReportsDuplicateParametersWithoutOverwritingFirstBinding` 均被 helper 第 1758 行零诊断守卫截断，首报分别为 `parse.declaration.missing_name` 和 `parse.signature.duplicate_parameter`；`FrontendBodyOwnerProceduresChainBindingTest.analyzeKeepsValueRequiredNestedAssignmentFailClosedForDynamicTargets`（2456）筛选 `parse.lowering` 后预期 1、实为 0；`FrontendBodyOwnerProceduresExprTypeTest.analyzeResolvesCallableBindAndSubscriptRoutesAndRejectsDirectCallableInvocationVariants`（1244）与 `.analyzeReportsExprOwnedErrorAndUnsupportedDiagnostics`（2737）缺预期非空事实。需要用旧证据区分既有夹具、私有测试耦合和生产回归，不可通过删除或放松测试规避。
  - **3A 归因复现与迁移授权**：11 项均已确认为旧测试夹具：注解三个计数断言额外计入独立 type-hint `WARNING`，不是新增 `ERROR`；骨架注解六例要求诊断为空，和当前解析首报不符；骨架两例分别固定旧私有反射签名、错误地把既有快照所有诊断限定成 `parse.lowering`。只授权迁移 `FrontendAnnotationUsageAnalyzerTest`、`FrontendClassSkeletonAnnotationTest`、`FrontendClassSkeletonTest` 三个测试文件，不改生产；待同名回归重跑，不标通过。
  - **3A 旧夹具迁移完成，待验收**：三个测试文件均停写，生产未改。实施侧用内存 `javac` 和直接调用预检 86/86，尚未跑本轮 Gradle，不计入完整验收。
  - **3B 归因复现与迁移授权**：两项均为旧零解析诊断守卫：源码中 `self` 参数被解析器丢弃，重复参数保留首个 `int`；原/空管理器均只保留解析主错。手工无恢复 AST 直接走既有语义守卫仍产生精确诊断。只授权迁移 `FrontendVariableAnalyzerTest`，不改该回归所涉生产代码；待重跑。
  - **3B 旧夹具迁移完成，待验收**：`FrontendVariableAnalyzerTest` 两个原 selector 保留，以手工 AST 验证既有语义守卫；新增源码对照 `analyzeSourceSelfParameterKeepsOneParserErrorAndAUsableReceiverCapture`、`analyzeSourceDuplicateParameterKeepsOneParserErrorAndResolvesTheFirstDeclaration`。文件已停写，IDEA 后置已完成，Gradle 尚待实测。
  - **3C 归因复现与迁移授权**：三个旧夹具的 AST 节点仍在树中，但被解析恢复标为跳过，不能为受损调用或赋值发布事实；手工无恢复 AST 继续验证原有语义诊断。只授权迁移 `FrontendBodyOwnerProceduresChainBindingTest` 和 `FrontendBodyOwnerProceduresExprTypeTest`，不扩大生产修补。首轮共 16 项均已归因为旧测试夹具/断言耦合，尚无本轮揭示的新增生产缺陷；待统一验证，不标通过。
  - **3C 旧夹具迁移完成，待验收**：两测试只改验证，三个原 selector 保留。源码分支验证 parse 主报、对受损调用/赋值不发布语义事实；新增 `FrontendBodyOwnerProceduresExprTypeTest.handBuiltCallsPreserveValueRequiredAssignmentAndDirectCallableRejections` 通过手工 AST 独立覆盖赋值与直接 Callable 拒绝，并走两个公开入口。两测试停写、IDEA 串行后置 `reformat` 成功且 `errorsOnly` 零错误；等其他路径同时冻结再跑 Gradle，尚未标通过。
  - 另两项 Phase 5E 编译门旧夹具继续单列，未包含于这一轮 19 类。没有运行 Phase 2 大回归或 IDEA；后续等待修复和稳定窗口。

#### Phase 3 附加：提取 `IdentityHashSet`

- **独立范围**：不改上列 13 个生产文件的 Phase 3 计划。全仓 GDCC 确认有 19 个 `Collections.newSetFromMap(new IdentityHashMap<>())` 构造点，分布在 8 文件：本阶段 `FrontendAnnotationUsageAnalyzer` 1、`FrontendParameterDefaultMetadataOwner` 1、`FrontendBodyOwnerProcedures` 4、`FrontendVariableAnalyzer` 1；历史 `FrontendSuiteEntryRoots` 1、`FrontendCompileCheckAnalyzer` 6、`FrontendCfgGraphBuilder` 3、`FrontendAnalysisData` 2。不改仍用 `IdentityHashMap` 传值的映射，不改变调用点生命周期、诊断归属或遍历契约。
- **行为及状态**：保持引用身份判等，同一实例重复加入只保留一份，值相等但不同实例仍分别入集合。`IdentityHashSet.java` 与 `IdentityHashSetTest.java` 已实现并停写。本阶段 4 文件 7 处、历史 4 文件 12 处机械迁移已完成，共 8 个文件 19 处用 `new IdentityHashSet`；旧构造方式只保留在工具内部作为 JDK 委托。工具和机械替换均已在第二轮冻结定向中通过（包括工具 4/4 和受影响分析/CFG 恢复）；最终工具 4/4，受影响整类和固定 Phase 2 回归均通过。
- **验收**：实际验证工具的引用身份与集合增删、遍历行为，及替换后的相关分析、编译门、CFG 和恢复正反用例。最后在同一冻结工作树上统一编译、跑已受影响定向、Phase 3 阶段集和 Phase 2 回归；记录真实 XML 与方法数。当前未启动新 Gradle/IDEA。
- **停写后的 IDEA 复检**：3A 三个迁移测试及 3C 两个迁移测试均 `reformat` 成功、`errorsOnly` 零错误。随后固定 11 文件按 `IdentityHashSet` 与单测（2）、Phase 3 替换文件（4）、历史替换文件（4）、`FrontendVariableAnalyzerTest`（1）串行完成后置，均 `reformat` 成功、`errorsOnly` 零错误且未超时。3C 两个语义测试完成后置，三个 support 先用新只读检查确认服务及文件零错误、再格式化并检查，均 `ok` / 零错误；一份未改动的对照测试经 `git status` 验证未产生 diff，后续不再格式化对照测试。IDEA 不计作 Gradle 证据。

- **第二轮冻结编译及 24 类复验（2026-11-23）**：固定 18 生产（含工具）和 19 测试（含工具测试），另有计划。37 个源码路径与内容聚合 SHA-256 `0d836b87d589d444b9daf5ee58f7058db01afc8f842c62387fcf36f0a1a268b8`；HEAD `24b3730f`、raw index、index entries 及冻结源码前后不变。`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（Gradle 报 27 秒），实际编译生产与测试。
  - 原 19 整类加 `IdentityHashSetTest`、`FrontendAnalysisDataTest`、`FrontendAwaitSemanticTest`、`FrontendCompileCheckRecoveryTest`、`FrontendCfgGraphBuilderTest` 定向运行；wrapper 退出 `0`，24/24 新鲜 XML，共 906/906（原 19 类 731/731，原阶段 10 类加 LIR 492/492；新增五类依次 4、40、31、9、91），零失败、错误、跳过。
  - 首次结果脚本因仍查 3A 旧方法名而退出 `1`，不是 Gradle 测试失败。用 diff 核对 `phase3PublishesAcceptedTopLevelAndInnerShellsBeforeMemberFilling` 已迁为公开构建回归 `buildResolvesMemberTypesAgainstLaterTopLevelAndInnerClasses`；保持冻结源码再跑相同 24 类（wrapper 退出 `0`，Gradle 报 13 秒，XML 校验退出 `0`）。首轮失败的 15 个同名方法与 1 个等价迁移方法、3B 两个源码对照、手工 Callable/赋值守卫及字典 CFG/LIR 五个源码方法合计 24/24 均逐个通过；未预种 facts 的字典 CFG/LIR 两类分别 18/18、235/235。计划待办待最终封版勾选。
- **独立编译门整类复验**：`FrontendCompileCheckAnalyzerTest` wrapper 退出 `1`（Gradle 报 9 秒），1 份新鲜 XML：106 项、104 通过、2 失败、0 错误/跳过。精确失败集合与 B4 的 Phase 5E 旧夹具相同，未计入 906 项绿门；无新增失败。
  1. `analyzeForCompileKeepsRootOwnedTypeTestTargetFailureOwnedByExpressionResolution`（:312，`analyzeForCompile` helper :3379）：`value is null` 先报 `parse.missing_type.type_test` 与 `parse.statement.trailing`，未进入预期编译门。
  2. `analyzeForCompileKeepsDedicatedGuardForResolvedParameterizedGdccConstructorRegression`（:879，`prepareCompileCheckInput` helper :3397）：首行 8 空格，`Indent`、`class_name`、`extends` 三条 `parse.syntax.unexpected_token`，未进入预期编译门。
- **固定 Phase 2 回归（2026-11-23，未通过）**：同一 37 源码冻结版只执行固定 23 整类（沿用上一轮整类清单、没有新增或删除 selector）；wrapper 退出 `1`（Gradle 报 14 秒），23/23 新鲜 XML，每类均实际执行，816 项 = 813 通过 + 3 失败，0 错误/跳过。上一轮为 810/810；本轮以实际执行数为准。HEAD、raw index、index entries、冻结源码及文件状态前后不变。两处失败测试源码未改，三项只读复现均确认旧夹具预期与 3A 恢复合同不符。候选修复仅迁移测试，待固定版评审读完和后续授权；不要将 24 类绿门视为本回归通过。
  1. `CompletionServiceTest.parenthesizedReceiverSkipsOnlyAsciiWhitespace`（:482，`assertHas` :827）：`MEMBER_ACCESS` 与替换区间断言已走过；四个 ASCII whitespace 变体中的某个未返回候选，期望 `x` (`PROPERTY`)，实际 0。该断言未输出 occurrence，当前不能确定是哪个变体。
     - **归因复现**：六路只读探针中，仅裸 `CR` 由 Phase 2 的 49 个候选（含 `x`）变为 0。parser 对 stray carriage return 首报 `parse.lexical.error`，归属 `VariableDeclaration` 的 `variable.initializer`；3A 合同要求跳过。只在对照中移除这一 recovery 后，仍得到 49 个候选。合法 ASCII 空白（含 CRLF）、注释、续行均保持原行为。迁移应区分裸 CR 解析恢复和合法空白，不修改补全算法。
  2. `FrontendExpressionSemanticSupportTest.resolveCallExpressionTypeDistinguishesResolvedBlockedAndUnsupportedCalls`（:393，`publishedExpressionResolver` :3565）：对 `unsupportedDirectCall` 走已发布事实解析器时，`AttributeExpression` 缺少表达式类型事实而抛 `NullPointerException`。
     - **归因复现**：源码 `self.make_cb()()` 有精确 `parse.call.invalid_callee`，归属 statement expression；3A 合同要求跳过，该 callee 无事实符合预期。保留合法 bare-call controls；以实际解析出 Callable 的 receiver 手工构造外层 `CallExpression` 后，两个入口、两个窗口下仍得到 `UNSUPPORTED` 且 `rootOwnsOutcome`。仅为测试迁移候选；评审期间冻结，没有编辑、没有重跑。
  3. `FrontendExpressionSemanticSupportTest.endToEndTypeTestPublishesExpressionTypeTargetAndUnresolvedLint`（:2960）：`value is Array[Array[int]]` 的 `TypeTestExpression` 在 AST 中仍存在，`expressionTypes().get(nested)` 为 `null`，未达到原有 `FAILED` 表达式事实断言。
     - **归因复现**：源码在嵌套 `]` 首报 `parse.syntax.unexpected_token`，归属 `VariableDeclaration`、facet `variable.initializer`（计划 #15 对这个夹具的 `type.argument` 描述不符，待迁移时补注）。3A 合同要求标记该声明、不发布表达式事实，三个健康兄弟仍照常发布。无恢复记录的手工 AST / 合法语法中的未知元素仍能单独验证 Sema `FAILED`，`Array[int]` 正例保持稳定。仅为测试迁移候选，不放松门控；评审期间未改 Java、未重跑。
  - 新鲜失败 XML 保留在 GDCC `build/test-results/test`，类为 `gd.script.gdcc.api.analysis.CompletionServiceTest`、`gd.script.gdcc.frontend.sema.analyzer.support.FrontendExpressionSemanticSupportTest`；本轮未再运行 Gradle、未做 Java 或 IDEA 写入。等归因及明确授权。
  - **同名基线核对**：三方法均存在于提交后的 Phase 2 HEAD `24b3730f`（声明分别在 :453、:311、:2895），当前两个测试文件相对该 HEAD 零差异。补全方法有 Phase 2 定向报告具名 `PASS`，上轮固定整类 34/34；两个表达式方法正文在 Phase 2 此前 HEAD `8294b3b8` 与提交版完全相同，上一固定整类的新鲜 XML 汇总为 71/71、原 70 方法名单校验一致，均非改名或排除项。历史汇总未逐一打印这两个表达式方法名；证据为同名源码与整类/名单检查，不是本轮重新跑旧提交。三项均完成只读归因，Gradle 和 IDEA 写操作保持冻结。
  - **两测试 IDEA 只读前置**：`get_run_configurations` 健康探针成功；`CompletionServiceTest`、`FrontendExpressionSemanticSupportTest` 串行检查均零 ERROR、未超时。已有非错误检查项未改；无 `reformat`、无 Gradle。
- **独立复审**：Reviewer A、D 已在同一冻结版开始只读复审，不跑 Gradle，A、D 的独立初评均为 `REQUEST_CHANGES`。同步提供 24 类绿门、单列编译门两旧夹具和固定 Phase 2 三项未通过；本阶段不得封版，待归因、复验及独立报告。
- **独立复审 A（初评 `REQUEST_CHANGES`，报告 `81289e59…`）**：两项都已逐项核证，判定非缺陷；均未改代码、不记为已修复。待实际最终 diff 后请原 reviewer 复核证据；D 的初评在下方单列。
  - **A1，序列化兼容，驳回**：新 `IdentityHashSet` 和旧 JDK `SetFromMap` 的具体类名不同是提取工具的结果，不是项目持久化格式变更。仓库未发现 `ObjectInputStream` / `ObjectOutputStream` 或这些 frontend 图的可序列化载体；没有具体类名/线上格式迁移契约。已有旧流继续还原旧实现并满足 `Set`。建议的 `writeReplace` 不能改变已经写入的字节，移除 `Serializable` 反而会丢失原有能力。
  - **A2，骨架恢复数据合并，驳回**：`FrontendClassSkeletonBuilder.java:1137–1153` 在无列表时返回 `List.of()`，非空列表由新 `ArrayList` 收集；`:1168–1170` 在 owner 列表为空时已经直接返回 `typeRecoveries`。`:1171` 的 `addAll` 只修改经过上述分支检查的非空可变列表，不会修改 `List.of()`。
- **独立复审 A（复查 `APPROVE`）**：A 明确撤回 A1/A2；实际源码的可变列表分支、以及仓库不存在所称具体序列化/wire 契约，均否定初评疑虑。D3 扩展后的骨架修复对 A 无阻断；D 的复查结果单列。
- **独立复审 D（初评 `REQUEST_CHANGES`，报告 `faa0ad2d…`）**：下列六项已交限界复现/核证，初评时尚无核证；当前已完成限界复现与相关修复，行为验收见第三轮。只允许经证据支持的窄修，不授权大型架构改动。
  - **D1，写链前缀诊断**：核对目标不可写时，写入链已走过的失败前缀是否丢失应由其发布的诊断。 已复现：独立写目标在编辑入口 0 报、编译入口两条泛化 gate；写目标和右值双错时编辑入口只报 RHS。窄修待验。
  - **D2，数值来源贯穿 TypeTest/cast**：核对两种表达式在外层调用前是否漏传原数字错误锚点，是否产生调用回声或丢报。 已复现：`is` / `as` 包裹的溢出在编辑/编译入口各 3 报，原数字有 origin，wrapper、step、root 均未继承；保留无效目标先行失败的对照。窄修待验。
  - **D3，受损嵌套属性**：核对真实 parser 与骨架在嵌套类型恢复上的归属及是否双报。 已复现：原/空 manager 均有 parser + skeleton 双报；两个损坏 `Return` 的正交对照在原/空 manager 各计 3。已确认，窄修在途。
  - **D4，模块级路径扫描**：核对路径查询是否在入口热路径反复扫描整个模块；如果确认，保留修复前后真实负载/类、命令和实测时长。 已完成基线：fresh JVM，N=128/512/2048，每源真实 `self.`，各取 5 个样本，耗时中位 41.575/123.569/658.663 ms，分配中位 10.667/45.961/293.713 MiB；每轮 N 个错误及 claims。等待当前实现按同负载实测，不先标修复。
  - **D5，annotation bucket 扫描**：核对同一 bucket 是否被重复扫描；如果确认，与 D4 分开记录真实修复前后测试及耗时。 已复现：同 property 在 4,096 个投影时有 4,096 条 recoveries；12,288 项真实负载下基线 analyzer 中位 1955.8 ms，公开全分析首次 2164 ms。3A 正作窄修，修后需以相同负载和真实类复测，尚未验收。
  - **D6，LIR 夹具约束**：核对断言是否依赖无关的两个 block，而非稳定的语义证据。 已实现行为断言；发现此前 IDEA 给本次新增源码夹具引入 5 行空白改动，实施侧仅清掉这 5 行后已交接、两个文件停写。IDEA 在 CFG 文件 `reformat` 阶段请求超时、写入状态未确认，LIR 未调用；两文件 `git diff --check` 退出 `0`，不原样重试。等待 `runLowersSourceDictionaryPatternIntoHasGateAndKeyedFetch` 定向实跑和复审。
  - **D1/D2/D4 窄修已停写，待验收**：只涉及 `FrontendBodyOwnerProcedures` 及 `FrontendBodyOwnerProceduresExprTypeTest`、`FrontendSuperCallSemanticsTest` 两测试。D1 `subscriptWriteKeepsSelectedBaseErrorAndIndependentOperandErrorsInBothModes`；D2 `castAndTypeTestPassSelectedValueOriginToChainBeforeItsReportsInBothModes` 与 `castAndTypeTestKeepUnsupportedDeclaredTargetsAsRootOwnedFailures`；D4 `recoveryLookupKeepsSameRangeClaimsInSeparateSourceFiles`。待冻结版编译、逐方法验收；3C 另在新鲜进程按上列负载复测 D4 耗时、分配、诊断及 claims，不预先宣告提升。
- **独立复审 D（第一次复查 `REQUEST_CHANGES`）**：D2、D4、D5、D6 已关闭；D1、D3 仍开放。两项已交实施侧复现与针对边界的最小完整修正，尚未验收。
  - **D1 仍开放**：嵌套 receiver 的 propagator 在应保持非主动的情况下被提升，原因指向 false 标志未持久化。需复现并验证嵌套链中标志保留，不能只依赖此前通过的写入对照。 已用实际编译产物复现：nested binary 在双入口均报 inner+outer；unary 加独立 RHS 时 3 报、conditional 2 报；array/cast 在编译入口有回声，二重 subscript 的错误锚点不正确。待限定传播修正及公开入口复验。
  - **D3 仍开放**：`while` 条件缺少 child slot 映射。需按实际解析恢复位置复现，补齐该边界并保护无匹配损坏槽的 fallback；此前两个新方法通过不代表此边界已验证。 已用实际编译产物确认 `while`、`elif`、`for`、`assert`、`match`、参数默认值和注解槽的保留 AST 会造成多报；`assert.arguments` 自身是独立槽。只补齐实测的有限精确槽，不改架构；尚未验收。
    - **D3 第二轮窄修已停写，待正式验收**：`FrontendClassSkeletonBuilder` 与 `FrontendClassSkeletonTest` 两文件。按 13 个真实输入补齐条件、argument 等实测槽；同 owner 的另一 assert delimiter 只原样重放，match guard 缺 link 仍走保底。新增 `damagedLambdaValuesKeepTheirExactOwnedRecoveryAcrossControlAndArgumentSlots`、`assertDelimiterErrorStaysIndependentFromTheDamagedConditionOnTheSameOwner`，保留 `missingRecoveryForAnotherDamagedSlotKeepsTheSkeletonFallback`。内存预检 119/119，仅预检。此前 IDEA formatter 未确认恢复，后置保留挂起，不阻塞正式构建；等 D1 冻结，不跑 Gradle 或计时。
  - 原 D 下一次 `resume` 是连续第二次、已到上限；若仍需新一轮，另用全新 D。A 对第四轮候选的 `APPROVE` 不代表其已审阅将来的修订。两实施侧编辑期间不得清理、运行 Gradle/性能计时或 IDEA 格式化。独立 `FrontendCompileCheckAnalyzerTest` 仍单列两项已知 Phase 5E 旧夹具，不纳入绿门，不在本轮修复。
- **Phase 2 三个旧夹具的迁移已授权，编辑中**：只涉及 `CompletionServiceTest` 与 `FrontendExpressionSemanticSupportTest`，保留合法补全与纯 Sema 对照，单测 parser 跳过/无次生事实。与 D 各项分开追踪。Gradle 仍暂停，IDEA 格式化仅限获授权的已停写文件；其他文件不动。
  - **补全原 selector 已迁移并停写，待 Gradle**：`CompletionServiceTest.parenthesizedReceiverSkipsOnlyAsciiWhitespace` 保留六路。裸 CR 单独验证 exact lexical ERROR、声明/initializer 归属、跳过、`MEMBER_ACCESS` 替换区间及空候选；三个合法空白路径保有 `Vector2` 与 `x`；comment/continuation 应仍有 receiver fact 但不产候选。实施侧 JShell 探针 6/6，仅预检；仍要在最终固定套件复跑原 selector。 此文件 IDEA 后置 `reformat` 成功且 `errorsOnly` 零错误，未超时。
  - **两个表达式原 selector 已迁移并停写，待 Gradle**：`FrontendExpressionSemanticSupportTest` 保留两个原方法并增加 `endToEndTypeTestRejectsUnsupportedArrayTargetsWithoutParserRecovery`。真实 parser 跳过与无恢复记录的手工 AST 分开断言，确保抑制解析拥有的次生事实但不漏掉 Sema 独立拒绝。IDEA 后置挂起，Gradle 已在第三轮复验；只等待后续确认健康再作必要后置。

- **第三轮冻结编译、定向和固定回归（2026-11-23，D3 Return 专修中间候选）**：18 个生产、21 个测试源码，路径与内容聚合 SHA-256 `8ffe7db9f91551d8a9f9d764d45d10494ab9bd2f1a73e2815154cca61cf99231`；HEAD `24b3730f`、raw index、index entries、39 源码及文件状态在各次运行前后均未变，冻结前 `git diff --check` 通过。IDEA 只读健康探针返回后，`FrontendBodyOwnerProcedures` 的 `reformat` 109 秒仍无结果，已取消且写状态未确认；该文件及 D6、表达式测试、D3/D5 余下后置全部挂起，不原样重试，不挡 Gradle。
  - `./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（Gradle 报 25 秒），实际编译生产与测试。原 24 整类加 `CompletionServiceTest`、`FrontendExpressionSemanticSupportTest`，wrapper 退出 `0`（16 秒），26/26 新鲜 XML，共 1020/1020，零失败、错误、跳过。定向检验脚本曾把 D1 与 D4 方法的类名互换，导致方法清单两项未匹配；直接在同轮新鲜 XML 按真实类名补查，18 个重点方法全部通过，未重跑 26 类。D1 方法在 `FrontendBodyOwnerProceduresExprTypeTest`，D4 方法在 `FrontendSuperCallSemanticsTest`。
  - **D1/D2/D4**：四项窄修行为方法通过，包括编辑/编译中的选定诊断和既有失败对照、跨源同范围隔离。D4 等最终编译 class 在新鲜 JVM 的性能实测；Gradle 已释放测试窗口，未与计时并行。
  - **D3**：`FrontendClassSkeletonTest` 39/39；`damagedLambdaInitializerRetainsItsReturnErrorWithoutASkeletonEcho`、`distinctNestedReturnErrorsStaySeparateWithoutClaimingAnUnrelatedInitializer`、`damagedClassConstantInitializerRetainsItsReturnErrorWithoutASkeletonEcho` 均具名通过，覆盖原/空管理器、两个独立 return 与独立 initializer，及 const 名称屏蔽。实施侧对 D3/D5 的内存编译预检 115/115 不计入 Gradle。
  - **D5**：`FrontendAnnotationUsageAnalyzerTest` 30/30；`projectedAccessorAnnotationsClaimOnlyTheirOwnPropertyAnnotationErrors` 和 `discardedAccessorAnnotationUsesThePropertyRecoveryWithoutASecondError` 通过。真实 256 投影与错误 facet/code/range 对照逐项固定。实施侧在同一 harness 比较 12,288 负载下修前/修后，analyzer 中位 1853.06 → 14.60 ms、最大 1922.35 → 15.45 ms、N=12,288 的首次公开 pipeline 1883 → 49.67 ms，N 条诊断/claims 不变；仅比较同 harness 同批数据，不与先前单独收集的 1955.8 ms / 2164 ms 相减。计时与 Gradle 并行互斥；方法和环境见下方。
  - **D6、字典 CFG/LIR**：移除偶然的两个 block 约束后，`runLowersSourceDictionaryPatternIntoHasGateAndKeyedFetch` 具名通过；五个源码 CFG/LIR 方法均通过，两个整类 18/18、235/235，保持原语义证据。
  - **固定 Phase 2 三项已复验**：固定 23 整类原选择不变，wrapper 退出 `0`（Gradle 报 14 秒），23/23 新鲜 XML，共 817/817，零失败、错误和跳过。三个原同名失败方法和新增的 `endToEndTypeTestRejectsUnsupportedArrayTargetsWithoutParserRecovery` 均在 26 类定向与固定 23 类内逐名通过。
  - 独立 `FrontendCompileCheckAnalyzerTest` 未在本轮重跑，仍记上轮 104/106、两项 Phase 5E 已知旧夹具。等待实际性能报告及独立复审，不封版。
  - **D3 补充只读复现，另一个窄修在途**：真实源码透过内存编译的当前骨架仍会在嵌套局部 initializer、表达式、`if` 条件等非 `Return` owner 上复现同类 parser/skeleton 双报；已修的 `Return` 仍只有 parser 主报。只授权补齐这些实际 owner，不放宽语义门控或重构。当前 1020/1020 和 817/817 是 Return 专修中间候选的证据，不能替代最终版重编、定向与固定回归。D4 正在使用独占计时窗口，本会话不跑 Gradle/IDEA。
  - **D4/D5 中间候选计时交接**：D4 在 N=2,048 的中位耗时 658.663 → 495.019 ms，分配未下降；D5 在 N=12,288 的 analyzer 中位 1853.06 → 14.60 ms。原始比较口径、环境、全部数字与局限保存在同一共享空间 `doc/module_impl/frontend/frontend_gdparser_0_7_2_benchmark_evidence.md`；不是最终冻结版性能。

- **第四轮正式冻结验证（D3 非 `Return` 补齐候选，2026-11-23）**：18 生产、21 测试，共 39 Java 文件，路径与内容聚合 SHA-256 `e60b6302f4980c85c41772a21250806cd1211d7f9a967839f6137e7b8a797bdd`。全库 `git diff --check` 通过；HEAD `24b3730f`、raw index、index entries、文件状态及计划 diff 在编译、定向前后均未变。此前 IDEA 只读健康不代表 formatter 恢复；未调用新的后置，不把挂起算通过。
  - D3 完整窄修从 post-order 中匹配的 child slot 取得形状，只认领/重放精确来源，无匹配的另一损坏槽仍由骨架 fallback。两个新增测试 `nestedInitializerErrorsFollowTheDamagedValueSlotAndKeepIndependentErrors`、`missingRecoveryForAnotherDamagedSlotKeepsTheSkeletonFallback` 覆盖实际非 `Return` 路径和保底。实施侧内存预检 117/117，独立于正式 JUnit。
  - `./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（25 秒），实际编译生产与测试。原 26 整类 wrapper 退出 `0`（15 秒），26/26 新鲜 XML、1022/1022，无失败、错误、跳过。20/20 重点方法具名通过，含 D3 新增两个；骨架整类 41/41。
  - 已将此冻结证据交给协调方启动 A/D 复查。固定 Phase 2 23 类留最终清理窗口；上一轮 817/817 仅为 Return 中间候选。当前不再运行 Gradle/IDEA，为 D4/D5 顺序实测留出互斥窗口。未封版。

- **第五轮冻结验证（D1/D3 第二轮窄修，前一候选，2026-11-23）**：18 个生产 + 21 个测试，共 39 Java 文件，路径与内容聚合 SHA-256 `07a9599ff4b48a4c0e7e3303314c8841d1121a35641505002944c6ec2b0f6124`。三次运行前后 HEAD `24b3730f`、raw index `a664ce4af708f29de974ee4c602d0d57bd122f3d0d8007e44c5f804ff4832d08`、index entries `628067fe44b5f9e96a682cfb709d48980277d6f09cebcbf4e2b18dc9728a69a0`、文件状态、计划 diff 与冻住的源码内容均未变；全库 `git diff --check` 通过。IDEA 后置挂起，本轮不等 formatter。
  - `./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（Gradle 报 25 秒），实际编译生产和测试。随后原 26 整类 wrapper 退出 `0`（16 秒），26/26 新鲜 XML、1025/1025，重点方法逐名 27/27，无失败、错误或跳过。
  - D1 在实际选定的 value receiver final 路径保留错误来源，不改读链或 chain binding。`FrontendBodyOwnerProceduresExprTypeTest` 78/78；`subscriptWriteKeepsActualFailureOwnerThroughNestedValueReceiversInBothModes` PASS，8 种嵌套 receiver 在两个公开入口各精确 10 个锚点，含独立 RHS 与下标错误；原写前缀、bare-super、已解析写入、值位置赋值守卫仍通过。
  - D3 骨架 43/43，`damagedLambdaValuesKeepTheirExactOwnedRecoveryAcrossControlAndArgumentSlots`、`assertDelimiterErrorStaysIndependentFromTheDamagedConditionOnTheSameOwner` 与原 `missingRecoveryForAnotherDamagedSlotKeepsTheSkeletonFallback` 均具名 PASS。实际输入、独立 delimiter 及没有匹配 recovery 的保底分别验过；不借内存预检作正式结论。
  - 同一 SHA 上随后固定 Phase 2 23 整类 wrapper 退出 `0`（14 秒），23/23 新鲜 XML、817/817，9/9 重点方法具名通过，包含三个旧回归、TypeTest 对照和字典 CFG/LIR 五个源码方法；无失败、错误或跳过。独立编译门旧两项 Phase 5E 未在第五轮重跑，也不计入绿门。
  - 上列 SHA 已交 D 的第二次连续 `resume` 复审，复审结论见下。A 的 `APPROVE` 对应第四轮候选。IDEA 只读预收集探针返回，但首个文件检查未完成（请求在 140 秒挂起后取消，无结果），无格式化或源码改动。
- **独立复审 D（第二次连续复查 `REQUEST_CHANGES`）**：复查确认此前 D1 嵌套接收者和 D3 已报告槽的例子均已修复，D2、D4、D5、D6 保持关闭；同一机制另有下列两个边界仍开放。
  - **D1 新边界**：`GetNode` 叶子位于选定的 value receiver 时，诊断可能在写路径丢失。实际基线确认：`RefCounted` 中 `$Child` 作为写入接收者时，编辑入口零报、编译入口两条泛化错误；`preload(1)` 有同类结果，经过 unary 的 `$Child` 在编译入口也有泛化回声。保留 Node 读链可解析、合法 typed array 赋值 `$Child` 的正对照。窄修覆盖实际终端分支，不引入泛化 default；只写所属文件，未正式验收。
    - **D1 叶子窄修已停写，待验收**：`FrontendBodyOwnerProcedures` 与 `FrontendBodyOwnerProceduresExprTypeTest` 两文件。`GetNode` 显式给出自有失败；remaining support 只处理显式 `root-owned FAILED` 终端，范围限于 scoped final receiver。新增 `subscriptWriteReportsOwnedGetNodeAndPreloadFailuresInBothModes`、`subscriptWriteKeepsResolvedGetNodeValuesAndTheirOwnAssignmentOutcomeInBothModes`，前两项 D1 方法均保留。等待 D3 停写；不跑 Gradle，不重试此前挂起的 IDEA。
  - **D3 新边界**：同一 `MatchSection` facet 有两个损坏 child，仅一个匹配 parser recovery 后，另一个 child 的骨架 fallback 会丢失。已独立复现：真实 parser 产生两条 recovery；分别只保留第一项或最后一项，并从原 manager 移除相应记录时，两个方向均仅保留剩余诊断/claim，未匹配 child 缺骨架 fallback。实施侧在实测共享 pattern/annotation argument bucket 内按 child 精确区分 owner、facet 和范围，只认领匹配项；未匹配 child 仍独立保底。窄修在途，未正式验收。
  - `07a9599…` 及 1025/1025、817/817 是上述两项新边界发现前的候选，不是最终验收。原 D 已达连续两次 `resume` 上限；窄修停写且验证后，由新的 D reviewer 接手，不再续用原会话。IDEA、Gradle、timing 及最终清理均暂停，直至两项交接。

- **第六轮冻结验证（D1 终端 / D3 共享 facet 窄修，2026-11-23）**：39 Java（18 生产、21 测试）的路径与内容聚合 SHA-256 `9283de1c7ed0e7f2cc9ac163b8bb0c173d199328e107e613477be47ec24d03fe`。HEAD `24b3730f`、raw index `a664ce4af708f29de974ee4c602d0d57bd122f3d0d8007e44c5f804ff4832d08`、index entries `628067fe44b5f9e96a682cfb709d48980277d6f09cebcbf4e2b18dc9728a69a0`、status 和计划 diff 在三次运行前后不变；全库 `git diff --check` 通过。
  - `./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（Gradle 报 26 秒），实际编译生产与测试；原 26 整类 wrapper 退出 `0`（16 秒），26/26 新鲜 XML，1031/1031，33/33 重点方法逐名证实，无失败、错误或跳过。
  - D1 `FrontendBodyOwnerProceduresExprTypeTest` 80/80，新增 `subscriptWriteReportsOwnedGetNodeAndPreloadFailuresInBothModes`、`subscriptWriteKeepsResolvedGetNodeValuesAndTheirOwnAssignmentOutcomeInBothModes` 及原 `subscriptWriteKeepsActualFailureOwnerThroughNestedValueReceiversInBothModes`、`subscriptWriteKeepsSelectedBaseErrorAndIndependentOperandErrorsInBothModes` 均 PASS。
  - D3 两骨架文件已停写。共享 pattern/annotation facet 按唯一子区间匹配，保留 recovery 原序，每条至多认领一次；同一损坏 child 的多条错误全部保留，未匹配的损坏 child 仍独立 fallback；实现避免 bucket × child 的全配对扫描，未做新计时。内存预检 123/123，独立于 JUnit。`FrontendClassSkeletonTest` 47/47，四个新方法 `oneRetainedRecoveryCannotCoverTwoBrokenPatternsInTheSameSection`、`oneRetainedRecoveryCannotCoverTwoBrokenAnnotationArguments`、`sharedPatternRecoveriesKeepAllErrorsInADamagedChildButDoNotClaimItsHealthySibling`、`zeroWidthRecoveryAtATouchingPatternBoundaryRemainsIndependent` 均具名通过，前两轮相关守卫仍通过。
  - 同一 SHA 随后固定 Phase 2 23 整类 wrapper 退出 `0`（14 秒），23/23 新鲜 XML、817/817，9/9 重点方法；零失败、错误或跳过。独立编译门 Phase 5E 旧两项未重跑，不计入绿门。
  - 全新 D reviewer `785b2516…` 已开始只读审阅同一 `9283de1c…` SHA 上的 D1 叶子与 D3 部分恢复窄修；两套正式结果 1031/1031、817/817 已交，该候选的复查结论如下。先前 IDEA 文件检查挂起，未见健康恢复证据，不原样重试；未调 formatter，未执行 Gradle、性能计时或清理。
- **全新 D `785b2516…`（`REQUEST_CHANGES`）**：D3 全量/部分 recovery、唯一子区间、未匹配保底均核证关闭。D2/D4/D5/D6 维持关闭。仅 D1 下列两个子路径仍开放，交实施侧在现有私有 Body/ExprType 路径内复现并窄修；不改架构。
  1. `preload` 传播时丢失诊断路径。
  2. bare call 在 actual failed getter argument 完成 finalization 后仍返回 preview issue，导致 lookup 路径丢失。
  - **实际编译产物复现**：溢出实参的 `preload` 写接收者、`range($Child)` 写接收者均为编辑入口 1 条、编译入口 3 条；普通 `preload` 读路径 2/2。`Array` 构造、bare `super` 与普通 bare function 的失败实参重试同为 1/3，候选方案由私有 lookup 同时覆盖。`preload(1)` 自有错误 1/1、健康正例 0/0，作独立对照。仍待同文件窄修；不新增生产文件或 API，不算验收。
  - `9283de1c…` 的第六轮正式测试仍为该候选的证据，不能证明上述两个新路径已修复。停写并新一轮验证后可 `resume` 全新 D `785b2516…`。实施中不做清理、Gradle、IDEA 写操作或性能计时。

- **第七轮冻结验证（D1 `preload` 与裸调用重试窄修，2026-11-23）**：只修改 `FrontendBodyOwnerProcedures`、`FrontendBodyOwnerProceduresExprTypeTest`；39 Java（18/21）路径与内容聚合 SHA-256 `7b7eb7c8e0a2f1f72494f59f41280508c3bf5a37f81ad55366a0e733fe76e8ef`。三次运行前后 HEAD `24b3730f`、raw index `a664ce4a…`、index entries `628067fe…`、文件状态及计划 diff 不变；全库 `git diff --check` 通过。IDEA 旧挂起，不重试。
  - 将 preview 选择的同一 AST 实参用于 final 结果重试；有歧义不选，不借后续实参失败，不改变现有路由或添加 API。`./gradlew classes testClasses --no-daemon --info --console=plain` 退出 `0`（Gradle 报 21 秒），实际编译生产及测试。
  - 原 26 整类 wrapper 退出 `0`（16 秒），26/26 新鲜 XML、1034/1034，36/36 重点方法具名证实；`FrontendBodyOwnerProceduresExprTypeTest` 83/83，`FrontendClassSkeletonTest` 47/47。新增 `preloadKeepsItsSelectedPathFailureInReadAndWritePositionsInBothModes`、`subscriptWriteCallRetryKeepsTheSelectedOriginalArgumentInBothModes`、`subscriptWriteCallRetryDoesNotBorrowALaterArgumentsFailureInBothModes` 及既有 D1/D3 守卫均 PASS。
  - 同 SHA 串行固定 23 类 wrapper 退出 `0`（14 秒），23/23 新鲜 XML、817/817，9/9 重点方法。两组均无失败、错误或跳过；独立 Phase 5E 旧两项未重跑，不计入绿门。
  - 第七轮测试窗口已释放。D `785b2516…` 已 `resume`，只查同一 `7b7eb7c…` SHA 的两个 D1 开放点；3C 只读实类 smoke 同期进行。等待两报告，不做 Java 写入、IDEA 清理、Gradle 或性能计时。

- **独立审阅最终门**：A 与最终 D 均 `APPROVE`，D1–D6 全部关闭，无待决。进入只读清理 inventory：以第七轮冻结 39 路径对 `HEAD` 的新行范围为准，旧行号不可用。只收集本次相关 Java 风格、import、生产真实 NPE 与冗余分支；暂不自行改 Java、格式化、编译或计时。字典源码端到端前轮已证实，阶段待办仍等清理后的最终漂移核验。

#### 最终 IDEA 清理白名单（只读检查挂起）

**只读 inventory 结果**：`7b7eb7c…` 的最新 39 路径行号在共享 `doc/module_impl/frontend/frontend_gdparser_0_7_2_idea_inventory.md`。两个状态探针均返回 6 项，但首个 `IdentityHashSet` 文件检查和异参 `FrontendLoopControlFlowAnalyzer`（6500 ms 参数）都在 MCP 请求层超时。两轮覆盖均 0/39、后续未调用；无可确认的诊断，不是零警告。不再重试，未做 Java/IDEA 写入、Gradle 或计时。

**手工兜底进行中**：A 与最终 D 的独立审阅已完成，D1–D6 关闭。IDE 检查不完整且不再重试；协调方已将最新 new-side hunks 按不重叠归属交四位实施者手工查验，仅 Java 风格、import、生产真实 NPE 和冗余分支，确认后才做最小修订。手工结果不是 IDE 统计。待全部停写再跑最终 Gradle；D4/D5 仅在最终构建之后顺序实测，彼此及与 Gradle 不并行。

- **已交接的手工范围**：CFG/LIR 两文件检查完毕、0 改动；3B/utility/历史 16 文件检查完毕，三个路径五处风格处理（`FrontendCfgGraphBuilder` 的 import/order、`var` 与缩进；`FrontendInterfacePhaseTest`、`FrontendLambdaIdentityAnalyzerTest` 改 `getFirst`）。实施侧未报告生产 NPE 或行为改动；没有 IDE 警告数据。待余下路径交接后冻结，不先跑 Gradle 或计时。
- **3C 手工清理停写**：检查九个路径，只在 `FrontendBodyOwnerProcedures.publishReduction` 调整一处，将两个冗余布尔值改成显式分流：primary 与 consequence/无 origin。实施侧报告等价，其余八文件无改。最终仍用原 26 整类和固定 23 整类验收，不把手工结果当成 IDE 统计；当时尚待 3A 停写，未构建。
- **3A 手工清理停写**：12 路径核对完成，保留 `FrontendAnnotationUsageAnalyzer:270`、`FrontendParameterDefaultMetadataOwner:275–276` 两处私有 `TreeMap` 排除 null 的不变量处理，待 Java 编译；有无对应 IDEA 诊断或其他冗余还需实读。全部 Java 停写。用户已解除 IDE 模态，只准串行只读 warnings 检查，不调用 `reformat_file`。在途队列结束才接查 3A，不并发。

**模态解除后完整只读检查**：27 + 12，实际 39/39，无超时及路径字节漂移。135 个 changed-hunk 提示中，测试 NPE 等排除；未确认生产 NPE 或 import。候选与全部 `///` 行号已分组至共享 `doc/module_impl/frontend/frontend_gdparser_0_7_2_idea_inventory.md`，限界修订已分派；3A 两处手工不变量未报警。没有调用 `reformat_file` 或执行 Java 写入、Gradle、计时。

**IDE 诊断窄修已复验**：18 个触及路径只读复扫，38 项分派提示 → 0，无新增 changed-hunk 提示；不等于全仓无警告。只清已确认的警告和四个文件的 25 行 text-block 行尾空格，未调用 formatter。

**旧夹具迁移前的冻结验收**：39 Java 聚合 SHA-256 `8c9d123fa5d2cf2ee473ead42cecbc213851d24209cd08678380bce94a1ca64d`，HEAD/index/状态及 `git diff --check` 无漂移。实际编译 0；原 26 类 1034/1034、固定 23 类 817/817，同 SHA，重点 36/36 与 9/9。五个字典源码 CFG/LIR 方法无漂移。单列 `FrontendCompileCheckAnalyzerTest` 104/106（exit 1），精确仍是既有两项 Phase 5E，不排除、不计绿门。可复核路径/selector/证据在共享 `doc/module_impl/frontend/frontend_gdparser_0_7_2_final_verification.md`。D4/D5 仅作可选旁证，详细交接已存；性能不作为交付项，不再测量。

**Phase 3 已封版（含 3A–3C、字典验收与 `IdentityHashSet`）**：A、最终 D 批准，D1–D6 关闭。仅迁移两条同名 `FrontendCompileCheckAnalyzerTest` 旧夹具，未改生产。IDEA 仅只读，原 12 条提示、0 新增/ERROR。冻结 40 Java（18 生产、22 测试）SHA-256 `30ea36e956ebab49a7713072d54a764528e9e97d5e5c6763cc1d7744aaceff29`。编译退出 `0`，原 26 类加编译门共 27 类 **1140/1140**（编译门 **106/106**），固定 23 类 **817/817**，零失败、错误、跳过；重点 39/39、10/10。两旧夹具及独立构造器恢复守卫、五个字典源码方法均具名通过。HEAD/index 不变，`git diff --check`（含 cached）通过。Phase 5E 仅上述两项完成，整体仍待实施；未运行全套或原生测试。详细证据见上方共享验证记录。

第四轮冻结时的 39 Java 路径、changed-hunk 行号及仅清理本次变更的规则已迁入同一工作共享空间的 `doc/module_impl/frontend/frontend_gdparser_0_7_2_idea_cleanup_whitelist.md`（快照 `e60b6302…`）。旧行号不能用于第六轮；双审与授权后按当前 SHA 重新生成。未格式化、未清理。

### Phase 4：纯 Java 8-Kind 补全服务切换、跳过门控分流与同行空套件作用域锚定（3 个文件）
- **涉及文件（3 个）**：
  1. `src/main/java/gd/script/gdcc/api/analysis/CompletionContextKind.java`（新增 `PARAMETER_NAME`、`SUITE_START`、`EXPECTED_KEYWORD`）
  2. `src/main/java/gd/script/gdcc/api/analysis/CompletionCandidateKind.java`（新增 `KEYWORD`）
  3. `src/main/java/gd/script/gdcc/api/analysis/FrontendSnapshotCompletionService.java`（切换 `GdScriptParserFacade`、在重解析前短路拦截 `view.parseFailed()`、修复 `collectDirectInnerClasses` `trimToNull` 防御、将 `CALL_ARGUMENT`/`PARAMETER_NAME`/`UNKNOWN`/`EXPECTED_KEYWORD`/`SUITE_START` 统一前置于光标跳过门控、基于 `COMPLETION_FACADE.tokenize` + `isSameLogicalLineGap` + `colonToken.startByte()` 实现含宿主冒号归属验证与 `lambdaPlans()` 准入检查的 `SUITE_START` `BlockScope` 符号 + `KEYWORD` 枚举）
- **阶段验收**：配合 `CompletionServiceTest` 与 `SnapshotQueryEdgeTest` 迁移后运行 `script/run-gradle-targeted-tests.sh --tests CompletionServiceTest,FrontendSnapshotQueryServiceTest,SnapshotQueryEdgeTest` 及 `ORG_GRADLE_PROJECT_includeEditorAddonTest=true script/run-gradle-targeted-tests.sh --tests gd.script.gdcc.api.EditorAddonDiagnosticsFixtureTest`（确认实际执行测试数 > 0 且 100% 通过）。

#### Phase 4 实施状态（已完成）

- **未改源码基线已验证**：`cccfc703` 上按计划运行标准三类，`CompletionServiceTest` 34/34、`FrontendSnapshotQueryServiceTest` 17/17、`SnapshotQueryEdgeTest` 9/9，共 **60/60**，三份新鲜 JUnit XML、零失败/错误/跳过。基线不代表新增补全行为已实现。
- **公开枚举已实施并冻结**：新增上下文 `PARAMETER_NAME`、`SUITE_START`、`EXPECTED_KEYWORD` 及候选 `KEYWORD`。旧服务的 `switch` 表达式原先穷尽五种公开上下文，需要先补齐编译分支；红门仅允许为不可达的新枚举值补齐分支，旧解析入口和实际路由行为不变。首批测试冻结并确认可编译后执行精简红门；编译错误不算行为失败。
- **首批测试红门已验证**：仅在旧服务的空候选 `case` 加入三个不可达枚举值，逐字证明服务其余代码不变。三项均编译、执行并在预期断言处暴露原缺陷：中缀 `not` 后误报 `UNKNOWN`，无名内部类构造候选时抛 NPE，`parseFailed` 仍返回 `IDENTIFIER` 与 `[60,65)` 替换范围（应为 `UNKNOWN` 与 `[62,62)`）。两份新鲜 XML，**3 项执行，3 项预期失败，零跳过**；红门验证的是测试能检出旧问题，不是修复已通过。后续待在新实现上复跑。
- **纯 Java 路由已实施，定向验证通过**：切换 `GdScriptParserFacade` 与八类映射。非语义分支先于光标门控，三类语义分支继续使用原有跳过逻辑。`SUITE_START` 分流接入专用候选实现。
- **重解析前失败短路已实施，定向验证通过**：`parseFailed` 单元在调用补全解析器前返回 `UNKNOWN`、光标零宽范围和空候选。
- **缺名防御已实施，定向验证通过**：内部类候选名称经 `StringUtil.trimToNull` 过滤后再构造，无名节点不影响合法兄弟候选。
- **同逻辑行套件锚定与可见性已实施，定向验证通过**：覆盖冒号归属、续行空隙、跳过宿主和已发布 Lambda 资格、冒号字节处的声明顺序及语句关键字。
- **专项测试首轮唯一失败已归因并更正**：首轮标准三类 **92/93**，仅 `suiteStartCannotBorrowLfBeyondTheCursor` 的正向对照选错光标。对同一源码核验 GDParser 0.7.2 与冻结 API：字节 21（CR 与 LF 之间）为 `SUITE_START`、无候选；32（完整续行空隙末尾的缩进处）为 `SUITE_START`、有 `seed`；33（`pass` 起点）由上游按已有词元分类为 `UNKNOWN`。仅把正向光标从 33 移到 32 并更新说明，保留同一源码、负向断言与 `SUITE_START`、`seed` 的正向预期；生产代码逐字不变。
- **复验通过，待双审**：同一冻结五 Java 路径聚合 `7a57ebbc4ba27f987170039a813bb1bef29771703001e84bbe7bd59447734772` 上，`classes` 退出 0（生产字节不变，编译任务 `UP-TO-DATE`）；标准三类 **93/93**（66+17+10，含六组共 21 份具名参数数据）、带标签 Addon JVM 夹具 **5/5**。四份新鲜 XML，零失败/错误/跳过，三条红门和光标两侧对照均通过。IDEA 只读无新增警告、错误或报告超时，旧生产解析器引用零匹配；HEAD/index 不变。等待 A/D 同候选评审及清理后终门，不标记完成，不执行 Phase 5 rollout 或正式规则文档同步。
- **同一冻结候选的首轮双审已结束，阶段未完成**：A `APPROVE`（无发现）；D `REQUEST_CHANGES`。D 观察到两项：① 阻断项，`AstUnitIndex` 对未配对 UTF-16 代理项的 UTF-8 长度计算不一致，公开行列补全的套件路径会发生数组越界；② 中等项，`IDENTIFIER` 空槽光标位于跳过声明的右边界、之后只有尾随空白时，会错误给出候选。当前仅编写两条针对性回归，先在冻结的原生产实现上运行红门，再改生产代码；待修复、复审及清理后终门前不标记完成。
- **D 两项在原生产冻结版本上的红门已验证**：三条选择器执行 **11 项，6 项预期失败、5 项对照通过，零跳过**。独立高/低代理项均在行列套件查询发生数组越界，合法代理对通过；损坏字典的四种尾随空隙误出候选，EOF 无尾随空白的损坏对照及三个健康字典值槽通过。冻结源文件和索引未变。待修改生产代码后在新冻结版本复跑。
- **坐标对应修复已实施，回归通过**：为已确认的坐标阻断项纳入 `src/main/java/gd/script/gdcc/api/analysis/AstUnitIndex.java`。行列字节转换和实际 UTF-8 编码一致，孤立高/低代理项及有效代理对三例均通过。
- **跳过声明尾随空隙修复已实施，回归通过**：`FrontendSnapshotCompletionService.java` 在 `IDENTIFIER` 零宽候选路径校验空隙归属。五个受损字典值槽均无候选，三个健康字典值槽仍返回可见参数；两修复均未改红门断言。
- **六 Java 修复候选定向验收通过，待 A/D 复审**：同一冻结聚合 `b1538e51652d2e3643dbd2906731443ff523ce6d99bafe0e02d760533769c5c3` 上，`classes` 实际编译退出 0；标准三类 **104/104**（77+17+10，维持原 93 项并加入 D 的 11 个回归实例）；带标签的 Addon JVM 夹具 **5/5**。四份新鲜 XML 的用例显示名与旧门及冻结数据逐字匹配，零失败/错误/跳过。IDEA 六文件零错误/超时，保留两条未使用的既有索引方法提示与十二条测试可空提示；旧生产解析器引用仍为零，HEAD/index 与限定范围不变。待 A/D 同候选复审、清理许可和清理后终门，不标记阶段完成。
- **A/D 同候选复审均 `APPROVE`**：Java binary diff SHA-256 `34920d9b549c072e0a766360ac7cb341e18138e96069d7798e80c91ffd4d6a88`。D 复查 17 项真实 API 探针；A 确认无新增回归；两项审阅问题均已关闭。
- **Phase 4 已完成**：白名单只读终检无错误、超时或可清理项，六 Java 文件零改动，保留范围外两条既有未使用方法警告及十二条测试可空警告。最终六 Java 聚合 `b1538e51652d2e3643dbd2906731443ff523ce6d99bafe0e02d760533769c5c3`、Java binary diff `34920d9b549c072e0a766360ac7cb341e18138e96069d7798e80c91ffd4d6a88` 与 A/D 批准及实际编译、标准 **104/104**、Addon JVM **5/5** 完全一致（零失败、错误、跳过），未重复运行 Gradle。除原三生产、两测试文件外，仅为 D 的已确认坐标阻断项纳入 `AstUnitIndex.java`。HEAD/index 不变，限定范围及全局/暂存 diff-check 通过；无未关闭的 Phase 4 审阅问题。未实施 Phase 5，不改正式规则文档，不暂存、不提交。

### Phase 5：受影响单测迁移、新增正反回归测试与源文档同步（每批严格 ≤ 5 文件）
- **Batch 5A（解析行为与字典模式/最小整数 CFG 单测，5 个文件）**：
  - `FrontendCastParseBehaviorTest`、`FrontendMatchParseBehaviorTest`、`FrontendCfgGraphBuilderMatchTest`（新增 `{"a", "b": var y}` 闭合混合模式、经 `EvaluationPolicy.matchConstant()` + `ConstantValueItem` 折叠的 `{1 + 2, ..}` 与 `{null: _, &"ok": _, ^'Node/Child': _, Side.SIDE_LEFT + 1: _, Vector2.AXIS_X + 1: _, (&"a" if true else &"b"): _, -9223372036854775808: _, ..}` 开放/闭合字典模式 CFG 链式测试，以及执行体 `var minimum = -9223372036854775808` 首选结果 ID 保留与 `return -9223372036854775808` `IntConstantItem(Long.MIN_VALUE)` 测试）、`FrontendConstParseBehaviorTest`、`FrontendEnumParseBehaviorTest`
- **Batch 5B（容器/条件/骨架/链绑定单测，5 个文件）**：
  - `FrontendContainerLiteralParseBehaviorTest`（含值位置 `[1, 2, ..]` / `{"x": 1, ..}` 迁移为 `SLOT_ARRAY_ELEMENT` / `SLOT_DICTIONARY_KEY` 负向断言）、`FrontendConditionalParseBehaviorTest`、`FrontendEnumSkeletonTest`（含 `"x"` / `1.5` 非整数初值回归骨架 `sema.enum_declaration` 单归属及经公开 `FrontendSemanticAnalyzer.analyze` 验收的 `enum Broken { = 1 }` 解析去重）、`FrontendClassSkeletonTest`（保留未知类名直接骨架 `Variant` 回退测试，通过公开 `FrontendSemanticAnalyzer.analyze` 验收 `var nested_bag: Array[Array[int]]` 解析错误跳过属性且兄弟属性保留、真实缺名内部类 `class:` 单错不重报、以及超深嵌套占位 `class Deep:` 在原管理器与空管理器下均仅报 `parse.nesting.depth_exceeded`）、`FrontendBodyOwnerProceduresChainBindingTest`（含 `v.` / `self. = 2` 接收者保留与 `[super.payload, 1 + "a"]` 双错无回声验证）
- **Batch 5C（恢复、参数默认、循环控制、裸 Lambda、Super 单测，5 个文件）**：
  - `FrontendBareLambdaStatementTest`（通过公开 `FrontendSemanticAnalyzer.analyze` 验收无恢复记录手工 `ExpressionStatement(LambdaExpression)` 恰好 1 错、不发布 callable、不占号）、`FrontendErrorRecoveryIntegrationTest`（含 `")\nvar after = 1\n"` 在 `analyze` 与 `analyzeForCompile` 双入口新鲜管理器各恰好 1 错且 `after` 可分析；`func f(x:, y: int): pass` 与归属在 `TypeRef` 上的 `"type.argument"` 受损类型槽位全流程唯一 1 条错误，并在保留 `A` 与语义 claim 的前提下清空 `analysisData` 快照后用空 `B` 调编译门、**执行 `analysisData.updateDiagnostics(B.snapshot())` 发布中间解析快照后再回到 `A` 调编译门**，验证 `B` 仅产原始解析码且 `A` 仍仅保留原 `sema.type_resolution` 零重复）、`FrontendParameterDefaultMetadataOwnerTest`（含 `func f(x = super): pass` 在原管理器与空管理器下均回收 `_default_` 且不叠加 `sema.parameter_default`）、`FrontendLoopControlFlowAnalyzerTest`（含手工循环外 `break` 及同合成区间 `break`+`continue` 经 `analyze(A)` 后单独调编译门 `(analysisData, B)` 时精确保留全部语义错误）、`FrontendSuperCallSemanticsTest`（含 `return super.payload.hp` 与 `obj.take(super.payload)` 在原管理器与空管理器下均仅报 `payload` 零外层回声）
- **Batch 5D（补全、API 诊断单测与探针清理，5 个文件）**：
  - 更新 `CompletionServiceTest`（覆盖方法体内 `var` / 续行注释 / 受损签名正向、丢弃重名参数 / 块内局部 `const` 初值 / 参数默认值 / 类属性初值空候选对照、普通换行与行尾 `#` 注释换行阻断及自身局部排除的 `SUITE_START`、落在跳过子树内的 `(x not |)` `EXPECTED_KEYWORD` 与 `PARAMETER_NAME`）、`AnalysisRunnerRecoveryTest`、`ApiAnalyzeTest`、`ApiCompileDiagnosticsTest`（含 `parseFailed` 单元复用空管理器调编译门时精确产出唯一 1 条 `parse.internal` 且当 `analysisData.diagnostics()` 已含原异常诊断时完整保留原始 `"Unexpected parser failure: ..."` 消息，以及已有 `analysisData` 配全新空管理器直调编译门不漏报 `_init` `return 1`）；删除无断言临时探针 `src/test/java/gd/script/gdcc/api/TmpDiagDump3Test.java`。
- **Batch 5E（类型检查、受损子树标注、编译门与失败快照边界单测，4 个文件）**：
  - `FrontendTypeCheckAnalyzerTest`（迁移 `:1231` 的 `_init` 零解析诊断前置假设，新增 `_init` / 无箭头 `_static_init` 带值返回去重与保底测试）、`FrontendErrorSubtreeAnalyzerTest`、`FrontendCompileCheckAnalyzerTest`（新增 `Worker.new(seed)` 在 `analyzeForCompile` 后对空管理器与原管理器再次调编译门均保持唯一 1 条构造器 `sema.compile_check` 且不吞 `sema.call_resolution`、`MissingAttributeStep` 编译门零异常与单锚点验证、`var x := value as + 1`、`var x : \\\n = 1`、`for in arr:`、以及 `const BAD = +9223372036854775808` 仅报唯一 1 条字面量错误 vs `const BAD = [1]` 保留声明级 `sema.compile_check` 并列对照）、`SnapshotQueryEdgeTest`（补充 `parseFailed` 单元补全不触发重解析且稳定返回空 `UNKNOWN`）
- **Batch 5F（注解所有权、重名形参与循环外 CFG 守卫单测，4 个文件）**：
  - `FrontendAnnotationUsageAnalyzerTest`（源码级 `@tool`/`@onready`/`@export` 位置与词法错误解析去重、合法 `@tool` 后接 `@tool(1)` 保持 `isTool == true` 且 `A -> B` 空管理器编译门重放完整保留两条不同消息的同区间解析错误 vs 单独无效 `@tool` 为 `false`、以及空管理器/手工 AST `sema.annotation_usage` 保底）、`FrontendClassSkeletonAnnotationTest`（区分无合法顶层 `@tool` 时 `isTool == false` 与前序合法 `@tool` 共存受损 `@tool(1)` 时保持 `isTool == true` 的解析诊断契约）、`FrontendVariableAnalyzerTest`（`func ping(value: int, value):` 源码解析去重与手工双同名参数 `sema.variable_binding` 保底）、`FrontendCfgGraphBuilderTest`（保持 `parseModule` 严格零解析诊断守卫，改用手工循环外 `BreakStatement`/`ContinueStatement` 块锁定 `"loop frame"` 快速失败）
- **Batch 5G（直接调用、`void`/嵌套集合、最小整数与统一常量求值/`match` 字典键语义单测，5 个文件）**：
  - `FrontendExpressionSemanticSupportTest`（拆分源码 `as void`/`Array[Array[int]]`/`self.make_cb()()` 解析恢复断言与手工 AST Sema 拒绝测试，新增超界裸整数字面量 `FAILED` 定型断言）、`FrontendBodyOwnerProceduresExprTypeTest`（源码 `helper.bind(1)()` / `self.make_cb()()` 解析去重与手工 `CallExpression` `"Direct invocation of callable values"` `UNSUPPORTED` 路由，新增 `-9223372036854775808` / `-0x8000000000000000` `RESOLVED(int)`、裸 `9223372036854775808`、`+9223372036854775808` 与 `self.take(+9223372036854775808)` 在 `analyze` 与 `analyzeForCompile` 下均严格产出唯一 1 条不含 `+` 的字面量范围错误且调用步骤保持 `FAILED`；分别用 `(9223372036854775808).foo`、`(+9223372036854775808).foo`、`(0x8000000000000000).missing_method().tail` 以及 `(9223372036854775808).foo = 1` 验收：零解析错误，直接数字链头断言 `AttributeExpression.base()` 为 `LiteralExpression`；两入口均仅数字 token 有一条 `sema.expression_resolution`，链与受影响步骤保持 `FAILED`；赋值用例另断言赋值根为 `FAILED` 且其来源锚点是同一个数字。用 `(9223372036854775808).foo = missing_identifier` 对照：数字与独立右值错误均保留，不应新增成员、调用或赋值根诊断。普通下标写入单独测试：`var items: Array[int] = [0]` 后执行 `items[+9223372036854775808] = 1`，`analyze`、`analyzeForCompile` 都仅在数字 token 发一条 `sema.expression_resolution`；赋值根为 `FAILED`，用 `assertSame` 验证原始左值和赋值根的 `primaryAnchor` 均为索引中的数字对象。基底失败优先时不得借用索引来源；目标自身不可写也不得消掉它的独立错误。另测合法左值 `var n: int = 0` 后执行 `n = +9223372036854775808`：根为 `FAILED`，双入口仅报右侧数字；赋值两侧使用相同超界词素时以 `assertSame` 验证根锚点为左侧数字，两数字各一错。为合法接收者的属性下标、多实参调用和嵌套调用各设夹具：归约选中的实参节点身份正确，若该实参继承数字来源，调用/下标及后续步骤也继承该锚点且不重报；首个失败实参无登记来源、后续实参有溢出时不得借用后者。独立对照：`return (-9223372036854775808)` 为 `RESOLVED(int)` 且可编译，`(-9223372036854775808).missing_member` 的接收者仍为合法 `int`，保留成员错误而无溢出诊断。另验收 `&'name'`/`^'Node/Child'`/`&"""b"""`/`^"""a"""` 定型测试）、`FrontendAnalysisInspectionToolTest`（手工 `CallExpression` 继续锁定 `CALL_DERIVED` 报告展示，源码路径验证跳过语句契约）、`FrontendConstantEvaluatorTest`（锁定 `EvaluationPolicy.general()` 继续拒绝 `null`/`string_name`/`node_path`、`isSupportedConstantType` 对三者保持 `false`、以及 `EvaluationPolicy.matchConstant()` 正向求值 `NullValue`/`StringNameValue`/`NodePathValue`、单/三引号字面量与 `(&"a" if true else &"b")`）、`FrontendMatchSemanticsTest`（锁定 `{1 + 2, ..}`、`{null: _, &"ok": _, ^'Node': _, Side.SIDE_LEFT: _, Side.SIDE_LEFT + 1: _, Vector2.AXIS_X: _, Vector2.AXIS_X + 1: _, LOCAL_CONST + 1: _, (&"a" if true else &"b"): _, -9223372036854775808: _}` 全链路折叠并通过编译门、同组对照验证普通局部 `const` 对 `Side.SIDE_LEFT` / `Vector2.AXIS_X` 保持既有拒绝契约不变、裸 `{Side: _}` 拒为非常量键、非恒定键 `{runtime_var + 1: _}` / `{Other.State["IDLE"]: _}` 唯一报 `"Expression in dictionary pattern key must be a constant."`、超界 `{9223372036854775808: _}` 与 `{+9223372036854775808: _}` 唯一报 `sema.expression_resolution` 无回声）
- **Batch 5H（常量值模型、导出注解最小整数与 LIR 常量物化/体降级端到端单测，5 个文件）**：
  - `GdConstantValueTest`（验证 `NullValue`/`StringNameValue`/`NodePathValue` 的 `type()`、非空校验及 `isSupportedConstantType` 对三者保持 `false`）、`FrontendExportAnnotationSupportTest`（验证 `@export_range(-9223372036854775808, 0)` 产出 `"-9223372036854775808,0"` 且裸 `9223372036854775808` 继续拒绝）、`FrontendConstantMaterializationTest`（验证 `materializeConstantValue` 对 `NullValue`/`StringNameValue`/`NodePathValue` 分别产出 `LiteralNilInsn`/`LiteralStringNameInsn`/`LiteralNodePathInsn`）、`FrontendBodyLoweringSupportTest`（验证 `ConstantValueItem` 的 `TEMP_SLOT` 物化类型推导）、`FrontendLoweringBodyInsnPassTest`（端到端验证 `match` 复合/特殊常量字典键、`var minimum = -9223372036854775808`、`return -9223372036854775808` 及单/三引号 `&`/`^` 字面量生成精确 LIR 指令且零异常）
- **Batch 5I（Source-of-Truth 文档同步，仅在上述全部批次代码与测试全绿后分四小批执行，每批 ≤ 5 个文件）**：
  - 小批 1（5 个文件）：`frontend_rules.md`、`diagnostic_manager.md`、`frontend_lsp_foundation_implementation.md`、`frontend_enum_implementation.md`、`frontend_super_call_implementation.md`
  - 小批 2（5 个文件）：`frontend_match_statement_implementation.md`（同步 Key-Only 字典模式与 `EvaluationPolicy.matchConstant()` + `ConstantValueItem` 字典键折叠契约）、`frontend_cast_expression_implementation.md`、`frontend_lambda_implementation.md`、`frontend_const_implementation.md`（同步 `GdConstantValue` 三类扩展载荷、`isSupportedConstantType` 不变量与 `EvaluationPolicy.matchConstant()`）、`frontend_container_literal_implementation.md`
  - 小批 3（5 个文件）：`frontend_unary_binary_expr_semantic_implementation.md`（同步 `L-01` 最小整数预认领与超界整数字面量 `FAILED` 定型）、`frontend_compile_check_analyzer_implementation.md`、`frontend_parameter_default_implementation.md`、`frontend_loop_control_flow_analyzer_implementation.md`、`frontend_lowering_cfg_pass_implementation.md`（同步 `ConstantValueItem` 与最小整数 `IntConstantItem` 降级）
  - 小批 4（4 个文件）：`frontend_resolution_pipeline_implementation.md`（更新裸 Lambda 语句 `ExpressionStatement(LambdaExpression)` 解析首报与手工语句声明守卫分工）、`frontend_conditional_expression_implementation.md`（更新纯 Java `0.7.2` 解析基线）、`frontend_annotation_implementation.md`（更新 `@tool` 位置/参数/重复注解的解析首报、手工 AST Sema 保底与 `@export_range` 最小整数契约）、以及最后回写本计划 `frontend_gdparser_0_7_2_integration_plan.md` 完成状态。

#### Phase 5 实施记录（5A–5I 已完成）

- **未改源码基线已验证**：`8e638052` 与 upstream 一致，工作区干净；Phase 4 七路径已在此提交内。一次定向 wrapper 执行 **48 类、1,488/1,488**（5A–5H 的 37 个在用类 **1,320/1,320**，Phase 1/2 等 11 个前置类 **168/168**），48 份新鲜 JUnit XML，零失败、错误或跳过；未执行无断言探针或 Addon。本结果只证明现有测试基线，不能代替 Phase 5 逐项覆盖验收。
- **覆盖审核与分批原则**：已完成探索，按 5A–5H 对照现有断言和 `0.7.2` 契约，补真实缺口；已有有效断言不强改，留具名执行证据。各文件独占写入，每 patch ≤5 文件；计划状态与实现分开，只记录观察到的里程碑。若发现生产缺陷或批外路径，先核验并协调授权，本阶段不以弱化断言掩盖问题。
- **5A 验收 48/48**：仅修改 `FrontendCfgGraphBuilderMatchTest`。闭合混合字典复用同一组 CFG 断言，同时验证源码经公开编译语义入口发布的自然事实与预播事实的消费隔离；open 八键用例验证每个源 AST 键的 `ConstantValueItem`、`MatchHasKeyItem` 与分支连接。四个定向 parser 类和 `FrontendCfgGraphBuilderTest` 的最小整数用例均复用；新鲜 XML 确认 closed 两组和 open 八键均执行。
- **5B 验收 172/172**：`FrontendBodyOwnerProceduresChainBindingTest` 新增函尾 `var dropped = v.`。仅保留声明初始化槽的 parser 缺名诊断，不跳过声明；`v` 保持 `RESOLVED Vector2`，链和缺名末步为 `FAILED`，前一健康 `v.x` 成员保持 `RESOLVED`。其余容器/条件/枚举/类骨架及 `self.`、`super` 传播用例复用。
- **5C 验收 99/99**：`FrontendErrorRecoveryIntegrationTest` 补 standalone 恢复的双公开入口，以及 `Parameter`、`TypeRef` 两条 A → 空 B → A claim/诊断保真；`FrontendBareLambdaStatementTest` 补真实括号裸 Lambda 在双入口、两种 manager 状态下的归属与序号覆盖。复用已有的手工裸 Lambda、默认 `super`、循环与传播诊断用例。默认值 Lambda 的修复与回归见下两项。
- **5C 默认值 Lambda 内非法 `break` 红门已复现，未验收**：基线 Java 25 只读探针见 `func f(cb = func(): break): pass` 的唯一解析错误 `parse.syntax.unexpected_token` `[20,25)`，归属 `BreakStatement` / `statement.control`；API 编译仅以该错误 `FRONTEND_FAILED` 早退。`analyze`、`analyzeForCompile` 在原或空 manager 均另报 Lambda `[12,25)` 上三条 `sema.unsupported_*`（binding、chain、expression），无编译门回声；坏默认元数据仍为空，正常兄弟方法和 `kept = 1` 的默认元数据保留。合法默认 Lambda 解析零错但语义仍不支持；普通可执行 Lambda 的非法 `break` 每种 manager 仅一条、合法循环零条。此为基线红门，不是修复结果。
- **5C 默认值 Lambda 局部修复复验通过**：`FrontendParameterDefaultMetadataOwner.analyzeIsland` 仅对有同默认子树 ERROR 恢复的直接 `LambdaExpression` 复用既有默认槽回收和解析诊断消费分支，不改全局 `statement.control`。新 classes 同源探针复跑两入口 × 两种 manager，额外三条诊断消失，仅保留 `[20,25)` 原解析错误；实际 `API.analyze` 同样四变一，`API.compile` 仍以该错误早退。健康默认仍拒绝，普通可执行 Lambda 合法与非法循环对照不变。终验再次核对生产源码、编译 class 与 `gdparser` JAR 哈希相同，并确认两个新回归在标准门均通过。
- **5D 验收 120/120**：`ApiCompileDiagnosticsTest` 补三个直接调用可用编译门、使用空 manager B 的用例，分别覆盖失败单元诊断兜底、解析失败消息保留和 `_init` 返回诊断重放，各验证同 B 重入无回声；删除无断言的 `TmpDiagDump3Test`，终验 XML 无该探针。复用现有 `CompletionServiceTest`、`AnalysisRunnerRecoveryTest` 和 `ApiAnalyzeTest`。
- **5E 验收 193/193**：仅改 `FrontendCompileCheckAnalyzerTest`，补五个真实源码的公开编译入口用例：链尾缺属性单锚点、不吞接收者；受损 cast 与无迭代变量 `for` 精确跳过、不吞兄弟；健康推导标记续行；超界整数和被拒绝的容器常量诊断对照。构造器重放、类型检查、受损子树矩阵和失败快照均复用既有断言。
- **5F 验收 183/183，四文件零改**：`FrontendAnnotationUsageAnalyzerTest`、`FrontendClassSkeletonAnnotationTest`、`FrontendVariableAnalyzerTest`、`FrontendCfgGraphBuilderTest` 的既有用例通过。分别复用 `@tool` 对照和诊断重放、坏转义与骨架标记、源码及手工 AST 重名参数首绑定、直接 CFG `break` / `continue` 无 loop frame 失败用例。
- **5G 验收 237/237**：仅改 `FrontendBodyOwnerProceduresExprTypeTest`、`FrontendMatchSemanticsTest`、`FrontendConstantEvaluatorTest`。双语义入口锁定超界整数失败在链、调用、下标与赋值中的实际 AST 来源身份，不借用后续来源、不吞独立错误；补合法十进制/十六进制最小值和 `StringName` / `NodePath` 单、三引号四种字面量定型。match 折叠验证特殊常量键正例、非常量和超界键反例，以及普通 `const` 不放宽。首轮失败的 RHS 对照终验通过。
- **5H 验收 299/299**：仅改 `GdConstantValueTest` 与 `FrontendLoweringBodyInsnPassTest`，五个具名方法共七个实例通过。覆盖扩展常量非空约束、真实源码最小整数局部及返回、四种前缀字面量，以及折叠字典键经过默认编译门后逐一物化、`has` 和绑定、无运行期重算；复用既有导出注解、物化与体降级支持测试。首轮两条断言修正后均通过。
- **首轮统一门未通过，等候重验**：`8e638052` 上冻结 15 个未暂存路径（1 生产、13 测试含删除 1 个无断言探针、1 本计划实施记录），无暂存及未跟踪路径。实际 `classes` 成功；原 48 类 **1,516/1,519**，48 份新鲜 XML、3 失败、零错误或跳过。按批次计数 A/B/C/D/E/F/G/H/前置分别为 48/48、172/172、99/99、120/120、193/193、183/183、236/237、297/299、168/168。保留失败 XML；按失败停门，Addon 未运行。HEAD、index 和首轮冻结差异未变。
- **首轮失败归因，修正限两测试文件**：5G 的独立 `missing_identifier` 在普通和超界左值路径上有同样两条精确诊断，源位置归一后完全一致；健康右值的超界左侧仅数字一错，首轮多出的不是溢出回声。5H 的被直接负号消费的幅值可以是 `RESOLVED(int)`，但不得单独物化；开放字典模式的 Variant family `EQUAL` 与大小 `GREATER_EQUAL` 均是必需 guard，应检查各自输入，而不是假定只有一条二元指令。仅授权原 owner 修相应断言，生产不变；之后重跑统一门，不提前标绿。
- **第二轮统一门通过**：首轮三失败按上述归因仅修两测试文件，生产内容未变。`classes` 退出 0（7.983 秒，`compileJava` 已是最新）；原 48 类 **1,519/1,519**（22.811 秒），前置 **168/168** 已计入，跨批复用不重复计数；带标签 Addon JVM 夹具 **5/5**（10.656 秒）。49 份新鲜 XML，零失败、错误、跳过；三项首轮失败方法和新增参数实例均执行，无旧生产解析器引用。HEAD、index 和 15 路径范围不变；全局和暂存 `git diff --check` 通过。代码与测试 binary diff SHA-256 `cfcd4cebaa443169c682ffec5d87ba4803e6157cb7ce6a607e15823086427c32`。
- **5I 十八份正式文档已同步并核验**：四小批正式文档均已交接，跨批核对及独立双审通过；第十九个路径为本计划的最终回写，见末条。不改 Phase 4 或 §4。
- **5I-1 五份正式文档已同步并停写，待跨批核对与双审**：`frontend_rules.md` 同步纯 Java 生产路径与精确恢复边界；`diagnostic_manager.md` 同步诊断快照、活跃 claim 与编译门回放；`frontend_lsp_foundation_implementation.md` 同步八种补全、零宽候选及坐标；`frontend_enum_implementation.md` 同步三类失败枚举的诊断和不发布规则；`frontend_super_call_implementation.md` 同步源码首报与部分链失败传播。五路径限定差异检查通过，未改 Java。
- **5I-2 五份正式文档已同步并停写，待跨批核对与双审**：`frontend_match_statement_implementation.md` 同步仅键字典、专属键求值与 CFG/LIR 物化；`frontend_cast_expression_implementation.md` 同步优先级和受损目标；`frontend_lambda_implementation.md` 同步裸 Lambda 恢复及受损直接默认 Lambda 边界；`frontend_const_implementation.md` 同步三类扩展载荷及普通 `const` 不扩权；`frontend_container_literal_implementation.md` 同步值位 rest 的精确拒绝。五路径限定差异检查通过，未改 Java。
- **5I-3 五份正式文档已同步并停写，待跨批核对与双审**：`frontend_unary_binary_expr_semantic_implementation.md` 同步最小整数认领与失败传播；`frontend_compile_check_analyzer_implementation.md` 同步公开编译早退、诊断重放及窄门；`frontend_parameter_default_implementation.md` 同步受损直接默认 Lambda 回收而不扩权；`frontend_loop_control_flow_analyzer_implementation.md` 同步可执行循环控制首报与保底；`frontend_lowering_cfg_pass_implementation.md` 同步折叠键的 `ConstantValueItem` 与有符号最小整数直接物化。五路径限定差异检查通过，未改 Java。
- **5I-4 三份正式文档已同步并停写，待跨批核对与双审**：`frontend_resolution_pipeline_implementation.md` 同步同代恢复、分阶段诊断覆盖、裸 Lambda 与直接默认 Lambda；`frontend_conditional_expression_implementation.md` 同步纯 Java 0.7.2 优先级和受损臂归属；`frontend_annotation_implementation.md` 同步 `@tool` 位置/参数/重复诊断、元数据保留与 `@export_range` 最小整数。最后一份计划完成状态保留到双审、IDE 与终门之后。
- **5I 跨批一致性通过，A/D 首轮已回**：18 份正式文档 binary diff SHA-256 `4b97f06709920a458c4c044dba057387e3a1861c3a64aa48c3ff5c05d7af6731`，28 个相对链接与锚点核对通过，Java 候选为 `cfcd4cebaa443169c682ffec5d87ba4803e6157cb7ce6a607e15823086427c32`。A（`211c0aad…`）对该原冻结候选正式 `APPROVE`、无发现；D（`cb741fdb…`）要求如下修正。A 的首轮批准不代替修正候选复审。
- **D 首轮 `REQUEST_CHANGES`，四项中风险已逐项确认，正在处理**：未报告架构问题；四项均未关闭。
  - **D1 默认 Lambda 双 manager 归属**：`FrontendParameterDefaultMetadataOwnerTest` 需要区分原 manager 对活跃首报的 claim，与空 manager 对原始报告的回放而不产生 claim，并保留不受损对照。
  - **D2 字典八键必须值互异**：CFG 与 LIR 主用例不能用同值的两个枚举投影掩盖串线；改用互异折叠值以验证各键的独立消费，另保留枚举 `+ 1` 源码拼写的独立覆盖。
  - **D3 编译门文档边界**：`frontend_rules.md` 需区分普通 gate 与已经发布的带参构造器诊断例外。
  - **D4 LSP 文档残留**：更新 `frontend_lsp_foundation_implementation.md` 的两个旧 facade 引用与恢复链接的访问器。
- **D1–D4 处置范围已批准**：D1 仅 `FrontendParameterDefaultMetadataOwnerTest.java`；D2 仅 `FrontendCfgGraphBuilderMatchTest.java`、`FrontendLoweringBodyInsnPassTest.java`；D3/D4 仅 `frontend_rules.md`、`frontend_lsp_foundation_implementation.md`。这三处测试路径、两处已授权正式文档由三位负责人处理，不改生产或架构。等全部停写并授权后验证，之后交 A/D 对同一修正候选复核；复核前不做 IDEA 清理，不关闭 5I。
- **D2 两测试已停写，待验收与复核**：两个真实八键用例使用 `Side.SIDE_LEFT + 1`（值 1）与 `Vector2.AXIS_X + 2`（值 2），避免同值投影掩盖逐键消费。保留原 AST 身份、长度门、独立 `has`/fetch 与无重算断言；`FrontendMatchSemanticsTest` 的两处 `+ 1` 拼写覆盖不变。
- **D1 测试已停写，待验收与复核**：两个入口各比较原 manager 上同代 `BreakStatement` 记录的精确 claim，与空 manager 的原始错误回放且无 claim；保留诊断全值、坏默认 metadata 回收与健康兄弟断言。
- **D3/D4 两文档已停写，待验收与复核**：规则区分普通 compile surface 与已发布带参构造器专用 guard，后者可检查被拒默认值且仍剪掉跳过或恢复子树；LSP 两处改用 `GdScriptParserFacade`，补明 `AstDiagnostic.recovery()` 可空，`owner()` / `facet()` 属于 recovery link。文档 18 路径冻结，不含本计划。
- **D1–D4 处置候选验证通过，待 A/D 复核**：相对原双审候选仅三测试与两正式文档变化。`classes` 退出 0（7.904 秒，`compileJava` 已是最新）；48 类 **1,519/1,519**（23.161 秒），带标签 Addon **5/5**（9.885 秒），共 49 份新鲜 XML、零失败/错误/跳过。具名执行确认 D1 双 manager、D2 CFG/LIR 八键及独立 `+ 1` 语义覆盖均通过。生产源码、编译 class 和 gdparser 0.7.2 JAR 哈希均同已通过的 5C probe，未重复 API 探针或单类。代码与测试 binary diff SHA-256 `9abf059826247af71f1f408443385910dff309dc266a0fcf3320536381263a34`，18 份正式文档为 `5c63a09abda3c24f33f1f2d6f7c16b124f69dd12b80d34227e78e95ba889a1a8`，29 个相对链接及锚点通过。HEAD/index 与 33 路径范围不变，旧生产引用零命中，全局和暂存 diff-check 通过。无 IDEA 清理，不写最终关闭。
- **A/D 同候选复核均 `APPROVE`，双审闭环**：冻结为 Java `9abf0598…`、18 份正式文档 `5c63a09a…`。D1 的精确 claim 与无 claim 回放、D2 的 CFG/LIR 互异键及独立 `+ 1`、D3 的构造器专用门、D4 的 facade 与 recovery link 均逐项关闭。A/D 均无新增问题，无待决策项。
- **IDEA 白名单终检完成**：GDCC 项目的 13 个现存修改 Java 文件逐个串行检查，零错误、零超时，告警 **296 → 288**。仅 `FrontendBodyOwnerProceduresExprTypeTest.java:233–234` 一处两行 Java 文本块去除 8 个冗余引号转义，生成的 GDScript 155 个 UTF-8 字节完全相同；同文件复扫零告警。保留 261 个 diff 外及 27 个测试可空或故意传 null 的提示，不格式化、不改生产。
- **最终候选验证覆盖完整**：`classes` 退出 0（7.629 秒），受影响表达式测试整类 **89/89**（12.852 秒、1 份新鲜 XML，零失败、错误、跳过）。标准 48 类 **1,519/1,519** 及带标签 Addon JVM 夹具 **5/5** 来自双审冻结；其余 47 类、Addon、生产与依赖字节不变，经文本块字节等价与受影响类隔离复测覆盖最终候选，不重复运行。5C 同源诊断四变一的生产源码、class 和解析器 JAR 身份不变。
- **Phase 5 与 5I 已完成**：18 份正式文档及本计划最终回写已验收，29 个相对链接及锚点通过；最终 Java binary diff SHA-256 `127dae4e033cc492044436aba003291921ca2b5283672fae430a85a12bf7cfbe`，18 份正式文档 `5c63a09abda3c24f33f1f2d6f7c16b124f69dd12b80d34227e78e95ba889a1a8`。零旧生产解析器引用；限定和全局 diff-check 通过。33 个授权路径内只有未暂存改动，HEAD/index 不变；不暂存、不提交。

---

## 4. 最终完成定义（Definition of Done）

**阶段验收**：功能符合本阶段契约、相关回归通过且无已证实的严重性能问题，即可完成本阶段。仅将本阶段明确要求的性能指标或阻断实际使用的性能问题纳入验收；其余问题记入后续，不在本阶段反复优化或复测。

1. **零旧解析器生产耦合**：`src/main/java` 下无任何对 `dev.superice.gdparser.infra.treesitter.*`、`GdParserFacade`、`CstToAstMapper` 的引用。
2. **定向验证全绿**：`./gradlew classes --no-daemon --info --console=plain`、上述全部前端解析/词法工具/常量求值/语义/补全/CFG 与 LIR 体降级/API 分析与编译诊断单测、以及显式启用标签的编辑器插件夹具单测 `ORG_GRADLE_PROJECT_includeEditorAddonTest=true script/run-gradle-targeted-tests.sh --tests gd.script.gdcc.api.EditorAddonDiagnosticsFixtureTest`（实测执行数 > 0）100% 通过。
3. **核心语义与恢复不变量闭环**：
   - Key-Only 字典模式 `{"a", "b"}`、闭合混合 `{"a", "b": var y}` 以及经统一 `EvaluationPolicy.matchConstant()` 求值与 `ConstantValueItem` 物化的复合/特殊常量键模式（`{1 + 2, ..}`、`null`、`&"..."`/`&'...'`/`&"""..."""`、`^"..."`/`^'...'`/`^"""..."""`、`Side.SIDE_LEFT`、`Vector2.AXIS_X`、`-9223372036854775808`）在解析、语义、类型检查、编译门、CFG `has(key)` 链式测试与 LIR 指令降级全链路正确，且 `EvaluationPolicy.general()` 与 `GdConstantValue.isSupportedConstantType` 既有 `const` 契约零回归；
   - `R6.2` 64 位有符号最小整数 `-9223372036854775808` / `-0x8000000000000000` 在执行体、`const`、`match` 与 `@export_range` 全链路正常降级/渲染，未被外层一元 `-` 消费的超界整数字面量在 Sema 稳定报错阻断而绝不在 LIR 抛未捕获异常；超界整数直接作为链头时仅报数字本身，保留链、步骤和同源赋值根的 `FAILED` 事实；两个入口都不重复报告成员、调用或赋值根，合法接收者的实参失败、普通下标写目标的基底/索引失败、合法左值的右值失败均按实际选中的操作数归属，不吞其他独立错误；物理孤立 CR 后被扫描器跳过的引号不提前闭合且不从载荷删除，CRLF 仍按续行解码；单引号与三引号 `StringName` / `NodePath` 在全前端解码一致；
   - `: =`、`:\t=` 与跨 `\` 续行推导均等价于 `:=` 并参与局部类型一致性校验；
   - `parseRecoveriesByOwner` 在骨架构建前填充且桶列表深度不可变（`List.copyOf`）；
   - `var hp = (1`、`@export_range(1, 2`、`var x := value as + 1` 均精确隔离且不产生次生 `sema.*` / `sema.compile_check` 级联报错，而 `var dropped = v.` 等尾随点号链完整保留接收者类型并支持补全；
   - `GdScriptParserService` 零诊断预删，保证 `CompileTaskRunner` 早退、参数默认值 Lambda `break`、受损 `return 1+`、`func f(a = 1, a):` 零漏报，同时下游 Sema 在源码路径精确去重、在手工 AST 路径完整保底；
   - `class:`、`for in arr:`、`var = 1` 等残缺输入零 NPE、零 `INTERNAL_FAILED`。

---

## 5. Phase 6：升级已发布的 GDParser 0.8.0，移除 GDCC 侧剩余的 Tree-sitter 配置

**状态：Phase 6 已完成本地接入与验收，D 复审 `APPROVE`，未提交。公开分发仍因上游许可证元数据差异阻塞。** 上文 Phase 0–5 与 §4 是 `0.7.2` 的历史记录，不改写。这里是 GDCC 新增的依赖与分发升级阶段，不是 gdparser 的历史 Phase 6（FC-8），也不重复实施上下游 `R6` 联调。

### 5.1 基线、目标与权限

- **基线**：GDCC `feat/frontend/pure-java-parser` 与本地 upstream 同为 `8e638052`；Phase 5 的 33 个未暂存路径已验收但未提交，索引没有暂存项。原计划字节 SHA-256 `1e2db8db10f3bf75542a91ace49f40226536cc2f29b4eff80e68538cbe7ebe32`。保留原计划的全部字节，只在文件尾追加本阶段。四份现行文档允许在 Phase 5 候选上做 6C 的获授权窄改；其余 Phase 5 路径不动。实施交付只收本阶段增量，不混入 Phase 5 差异。分批最多 5 文件，不新建 checkout、分支、worktree，不改索引、不提交、不格式化。
- **目标工件**：上游 [`0.8.0`](https://github.com/SuperIceCN/gdparser/releases/tag/0.8.0) 标签与核对时远端 `master` 均指向 [`ab949173`](https://github.com/SuperIceCN/gdparser/commit/ab949173bf0e6c26f43095791ca70821990e5ea8)。使用真实 JitPack `com.github.SuperIceCN:gdparser:0.8.0`，沿用 `settings.gradle.kts` 的仓库和现有 group/module，不代用源码、提交哈希版本或 `mavenLocal()`。上游 `0.8.0` 移除 Tree-sitter 原生加载、旧 CST adapter/mapper 和五类旧补全入口；纯 Java facade、八类语法补全、`AstDiagnostic.recovery()`、模块名 `gdparser` 及 `frontend.cst.CstIssueKind` 保留。后者仍被手工 AST 测试使用，不按包名误删。
- **非目标**：不改 GDCC 的解析、诊断、补全、语义、CFG/LIR 或公共 RPC 契约；不引入 Web Explorer、签名提示、增量解析；不重写已保存的用户启动命令。保留 `requires gdparser`、`jAstyle` 模块映射、TinyCC bundle 与所有用于 `libtcc` FFM 的 `--enable-native-access=ALL-UNNAMED`。保留适用许可证，不借本次升级改授权条款或分发结构。
- **开闸条件**：计划已先落盘；用户明确授权修改 `build.gradle.kts` 两处及下列六个运行时/测试路径、五份现行文档。超出清单须再授权。遇依赖解析失败、实际 API/语义偏差或未经授权的前序字节漂移，停止相关门并另行报告；不放宽断言或替换工件掩盖问题。

### 5.2 分批实施

| 批次 | 限定路径 | 完成条件 |
| --- | --- | --- |
| 6A：切换真实依赖 | `build.gradle.kts`（1 个） | 只把 `:63` 升至 `0.8.0`、移除 `:261` 的 `tree-sitter-0.26.3.jar` 映射。其他依赖、仓库、自动模块、测试标签与 JVM 选项不动。 |
| 6B-1：移除项目生成的旧 JVM 参数 | `src/launcher/zig/src/main.zig`、`src/editor_addon/addons/gdcc/gdcc_setup_dialog.gd`、`src/test/java/gd/script/gdcc/rpc/RpcPackagedTinyCcIntegrationTest.java`、`src/test/java/gd/script/gdcc/rpc/EditorAddonSetupEngineTest.java`（4 个） | launcher 去掉 `gdparser_resource_dir` 及其 argv 项；Addon 配置生成命令不再拼接 `jar.get_base_dir()/native`，同时删除对应格式化参数，保留 Java 和 JAR 的引号、`serve` 与 host/port 占位符。实际打包 RPC 测试去掉过时参数及仅为它创建的临时目录，保留空用户目录、FFM 与已发布 TinyCC 自解包断言。编辑器 setup 驱动在原成功路径追加负断言：保存命令无 `gdparser.gdscript` 参数，保留已有 FFM、安装路径与配置成功检查；保留已有用户命令和设置迁移行为。 |
| 6B-2：移除发行测试的旧 parser 原生目录 | `src/test/java/gd/script/gdcc/launcher/LauncherSmokeTest.java`、`src/test/java/gd/script/gdcc/cli/ProjectCompileEndToEndTest.java`（2 个） | 去掉 `PARSER_NATIVE_DIR` 及只为它做的 staging copy；保留 launcher、主 JAR、运行时 `lib/`、TinyCC 及现有输出、Godot 加载断言。 |
| 6C：同步现行事实源 | `doc/module_impl/frontend/frontend_rules.md`、`doc/module_impl/frontend/frontend_lsp_foundation_implementation.md`、`doc/module_impl/frontend/frontend_match_statement_implementation.md`、`doc/module_impl/frontend/diagnostic_manager.md`、`doc/module_impl/cli/cli_implementation.md`（5 个） | 代码运行门通过后，同步现行依赖、纯 Java 导出和旧参数移除，明确 FFM 保留。四份重叠的前端文档只修改获授权行，保留其余 Phase 5 内容；记录只含本阶段的精确增量补丁。不把历史对照或已关闭计划批量替换版本号。 |

### 5.3 验收顺序与证据

所有 Gradle 命令由单一验证负责人在现有 GDCC 根目录串行执行，使用 Java 25、本仓 wrapper、`--no-daemon --info --console=plain`；Linux 测试走 `script/run-gradle-targeted-tests.sh`。Zig 与 Godot 使用现有已核对的绝对路径；不得用跳过、旧 XML 或 `--version` 单独替代运行验收。

1. **冻结和真实工件门。** 记录运行前的 HEAD、upstream、raw index SHA-256、原 33 路径差异与 Phase 0–5/§4 的前缀哈希。分别核对 Gradle `compileClasspath` 和 `runtimeClasspath` 的 `dependencyInsight --dependency gdparser` 与完整依赖树：只出现预期 0.8.0 坐标，没有 `io.github.bonede:tree-sitter` 或 GDParser 0.7.2。读取 Gradle 实际解析到的 JitPack POM/JAR，记录来源、JAR SHA-256、`jar --describe-module` 与条目清单；不含 `requires tree.sitter`、旧加载路径或 Tree-sitter 原生资源，并确认正式 AST/纯 Java facade 仍在。扫描生产、测试、launcher/Addon，并在 6C 后核对现行文档，不得仍配置旧参数或加载旧库；防回归的负断言、历史计划和保留的 `CstIssueKind` 不算残留。
2. **编译和前端/公开 API 回归。** `./gradlew classes --no-daemon --info --console=plain`；用 Phase 5 双审后验证的**同一组 48 个完整类名**跑标准定向门（预期不低于原 **1,519** 项，核对每个类与具名用例、0 失败/错误/跳过）。重点保留同代 owner/facet 和诊断重放、非法默认 Lambda 原错误仅一条并阻断编译、恢复/空快照的八类补全与 UTF-8/CRLF、匹配常量键和最小整数到 CFG/LIR。随后显式启用 `includeEditorAddonTest`，串行单跑 `gd.script.gdcc.api.EditorAddonDiagnosticsFixtureTest`（预期 **5/5**）。标准门恢复默认标签，逐门保留新鲜 XML，不以 0.7.2 历史运行代替。
3. **Linux x86-64 新鲜分发。** 预先列出 `build/libs/lib/`、当前 JAR/ZIP 和正常 TinyCC bundle 输入。执行 `./gradlew packageDistributionLinuxX86_64 --no-daemon --info --console=plain`，走既有 `jar`、`syncRuntimeLibs` 与 Zig launcher 依赖。让已配置的 `Sync` 处理其自己的 `build/libs/lib/`；不手工删除未知路径或运行 `clean`。最终 ZIP 须由本阶段候选生成（核对本次任务状态、时间与实物哈希）；比对 `runtimeClasspath`、JAR manifest `Class-Path`、`build/libs/lib/` 与 ZIP 的 `lib/`，恰有一份 JitPack 0.8.0，旧解析器/Tree-sitter JAR 或原生资源均不存在，主 JAR 的 TinyCC MANIFEST/载荷仍在，launcher 内容和权限符合既有合同。若旧 JAR 或库残留使来源不明，停门查明，不以预存文件报通过。只测 Linux x86-64 ZIP，不在本阶段运行全平台分发、原生 Addon 打包或发布任务；后者可能改 `src/editor_addon`，不能拿 JVM 夹具结果替代。
4. **实际启动与编辑器路径。** 从新鲜 Linux ZIP 解包的 launcher（仅生成物，放在限定 `tmp`，不建另一个源码环境）用真实 `.gd` 执行一次 `--backend tcc` 编译，核对退出 0 和共享库输出。串行用定向 wrapper 执行 `gd.script.gdcc.launcher.LauncherSmokeTest.tccBackendCompilesThroughLauncherWithoutZig` 和 `gd.script.gdcc.cli.ProjectCompileEndToEndTest`，覆盖测试 staging 不携带旧 parser 原生目录、项目发布及实际 Godot 加载。执行 `gd.script.gdcc.rpc.RpcPackagedTinyCcIntegrationTest.packagedServerDiscoversAndBuildsTinyCcInAutomaticMode`，验证打包 JAR 真正启动、从空缓存发现自带 TinyCC、自动编译成功并正常停服。显式启用 `includeEditorAddonTest` 运行 `gd.script.gdcc.rpc.EditorAddonSetupEngineTest.setupInstallsAndValidatesCachedCompilersWithoutBlockingEditor`，使用真实 Godot 加载和使用配置对话框，核对保存命令、FFM 保留及无旧参数，另以 JVM 夹具证实诊断流。测试条件不足、宿主测试被跳过或真正的包装入口失败，按对应门未验收记录。跨平台构建与全量 `clean build` 不在本阶段。
5. **匹配同一候选的审阅与关闭。** 代码运行过门后同步 6C 文档；代码与五份文档均停写后，由用户指定的 `review-expert-d` 独立审阅。优先看工件来源与依赖图、持续存在的 TinyCC 需求、launcher/Addon 引号和 argv、分发内容与回归覆盖。处理反馈后在最终候选上重验必要门并由 D 复审；IDEA 只读检查本次改动 Java。最后核对 `git diff --check`（含 cached）、原 33 路径（只允许本附录和四份 6C 重叠文档的精确增量）及索引；不暂存、不提交。只将实际测试、审阅和包身份写入以下记录，不改写旧阶段。

### 5.4 实施与验收记录

| 项目 | 状态 |
| --- | --- |
| 6A/6B 实施、工件来源与依赖图 | 已实施并验证。首轮 7 个构建/源码路径实测前后字节相同；初审后仅一测试文件变更，另 6 路径不变，修后 setup 类已重验 |
| 标准测试、Addon JVM 夹具与实际编辑器 setup | 通过；下表列出新鲜 JUnit XML 计数 |
| Linux x86-64 打包、launcher 与打包 RPC 运行 | 通过；验证新鲜打包、ZIP 实际 launcher、真实打包 RPC 与 Godot 加载 |
| 五份现行文档、D 审阅、只读 IDE 与最终冻结 | 6C 精确增量校验通过；D 最终 `APPROVE`，只读 IDE 零错误或超时，按下列边界封版 |

**工件及构建（2026-11-30）**：Java 25.0.4、Gradle 9.1.0、Zig 0.15.2、Godot 4.5.1。`compileClasspath` 与 `runtimeClasspath` 的完整依赖图和 `dependencyInsight` 均只解析一个 `com.github.SuperIceCN:gdparser:0.8.0`，无 Tree-sitter、0.7.2 或失败依赖。`classes` 退出 0，实际执行 `compileJava`。真实 JitPack JAR 382,164 字节，SHA-256 `baeafc5bfd668a3787f48c7019b0b974b9c14e93024701e497b625d6524cb3ec`，POM SHA-256 `43e2de7c8e14f61ecbefe693b92edf83fb33d7bd4266a75fdeb5244a63642566`。`jar --describe-module` 确认 `gdparser`，仍导出 `frontend.ast`、`frontend.cst`、`frontend.gdscript`、`frontend.serialize`，没有 `requires tree.sitter`；177 条目内无旧 loader、mapper 或 parser 原生载荷。

| 运行门（均经定向 wrapper） | 类数 | tests / failure / error / skipped |
| --- | ---: | ---: |
| Phase 5 原 48 类，同类名及同每项 testcase 身份 | 48 | **1,519 / 0 / 0 / 0** |
| 带标签 `EditorAddonDiagnosticsFixtureTest`（JVM） | 1 | **5 / 0 / 0 / 0** |
| 真实 launcher、项目发布/加载、打包 RPC | 3 | **4 / 0 / 0 / 0** |
| 独立真实 launcher JVM 参数探针 | 1 | **1 / 0 / 0 / 0** |
| 带标签 `EditorAddonSetupEngineTest` 首轮（真实 Godot `--headless --editor`） | 1 | **1 / 0 / 0 / 0** |
| D 修订后带标签执行完整 `EditorAddonSetupEngineTest` | 1 | **1 / 0 / 0 / 0**（替代首轮，不重复计入） |

具名运行：

- `LauncherSmokeTest.tccBackendCompilesThroughLauncherWithoutZig` 成功走真实 launcher 和 TinyCC；不复制旧 parser 原生目录。
- `LauncherSmokeTest.launcherEnablesNativeAccessWithoutSettingTheParserResourceDir` 单独定向通过，新鲜 XML 为 1 项、无失败、错误、跳过。launcher 实际启动探针 JVM，断言 `PARSER_RESOURCE_DIR_SET=false` 和 `NATIVE_ACCESS_ENABLED=true`。
- `ProjectCompileEndToEndTest.projectCompilePublishesThroughRealLauncher`、`ProjectCompileEndToEndTest.publishedProjectLoadsInGodotRuntime` 均通过，实际 GDCC 发布及 Godot 加载通过。
- `RpcPackagedTinyCcIntegrationTest.packagedServerDiscoversAndBuildsTinyCcInAutomaticMode` 在无旧 parser 参数、无已安装 TinyCC 负载的隔离缓存里启动实际 GDCC JAR；确认自解包、自动 Debug 编译和正常停服。
- `EditorAddonSetupEngineTest.setupInstallsAndValidatesCachedCompilersWithoutBlockingEditor` 在实际 Godot 编辑器进程中通过，核对保存的启动命令保留 FFM、无旧 parser 参数。

**分发及实跑**：开始前 `build/libs/lib/` 尚有 `gdparser-0.7.2.jar` 和 `tree-sitter-0.26.3-module.jar`，没有旧的 Linux 分发 ZIP。既有 Gradle `Sync` 在测试所需 JAR 准备期间更新 `lib/`，打包时 `syncRuntimeLibs` 为 `UP-TO-DATE`；`buildZigLauncher` 与 `packageDistributionLinuxX86_64` 实际执行，退出 0。最终 `lib/`、主 JAR 的 `Class-Path` 和新鲜 ZIP 逐一相同，唯一 gdparser 为已核对的 0.8.0；旧 JAR 和 Tree-sitter 均无。ZIP 中 launcher 权限 `0755`，主 JAR 保留四平台 TinyCC MANIFEST。新鲜 Linux ZIP SHA-256 `ec5263d208b2112bfc5200222a115583392b266488ea5a31487b497d289e7578`、其中主 JAR `56bf8751056941cf4e8753ff1a2112ab331449d58fa685f61cd213d8e0c85b4e`。从带空格路径解包后真实执行 `--backend tcc`，退出 0，并生成 `libphase6_debug_x86_64.so`。包和 JAR 哈希在全部测试后未变。

**平台边界**：本轮 JUnit 没有跳过；Addon setup 的 Windows 专用、需预存 JRE 制品的内嵌分发 smoke 分支在 Linux 未运行。未运行其他平台 ZIP/启动器、原生 Addon 打包或全量 `clean build`。四平台 TinyCC MANIFEST 的条目存在不等于运行覆盖。

**不对外发布**：上游 0.8.0 标签的 LICENSE/README 标注 LGPL-3.0，而实际 JitPack POM 声明 MIT，JAR 无 LICENSE/NOTICE。该差异是对外分发前留项，不影响本地证据；未修改任何许可证、未发布发行物。

**首轮冻结证据**：七代码路径 binary diff SHA-256 `4fb551a5db554b3997cacd5483b142a451b18115f4382b4674ada0095b460fce`；实测前后逐文件相同。日志、工件清单、命令和新鲜 JUnit XML 归档位于 `tmp/ci-investigation-20261028/gdcc-phase6-gate-v1/`。合入五份现行文档后初审候选的完整工作树 binary diff SHA-256 `ac9dbd0734637196d72acacaa47f4dfcd98df70df62a76c48c56d684ad5ac157`；五文档精确增量 `7398e6483cb15e54c9fc4ef4852fd953797313b11cdffc19ca20516eb5ecf07a`。可逐文件逆向重建四份重叠文档至 Phase 5 原冻结，CLI 回到 HEAD 基线。

**D 初审 `CHANGES_REQUESTED`（历史）**：首轮 Addon setup 只验证保存后的命令文本，不足以证明实际消费者能从带空格路径启动 JAR。审阅未发现生产实现错误。许可证差异仍独立阻塞对外分发。

**初审修订及正式复验**：仅对 `EditorAddonSetupEngineTest.java` 补测试，修后 SHA-256 `5a906ab2eebb69919837a6460e54d579983a6dd97573a619134e97f387d95002`。启用 Addon 标签并用仓库定向 wrapper 复跑**整个类**，退出 0（61.708 秒），1 份新鲜 XML，**1/1**，0 失败、错误或跳过。真实 `server_launcher.gd::ensure_running_async` 读磁盘配置，从 `compiler cache/compilers/release-0/gdcc.jar` 启动探针 JVM；观察到 `serve --host 127.0.0.1 --port 43509`、`native-access=true`、`parser-resource-dir-set=false`，PID 与 launcher 一致，`ProcessHandle` 回收验证通过。Godot 的 `saved_launch_command`、`apply_configuration`、`process_teardown` 均为 true，无 `ERROR:`。新鲜 XML 包 SHA-256 `73b01c25ede9927643c9209bf3f9340b4d16be488c9125c2d5a70bd9e5e126dc`，探针、日志与 XML 证据在 `tmp/ci-investigation-20261028/gdcc-phase6-addon-review-fix/`。

另 6 个构建/源码路径（含其他测试）、5 份 6C 文档、真实 gdparser JAR、GDCC 主 JAR 与 Linux ZIP 均逐字节不变，保留其余验收证据，不重复运行。四个改动 Java 文件只读 IDEA 检查总计零错误、零超时、29 个非改动行提示；修订测试的复查仍是原一条测试夹具提示。未作格式化。

**最终复审与交付（2026-11-30）**：同一 `review-expert-d` 任务 `4f4bfe44-05e4-4d79-a4b7-31d050b137b9` 对修订候选 `APPROVE`。原本地 WARNING 关闭，无剩余本地阻塞；D 复核真实生产启动链、带空格 JAR、PID、完整 argv、FFM、退出及候选签名。审阅的七路径 binary diff SHA-256 `61c7b4f56d919c36c783b1634b05967ed09b43b14542ee889a3f9b006de412fc`，五文档精确增量 `7398e6483cb15e54c9fc4ef4852fd953797313b11cdffc19ca20516eb5ecf07a`，审阅时完整工作树 `38155370c5bbbc479b29cea700ddc711f1485e526f04ab06019bac1725ac6a39`。复审后仅在本附录记录关闭状态；除计划附录和 6C 的四份精确重叠增量外，原 Phase 5 内容不变。三个本阶段补丁合并后通过 `git apply --check --reverse`；41 个未暂存路径，0 暂存/未跟踪，HEAD/index 未变，工作区和暂存区 `git diff --check` 通过。未提交。

**发布边界**：封版只覆盖本地 GDCC 接入及 Linux x86-64 实测，不是对外分发批准。非 Linux 未运行；上游标签 LGPL-3.0、JitPack POM MIT、JAR 无许可文本的差异须先解决才可公开分发。本次共享交付只有完整计划、Phase 6 精确实施补丁和验收索引，没有运行包。
