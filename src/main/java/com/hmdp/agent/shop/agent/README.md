# CityHub 店铺对话助手 · 成员 B 交接

分支 `feat/agent-orchestration` 从 `11d80ba2877ada6fcaaf6e98cb23bbeed4e98921` 开始。入口为 `ShopAgentChatController.chat` 和 `ShopAgentEngine.respond`。规则接口 `POST /agent/shop` 保持原状。

## 给成员 C 的调用说明

调用 `POST /agent/shop/chat`，发送 `Content-Type: application/json`，在 `authorization` 请求头中直接传入 CityHub 登录 token。未登录由现有拦截器返回 HTTP 401。不要把登录信息拼入消息或会话标识。聊天接口直接返回六个字段，规则接口仍使用原有的 `data` 包装。

```bash
curl -sS 'http://127.0.0.1:8081/agent/shop/chat' \
  -H "authorization: $CITYHUB_LOGIN_TOKEN" \
  -H 'Content-Type: application/json' \
  --data '{"message":"找茶餐厅，人均100元"}'
```

- `message` 为必填字符串，最多 1000 个 Java 字符。可选字符串 `conversationId` 最多 128 个字符，不能含控制字符。省略、传 null 或留空会生成新 ID。前端应保留响应中的 ID，同一登录用户追问“第一家有什么券？”或“再便宜一点”时原样传回。
- 展示 `answer` 时按纯文本处理。按 `recommendations` 顺序展示候选，字段为 `id/name/address/avgPrice/score/openHours`。缺失的门店属性可能省略，人均价为整数元，评分 45 表示 4.5。券和估价在回答中显示，不需要前端重新计算。
- 按 `steps` 顺序展示 `tool/status/detail`。状态包括 `loaded`、`succeeded`、`empty`、`failed`、`rejected`、`complete`、`degraded`。业务降级仍返回 HTTP 200，判断 `degraded` 和 `errorCode`。成功时 `errorCode` 显式为 null。查券成功且没有券时显示“暂未查到可用优惠券”，门店仍可推荐。
- 下面三组样例来自本地 MockMvc、已注入的测试登录上下文、实际 HTTP 适配器、模拟模型服务和内存工具。门店资料为测试数据。第三组需用工具替身返回指定错误，正常用户请求不能主动触发故障。可直接用这些响应做 UI 夹具。

### 正常推荐

```json
{"conversationId": "demo-1", "message": "找茶餐厅，人均100元"}
```

```json
{
  "conversationId": "demo-1",
  "answer": "1. 湖畔茶餐厅，西街8号，人均80元，评分4.5，营业时间09:00-20:00。",
  "recommendations": [
    {
      "id": 701,
      "name": "湖畔茶餐厅",
      "address": "西街8号",
      "avgPrice": 80,
      "score": 45,
      "openHours": "09:00-20:00"
    }
  ],
  "steps": [
    {
      "tool": "search_shops",
      "status": "succeeded",
      "detail": "count=1"
    },
    {
      "tool": "agent-engine",
      "status": "complete",
      "detail": "verified"
    }
  ],
  "degraded": false,
  "errorCode": null
}
```

### 无匹配门店

```json
{"conversationId": "demo-2", "message": "找无匹配，人均100元"}
```

```json
{
  "conversationId": "demo-2",
  "answer": "没有找到符合条件的门店，请缩短店名或放宽预算。",
  "recommendations": [],
  "steps": [
    {
      "tool": "search_shops",
      "status": "empty",
      "detail": "count=0"
    },
    {
      "tool": "agent-engine",
      "status": "degraded",
      "detail": "NO_RESULTS"
    }
  ],
  "degraded": true,
  "errorCode": "NO_RESULTS"
}
```

### 工具故障

```json
{"conversationId": "demo-3", "message": "找茶餐厅，人均100元"}
```

```json
{
  "conversationId": "demo-3",
  "answer": "门店查询暂时不可用，请稍后重试。",
  "recommendations": [],
  "steps": [
    {
      "tool": "search_shops",
      "status": "failed",
      "detail": "SHOP_SEARCH_FAILED"
    },
    {
      "tool": "agent-engine",
      "status": "degraded",
      "detail": "SHOP_SEARCH_FAILED"
    }
  ],
  "degraded": true,
  "errorCode": "SHOP_SEARCH_FAILED"
}
```

