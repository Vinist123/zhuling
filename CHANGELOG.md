# Changelog

本项目所有重要变更记录于此文件。

格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，
版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### 修复

- **修复 9-B 引入的运行期依赖缺失**（2026-12-30）：9-B 为评测集 yml 解析在 `zhuling-app/pom.xml` 显式声明了 `jackson-dataformat-yaml` 的 **test** scope，按 Maven 依赖调解「直接声明优先于传递依赖」，把 `zhuling-infrastructure`（`AgentConfigServiceImpl` 的 `new ObjectMapper(new YAMLFactory())` 所在模块）传递过来的 **compile** 依赖降级成了 test，导致测试期正常（`mvn clean test` 32/32 通过）、运行期 `NoClassDefFoundError: com/fasterxml/jackson/dataformat/yaml/YAMLFactory`，整条 Bean 依赖链创建失败、IDEA 启动中止。修复：移除 app 模块的重复声明，由 infrastructure 的 compile 依赖正常传递（版本仍由根 pom 的 `2.17.2` 管理）。实测：fat jar 内含 `jackson-dataformat-yaml-2.17.2.jar`，`--spring.profiles.active=local` 启动 `Started Application in 3.555s`、加载 2 个 Agent 配置、`/api/v1/chat-targets` 返回 5 个目标全部 `AVAILABLE`；`mvn clean test` 32/32 通过

- **修复清空密钥后应用无法启动 + 环境变量占位符失效**（2026-12-30）：`music-agent.yml` 的 `api-key` 被清理为空值后，`AgentConfigServiceImpl.validateConfig` 的必填校验在 `@PostConstruct` 阶段抛出 `IllegalStateException: Agent 配置缺少 module.ai-api 或 module.chat-model.model: music-agent.yml`，导致整条 Bean 依赖链失败、应用启动中止；即直接从仓库 clone 后不做任何配置就无法启动。同时发现 yml 中的 `${AI_API_KEY}` 原本只是 Jackson 反序列化得到的**普通字符串**（配置不走 Spring 属性解析），虽能骗过非空校验，但传给 `OpenAiChatOptions.apiKey()` 后调用模型必然 401。修复：`AgentConfigServiceImpl` 注入 `Environment`，在校验前用 `resolvePlaceholders` 解析 `api-key`（宽松模式，环境变量缺失时原样保留、不阻断启动）；`music-agent.yml` 的 `api-key` 对齐为 `${AI_API_KEY}`。现启动实测 `Started Application`、2 个 Agent 配置加载成功、`/api/v1/chat-targets` 返回 5 个目标全部 `AVAILABLE`；`mvn clean test` 20/20 通过。启动前在 IDE 运行配置中添加环境变量 `AI_API_KEY=<真实值>` 即可（不落盘、不进仓库）

- **ReAct 跨 step 重复工具调用防护**（2026-10-15）：`ReactExecutor` 新增跨步骤复用——已完成步骤里用相同「工具名+入参」执行过的调用，直接复用上次结果并附加「请勿重复调用，基于已有信息作答」提示，不再重复执行工具。解决真机并行 Workflow 中 query-a 反复查询同一歌手、直到第 4 步 LLM 30s 无响应超时（`LLM_TIMEOUT`）的问题；新增 `ReactExecutorTest` 覆盖复用逻辑（工具只执行 1 次 + 提示回灌）。music-agent `llm-timeout-ms` 30000→60000 增加并行/慢响应余量

### 新增

- **上下文压缩契约与骨架（2026-12-31，Phase 9-C · C1）**：把 `ChatServiceImpl.limitHistory()` 的尾部截断升格为可装配的上下文契约——新增 `IContextCompactionService`（domain 接口）/ `ContextCompactionServiceImpl`（case 层实现，与 `IWorkflowScheduler` 同构）+ `ContextCompactionRequest` / `ContextCompactionResult`；`ModuleConfig.ContextConfig` 增加三个**可选**声明：`compaction`（默认 legacy）、`token-budget`、`recent-messages`。`legacy` 分支逐行复刻原有算法（带独立复刻旧算法的对照单测），**不写配置即零行为变化**；`layered` 分支为「最近 N 条原文 + 早期规则式要点摘录」，不调用 LLM、无额外模型成本，按 `token-budget`（字符数 / 4 估算）控制总量、`max-characters` 作硬上限，近期原文超预算时降级回尾部裁剪。`ChatServiceImpl` 同步 / 流式双路径统一委托，工作流会话保持原有空历史语义；构造函数新增 `IContextCompactionService` 参数（无测试手动构造，无影响）。新增 `ContextCompactionServiceImplTest` 8 用例；全量 `mvn clean test` **40/40**（原 32 + 新增 8），9-B 评测 `Eval suite=zhuling-regression | passed=3/3` 未被触发（未动 `MessageMetadataKeys` v1 schema）。边界：C1 只交付契约与分层压缩骨架，大结果外移（工具大输出占位）与压缩过程观测落库仍在 C2/C3

