package com.vinist.infrastructure.runtime.workflow.components;

import com.vinist.domain.agent.model.workflow.IWorkflowCodeNode;
import com.vinist.domain.agent.model.workflow.WorkflowState;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 示例代码组件：并行工作流的入口分发节点（纯透传，仅用于将流程扇出到多个并行分支）。
 *
 * <p>Bean 名 musicDispatch 即 YAML 中 component 引用名。返回值以 output-key 写入黑板
 * （本组件不产出业务内容，是否配置 output-key 可选）。</p>
 */
@Component("musicDispatch")
public class MusicDispatch implements IWorkflowCodeNode {

    @Override
    public Mono<Object> execute(WorkflowState state) {
        return Mono.just("dispatched");
    }

}
