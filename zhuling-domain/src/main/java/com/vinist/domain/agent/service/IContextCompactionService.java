package com.vinist.domain.agent.service;

import com.vinist.domain.agent.model.context.ContextCompactionRequest;
import com.vinist.domain.agent.model.context.ContextCompactionResult;

/**
 * 上下文压缩服务契约（9-C）。
 *
 * <p>Domain 层定义、case 层实现，与 IWorkflowScheduler / WorkflowScheduler 同构。
 * 负责把「全量历史 + 可选声明」装配成本轮实际发给模型的消息列表。
 *
 * <p>核心约束：未声明 compaction 时必须与 9-C 之前的尾部截断行为完全一致，
 * 不写配置即走今天的行为。
 */
public interface IContextCompactionService {

    /**
     * 装配本轮上下文。
     *
     * @param request 全量历史与可选上下文配置
     * @return 压缩结果，调用方取 getMessages() 替换原 history
     */
    ContextCompactionResult compact(ContextCompactionRequest request);

}