- **评测与回归基线（2026-12-30，Phase 9-B）**：新增离线轨迹回放评测层（`zhuling-app/src/test/java/com/vinist/eval/`）——`EvalModels` / `TraceReplay` / `EvalEngine` + `EvalSuiteTest`（JUnit5 动态测试逐 case）/ `EvalEngineTest`（9 个自测）；**只读消费** `MessageMetadataKeys` v1 落库 schema，不新增模块、不改生产代码与采集契约。评测集格式 v1（规范见 `zhuling-app/src/test/resources/eval/README.md`）：suite yml 声明 case + expect 断言，轨迹 fixture 符合 v1 metadata schema（`evalOutput` 承载正文回放补充），baseline JSON 记录指标快照 + 容差（整数型绝对容差、成本型比例容差），**只拦退化、变好不报错**。3 个用例覆盖单 Agent ReAct / 并行工作流 Join / LLM 超时；指标含 status、exitReason、stepCount、totalToolCalls、toolNames、failedToolCount、totalTokens、durationMs、nodeCount、nodeTypes 等；基线指标在轨迹中缺失也会报错，可防采集侧字段被无声改坏。CI 新增 `Eval & Regression` job，与 `Build & Test (JDK 21)` 共同构成 status checks。实测 12/12 通过、suite 3/3。边界：CI 无密钥/网络/DB，为**离线回放**，在线采集（真跑 Agent 产出轨迹）留后续，格式已预留

- **CI 基线与依赖升级（2026-12-30，Phase 9-A）**：新增 `.github/workflows/ci.yml`（push / pull_request 到 master、dev + 手动触发，JDK 21 + Maven 缓存，执行 `mvn -B -ntp clean test`）；`spring-ai-bom` 由 `2.0.1-SNAPSHOT` 升至 `2.1.1` GA（隔离副本实测**零代码适配**、`mvn clean test` 20/20 通过、依赖树确认全部解析为 2.1.1）；`nexus-aliyun` 仓库由 http 改为 https，兼容 GitHub Actions 自带 Maven 3.9 的 HTTP blocker。决策为「**升依赖不换架构**」——只升 BOM，不引入官方 Agent / Session / compaction 抽象，自研 harness 保持独立
- **Phase 9 按方向 2 重排（2026-12-30）**：原 Phase 9 多模态降为可选后置、原 Phase 10 测试与文档拆入各批次；新阶段 9-A~9-E 聚焦运行时质量/治理层（评测与回归基线、记忆压缩与上下文工程、Agent 生命周期 Hooks 与权限门禁、Checkpoint 与断点恢复）。叙事由「配置写好就能开发 Agent」调整为「配置驱动 + 生产可用的运行时质量」，入口（yml 装配、ReAct/Workflow 引擎）不变，新增能力全部为可选 yml 声明段，不写即走默认行为。README、README_EN、`docs/DEVELOPMENT_PLAN.md` 已同步

- **Workflow TOOL 节点正式启用**（2026-10-27，Phase 8 遗留项①）：移除 `WorkflowCompiler` 对 TOOL 类型的显式拒绝，改为校验 TOOL 节点必须声明 `agent-id`（工具作用域，从对应 Agent 的工具注册表取工具）+ `tool-name`（具体工具名）；`WorkflowScheduler` 新增 `runToolNode`——渲染 `input-template` 为工具入参 JSON 后调用 `IToolExecutorPort.executeWithMetadata(agentId, toolName, json)`，成功结果写黑板并按并行扇出决定下游，工具未注册/入参非法 JSON/业务失败（`success=false`）均归一化为 `NODE_FAILED`；`WorkflowNode` / `WorkflowConfigModel.NodeConfig` 增加 `toolName` 字段；前端 `index.html` 的实时轨迹与 inspector 增加 TOOL→「工具」标签。`WorkflowSchedulerTest` 新增 3 用例（成功渲染入参 / 业务失败 NODE_FAILED / 编译缺 tool-name 拒绝），共 15 用例全过

