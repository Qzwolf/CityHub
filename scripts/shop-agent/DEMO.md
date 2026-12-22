# Shop Agent C 层演示脚本

## 演示前检查

1. 启动 CityHub 依赖并运行最新 JAR；不需要真实 LLM 即可演示 mock 和 fallback。
2. 用浏览器打开 `http://127.0.0.1:8081/shop/agent/index.html?mock=success`。
3. 页面右上角必须显示“演示数据 · mock”。

## 离线演示流程

1. **成功推荐**：发送“找茶餐厅，人均100元，有券吗？”，展示回答、两张门店卡片、评分和工具步骤。
2. **规则型优惠券**：演示场景选“规则型优惠券”，调用方式变为 `/agent/shop`，展示支付 47.50 元、抵扣 50.00 元、优惠 2.50 元；说明金额由 Java 返回，页面只格式化分值。
3. **无结果**：选“无结果”，展示明确的空结果和空门店面板。
4. **降级**：选“模型未配置”，展示 `AGENT_NOT_CONFIGURED` 警告、`degraded` 状态和工具步骤，不显示推荐门店。
5. **工具失败**：选“工具失败”，展示 `SHOP_SEARCH_FAILED` 与失败步骤，不生成门店。
6. **超时**：选“请求超时”，展示超时状态，输入框内容仍保留，恢复后可以重试。
7. **未登录**：刷新到不带 mock 的页面，不填写 token直接发送，应提示填写 token且不发起请求。

## 实时演示流程

1. 通过 CityHub 现有验证码登录流程取得 token。
2. 打开 `/shop/agent/index.html`，将 token 填入密码框；不要把 token 截图或写入文档。
3. 调用方式选 `/agent/shop`，发送“找茶餐厅，人均100元，有券吗？”，展示规则基线结果。
4. 调用方式选 `/agent/shop/chat`，发送同一问题。默认 fallback 应显示 `AGENT_NOT_CONFIGURED`；配置 B 的真实 LLM 后才能验证真实推荐。
5. 继续发送“第二家怎么样？”，观察后续请求是否携带上一轮返回的 `conversationId`。

## 证据位置

- 自动 Mock 报告：`scripts/shop-agent/evidence/mock-report/report.md`
- 运行时临时结果：`scripts/shop-agent/evaluation/results/`，不提交 Git
- 计划中的真实截图目录：`scripts/shop-agent/evidence/screenshots/`

当前没有实际浏览器截图，也没有真实 LLM 成功截图。演示者在真实运行后采集截图，不得把 mock 页面标注成真实模型结果。
