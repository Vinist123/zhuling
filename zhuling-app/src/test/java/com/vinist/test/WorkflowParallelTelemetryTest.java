package com.vinist.test;

import com.vinist.caseflow.agent.workflow.WorkflowScheduler;
import com.vinist.domain.agent.adapter.port.IAgentExecutionEngine;
import com.vinist.domain.agent.adapter.port.IReactModelPort;
import com.vinist.domain.agent.adapter.port.IToolExecutorPort;
import com.vinist.domain.agent.model.AgentRuntime;
import com.vinist.domain.agent.model.react.ReactExecutionResult;
import com.vinist.domain.agent.model.react.ReactExitReason;
import com.vinist.domain.agent.model.react.ReactModelResponse;
import com.vinist.domain.agent.model.react.ReactStep;
import com.vinist.domain.agent.model.react.ReactToolResult;
import com.vinist.domain.agent.model.react.ToolExecutionResult;
import com.vinist.domain.agent.model.telemetry.ChatUsageMetrics;
import com.vinist.domain.agent.model.telemetry.ConversationStreamEvent;
import com.vinist.domain.agent.model.telemetry.ConversationStreamEventType;
import com.vinist.domain.agent.model.telemetry.TurnTelemetry;
import com.vinist.domain.agent.model.workflow.WorkflowConfigModel;
import com.vinist.domain.agent.model.workflow.WorkflowDefinition;
import com.vinist.domain.agent.model.workflow.WorkflowExecutionResult;
import com.vinist.domain.agent.model.workflow.WorkflowExitReason;
import com.vinist.domain.agent.model.workflow.WorkflowNodeType;
import com.vinist.domain.agent.model.workflow.WorkflowRuntime;
import com.vinist.domain.agent.service.IConversationStreamEventPublisher;
import com.vinist.infrastructure.runtime.workflow.WorkflowCompiler;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 并行工作流遥测回归：两个并行 AGENT 分支同时完成时，
 * reactProcess / usage / toolCalls 的累加不能因并发读改写丢失任一节点的数据。
 */
class WorkflowParallelTelemetryTest {

    private static final int ROUNDS = 10;

    @Test
    void parallelAgentBranchesShouldNotLoseTelemetry() {
        for (int round = 0; round < ROUNDS; round++) {
            int stepCount = runOnce();
            assertEquals(4, stepCount, "第 " + round + " 轮：并行工作流的 ReAct 步骤数应汇总全部 4 个 AGENT 节点");
        }
    }

    private int runOnce() {
        WorkflowDefinition definition = compileConfig();
        CountDownLatch bothBranchesReady = new CountDownLatch(2);
        IAgentExecutionEngine engine = (request, port) -> {
            String agentId = request.getAgentId();
            if ("agent-b".equals(agentId) || "agent-c".equals(agentId)) {
                return Mono.fromCallable(() -> {
                    bothBranchesReady.countDown();
                    bothBranchesReady.await(2, TimeUnit.SECONDS);
                    return resultFor(agentId);
                }).subscribeOn(Schedulers.boundedElastic());
            }
            return Mono.just(resultFor(agentId));
        };
        WorkflowRuntime runtime = runtimeFor(definition);
        TurnTelemetry telemetry = TurnTelemetry.builder()
                .turnId("turn-parallel-telemetry")
                .sessionId("session-1")
                .toolCalls(new ArrayList<>())
                .build();

        WorkflowExecutionResult result = new WorkflowScheduler(engine, noOpPublisher(), noOpToolExecutor())
                .execute(runtime, "并行遥测回归", telemetry)
                .block();

        assertNotNull(result);
        assertEquals(WorkflowExitReason.COMPLETED, result.getExitReason(), "并行工作流应执行成功");
        assertNotNull(telemetry.getReactProcess(), "应写入 ReAct 过程遥测");
        assertEquals(4, telemetry.getReactProcess().getStepCount(), "应累计 4 个 AGENT 节点步骤");
        assertEquals(4, telemetry.getReactProcess().getTotalToolCalls());
        assertEquals(4, telemetry.getToolCalls().size(), "应累计 4 次工具调用");
        assertNotNull(telemetry.getUsage(), "应累计 token 用量");
        assertEquals(60L, telemetry.getUsage().getTotalTokens());
        return telemetry.getReactProcess().getStepCount();
    }