- **工作流会话 react 段落库**（2026-10-27，Phase 8 遗留项②）：`WorkflowScheduler.runAgentNode` 在拿到 `ReactExecutionResult` 后，将 ReAct 过程级观测跨节点累加进 turn telemetry 的 `react` 段（steps 追加、`stepCount`/`totalToolCalls` 求和、时序取最早开始/最晚结束、`toolCalls` 以结果为权威源清空一次后追加、`reasoning` 取首个非空最终步骤思维链）；此前工作流会话仅落 `workflow` 段、react 段缺失，现多 Agent 工作流的推理/工具调用轨迹可随会话 metadata 一并持久化（token 用量已由 `UsageAccumulator` 统一累计，此处不重复写入）

### 修复（真机验证发现，2026-10-27）

- **`MessageMetadataCollectorImpl.createReact` 门槛缺陷**：原逻辑要求 `observabilityConfig.reactEnabled=true` 才落 react 段，但 WORKFLOW 会话的 target 非 AGENT、无 agent observability 配置 → react 段永远为 null（遗留项②的真机堵点）。改为与 reasoning/toolCalls 一致的 FALSE 语义：有 react 过程即落、显式关闭才不落。真机复验：单 AGENT 工作流 react 段完整（stepCount/steps/hadReasoning/durationMs），并行工作流跨节点累计正确（stepCount=6、totalToolCalls=6，两分支各自步骤均落）
- **`createWorkflowNodes` 漏渲染 `routedToNodeIds`**：`NodeSummary` 数据有但 metadata 不输出，导致历史会话回放时前端 `computeJoinNodeIds` 拿不到扇出信息、并行扇出徽标退化为单箭头。补 `WORKFLOW_NODE_ROUTED_TO_IDS` 常量并输出，真机复验 dispatch 节点落库 `routedToNodeIds=[query-a, query-b]`

### 真机验证（TOOL 节点，2026-10-27）

- 新增示例 `agent-config/workflows/tool-music-workflow.yml`（TOOL 节点直调 `execute_skill_script` 查周杰伦歌曲 → AGENT 节点汇总）：TOOL 节点 180ms 确定性返回 4 首歌（与 catalog 完全一致、零 LLM 参与）、黑板传递到 AGENT 节点、`workflow.completed exitReason=COMPLETED`；SSE 全链路（workflow.node.started/completed + reasoning.delta + message.delta + turn.completed）正常

### 进行中 / 下一批次

- Phase 9-C 后续批次：C2 大结果外移（工具大输出上下文内占位替换）+ 压缩过程观测；C3 评测 case / fixture / baseline 同步、文档与 PR 合规合并。已拍板决策：首版摘要不调 LLM、`runtime.context` 统一到 `module.context` 扩展、外移首版只做上下文内占位不引入外部存储
- ruleset `Protect master` 已生效：`required_status_checks` 填入 `Build & Test (JDK 21)` 与 `Eval & Regression`（均绑定 `integration_id=15368`）、`Require a pull request before merging`（approvals=0）；直接 push master 会被拦截，所有改动走 PR
- CI 首次运行已验证通过（2026-12-30，workflow `CI` 首个 run conclusion=success）
- 多模态支持暂缓（Spring AI 原生支持，属补基线）

## [Phase 8 · 并行分支与 Join] - 2026-10-15

### 新增

