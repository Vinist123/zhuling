package com.vinist.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vinist.domain.agent.model.MessageMetadataKeys;
import com.vinist.eval.EvalModels.EvalMetrics;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 轨迹回放：把落库的 assistant 消息 metadata（v1 schema）还原成可度量指标。
 *
 * <p>只读消费 MessageMetadataKeys，不修改采集侧契约。
 */
public final class TraceReplay {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String EVAL_ROOT = "eval/";
    private static final String EVAL_OUTPUT = "evalOutput";

    private TraceReplay() {
    }

    /** 从 classpath 加载轨迹 fixture（路径相对 eval/） */
    public static Map<String, Object> load(String fixturePath) {
        String resource = EVAL_ROOT + fixturePath;
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("轨迹 fixture 不存在: " + resource);
            }
            return JSON.readValue(in, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException("轨迹 fixture 解析失败: " + resource, e);
        }
    }

    /** metadata → 指标；字段缺失一律留 null，不抛异常 */
    public static EvalMetrics toMetrics(Map<String, Object> metadata) {
        EvalMetrics m = new EvalMetrics();
        if (metadata == null || metadata.isEmpty()) {
            return m;
        }

        Map<String, Object> react = asMap(metadata.get(MessageMetadataKeys.REACT));
        Map<String, Object> workflow = asMap(metadata.get(MessageMetadataKeys.WORKFLOW));
        Map<String, Object> usage = asMap(metadata.get(MessageMetadataKeys.USAGE));
        Map<String, Object> timing = asMap(metadata.get(MessageMetadataKeys.TIMING));
        Map<String, Object> reasoning = asMap(metadata.get(MessageMetadataKeys.REASONING));
        Map<String, Object> payload = asMap(metadata.get(MessageMetadataKeys.PAYLOAD));

        m.setStatus(asString(metadata.get(MessageMetadataKeys.STATUS)));
        m.setWorkflowExitReason(asString(workflow.get(MessageMetadataKeys.WORKFLOW_EXIT_REASON)));
        String reactExit = asString(react.get(MessageMetadataKeys.REACT_EXIT_REASON));
        m.setExitReason(reactExit != null ? reactExit : m.getWorkflowExitReason());
        m.setReasoningStatus(asString(reasoning.get(MessageMetadataKeys.REASONING_STATUS)));

        m.setStepCount(asInt(react.get(MessageMetadataKeys.REACT_STEP_COUNT)));
        m.setTotalToolCalls(asInt(react.get(MessageMetadataKeys.REACT_TOTAL_TOOL_CALLS)));
        m.setTotalTokens(asInt(usage.get(MessageMetadataKeys.USAGE_TOTAL_TOKENS)));
        m.setDurationMs(asLong(timing.get(MessageMetadataKeys.TIMING_DURATION_MS)));
        m.setContentLength(asInt(payload.get(MessageMetadataKeys.PAYLOAD_CONTENT_LENGTH)));
        m.setOutput(asString(metadata.get(EVAL_OUTPUT)));

        collectToolCalls(m, metadata.get(MessageMetadataKeys.TOOL_CALLS));
        collectWorkflowNodes(m, workflow.get(MessageMetadataKeys.WORKFLOW_NODES),
                workflow.get(MessageMetadataKeys.WORKFLOW_NODE_COUNT));
        return m;
    }

    private static void collectToolCalls(EvalMetrics m, Object raw) {
        List<Map<String, Object>> calls = asMapList(raw);
        LinkedHashSet<String> names = new LinkedHashSet<>();
        int failed = 0;
        for (Map<String, Object> call : calls) {
            String name = asString(call.get(MessageMetadataKeys.TOOL_NAME));
            if (name != null) {
                names.add(name);
            }
            Object success = call.get(MessageMetadataKeys.TOOL_SUCCESS);
            if (Boolean.FALSE.equals(success) || "false".equalsIgnoreCase(asString(success))) {
                failed++;
            }
        }
        m.setToolNames(new ArrayList<>(names));
        m.setFailedToolCount(failed);
    }

    private static void collectWorkflowNodes(EvalMetrics m, Object rawNodes, Object rawNodeCount) {
        List<Map<String, Object>> nodes = asMapList(rawNodes);
        if (!nodes.isEmpty()) {
            LinkedHashSet<String> types = new LinkedHashSet<>();
            int failures = 0;
            for (Map<String, Object> node : nodes) {
                String type = asString(node.get(MessageMetadataKeys.WORKFLOW_NODE_TYPE));
                if (type != null) {
                    types.add(type);
                }
                Object success = node.get(MessageMetadataKeys.WORKFLOW_NODE_SUCCESS);
                if (Boolean.FALSE.equals(success) || "false".equalsIgnoreCase(asString(success))) {
                    failures++;
                }
            }
            m.setNodeTypes(new ArrayList<>(types));
            m.setNodeFailureCount(failures);
        } else {
            m.setNodeFailureCount(0);
        }
        Integer count = asInt(rawNodeCount);
        m.setNodeCount(count != null ? count : (nodes.isEmpty() ? null : nodes.size()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?>) {
            return (Map<String, Object>) value;
        }
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!(value instanceof List<?>)) {
            return result;
        }
        for (Object item : (List<?>) value) {
            if (item instanceof Map<?, ?>) {
                result.add((Map<String, Object>) item);
            }
        }
        return result;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer asInt(Object value) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String && !((String) value).isBlank()) {
            try {
                return Integer.valueOf(((String) value).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Long asLong(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        Integer i = asInt(value);
        return i == null ? null : i.longValue();
    }
}
