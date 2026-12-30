package com.vinist.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.vinist.eval.EvalModels.EvalBaseline;
import com.vinist.eval.EvalModels.EvalCase;
import com.vinist.eval.EvalModels.EvalExpectation;
import com.vinist.eval.EvalModels.EvalMetrics;
import com.vinist.eval.EvalModels.EvalReport;
import com.vinist.eval.EvalModels.EvalResult;
import com.vinist.eval.EvalModels.EvalSuite;
import com.vinist.eval.EvalModels.Tolerance;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 评测引擎：加载评测集与回归基线 → 回放轨迹 → 硬断言 + 基线退化检测。
 *
 * <p>纯离线，不依赖 Spring 上下文、数据库或 LLM。
 */
public final class EvalEngine {

    private static final String EVAL_ROOT = "eval/";
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .setPropertyNamingStrategy(PropertyNamingStrategies.KEBAB_CASE);
    private static final ObjectMapper JSON = new ObjectMapper();

    private EvalEngine() {
    }

    public static EvalSuite loadSuite(String path) {
        try (InputStream in = open(path)) {
            return YAML.readValue(in, EvalSuite.class);
        } catch (IOException e) {
            throw new IllegalStateException("评测集解析失败: " + path, e);
        }
    }

    public static EvalBaseline loadBaseline(String path) {
        try (InputStream in = open(path)) {
            return JSON.readValue(in, EvalBaseline.class);
        } catch (IOException e) {
            throw new IllegalStateException("回归基线解析失败: " + path, e);
        }
    }

    /** 跑完整评测集 */
    public static EvalReport run(EvalSuite suite, EvalBaseline baseline) {
        EvalReport report = new EvalReport();
        report.setSuite(suite.getSuite());
        List<EvalCase> cases = suite.getCases() == null ? new ArrayList<>() : suite.getCases();
        report.setTotal(cases.size());
        int passed = 0;
        for (EvalCase c : cases) {
            EvalResult r = runCase(c, baseline);
            report.getResults().add(r);
            if (r.isPassed()) {
                passed++;
            }
        }
        report.setPassed(passed);
        return report;
    }

    public static EvalResult runCase(EvalCase c, EvalBaseline baseline) {
        EvalResult result = new EvalResult();
        result.setCaseId(c.getId());
        Map<String, Object> metadata = TraceReplay.load(c.getFixture());
        EvalMetrics metrics = TraceReplay.toMetrics(metadata);
        result.setMetrics(metrics);
        List<String> violations = new ArrayList<>();
        if (c.getExpect() != null) {
            violations.addAll(check(c.getExpect(), metrics));
        }
        violations.addAll(compare(baseline, c.getId(), metrics));
        result.setViolations(violations);
        result.setPassed(violations.isEmpty());
        return result;
    }

    /** 硬断言 */
    public static List<String> check(EvalExpectation e, EvalMetrics m) {
        List<String> v = new ArrayList<>();
        equalsCheck(v, "status", e.getStatus(), m.getStatus());
        equalsCheck(v, "exitReason", e.getExitReason(), m.getExitReason());
        equalsCheck(v, "workflowExitReason", e.getWorkflowExitReason(), m.getWorkflowExitReason());
        equalsCheck(v, "reasoningStatus", e.getReasoningStatus(), m.getReasoningStatus());

        maxCheck(v, "stepCount", e.getMaxStepCount(), m.getStepCount());
        maxCheck(v, "totalToolCalls", e.getMaxTotalToolCalls(), m.getTotalToolCalls());
        maxCheck(v, "totalTokens", e.getMaxTotalTokens(), m.getTotalTokens());
        maxCheck(v, "durationMs", e.getMaxDurationMs(), m.getDurationMs() == null ? null : m.getDurationMs().intValue());
        maxCheck(v, "nodeCount", e.getMaxNodeCount(), m.getNodeCount());

        requireAll(v, "requiredToolNames", e.getRequiredToolNames(), m.getToolNames());
        requireNone(v, "forbiddenToolNames", e.getForbiddenToolNames(), m.getToolNames());
        requireAll(v, "requiredNodeTypes", e.getRequiredNodeTypes(), m.getNodeTypes());
        if (e.getRequiredOutputSubstrings() != null) {
            String output = m.getOutput() == null ? "" : m.getOutput();
            for (String sub : e.getRequiredOutputSubstrings()) {
                if (!output.contains(sub)) {
                    v.add("requiredOutputSubstrings 缺失: " + sub);
                }
            }
        }
        if (Boolean.TRUE.equals(e.getNoFailedTools())) {
            int failed = nz(m.getFailedToolCount()) + nz(m.getNodeFailureCount());
            if (failed > 0) {
                v.add("noFailedTools 违反: 失败工具/节点数=" + failed);
            }
        }
        return v;
    }

