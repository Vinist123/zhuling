package com.vinist.infrastructure.runtime.workflow.components;

import com.vinist.domain.agent.model.workflow.IWorkflowCodeNode;
import com.vinist.domain.agent.model.workflow.WorkflowState;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * 示例代码组件：查询无结果时的兜底回复。
 *
 * <p>返回值以 output-key 写入黑板；Bean 名 musicFallbackReplier
 * 即 YAML 中 component 引用名。</p>
 */
@Component("musicFallbackReplier")
public class MusicFallbackReplier implements IWorkflowCodeNode {

    @Override
    public Mono<Object> execute(WorkflowState state) {
        return Mono.just("抱歉，未能查询到该歌手的歌曲信息，请稍后再试或换个歌手试试～");
    }

}
