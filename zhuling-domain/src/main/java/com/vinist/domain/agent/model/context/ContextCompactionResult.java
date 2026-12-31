package com.vinist.domain.agent.model.context;

import com.vinist.domain.agent.model.entity.MessageEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 上下文压缩结果。
 *
 * <p>messages 为实际发给模型的历史列表（可能含一条摘要消息），调用方直接用它替换原 history，
 * 无需感知内部策略。其余字段用于观测与后续评测，不改变任何落库 schema。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextCompactionResult {

    /** 生效策略：legacy / layered */
    public static final String STRATEGY_LEGACY = "legacy";
    public static final String STRATEGY_LAYERED = "layered";

    /** 实际发给模型的历史消息 */
    private List<MessageEntity> messages;

    /** 生效策略名 */
    private String strategy;

    /** 是否生成了摘要（legacy 恒为 false） */
    private boolean compacted;

    /** 被摘要替换或裁剪掉的原始消息条数 */
    private int compactedMessageCount;

    /** 摘要文本字符数，未压缩时为 0 */
    private int summaryCharacterCount;

    /** 结果列表总字符数 */
    private int estimatedCharacters;

    /** 粗略 token 估算（字符数 / 4），仅用于观测，不作为精确计量 */
    private int estimatedTokens;

}
