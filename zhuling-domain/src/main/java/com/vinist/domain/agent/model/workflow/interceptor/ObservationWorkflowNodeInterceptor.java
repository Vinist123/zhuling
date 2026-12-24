package com.vinist.domain.agent.model.workflow.interceptor;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Workflow 节点观测拦截器。
 *
 * <p>在 {@code beforeNode}/{@code afterNode} 记录节点进入与完成日志（含耗时），
 * 无副作用、不修改结果，仅观测。可在 {@code afterNode} 中扩展结构化指标采集。</p>
 */
@Slf4j
public class ObservationWorkflowNodeInterceptor implements IWorkflowNodeInterceptor {

    @Override
    public Mono<Void> beforeNode(WorkflowNodeContext context) {
        if (context == null) {
            return Mono.empty();
        }
        log.debug("Workflow 节点进入: workflow={}, index={}, node={}, type={}",
                context.getWorkflowId(), context.getIndex(), context.getNodeId(), context.getNodeType());
        return Mono.empty();
    }

    @Override
    public Mono<Void> afterNode(WorkflowNodeContext context, WorkflowNodeOutcome outcome) {
        if (context == null || outcome == null) {
            return Mono.empty();
        }
        log.debug("Workflow 节点完成: workflow={}, index={}, node={}, type={}, routedTo={}",
                context.getWorkflowId(), context.getIndex(), context.getNodeId(),
                context.getNodeType(), outcome.getRoutedToNodeId());
        return Mono.empty();
    }

}