## 模型和运行配置

项目使用 JDK 8 和 Maven。按根目录 README 准备 MySQL、Redis 和 RocketMQ 后运行下列命令。默认启用 `NotConfiguredShopAgentEngine`。启用模型需要单独设置 `cityhub.shop-agent.engine=llm`，并通过部署环境提供密钥。以下示例配置放在仓库外的 `$HOME/cityhub-agent.yml`，密钥从环境变量读取。模型服务须支持 Chat Completions 格式的函数工具调用。

```yaml
cityhub:
  shop-agent:
    engine: llm
    llm:
      api-key: ${CITYHUB_MODEL_KEY:}
      endpoint: https://api.openai.com/v1/chat/completions
      model: gpt-4o-mini
      timeout-ms: 5000
    max-tool-calls: 4
    tool-timeout-ms: 2000
    max-sessions: 500
```

```bash
mvn -DskipTests package
java -jar target/hm-dianping-0.0.1-SNAPSHOT.jar \
  --spring.config.additional-location="file:$HOME/cityhub-agent.yml"
```

省略额外配置或将引擎设为 `fallback` 即可使用默认降级。选择 `llm` 且密钥、模型名或端点为空时，合法请求返回 `AGENT_NOT_CONFIGURED`。模型调用失败时保留失败说明，用户可另行调用规则接口。替换供应商可更改兼容端点和模型，或注入标有 `@Primary` 的 `ShopAgentLlmClient` 实现。前端无需了解供应商协议。

## 提示词、工具和证据

`ShopAgentPrompt` 版本为 `cityhub-shop-agent-v1.0`。模型根据当前需求和上次选中的门店选择工具。每次调用保留助手请求与对应的 `tool_call_id`，成功结果以 JSON 返回模型。模型终答只能选择有证据的门店 ID，例如 `{"shopIds":[701]}`，或返回 `{"action":"clarify"}`、`{"action":"unrelated"}`、`{"action":"unverified"}`。任意文案、伪造 ID、重复字段、额外金额或未核验的估价都会降级。Java 依照工具 DTO 生成中文回答。

| 工具 | 参数及校验 | 调用接口 |
| --- | --- | --- |
| `search_shops` | 必填 `keyword`，最多 100 字，禁止 `%`、`_` 和反斜杠。可选 `maxAvgPrice` 为非负整数元，`limit` 默认 3，范围 1–10 | `ShopSearchTool.search` |
| `list_vouchers` | 仅在询问优惠或估价时开放。`shopId` 必须在当前候选中，时间由工具确定 | `VoucherLookupTool.list` |
| `calculate_offer_price` | 指定 `shopId`、同一门店本轮查到的 `voucherId` 和正整数 `people`。金额字段由 Java 填写 | `OfferPriceCalculator.calculate` |

工具入参为单个 JSON 对象，最多 1024 个 Java 字符。新搜索替换前一次候选并丢弃券和估价。门店为空时立即结束并清除旧候选。每店显示一张优惠券，有估价时使用对应券，否则取节省金额最大的一张。库存和有效期只在工具提供时显示。优惠不代表用户一定符合核销条件。

**金额单位**　外部接口文档第 3.3 节中的人均单位与此基线存在差异。基线已包含 `baa3b4c`，其公开 `OfferPriceRequest` 接受整数元的 `avgPrice`，计算器内部转换为分。券面额、售价、节省额、计算结果都以分传递。人均 80 元，两人使用面额 5000 分、售价 4750 分的券，计算器返回 15750 分，显示为 157.50 元。B 未改动 A 的接口或实现。

## 限额和错误码

