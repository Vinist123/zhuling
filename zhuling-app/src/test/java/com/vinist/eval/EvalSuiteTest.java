package com.vinist.eval;

import com.vinist.eval.EvalModels.EvalBaseline;
import com.vinist.eval.EvalModels.EvalReport;
import com.vinist.eval.EvalModels.EvalSuite;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * 回归评测套件入口：逐 case 生成动态测试，CI 里由 Eval &amp; Regression job 单独执行。
 */
class EvalSuiteTest {

    private static final String SUITE_PATH = "suites/zhuling-regression.yml";
    private static final String BASELINE_PATH = "baselines/zhuling-regression.json";

    @TestFactory
    Stream<DynamicTest> regressionSuite() {
        EvalSuite suite = EvalEngine.loadSuite(SUITE_PATH);
        EvalBaseline baseline = EvalEngine.loadBaseline(BASELINE_PATH);
        assertFalse(suite.getCases() == null || suite.getCases().isEmpty(), "评测集不能为空");

        EvalReport report = EvalEngine.run(suite, baseline);
        System.out.println(report.render());

        return suite.getCases().stream().map(c -> dynamicTest(c.getId(), () -> {
            var result = report.getResults().stream()
                    .filter(r -> r.getCaseId().equals(c.getId()))
                    .findFirst().orElseThrow();
            assertTrue(result.isPassed(),
                    c.getId() + " 评测失败:" + System.lineSeparator() + "  "
                            + String.join(System.lineSeparator() + "  ", result.getViolations()));
        }));
    }
}
