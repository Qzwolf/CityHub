# Shop Agent 对照评测报告草稿

- 生成时间（UTC）：2026-12-22T14:08:00.6507935Z
- 模式：Mock；案例版本：1.0.0；事实夹具：test-fixture-v1
- 汇总：共 12，自动通过 12，失败 0，跳过 0，阻塞 0，降级响应 3，待人工复核 12
- Token 未写入结果。人工判定默认 UNREVIEWED，不等于通过。

| 案例 | 基线适用 | 执行 | 自动判定 | 结果 | 耗时 ms | 人工判定 |
| --- | --- | --- | --- | --- | ---: | --- |
| normal-tea-restaurant | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| normal-rule-coupon | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| synonym-cheap-food | False | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| budget-boundary-at-limit | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| budget-boundary-below | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| multi-turn-second-store | False | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| no-results | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| tool-search-failed | False | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| agent-not-configured | False | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| timeout-degrades | False | EXECUTED | PASS | TIMEOUT | 0 | UNREVIEWED |
| invalid-empty-message | False | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |
| missing-login | True | EXECUTED | PASS | RESPONSE | 0 | UNREVIEWED |

## 失败与待处理
- 自动断言无失败；人工语义复核仍未完成。

## 口径
- Mock 结果只证明页面/评测器能按公共契约工作，不代表真实 LLM 或工具已通过。
- 实时运行仅记录本次观测；模型不稳定时需重复采样和人工复核。
