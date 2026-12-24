package com.vinist.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.vinist.caseflow.agent.workflow.WorkflowScheduler;
import com.vinist.domain.agent.adapter.port.IAgentExecutionEngine;
import com.vinist.domain.agent.adapter.port.IToolExecutorPort;
import com.vinist.domain.agent.adapter.port.IReactModelPort;
import com.vinist.domain.agent.model.AgentRuntime;
import com.vinist.domain.agent.model.react.ReactExecutionRequest;
import com.vinist.domain.agent.model.react.ReactExecutionResult;
import com.vinist.domain.agent.model.react.ReactExitReason;
import com.vinist.domain.agent.model.react.ToolExecutionResult;
import com.vinist.domain.agent.model.workflow.WorkflowConfigModel;
import com.vinist.domain.agent.model.workflow.WorkflowDefinition;
import com.vinist.domain.agent.model.workflow.WorkflowExecutionResult;
import com.vinist.domain.agent.model.workflow.WorkflowExitReason;
import com.vinist.domain.agent.model.workflow.WorkflowNode;
import com.vinist.domain.agent.model.workflow.WorkflowNodeType;
import com.vinist.domain.agent.model.workflow.WorkflowRuntime;
import com.vinist.domain.agent.model.workflow.IWorkflowCodeNode;
import com.vinist.domain.agent.model.workflow.WorkflowNodeExecution;
import com.vinist.domain.agent.model.workflow.WorkflowState;
import com.vinist.infrastructure.runtime.workflow.WorkflowCompiler;
import com.vinist.infrastructure.runtime.workflow.components.MusicFallbackReplier;
import com.vinist.infrastructure.runtime.workflow.components.MusicResultCheckCondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 8 批次一 + 批次二端到端验证：
 * 真实 yml（music-critic-workflow.yml）→ WorkflowCompiler 编译 →
 * WorkflowScheduler 顺序调度（条件路由两条分支 + 模板渲染 + 黑板传递）。
 *
 * <p>不启动 Spring 上下文：组件直接实例化，AGENT 引擎用桩替换。</p>
 */
class WorkflowSchedulerTest {