    /** 基线退化检测：只允许变好，变差超出容差即拦截 */
    public static List<String> compare(EvalBaseline baseline, String caseId, EvalMetrics m) {
        List<String> v = new ArrayList<>();
        if (baseline == null || baseline.getCases() == null) {
            return v;
        }
        Map<String, Number> snapshot = baseline.getCases().get(caseId);
        if (snapshot == null) {
            return v;
        }
        Tolerance t = baseline.getTolerance() == null ? new Tolerance() : baseline.getTolerance();
        absolute(v, snapshot, "stepCount", m.getStepCount(), t.getStepCount());
        absolute(v, snapshot, "totalToolCalls", m.getTotalToolCalls(), t.getTotalToolCalls());
        absolute(v, snapshot, "nodeCount", m.getNodeCount(), t.getNodeCount());
        absolute(v, snapshot, "failedToolCount", m.getFailedToolCount(), t.getFailedToolCount());
        ratio(v, snapshot, "totalTokens", m.getTotalTokens(), t.getTotalTokensRatio());
        ratio(v, snapshot, "durationMs", m.getDurationMs(), t.getDurationMsRatio());
        return v;
    }

    private static void absolute(List<String> v, Map<String, Number> snap,
                                 String key, Number actual, Integer tolerance) {
        Number base = snap.get(key);
        if (base == null) {
            return;
        }
        if (actual == null) {
            v.add("基线指标缺失（采集侧字段可能丢失）: " + key);
            return;
        }
        long limit = base.longValue() + (tolerance == null ? 0 : tolerance);
        if (actual.longValue() > limit) {
            v.add("基线退化 " + key + ": actual=" + actual + ", baseline=" + base
                    + ", limit=" + limit);
        }
    }

    private static void ratio(List<String> v, Map<String, Number> snap,
                              String key, Number actual, Double ratio) {
        Number base = snap.get(key);
        if (base == null) {
            return;
        }
        if (actual == null) {
            v.add("基线指标缺失（采集侧字段可能丢失）: " + key);
            return;
        }
        double allowance = ratio == null ? 0d : ratio;
        double limit = base.doubleValue() * (1 + allowance);
        if (actual.doubleValue() > limit) {
            v.add("基线退化 " + key + ": actual=" + actual + ", baseline=" + base
                    + ", limit=" + limit);
        }
    }

    private static void equalsCheck(List<String> v, String key, String expected, String actual) {
        if (expected != null && !expected.equals(actual)) {
            v.add(key + " 不符: expected=" + expected + ", actual=" + actual);
        }
    }

    private static void maxCheck(List<String> v, String key, Integer max, Integer actual) {
        if (max != null && actual != null && actual > max) {
            v.add(key + " 超限: actual=" + actual + ", max=" + max);
        }
    }

    private static void requireAll(List<String> v, String key, List<String> required, List<String> actual) {
        if (required == null) {
            return;
        }
        List<String> present = actual == null ? new ArrayList<>() : actual;
        for (String item : required) {
            if (!present.contains(item)) {
                v.add(key + " 缺失: " + item);
            }
        }
    }

    private static void requireNone(List<String> v, String key, List<String> forbidden, List<String> actual) {
        if (forbidden == null || actual == null) {
            return;
        }
        for (String item : forbidden) {
            if (actual.contains(item)) {
                v.add(key + " 命中禁止项: " + item);
            }
        }
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static InputStream open(String path) {
        String resource = EVAL_ROOT + path;
        InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IllegalStateException("评测资源不存在: " + resource);
        }
        return in;
    }
}
