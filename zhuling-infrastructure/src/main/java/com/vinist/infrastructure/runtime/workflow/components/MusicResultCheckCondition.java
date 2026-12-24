package com.vinist.infrastructure.runtime.workflow.components;

import com.vinist.domain.agent.model.workflow.IWorkflowCondition;
import com.vinist.domain.agent.model.workflow.WorkflowState;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 示例条件组件：检查上游 Agent 查询结果是否有效。
 *
 * <p>路由约定：queryResult 非空且不含"查无结果"类措辞 → has-result，否则 no-result。
 * Bean 名 musicResultCheckCondition 即 YAML 中 component 引用名。</p>
 *
 * <p>说明：关键词匹配天然脆弱（模型道歉话术多变，如"未找到/没有找到/还没有收录"），
 * 因此同时识别模型原样回显工具 JSON 的 {@code "songs":[]} 模式。
 * 生产场景的稳妥做法是让上游以结构化数据（而非自然语言）交付信号。</p>
 */
@Component("musicResultCheckCondition")
public class MusicResultCheckCondition implements IWorkflowCondition {

    private static final List<String> NO_RESULT_KEYWORDS = List.of(
            "未找到", "没有找到", "没有查询到", "查询不到", "找不到",
            "暂无", "未收录", "还没有收录", "没有收录", "不存在");

    @Override
    public String route(WorkflowState state) {
        Object queryResult = state.getNodeOutput("queryResult");
        if (queryResult == null) {
            return "no-result";
        }
        String text = queryResult.toString().trim();
        if (text.isEmpty()) {
            return "no-result";
        }
        // 模型可能原样回显工具输出 JSON：{"artist": "...", "songs": []}
        if (text.contains("\"songs\":[]") || text.contains("\"songs\": []")) {
            return "no-result";
        }
        for (String keyword : NO_RESULT_KEYWORDS) {
            if (text.contains(keyword)) {
                return "no-result";
            }
        }
        return "has-result";
    }

}
