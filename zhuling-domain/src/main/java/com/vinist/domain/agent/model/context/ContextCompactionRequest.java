package com.vinist.domain.agent.model.context;

import com.vinist.domain.agent.model.ModuleConfig;
import com.vinist.domain.agent.model.entity.MessageEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 上下文压缩请求。
 *
 * <p>由 case 层在装配本轮上下文前构造，history 为「不含当前用户消息」的全量历史，
 * contextConfig 为 agent yml 中 module.context 的可选声明（可为 null）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextCompactionRequest {

    /** 全量历史消息（时间顺序，旧 → 新） */
    private List<MessageEntity> history;

    /** 上下文配置，未声明时为 null */
    private ModuleConfig.ContextConfig contextConfig;

}
