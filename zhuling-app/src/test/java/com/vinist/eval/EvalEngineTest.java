package com.vinist.eval;

import com.vinist.eval.EvalModels.EvalBaseline;
import com.vinist.eval.EvalModels.EvalExpectation;
import com.vinist.eval.EvalModels.EvalMetrics;
import com.vinist.eval.EvalModels.EvalReport;
import com.vinist.eval.EvalModels.EvalSuite;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 评测引擎自测：断言、基线退化、字段缺失等边界 */
class EvalEngineTest {

    private static final String SUITE = "suites/zhuling-regression.yml";
    private static final String BASELINE = "baselines/zhuling-regression.json";

    @Test
    void fullSuitePassesWithCurrentFixturesAndBaseline() {
        EvalReport report = EvalEngine.run(EvalEngine.loadSuite(SUITE), EvalEngine.loadBaseline(BASELINE));
        assertEquals("zhuling-regression", report.getSuite());
        assertEquals(3, report.getTotal());
        assertTrue(report.isAllPassed(), report.render());
    }

    @Test
    void replayExtractsMetricsFromV1Metadata() {
        EvalMetrics m = TraceReplay.toMetrics(TraceReplay.load("traces/workflow-parallel-join.json"));
        assertEquals("success", m.getStatus());
        assertEquals("COMPLETED", m.getExitReason());
        assertEquals("COMPLETED", m.getWorkflowExitReason());
        assertEquals(6, m.getStepCount());
        assertEquals(3, m.getTotalToolCalls());
        assertEquals(11300, m.getTotalTokens());
        assertEquals(18600L, m.getDurationMs());
        assertEquals(4, m.getNodeCount());
        assertTrue(m.getNodeTypes().contains("AGENT"));
        assertTrue(m.getNodeTypes().contains("CODE"));
        assertTrue(m.getToolNames().contains("execute_skill_script"));
        assertEquals(0, m.getFailedToolCount());
    }

    @Test
    void assertionDetectsStepOverflow() {
        EvalExpectation e = new EvalExpectation();
        e.setMaxStepCount(1);
        EvalMetrics m = TraceReplay.toMetrics(TraceReplay.load("traces/agent-music-query.json"));
        List<String> v = EvalEngine.check(e, m);
        assertEquals(1, v.size());
        assertTrue(v.get(0).contains("stepCount 超限"));
    }

    @Test
    void assertionDetectsRequiredAndForbiddenLists() {
        EvalExpectation e = new EvalExpectation();
        e.setRequiredToolNames(List.of("execute_skill_script", "never_called"));
        e.setForbiddenToolNames(List.of("execute_skill_script"));
        e.setRequiredOutputSubstrings(List.of("不存在的歌名"));
        EvalMetrics m = TraceReplay.toMetrics(TraceReplay.load("traces/agent-music-query.json"));
        List<String> v = EvalEngine.check(e, m);
        assertTrue(v.stream().anyMatch(s -> s.contains("requiredToolNames 缺失: never_called")));
        assertTrue(v.stream().anyMatch(s -> s.contains("forbiddenToolNames 命中禁止项")));
        assertTrue(v.stream().anyMatch(s -> s.contains("requiredOutputSubstrings 缺失")));
    }

    @Test
    void baselineDetectsTokenRegression() {
        EvalBaseline b = EvalEngine.loadBaseline(BASELINE);
        Map<String, Number> snap = new LinkedHashMap<>(b.getCases().get("agent-music-query"));
        snap.put("totalTokens", 100);
        b.getCases().put("agent-music-query", snap);
        EvalMetrics m = TraceReplay.toMetrics(TraceReplay.load("traces/agent-music-query.json"));
        List<String> v = EvalEngine.compare(b, "agent-music-query", m);
        assertTrue(v.stream().anyMatch(s -> s.contains("基线退化 totalTokens")), v.toString());
    }

    @Test
    void baselineToleratesImprovement() {
        EvalBaseline b = EvalEngine.loadBaseline(BASELINE);
        EvalMetrics improved = TraceReplay.toMetrics(TraceReplay.load("traces/agent-music-query.json"));
        improved.setStepCount(1);
        improved.setTotalTokens(1000);
        improved.setDurationMs(1000L);
        assertTrue(EvalEngine.compare(b, "agent-music-query", improved).isEmpty());
    }

    @Test
    void missingMetadataFieldsAreReportedNotCrashed() {
        EvalMetrics m = TraceReplay.toMetrics(new LinkedHashMap<>());
        assertNull(m.getExitReason());
        assertNull(m.getStepCount());
        assertFalse(EvalEngine.check(new EvalExpectation(), m).stream().findAny().isPresent());

        EvalBaseline b = EvalEngine.loadBaseline(BASELINE);
        List<String> v = EvalEngine.compare(b, "agent-music-query", m);
        assertTrue(v.stream().anyMatch(s -> s.contains("基线指标缺失")), v.toString());
    }

    @Test
    void workflowExitReasonFallsBackWhenReactSectionAbsent() {
        Map<String, Object> metadata = TraceReplay.load("traces/workflow-parallel-join.json");
        metadata.remove("react");
        EvalMetrics m = TraceReplay.toMetrics(metadata);
        assertEquals("COMPLETED", m.getExitReason());
        assertNull(m.getStepCount());
    }

    @Test
    void suiteWithoutBaselineStillRunsAssertions() {
        EvalSuite suite = EvalEngine.loadSuite(SUITE);
        EvalReport report = EvalEngine.run(suite, null);
        assertTrue(report.isAllPassed(), report.render());
    }
}