- **并行扇出 + Join 汇聚屏障**：受控 DAG 支持「一个节点并行扇出到多个下游」+「多分支汇聚到同一节点」（屏障由最后到达的分支触发执行，避免重复触发）
- **WorkflowCompiler 放开单出边限制**：允许非 CONDITION 节点多条无条件出边（并行扇出）；新增 `validateJoinRules()`——汇聚节点（≥2 条无条件入边）不可同时接收条件分支入边，否则报 `汇聚节点不可同时接收并行分支与条件分支`；非 CONDITION 出边带 `when` 仍报错
- **WorkflowScheduler 并行调度**：`Flux.merge` 并行执行分支，`WorkflowState.arriveJoinBarrier`（`AtomicInteger` 屏障）保证 Join 节点仅执行一次；任一分支失败整体 `NODE_FAILED`（短路，不等待 Join）
- **观测模型扩展**：`WorkflowNodeExecution` / `WorkflowNodeOutcome` / `WorkflowProcessTelemetry.NodeSummary` 增加 `routedToNodeIds`（并行扇出多目标）；`WorkflowEventPublishingInterceptor.afterNode` 实时 payload 同步携带 `routedToNodeIds`
- **前端并行/汇聚可视化**：`index.html` 新增 `computeJoinNodeIds` / `describeWorkflowNode` 辅助函数——节点路由段显示「并行扇出 → a · b」徽标，被 ≥2 分支指向的节点显示「汇聚」徽标（轨迹面板 + metadata inspector 双路径，实时与回放一致）
- **示例并行工作流**：`parallel-music-workflow.yml`（`dispatch → query-a / query-b → combine`）+ 组件 `MusicDispatch`（扇出）、`MusicParallelCombiner`（汇聚，读黑板 queryA/queryB 拼装）
- **单元测试**：`WorkflowSchedulerTest` 新增 6 用例覆盖并行编译/执行/失败/反例与 classpath yml 编译，全部通过（共 12 用例）

### 修改

- 配置加载策略（2026-10-15 确立）：Workflow 启动期仍逐文件完整编译 + 引用校验（"启动时检查声明"），默认 **fail-soft**（单坏 yml 仅 `log.error` + 跳过 + 不进目标列表，不拖垮其他 Agent/Workflow）；`zhuling.workflow.strict=true` 切回 fail-fast 终止启动（与 Agent 侧 UNAVAILABLE 降级一致）

## [Phase 8 · 批次三] - 2026-09-30

### 新增

- **WORKFLOW 对话目标**：`ChatTargetServiceImpl` 合并 Agent + Workflow 目标列表，前端目标选择器直接可见可选；会话创建与消息路由（同步 `chat()` / 流式 `streamChat()` 双路径）支持 `WORKFLOW` 类型
- **SSE 实时节点事件**：`workflow.node.started` / `workflow.node.completed` / `workflow.completed`（新增 `WorkflowEventPublishingInterceptor`，telemetry 非空时叠加进拦截器链）；内部 AGENT 节点透传 telemetry——`reasoning.delta` / `agent.step.*` 实时流式 + token 用量跨节点累计（`UsageAccumulator`）
- **metadata 持久化**：`workflow` 段落库（workflowId/exitReason/节点轨迹/耗时/输出预览，输出截断 200 字符），由 `WorkflowProcessTelemetry.from()` 从执行记录构建，`MessageMetadataCollectorImpl` 采集
- **前端 Workflow 轨迹面板**：`Workflow 模式` 标记 + Node 容器（执行中→完成/失败 + 路由去向 + 输出预览）+ 执行结束汇总行；内部 AGENT 的 ReAct Step 容器按到达顺序交错展示
- **IWorkflowScheduler 契约扩展**：`execute(runtime, message, telemetry)` 带遥测重载（telemetry 可空，空时不发事件不写观测）

### 语义

- Workflow 终态输出降级：`exitReason != COMPLETED` 但存在非空 finalOutput 时降级返回（与 AGENT 路径一致），否则抛 IllegalStateException
- 流式路径终态输出拆 4 字符块回放，复用现有 materialize → handleStreamSignal → onErrorResume 管道

**Phase 8 全部三批次交付完成。**

## [Phase 8 · 批次二] - 2026-09-30

### 新增

