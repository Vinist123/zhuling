package com.vinist.caseflow.agent.context;

import com.vinist.domain.agent.model.ModuleConfig;
import com.vinist.domain.agent.model.context.ContextCompactionRequest;
import com.vinist.domain.agent.model.context.ContextCompactionResult;
import com.vinist.domain.agent.model.entity.MessageEntity;
import com.vinist.domain.agent.service.IContextCompactionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 上下文压缩服务实现（9-C）。
 *
 * <p>两种策略：
 * <ul>
 *   <li><b>legacy</b>（默认，不写 compaction 时）：完全复刻 9-C 之前 ChatServiceImpl.limitHistory()
 *       的尾部截断逻辑——从最新往前数，受 maxMessages / maxCharacters 限制，更早消息静默丢弃。</li>
 *   <li><b>layered</b>：最近 recentMessages 条原样保留，更早消息由规则压成一段摘要放在最前面；
 *       不调用 LLM，无额外模型成本、无网络依赖、结果确定可测。</li>
 * </ul>
 *
 * <p>分层语义：近的原文、老的要点摘录、预算与硬上限双重约束。
 * 摘要消息使用 user 角色，因为 ChatModelPortImpl.buildMessages 只把 user / assistant
 * 转成 Spring AI 消息，system 等角色会被跳过。
 */
@Slf4j
@Service
public class ContextCompactionServiceImpl implements IContextCompactionService {

    /** 粗略 token 估算：字符数 / 4，仅用于观测与预算，不引入 tokenizer 依赖 */
    private static final int CHARS_PER_TOKEN = 4;
    private static final int DEFAULT_RECENT_MESSAGES = 4;
    private static final int DEFAULT_BUDGET_CHARACTERS = 12000;
    private static final int MAX_SUMMARY_CHARACTERS = 600;
    private static final int MAX_SUMMARIZED_MESSAGES = 20;
    private static final int PER_MESSAGE_EXCERPT = 80;
    private static final String SUMMARY_ROLE = "user";
    private static final String SUMMARY_PREFIX = "[历史摘要] ";

    @Override
    public ContextCompactionResult compact(ContextCompactionRequest request) {
        List<MessageEntity> history = request == null || request.getHistory() == null
                ? List.of() : request.getHistory();
        ModuleConfig.ContextConfig config = request == null ? null : request.getContextConfig();

        if (isLayered(config)) {
            return layered(history, config);
        }
        return legacy(history, config);
    }

    /** 未声明或显式 legacy 均走原有行为 */
    private boolean isLayered(ModuleConfig.ContextConfig config) {
        return config != null
                && config.getCompaction() != null
                && ContextCompactionResult.STRATEGY_LAYERED.equalsIgnoreCase(config.getCompaction().trim());
    }

    /**
     * 原有尾部截断，逐行对齐 9-C 之前的 limitHistory()：
     * 从最新往前累加字符，超过 maxCharacters 或够 maxMessages 即停，返回尾部子列表。
     */
    private ContextCompactionResult legacy(List<MessageEntity> history, ModuleConfig.ContextConfig config) {
        List<MessageEntity> selected = selectTail(history, config);
        return buildResult(selected, ContextCompactionResult.STRATEGY_LEGACY,
                false, history.size() - selected.size(), 0);
    }

    private List<MessageEntity> selectTail(List<MessageEntity> history, ModuleConfig.ContextConfig config) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        int maxMessages = config != null && config.getMaxMessages() != null
                && config.getMaxMessages() > 0 ? config.getMaxMessages() : history.size();
        int maxCharacters = config != null && config.getMaxCharacters() != null
                && config.getMaxCharacters() > 0 ? config.getMaxCharacters() : Integer.MAX_VALUE;

