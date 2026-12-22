# 问题记录与 A/B 复核项

以下是待协作确认项，不表示 A 或 B 已确认，也不表示已发生缺陷修复。

| 编号 | 观察或风险 | 建议责任方 | 当前处理 |
| --- | --- | --- | --- |
| C-OBS-01 | `/agent/shop/chat` 的 `ShopAgentResponse` 没有结构化 `vouchers` 字段；聊天优惠券答案只能显示回答文本和工具步骤，结构化券卡目前来自规则接口 `data.voucher` | B | 不修改公共 DTO、不从回答文本反解析或计算优惠；请 B 确认是否保持该契约 |
| C-OBS-02 | 评测夹具期望工具失败码 `SHOP_SEARCH_FAILED`、步骤状态 `success/failed/degraded/rejected` | A、B | 接口说明列出工具错误码并给出 fallback 示例；请确认真实编排输出与夹具一致 |
| C-OBS-03 | 非 2xx 响应可能来自 Spring `Result.errorMsg`、默认错误体或网关，字段不一定是 `ShopAgentResponse` | B | 客户端对 401/400/5xx 使用状态码归一化，并兼容 `errorMsg`/`message`；真实错误体待联调 |
| C-OBS-04 | `fixture-facts.json` 是 C 的受控测试夹具，不是数据库实时快照 | A | 请 A 用确定性测试数据确认 103茶餐厅、新白鹿、券分值及预算边界事实 |
| C-OBS-05 | 实时评测无法稳定注入模型超时与工具故障 | A、B、C | Mock 可重复验证；Live 对两条故障注入案例记 `SKIPPED`，不伪记为通过 |
| C-OBS-06 | 页面使用 `/shop/agent/`，因为 `/shop-agent/` 会被当前登录拦截器拦截，浏览器导航无法附带 `authorization` | B、C | 页面放现有 `/shop/**` 公开静态区域；若 B 更希望 `/shop-agent/`，需要评审跨边界安全配置 |
| C-OBS-07 | 真实 LLM、有效 token、浏览器视觉与截图尚未验证 | A、B、C | 交接中列为未完成；真实联调后更新验收报告 |

发现问题时保留原始输入、实际响应、工具步骤、环境和时间，再判定属于 A 的工具事实问题或 B 的编排/回答问题。C 不通过修改期望结果掩盖工具或 Agent 缺陷。
