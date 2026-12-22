# 评测数据格式

## 文件

- `cases.json`：C 层固定输入、预期公共字段、人工复核问题。
- `fixture-facts.json`：公开测试夹具的事实版本与来源声明。
- 页面 mock 响应：`src/main/resources/static/shop/agent/fixtures.json`。
- 评测入口：`scripts/shop-agent/eval.ps1`。
- 运行结果：`evaluation/results/<Mode>-<UTC时间>/`，包括 `results.json`、`results.csv`、`report.md`。

`fixture-facts.json` 是 C 层受控测试事实，不是数据库快照或线上事实来源。A 应复核门店与券事实是否能由工具稳定产生，B 应复核错误码和工具步骤状态。

## 案例结构

每个案例包含：

| 字段 | 含义 |
| --- | --- |
| `id`、`category` | 稳定标识与场景类别 |
| `endpoint` | `chat` 或 `rule` |
| `baselineApplicable` | 该输入是否属于规则型基线声称支持的句式 |
| `messages` | 单轮一个字符串；多轮按顺序保存多个字符串并共用会话 |
| `fixtureResult` | 可选的确定性 mock 场景 |
| `auth` | 可选；`none` 只用于验证缺少登录态返回 401 |
| `expected` | 自动断言的结构化事实，不包含固定自然语言答案 |
| `manualReview` | 需人工判断的语义问题 |

## 自动断言

评测器检查：

- HTTP 状态和响应是否为公共 JSON 对象；
- `answer`、`recommendations`、`steps`、`degraded`、`errorCode` 的基本类型；
- 关键词、预算边界、期望门店名及 `avgPrice` 整数元上限；
- 规则接口的 `shop`、`voucher`，以及 `payValue`、`actualValue`、`saving` 的 Java 返回分值；
- `steps` 中指定的 `tool/status`；
- 多轮会话标识保持；
- 预期超时时结果为 `TIMEOUT` 且没有结构化门店；
- 401、非法请求、降级和工具失败不会带出门店结果。

测试不按供应商 SDK、数据库实体或内部类断言，也不要求回答文本逐字匹配。结构化字段通过不代表自然语言完全没有幻觉，因此主观事实和推荐合理性保留人工复核。

## 判定口径

- `autoStatus`：`PASS`、`FAIL`、`SKIPPED` 或 `BLOCKED`。
- `manualVerdict`：默认 `UNREVIEWED`；可用 `-ManualVerdictsPath` 传入人工结果，只接受 `PASS`、`FAIL`、`UNREVIEWED`。
- `EXECUTED`：实际执行了调用或 mock。
- `SKIPPED`：实时模式无法稳定注入该故障。
- `BLOCKED`：缺少运行前置条件，例如 token。
- `FAIL`：已执行，但至少一个自动事实或结构断言失败。

失败案例必须保留在报告中；修复前后差异通过重新运行后保留不同报告或人工记录对比。一次模型成功不能替代重复运行和人工复核。

## 人工判定文件

格式如下，未列出的案例仍为 `UNREVIEWED`：

```json
{
  "verdicts": {
    "normal-tea-restaurant": "PASS",
    "synonym-cheap-food": "FAIL"
  }
}
```

不要把人工判定写成系统自动通过；真实证据和复核人应在 Sprint 记录中补充。