    private WorkflowDefinition definition;
    private final List<String> engineInputs = new ArrayList<>();
    private final AtomicReference<String> engineAnswer = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/agent-config/workflows/music-critic-workflow.yml")) {
            assertNotNull(in, "示例 Workflow yml 必须在 classpath 上");
            ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
            yamlMapper.setPropertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE);
            WorkflowConfigModel config = yamlMapper.readValue(in, WorkflowConfigModel.class);
            definition = new WorkflowCompiler().compile(config, "music-critic-workflow.yml");
        }
        engineInputs.clear();
        engineAnswer.set(null);
    }

    @Test
    void shouldRouteToReviewWhenQueryHasResult() {
        String review = "周杰伦高产又高质，350 首歌里藏着华语乐坛的半壁江山～";
        engineAnswer.set("查询到歌手周杰伦共有 350 首歌曲：《晴天》《七里香》《青花瓷》等。");
        String engineFinalAnswer = review;
        WorkflowExecutionResult result = buildSchedulerWithFakeEngine(engineFinalAnswer)
                .execute(buildRuntime(), "帮我看看周杰伦的歌")
                .block();

        assertNotNull(result);
        assertEquals(WorkflowExitReason.COMPLETED, result.getExitReason());
        assertEquals(3, result.getExecutions().size(), "应执行 查询→检查→点评 三个节点");

        WorkflowNodeExecutionSnapshot check = snapshot(result, 1);
        assertEquals("check-result", check.nodeId);
        assertEquals(WorkflowNodeType.CONDITION, check.type);
        assertEquals("has-result", check.output, "应命中 has-result 分支");
        assertEquals("write-review", check.routedToNodeId);

        assertEquals(review, result.getFinalOutput());
        assertEquals(2, engineInputs.size(), "两个 AGENT 节点各调用引擎一次");
        Object expectedArtist = definition.getInitialState() != null
                ? definition.getInitialState().get("artist") : null;
        assertTrue(engineInputs.get(0).contains(String.valueOf(expectedArtist)),
                "入口节点应渲染 state.artist 模板，实际输入: " + engineInputs.get(0));
        assertTrue(engineInputs.get(1).contains("查询到歌手周杰伦"),
                "点评节点应注入黑板 queryResult，实际输入: " + engineInputs.get(1));
    }

    @Test
    void shouldRouteToFallbackWhenQueryHasNoResult() {
        engineAnswer.set("抱歉，未找到该歌手的歌曲信息");
        WorkflowExecutionResult result = buildSchedulerWithFakeEngine("无关回答")
                .execute(buildRuntime(), "帮我看看周杰伦的歌")
                .block();

        assertNotNull(result);
        assertEquals(WorkflowExitReason.COMPLETED, result.getExitReason());
        assertEquals(3, result.getExecutions().size(), "应执行 查询→检查→兜底 三个节点");

        WorkflowNodeExecutionSnapshot check = snapshot(result, 1);
        assertEquals("no-result", check.output, "应命中 no-result 分支");
        assertEquals("fallback-reply", check.routedToNodeId);

        WorkflowNodeExecutionSnapshot fallback = snapshot(result, 2);
        assertEquals(WorkflowNodeType.CODE, fallback.type);
        assertEquals("抱歉，未能查询到该歌手的歌曲信息，请稍后再试或换个歌手试试～",
                fallback.output, "兜底组件输出应写入节点执行记录");
        assertEquals(fallback.output, result.getFinalOutput());
        assertEquals(1, engineInputs.size(), "兜底分支不应再调用 AGENT 引擎");
    }

    /* 2026-10-14 回归：模型道歉话术用「没有找到」而非「未找到」，曾绕过关键词匹配误走 has-result */
    @Test
    void shouldRouteToFallbackForApologyPhrasing() {
        engineAnswer.set("我查了音乐目录，可是没有找到歌手 vinist123 的任何歌曲呢！"
                + "看起来这位歌手的作品还没有收录到我的音乐目录里呢～");
        WorkflowExecutionResult result = buildSchedulerWithFakeEngine("无关回答")
                .execute(buildRuntime(), "帮我点评一下这位歌手")
                .block();

        assertNotNull(result);
        WorkflowNodeExecutionSnapshot check = snapshot(result, 1);
        assertEquals("no-result", check.output, "道歉话术应命中 no-result 分支");
        assertEquals("fallback-reply", check.routedToNodeId);
        assertEquals(1, engineInputs.size(), "兜底分支不应再调用 AGENT 引擎");
    }

    /* 模型原样回显工具 JSON 时也应识别为空结果 */
    @Test
    void shouldRouteToFallbackForRawEmptySongsJson() {
        engineAnswer.set("{\"artist\": \"vinist123\", \"songs\": []}");
        WorkflowExecutionResult result = buildSchedulerWithFakeEngine("无关回答")
                .execute(buildRuntime(), "帮我点评一下这位歌手")
                .block();

        assertNotNull(result);
        WorkflowNodeExecutionSnapshot check = snapshot(result, 1);
        assertEquals("no-result", check.output, "空 songs 数组应命中 no-result 分支");
        assertEquals("fallback-reply", check.routedToNodeId);
    }

    @Test
    void compilerShouldRejectCyclicWorkflow() {
        WorkflowConfigModel cyclic = new WorkflowConfigModel();
        cyclic.setId("cyclic");
        cyclic.setName("有环工作流");
        cyclic.setEntry("a");

        WorkflowConfigModel.NodeConfig a = new WorkflowConfigModel.NodeConfig();
        a.setId("a");
        a.setType(WorkflowNodeType.AGENT);
        a.setAgentId("music-agent");
        WorkflowConfigModel.NodeConfig b = new WorkflowConfigModel.NodeConfig();
        b.setId("b");
        b.setType(WorkflowNodeType.CODE);
        b.setComponent("musicFallbackReplier");
        cyclic.setNodes(List.of(a, b));

        WorkflowConfigModel.EdgeConfig ab = new WorkflowConfigModel.EdgeConfig();
        ab.setFrom("a");
        ab.setTo("b");
        WorkflowConfigModel.EdgeConfig ba = new WorkflowConfigModel.EdgeConfig();
        ba.setFrom("b");
        ba.setTo("a");
        cyclic.setEdges(List.of(ab, ba));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new WorkflowCompiler().compile(cyclic, "cyclic.yml"));
        assertTrue(ex.getMessage().contains("环"), "应报存在环: " + ex.getMessage());
    }

    /* ---------- 并行分支 / Join 增强（任务 A） ---------- */

    @Test
    void compilerShouldAcceptParallelFanOutAndJoin() {
        WorkflowDefinition def = new WorkflowCompiler().compile(parallelConfig(), "parallel.yml");
        assertEquals(2, def.getNode("dispatch").getOutgoingEdges().size(), "dispatch 应并行扇出到 2 个分支");
        long combineIn = def.getEdges().stream()
                .filter(e -> "combine".equals(e.getToNodeId()) && !e.isConditional()).count();
        assertEquals(2, combineIn, "combine 应被 2 条并行分支汇聚（Join）");
    }

    @Test
    void shouldCompileParallelMusicWorkflowYmlFromClasspath() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/agent-config/workflows/parallel-music-workflow.yml")) {
            assertNotNull(in, "并行示例 yml 必须在 classpath 上");
            ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
            yamlMapper.setPropertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE);
            WorkflowConfigModel config = yamlMapper.readValue(in, WorkflowConfigModel.class);
            WorkflowDefinition def = new WorkflowCompiler().compile(config, "parallel-music-workflow.yml");
            assertEquals(2, def.getNode("dispatch").getOutgoingEdges().size(), "dispatch 应并行扇出");
            long combineIn = def.getEdges().stream()
                    .filter(e -> "combine".equals(e.getToNodeId()) && !e.isConditional()).count();
            assertEquals(2, combineIn, "combine 应为 Join 节点（汇聚 2 个并行分支）");
        }
    }

    @Test
    void shouldRunParallelBranchesAndJoin() {
        WorkflowDefinition def = new WorkflowCompiler().compile(parallelConfig(), "parallel.yml");
        Map<String, IWorkflowCodeNode> codeNodes = new LinkedHashMap<>();
        codeNodes.put("dispatch", state -> Mono.just("DISPATCH"));
        codeNodes.put("query-a", state -> Mono.just("A歌手350首"));
        codeNodes.put("query-b", state -> Mono.just("B歌手200首"));
        codeNodes.put("combine", state -> Mono.just("【并行汇聚】A="
                + state.getNodeOutput("queryA") + "；B=" + state.getNodeOutput("queryB")));
        WorkflowRuntime runtime = buildCodeRuntime(def, codeNodes);

        WorkflowExecutionResult result = buildSchedulerWithFakeEngine("x")
                .execute(runtime, "hi", null).block();
        assertNotNull(result);
        assertEquals(WorkflowExitReason.COMPLETED, result.getExitReason(), "并行+Join 应成功");
        assertEquals(4, result.getExecutions().size(), "dispatch+query-a+query-b+combine=4");
        assertEquals("【并行汇聚】A=A歌手350首；B=B歌手200首", result.getFinalOutput());

        long joinExecs = result.getExecutions().stream()
                .filter(e -> "combine".equals(e.getNodeId())).count();
        assertEquals(1, joinExecs, "Join 节点只应执行一次（屏障生效）");

        WorkflowNodeExecution dispatchExec = result.getExecutions().stream()
                .filter(e -> "dispatch".equals(e.getNodeId())).findFirst().get();
        assertEquals(List.of("query-a", "query-b"), dispatchExec.getRoutedToNodeIds(),
                "dispatch 应并行扇出到 query-a, query-b");
    }

    @Test
    void shouldFailWhenParallelBranchFails() {
        WorkflowDefinition def = new WorkflowCompiler().compile(parallelConfig(), "parallel.yml");
        Map<String, IWorkflowCodeNode> codeNodes = new LinkedHashMap<>();
        codeNodes.put("dispatch", state -> Mono.just("DISPATCH"));
        codeNodes.put("query-a", state -> Mono.error(new IllegalStateException("分支A炸了")));
        codeNodes.put("query-b", state -> Mono.just("B歌手200首"));
        codeNodes.put("combine", state -> Mono.just("never"));
        WorkflowRuntime runtime = buildCodeRuntime(def, codeNodes);

        WorkflowExecutionResult result = buildSchedulerWithFakeEngine("x")
                .execute(runtime, "hi", null).block();
        assertNotNull(result);
        assertEquals(WorkflowExitReason.NODE_FAILED, result.getExitReason(), "并行分支失败应整体 NODE_FAILED");
    }

    @Test
    void compilerShouldRejectNonConditionWithWhen() {
        WorkflowConfigModel cfg = new WorkflowConfigModel();
        cfg.setId("bad"); cfg.setName("bad"); cfg.setEntry("a");
        WorkflowConfigModel.NodeConfig a = new WorkflowConfigModel.NodeConfig();
        a.setId("a"); a.setType(WorkflowNodeType.CODE); a.setComponent("musicFallbackReplier");
        WorkflowConfigModel.NodeConfig b = new WorkflowConfigModel.NodeConfig();
        b.setId("b"); b.setType(WorkflowNodeType.CODE); b.setComponent("musicFallbackReplier");
        WorkflowConfigModel.NodeConfig c = new WorkflowConfigModel.NodeConfig();
        c.setId("c"); c.setType(WorkflowNodeType.CODE); c.setComponent("musicFallbackReplier");
        cfg.setNodes(List.of(a, b, c));
        WorkflowConfigModel.EdgeConfig ab = new WorkflowConfigModel.EdgeConfig();
        ab.setFrom("a"); ab.setTo("b"); ab.setWhen("x");
        WorkflowConfigModel.EdgeConfig ac = new WorkflowConfigModel.EdgeConfig();
        ac.setFrom("a"); ac.setTo("c");
        cfg.setEdges(List.of(ab, ac));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new WorkflowCompiler().compile(cfg, "bad.yml"));
        assertTrue(ex.getMessage().contains("不允许携带 when"), "应报非 CONDITION 出边带 when: " + ex.getMessage());
    }

    @Test
    void compilerShouldRejectJoinWithMixedIncoming() {
        WorkflowConfigModel cfg = new WorkflowConfigModel();
        cfg.setId("bad"); cfg.setName("bad"); cfg.setEntry("a");
        WorkflowConfigModel.NodeConfig a = new WorkflowConfigModel.NodeConfig();
        a.setId("a"); a.setType(WorkflowNodeType.CODE); a.setComponent("musicFallbackReplier");
        WorkflowConfigModel.NodeConfig b = new WorkflowConfigModel.NodeConfig();
        b.setId("b"); b.setType(WorkflowNodeType.CODE); b.setComponent("musicFallbackReplier");
        WorkflowConfigModel.NodeConfig c = new WorkflowConfigModel.NodeConfig();
        c.setId("c"); c.setType(WorkflowNodeType.CODE); c.setComponent("musicFallbackReplier");
        WorkflowConfigModel.NodeConfig cond = new WorkflowConfigModel.NodeConfig();
        cond.setId("cond"); cond.setType(WorkflowNodeType.CONDITION); cond.setComponent("musicResultCheckCondition");
        WorkflowConfigModel.NodeConfig join = new WorkflowConfigModel.NodeConfig();
        join.setId("join"); join.setType(WorkflowNodeType.CODE); join.setComponent("musicFallbackReplier");
        cfg.setNodes(List.of(a, b, c, cond, join));
        cfg.setEdges(List.of(edge("a", "join"), edge("b", "join"), edge("c", "join"), edge("cond", "join", "x")));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new WorkflowCompiler().compile(cfg, "bad.yml"));
        assertTrue(ex.getMessage().contains("汇聚节点不可同时"), "应报汇聚节点混用: " + ex.getMessage());
    }

    private WorkflowConfigModel parallelConfig() {
        WorkflowConfigModel cfg = new WorkflowConfigModel();
        cfg.setId("parallel");
        cfg.setName("并行");
        cfg.setEntry("dispatch");
        cfg.setNodes(List.of(
                node("dispatch", WorkflowNodeType.CODE, "dispatch", "musicDispatch"),
                node("query-a", WorkflowNodeType.CODE, "queryA", "musicFallbackReplier"),
                node("query-b", WorkflowNodeType.CODE, "queryB", "musicFallbackReplier"),
                node("combine", WorkflowNodeType.CODE, "review", "musicFallbackReplier")));
        cfg.setEdges(List.of(edge("dispatch", "query-a"), edge("dispatch", "query-b"),
                edge("query-a", "combine"), edge("query-b", "combine")));
        return cfg;
    }

    private WorkflowConfigModel.NodeConfig node(String id, WorkflowNodeType type,
                                                String outputKey, String component) {
        WorkflowConfigModel.NodeConfig n = new WorkflowConfigModel.NodeConfig();
        n.setId(id); n.setType(type); n.setOutputKey(outputKey); n.setComponent(component);
        return n;
    }

    private WorkflowConfigModel.EdgeConfig edge(String from, String to) {
        WorkflowConfigModel.EdgeConfig e = new WorkflowConfigModel.EdgeConfig();
        e.setFrom(from); e.setTo(to);
        return e;
    }

    private WorkflowConfigModel.EdgeConfig edge(String from, String to, String when) {
        WorkflowConfigModel.EdgeConfig e = new WorkflowConfigModel.EdgeConfig();
        e.setFrom(from); e.setTo(to); e.setWhen(when);
        return e;
    }

    private WorkflowRuntime buildCodeRuntime(WorkflowDefinition definition,
                                             Map<String, IWorkflowCodeNode> codeNodes) {
        Map<String, AgentRuntime> agentNodes = new LinkedHashMap<>();
        Map<String, com.vinist.domain.agent.model.workflow.IWorkflowCondition> conditionNodes = new LinkedHashMap<>();
        return WorkflowRuntime.builder()
                .workflowId(definition.getId())
                .definition(definition)
                .agentNodes(agentNodes)
                .codeNodes(codeNodes)
                .conditionNodes(conditionNodes)
                .build();
    }

    /* ---------- 辅助构造 ---------- */

    private WorkflowScheduler buildSchedulerWithFakeEngine(String finalAnswerForSecondCall) {
        IAgentExecutionEngine fakeEngine = (request, port) -> {
            engineInputs.add(request.getUserMessage());
            String answer = engineInputs.size() <= 1
                    ? engineAnswer.get() : finalAnswerForSecondCall;
            ReactExecutionResult result = ReactExecutionResult.builder()
                    .exitReason(ReactExitReason.COMPLETED)
                    .finalAnswer(answer)
                    .build();
            return Mono.just(result);
        };
        IToolExecutorPort noOpTool = fakeToolExecutor((t, n, i) ->
                new ToolExecutionResult("{}", 0L, null, null, true, null));
        return new WorkflowScheduler(fakeEngine, noOpEventPublisher(), noOpTool);
    }

    /** 无操作的事件发布器：单元测试不发 SSE 事件 */
    private com.vinist.domain.agent.service.IConversationStreamEventPublisher noOpEventPublisher() {
        return new com.vinist.domain.agent.service.IConversationStreamEventPublisher() {
            @Override
            public void open(com.vinist.domain.agent.model.telemetry.TurnTelemetry telemetry) {
            }

            @Override
            public reactor.core.publisher.Flux<com.vinist.domain.agent.model.telemetry.ConversationStreamEvent> events(String turnId) {
                return reactor.core.publisher.Flux.empty();
            }

            @Override
            public void publish(com.vinist.domain.agent.model.telemetry.TurnTelemetry telemetry,
                                com.vinist.domain.agent.model.telemetry.ConversationStreamEventType type,
                                java.util.Map<String, Object> payload) {
            }

            @Override
            public void publishReasoningDelta(com.vinist.domain.agent.model.telemetry.TurnTelemetry telemetry,
                                              String cumulativeReasoning) {
            }

            @Override
            public void complete(com.vinist.domain.agent.model.telemetry.TurnTelemetry telemetry) {
            }
        };
    }

    @FunctionalInterface
    private interface TriTool {
        ToolExecutionResult apply(String agentId, String toolName, String input);
    }

    private IToolExecutorPort fakeToolExecutor(TriTool fn) {
        return new IToolExecutorPort() {
            @Override
            public String execute(String targetId, String toolName, String toolInput) {
                ToolExecutionResult r = fn.apply(targetId, toolName, toolInput);
                return r != null ? r.output() : null;
            }

            @Override
            public ToolExecutionResult executeWithMetadata(String targetId, String toolName, String toolInput) {
                return fn.apply(targetId, toolName, toolInput);
            }
        };
    }

    private WorkflowRuntime buildRuntime() {
        IReactModelPort dummyPort = (request, context) -> Flux.empty();
        AgentRuntime agentRuntime = AgentRuntime.builder()
                .agentId("music-agent")
                .reactModelPort(dummyPort)
                .build();

        Map<String, AgentRuntime> agentNodes = new LinkedHashMap<>();
        agentNodes.put("query-song-count", agentRuntime);
        agentNodes.put("write-review", agentRuntime);

        Map<String, com.vinist.domain.agent.model.workflow.IWorkflowCodeNode> codeNodes = new LinkedHashMap<>();
        codeNodes.put("fallback-reply", new MusicFallbackReplier());

        Map<String, com.vinist.domain.agent.model.workflow.IWorkflowCondition> conditionNodes = new LinkedHashMap<>();
        conditionNodes.put("check-result", new MusicResultCheckCondition());

        return WorkflowRuntime.builder()
                .workflowId(definition.getId())
                .definition(definition)
                .agentNodes(agentNodes)
                .codeNodes(codeNodes)
                .conditionNodes(conditionNodes)
                .build();
    }

    private record WorkflowNodeExecutionSnapshot(String nodeId, WorkflowNodeType type,
                                                 Object output, String routedToNodeId) {
    }

    private WorkflowNodeExecutionSnapshot snapshot(WorkflowExecutionResult result, int index) {
        var execution = result.getExecutions().get(index);
        return new WorkflowNodeExecutionSnapshot(execution.getNodeId(), execution.getType(),
                execution.getOutput(), execution.getRoutedToNodeId());
    }

    /* WorkflowState.renderTemplate 顺带覆盖 */
    @Test
    void stateShouldRenderTemplateWithNodeOutputPriority() {
        WorkflowState state = new WorkflowState(Map.of("artist", "王力宏"));
        state.setNodeOutput("artist", "陈奕迅");
        assertEquals("歌手：陈奕迅", state.renderTemplate("歌手：${artist}"));
        assertEquals("未知 ${missing}", state.renderTemplate("未知 ${missing}"));
    }

    /* ---------- TOOL 节点（Phase 8 遗留项①） ---------- */

    @Test
    void shouldExecuteToolNodeAndRenderInput() {
        WorkflowDefinition def = new WorkflowCompiler().compile(toolConfig(), "tool.yml");
        AtomicReference<String> target = new AtomicReference<>();
        AtomicReference<String> name = new AtomicReference<>();
        AtomicReference<String> input = new AtomicReference<>();
        IToolExecutorPort fakeTool = fakeToolExecutor((t, n, i) -> {
            target.set(t);
            name.set(n);
            input.set(i);
            return new ToolExecutionResult("{\"songs\":3}", 5L, "local", "function", true, null);
        });
        IAgentExecutionEngine engine = (request, port) -> Mono.just(ReactExecutionResult.builder()
                .exitReason(ReactExitReason.COMPLETED).finalAnswer("x").build());
        WorkflowScheduler scheduler = new WorkflowScheduler(engine, noOpEventPublisher(), fakeTool);
        WorkflowExecutionResult result = scheduler.execute(buildCodeRuntime(def, new LinkedHashMap<>()), "查周杰伦").block();

        assertNotNull(result);
        assertEquals(WorkflowExitReason.COMPLETED, result.getExitReason(), "TOOL 节点应成功");
        assertEquals(1, result.getExecutions().size());
        WorkflowNodeExecution toolExec = result.getExecutions().get(0);
        assertEquals(WorkflowNodeType.TOOL, toolExec.getType());
        assertEquals("{\"songs\":3}", toolExec.getOutput(), "工具输出应写入节点执行记录");
        assertEquals("music-agent", target.get(), "应以 agent-id 作为工具作用域");
        assertEquals("demoTool", name.get(), "应调用指定工具");
        assertEquals("{\"q\":\"查周杰伦\"}", input.get(), "input-template 应渲染 ${userMessage}");
    }

    @Test
    void shouldFailWhenToolNodeReturnsFailure() {
        WorkflowDefinition def = new WorkflowCompiler().compile(toolConfig(), "tool.yml");
        IToolExecutorPort fakeTool = fakeToolExecutor((t, n, i) ->
                new ToolExecutionResult(null, 1L, "local", "function", false, "boom"));
        IAgentExecutionEngine engine = (request, port) -> Mono.just(ReactExecutionResult.builder()
                .exitReason(ReactExitReason.COMPLETED).finalAnswer("x").build());
        WorkflowScheduler scheduler = new WorkflowScheduler(engine, noOpEventPublisher(), fakeTool);
        WorkflowExecutionResult result = scheduler.execute(buildCodeRuntime(def, new LinkedHashMap<>()), "x").block();

        assertNotNull(result);
        assertEquals(WorkflowExitReason.NODE_FAILED, result.getExitReason(), "工具业务失败应整体 NODE_FAILED");
    }

    @Test
    void compilerShouldRejectToolNodeMissingToolName() {
        WorkflowConfigModel cfg = new WorkflowConfigModel();
        cfg.setId("bad");
        cfg.setName("bad");
        cfg.setEntry("t");
        WorkflowConfigModel.NodeConfig t = new WorkflowConfigModel.NodeConfig();
        t.setId("t");
        t.setType(WorkflowNodeType.TOOL);
        t.setAgentId("music-agent"); // 故意缺 tool-name
        cfg.setNodes(List.of(t));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new WorkflowCompiler().compile(cfg, "bad.yml"));
        assertTrue(ex.getMessage().contains("tool-name"), "应报缺少 tool-name: " + ex.getMessage());
    }

    private WorkflowConfigModel toolConfig() {
        WorkflowConfigModel cfg = new WorkflowConfigModel();
        cfg.setId("tool-demo");
        cfg.setName("工具示例");
        cfg.setEntry("tool1");
        WorkflowConfigModel.NodeConfig t = new WorkflowConfigModel.NodeConfig();
        t.setId("tool1");
        t.setType(WorkflowNodeType.TOOL);
        t.setAgentId("music-agent");
        t.setToolName("demoTool");
        t.setInputTemplate("{\"q\":\"${userMessage}\"}");
        t.setOutputKey("toolOut");
        cfg.setNodes(List.of(t));
        return cfg;
    }

}
