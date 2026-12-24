package com.vinist.test;

import com.vinist.caseflow.agent.react.ReactExecutor;
import com.vinist.domain.agent.adapter.port.IToolExecutorPort;
import com.vinist.domain.agent.adapter.port.IReactModelPort;
import com.vinist.domain.agent.model.react.ReactExecutionPolicy;
import com.vinist.domain.agent.model.react.ReactExecutionRequest;
import com.vinist.domain.agent.model.react.ReactExecutionResult;
import com.vinist.domain.agent.model.react.ReactExitReason;
import com.vinist.domain.agent.model.react.ReactModelChunk;
import com.vinist.domain.agent.model.react.ReactStep;
import com.vinist.domain.agent.model.react.ReactToolCall;
import com.vinist.domain.agent.model.react.ReactToolResult;
import com.vinist.domain.agent.model.react.ToolExecutionResult;
import com.vinist.domain.agent.model.telemetry.ConversationStreamEvent;
import com.vinist.domain.agent.model.telemetry.ConversationStreamEventType;
import com.vinist.domain.agent.model.telemetry.TurnTelemetry;
import com.vinist.domain.agent.service.IConversationStreamEventPublisher;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ReactExecutor 跨 step 重复工具调用防护验证。
 *
 * <p>场景：模型在 step1 / step2 用完全相同的入参调用同一工具，step3 才给出最终回答。
 * 预期：相同入参的第二次调用被复用上次结果（不真正执行工具），回灌文本附加"请勿重复调用"提示，
 * 工具执行端口只被调用 1 次——从根上避免模型反复查询直至 LLM 超时（真机 query-a 超时的复盘）。</p>
 */
class ReactExecutorTest {

    private static final String TOOL_ARGS =
            "{\"arguments\": [\"周杰伦\"], \"scriptPath\": \"scripts/find-by-artist.py\", \"skillName\": \"music-catalog\"}";

    @Test
    void repeatedToolCallAcrossStepsShouldReuseCachedResult() {
        AtomicInteger toolExecCount = new AtomicInteger();
        IToolExecutorPort toolExecutor = new IToolExecutorPort() {
            @Override
            public String execute(String targetId, String toolName, String toolInput) {
                throw new UnsupportedOperationException("测试只需 executeWithMetadata");
            }

            @Override
            public ToolExecutionResult executeWithMetadata(String targetId, String toolName, String toolInput) {
                toolExecCount.incrementAndGet();
                return new ToolExecutionResult(
                        "{\"artist\":\"周杰伦\",\"songs\":[\"晴天\",\"七里香\"]}",
                        12L, "skill", "skill", true, null);
            }
        };

        // 模型端口：按 step 返回不同响应——step1/2 相同 tool_call，step3 给出最终回答
        IReactModelPort modelPort = (request, context) -> {
            int step = context.getCurrentStep();
            if (step <= 2) {
                ReactToolCall toolCall = ReactToolCall.builder()
                        .id("call-" + step)
                        .name("execute_skill_script")
                        .arguments(TOOL_ARGS)
                        .build();
                return Flux.just(ReactModelChunk.builder()
                        .contentDelta("")
                        .toolCalls(List.of(toolCall))
                        .build());
            }
            return Flux.just(ReactModelChunk.builder()
                    .contentDelta("周杰伦共有 2 首歌：《晴天》《七里香》。")
                    .build());
        };

        ReactExecutionRequest request = ReactExecutionRequest.builder()
                .agentId("music-agent")
                .userMessage("查询歌手周杰伦一共有几首歌，列出歌名清单并说明总数")
                .policy(ReactExecutionPolicy.builder()
                        .maxSteps(5)
                        .maxToolCalls(5)
                        .llmTimeoutMs(60000)
                        .build())
                .build();

        ReactExecutionResult result = new ReactExecutor(toolExecutor, noOpPublisher())
                .execute(request, modelPort)
                .block();

        assertNotNull(result);
        assertEquals(ReactExitReason.COMPLETED, result.getExitReason(), "应正常收敛");
        assertEquals("周杰伦共有 2 首歌：《晴天》《七里香》。", result.getFinalAnswer());
        assertEquals(1, toolExecCount.get(), "相同入参的重复调用应被复用，工具只执行 1 次");

        // step2 应复用 step1 的结果，且回灌文本附加重复提示
        ReactStep step2 = result.getSteps().get(1);
        List<ReactToolResult> step2Results = step2.getToolResults();
        assertEquals(1, step2Results.size(), "step2 仍应有 1 条 tool 结果回灌");
        assertTrue(step2Results.get(0).getOutput().contains("已用相同参数执行过"),
                "复用结果应附加「请勿重复调用」提示，实际: " + step2Results.get(0).getOutput());
    }

    /** 无操作事件发布器：本测试不关心 SSE 事件，且请求不携带 telemetry（不会真正发布） */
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
}
