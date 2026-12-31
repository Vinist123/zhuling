package com.vinist.test;

import com.vinist.caseflow.agent.context.ContextCompactionServiceImpl;
import com.vinist.domain.agent.model.ModuleConfig;
import com.vinist.domain.agent.model.context.ContextCompactionRequest;
import com.vinist.domain.agent.model.context.ContextCompactionResult;
import com.vinist.domain.agent.model.entity.MessageEntity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 9-C 上下文压缩回归测试。
 *
 * <p>最重要的一条：未声明 compaction 时，结果必须与 9-C 之前 ChatServiceImpl.limitHistory()
 * 的尾部截断逐条一致（expectedLegacy 是独立复刻的旧算法，用于对照）。
 */
class ContextCompactionServiceImplTest {

    private final ContextCompactionServiceImpl service = new ContextCompactionServiceImpl();

    @Test
    void legacyShouldMatchOriginalTailTruncation() {
        List<MessageEntity> history = history(10, 40);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .maxMessages(4)
                .maxCharacters(150)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertEquals(ContextCompactionResult.STRATEGY_LEGACY, result.getStrategy());
        assertFalse(result.isCompacted());
        assertEquals(contents(expectedLegacy(history, 4, 150)), contents(result.getMessages()));
        assertEquals(history.size() - result.getMessages().size(), result.getCompactedMessageCount());
    }

    @Test
    void noConfigShouldKeepAllHistory() {
        List<MessageEntity> history = history(6, 30);

        ContextCompactionResult result = compact(history, null);

        assertEquals(ContextCompactionResult.STRATEGY_LEGACY, result.getStrategy());
        assertEquals(contents(history), contents(result.getMessages()));
        assertEquals(0, result.getCompactedMessageCount());
        assertFalse(result.isCompacted());
    }

    @Test
    void explicitLegacyShouldKeepOriginalBehaviour() {
        List<MessageEntity> history = history(8, 30);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("legacy")
                .maxMessages(3)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertEquals(ContextCompactionResult.STRATEGY_LEGACY, result.getStrategy());
        assertEquals(contents(expectedLegacy(history, 3, Integer.MAX_VALUE)), contents(result.getMessages()));
    }

    @Test
    void layeredShouldSummarizeOlderMessagesAndKeepRecentOriginal() {
        List<MessageEntity> history = history(10, 40);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("layered")
                .tokenBudget(200)
                .recentMessages(2)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertEquals(ContextCompactionResult.STRATEGY_LAYERED, result.getStrategy());
        assertTrue(result.isCompacted());
        assertEquals(8, result.getCompactedMessageCount());
        // 首条为摘要消息，后两条为最近原文
        assertEquals(3, result.getMessages().size());
        assertTrue(result.getMessages().get(0).getContent().startsWith("[历史摘要]"));
        assertEquals("user", result.getMessages().get(0).getRole());
        assertEquals(history.get(8).getContent(), result.getMessages().get(1).getContent());
        assertEquals(history.get(9).getContent(), result.getMessages().get(2).getContent());
        assertTrue(result.getSummaryCharacterCount() > 0);
    }

    @Test
    void layeredShouldNotCompactWithoutOlderMessages() {
        List<MessageEntity> history = history(3, 30);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("layered")
                .tokenBudget(200)
                .recentMessages(4)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertEquals(ContextCompactionResult.STRATEGY_LAYERED, result.getStrategy());
        assertFalse(result.isCompacted());
        assertEquals(contents(history), contents(result.getMessages()));
    }

    @Test
    void layeredShouldRespectTokenBudget() {
        // 老消息很长、最近两条很短，确保触发压缩而不是「近期原文超预算」的降级分支
        List<MessageEntity> history = new ArrayList<>(history(18, 120));
        history.addAll(history(2, 20));
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("layered")
                .tokenBudget(50)
                .recentMessages(2)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertTrue(result.isCompacted());
        // tokenBudget * 4 = 200 字符预算，前缀与后缀均已计入
        assertTrue(result.getEstimatedCharacters() <= 200,
                "实际=" + result.getEstimatedCharacters());
        assertEquals(result.getEstimatedCharacters() / 4, result.getEstimatedTokens());
    }

    @Test
    void layeredShouldFallbackToTailWhenRecentExceedsBudget() {
        List<MessageEntity> history = history(10, 100);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("layered")
                .tokenBudget(25)
                .recentMessages(4)
                .maxMessages(3)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertEquals(ContextCompactionResult.STRATEGY_LAYERED, result.getStrategy());
        assertFalse(result.isCompacted());
        assertEquals(contents(expectedLegacy(history, 3, Integer.MAX_VALUE)), contents(result.getMessages()));
    }

    @Test
    void layeredShouldRespectMaxCharactersAsHardLimit() {
        List<MessageEntity> history = history(20, 100);
        ModuleConfig.ContextConfig config = ModuleConfig.ContextConfig.builder()
                .compaction("layered")
                .tokenBudget(1000)
                .maxCharacters(250)
                .recentMessages(2)
                .build();

        ContextCompactionResult result = compact(history, config);

        assertTrue(result.isCompacted());
        assertTrue(result.getEstimatedCharacters() <= 250,
                "实际=" + result.getEstimatedCharacters());
    }

    private ContextCompactionResult compact(List<MessageEntity> history, ModuleConfig.ContextConfig config) {
        return service.compact(ContextCompactionRequest.builder()
                .history(history)
                .contextConfig(config)
                .build());
    }

    /** 独立复刻 9-C 之前的 limitHistory()，用于对照验证零行为变化 */
    private List<MessageEntity> expectedLegacy(List<MessageEntity> history, int maxMessages, int maxCharacters) {
        int characters = 0;
        int selectedCount = 0;
        for (int index = history.size() - 1; index >= 0 && selectedCount < maxMessages; index--) {
            int entityCharacters = history.get(index).getContent() == null
                    ? 0 : history.get(index).getContent().length();
            if (selectedCount > 0 && characters + entityCharacters > maxCharacters) {
                break;
            }
            characters += entityCharacters;
            selectedCount++;
        }
        return new ArrayList<>(history.subList(history.size() - selectedCount, history.size()));
    }

    private List<MessageEntity> history(int count, int contentLength) {
        List<MessageEntity> list = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            StringBuilder content = new StringBuilder("第 " + index + " 轮：");
            while (content.length() < contentLength) {
                content.append("内容").append(index);
            }
            list.add(MessageEntity.builder()
                    .role(index % 2 == 0 ? "user" : "assistant")
                    .content(content.substring(0, contentLength))
                    .build());
        }
        return list;
    }

    private List<String> contents(List<MessageEntity> messages) {
        List<String> list = new ArrayList<>();
        for (MessageEntity message : messages) {
            list.add(message.getContent());
        }
        return list;
    }

}
