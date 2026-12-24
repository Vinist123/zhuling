package com.vinist.domain.agent.model.workflow;

/**
 * Workflow 节点类型。
 *
 * <p>Phase 8 落地 AGENT / CODE / CONDITION / TOOL 四类：
 * TOOL 节点直接调用已注册工具（按 agent-id 确定工具作用域 + tool-name 指定工具），
 * 是脱离 LLM 决策的确定性工具调用步骤。</p>
 */
public enum WorkflowNodeType {

    /** 引用已注册 Agent 的节点，由 Agent 以独立对话轮次执行 */
    AGENT,

    /** 显式注册的 Java 代码组件节点 */
    CODE,

    /** 显式注册的工具节点：按 agent-id 作用域 + tool-name 直接调用已注册工具 */
    TOOL,

    /** 条件路由节点，由注册的 Java 条件组件决定下一跳 */
    CONDITION

}