- **WorkflowScheduler**（case 层）：顺序 DAG 调度内核。AGENT 节点渲染输入模板后委托 ReAct 引擎单轮执行（跨节点上下文经黑板传递，与会话历史解耦）、CODE 节点执行显式注册组件、CONDITION 节点按组件路由跳转；节点失败不抛异常，以 `NODE_FAILED` 结果返回（与 ChatServiceImpl 同步的优雅降级语义：非 COMPLETED 但有降级回答则接受）
- **节点拦截器链**（domain `model/workflow/interceptor/`）：`WorkflowNodeInterceptorChain` 基于 `BusinessLinkedList` + `LinkArmory` 责任链装配（与 ReactNodeInterceptorChain 同构），内置观测拦截器；before/after/onFailure 生命周期，错误归一化为带节点上下文的异常
- **执行结果模型**：`WorkflowExitReason`（COMPLETED/NODE_FAILED/ROUTE_NOT_MATCHED/MAX_NODES_EXCEEDED）、`WorkflowNodeExecution`（单节点执行记录，观测/持久化数据源）、`WorkflowExecutionResult`（含终态输出与耗时）
- **端到端测试** `WorkflowSchedulerTest`（4 用例全过）：真实 yml 编译 → 调度执行，覆盖 has-result/no-result 双分支、模板渲染（state + 黑板注入）、有环配置拒绝

### 修改

- `zhuling-app/pom.xml`：surefire 从钉死的 2.6（不支持 JUnit 5）改为父 POM 管理版本，移除全局 `skipTests`，改为排除 `ApiTest`（@SpringBootTest 需完整上下文+数据库）

## [Phase 8 · 批次一] - 2026-09-30

### 新增

- **Workflow 领域模型**（`com.vinist.domain.agent.model.workflow`）：`WorkflowDefinition/State/Runtime` 三件套 + `WorkflowNode/Edge/NodeType` + 组件接口 `IWorkflowCodeNode/IWorkflowCondition`。设计决策：简单黑板状态（variables + nodeOutputs 两级 Map，输出优先），复杂逻辑由显式注册的 Java 组件承担
- **WorkflowCompiler**：YAML → 受控 DAG，8 项校验（entry 存在、节点唯一、边引用合法、无自环、普通节点单出边禁 when、CONDITION 出边全带 when 且唯一、Kahn 无环校验、entry 全可达），启动 fail-fast
- **WorkflowNodeRegistryImpl**：按 Spring Bean 名收集 `IWorkflowCodeNode/IWorkflowCondition` 组件，开发者显式注册即可被 YAML 引用
- **WorkflowConfigServiceImpl**：`agent-config/workflows/*.yml` 加载 + 编译 + 引用解析（AGENT 节点解析 AgentRuntime，CODE/CONDITION 解析组件），产出 `WorkflowRuntime` 缓存
- **示例组件**：`musicResultCheckCondition`（条件路由）+ `musicFallbackReplier`（兜底回复）
- **示例 Workflow**：`workflows/music-critic-workflow.yml`（查歌数 → 结果检查 → 点评/兜底，条件路由 + 顺序多 Agent 委派）
- **模板占位符**：`WorkflowState.renderTemplate` 支持 `${key}`，nodeOutputs 优先于 variables

### 约定

- TOOL 节点类型保留枚举但第一版编译显式拒绝（待后续批次启用）
- 并行分支与 Join 已在第一版收尾（2026-10-15）补齐：见「Phase 8 · 并行分支与 Join」

## [Phase 7.5] - 2026-08-14

> ReAct 推理过程从「步骤级实时」升级为「逐 token 增量流式」，观感对齐原生流式路径。

### Added

- **流式模型 chunk 模型 `ReactModelChunk`**：新增 ReAct 模型流式产出的单 chunk 表示，含累积式 `reasoning` 快照、增量 `contentDelta`、合并后的 `toolCalls`、`usage`；内置 `aggregate(List)` 将 chunk 列表聚合为完整 `ReactModelResponse`。
- **`IReactModelPort.stream()` 流式契约**：端口新增 `Flux<ReactModelChunk> stream(...)` 为核心方法；`call()` 降级为默认实现（聚合 stream 结果），同步路径零改动复用。

### Changed

