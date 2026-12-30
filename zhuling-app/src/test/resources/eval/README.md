# 评测集格式规范（v1）

评测层采用**离线轨迹回放**：以 `MessageMetadataCollectorImpl` 落库的 assistant 消息 metadata（`schemaVersion=v1`）为数据源，还原成可度量指标，再跑断言与回归基线。CI 无密钥、无网络、无数据库，因此不调用真实 LLM；在线采集（真跑 Agent 产出轨迹）为后续演进项，格式已预留。

## 目录约定

```
eval/
├── suites/      评测集 yml（声明 case + 断言）
├── traces/      轨迹 fixture（符合 v1 metadata schema 的 JSON）
├── baselines/   回归基线（指标快照 + 容差）
└── README.md    本文件
```

fixture 为**符合落库 schema 的构造样本**，用于验证「轨迹 → 指标 → 断言/基线」这条链路可用、以及防止采集侧字段被无声改坏；后续接入真实会话时，用导出工具从消息表生成即可，格式不变。

## 评测集（suite）

```yaml
schema-version: 1
suite: zhuling-regression
description: 说明
cases:
  - id: agent-music-query        # 唯一，对应 baselines 里的 key
    description: 用例说明
    fixture: traces/agent-music-query.json   # 相对 eval/ 的路径
    expect:                      # 全部可选，不写即不断言
      ...
```

### expect 可用断言

| 字段 | 含义 |
|---|---|
| `status` | metadata.status（success / error） |
| `exit-reason` | react.exitReason，无 react 段时回退 workflow.exitReason |
| `workflow-exit-reason` | workflow.exitReason |
| `reasoning-status` | reasoning.status（stable / unstable / unsupported） |
| `max-step-count` | react.stepCount 上限 |
| `max-total-tool-calls` | react.totalToolCalls 上限 |
| `max-total-tokens` | usage.totalTokens 上限 |
| `max-duration-ms` | timing.durationMs 上限 |
| `max-node-count` | workflow.nodeCount 上限 |
| `required-tool-names` | toolCalls[].toolName 必须全部出现 |
| `forbidden-tool-names` | toolCalls[].toolName 禁止出现 |
| `required-node-types` | workflow.nodes[].nodeType 必须全部出现 |
| `required-output-substrings` | `evalOutput` 必须包含的子串 |
| `no-failed-tools` | true 时要求无失败工具调用 |

> `evalOutput` 是 fixture 顶层的**回放补充字段**：落库 metadata 的 `payload` 只有 `contentLength`，不含正文，回放时正文来自消息表，fixture 用该字段承载。除它之外，fixture 字段一律对应 `MessageMetadataKeys` 常量。

## 回归基线（baseline）

```json
{
  "schemaVersion": 1,
  "suite": "zhuling-regression",
  "tolerance": {
    "stepCount": 1,
    "totalToolCalls": 1,
    "nodeCount": 0,
    "totalTokensRatio": 0.25,
    "durationMsRatio": 0.50
  },
  "cases": {
    "agent-music-query": {
      "stepCount": 2, "totalToolCalls": 1, "totalTokens": 3120,
      "durationMs": 4300, "failedToolCount": 0
    }
  }
}
```

- 整数型指标（`stepCount` / `totalToolCalls` / `nodeCount` / `failedToolCount`）按**绝对容差**，超出 `baseline + tolerance` 判为退化
- 浮点/成本型指标（`totalTokens` / `durationMs`）按**比例容差**，`actual <= baseline * (1 + ratio)`
- 基线里没有的指标、或轨迹里为 null 的指标，跳过对比
- 基线只允许"更差"被拦下，变好不报错（不强制刷新基线）

## 指标（EvalMetrics）

`status`、`exitReason`、`workflowExitReason`、`stepCount`、`totalToolCalls`、`toolNames`、`failedToolCount`、`totalTokens`、`durationMs`、`nodeCount`、`nodeTypes`、`nodeFailureCount`、`contentLength`、`reasoningStatus`、`output`。

## 怎么跑

```bash
JAVA_HOME=<JDK21> mvn -pl zhuling-app -am test -Dtest=EvalSuiteTest -Dsurefire.failIfNoSpecifiedTests=false
```

CI 里对应 `Eval & Regression` job，与 `Build & Test (JDK 21)` 共同构成分支保护的 status checks。

## 加一个新用例

1. `traces/` 放一份符合 v1 schema 的轨迹 JSON
2. `suites/*.yml` 加一个 case，写 expect
3. 跑一次，按报告里的实测指标把该 case 的快照补进 `baselines/*.json`