        int characters = 0;
        int selectedCount = 0;
        for (int index = history.size() - 1; index >= 0 && selectedCount < maxMessages; index--) {
            int entityCharacters = contentLength(history.get(index));
            if (selectedCount > 0 && characters + entityCharacters > maxCharacters) {
                break;
            }
            characters += entityCharacters;
            selectedCount++;
        }
        return new ArrayList<>(history.subList(history.size() - selectedCount, history.size()));
    }

    /**
     * 分层压缩：近期原文 + 早期要点摘录。
     *
     * <p>预算 = tokenBudget * 4（未配则回退 maxCharacters，再未配用默认值），
     * 且不超过 maxCharacters 硬上限；近期原文已超预算时降级回尾部裁剪，避免把关键近期信息也压掉。
     */
    private ContextCompactionResult layered(List<MessageEntity> history, ModuleConfig.ContextConfig config) {
        if (history.isEmpty()) {
            return buildResult(List.of(), ContextCompactionResult.STRATEGY_LAYERED, false, 0, 0);
        }

        int hardLimit = config.getMaxCharacters() != null && config.getMaxCharacters() > 0
                ? config.getMaxCharacters() : Integer.MAX_VALUE;
        int budget = Math.min(resolveBudget(config), hardLimit);
        int recentCount = config.getRecentMessages() != null && config.getRecentMessages() > 0
                ? config.getRecentMessages() : DEFAULT_RECENT_MESSAGES;
        recentCount = Math.min(recentCount, history.size());

        List<MessageEntity> recent = new ArrayList<>(history.subList(history.size() - recentCount, history.size()));
        List<MessageEntity> older = new ArrayList<>(history.subList(0, history.size() - recentCount));
        int recentCharacters = characters(recent);

        if (older.isEmpty()) {
            return buildResult(recent, ContextCompactionResult.STRATEGY_LAYERED, false, 0, 0);
        }
        if (recentCharacters >= budget) {
            List<MessageEntity> trimmed = selectTail(history, config);
            return buildResult(trimmed, ContextCompactionResult.STRATEGY_LAYERED,
                    false, history.size() - trimmed.size(), 0);
        }

        // 前缀也计入预算，保证结果总字符数不超过 budget
        int summaryBudget = Math.min(budget - recentCharacters - SUMMARY_PREFIX.length(),
                MAX_SUMMARY_CHARACTERS);
        String summary = buildSummary(older, summaryBudget);
        List<MessageEntity> messages = new ArrayList<>();
        int summaryCharacters = 0;
        if (summary != null && !summary.isBlank()) {
            String content = SUMMARY_PREFIX + summary;
            summaryCharacters = content.length();
            messages.add(MessageEntity.builder().role(SUMMARY_ROLE).content(content).build());
        }
        messages.addAll(recent);

        log.debug("上下文分层压缩: 原始={} 条, 近期保留={} 条, 摘要={} 字符, 预算={} 字符",
                history.size(), recentCount, summaryCharacters, budget);
        return buildResult(messages, ContextCompactionResult.STRATEGY_LAYERED,
                true, older.size(), summaryCharacters);
    }

    private int resolveBudget(ModuleConfig.ContextConfig config) {
        if (config.getTokenBudget() != null && config.getTokenBudget() > 0) {
            long chars = (long) config.getTokenBudget() * CHARS_PER_TOKEN;
            return (int) Math.min(chars, Integer.MAX_VALUE);
        }
        if (config.getMaxCharacters() != null && config.getMaxCharacters() > 0) {
            return config.getMaxCharacters();
        }
        return DEFAULT_BUDGET_CHARACTERS;
    }

    /**
     * 规则式要点摘录：从旧到新取每条消息的前若干字符，带角色前缀、去重、限长。
     *
     * <p>刻意不做语义摘要——首版不调用 LLM，保证零额外成本、零网络依赖、结果稳定可回归。
     */
    private String buildSummary(List<MessageEntity> older, int budget) {
        if (budget <= 0 || older.isEmpty()) {
            return null;
        }
        String suffix = "[共压缩 " + older.size() + " 条历史消息]";
        int contentBudget = budget - suffix.length() - 1;
        if (contentBudget <= 0) {
            return null;
        }

        Set<String> seen = new LinkedHashSet<>();
        int start = Math.max(0, older.size() - MAX_SUMMARIZED_MESSAGES);
        for (int index = start; index < older.size(); index++) {
            MessageEntity entity = older.get(index);
            String content = entity.getContent();
            if (content == null || content.isBlank()) {
                continue;
            }
            String excerpt = content.trim().replaceAll("\\s+", " ");
            if (excerpt.length() > PER_MESSAGE_EXCERPT) {
                excerpt = excerpt.substring(0, PER_MESSAGE_EXCERPT) + "…";
            }
            String roleLabel = "assistant".equalsIgnoreCase(entity.getRole()) ? "助手" : "用户";
            seen.add(roleLabel + ": " + excerpt);
        }

        StringBuilder builder = new StringBuilder();
        for (String line : seen) {
            String next = builder.isEmpty() ? line : " | " + line;
            if (builder.length() + next.length() > contentBudget) {
                break;
            }
            builder.append(next);
        }
        if (builder.isEmpty()) {
            return null;
        }
        return builder + " " + suffix;
    }

    private ContextCompactionResult buildResult(List<MessageEntity> messages, String strategy,
                                                boolean compacted, int compactedMessageCount,
                                                int summaryCharacterCount) {
        int estimatedCharacters = characters(messages);
        return ContextCompactionResult.builder()
                .messages(messages)
                .strategy(strategy)
                .compacted(compacted)
                .compactedMessageCount(compactedMessageCount)
                .summaryCharacterCount(summaryCharacterCount)
                .estimatedCharacters(estimatedCharacters)
                .estimatedTokens(estimatedCharacters / CHARS_PER_TOKEN)
                .build();
    }

    private int characters(List<MessageEntity> messages) {
        int total = 0;
        for (MessageEntity message : messages) {
            total += contentLength(message);
        }
        return total;
    }

    private int contentLength(MessageEntity message) {
        return message == null || message.getContent() == null ? 0 : message.getContent().length();
    }

}