    private WorkflowDefinition compileConfig() {
        WorkflowConfigModel config = new WorkflowConfigModel();
        config.setId("parallel-agent-telemetry");
        config.setName("并行 Agent 遥测回归");
        config.setEntry("a");
        config.setNodes(List.of(
                agentNode("a", "agent-a"),
                agentNode("b", "agent-b"),
                agentNode("c", "agent-c"),
                agentNode("join", "agent-join")));
        config.setEdges(List.of(
                edge("a", "b"),
                edge("a", "c"),
                edge("b", "join"),
                edge("c", "join")));
        return new WorkflowCompiler().compile(config, "parallel-agent-telemetry.yml");
    }

    private WorkflowConfigModel.NodeConfig agentNode(String id, String agentId) {
        WorkflowConfigModel.NodeConfig node = new WorkflowConfigModel.NodeConfig();
        node.setId(id);
        node.setType(WorkflowNodeType.AGENT);
        node.setAgentId(agentId);
        return node;
    }

    private WorkflowConfigModel.EdgeConfig edge(String from, String to) {
        WorkflowConfigModel.EdgeConfig edge = new WorkflowConfigModel.EdgeConfig();
        edge.setFrom(from);
        edge.setTo(to);
        return edge;
    }

    private WorkflowRuntime runtimeFor(WorkflowDefinition definition) {
        IReactModelPort dummyPort = (request, context) -> Flux.empty();
        Map<String, AgentRuntime> agentNodes = new LinkedHashMap<>();
        for (String nodeId : List.of("a", "b", "c", "join")) {
            agentNodes.put(nodeId, AgentRuntime.builder()
                    .agentId("agent-" + nodeId)
                    .reactModelPort(dummyPort)
                    .build());
        }
        return WorkflowRuntime.builder()
                .workflowId(definition.getId())
                .definition(definition)
                .agentNodes(agentNodes)
                .codeNodes(new LinkedHashMap<>())
                .conditionNodes(new LinkedHashMap<>())
                .build();
    }

    private ReactExecutionResult resultFor(String agentId) {
        Instant now = Instant.now();
        ReactToolResult tool = ReactToolResult.builder()
                .id("call-" + agentId)
                .name("demo-tool-" + agentId)
                .arguments("{}")
                .output("ok")
                .failed(false)
                .durationMs(1L)
                .serverName("local")
                .toolType("function")
                .build();
        ReactModelResponse response = ReactModelResponse.builder()
                .content("answer-" + agentId)
                .reasoning("reason-" + agentId)
                .usage(ChatUsageMetrics.builder()
                        .promptTokens(10L)
                        .completionTokens(5L)
                        .totalTokens(15L)
                        .build())
                .build();
        ReactStep step = ReactStep.builder()
                .index(1)
                .modelResponse(response)
                .toolResults(List.of(tool))
                .build();
        return ReactExecutionResult.builder()
                .exitReason(ReactExitReason.COMPLETED)
                .finalAnswer("answer-" + agentId)
                .totalToolCalls(1)
                .steps(List.of(step))
                .startedAt(now)
                .finishedAt(now)
                .build();
    }

    private IConversationStreamEventPublisher noOpPublisher() {
        return new IConversationStreamEventPublisher() {
            @Override
            public void open(TurnTelemetry telemetry) {
            }

            @Override
            public Flux<ConversationStreamEvent> events(String turnId) {
                return Flux.empty();
            }

            @Override
            public void publish(TurnTelemetry telemetry, ConversationStreamEventType type,
                                Map<String, Object> payload) {
            }

            @Override
            public void publishReasoningDelta(TurnTelemetry telemetry, String cumulativeReasoning) {
            }

            @Override
            public void complete(TurnTelemetry telemetry) {
            }
        };
    }

    private IToolExecutorPort noOpToolExecutor() {
        return new IToolExecutorPort() {
            @Override
            public String execute(String targetId, String toolName, String toolInput) {
                return "{}";
            }

            @Override
            public ToolExecutionResult executeWithMetadata(String targetId, String toolName, String toolInput) {
                return new ToolExecutionResult("{}", 0L, null, null, true, null);
            }
        };
    }
}