- 单次请求默认最多 4 次工具调用，配置值限制在 1–8。每批按调用个数计数，超限整批拒绝。另允许一轮模型终答。默认每轮模型超时 5000 毫秒，HTTP 连接与读取各使用同一设置，内置适配器接受 100–60000 毫秒。每次工具调用默认 2000 毫秒，限制在 1–60000 毫秒。无自动重试。
- 每个应用实例共用最多 8 个工作线程，无积压队列。超时取消任务，底层调用若忽略中断，线程可能持续占用。线程用尽时立即降级。默认最大调用等待预算为 5 × 5 秒加 4 × 2 秒，另有应用和网络开销。
- 会话按登录用户与会话 ID 隔离，仅缓存上次查询条件和实际展示的候选顺序。每次成功保存后 30 分钟过期，容量默认 500，最近最少使用的会话先淘汰，设为 0 可禁用。重启或换节点会丢失上下文。模型可见当前消息、历史候选和工具结果，应用不会附带用户 ID、登录头、会话 ID 或完整聊天记录。请避免提交个人数据，关闭可能记录请求体的调试日志。

| 错误码 | 含义和处理 |
| --- | --- |
| `INVALID_REQUEST` | 请求类型、长度、常见注入、越权或敏感信息检查失败，也可能来自工具的输入校验 |
| `AGENT_NOT_CONFIGURED` | 默认引擎或缺失配置，可使用规则接口 |
| `NEEDS_CLARIFICATION`、`OUT_OF_SCOPE` | 补充店名、预算或人数，或引导回公开找店需求 |
| `NO_RESULTS` | 放宽预算或缩短关键词 |
| `MODEL_TIMEOUT`、`MODEL_UNAVAILABLE` | 模型超时、协议异常或不可用 |
| `TOOL_REJECTED`、`TOOL_ARGUMENT_INVALID`、`TOOL_LIMIT` | 工具越界、调用 ID 或参数非法、调用次数超限 |
| `SHOP_SEARCH_FAILED`、`VOUCHER_LOOKUP_FAILED`、`PRICE_OVERFLOW` | 门店或券查询失败、计算溢出 |
| `TOOL_TIMEOUT`、`TOOL_FAILED` | 工具超时或未识别的失败 |
| `UNVERIFIED_RESPONSE` | 缺少可核验证据或终答不符合格式，不展示模型原文 |

## 验证和变更记录

在仓库根目录使用 JDK 8 运行。首次下载依赖时去掉 `-o`。运行下列测试无需真实密钥、数据库、Redis 或 MQ。

```bash
mvn -o -B -Dtest='*ShopAgent*Test,MyBatisShopSearchToolTest,MyBatisVoucherLookupToolTest,DefaultOfferPriceCalculatorTest' test
```

2026-12-22 在 JDK 8、Maven 3.9.16 上运行 15 个测试类，共 168 项通过，失败、错误和跳过均为 0。另用本地 HTTP 模拟服务核对了以上三组请求和响应。各阶段用同一条 Maven 命令替换 `-Dtest` 中的类名。下表列出切片提交和主要测试类，重复运行的测试不累加。

| 提交 | 范围 | 主要验证 |
| --- | --- | --- |
| `3c11b51`、`d9d9d51` | 模型适配器、缺失配置和协议异常 | `OpenAiCompatibleShopAgentLlmClientTest` |
| `f001206` | 会话隔离、过期和容量限制 | `InMemoryShopAgentConversationStoreTest` |
| `e015184`、`e7f8b47` | 聊天输入、敏感信息、认证及 JSON 兼容性 | `ShopAgentInputTest`、`ShopAgentChatControllerTest`、`NotConfiguredShopAgentEngineTest` |
| `a90a0f5` | 并发限制、取消和超时 | `ShopAgentCallsTest` |
| `9cdd2ef`、`38dc422` | 三个只读工具、证据和答案 | `ShopAgentToolRegistryTest`、`ShopAgentAnswerTest`、`DefaultOfferPriceCalculatorTest` |
| `68b5fac`、`c8e9670` | 模型循环、条件注册、追问和估价验证 | `LlmShopAgentEngineTest`、`ShopAgentConfigurationTest`、`ShopAgentFollowUpTest` |

**剩余风险**　测试使用模拟模型和工具，没有连接真实模型或整套业务基础设施。模型理解关键词、预算、人数与指代仍可能出错。优惠与估价意图和常见注入的文本检查不能覆盖所有表达。未保存历史人数或券，追问估价时请明确人数。会话只保留最后一次成功展示的门店，同会话的并发响应可能互相覆盖。尚未验证多实例部署、线上时延或真实模型的严格 JSON 遵循率。
