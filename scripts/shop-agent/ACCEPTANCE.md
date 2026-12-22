# C 层验收报告草稿

## 本次分支说明

文档最初指定的 `6619a11` 是最早规则基线；实际查阅 `Qzwolf/CityHub` 后，`upstream/feat/shop-agent` 的 `f871243` 已合并 A 工具、B Agent seam、规则接口和 fallback，并包含 `6619a11` 历史。本分支 `feature/shop-agent-c-ui` 从 `f871243` 创建，只添加 C 的文件。没有把 C 工作混入订单可靠性分支。

## 已验证的离线结果

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 页面状态、API 适配器、渲染与 XSS | `node --test scripts\shop-agent\tests\core.test.js scripts\shop-agent\tests\api.test.js scripts\shop-agent\tests\render.test.js` | 16 条通过 |
| 评测器和报告回归 | `pwsh -File scripts\shop-agent\tests\eval.tests.ps1` | 32 条断言通过 |
| Mock 对照评测 | `pwsh -File scripts\shop-agent\eval.ps1 -Mode Mock` | 12 个案例自动断言通过，人工判定 12 条 `UNREVIEWED` |
| Agent 公共 seam 回归与打包 | `mvn "-Dtest=ShopAgentChatControllerTest,ShopAgentControllerTest,NotConfiguredShopAgentEngineTest" test package` | 8 条 Agent 测试通过，JAR 构建成功 |
| 静态资源进入产物 | `jar tf target\hm-dianping-0.0.1-SNAPSHOT.jar` | 页面、CSS、core/api/render/app、fixtures、浏览器测试页均在 JAR 中 |

代表性 Mock 证据位于 `evidence/mock-report/`。它证明页面状态逻辑与评测器可重复运行，**不证明真实 LLM 的回答质量**。

## 尚未验证

- 当前交接运行环境中 Docker Desktop 未运行，因此没有在该轮重新启动 MySQL、Redis、RocketMQ 并实测 Spring 页面 HTTP；页面已确认进入可执行 JAR。
- 没有真实登录 token，没有调用真实 LLM，也没有配置 `cityhub.shop-agent.engine=llm`。
- 没有采集浏览器截图；不能把 Mock 页面说成真实模型结果。
- 实时工具故障、真实超时、真实多轮上下文尚未运行，评测器中这些条件保持 `SKIPPED` 或待联调。
- A 尚未确认夹具事实和步骤状态；B 尚未确认错误体、工具失败码和聊天响应无结构化券字段的界面表现。

## 验收标准对照

| 标准 | 离线状态 | 实时状态 |
| --- | --- | --- |
| 门店推荐与优惠券查询可演示 | Mock 成功/规则券场景与浏览器测试 | 待 A/B 和应用运行 |
| 回答、门店/券、错误和依据可见 | Node 渲染与状态测试已覆盖 | 待浏览器目视确认 |
| 规则基线与 LLM 可比较 | 案例、runner、报告格式和 Mock 已覆盖 | 待真实 token 与 LLM |
| 报告含成功、失败、降级和未覆盖 | Mock 全量、故障夹具和回归测试已覆盖 | 实时观测待运行 |
| 新增代码可在现有环境运行 | Node、PowerShell 7 与 Maven 打包已验证 | Docker HTTP 待环境恢复 |

## 已知限制

- 聊天接口当前只返回 `ShopSummary` 推荐；结构化优惠券卡只用于规则接口。C 不自行发明字段或从自然语言计算金额。
- 自动断言验证结构和关键事实，不替代人工判断回答是否自然、准确和无误导。
- Mock 耗时不是模型响应时间；实时报告才记录实际 HTTP 耗时。
- 页面只把 token 放内存，刷新页面后需要重新填写，这是有意避免持久化凭据。
- 评测器不会自动修复 A 的工具或 B 的 Agent；每个失败保留给对应责任人复核。

## 交接提交

截至文档添加前，C 的切片提交为：

```text
d672f77 test(shop-agent): define evaluation cases and UI fixtures
18bfeca feat(shop-agent-ui): add mockable chat page shell
5387bf4 feat(shop-agent-ui): connect authenticated agent APIs
23a696a feat(shop-agent-ui): render recommendations and tool evidence
650ae60 feat(shop-agent-eval): run baseline and LLM evaluations
a540ba3 test(shop-agent-eval): verify evaluator with deterministic fixtures
```

文档与证据作为后续独立提交。最终推送前以 `git log --oneline upstream/feat/shop-agent..HEAD` 为准。
