package com.vinist.infrastructure.runtime.workflow.components;

import com.vinist.domain.agent.model.workflow.IWorkflowCodeNode;
import com.vinist.domain.agent.model.workflow.WorkflowState;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 示例代码组件：并行汇聚（Join）节点，读取两个并行 AGENT 分支写入黑板的
 * {@code queryA} / {@code queryB}，合并为最终回复。
 *
 * <p>Bean 名 musicParallelCombiner 即 YAML 中 component 引用名。
 * 演示"多个 Agent 同时查询 → 汇聚节点统一收口"的典型多 Agent 协作形态。</p>
 */
@Component("musicParallelCombiner")
public class MusicParallelCombiner implements IWorkflowCodeNode {

    @Override
    public Mono<Object> execute(WorkflowState state) {
        Object queryA = state.getNodeOutput("queryA");
        Object queryB = state.getNodeOutput("queryB");
        String combined = "【并行汇聚】歌手A结果：" + (queryA == null ? "无" : queryA)
                + "；歌手B结果：" + (queryB == null ? "无" : queryB);
        return Mono.just(combined);
    }

}
