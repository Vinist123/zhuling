package com.vinist.eval;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评测层数据模型（v1）。
 *
 * <p>suite / baseline 由 Jackson 直接反序列化，字段名走 KEBAB_CASE，
 * 与项目里 AgentConfigServiceImpl 的装配风格保持一致。
 */
public final class EvalModels {

    private EvalModels() {
    }

    /** 评测集声明 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalSuite {
        private Integer schemaVersion;
        private String suite;
        private String description;
        private List<EvalCase> cases = new ArrayList<>();
    }

    /** 单个用例 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalCase {
        private String id;
        private String description;
        private String fixture;
        private EvalExpectation expect;
    }

    /** 硬断言，全部可选 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalExpectation {
        private String status;
        private String exitReason;
        private String workflowExitReason;
        private String reasoningStatus;
        private Integer maxStepCount;
        private Integer maxTotalToolCalls;
        private Integer maxTotalTokens;
        private Integer maxDurationMs;
        private Integer maxNodeCount;
        private List<String> requiredToolNames;
        private List<String> forbiddenToolNames;
        private List<String> requiredNodeTypes;
        private List<String> requiredOutputSubstrings;
        private Boolean noFailedTools;
    }

    /** 从一条落库轨迹还原出的可度量指标 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalMetrics {
        private String status;
        private String exitReason;
        private String workflowExitReason;
        private String reasoningStatus;
        private Integer stepCount;
        private Integer totalToolCalls;
        private Integer totalTokens;
        private Long durationMs;
        private Integer nodeCount;
        private Integer contentLength;
        private Integer failedToolCount;
        private Integer nodeFailureCount;
        private String output;
        private List<String> toolNames = new ArrayList<>();
        private List<String> nodeTypes = new ArrayList<>();
    }

    /** 单个用例的执行结果 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalResult {
        private String caseId;
        private boolean passed;
        private EvalMetrics metrics;
        private List<String> violations = new ArrayList<>();
    }

    /** 一次评测运行的汇总 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalReport {
        private String suite;
        private int total;
        private int passed;
        private List<EvalResult> results = new ArrayList<>();

        public boolean isAllPassed() {
            return passed == total;
        }

        public String render() {
            StringBuilder sb = new StringBuilder();
            sb.append("Eval suite=").append(suite)
                    .append(" | passed=").append(passed).append('/').append(total);
            for (EvalResult r : results) {
                sb.append(System.lineSeparator())
                        .append(r.isPassed() ? "  PASS " : "  FAIL ")
                        .append(r.getCaseId());
                EvalMetrics m = r.getMetrics();
                if (m != null) {
                    sb.append(" [exit=").append(m.getExitReason())
                            .append(", steps=").append(m.getStepCount())
                            .append(", tools=").append(m.getTotalToolCalls())
                            .append(", tokens=").append(m.getTotalTokens())
                            .append(", ms=").append(m.getDurationMs()).append(']');
                }
                for (String v : r.getViolations()) {
                    sb.append(System.lineSeparator()).append("       - ").append(v);
                }
            }
            return sb.toString();
        }
    }

    /** 回归基线 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvalBaseline {
        private Integer schemaVersion;
        private String suite;
        private Tolerance tolerance;
        private Map<String, Map<String, Number>> cases = new LinkedHashMap<>();
    }

    /** 容差：整数型用绝对值，成本型用比例 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Tolerance {
        private Integer stepCount;
        private Integer totalToolCalls;
        private Integer nodeCount;
        private Integer failedToolCount;
        private Double totalTokensRatio;
        private Double durationMsRatio;
    }
}