- **`SpringAiNativeReactModelPort`**：`chatModel.call()`（同步整段）改为 `chatModel.stream()`（逐 chunk），每个 `ChatResponse` 转 `ReactModelChunk`；移除冗余的 `toResponse()`，`extractReasoning` / `extractUsage` 复用。
- **`ReactExecutor.executeNext`**：模型调用从 `call().map()` 改为 `stream().doOnNext(透传).collectList().map(aggregate)`——逐 chunk 调 `publishReasoningDelta`（累积快照，内部自动算增量）实现逐 token 实时推送，末尾聚合后走原有循环决策（工具判断 / 结果回灌 / 预算控制不变）。
- **`publishStepCompleted` 兜底**：原「整段补发 reasoning」改为去重安全网（流式已逐 token 推过，`reasoningSnapshot` 去重为 no-op），并补齐 `reasoningContentEnabled` 开关检查。

### Resolved

- ~~**ReAct 模式流式观感为「步骤级实时」而非「逐 token 增量」**~~：已通过 `IReactModelPort` 契约从 `Mono` 升级为 `Flux` 解决。增量展示与循环决策解耦——`tool_calls` 在响应末尾，循环本就需等完整响应才决策（不变）；增量只优化推理过程的实时透传，不动控制流。SSE 事件信封语义不变，前端 `reasoning.delta` 处理逻辑无需改动。

## [Phase 7] - 2026-07-31

> 单 Agent ReAct 执行内核正式落地，可观测对话工作台支持实时步骤轨迹。

### Added

- **框架无关的执行引擎**：新增 `IAgentExecutionEngine` 接口与统一 `React*` 结果模型（`ReactStep` / `ReactExecutionContext` / `ReactExitReason` / `ReactExecutionResult` 等），不绑定任何第三方 Agent 框架。
- **顺序 ReAct 执行器 `ReactExecutor`**：基于 SpringAI 原生 `tool_calls` 实现 `thought → act → observe` 循环；支持工具调用判断（无 tool_call 即结束）、工具结果回灌（保留 tool call ID 关联）、推理-行动预算控制（`maxSteps` / `maxToolCalls` / LLM 超时）。
- **过程级观测**：每轮对话的 ReAct 过程（退出原因 `exitReason`、步数、工具总数、单步摘要、时序）写入消息 `metadata.react` 段，刷新后可回放。
- **步骤级 SSE 事件**：在既有事件信封上新增 `agent.step.started` / `agent.step.completed` / `agent.loop.completed` 三个非终态事件；并复用 `reasoning.delta` / `tool.started` / `tool.completed` 实时推送多步轨迹。
- **节点生命周期拦截器**：接入责任链 `BusinessLinkedList`，内置 `ObservationReactNodeInterceptor`（观测）与 `ErrorNormalizeReactNodeInterceptor`（错误归一化，分类 `MODEL_ERROR` / `TOOL_ERROR` / `TIMEOUT` / `BUDGET_EXHAUSTED` / `POLICY_DENIED` / `INTERNAL`），并预留安全策略扩展点。
- **前端实时步骤轨迹**（`zhuling-ui/index.html`）：每个 ReAct Step 以独立分组容器展示「推理 → 工具 → 结果」真实顺序；气泡摘要标注 `ReAct · N 步`；右侧观测面板新增「ReAct 过程」段。
- **双路径统一**：同步 `POST /api/v1/chat/sync` 与流式 `POST /api/v1/chat/stream` 均走完整 ReAct 循环。

### Changed

- `ChatServiceImpl`：`streamChat()` 在 `react-enabled` 开启时路由到 `emitReactStream()`（响应式订阅执行，步骤级事件实时推送，而非阻塞跑完再回放）。
- `ToolExecutorPortImpl`：新增 `executeWithMetadata()`，直接提取工具 `serverName` / `toolType` 并计时，补全 `toolCalls` 遥测的 `durationMs` / `serverName` / `toolType` 字段（不再依赖跨线程 ThreadLocal）。
- Agent YAML `module.observability.react-enabled` 开关正式生效；`module.react` 参数（`max-steps` / `max-tool-calls` / `llm-timeout-ms`）由 Phase 7 执行内核读取。

### Known Issues

- ~~**ReAct 模式流式观感为「步骤级实时」而非「逐 token 增量」**~~：已于 Phase 7.5（2026-08-14）解决，见上文 `[Phase 7.5]` 段。

## [Phase 6.6] - 2026-07 (基线)

> 多 Agent 运行时基础：独立运行时隔离、对话目标选择、可观测工作台、版本化 SSE 事件信封。

