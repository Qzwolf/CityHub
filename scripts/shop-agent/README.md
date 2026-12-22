# C 层交付：Shop Agent 调用页面与对照评测

本目录和 `src/main/resources/static/shop/agent/` 属于成员 C。实现只消费公开 HTTP DTO，不访问 Mapper、数据库实体、Redis、订单或优惠券库存。

## 页面入口

页面随 Spring Boot 应用发布，地址为：

```text
http://127.0.0.1:8081/shop/agent/index.html
```

使用 `/shop/agent/` 而不是 `/shop-agent/`，是因为当前 `MvcConfig` 已放行 `/shop/**`。这样未登录用户也能打开页面并看到 401 状态，不需要 C 修改登录安全配置。

页面提供：

- 智能对话 `POST /agent/shop/chat`
- 规则对照 `POST /agent/shop`
- 固定 mock 模式，例如 `index.html?mock=success`
- 加载、空结果、降级、参数错误、工具失败、超时、未登录和协议错误状态
- 门店卡片、规则型优惠券卡片、工具步骤和推荐依据

真实模式要求演示者在密码输入框填写 CityHub 登录 token。token 只保存在输入框和页面内存中，不写入 localStorage、日志、夹具或评测报告。页面和测试都不包含真实 token。

## 本地启动

先按根目录 README 启动 MySQL、Redis、RocketMQ 并打包：

```powershell
mvn -DskipTests package
java -jar target\hm-dianping-0.0.1-SNAPSHOT.jar
```

默认 `cityhub.shop-agent.engine` 未配置时使用 fallback，`/agent/shop/chat` 会返回 `AGENT_NOT_CONFIGURED`，足够验证真实 HTTP 集成和降级展示。真实 LLM 是否可用由 B 的环境决定，不是 C 页面测试的前置条件。

## 离线验证

浏览器直接打开以下地址即可复现，不需要 A、B、模型或数据库：

```text
http://127.0.0.1:8081/shop/agent/index.html?mock=success
http://127.0.0.1:8081/shop/agent/index.html?mock=coupon
http://127.0.0.1:8081/shop/agent/index.html?mock=empty
http://127.0.0.1:8081/shop/agent/index.html?mock=not-configured
http://127.0.0.1:8081/shop/agent/index.html?mock=invalid-request
http://127.0.0.1:8081/shop/agent/index.html?mock=tool-failure
http://127.0.0.1:8081/shop/agent/index.html?mock=timeout
http://127.0.0.1:8081/shop/agent/index.html?mock=multi-turn
http://127.0.0.1:8081/shop/agent/index.html?mock=rule-coupon
```

mock 页面右上角始终显示“演示数据 · mock”。模拟超时不会发送网络请求；其他 mock 响应来自版本化的 `fixtures.json`。浏览器测试页：

```text
http://127.0.0.1:8081/shop/agent/tests.html
```

## 测试命令

Node 18+，无 npm 依赖：

```powershell
node --test scripts\shop-agent\tests\core.test.js scripts\shop-agent\tests\api.test.js scripts\shop-agent\tests\render.test.js
```

PowerShell 7.3+，无 Pester 依赖：

```powershell
pwsh -File scripts\shop-agent\tests\eval.tests.ps1
```

评测器生成临时文件的位置在 `scripts/shop-agent/evaluation/results/`，该目录被 Git 忽略。

## 对照评测

先在 mock 模式确认评测器和报告格式：

```powershell
pwsh -File scripts\shop-agent\eval.ps1 -Mode Mock
```

实时模式需要正在运行的应用和有效登录 token。不要把 token 写进命令或仓库；使用当前终端的临时环境变量：

```powershell
$env:CITYHUB_AGENT_TOKEN = Read-Host "CityHub token"
pwsh -File scripts\shop-agent\eval.ps1 -Mode Live -BaseUrl http://127.0.0.1:8081
Remove-Item Env:CITYHUB_AGENT_TOKEN
```

也可加 `-PromptForToken`，由脚本使用不回显的安全输入。缺少 token 时，需要鉴权的案例记录为 `BLOCKED`，不会伪记为通过。实时模式无法稳定注入的“工具故障”和“客户端超时”夹具记录为 `SKIPPED`。

案例、事实来源、断言和人工判定规则见 `evaluation/README.md`。

## 交接物

- 用户故事与验收标准：`USER_STORIES.md`
- 演示步骤：`DEMO.md`
- 验收报告草稿：`ACCEPTANCE.md`
- 问题与 A/B 复核项：`ISSUES.md`
- 固定案例与事实夹具：`evaluation/`
- 已生成的 Mock 证据：`evidence/mock-report/`
- 浏览器截图：尚未采集；实际演示后放在 `evidence/screenshots/`，未采集前不创建虚假截图或通过结论。
